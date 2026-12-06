package com.fvlaenix.queemporium.commands.advent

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
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class AdventCommandIntegrationTest : BaseKoinTest() {

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with custom year parameter`() = testBot {
    val startTime = Instant.parse("2025-01-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          // Posted during 2024, i.e. inside the 01-12-2023 .. 01-12-2024 window of `year:2024`, but outside of the
          // default window of 2025 (01-12-2024 .. 01-12-2025) the clock points to.
          adventMessage(author = "alice", text = "Message from 2024", reactions = 1)
          adventMessage(author = "alice", text = "Message from 2024 v2", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.hours.inWholeMilliseconds),
        interval = 1.hours,
        count = 2,
        year = 2024
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(2)
      }
    }

    scenario {
      advent.revealAllEntries()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test year parameter selects the window of messages`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }
    val startTime = Instant.parse("2025-01-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Message from 2024", reactions = 1)
          adventMessage(author = "alice", text = "Message from 2024 v2", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      // The clock is in 2025, so by default the window is 01-12-2024 .. 01-12-2025 where there is nothing yet.
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.hours.inWholeMilliseconds),
        interval = 1.hours,
        count = 2,
        expectError = "Requested 2 messages but only found 0 messages with reactions"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with exact minimum count of 2`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "First message", reactions = 1)
          adventMessage(author = "alice", text = "Second message", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime,
        interval = 1.days,
        count = AdventCommand.MIN_COUNT
      )
    }

    scenario {
      advent.revealAllEntries()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with entries in different channels`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      user("bob")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "General message", reactions = 1)
        }
        channel("random") {
          adventMessage(author = "bob", text = "Random message", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.hours.inWholeMilliseconds),
        interval = 2.hours,
        count = 2
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(2)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)

      advent.expectQueue {
        revealedCount(1)
        unrevealedCount(1)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "random", 0).id)

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test source channel parameter limits the top to one channel`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(4)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "General small", reactions = 1)
          adventMessage(author = "alice", text = "General big", reactions = 2)
        }
        channel("random") {
          // The most popular messages are elsewhere and must be ignored.
          adventMessage(author = "alice", text = "Random popular", reactions = 3)
          adventMessage(author = "alice", text = "Random most popular", reactions = 4)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = "02-12-2024-00:00",
        finish = "03-12-2024-00:00",
        count = 2,
        sourceChannelId = "general"
      )
    }

    scenario {
      expect("only messages of #general are scheduled") {
        val ids = koin.get<AdventDataConnector>().getAdvents().sortedBy { it.epoch }.map { it.messageId }
        assertEquals(listOf(message("test-guild", "general", 0).id, message("test-guild", "general", 1).id), ids)
        assertTrue(
          koin.get<AdventDataConnector>().getAdvents().all { it.messageDescription.contains("in #general") },
          "Announcements should name the source channel"
        )
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with very short intervals`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(3)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Quick 1", reactions = 1)
          adventMessage(author = "alice", text = "Quick 2", reactions = 2)
          adventMessage(author = "alice", text = "Quick 3", reactions = 3)
        }
        channel("advent-reveals")
      }
    }

    setup {
      // One minute is the finest step the command can express (dates are dd-MM-yyyy-HH:mm).
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime,
        interval = 1.minutes,
        count = 3
      )
    }

    scenario {
      advent.revealAllEntries()

      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(0)
      }

      expect("all messages revealed quickly") {
        // 3 announcements + 3 forwards
        messageSentCount(6)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent handles entry revealing when bot restarts`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Persistent", reactions = 1)
          adventMessage(author = "alice", text = "Persistent 2", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.hours.inWholeMilliseconds),
        interval = 1.hours,
        count = 2
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(2)
      }
    }

    scenario {
      // The queue lives in the database: a restarted loop (ReadyEvent) picks it up where it was.
      advent.restartAdventLoop()

      advent.advanceToNextReveal()

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)

      advent.expectQueue {
        revealedCount(1)
        unrevealedCount(1)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with long duration intervals`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Week 1", reactions = 1)
          adventMessage(author = "alice", text = "Week 2", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(7.days.inWholeMilliseconds),
        interval = 7.days,
        count = 2
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(2)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectQueue {
        revealedCount(1)
        unrevealedCount(1)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test post-right-now posts next entry immediately`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }
      user("alice")
      adventVoters(3)

      guild("test-guild") {
        channel("general") {
          adventMessage(author = "alice", text = "Day 1 content", reactions = 1)
          adventMessage(author = "alice", text = "Day 2 content", reactions = 2)
          adventMessage(author = "alice", text = "Day 3 content", reactions = 3)
        }
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(10.days.inWholeMilliseconds),
        interval = 1.days,
        count = 3
      )

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(3)
      }
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(1)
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
  fun `test post-right-now with no advent configured`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }

    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }

      guild("test-guild") {
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      expect("error message sent") {
        val answers = answerService!!.answers
        val errorMessage = answers.find { it.text.contains("Advent is not configured") }
        assertTrue(errorMessage != null, "Should send error message when advent not configured")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test list shows all unrevealed entries`() = testBot {
    val startTime = Instant.parse("2024-12-01T00:00:00Z")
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
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.plusMillis(1.days.inWholeMilliseconds),
        interval = 1.days,
        count = 3
      )
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_LIST)
      awaitAll()

      expect("list response contains all entries") {
        val answers = answerService!!.answers
        val listMessage = answers.find { it.text.contains("Advent queue") }
        assertTrue(listMessage != null, "Should send list message")
        assertTrue(listMessage!!.text.contains("#1"), "Should contain entry #1")
        assertTrue(listMessage.text.contains("#2"), "Should contain entry #2")
        assertTrue(listMessage.text.contains("#3"), "Should contain entry #3")
        assertTrue(listMessage.text.contains("UTC"), "Should contain UTC timezone")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test list with no advent configured`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }

    val startTime = Instant.parse("2024-12-01T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin") { isBot(false) }

      guild("test-guild") {
        channel("advent-reveals")
        addAdmin("admin")
      }
    }

    scenario {
      sendMessage("test-guild", "advent-reveals", "admin", AdventCommand.COMMAND_LIST)
      awaitAll()

      expect("error message sent") {
        val answers = answerService!!.answers
        val errorMessage = answers.find { it.text.contains("Advent is not configured") }
        assertTrue(errorMessage != null, "Should send error message when advent not configured")
      }
    }
  }
}
