package com.fvlaenix.queemporium.grpc

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.metrics.MetricsServer
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.DuplicateImageServiceImpl
import com.fvlaenix.queemporium.testing.log.expectLogs
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every attempt of a call to the duplicate images service is counted with its gRPC status and timed. */
class DuplicateImageMetricsTest : BaseGrpcTest() {
  private lateinit var metrics: MetricsServer
  private var service: DuplicateImageServiceImpl? = null

  override fun getFeaturesForTest(): Array<String> = arrayOf(FeatureKeys.ONLINE_COMPARE, FeatureKeys.MESSAGES_STORE)

  @BeforeEach
  fun startMetrics() {
    metrics = MetricsServer(MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")).start()
  }

  @AfterEach
  fun stopMetrics() {
    service?.close()
    metrics.close()
  }

  private fun createService() = DuplicateImageServiceImpl(duplicateServiceConfig(serverPort).copy(maxAttempts = 3))
    .also { service = it }

  private fun calls(method: String, status: String): Double =
    metrics.registry.find("queemporium_duplicate_image_requests_total").tags("method", method, "status", status)
      .counter()?.count() ?: 0.0

  private val deleteData = listOf(DuplicateImageService.DeleteImageData("message", 0))

  @Test
  fun `successful calls are counted and timed`(): Unit = runBlocking {
    val service = createService()

    service.deleteImage(deleteData)
    service.deleteImage(deleteData)

    assertEquals(2.0, calls("delete_image", "OK"))
    val timer = metrics.registry.find("queemporium_duplicate_image_request_duration_seconds")
      .tag("method", "delete_image")
      .timer()
    assertEquals(2L, timer?.count())
    val line = "queemporium_duplicate_image_requests_total{method=\"delete_image\",status=\"OK\"} 2.0"
    assertTrue(metrics.registry.scrape().contains(line))
  }

  @Test
  fun `failed attempts are counted by gRPC status`(): Unit = runBlocking {
    expectLogs {
      warn("com.fvlaenix.queemporium.utils.ChannelUtils", count = 2)
    }
    val service = createService()
    simulateServerUnavailable()

    assertThrows<StatusException> { service.deleteImage(deleteData) }

    assertEquals(3.0, calls("delete_image", "UNAVAILABLE"), "every attempt is counted, retries included")
    assertEquals(0.0, calls("delete_image", "OK"))
  }
}
