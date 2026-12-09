package com.fvlaenix.queemporium.commands.advent

import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.adventMessage
import com.fvlaenix.queemporium.testing.dsl.adventVoters
import com.fvlaenix.queemporium.testing.dsl.testBot
import com.fvlaenix.queemporium.testing.fixture.ChannelFixtureBuilder
import com.fvlaenix.queemporium.testing.log.expectLogs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `topFrom:` / `topTo:` of `/shogun-sama start-advent`: an explicit selection window of the top, independent of the
 * publication schedule (`start:` / `finish:`) and mutually exclusive with `year:`. Also the strict check of unknown
 * parameters. See docs/yearly_top_runbook.md.
 */
class AdventTopWindowTest : BaseKoinTest() {

  private val adventLogger = "com.fvlaenix.queemporium.commands.advent.AdventCommand"

  private fun utc(text: String): OffsetDateTime = OffsetDateTime.ofInstant(Instant.parse(text), ZoneOffset.UTC)

  /**
   * Messages around the window `topFrom:01-06-2024-00:00 topTo:30-06-2024-00:00`, indexes 0..5 in the channel.
   * The window is exclusive at its start and inclusive at its end, like the year window. Messages outside of it have
   * *more* reactions, so any leak shows up in the top.
   */
  private fun ChannelFixtureBuilder.messagesAroundJuneWindow() {
    adventMessage("alice", "One second after topFrom", 1, utc("2024-06-01T00:00:01Z"))
    adventMessage("alice", "Middle", 2, utc("2024-06-20T12:00:00Z"))
    adventMessage("alice", "Exactly topTo", 3, utc("2024-06-30T00:00:00Z"))
    adventMessage("alice", "Exactly topFrom", 6, utc("2024-06-01T00:00:00Z"))
    adventMessage("alice", "One second before topFrom", 5, utc("2024-05-31T23:59:59Z"))
    adventMessage("alice", "One second after topTo", 7, utc("2024-06-30T00:00:01Z"))
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `topFrom and topTo select messages inside the window with an exclusive start and an inclusive end`() = testBot {
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      val result = advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        command = "start:02-12-2024-00:00 finish:04-12-2024-00:00 count:3 topFrom:01-06-2024-00:00 topTo:30-06-2024-00:00"
      )
      assertEquals(3, result.scheduledEntries)
    }

    scenario {
      expect("exactly the three messages inside (topFrom, topTo], lowest first") {
        val entries = koin.get<AdventDataConnector>().getAdvents().sortedBy { it.epoch }
        assertEquals(
          listOf(message("test-guild", "general", 0).id, message("test-guild", "general", 1).id, message("test-guild", "general", 2).id),
          entries.map { it.messageId }
        )
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the same messages without topFrom and topTo are selected by the year window as before`() = testBot {
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = "02-12-2024-00:00",
        finish = "04-12-2024-00:00",
        count = 3
      )
    }

    scenario {
      expect("the window is 01-12-2023 .. 01-12-2024 (year from the clock), so the three most reacted win") {
        val entries = koin.get<AdventDataConnector>().getAdvents().sortedBy { it.epoch }
        assertEquals(
          setOf(message("test-guild", "general", 3).id, message("test-guild", "general", 4).id, message("test-guild", "general", 5).id),
          entries.map { it.messageId }.toSet()
        )
        // reactions 5, 6, 7: lowest is revealed first
        assertEquals(message("test-guild", "general", 4).id, entries.first().messageId)
        assertEquals(message("test-guild", "general", 5).id, entries.last().messageId)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the selection window and the publication schedule are independent`() = testBot {
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      // Top of June, published in December.
      advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        start = "05-12-2024-00:00",
        finish = "07-12-2024-00:00",
        count = 3,
        topFrom = "01-06-2024-00:00",
        topTo = "30-06-2024-00:00"
      )
    }

    scenario {
      expect("the schedule comes from start/finish, the messages from the June window") {
        val entries = koin.get<AdventDataConnector>().getAdvents().sortedBy { it.epoch }
        assertEquals(
          listOf("2024-12-05T00:00:00Z", "2024-12-06T00:00:00Z", "2024-12-07T00:00:00Z").map { Instant.parse(it).toEpochMilli() },
          entries.map { it.epoch }
        )
        assertEquals(
          listOf(0, 1, 2).map { message("test-guild", "general", it).id },
          entries.map { it.messageId }
        )
      }
      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(3)
      }
    }

