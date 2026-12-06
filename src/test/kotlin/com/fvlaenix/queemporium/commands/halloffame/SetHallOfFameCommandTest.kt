package com.fvlaenix.queemporium.commands.halloffame

import com.fvlaenix.queemporium.database.HallOfFameConnector
import com.fvlaenix.queemporium.database.HallOfFameInfo
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.BotTestContext
import com.fvlaenix.queemporium.testing.dsl.testBot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `/shogun-sama set-hall-of-fame`, driven by [com.fvlaenix.queemporium.testing.dsl.HallOfFameDsl.configureViaCommand]. */
class SetHallOfFameCommandTest : BaseKoinTest() {

  private fun BotTestContext.fixture() {
    withVirtualTime(Instant.parse("2026-01-10T10:00:00Z"))
    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      user("alice")
      guild("test-guild") {
        member("admin", isAdmin = true)
        member("alice")
        channel("general") {
          message(author = "alice", text = "candidate message")
        }
        channel("hof")
        channel("other-hof")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `configures the channel and threshold and reports success`() = testBot {
    fixture()

    setup {
      val result = hallOfFame.configureViaCommand("test-guild", "hof", threshold = 7)

      assertTrue(result.replies.any { it.contains("No candidate messages found") }, "replies: ${result.replies}")
      val info = kotlinx.coroutines.runBlocking { hallOfFameConnector.getHallOfFameInfo(guild("test-guild").id) }
      assertEquals(HallOfFameInfo(guild("test-guild").id, channel("test-guild", "hof").id, 7), info)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `accepts a channel id and the command may be typed in another channel`() = testBot {
    fixture()

    setup {
      hallOfFame.configureViaCommand("test-guild", "other-hof", threshold = 3, commandChannelId = "general")
    }

    scenario {
      expect("the configured channel is the one named in the command, not the one it was typed in") {
        val info = koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id)
        assertEquals(channel("test-guild", "other-hof").id, info?.channelId)
        assertEquals(3, info?.threshold)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `configuring again replaces the previous configuration`() = testBot {
    fixture()

    setup {
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3)
      hallOfFame.configureViaCommand("test-guild", "other-hof", threshold = 9)
    }

    scenario {
      expect("the last command wins") {
        val info = koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id)
        assertEquals(HallOfFameInfo(guild("test-guild").id, channel("test-guild", "other-hof").id, 9), info)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `works as a step of a scenario too`() = testBot {
    fixture()

    scenario {
      val result = hallOfFame.configureViaCommand("test-guild", "hof", threshold = 4)
      expect("the result is filled in when the step has run") {
        assertTrue(result.replies.any { it.contains("Hall of Fame configured successfully") }, "${result.replies}")
        assertEquals(4, koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id)?.threshold)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `rejects a threshold that is not a positive number`() = testBot {
    fixture()

    setup {
      val problem = "Threshold must be a positive number!"
      hallOfFame.configureViaCommand("test-guild", "hof", arguments = "0 this-channel", expectError = problem)
      hallOfFame.configureViaCommand("test-guild", "hof", arguments = "-5 this-channel", expectError = problem)
      hallOfFame.configureViaCommand("test-guild", "hof", arguments = "many this-channel", expectError = problem)
    }

    scenario {
      expect("nothing was configured") {
        assertNull(koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id))
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `rejects malformed arguments and unknown channels`() = testBot {
    fixture()

    setup {
      hallOfFame.configureViaCommand(
        "test-guild", "hof", arguments = "5",
        expectError = "Format: /shogun-sama set-hall-of-fame <threshold> (this-channel|<channelId>)"
      )
      hallOfFame.configureViaCommand(
        "test-guild", "hof", arguments = "5 this-channel extra",
        expectError = "Format: /shogun-sama set-hall-of-fame"
      )
      hallOfFame.configureViaCommand(
        "test-guild", "hof", arguments = "5 999999999999999999",
        expectError = "Channel 999999999999999999 not found!"
      )
      // A name or a mention instead of an id used to crash the handler (NumberFormatException) and left no reply.
      hallOfFame.configureViaCommand(
        "test-guild", "hof", arguments = "5 no-such-channel",
        expectError = "Channel no-such-channel not found!"
      )
      hallOfFame.configureViaCommand(
        "test-guild", "hof", arguments = "5 #hof",
        expectError = "Channel #hof not found!"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `a failed command keeps the previous configuration`() = testBot {
    fixture()

    setup {
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 6)
      hallOfFame.configureViaCommand("test-guild", "other-hof", arguments = "0 this-channel", expectError = "positive number")
    }

    scenario {
      expect("the earlier configuration is intact") {
        val info = koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id)
        assertEquals(HallOfFameInfo(guild("test-guild").id, channel("test-guild", "hof").id, 6), info)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `only admins can configure Hall of Fame`() = testBot {
    fixture()

    setup {
      hallOfFame.configureViaCommand(
        "test-guild", "hof", threshold = 5, adminUserId = "alice",
        expectError = "Pathetic, only admins can use this!"
      )
    }

    scenario {
      expect("nothing was configured") {
        assertNull(koin.get<HallOfFameConnector>().getHallOfFameInfo(guild("test-guild").id))
      }
    }
  }
}
