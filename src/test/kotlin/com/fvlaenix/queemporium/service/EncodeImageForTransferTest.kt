package com.fvlaenix.queemporium.service

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class EncodeImageForTransferTest {
  private val fileNames = listOf(
    "image.png",
    "image.jpg",
    "/media/HYI0jZHbwAAsYaC.jpg?name=orig",
    "/media/HYQivw1WgAArgc2.png?name=orig",
    "/media/HYGJ4UQb0AEjoRx?format=webp&name=large",
    "/tweet_video/HYPMBqtX0AAsTW9.webp",
    "/s_p/abc/sddefault.jpg?sqp=CJSq=&rs=AOn4&v=1&days_since_epoch=2",
    "no-extension",
  )

  @Test
  fun `encoded bytes are always readable`() {
    val source = BufferedImage(8, 6, BufferedImage.TYPE_INT_RGB)
    for (fileName in fileNames) {
      val decoded = ImageIO.read(ByteArrayInputStream(encodeImageForTransfer(source, fileName)))
      assertNotNull(decoded, "decoded image for $fileName")
      assertEquals(8, decoded.width, fileName)
      assertEquals(6, decoded.height, fileName)
    }
  }
}
