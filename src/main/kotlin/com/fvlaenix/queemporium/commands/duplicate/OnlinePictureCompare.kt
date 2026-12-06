package com.fvlaenix.queemporium.commands.duplicate

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.utils.Logging
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.session.ReadyEvent
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

private val LOG = Logging.getLogger(OnlinePictureCompare::class.java)

/** Minimum pause between checks of the duplicate images service while it is down. */
private val RECOVERY_INTERVAL = 30.seconds

private const val MAX_PARALLEL_COMPARISONS = 10

class OnlinePictureCompare(
  guildInfoConnector: GuildInfoConnector,
  messageDataConnector: MessageDataConnector,
  messageDuplicateDataConnector: MessageDuplicateDataConnector,
  dependencyConnector: MessageDependencyConnector,
  answerService: AnswerService,
  duplicateImageService: DuplicateImageService,
  coroutineProvider: BotCoroutineProvider,
  private val messageEventStream: MessageEventStream
) : ReportPictureCommand(
  guildInfoConnector, messageDataConnector, messageDuplicateDataConnector, dependencyConnector,
  answerService, duplicateImageService, coroutineProvider
) {
  /**
   * Image download and comparison is blocking IO, so it gets its own bounded slice of the shared IO threads (at most
   * [MAX_PARALLEL_COMPARISONS] at a time) instead of a thread pool of its own that nobody would close.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val comparingContext = Dispatchers.IO.limitedParallelism(MAX_PARALLEL_COMPARISONS)
  @Volatile
  private var compressSize: CompressSize? = null
  @Volatile
  private var readyEvent: ReadyEvent? = null
  private val lastProbeAt = AtomicLong(0)

  private val flowCollectorScope = CoroutineScope(SupervisorJob() + coroutineProvider.botPool)
  private var receivedCollectorJob: Job? = null
  private var deletedCollectorJob: Job? = null

  override suspend fun onReadySuspend(event: ReadyEvent) {
    readyEvent = event
    probeCompressSize(event)
    if (compressSize == null) {
      LOG.warn("Duplicate images service is unavailable, picture comparison is off until it comes back")
    }

    receivedCollectorJob = messageEventStream.received
      .onEach { receivedEvent ->
        coroutineProvider.mainScope.launch(coroutineProvider.botPool) {
          try {
            handleMessageReceived(receivedEvent)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            BotMetrics.handlerError("OnlinePictureCompare", "compare_picture")
            LOG.error("Failed to compare picture for message ${receivedEvent.messageId}", e)
          }
        }
      }
      .launchIn(flowCollectorScope)

    deletedCollectorJob = messageEventStream.deleted
      .onEach { deleteEvent ->
        coroutineProvider.mainScope.launch(coroutineProvider.botPool) {
          try {
            handleMessageDelete(deleteEvent)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            BotMetrics.handlerError("OnlinePictureCompare", "delete_picture")
            LOG.error("Failed to process picture deletion for message ${deleteEvent.messageId}", e)
          }
        }
      }
      .launchIn(flowCollectorScope)
  }

  private suspend fun probeCompressSize(event: ReadyEvent) {
    lastProbeAt.set(System.currentTimeMillis())
    compressSize = duplicateImageService.checkServerAliveness(event)
  }

  /**
   * Returns the compress size, re-checking the service (at most once per [RECOVERY_INTERVAL]) if it was down at
   * startup. Null means the service is still unavailable and the picture must be skipped.
   */
  private suspend fun currentCompressSize(): CompressSize? {
    compressSize?.let { return it }
    val event = readyEvent ?: return null
    val last = lastProbeAt.get()
    val now = System.currentTimeMillis()
    if (now - last >= RECOVERY_INTERVAL.inWholeMilliseconds && lastProbeAt.compareAndSet(last, now)) {
      compressSize = duplicateImageService.checkServerAliveness(event)
      if (compressSize != null) LOG.info("Duplicate images service is back, picture comparison is on")
    }
    return compressSize
  }

  private suspend fun handleMessageReceived(event: MessageReceivedEvent) {
    if (!event.isFromGuild) return
    val message = event.message
    if (
      guildInfoConnector.isChannelExcluded(message.guildId!!, message.channelId) ||
      guildInfoConnector.getDuplicateInfoChannel(message.guildId!!) == message.channelId
    ) return
    val currentCompressSize = currentCompressSize()
    if (currentCompressSize == null) {
      LOG.warn("Skipping picture comparison for message ${event.messageId}: duplicate images service is unavailable")
      return
    }
    coroutineScope {
      launch(comparingContext + EXCEPTION_HANDLER) {
        getMessage(currentCompressSize, message)
      }
    }
  }

  private suspend fun handleMessageDelete(event: MessageDeleteEvent) {
    if (!event.isFromGuild) return
    val guildId = event.guild.id
    val channelId = event.channel.id
    val messageId = event.messageId

    if (
      guildInfoConnector.isChannelExcluded(guildId, channelId) ||
      guildInfoConnector.getDuplicateInfoChannel(guildId) == channelId
    ) return
    val messageDuplicateData = messageDuplicateDataConnector.get(messageId) ?: return

    duplicateImageService.deleteImage(
      (0 until messageDuplicateData.countImages).map { i ->
        DuplicateImageService.DeleteImageData(messageId, i)
      }
    )
    messageDuplicateDataConnector.delete(messageId)
  }
}
