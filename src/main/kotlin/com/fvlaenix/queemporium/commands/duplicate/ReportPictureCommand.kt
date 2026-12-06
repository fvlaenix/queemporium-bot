package com.fvlaenix.queemporium.commands.duplicate

import com.fvlaenix.queemporium.commands.CoroutineListenerAdapter
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.MessageStoreService
import com.fvlaenix.queemporium.utils.CoroutineUtils
import com.fvlaenix.queemporium.utils.Logging
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import net.dv8tion.jda.api.entities.Message
import kotlin.coroutines.coroutineContext

abstract class ReportPictureCommand(
  protected val guildInfoConnector: GuildInfoConnector,
  protected val messageDataConnector: MessageDataConnector,
  protected val messageDuplicateDataConnector: MessageDuplicateDataConnector,
  protected val dependencyConnector: MessageDependencyConnector,
  private val answerService: AnswerService,
  protected val duplicateImageService: DuplicateImageService,
  coroutineProvider: BotCoroutineProvider
) : CoroutineListenerAdapter(coroutineProvider) {
  private val reportLog = Logging.getLogger(javaClass)

  suspend fun getMessage(compressSize: CompressSize, message: Message) {
    if (message.author.isSystem) return
    val duplicateChannelId = guildInfoConnector.getDuplicateInfoChannel(message.guildId!!) ?: return
    val duplicateChannel = message.guild.getTextChannelById(duplicateChannelId) ?: return

    val messageId = message.id
    val messageData = message.toMessageData()
    val messageDuplicateData = MessageDuplicateData(
      messageId = messageId,
      hasSource = message.contentRaw.contains("http"),
      countImages = message.attachments.size + message.embeds.size,
      messageProblems = emptyList()
    )
    val fullData = messageDuplicateData.withMessageData(messageData)

    messageDataConnector.add(messageData)
    if (messageDuplicateDataConnector.exists(messageData.messageId)) return

    withContext(coroutineContext + CoroutineUtils.CurrentMessageMessageProblemHandler()) {
      check(coroutineContext[CoroutineUtils.CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY] != null) {
        "Message problem handler is missing in coroutine context"
      }

      duplicateImageService.addImageWithCheck(
        message = message,
        compressSize = compressSize,
        withHistoryReload = true
      ) { (duplicateMessageInfo, originalImageDatas) ->
        val isSpoiler =
          duplicateMessageInfo.additionalImageInfo.isSpoiler || originalImageDatas.any { it.additionalImageInfo.isSpoiler }
        val originalData = originalImageDatas.map {
          messageDuplicateDataConnector.get(it.messageId)!!
            .withMessageData(messageDataConnector.get(it.messageId)!!) to it
        }
        val duplicateMessageDatas = answerService.sendDuplicateMessageInfo(
          duplicateChannel = duplicateChannel,
          messageAuthorId = message.author.id,
          fileName = duplicateMessageInfo.additionalImageInfo.fileName,
          image = duplicateMessageInfo.bufferedImage,
          messageData = fullData,
          additionalImageInfo = duplicateMessageInfo.additionalImageInfo,
          isSpoiler = isSpoiler,
          originalData = originalData
        )
        val matchedImages = originalData.joinToString(",") { (originalMessage, match) ->
          "{messageId=${match.messageId},url=${originalMessage.url},imageIndex=${match.numberInMessage},level=${match.level}}"
        }
        duplicateMessageDatas.forEachIndexed { index, duplicateMessageData ->
          val dependentMessage = duplicateMessageData.await() ?: return@forEachIndexed
          reportLog.info(
            "Duplicate report posted: guildId=${message.guildId} sourceChannelId=${message.channelId} " +
                "sourceMessageId=$messageId sourceUrl=${message.jumpUrl} sourceImageIndex=${duplicateMessageInfo.numberInMessage} " +
                "matchedImages=[$matchedImages] reportChannelId=${duplicateChannel.id} " +
                "reportMessageId=$dependentMessage part=${index + 1}/${duplicateMessageDatas.size}"
          )
          dependencyConnector.addDependency(
            MessageDependency(
              targetMessage = messageData.messageId,
              dependentMessage = dependentMessage
            )
          )
          originalImageDatas.forEach { originalImageData ->
            dependencyConnector.addDependency(
              MessageDependency(
                targetMessage = originalImageData.messageId,
                dependentMessage = dependentMessage
              )
            )
          }
        }
      }

      val messageProblemsHandler = coroutineContext[CoroutineUtils.CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY]!!
      messageDuplicateDataConnector.add(messageDuplicateData.copy(messageProblems = messageProblemsHandler.messageProblems))
    }
  }

  /**
   * Walks the history shared through [MessageStoreService] channel by channel, skipping excluded channels and
   * the duplicate report channel. Messages reach Discord newest-first, but within a channel they are handed to
   * [process] oldest-first, so original messages are processed before their duplicates.
   *
   * [takeWhile] is evaluated on the newest-first stream and ends the walk of a channel at the first `false`.
   * The caller owns the [MessageStoreService.registerConsumer]/[MessageStoreService.unregisterConsumer] pair.
   */
  protected suspend fun scanChannelsOldestFirst(
    messageStoreService: MessageStoreService,
    jobName: String,
    takeWhile: suspend (Message) -> Boolean,
    process: suspend (Message) -> Unit
  ) {
    var totalGuilds = 0
    var totalChannels = 0
    var totalMessages = 0

    messageStoreService.guilds().collect { guild ->
      totalGuilds++
      reportLog.info("$jobName: Processing guild $totalGuilds (${guild.id})")

      guild.channels().filter { channel ->
        when {
          guildInfoConnector.isChannelExcluded(guild.id, channel.id) -> {
            reportLog.info("$jobName: Skipping excluded channel ${channel.id} in guild ${guild.id}")
            false
          }

          guildInfoConnector.getDuplicateInfoChannel(guild.id) == channel.id -> {
            reportLog.info("$jobName: Skipping duplicate report channel ${channel.id} in guild ${guild.id}")
            false
          }

          else -> true
        }
      }.collect { channel ->
        totalChannels++
        reportLog.info("$jobName: Processing channel $totalChannels (${channel.id})")

        val messagesToProcess = channel.messages()
          .takeWhile(takeWhile)
          .toList()
          .asReversed()

        reportLog.info("$jobName: Processing ${messagesToProcess.size} messages for channel ${channel.id} (oldest-first)")

        messagesToProcess.forEachIndexed { index, message ->
          process(message)
          totalMessages++
          val processedInChannel = index + 1
          if (processedInChannel % 100 == 0 || processedInChannel == messagesToProcess.size) {
            reportLog.info("$jobName: Processed $processedInChannel/${messagesToProcess.size} messages for channel ${channel.id}")
          }
        }
      }
    }

    reportLog.info("$jobName: Finish - processed $totalMessages messages across $totalChannels channels in $totalGuilds guilds")
  }
}
