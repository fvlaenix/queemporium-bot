package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.ApplicationConfig
import com.fvlaenix.queemporium.configuration.ConfigEnv
import com.fvlaenix.queemporium.configuration.ConfigSource
import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetricsConfigurationTest {
  private fun load(file: String = "", env: Map<String, String> = emptyMap()): MetricsConfiguration =
    MetricsConfiguration.from(ConfigSource.fromStream(ByteArrayInputStream(file.toByteArray()), env))

  @Test
  fun `defaults need no configuration`() {
    val config = load()
    assertTrue(config.enabled)
    assertEquals(9090, config.port)
    assertEquals("0.0.0.0", config.bindAddress)
  }

  @Test
  fun `values come from the file`() {
    val config = load("metrics.enabled=false\nmetrics.port=9100\nmetrics.bind=127.0.0.1\n")
    assertFalse(config.enabled)
    assertEquals(9100, config.port)
    assertEquals("127.0.0.1", config.bindAddress)
  }

  @Test
  fun `environment overrides the file and blank values are ignored`() {
    val env = mapOf(
      ConfigEnv.METRICS_PORT to "9200",
      ConfigEnv.METRICS_ENABLED to "true",
      ConfigEnv.METRICS_BIND_ADDRESS to " "
    )
    val config = load("metrics.enabled=false\nmetrics.port=9100\nmetrics.bind=127.0.0.1\n", env)
    assertTrue(config.enabled)
    assertEquals(9200, config.port)
    assertEquals("127.0.0.1", config.bindAddress)
  }

  @Test
  fun `invalid values fail with a specific message`() {
    assertThrows<IllegalArgumentException> { load("metrics.port=abc") }
    assertThrows<IllegalArgumentException> { load("metrics.port=70000") }
    val error = assertThrows<IllegalArgumentException> { load("metrics.enabled=maybe") }
    assertTrue(error.message!!.contains("metrics.enabled"))
  }

  @Test
  fun `application config carries the metrics section`() {
    val file = Files.createTempFile("application", ".properties")
    try {
      Files.writeString(file, "metrics.port=9101\n")
      val config = ApplicationConfig.load(mapOf(ConfigEnv.APP_CONFIG_PATH to file.toString()))
      assertEquals(9101, config.metrics.port)
    } finally {
      Files.deleteIfExists(file)
    }
  }
}
