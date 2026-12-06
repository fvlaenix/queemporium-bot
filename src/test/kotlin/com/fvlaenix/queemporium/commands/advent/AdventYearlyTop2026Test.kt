package com.fvlaenix.queemporium.commands.advent

import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.testBot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/**
 * Scenarios for the yearly top ("advent") of 2026, driven through the real `/shogun-sama start-advent` command
 * with virtual time that crosses the 2026-12 -> 2027-01 boundary (see docs/yearly_top_runbook.md).
 */
class AdventYearlyTop2026Test : BaseKoinTest() {

  private fun utc(text: String): OffsetDateTime = OffsetDateTime.ofInstant(Instant.parse(text), ZoneOffset.UTC)

  @Test
  @Timeout(value = 90, unit = TimeUnit.SECONDS)
  fun `default parameters on 2026-11-30 select the 2025-12-01 to 2026-12-01 window and finish on 2027-01-01`() =
    testBot {
      // Just before the default start (01-12-<current year>-00:00) so nothing is due yet and the year comes from the clock.
      withVirtualTime(Instant.parse("2026-11-30T23:00:00Z"))

      before {
        enableFeature(FeatureKeys.ADVENT)
        enableFeature(FeatureKeys.AUTHOR_COLLECT)
        enableFeature(FeatureKeys.MESSAGES_STORE)

        user("alice")
        user("bob")
        repeat(31) { i -> user("user${i + 1}") }

        guild("main-guild") {
          member("alice", isAdmin = true)

          channel("popular-channel") {
            // 31 in-window messages with 1..31 reactions, spread over the year.
            // The one with 31 reactions sits exactly on the inclusive end of the window,
            // the one with 30 reactions one second after the exclusive start.
            for (count in 1..31) {
              val created = when (count) {
                31 -> utc("2026-12-01T00:00:00Z")
                30 -> utc("2025-12-01T00:00:01Z")
                else -> utc("2026-01-01T12:00:00Z").plusDays(count.toLong() * 9)
              }
              message(author = if (count % 2 == 0) "alice" else "bob", text = "In window with $count reactions") {
                timeCreated(created)
                reaction("👍") { repeat(count) { i -> user("user${i + 1}") } }
              }
            }
            // Decoys with 40 reactions each (31 + 9 distinct emoji/user pairs) that must NOT make it into the top.
            for (decoyTime in listOf("2025-12-01T00:00:00Z", "2026-12-01T00:00:01Z")) {
              message(author = "alice", text = "Decoy at $decoyTime") {
                timeCreated(utc(decoyTime))
                reaction("👍") { repeat(31) { i -> user("user${i + 1}") } }
                reaction("🔥") { repeat(9) { i -> user("user${i + 1}") } }
              }
            }
          }
          channel("advent-calendar")
        }
      }

      scenario {
        // The command line alone (no second line with parameters) schedules nothing and does not reply.
        sendMessage("main-guild", "advent-calendar", "alice", "/shogun-sama start-advent")
        awaitAll()
        advent.expectQueue {
          revealedCount(0)
          unrevealedCount(0)
        }

        // Parameter line without start/finish/year: they all come from the clock (2026) and the defaults.
        sendMessage("main-guild", "advent-calendar", "alice", "/shogun-sama start-advent\ncount:31")
        awaitAll()

        advent.expectQueue {
          revealedCount(0)
          unrevealedCount(31)
        }

        expect("schedule spans 2026-12-01 00:00 UTC .. 2027-01-01 00:00 UTC and comes from the 2025-12..2026-12 top") {
          val connector = AdventDataConnector(koin.get<DatabaseConfiguration>().toDatabase())
          val entries = connector.getAdvents().sortedBy { it.epoch }
          assertEquals(31, entries.size)
          assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(), entries.first().epoch)
          assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), entries.last().epoch)

