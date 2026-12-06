package com.fvlaenix.queemporium.commands.emoji

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmojiMessageLocksTest {

  /** Runs [block] from [workers] coroutines at once and returns the highest number that were inside at one time. */
  private fun maxInside(workers: Int, section: suspend (suspend () -> Unit) -> Unit): Int = runBlocking {
    val inside = AtomicInteger()
    val max = AtomicInteger()
    (1..workers).map {
      async(Dispatchers.Default) {
        section {
          max.accumulateAndGet(inside.incrementAndGet()) { a, b -> maxOf(a, b) }
          delay(20)
          inside.decrementAndGet()
        }
      }
    }.awaitAll()
    max.get()
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `one message is rewritten by one scanner at a time`() {
    val locks = EmojiMessageLocks()
    assertEquals(1, maxInside(8) { body -> locks.withMessage("m1") { body() } })
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `database writes of different messages are serialized`() {
    val locks = EmojiMessageLocks()
    var counter = 0
    assertEquals(1, maxInside(8) { body ->
      val id = "m${counter++}"
      locks.withMessage(id) { locks.withWrite { body() } }
    })
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `different messages are processed in parallel until they write`() {
    val locks = EmojiMessageLocks()
    var counter = 0
    // 16 messages over 256 stripes: nearly always more than one holder at a time; at least two is the contract.
    val max = maxInside(16) { body ->
      val id = "message-${counter++}"
      locks.withMessage(id) { body() }
    }
    assertTrue(max > 1, "different messages must not wait for each other, but at most $max ran together")
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the lock is released when the block fails`() {
    val locks = EmojiMessageLocks()
    runBlocking {
      runCatching { locks.withMessage("m1") { locks.withWrite { error("boom") } } }
      assertEquals("ok", locks.withMessage("m1") { locks.withWrite { "ok" } })
    }
  }
}
