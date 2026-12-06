package com.fvlaenix.queemporium.commands.advent

import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.ADVENT_FIXTURE_MESSAGE_TIME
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

class AdventCommandTest : BaseKoinTest() {

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent calendar reveals entries on schedule`() = testBot {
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
          adventMessage(author = "alice", text = "Day 1 content", reactions = 1)
          adventMessage(author = "bob", text = "Day 2 content", reactions = 2)
        }
        channel("advent-reveals")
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

      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(2)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectMessagePosted(channel("test-guild", "advent-reveals").id, "Message number 2 from alice with 1 reactions")
      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)

      advent.expectQueue {
        revealedCount(1)
        unrevealedCount(1)
      }
    }

    scenario {
      advent.advanceToNextReveal()

      advent.expectMessagePosted(channel("test-guild", "advent-reveals").id, "Message number 1 from bob with 2 reactions")
      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 1).id)

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test advent with minimum count of 2`() = testBot {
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
          adventMessage(author = "alice", text = "First", reactions = 1)
          adventMessage(author = "alice", text = "Second", reactions = 2)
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
        count = AdventCommand.MIN_COUNT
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
  fun `test advent reveals past entries immediately`() = testBot {
    val startTime = Instant.parse("2024-12-10T00:00:00Z")
    withVirtualTime(startTime)

    before {
      enableFeature(FeatureKeys.ADVENT)

      user("admin")
      user("alice")
      adventVoters(2)

      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Late content", reactions = 1)
          adventMessage(author = "alice", text = "Later content", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      // The whole schedule starts a day before "now", so the loop has to reveal it as soon as it is configured.
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = startTime.minusMillis(1.days.inWholeMilliseconds),
        interval = 1.hours,
        count = 2
      )
    }

    scenario {
      advent.advanceTime(1.hours)

      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)
      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 1).id)

      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test multiple advent entries reveal in correct order`() = testBot {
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
          adventMessage(author = "alice", text = "Day 1", reactions = 1)
          adventMessage(author = "alice", text = "Day 2", reactions = 2)
          adventMessage(author = "alice", text = "Day 3", reactions = 3)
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
        count = 3
      )
    }

    scenario {
      advent.revealAllEntries()

      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(0)
      }

      expect("all entries revealed in order, the lowest ranked first") {
        val answers = answerService!!.answers
        val index = (0..2).map { i ->
          val originalId = message("test-guild", "general", i).id
          answers.indexOfFirst { it.forwardFrom == originalId }
        }
        assertTrue(index.all { it >= 0 }, "Every message should be forwarded, got indexes $index")
        assertTrue(index[0] < index[1], "Day 1 should be before Day 2")
        assertTrue(index[1] < index[2], "Day 2 should be before Day 3")
        val announcements = answers.filter { it.text.startsWith("Message number") }.map { it.text.substringBefore(" from") }
        assertEquals(listOf("Message number 3", "Message number 2", "Message number 1"), announcements)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent sends nothing but schedules the top messages of the window`() = testBot {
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
          adventMessage(author = "alice", text = "Unpopular", reactions = 1)
          adventMessage(author = "alice", text = "Second", reactions = 2)
          adventMessage(author = "alice", text = "Winner", reactions = 3)
          // Outside of 01-12-2023 .. 01-12-2024, so it must not take part despite the most reactions.
          adventMessage(
            author = "alice", text = "Too old", reactions = 3,
            createdAt = ADVENT_FIXTURE_MESSAGE_TIME.minusYears(2)
          )
        }
        channel("advent-reveals")
      }
    }

    setup {
      val result = advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        command = "start:02-12-2024-00:00 finish:04-12-2024-00:00 count:2"
      )
      assertEquals(2, result.scheduledEntries)
      assertTrue(result.replies.isEmpty(), "Success is silent, got ${result.replies}")
    }

    scenario {
      expect("the top 2 of the window is scheduled between start and finish, lowest first") {
        val entries = koin.get<AdventDataConnector>().getAdvents().sortedBy { it.epoch }
        assertEquals(
          listOf(Instant.parse("2024-12-02T00:00:00Z").toEpochMilli(), Instant.parse("2024-12-04T00:00:00Z").toEpochMilli()),
          entries.map { it.epoch }
        )
        assertEquals(
          listOf(message("test-guild", "general", 1).id, message("test-guild", "general", 2).id),
          entries.map { it.messageId }
        )
        assertTrue(entries.all { it.channelPostId == channel("test-guild", "advent-reveals").id })
        assertTrue(entries.all { it.guildPostId == guild("test-guild").id })
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test a second parameter line schedules another batch`() = testBot {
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
          adventMessage(author = "alice", text = "One", reactions = 1)
          adventMessage(author = "alice", text = "Two", reactions = 2)
          adventMessage(author = "alice", text = "Three", reactions = 3)
        }
        channel("advent-reveals")
      }
    }

    scenario {
      // The queue is empty before the command, and holds both batches afterwards (2 + 3 entries).
      advent.expectQueue { unrevealedCount(0) }
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        command = """
          start:02-12-2024-00:00 finish:03-12-2024-00:00 count:2
          start:05-12-2024-00:00 finish:07-12-2024-00:00 count:3
        """.trimIndent()
      )
      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(5)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent rejects a count below the minimum`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 2)
    }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("advent-reveals")
      }
    }

    setup {
      val result = advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        count = 1,
        expectError = "Count must be at least ${AdventCommand.MIN_COUNT}"
      )
      assertEquals(0, result.scheduledEntries)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent rejects a start that is not before the finish`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = "05-12-2024-00:00",
        finish = "05-12-2024-00:00",
        count = 2,
        expectError = "Start time must be before finish time"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent rejects a malformed date`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = "2024-12-05",
        finish = "10-12-2024-00:00",
        count = 2,
        expectError = "Invalid start date format: 2024-12-05"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent rejects a request for more messages than there are`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(1)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          adventMessage(author = "alice", text = "Only one", reactions = 1)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = Instant.parse("2024-12-02T00:00:00Z"),
        interval = 1.days,
        count = 3,
        expectError = "Requested 3 messages but only found 1 messages with reactions"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `test start-advent is for admins only`() = testBot {
    expectLogs {
      warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = 1)
    }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("alice")
      adventVoters(2)
      guild("test-guild") {
        member("alice")
        channel("general") {
          adventMessage(author = "alice", text = "First", reactions = 1)
          adventMessage(author = "alice", text = "Second", reactions = 2)
        }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        adminUserId = "alice",
        start = Instant.parse("2024-12-02T00:00:00Z"),
        interval = 1.days,
        count = 2,
        expectError = "only admins can use this"
      )
    }
  }
}
