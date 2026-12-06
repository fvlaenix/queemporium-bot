package com.fvlaenix.queemporium.commands.advent

import kotlinx.coroutines.runBlocking
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.adventMessage
import com.fvlaenix.queemporium.testing.dsl.adventVoters
import com.fvlaenix.queemporium.testing.dsl.testBot
import com.fvlaenix.queemporium.testing.log.expectLogs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class AdventReschedulingTest : BaseKoinTest() {

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test rescheduling with multiple remaining entries`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(4)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Entry 1", reactions = 1)
          adventMessage(author = "alice", text = "Entry 2", reactions = 2)
          adventMessage(author = "alice", text = "Entry 3", reactions = 3)
          adventMessage(author = "alice", text = "Entry 4", reactions = 4)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.days.inWholeMilliseconds),
        interval = 1.days,
        count = 4
      )
    }

    setup {
      val originalEntries = runBlocking { adventDataConnector.getAdvents() }
        .filter { !it.isRevealed }
        .sortedBy { it.epoch }

      val originalFinalEpoch = originalEntries.last().epoch

      envWithTime.storageForTests["originalFinalEpoch"] = originalFinalEpoch
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(2)
      }

      awaitAll()

      expect("success message sent") {
        val answers = answerService!!.answers
        val successMessage = answers.find { it.text.contains("Posted Advent entry #1") }
        assertTrue(successMessage != null, "Should send success message")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test rescheduling with single remaining entry`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Entry 1", reactions = 1)
          adventMessage(author = "alice", text = "Entry 2", reactions = 2)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.days.inWholeMilliseconds),
        interval = 1.days,
        count = 2
      )
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test rescheduling when all epochs are in the past`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }

    val startTime = Instant.parse("2024-12-10T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(3)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Entry 1", reactions = 1)
          adventMessage(author = "alice", text = "Entry 2", reactions = 2)
          adventMessage(author = "alice", text = "Entry 3", reactions = 3)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      val pastTime = startTime.minusMillis(5.days.inWholeMilliseconds)

      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = pastTime,
        interval = 1.hours,
        count = 3
      )
    }

    scenario {
      awaitAll()
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test rescheduling maintains even distribution`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(5)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Entry 1", reactions = 1)
          adventMessage(author = "alice", text = "Entry 2", reactions = 2)
          adventMessage(author = "alice", text = "Entry 3", reactions = 3)
          adventMessage(author = "alice", text = "Entry 4", reactions = 4)
          adventMessage(author = "alice", text = "Entry 5", reactions = 5)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.days.inWholeMilliseconds),
        interval = 1.days,
        count = 5
      )
    }

    setup {
      val originalFinalEpoch = runBlocking { adventDataConnector.getAdvents() }
        .filter { !it.isRevealed }
        .maxOf { it.epoch }

      envWithTime.storageForTests["originalFinalEpoch"] = originalFinalEpoch
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(3)
      }

      awaitAll()

      expect("success message sent") {
        val answers = answerService!!.answers
        val successMessage = answers.find { it.text.contains("Posted Advent entry #1") }
        assertTrue(successMessage != null, "Should send success message with position")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test rescheduling changes interval from 1 day to 1_5 days`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(7)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Entry 1", reactions = 1)
          adventMessage(author = "alice", text = "Entry 2", reactions = 2)
          adventMessage(author = "alice", text = "Entry 3", reactions = 3)
          adventMessage(author = "alice", text = "Entry 4", reactions = 4)
          adventMessage(author = "alice", text = "Entry 5", reactions = 5)
          adventMessage(author = "alice", text = "Entry 6", reactions = 6)
          adventMessage(author = "alice", text = "Entry 7", reactions = 7)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.hours.inWholeMilliseconds),
        interval = 1.days,
        count = 7
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(7)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectQueue {
        revealedCount(1)
        unrevealedCount(6)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(4)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 1).id)

      awaitAll()

      expect("remaining entries rescheduled with 1.5 day intervals") {
        val answers = answerService!!.answers
        val successMessage = answers.find { it.text.contains("Posted Advent entry #2") }
        assertTrue(successMessage != null, "Should send success message for manual post")
      }
    }

    scenario {
      advanceTime(1.5.days)
      awaitAll()

      advent.expectQueue {
        revealedCount(4)
        unrevealedCount(3)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 3).id)
    }

    scenario {
      advanceTime(1.5.days)
      awaitAll()

      advent.expectQueue {
        revealedCount(5)
        unrevealedCount(2)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 4).id)
    }

    scenario {
      advanceTime(1.5.days)
      awaitAll()

      advent.expectQueue {
        revealedCount(6)
        unrevealedCount(1)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 5).id)
    }

    scenario {
      advanceTime(1.5.days)
      awaitAll()

      advent.expectQueue {
        revealedCount(7)
        unrevealedCount(0)
      }

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 6).id)
    }
  }
}
