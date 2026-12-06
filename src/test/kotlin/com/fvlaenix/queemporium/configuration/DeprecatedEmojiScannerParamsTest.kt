package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.configuration.commands.DeprecatedParams
import com.fvlaenix.queemporium.configuration.commands.LongTermEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.configuration.commands.OnlineEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.features.FeatureRegistry
import com.fvlaenix.queemporium.testing.log.TestLogCapture
import com.fvlaenix.queemporium.testing.log.expectLogs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `guildThreshold`, `channelThreshold` and `messageThreshold` of the emoji scanners stopped doing anything with the
 * removal of `runOverOld`, but production YAML (a Kubernetes Secret) may still contain them: such a file must load,
 * the keys must be reported once as deprecated and their values must not matter.
 */
class DeprecatedEmojiScannerParamsTest {
  @TempDir
  lateinit var dir: Path

  private val legacyYaml = """
    token: "file-token"
    features:
      online-emoji-store:
        enabled: true
        params:
          distanceInDays: 5
          guildThreshold: 2
          channelThreshold: 4
          messageThreshold: 8
          emojisThreshold: 10
      long-term-emoji-store:
        enabled: true
        params:
          distanceInDays: 30
          guildThreshold: 2
          channelThreshold: 4
          messageThreshold: 8
          emojisThreshold: 12
          isShuffle: false
          retryDelaySeconds: 60
  """.trimIndent()

  private val currentYaml = """
    token: "file-token"
    features:
      online-emoji-store:
        enabled: true
        params:
          distanceInDays: 5
          emojisThreshold: 10
      long-term-emoji-store:
        enabled: true
        params:
          distanceInDays: 30
          emojisThreshold: 12
          isShuffle: false
          retryDelaySeconds: 60
  """.trimIndent()

  private fun load(yaml: String): BotConfiguration {
    val file = dir.resolve("bot.yaml")
    file.writeText(yaml)
    return BotConfiguration.load(ApplicationConfig(null, file.toString(), null, null, null), env = emptyMap())
  }

  private fun BotConfiguration.online() =
    OnlineEmojiesStoreCommandConfig.fromParams(features.getValue(FeatureKeys.ONLINE_EMOJI).params)

  private fun BotConfiguration.longTerm() =
    LongTermEmojiesStoreCommandConfig.fromParams(features.getValue(FeatureKeys.LONG_TERM_EMOJI).params)

  private fun assertExpectedConfigs(config: BotConfiguration) {
    val online = config.online()
    assertEquals(5, online.distanceInDays)
    assertEquals(10, online.emojisThreshold)

    val longTerm = config.longTerm()
    assertEquals(30, longTerm.distanceInDays)
    assertEquals(12, longTerm.emojisThreshold)
    assertEquals(false, longTerm.isShuffle)
    assertEquals(60, longTerm.retryDelaySeconds)
  }

  @Test
  fun `old yaml with the removed keys loads and warns once per key and scanner`() {
    expectLogs {
      warn(
        DeprecatedParams::class.java.name,
        count = 3,
        messageContains = "feature '${FeatureKeys.ONLINE_EMOJI}' is deprecated and ignored"
      )
      warn(
        DeprecatedParams::class.java.name,
        count = 3,
        messageContains = "feature '${FeatureKeys.LONG_TERM_EMOJI}' is deprecated and ignored"
      )
    }

    assertExpectedConfigs(load(legacyYaml))
  }

  @Test
  fun `warning names the key but never its value`() {
    expectLogs {
      warn(DeprecatedParams::class.java.name, count = 3)
    }
    val params = load(legacyYaml).features.getValue(FeatureKeys.ONLINE_EMOJI).params
    TestLogCapture.clearCapturedLogs()

    OnlineEmojiesStoreCommandConfig.fromParams(params)

    val messages = TestLogCapture.getWarnAndErrorLogs().map { it.message }
    assertEquals(3, messages.size)
    DeprecatedParams.EMOJI_SCAN_THRESHOLDS.forEach { key ->
      assertTrue(messages.any { it.contains("'$key'") }, "no warning for $key: $messages")
    }
    assertTrue(messages.none { it.contains(": 8") || it.contains("=8") })
  }

  @Test
  fun `new yaml without the removed keys loads without any warning`() {
    // no expectLogs: any WARN or ERROR fails the test
    assertExpectedConfigs(load(currentYaml))
  }

  @Test
  fun `removed keys do not change the resulting configs`() {
    expectLogs {
      warn(DeprecatedParams::class.java.name, count = 6)
    }
    val old = load(legacyYaml)
    val current = load(currentYaml)

    val oldOnline = old.online()
    val newOnline = current.online()
    assertEquals(newOnline.distanceInDays, oldOnline.distanceInDays)
    assertEquals(newOnline.emojisThreshold, oldOnline.emojisThreshold)

    val oldLongTerm = old.longTerm()
    val newLongTerm = current.longTerm()
    assertEquals(newLongTerm.distanceInDays, oldLongTerm.distanceInDays)
    assertEquals(newLongTerm.emojisThreshold, oldLongTerm.emojisThreshold)
    assertEquals(newLongTerm.isShuffle, oldLongTerm.isShuffle)
    assertEquals(newLongTerm.retryDelaySeconds, oldLongTerm.retryDelaySeconds)
  }

  @Test
  fun `values of the removed keys are not validated any more`() {
    expectLogs {
      warn(DeprecatedParams::class.java.name, count = 6)
    }
    val yaml = legacyYaml
      .replace("guildThreshold: 2", "guildThreshold: 0")
      .replace("channelThreshold: 4", "channelThreshold: -1")
      .replace("messageThreshold: 8", "messageThreshold: many")

    // used to fail with "guildThreshold must be positive"
    assertExpectedConfigs(load(yaml))
  }

  @Test
  fun `feature registry builds both scanners from the old params`() {
    expectLogs {
      warn(DeprecatedParams::class.java.name, count = 6)
    }
    val config = load(legacyYaml)
    listOf(FeatureKeys.ONLINE_EMOJI, FeatureKeys.LONG_TERM_EMOJI).forEach { key ->
      val modules = FeatureRegistry.definitions.getValue(key).modules(config.features.getValue(key))
      assertTrue(modules.isNotEmpty())
    }
  }
}
