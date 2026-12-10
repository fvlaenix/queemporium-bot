package com.fvlaenix.queemporium.utils

import com.fvlaenix.queemporium.database.AdditionalImageInfo
import com.fvlaenix.queemporium.database.CompressSize
import com.fvlaenix.queemporium.database.Size
import com.fvlaenix.queemporium.metrics.BotMetrics
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.coobird.thumbnailator.Thumbnails
import net.dv8tion.jda.api.entities.Message.Attachment
import net.dv8tion.jda.api.utils.AttachmentProxy
import okhttp3.OkHttpClient
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.time.Duration
import java.util.concurrent.ExecutionException
import javax.imageio.ImageIO

private val LOG = Logging.getLogger(DownloadUtils::class.java)
private const val STANDARD_ATTEMPTS = 6

/**
 * Zero bytes appended to WebP data before decoding. The VP8 boolean decoder of TwelveMonkeys reads a couple of bytes
 * further than libwebp and throws `EOFException` when the lossy bitstream ends right at the end of the file; the
 * reference decoder (RFC 6386) shifts in zeros there. A few zeros make both decode the same picture, while a really
 * truncated file still fails.
 */
private const val WEBP_TAIL_PADDING = 8

object DownloadUtils {

  private val DOWNLOAD_SEMAPHORE = Semaphore(16)

  /** Where the image comes from; the value of the `source` metric tag. */
  enum class Source(val tag: String) {
    ATTACHMENT("attachment"),
    EMBED("embed")
  }

