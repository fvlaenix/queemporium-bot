package com.fvlaenix.queemporium.service

import com.fvlaenix.alive.protobuf.isAliveRequest
import com.fvlaenix.duplicate.protobuf.DuplicateImagesServiceGrpcKt
import com.fvlaenix.duplicate.protobuf.addImageRequest
import com.fvlaenix.duplicate.protobuf.deleteImageRequest
import com.fvlaenix.duplicate.protobuf.getCompressionSizeRequest
import com.fvlaenix.image.protobuf.image
import com.fvlaenix.queemporium.configuration.DuplicateImageServiceConfig
import com.fvlaenix.queemporium.database.AdditionalImageInfo
import com.fvlaenix.queemporium.database.CompressSize
import com.fvlaenix.queemporium.database.MessageProblem
import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.service.DuplicateImageService.DuplicateImageData
import com.fvlaenix.queemporium.utils.ChannelUtils
import com.fvlaenix.queemporium.utils.ChannelUtils.STANDARD_IMAGE_CHANNEL_SIZE
import com.fvlaenix.queemporium.utils.CoroutineUtils
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.MessageUtils
import com.fvlaenix.queemporium.utils.MessageUtils.addImagesFromMessage
import com.google.protobuf.kotlin.toByteString
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.session.ReadyEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.coroutines.coroutineContext
import kotlin.io.path.Path
import kotlin.io.path.extension

private val LOG = Logging.getLogger(DuplicateImageServiceImpl::class.java)
private val AVAILABILITY_LOG = Logging.getLogger(DuplicateImageServiceImpl::class.java)

/**
 * Encodes [image] for sending to duplicate-images.
 *
 * The format is guessed from [fileName], but embed file names come from `URL.file` and may carry a query string
 * (`photo.jpg?name=orig`, `photo?format=webp`), and some formats (webp) have no ImageIO writer. `ImageIO.write`
 * returns false without writing anything in those cases, so we fall back to PNG instead of sending empty content.
 */
internal fun encodeImageForTransfer(image: BufferedImage, fileName: String): ByteArray {
  val extension = Path(fileName.substringBefore('?').substringBefore('#')).extension.lowercase()
  for (format in listOf(extension, "png").filter { it.isNotEmpty() }.distinct()) {
    val outputStream = ByteArrayOutputStream()
    val written = try {
      ImageIO.write(image, format, outputStream)
    } catch (e: Exception) {
      LOG.warn("Failed to encode image $fileName as $format", e)
      false
    }
    if (written && outputStream.size() > 0) return outputStream.toByteArray()
  }
  throw IllegalStateException("Can't encode image $fileName")
}

