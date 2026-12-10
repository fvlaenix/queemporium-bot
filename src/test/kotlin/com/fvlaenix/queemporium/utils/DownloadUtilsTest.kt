package com.fvlaenix.queemporium.utils

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.database.CompressSize
import com.fvlaenix.queemporium.metrics.MetricsServer
import com.fvlaenix.queemporium.testing.log.LogLevelTestExtension
import com.fvlaenix.queemporium.testing.log.expectLogs
import com.fvlaenix.queemporium.utils.DownloadUtils.Source
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.utils.AttachmentProxy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Reading images of messages (QUEEMPORIUM-38). Fixtures in `src/test/resources/images/download`, 64x48, made locally:
 * - `webp-complete.webp`: lossy WebP written by libwebp (Pillow, quality 90);
 * - `webp-tight-bitstream.png`: the same picture with the 2 trailing bytes of the VP8 bitstream cut off (RIFF and chunk
 *   sizes fixed). libwebp (`dwebp`) decodes it into exactly the same pixels, TwelveMonkeys throws `EOFException`;
 *   named `.png` like the files from Twitter;
 * - `webp-truncated.png`: the first half of `webp-complete.webp`, really broken;
 * - `png-truncated.png`: a PNG without its last 40 bytes;
 * - `apng.png`, `webp-animated.webp`: two frames each;
 * - `avif.avif`: AVIF from Pillow; `jpeg-named-png.png`: JPEG content under a `.png` name.
 */
@ExtendWith(LogLevelTestExtension::class)
class DownloadUtilsTest {
  private val logger = "com.fvlaenix.queemporium.utils.DownloadUtils"
  private lateinit var metrics: MetricsServer