    scenario {
      advent.advanceToNextReveal()
      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)
      advent.expectMessagePosted(channel("test-guild", "advent-reveals").id, "Message number 3 from alice with 1 reactions")
    }

    scenario {
      advent.revealAllEntries()
      advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 2).id)
      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(0)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `all documented parameters together with topFrom and topTo are accepted`() = testBot {
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      val result = advent.configureViaCommand(
        guildId = "test-guild",
        postChannelId = "advent-reveals",
        command = "count:2 start:05-12-2024-00:00 finish:07-12-2024-00:00 guildId:${guild("test-guild").id} " +
            "channelName:general topFrom:01-06-2024-00:00 topTo:30-06-2024-00:00  "
      )
      assertEquals(2, result.scheduledEntries)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `topFrom without topTo and topTo without topFrom are rejected`() = testBot {
    expectLogs { warn(adventLogger, count = 4) }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 topFrom:01-06-2024-00:00",
        expectError = "topFrom and topTo must be used together (missing topTo)"
      )
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 topTo:30-06-2024-00:00",
        expectError = "topFrom and topTo must be used together (missing topFrom)"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `topFrom and topTo cannot be combined with year`() = testBot {
    expectLogs { warn(adventLogger, count = 2) }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 year:2024 topFrom:01-06-2024-00:00 topTo:30-06-2024-00:00",
        expectError = "topFrom/topTo cannot be combined with year"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `topFrom equal to or after topTo is rejected`() = testBot {
    expectLogs { warn(adventLogger, count = 2) }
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
        guildId = "test-guild", postChannelId = "advent-reveals", count = 2,
        topFrom = "30-06-2024-00:00", topTo = "30-06-2024-00:00",
        expectError = "topFrom must be before topTo"
      )
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals", count = 2,
        topFrom = "30-06-2024-00:01", topTo = "30-06-2024-00:00",
        expectError = "topFrom must be before topTo"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `malformed topFrom or topTo is rejected with the expected format`() = testBot {
    expectLogs { warn(adventLogger, count = 2) }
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
        guildId = "test-guild", postChannelId = "advent-reveals", count = 2,
        topFrom = "2024-06-01", topTo = "30-06-2024-00:00",
        expectError = "Invalid topFrom date format: 2024-06-01. Expected format: dd-MM-yyyy-HH:mm"
      )
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals", count = 2,
        topFrom = "01-06-2024-00:00", topTo = "30-13-2024-00:00",
        expectError = "Invalid topTo date format: 30-13-2024-00:00. Expected format: dd-MM-yyyy-HH:mm"
      )
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `an unknown parameter is rejected instead of silently falling back to the year window`() = testBot {
    // Every rejected line logs the parse error and the failure of the whole command.
    expectLogs { warn(adventLogger, count = 8) }
    withVirtualTime(Instant.parse("2024-12-01T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      user("admin")
      user("alice")
      adventVoters(7)
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { messagesAroundJuneWindow() }
        channel("advent-reveals")
      }
    }

    setup {
      // A typo in topFrom would otherwise leave only topTo... and a typo in both would leave the year window.
      val typoInBoth = advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 topFrm:01-06-2024-00:00 topTo2:30-06-2024-00:00",
        expectError = "Unknown parameter 'topFrm:01-06-2024-00:00'"
      )
      assertTrue(typoInBoth.replies.any { it.contains("Unknown parameter 'topTo2:30-06-2024-00:00'") }, "${typoInBoth.replies}")

      // Keys are case sensitive, a bare word is unknown too.
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 topfrom:01-06-2024-00:00 topTo:30-06-2024-00:00",
        expectError = "Unknown parameter 'topfrom:01-06-2024-00:00'"
      )
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 foo",
        expectError = "Unknown parameter 'foo'"
      )

      // A valid first line does not save the queue when the second line has a typo.
      advent.configureViaCommand(
        guildId = "test-guild", postChannelId = "advent-reveals",
        command = "count:3 start:02-12-2024-00:00 finish:04-12-2024-00:00\ncount:3 sart:02-12-2024-00:00",
        expectError = "Unknown parameter 'sart:02-12-2024-00:00'"
      )
    }

    scenario {
      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(0)
      }
    }
  }
}