class DuplicateImageServiceImpl(val duplicateImageServiceConfig: DuplicateImageServiceConfig) :
  DuplicateImageService, AutoCloseable {
  private val duplicateSendSemaphore = Semaphore(20)

  private val callRetryPolicy = ChannelUtils.RetryPolicy(
    maxAttempts = duplicateImageServiceConfig.maxAttempts,
    initialBackoffMs = duplicateImageServiceConfig.initialBackoffMs,
    maxBackoffMs = duplicateImageServiceConfig.maxBackoffMs
  )
  private val startupRetryPolicy = callRetryPolicy.copy(maxAttempts = duplicateImageServiceConfig.startupMaxAttempts)

  /**
   * One channel for the whole lifetime of the service: gRPC multiplexes concurrent calls over it and reconnects
   * on its own, so it is created lazily on first use and closed only in [close].
   */
  private val channelLock = Any()
  private var managedChannel: ManagedChannel? = null
  private var sharedStub: DuplicateImagesServiceGrpcKt.DuplicateImagesServiceCoroutineStub? = null
  private var closed = false

  private fun stub(): DuplicateImagesServiceGrpcKt.DuplicateImagesServiceCoroutineStub = synchronized(channelLock) {
    check(!closed) { "DuplicateImageService is closed" }
    sharedStub ?: run {
      val channel = ManagedChannelBuilder.forAddress(
        duplicateImageServiceConfig.hostname,
        duplicateImageServiceConfig.port
      )
        .usePlaintext()
        .maxInboundMessageSize(STANDARD_IMAGE_CHANNEL_SIZE) // 50 mb
        .build()
      managedChannel = channel
      DuplicateImagesServiceGrpcKt.DuplicateImagesServiceCoroutineStub(channel).also { sharedStub = it }
    }
  }

  /**
   * Runs [block] on the shared stub. Every attempt gets its own deadline
   * ([DuplicateImageServiceConfig.requestTimeoutMs]), and `UNAVAILABLE` is retried with backoff.
   * Every attempt is recorded in the gRPC metrics under [method], a fixed name of the call (never an id).
   */
  suspend fun <T> withStub(
    description: String,
    retryPolicy: ChannelUtils.RetryPolicy = callRetryPolicy,
    method: String = "other",
    block: suspend (DuplicateImagesServiceGrpcKt.DuplicateImagesServiceCoroutineStub) -> T
  ): T = ChannelUtils.retryOnUnavailable(retryPolicy, description) {
    val start = System.nanoTime()
    var status = "OK"
    try {
      block(stub().withDeadlineAfter(duplicateImageServiceConfig.requestTimeoutMs, TimeUnit.MILLISECONDS))
    } catch (e: CancellationException) {
      status = "CANCELLED"
      throw e
    } catch (e: Exception) {
      status = BotMetrics.grpcStatusName(e)
      throw e
    } finally {
      BotMetrics.duplicateImageCall(method, status, System.nanoTime() - start)
    }
  }

  override fun close() {
    val channel = synchronized(channelLock) {
      closed = true
      managedChannel.also {
        managedChannel = null
        sharedStub = null
      }
    } ?: return
    channel.shutdown()
    try {
      if (!channel.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        LOG.warn("Duplicate images channel did not close in $CLOSE_TIMEOUT_SECONDS s, forcing shutdown")
        channel.shutdownNow()
      }
    } catch (e: InterruptedException) {
      channel.shutdownNow()
      Thread.currentThread().interrupt()
    }
  }

  private suspend fun addImageWithCheck(
    guildId: String?,
    channelId: String,
    messageId: String,
    numberInMessage: Int,
    additionalImageInfo: AdditionalImageInfo,
    image: BufferedImage,
    fileName: String,
    epoch: Long
  ): List<DuplicateImageData>? {
    val result = try {
      withStub("addImageWithCheck $messageId-$numberInMessage", method = "add_image_with_check") { service ->
        service.addImageWithCheck(
          addImageRequest {
            this.group = guildId ?: "private-channel-${channelId}"
            this.messageId = messageId
            this.numberInMessage = numberInMessage
            this.additionalInfo = Json.encodeToString(additionalImageInfo)
            this.image = image {
              this.content = encodeImageForTransfer(image, fileName).toByteString()
              this.fileName = fileName
            }
            this.timestamp = epoch
          }
        )
      }
    } catch (e: Exception) {
      LOG.error("Can't send request to server with image: $messageId-$numberInMessage", e)
      return null
    }
    if (result.hasError()) {
      coroutineContext[CoroutineUtils.CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY]?.messageProblems?.add(
        MessageProblem.ImageProblem.InternalError(numberInMessage, result.error)
      )
      LOG.error("Error in request to server with image: $messageId-$numberInMessage: ${result.error}")
      return null
    }
    val responseOK = result.responseOk
    return responseOK.imageInfo.imagesList.map {
      DuplicateImageData(
        messageId = it.messageId,
        numberInMessage = it.numberInMessage,
        additionalImageInfo = Json.decodeFromString(it.additionalInfo),
        level = it.level
      )
    }
  }

  private fun CoroutineScope.addImageWithCheck(
    epoch: Long,
    channelInput: Channel<MessageUtils.MessageImageInfo>,
    channelOutput: Channel<Pair<MessageUtils.MessageImageInfo, List<DuplicateImageData>>>
  ) {
    launch(EXCEPTION_HANDLER) {
      val jobs = mutableListOf<Job>()
      for (picture in channelInput) {
        val job = launch(EXCEPTION_HANDLER) picture@{
          val result = addImageWithCheck(
            guildId = picture.guildId,
            channelId = picture.channelId,
            messageId = picture.messageId,
            numberInMessage = picture.numberInMessage,
            additionalImageInfo = picture.additionalImageInfo,
            image = picture.bufferedImage,
            fileName = picture.additionalImageInfo.fileName,
            epoch = epoch
          )
          if (result == null) {
            LOG.error("Failed to find duplicate: ${picture.messageId}-${picture.numberInMessage}")
            return@picture
          }
          if (result.isEmpty()) {
            return@picture
          }
          channelOutput.send(picture to result)
        }
        jobs.add(job)
      }
      launch(EXCEPTION_HANDLER) {
        jobs.joinAll()
        channelOutput.close()
      }
    }
  }

  override suspend fun addImageWithCheck(
    message: Message,
    compressSize: CompressSize,
    withHistoryReload: Boolean,
    callback: suspend (Pair<MessageUtils.MessageImageInfo, List<DuplicateImageData>>) -> Unit
  ) {
    coroutineScope {
      duplicateSendSemaphore.withPermit {
        val imagesChannel = addImagesFromMessage(message, withHistoryReload, compressSize)
        val duplicateChannel = Channel<Pair<MessageUtils.MessageImageInfo, List<DuplicateImageData>>>(Channel.UNLIMITED)
        addImageWithCheck(message.timeCreated.toEpochSecond(), imagesChannel, duplicateChannel)
        for (duplicate in duplicateChannel) {
          try {
            callback(duplicate)
          } catch (e: Exception) {
            LOG.error("Error in callback function: ${duplicate.first}", e)
          }
        }
      }
    }
  }

  /**
   * Probes the service on bot start. Waits for it with backoff (without blocking a thread), and if it still does not
   * answer logs an ERROR and returns null: the bot stays online, image features stay off until the service is back
   * (callers retry this check later).
   */
  override suspend fun checkServerAliveness(event: ReadyEvent): CompressSize? {
    return try {
      withStub("duplicateImages aliveness check", startupRetryPolicy, method = "aliveness_check") { service ->
        service.isAlive(isAliveRequest { })
        service.getImageCompressionSize(getCompressionSizeRequest { }).let {
          CompressSize(it.x.takeIf { it > 0 }, it.y.takeIf { it > 0 })
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      AVAILABILITY_LOG.error(
        "Duplicate images service ${duplicateImageServiceConfig.hostname}:${duplicateImageServiceConfig.port} " +
            "is not available, image features are disabled until it is back; the bot stays online",
        e
      )
      null
    }
  }

  override suspend fun deleteImage(deleteData: List<DuplicateImageService.DeleteImageData>) {
    deleteData.forEach { (messageId, numberInMessage) ->
      withStub("deleteImage $messageId-$numberInMessage", method = "delete_image") { service ->
        service.deleteImage(deleteImageRequest {
          this.messageId = messageId
          this.numberInMessage = numberInMessage
        })
      }
    }
  }

  private companion object {
    const val CLOSE_TIMEOUT_SECONDS = 10L
  }
}
