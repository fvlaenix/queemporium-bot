package com.fvlaenix.queemporium.commands.halloffame

import com.fvlaenix.queemporium.database.HallOfFameConnector
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.MessageOrder
import com.fvlaenix.queemporium.testing.dsl.testBot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

class HallOfFameOldestCommandTest : BaseKoinTest() {

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `oldest command approves backlog immediately with hour-based duration`() = testBot {
    withVirtualTime(Instant.parse("2026-01-10T10:00:00Z"))

    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      user("alice")

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          message(author = "alice", text = "candidate message")
        }
        channel("hof")
      }
    }

    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", messageIndex = 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }

    scenario {
      val guild = guild("test-guild")
      val candidate = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      advanceTime(1.hours)
      awaitAll()

      sendMessage("test-guild", "hof", "admin", "/shogun-sama hall-of-fame oldest 12h")
      awaitAll()

      expect("oldest command keeps hour precision in response") {
        val backlogReply = answerService?.answers
          ?.lastOrNull { it.text.contains("Backlog approved!") }
          ?: throw AssertionError("Expected backlog approval reply")
        if (!backlogReply.text.contains("12 hours")) {
          throw AssertionError("Expected hour-based duration in reply, got: ${backlogReply.text}")
        }
      }

      hallOfFame.expectQueued(candidate, isSent = false)

      advanceTime(6.hours)
      awaitAll()
      hallOfFame.expectQueued(candidate, isSent = true)
    }
  }
  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `oldest command asks to configure Hall of Fame first`() = testBot {
    withVirtualTime(Instant.parse("2026-01-10T10:00:00Z"))

    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("hof")
      }
    }

    scenario {
      hallOfFame.approveBacklogViaCommand("test-guild", "hof", "7d", expectError = "Hall of Fame is not configured")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `oldest command approves the backlog through the DSL and rejects a bad duration`() = testBot {
    withVirtualTime(Instant.parse("2026-01-10T10:00:00Z"))

    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      user("alice")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          message(author = "alice", text = "candidate message")
        }
        channel("hof")
      }
    }

    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", messageIndex = 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3)
    }

    scenario {
      val candidate = message(channel(guild("test-guild"), "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.approveBacklogViaCommand("test-guild", "hof", "soon", expectError = "Invalid duration format: soon")
      // checked right away: scenario expectations run only after the whole block has been built
      assertNull(koin.get<HallOfFameConnector>().getMessage(candidate.id), "a rejected command queues nothing")

      hallOfFame.approveBacklogViaCommand("test-guild", "hof", "1w")
    }

    scenario {
      hallOfFame.expectQueued(message("test-guild", "general", 0), isSent = false)
    }
  }
}
