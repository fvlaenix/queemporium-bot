package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.configuration.commands.DeprecatedParams
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.testBot
import com.fvlaenix.queemporium.testing.log.expectLogs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours

/**
 * The online scanner is configured from the params of a YAML that still has the removed thresholds, with values that
 * would have made the old scan skip everything: reactions must still reach the Hall of Fame.
 */
class OnlineEmojiesLegacyParamsTest : BaseKoinTest() {

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `online emoji scanner ignores the removed thresholds`() = testBot {
    withVirtualTime(Instant.now())

    before {
      enableFeatures(FeatureKeys.MESSAGES_STORE)
      enableFeature(FeatureKeys.ONLINE_EMOJI, buildJsonObject {
        put("distanceInDays", 7)
        put("emojisThreshold", 10)
        put("guildThreshold", 1_000_000)
        put("channelThreshold", 1_000_000)
        put("messageThreshold", 1_000_000)
      })
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)

      user("admin")
      user("alice") { name("Alice") }
      user("user1") { name("User1") }
      user("user2") { name("User2") }
      user("user3") { name("User3") }

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          message(author = "alice", text = "Amazing post!")
        }
        channel("hof")
      }
    }

    scenario {
      expectLogs {
        warn(DeprecatedParams::class.java.name, count = 3, messageContains = FeatureKeys.ONLINE_EMOJI)
      }
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")

      advanceTime(12.hours)
      awaitAll()

      addReaction("test-guild", "general", 0, "⭐", "user1")
      awaitAll()
      addReaction("test-guild", "general", 0, "⭐", "user2")
      awaitAll()
      addReaction("test-guild", "general", 0, "⭐", "user3")
      awaitAll()

      advanceTime(9.hours)
      awaitAll()

      expect("should send hall of fame message") {
        val messages = (answerService as com.fvlaenix.queemporium.service.MockAnswerService).answers
          .filter { it.text.contains("reactions") }
        if (messages.isEmpty()) {
          throw AssertionError("Expected Hall of Fame message, got none")
        }
      }
    }
  }
}
