package com.fvlaenix.queemporium.database

import kotlinx.coroutines.runBlocking
import com.fvlaenix.queemporium.koin.BaseKoinTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HallOfFameClaimTest : BaseKoinTest() {

  private fun message(id: String, state: HallOfFameState = HallOfFameState.TO_SEND) = HallOfFameMessage(
    messageId = id,
    guildId = "guild-id",
    timestamp = 123L,
    state = state,
    hofMessageId = null,
    thresholdCrossDetectedAt = 1L
  )

  private fun connector(): HallOfFameConnector {
    setupBotKoin {}
    return org.koin.core.context.GlobalContext.get().get()
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `only one of many parallel claims of a new message wins`() {
    val connector = connector()
    val threads = 16
    val pool = Executors.newFixedThreadPool(threads)
    try {
      val start = CountDownLatch(1)
      val results = (1..threads).map {
        pool.submit<Boolean> {
          start.await()
          runBlocking { connector.tryClaimNewForPosting(message("m1", HallOfFameState.POSTING)) }
        }
      }
      start.countDown()
      assertEquals(1, results.count { it.get() })
      assertEquals(HallOfFameState.POSTING, runBlocking { connector.getMessage("m1") }?.state)
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `only one of many parallel claims of a queued message wins`() {
    val connector = connector()
    runBlocking { connector.addMessage(message("m1")) }
    val threads = 16
    val pool = Executors.newFixedThreadPool(threads)
    try {
      val start = CountDownLatch(1)
      val results = (1..threads).map {
        pool.submit<Boolean> {
          start.await()
          runBlocking { connector.tryClaimForPosting("m1", HallOfFameState.TO_SEND) }
        }
      }
      start.countDown()
      assertEquals(1, results.count { it.get() })
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `claims are refused for records that are already claimed or posted`() {
    val connector = connector()
    assertTrue(runBlocking { connector.tryClaimNewForPosting(message("m1", HallOfFameState.POSTING)) })
    assertFalse(runBlocking { connector.tryClaimNewForPosting(message("m1", HallOfFameState.POSTING)) })
    assertFalse(runBlocking { connector.tryClaimForPosting("m1", HallOfFameState.TO_SEND) })

    runBlocking { connector.markAsPosted("m1", "hof-1") }
    assertFalse(runBlocking { connector.tryClaimNewForPosting(message("m1", HallOfFameState.POSTING)) })
    assertFalse(runBlocking { connector.tryClaimForPosting("m1", HallOfFameState.TO_SEND) })
    assertEquals(HallOfFameState.POSTED, runBlocking { connector.getMessage("m1") }?.state)
  }

  @Test
  fun `release restores the previous state and never touches a posted record`() {
    val connector = connector()

    // claimed from scratch: the record disappears again
    assertTrue(runBlocking { connector.tryClaimNewForPosting(message("new", HallOfFameState.POSTING)) })
    runBlocking { connector.releaseNewClaim("new") }
    assertNull(runBlocking { connector.getMessage("new") })

    // claimed from the queue: back to TO_SEND
    runBlocking { connector.addMessage(message("queued")) }
    assertTrue(runBlocking { connector.tryClaimForPosting("queued", HallOfFameState.TO_SEND) })
    runBlocking { connector.releaseClaim("queued", HallOfFameState.TO_SEND) }
    assertEquals(HallOfFameState.TO_SEND, runBlocking { connector.getMessage("queued") }?.state)

    // a late rollback must not undo an already posted announcement
    runBlocking { connector.addMessage(message("posted", HallOfFameState.POSTED)) }
    assertEquals(0, runBlocking { connector.releaseClaim("posted", HallOfFameState.TO_SEND) })
    assertEquals(0, runBlocking { connector.releaseNewClaim("posted") })
    assertEquals(HallOfFameState.POSTED, runBlocking { connector.getMessage("posted") }?.state)
  }

  @Test
  fun `interrupted postings are returned to the send queue`() {
    val connector = connector()
    runBlocking { connector.addMessage(message("queued")) }
    assertTrue(runBlocking { connector.tryClaimForPosting("queued", HallOfFameState.TO_SEND) })
    runBlocking { connector.addMessage(message("posted", HallOfFameState.POSTED)) }

    assertEquals(1, runBlocking { connector.resetStalePosting() })

    assertEquals(HallOfFameState.TO_SEND, runBlocking { connector.getMessage("queued") }?.state)
    assertEquals(HallOfFameState.POSTED, runBlocking { connector.getMessage("posted") }?.state)
  }
}
