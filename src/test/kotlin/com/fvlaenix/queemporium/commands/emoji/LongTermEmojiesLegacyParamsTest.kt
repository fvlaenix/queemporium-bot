package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.configuration.commands.DeprecatedParams
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.mock.TestEmoji
import com.fvlaenix.queemporium.mock.TestMessage
import com.fvlaenix.queemporium.testing.log.expectLogs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * The scanner is configured from the params of a YAML that still has the removed thresholds, with values that
 * would have made the old scan skip everything: the scan result must not depend on them.
 */
class LongTermEmojiesLegacyParamsTest : BaseEmojiStoreCommandTest() {

  override fun getFeatureKeysForTest(): Array<String> =
    arrayOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.LONG_TERM_EMOJI)

  override var autoStartEnvironment: Boolean = false

  override fun featureParams() = mapOf(
    FeatureKeys.LONG_TERM_EMOJI to buildJsonObject {
      put("distanceInDays", 7)
      put("isShuffle", false)
      put("emojisThreshold", 4)
      put("guildThreshold", 1_000_000)
      put("channelThreshold", 1_000_000)
      put("messageThreshold", 1_000_000)
    }
  )

  @Test
  fun `long term scan ignores the removed thresholds`() {
    expectLogs {
      warn(DeprecatedParams::class.java.name, count = 3, messageContains = FeatureKeys.LONG_TERM_EMOJI)
    }
    val now = OffsetDateTime.now()
    val messages = (1..5).map { daysAgo ->
      val message = env.sendMessage(
        defaultGuildName,
        defaultGeneralChannelName,
        testUsers[0],
        "Historical message $daysAgo",
        emptyList(),
        now.minus(daysAgo.toLong(), ChronoUnit.DAYS)
      ).complete(true)!! as TestMessage
      listOf("👍" to listOf(1, 2), "❤️" to listOf(0, 3)).forEach { (emojiName, userIndices) ->
        userIndices.forEach { message.addReaction(TestEmoji(emojiName), testUsers[it]) }
      }
      env.awaitAll()
      message
    }

    startEnvironment()
    env.awaitAll()

    runWithScenario {
      messages.forEach { message -> reactions.expectCount(message, 4) }
    }
  }
}
