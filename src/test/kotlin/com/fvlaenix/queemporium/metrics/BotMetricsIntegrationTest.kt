package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.MessageOrder
import com.fvlaenix.queemporium.testing.dsl.testBot
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/** The application metrics grow when the bot works: feature handlers and Hall of Fame, through the real commands. */
class BotMetricsIntegrationTest : BaseKoinTest() {
  private lateinit var metrics: MetricsServer

  @BeforeEach
  fun startMetrics() {
    metrics = MetricsServer(MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")).start()
  }

  @AfterEach
  fun stopMetrics() {
    metrics.close()
  }

  private fun eventCount(handler: String, event: String): Double? =
    metrics.registry.find("queemporium_events_processed_total")
      .tags("handler", handler, "event", event)
      .counter()?.count()

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `messages handled by a feature are counted per feature`() = testBot {
    before {
      enableFeature(FeatureKeys.PING)
      user("alice")
      guild("guild") { channel("general") }
    }

    scenario {
      sendMessage("guild", "general", "alice", "/shogun-sama ping")
      awaitAll()
      expect("first ping is counted for PingCommand") {
        assertEquals(1.0, eventCount("PingCommand", "message_received"))
      }

      sendMessage("guild", "general", "alice", "/shogun-sama ping")
      sendMessage("guild", "general", "alice", "an ordinary message the command filters out")
      awaitAll()
      expect("second ping is counted, the filtered message is not") {
        assertEquals(2.0, eventCount("PingCommand", "message_received"))
        val timer = metrics.registry.find("queemporium_event_duration_seconds")
          .tags("handler", "PingCommand", "event", "message_received").timer()
        assertEquals(2L, timer?.count())
        assertNull(metrics.registry.find("queemporium_handler_errors_total").tag("handler", "PingCommand").counter())
      }

      addReaction("guild", "general", 0, "👍", "alice")
      awaitAll()
      expect("an event the handler does not override is not counted as processed") {
        assertNull(eventCount("PingCommand", "reaction_add"))
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `Hall of Fame counts posts and records by state`() = testBot {
    withVirtualTime(Instant.parse("2026-01-10T10:00:00Z"))

    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      user("alice")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") { message(author = "alice", text = "candidate message") }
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
      expect("the approved backlog waits in TO_SEND") {
        assertEquals(1.0, stateGauge("TO_SEND"))
        assertEquals(0.0, stateGauge("POSTED"))
      }

      advanceTime(6.hours)
      awaitAll()
      hallOfFame.expectQueued(candidate, isSent = true)
      expect("the post is counted and the record moved to POSTED") {
        val posted = metrics.registry.find("queemporium_hall_of_fame_posts_total").tag("result", "posted").counter()
        assertEquals(1.0, posted?.count())
        assertEquals(0.0, stateGauge("TO_SEND"))
        assertEquals(1.0, stateGauge("POSTED"))
        assertTrue(metrics.registry.scrape().contains("queemporium_hall_of_fame_messages{state=\"POSTED\"} 1.0"))
        assertNotNull(metrics.registry.find("queemporium_hall_of_fame_messages").tag("state", "POSTING").gauge())
      }
    }
  }

  private fun stateGauge(state: String): Double? =
    metrics.registry.find("queemporium_hall_of_fame_messages").tag("state", state).gauge()?.value()
}
