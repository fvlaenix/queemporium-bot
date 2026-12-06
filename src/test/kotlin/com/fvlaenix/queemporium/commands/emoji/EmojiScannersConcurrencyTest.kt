package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.EmojiData
import com.fvlaenix.queemporium.database.EmojiDataConnector
import com.fvlaenix.queemporium.features.FeatureKeys
import io.mockk.coEvery
import io.mockk.spyk
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.dsl.module
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The online and the long-term scanner both run on start-up over the same messages. They must not write the
 * emojis of a message at the same time: on MySQL that is a deadlock (see `EmojiScannersMysqlTest`).
 */
class EmojiScannersConcurrencyTest : BaseEmojiStoreCommandTest() {

  override fun getFeatureKeysForTest(): Array<String> =
    arrayOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.ONLINE_EMOJI, FeatureKeys.LONG_TERM_EMOJI)

  override var autoStartEnvironment: Boolean = false

  /** The connector behind the spy; the spy forwards to it (mockk's `callOriginal` does not resume suspend calls). */
  private lateinit var realConnector: EmojiDataConnector

  /** The connector every command gets: a spy, so the test can watch and slow down the writes. */
  override fun extraModules() = listOf(module {
    single<EmojiDataConnector> {
      realConnector = EmojiDataConnector(get(), get<BotCoroutineProvider>().dbPool)
      spyk(realConnector)
    }
  })

  @Test
  @Timeout(value = 60, unit = TimeUnit.SECONDS)
  fun `two scanners started together never write at the same time and store every message once`() {
    val messages = createMultipleMessagesWithReactions(
      count = 8,
      reactionConfigs = listOf(ReactionConfig("👍", listOf(1, 2)), ReactionConfig("❤️", listOf(0, 3)))
    )

    val inFlight = AtomicInteger()
    val maxInFlight = AtomicInteger()
    val writesPerMessage = ConcurrentHashMap<String, AtomicInteger>()
    val connector = emojiDataConnector
    val real = realConnector
    coEvery { connector.replaceMessageEmojis(any(), any<Collection<EmojiData>>(), any()) } coAnswers {
      val messageId = firstArg<String>()
      writesPerMessage.computeIfAbsent(messageId) { AtomicInteger() }.incrementAndGet()
      maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
      try {
        delay(30) // widen the window in which an unserialized second writer would overlap
        real.replaceMessageEmojis(messageId, secondArg<Collection<EmojiData>>(), thirdArg<Int>())
      } finally {
        inFlight.decrementAndGet()
      }
    }

    startEnvironment()
    env.awaitAll()

    assertEquals(messages.map { it.id }.toSet(), writesPerMessage.keys, "every message is written")
    assertEquals(1, maxInFlight.get(), "writes of the two scanners must not overlap")
    // The scanner that arrives second finds the message up to date and skips it.
    assertTrue(writesPerMessage.values.all { it.get() == 1 }, "a message is written once, got $writesPerMessage")
    runWithScenario {
      messages.forEach { message ->
        reactions.expectPersisted(message) {
          count(4)
          contains("👍")
          contains("❤️")
        }
      }
    }
  }
}