          entries.forEachIndexed { index, entry ->
            val expectedReactions = index + 1
            val expectedPlace = 31 - index
            assertTrue(
              entry.messageDescription.contains("Message number $expectedPlace ") &&
                  entry.messageDescription.contains("with $expectedReactions reactions"),
              "Entry ${index + 1} should be place $expectedPlace with $expectedReactions reactions, was: ${entry.messageDescription}"
            )
          }
          assertTrue(
            entries.none { it.messageDescription.contains("with 40 reactions") },
            "Messages outside the 2025-12-01..2026-12-01 window must not be in the top"
          )
        }
      }

      scenario {
        // Nothing is revealed before the start...
        advent.advanceToNextReveal()
        advent.expectQueue {
          revealedCount(1)
          unrevealedCount(30)
        }
      }

      scenario {
        // ...and the whole calendar is revealed by the time the year has changed.
        advent.revealAllEntries()
        advent.expectQueue {
          revealedCount(31)
          unrevealedCount(0)
        }

        expect("every place is announced exactly once, the winner last") {
          val announcements = answerService!!.answers.filter { it.text.startsWith("Message number") }
          assertEquals(31, announcements.size)
          assertTrue(announcements.first().text.startsWith("Message number 31 "))
          assertTrue(announcements.last().text.startsWith("Message number 1 "))
          assertTrue(announcements.last().text.contains("with 31 reactions"))
        }
      }
    }

  @Test
  @Timeout(value = 60, unit = TimeUnit.SECONDS)
  fun `calendar keeps its schedule when the bot restarts across the year boundary`() = testBot {
    withVirtualTime(Instant.parse("2026-12-29T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      enableFeature(FeatureKeys.AUTHOR_COLLECT)
      enableFeature(FeatureKeys.MESSAGES_STORE)

      user("alice")
      repeat(5) { i -> user("user${i + 1}") }

      guild("main-guild") {
        member("alice", isAdmin = true)
        channel("popular-channel") {
          for (count in 1..5) {
            message(author = "alice", text = "Top $count") {
              timeCreated(utc("2026-06-01T00:00:00Z").plusDays(count.toLong()))
              reaction("👍") { repeat(count) { i -> user("user${i + 1}") } }
            }
          }
        }
        channel("advent-calendar")
      }
    }

    scenario {
      // 5 entries every 18h: 12-30 00:00, 12-30 18:00, 12-31 12:00, 01-01 06:00, 01-02 00:00
      sendMessage(
        "main-guild", "advent-calendar", "alice",
        "/shogun-sama start-advent\ncount:5 start:30-12-2026-00:00 finish:02-01-2027-00:00 year:2026"
      )
      awaitAll()
      advent.expectQueue {
        revealedCount(0)
        unrevealedCount(5)
      }
    }

    scenario {
      advent.advanceTime(61.hours) // 2026-12-31 13:00
      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(2)
      }
      advent.restartAdventLoop()
      awaitAll()
      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(2)
      }
    }

    scenario {
      advent.advanceTime(18.hours) // 2027-01-01 07:00, the year has changed
      advent.expectQueue {
        revealedCount(4)
        unrevealedCount(1)
      }
      advent.restartAdventLoop()
      awaitAll()
    }

    scenario {
      advent.advanceTime(18.hours) // 2027-01-02 01:00
      advent.expectQueue {
        revealedCount(5)
        unrevealedCount(0)
      }
      expect("each of the 5 entries was announced exactly once despite the restarts") {
        val announcements = answerService!!.answers.filter { it.text.startsWith("Message number") }
        assertEquals(5, announcements.size)
        assertEquals(
          (5 downTo 1).map { "Message number $it " },
          announcements.map { it.text.substringBefore("from").trimEnd() + " " }
        )
      }
    }
  }

  @Test
  @Timeout(value = 60, unit = TimeUnit.SECONDS)
  fun `list and post-right-now report dates across the 2026 to 2027 boundary in UTC`() = testBot {
    withVirtualTime(Instant.parse("2026-12-29T00:00:00Z"))

    before {
      enableFeature(FeatureKeys.ADVENT)
      enableFeature(FeatureKeys.AUTHOR_COLLECT)
      enableFeature(FeatureKeys.MESSAGES_STORE)

      user("alice")
      repeat(3) { i -> user("user${i + 1}") }

      guild("main-guild") {
        member("alice", isAdmin = true)
        channel("popular-channel") {
          for (count in 1..3) {
            message(author = "alice", text = "Top $count") {
              timeCreated(utc("2026-06-01T00:00:00Z").plusDays(count.toLong()))
              reaction("👍") { repeat(count) { i -> user("user${i + 1}") } }
            }
          }
        }
        channel("advent-calendar")
      }
    }

    scenario {
      sendMessage(
        "main-guild", "advent-calendar", "alice",
        "/shogun-sama start-advent\ncount:3 start:30-12-2026-00:00 finish:01-01-2027-00:00 year:2026"
      )
      awaitAll()

      sendMessage("main-guild", "advent-calendar", "alice", AdventCommand.COMMAND_LIST)
      awaitAll()

      expect("list shows the UTC schedule 30-12-2026 .. 01-01-2027") {
        val list = answerService!!.answers.find { it.text.contains("Advent queue (UTC)") }
          ?: throw AssertionError("No list reply")
        assertTrue(list.text.contains("#1 – 30-12-2026 00:00"), list.text)
        assertTrue(list.text.contains("#2 – 31-12-2026 00:00"), list.text)
        assertTrue(list.text.contains("#3 – 01-01-2027 00:00"), list.text)
      }
    }

    scenario {
      sendMessage("main-guild", "advent-calendar", "alice", AdventCommand.COMMAND_POST_RIGHT_NOW)
      awaitAll()

      // Entry #1 is posted now; the remaining two are re-spread over [now, original last entry]:
      // the first one is due immediately and the last one stays on 2027-01-01 00:00 UTC.
      advent.expectQueue {
        revealedCount(2)
        unrevealedCount(1)
      }

      expect("reply names the next entry on 2027-01-01 00:00 UTC") {
        val reply = answerService!!.answers.find { it.text.contains("Posted Advent entry #1") }
          ?: throw AssertionError("No post-right-now reply")
        assertTrue(reply.text.contains("Next entry at 01-01-2027 00:00 UTC"), reply.text)
      }
    }

    scenario {
      advent.revealAllEntries()
      advent.expectQueue {
        revealedCount(3)
        unrevealedCount(0)
      }
    }
  }
}
