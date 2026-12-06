package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.testing.log.TestLogCapture
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Loads a real YAML file from disk, the way production does (other tests substitute a ready-made object). */
class BotConfigurationLoadTest {
  @TempDir
  lateinit var dir: Path

  private fun yaml(text: String): ApplicationConfig {
    val file = dir.resolve("bot.yaml")
    file.writeText(text)
    return ApplicationConfig(null, file.toString(), null, null, null)
  }

  private val fullYaml = """
    token: "file-token"
    features:
      ping:
        enabled: true
      search:
        enabled: false
      hall-of-fame:
        enabled: true
        params:
          debug: false
          limit: 5
          name: some-name
      without-flag: {}
  """.trimIndent()

  @Test
  fun `reads token features and params from real YAML`() {
    val config = BotConfiguration.load(yaml(fullYaml), env = emptyMap())

    assertEquals("file-token", config.token)
    assertEquals(setOf("ping", "search", "hall-of-fame", "without-flag"), config.features.keys)
    assertTrue(config.features.getValue("ping").enabled)
    assertFalse(config.features.getValue("search").enabled)
    assertTrue(config.features.getValue("ping").params.isEmpty())

    val params = config.features.getValue("hall-of-fame").params
    assertFalse((params["debug"] as JsonPrimitive).boolean)
    assertEquals(5, (params["limit"] as JsonPrimitive).int)
    assertEquals("some-name", (params["name"] as JsonPrimitive).content)
  }

  @Test
  fun `feature without enabled flag is disabled by default`() {
    val config = BotConfiguration.load(yaml(fullYaml), env = emptyMap())
    assertFalse(config.features.getValue("without-flag").enabled)
  }

  @Test
  fun `yaml with token only has no features`() {
    val config = BotConfiguration.load(yaml("token: abc"), env = emptyMap())
    assertEquals("abc", config.token)
    assertTrue(config.features.isEmpty())
  }

  @Test
  fun `environment token has priority over yaml token`() {
    val config = BotConfiguration.load(yaml(fullYaml), env = mapOf(ConfigEnv.BOT_TOKEN to "env-token"))
    assertEquals("env-token", config.token)
    assertEquals(4, config.features.size)
  }

  @Test
  fun `token may be omitted from yaml when set in environment`() {
    val config = BotConfiguration.load(
      yaml("features:\n  ping:\n    enabled: true"),
      env = mapOf(ConfigEnv.BOT_TOKEN to "env-token")
    )
    assertEquals("env-token", config.token)
    assertTrue(config.features.getValue("ping").enabled)
  }

  @Test
  fun `blank environment token is ignored`() {
    val config = BotConfiguration.load(yaml(fullYaml), env = mapOf(ConfigEnv.BOT_TOKEN to "  "))
    assertEquals("file-token", config.token)
  }

  @Test
  fun `fails when token is in neither yaml nor environment`() {
    val e = assertThrows<IllegalArgumentException> {
      BotConfiguration.load(yaml("features: {}"), env = emptyMap())
    }
    assertTrue(e.message!!.contains(ConfigEnv.BOT_TOKEN))
  }

  @Test
  fun `fails when bot path is not set`() {
    assertThrows<IllegalStateException> {
      BotConfiguration.load(ApplicationConfig(null, null, null, null, null), env = emptyMap())
    }
  }

  @Test
  fun `fails with clear error when file is missing`() {
    val config = ApplicationConfig(null, dir.resolve("missing.yaml").toString(), null, null, null)
    val e = assertThrows<Exception> { BotConfiguration.load(config, env = emptyMap()) }
    assertEquals("Can't open bot config file", e.message)
  }

  @Test
  fun `fails with clear error when yaml is malformed`() {
    val e = assertThrows<Exception> { BotConfiguration.load(yaml("token: [unclosed"), env = emptyMap()) }
    assertEquals("Failed to parse bot configuration YAML", e.message)
  }

  @Test
  fun `token is never written to the log`() {
    TestLogCapture.clearCapturedLogs()
    BotConfiguration.load(yaml(fullYaml), env = mapOf(ConfigEnv.BOT_TOKEN to "env-secret-token-value"))
    BotConfiguration.load(yaml(fullYaml), env = emptyMap())

    val logged = TestLogCapture.getCapturedLogs().joinToString("\n") { it.message }
    assertTrue(logged.isNotEmpty())
    assertFalse(logged.contains("env-secret-token-value"))
    assertFalse(logged.contains("file-token"))
  }
}