  /**
   * Format of [bytes] by their signature, whatever the file name says (a `.png` from Twitter may be WebP). One of a
   * fixed set, so it is also a metric tag: `png`, `jpeg`, `gif`, `webp`, `avif`, `heic`, `bmp`, `tiff`, `unknown`.
   */
  internal fun detectImageFormat(bytes: ByteArray): String {
    fun ascii(from: Int, length: Int): String =
      if (bytes.size < from + length) "" else String(bytes, from, length, Charsets.ISO_8859_1)

    fun startsWith(vararg signature: Int): Boolean =
      bytes.size >= signature.size && signature.indices.all { bytes[it].toInt() and 0xFF == signature[it] }

    return when {
      startsWith(0x89, 0x50, 0x4E, 0x47) -> "png"
      startsWith(0xFF, 0xD8, 0xFF) -> "jpeg"
      ascii(0, 4) == "GIF8" -> "gif"
      ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" -> "webp"
      ascii(4, 4) == "ftyp" -> {
        // ISO BMFF: major brand at 8, compatible brands from 16 to the end of the box
        val boxSize = ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
          ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        val brands = listOf(ascii(8, 4)) + (16 until minOf(boxSize, bytes.size) - 3 step 4).map { ascii(it, 4) }
        when {
          brands.any { it == "avif" || it == "avis" } -> "avif"
          brands.any { it in setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1") } -> "heic"
          else -> "unknown"
        }
      }

      ascii(0, 2) == "BM" -> "bmp"
      ascii(0, 4) == "II*\u0000" || ascii(0, 4) == "MM\u0000*" -> "tiff"
      else -> "unknown"
    }
  }

  /**
   * Decodes downloaded [bytes] once. Decoding never gets better on a retry, so a failure is final: it is logged as one
   * line with the reason (WARN for an unsupported format or broken data, ERROR for anything unexpected) and counted
   * in `queemporium_images_not_read_total`; the result is then `null`. [read] is replaced only in tests.
   */
  internal fun decodeImage(
    bytes: ByteArray,
    url: String,
    source: Source,
    read: (InputStream) -> BufferedImage? = { ImageIO.read(it) }
  ): BufferedImage? {
    val format = detectImageFormat(bytes)
    val input = if (format == "webp") bytes.copyOf(bytes.size + WEBP_TAIL_PADDING) else bytes
    val image = try {
      read(ByteArrayInputStream(input))
    } catch (e: IOException) {
      LOG.warn("Skipping image $url: $format data is truncated or corrupt (${bytes.size} bytes)", e)
      BotMetrics.imageNotRead(source.tag, BotMetrics.ImageNotRead.CORRUPT, format)
      return null
    } catch (e: RuntimeException) {
      LOG.error("Skipping image $url: unexpected error while decoding $format data (${bytes.size} bytes)", e)
      BotMetrics.imageNotRead(source.tag, BotMetrics.ImageNotRead.UNEXPECTED, format)
      return null
    }
    if (image == null) {
      LOG.warn("Skipping image $url: unsupported format $format (${bytes.size} bytes), no image reader for it")
      BotMetrics.imageNotRead(source.tag, BotMetrics.ImageNotRead.UNSUPPORTED_FORMAT, format)
    }
    return image
  }

  /**
   * Downloads the whole content, retrying network errors (each attempt opens a new stream with [open], which gets the
   * attempt number from 1). Only the final failure is logged, once.
   */
  private suspend fun downloadRepeatedly(url: String, source: Source, open: (attempt: Int) -> InputStream): ByteArray? {
    var lastError: Exception? = null
    for (attempt in 1..STANDARD_ATTEMPTS) {
      try {
        return DOWNLOAD_SEMAPHORE.withPermit { open(attempt).use { it.readBytes() } }
      } catch (e: IOException) {
        lastError = e
      } catch (e: ExecutionException) {
        lastError = e
      }
      LOG.debug("Attempt {}/{} to download {} failed: {}", attempt, STANDARD_ATTEMPTS, url, lastError.toString())
    }
    LOG.error("Can't download image $url after $STANDARD_ATTEMPTS attempts", lastError)
    BotMetrics.imageNotRead(source.tag, BotMetrics.ImageNotRead.DOWNLOAD, "unknown")
    return null
  }

  private suspend fun readImageFromUrl(url: String): Pair<BufferedImage, Size>? {
    val bytes = downloadRepeatedly(url, Source.EMBED) { URL(url).openStream() } ?: return null
    val image = DOWNLOAD_SEMAPHORE.withPermit { decodeImage(bytes, url, Source.EMBED) } ?: return null
    return image to Size(image.width, image.height)
  }

  suspend fun readImageFromUrl(url: String, compressSize: CompressSize?): Pair<BufferedImage, Size>? {
    return readImageFromUrl(url)?.let { (image, size) ->
      if (compressSize == null) {
        image to size
      } else {
        val scaledSize = compressSize.getScaledSize(size)
        Thumbnails.of(image).size(scaledSize.width, scaledSize.height).asBufferedImage() to size
      }
    }
  }

  suspend fun readImageFromAttachment(
    attachment: Attachment,
    compressSize: CompressSize?
  ): Pair<BufferedImage, AdditionalImageInfo>? {
    val okHttpClient = OkHttpClient()
    val originalSize = Size(attachment.width, attachment.height)
    val size = compressSize?.getScaledSize(originalSize) ?: originalSize
    val bytes = downloadRepeatedly(attachment.url, Source.ATTACHMENT) { attempt ->
      // every next attempt waits longer
      val client = object : OkHttpClient() {
        override fun newBuilder(): Builder {
          return Builder()
            .connectTimeout(Duration.ofMillis(okHttpClient.connectTimeoutMillis.toLong() * attempt))
            .readTimeout(Duration.ofMillis(okHttpClient.readTimeoutMillis.toLong() * attempt))
            .callTimeout(Duration.ofMillis(okHttpClient.callTimeoutMillis.toLong() * attempt))
            .writeTimeout(Duration.ofMillis(okHttpClient.writeTimeoutMillis.toLong() * attempt))
        }
      }
      val proxy = attachment.proxy.withClient(client) as AttachmentProxy
      if (compressSize == null) proxy.download().get() else proxy.download(size.width, size.height).get()
    } ?: return null
    val image = DOWNLOAD_SEMAPHORE.withPermit { decodeImage(bytes, attachment.url, Source.ATTACHMENT) } ?: return null
    return image to AdditionalImageInfo(attachment.fileName, attachment.isSpoiler, originalSize.width, originalSize.height)
  }
}