  @BeforeEach
  fun startMetrics() {
    metrics = MetricsServer(MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")).start()
  }

  @AfterEach
  fun stopMetrics() {
    metrics.close()
  }

  private fun fixture(name: String): ByteArray =
    requireNotNull(DownloadUtilsTest::class.java.getResourceAsStream("/images/download/$name")) { name }
      .use { it.readBytes() }

  private fun notRead(source: String, reason: String, format: String): Double? =
    metrics.registry.find("queemporium_images_not_read_total")
      .tags("source", source, "reason", reason, "format", format)
      .counter()?.count()

  private fun assertSamePixels(expected: BufferedImage, actual: BufferedImage) {
    assertEquals(expected.width, actual.width)
    assertEquals(expected.height, actual.height)
    for (y in 0 until expected.height) {
      for (x in 0 until expected.width) {
        assertEquals(expected.getRGB(x, y), actual.getRGB(x, y), "pixel $x,$y")
      }
    }
  }

  private fun attachment(fileName: String, download: () -> CompletableFuture<InputStream>): Pair<Message.Attachment, AttachmentProxy> {
    val attachment = mockk<Message.Attachment>()
    every { attachment.fileName } returns fileName
    every { attachment.isSpoiler } returns false
    every { attachment.width } returns 64
    every { attachment.height } returns 48
    every { attachment.url } returns "https://cdn.example.com/attachments/$fileName"
    val proxy = mockk<AttachmentProxy>()
    every { attachment.proxy } returns proxy
    every { proxy.withClient(any()) } returns proxy
    every { proxy.download() } answers { download() }
    every { proxy.download(any(), any()) } answers { download() }
    return attachment to proxy
  }

  private fun bytesOf(content: ByteArray): CompletableFuture<InputStream> =
    CompletableFuture.completedFuture(ByteArrayInputStream(content))

  private fun networkError(): CompletableFuture<InputStream> =
    CompletableFuture.failedFuture(UncheckedIOException(IOException("Connection reset")))

  @Test
  fun `format is taken from the content, not from the name`() {
    assertEquals("webp", DownloadUtils.detectImageFormat(fixture("webp-tight-bitstream.png")))
    assertEquals("webp", DownloadUtils.detectImageFormat(fixture("webp-animated.webp")))
    assertEquals("jpeg", DownloadUtils.detectImageFormat(fixture("jpeg-named-png.png")))
    assertEquals("png", DownloadUtils.detectImageFormat(fixture("apng.png")))
    assertEquals("avif", DownloadUtils.detectImageFormat(fixture("avif.avif")))
    val heic = byteArrayOf(0, 0, 0, 24) + "ftypheic\u0000\u0000\u0000\u0000mif1heic".toByteArray(Charsets.ISO_8859_1)
    assertEquals("heic", DownloadUtils.detectImageFormat(heic))
    assertEquals("gif", DownloadUtils.detectImageFormat("GIF89a".toByteArray()))
    assertEquals("unknown", DownloadUtils.detectImageFormat("<html>Not found</html>".toByteArray()))
    assertEquals("unknown", DownloadUtils.detectImageFormat(ByteArray(0)))
  }

  @Test
  fun `WebP whose bitstream ends at the end of the file is decoded like libwebp does`() {
    val tight = fixture("webp-tight-bitstream.png")
    // the bug from production: the plain ImageIO read fails on a file every browser shows
    assertThrows<EOFException> { ImageIO.read(ByteArrayInputStream(tight)) }

    val image = assertNotNull(DownloadUtils.decodeImage(tight, "https://cdn.example.com/a.png", Source.ATTACHMENT))
    val complete = assertNotNull(ImageIO.read(ByteArrayInputStream(fixture("webp-complete.webp"))))
    assertSamePixels(complete, image)
  }

  @Test
  fun `padding does not change images that were readable before`() {
    for (name in listOf("webp-complete.webp", "webp-animated.webp")) {
      val bytes = fixture(name)
      val plain = assertNotNull(ImageIO.read(ByteArrayInputStream(bytes)), name)
      assertSamePixels(plain, assertNotNull(DownloadUtils.decodeImage(bytes, name, Source.EMBED), name))
    }
  }

  @Test
  fun `animated PNG, animated WebP and JPEG named png are read`() {
    for (name in listOf("apng.png", "webp-animated.webp", "jpeg-named-png.png")) {
      val image = assertNotNull(DownloadUtils.decodeImage(fixture(name), name, Source.ATTACHMENT), name)
      assertEquals(64, image.width, name)
      assertEquals(48, image.height, name)
    }
  }

  @Test
  fun `truncated WebP is skipped with one warning`() {
    expectLogs { warn(logger, count = 1, messageContains = "webp data is truncated or corrupt") }
    assertNull(DownloadUtils.decodeImage(fixture("webp-truncated.png"), "https://cdn.example.com/b.png", Source.ATTACHMENT))
    assertEquals(1.0, notRead("attachment", "corrupt", "webp"))
  }

  @Test
  fun `truncated PNG is skipped with one warning`() {
    expectLogs { warn(logger, count = 1, messageContains = "png data is truncated or corrupt") }
    assertNull(DownloadUtils.decodeImage(fixture("png-truncated.png"), "https://cdn.example.com/c.png", Source.EMBED))
    assertEquals(1.0, notRead("embed", "corrupt", "png"))
  }

  @Test
  fun `AVIF is skipped as an unsupported format`() {
    expectLogs { warn(logger, count = 1, messageContains = "unsupported format avif") }
    assertNull(DownloadUtils.decodeImage(fixture("avif.avif"), "https://example.com/v.avif?name=orig", Source.EMBED))
    assertEquals(1.0, notRead("embed", "unsupported_format", "avif"))
  }

  @Test
  fun `an unexpected decoder failure is an error`() {
    expectLogs { error(logger, count = 1, messageContains = "unexpected error while decoding png") }
    val result = DownloadUtils.decodeImage(fixture("apng.png"), "https://cdn.example.com/d.png", Source.ATTACHMENT) {
      throw IllegalStateException("decoder bug")
    }
    assertNull(result)
    assertEquals(1.0, notRead("attachment", "unexpected", "png"))
  }

  @Test
  fun `an attachment that can't be decoded is downloaded once`() = runBlocking {
    expectLogs { warn(logger, count = 1, messageContains = "webp data is truncated or corrupt") }
    val (attachment, proxy) = attachment("HZF1bJfWkAAlZeT.png") { bytesOf(fixture("webp-truncated.png")) }

    assertNull(DownloadUtils.readImageFromAttachment(attachment, CompressSize(width = 32, height = null)))
    verify(exactly = 1) { proxy.download(any(), any()) }
    assertEquals(1.0, notRead("attachment", "corrupt", "webp"))
  }

  @Test
  fun `a WebP attachment named png is read`() = runBlocking {
    val (attachment, _) = attachment("HZF1bJfWkAAlZeT.png") { bytesOf(fixture("webp-tight-bitstream.png")) }

    val (image, info) = assertNotNull(DownloadUtils.readImageFromAttachment(attachment, null))
    assertEquals(64, image.width)
    assertEquals("HZF1bJfWkAAlZeT.png", info.fileName)
  }

  @Test
  fun `network errors of an attachment are retried silently`() = runBlocking {
    var calls = 0
    val (attachment, proxy) = attachment("ok.png") {
      if (++calls <= 2) networkError() else bytesOf(fixture("apng.png"))
    }

    assertNotNull(DownloadUtils.readImageFromAttachment(attachment, CompressSize(width = 32, height = null)))
    verify(exactly = 3) { proxy.download(any(), any()) }
  }

  @Test
  fun `an attachment that never downloads gives one error after all attempts`() = runBlocking {
    expectLogs { error(logger, count = 1, messageContains = "Can't download image https://cdn.example.com/attachments/gone.png") }
    val (attachment, proxy) = attachment("gone.png") { networkError() }

    assertNull(DownloadUtils.readImageFromAttachment(attachment, null))
    verify(exactly = 6) { proxy.download() }
    assertEquals(1.0, notRead("attachment", "download", "unknown"))
  }

  @Test
  fun `an embed in an unsupported format is downloaded once and skipped`(@TempDir dir: Path) = runBlocking {
    expectLogs { warn(logger, count = 1, messageContains = "unsupported format avif") }
    val file = dir.resolve("HZDk8PwXMAAI3JV.avif").also { Files.write(it, fixture("avif.avif")) }

    assertNull(DownloadUtils.readImageFromUrl(file.toUri().toString(), CompressSize(width = 32, height = null)))
    assertEquals(1.0, notRead("embed", "unsupported_format", "avif"))
  }

  @Test
  fun `an embed is read and scaled`(@TempDir dir: Path) = runBlocking {
    val file = dir.resolve("photo.png").also { Files.write(it, fixture("webp-tight-bitstream.png")) }

    val (image, size) = assertNotNull(DownloadUtils.readImageFromUrl(file.toUri().toString(), CompressSize(width = 32, height = null)))
    assertEquals(64, size.width)
    assertEquals(32, image.width)
  }

  @Test
  fun `an embed that never downloads gives one error`(@TempDir dir: Path) = runBlocking {
    expectLogs { error(logger, count = 1, messageContains = "Can't download image") }
    val missing = dir.resolve("missing.png").toUri().toString()

    assertNull(DownloadUtils.readImageFromUrl(missing, null))
    assertEquals(1.0, notRead("embed", "download", "unknown"))
  }
}
