package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.EmojiData
import com.fvlaenix.queemporium.database.EmojiDataConnector
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.testing.log.expectLogs
import io.mockk.coEvery
import io.mockk.spyk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.koin.dsl.module
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The long-term scan used to rethrow the first exception of a connector and never ran again until the bot restarted.
 * The retry pause is one second here (`retryDelaySeconds` in [featureParams]).
 */
class LongTermEmojiesStoreRetryTest : BaseEmojiStoreCommandTest() {

  override fun getFeatureKeysForTest(): Array<String> =
    arrayOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.LONG_TERM_EMOJI)

  override var autoStartEnvironment: Boolean = false

  private lateinit var realConnector: EmojiDataConnector

  override fun extraModules() = listOf(module {
    single<EmojiDataConnector> {
      realConnector = EmojiDataConnector(get(), get<BotCoroutineProvider>().dbPool)
      spyk(realConnector)
    }
  })

  override fun featureParams() = mapOf(
    FeatureKeys.LONG_TERM_EMOJI to buildJsonObject {
      put("distanceInDays", 7)
      put("isShuffle", false)
      put("retryDelaySeconds", 1)
    }
  )

  private fun expectScanFailures(count: Int) = expectLogs {
    error(LongTermEmojiesStoreCommand::class.java.name, count = count, messageContains = "Error while running emojies collect")
  }

  /** Makes the first [failures] writes fail, like a deadlock victim does, and counts all writes. */
  private fun failFirstWrites(failures: Int): AtomicInteger {
    val writes = AtomicInteger()
    val real = realConnector
    coEvery { emojiDataConnector.replaceMessageEmojis(any(), any<Collection<EmojiData>>(), any()) } coAnswers {
      if (writes.incrementAndGet() <= failures) throw IllegalStateException("Deadlock found when trying to get lock")
      real.replaceMessageEmojis(firstArg(), secondArg<Collection<EmojiData>>(), thirdArg())
    }
    return writes
  }

  @Test
  @Timeout(value = 60, unit = TimeUnit.SECONDS)
  fun `long term scan is repeated after a connector failure and finishes the history`() {
    val messages = createMultipleMessagesWithReactions(
      count = 4,
      reactionConfigs = listOf(ReactionConfig("👍", listOf(1, 2)), ReactionConfig("❤️", listOf(0, 3)))
    )
    expectScanFailures(1)
    val writes = failFirstWrites(failures = 1)

    startEnvironment()
    env.awaitAll()

    runWithScenario {
      messages.forEach { message ->
        reactions.expectPersisted(message) {
          count(4)
          contains("👍")
          contains("❤️")
        }
      }
    }
    // One failed write aborted the first scan, the second scan wrote every message.
    assertEquals(1 + messages.size, writes.get())
  }

  @Test
  @Timeout(value = 60, unit = TimeUnit.SECONDS)
  fun `long term scan keeps retrying until it succeeds`() {
    val messages = createMultipleMessagesWithReactions(
      count = 2,
      reactionConfigs = listOf(ReactionConfig("👍", listOf(1, 2)))
    )
    expectScanFailures(3)
    val writes = failFirstWrites(failures = 3)

    startEnvironment()
    env.awaitAll()

    assertTrue(writes.get() >= 3 + messages.size, "expected at least 3 failed and ${messages.size} good writes, got $writes")
    runWithScenario {
      messages.forEach { message -> reactions.expectCount(message, 2) }
    }
  }
}
