package com.fvlaenix.queemporium.commands.halloffame

import com.fvlaenix.queemporium.database.HallOfFameState
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.service.AnswerService.ImageUploadInfo
import com.fvlaenix.queemporium.service.MockAnswerService
import com.fvlaenix.queemporium.testing.dsl.BotTestContext
import com.fvlaenix.queemporium.testing.dsl.MessageOrder
import com.fvlaenix.queemporium.testing.dsl.testBot
import com.fvlaenix.queemporium.testing.log.expectLogs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val SERVICE_LOGGER = "com.fvlaenix.queemporium.commands.halloffame.HallOfFameService"

/**
 * Answer service whose Hall of Fame announcements can be held back (to interleave a second poster while the first one
 * is still sending) or made to fail.
 */
private class ControlledAnswerService : MockAnswerService() {
  /** Completed when a send has started (the claim is already taken at this point). */
  val sendStarted = CompletableDeferred<Unit>()

  /** While set, announcements wait for it before being delivered. */
  @Volatile
  var gate: CompletableDeferred<Unit>? = null

  /** Number of upcoming announcements to fail by answering `null` (Discord refused the message). */
  val failWithNull = AtomicInteger(0)

  /** Number of upcoming announcements to fail by throwing. */
  val failWithException = AtomicInteger(0)

  val delivered = AtomicInteger(0)

  /** Number of upcoming forwards Discord refuses, e.g. because an attachment is too big. */
  val failForward = AtomicInteger(0)

  override suspend fun forwardMessage(
    message: Message,
    destination: MessageChannel,
    successCallback: (Message) -> Unit,
    failedCallback: (Throwable) -> Unit
  ): Deferred<String?> {
    if (failForward.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
      failedCallback(IllegalStateException("40005: Message size exceeds maximum allowed"))
      return CompletableDeferred<String?>().also { it.complete(null) }
    }
    return super.forwardMessage(message, destination, successCallback, failedCallback)
  }

  override suspend fun sendMessage(
    destination: MessageChannel,
    text: String,
    imageWithFileNames: List<ImageUploadInfo>
  ): Deferred<String?> {
    // only Hall of Fame announcements are controlled; replies to commands (set-hall-of-fame etc.) pass through
    if (!text.startsWith("Message reached")) return super.sendMessage(destination, text, imageWithFileNames)

    sendStarted.complete(Unit)
    // gated sends always run on a real-time dispatcher; the timeout turns a forgotten gate into a failure, not a hang
    gate?.let { withTimeout(10_000) { it.await() } }
    if (failWithException.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
      throw IllegalStateException("discord is down")
    }
    if (failWithNull.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
      // note: CompletableDeferred(null) would pick the `parent: Job?` overload and never complete
      return CompletableDeferred<String?>().also { it.complete(null) }
    }
    delivered.incrementAndGet()
    return super.sendMessage(destination, text, imageWithFileNames)
  }
}

class HallOfFameServiceRaceTest : BaseKoinTest() {

  private fun BotTestContext.fixture(messages: Int = 1, extraFeatures: Boolean = true) {
    before {
      enableFeature(FeatureKeys.HALL_OF_FAME)
      enableFeature(FeatureKeys.SET_HALL_OF_FAME)
      if (extraFeatures) enableFeature(FeatureKeys.HALL_OF_FAME_OLDEST)

      user("admin")
      user("alice")
      guild("test-guild") {
        member("admin", isAdmin = true)
        channel("general") {
          repeat(messages) { message(author = "alice", text = "Hall of fame candidate $it") }
        }
        channel("hof")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `two reactions on the threshold while the first post is in flight produce a single post`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }

    scenario {
      val service: HallOfFameService by koin.inject()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)
      val gate = CompletableDeferred<Unit>().also { answers.gate = it }

      withContext(Dispatchers.Default) {
        val first = async { service.recheckMessage(message.id, guild.id) }
        // the first reaction has claimed the record and is now stuck inside "send"
        answers.sendStarted.await()
        // the second reaction arrives while the first announcement is not delivered yet
        service.recheckMessage(message.id, guild.id)
        gate.complete(Unit)
        first.await()
      }
      awaitAll()

      assertEquals(1, answers.delivered.get(), "only one Hall of Fame announcement must be sent")
      assertEquals(1, answers.answers.count { it.text.contains("reactions") })
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `many simultaneous reactions on the threshold produce a single post`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }

    scenario {
      val service: HallOfFameService by koin.inject()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      withContext(Dispatchers.Default) {
        (1..12).map { async { service.recheckMessage(message.id, guild.id) } }.awaitAll()
      }
      awaitAll()

      assertEquals(1, answers.delivered.get(), "only one Hall of Fame announcement must be sent")
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `rejected announcement leaves no record and the next reaction posts it`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    answers.failWithNull.set(1)
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }
    expectLogs {
      warn(SERVICE_LOGGER, count = 1, messageContains = "failed to send")
    }

    scenario {
      val connector = koin.get<com.fvlaenix.queemporium.database.HallOfFameConnector>()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()

      assertNull(connector.getMessage(message.id), "a rejected announcement must not leave a record")
      assertEquals(0, answers.delivered.get())

      // the failure is not sticky: the next recheck posts the message
      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()

      assertEquals(1, answers.delivered.get())
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `exception while sending rolls the claim back instead of leaving POSTED or POSTING`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    answers.failWithException.set(1)
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }
    expectLogs {
      error(SERVICE_LOGGER, count = 1, messageContains = "Failed to post Hall of Fame message")
    }

    scenario {
      val connector = koin.get<com.fvlaenix.queemporium.database.HallOfFameConnector>()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()

      assertNull(connector.getMessage(message.id), "a failed send must not leave a POSTING/POSTED record")

      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()

      assertEquals(1, answers.delivered.get())
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `a refused forward is explained after the announcement and the message is not posted again`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    answers.failForward.set(1)
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }
    expectLogs {
      error(SERVICE_LOGGER, count = 1, messageContains = "Failed to forward message")
    }

    scenario {
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()
      hallOfFame.recheckMessage(message, guild.id)
      awaitAll()

      val hofChannelId = channel(guild, "hof").id
      val posted = answers.answers.filter { it.channelId == hofChannelId && !it.text.contains("histogram") }
        .map { it.text }
        .filter { it.startsWith("Message reached") || it.startsWith("I can't forward") }
      assertEquals(2, posted.size, "one announcement and one explanation, got $posted")
      assertTrue(posted[0].startsWith("Message reached"))
      assertTrue(posted[1].startsWith("I can't forward"))
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `failed background send returns the message to TO_SEND and the next cycle posts it`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    answers.failWithNull.set(1)
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }
    expectLogs {
      warn(SERVICE_LOGGER, count = 1, messageContains = "failed to send")
    }

    scenario {
      val service: HallOfFameService by koin.inject()
      val connector = koin.get<com.fvlaenix.queemporium.database.HallOfFameConnector>()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.recheckGuild(guild.id)
      hallOfFame.approveBacklogViaCommand(guild.id, "hof")

      // first send cycle: Discord rejects the announcement, the message must stay in the queue
      service.sendOldestPending(guild.id)
      assertEquals(HallOfFameState.TO_SEND, connector.getMessage(message.id)?.state)
      assertEquals(0, answers.delivered.get())

      // next cycle retries and posts it
      service.sendOldestPending(guild.id)
      assertEquals(1, answers.delivered.get())
      hallOfFame.expectQueued(message, isSent = true)
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `background cycle and online crossing do not post the same message twice`() = testBot {
    withVirtualTime(Instant.now())
    val answers = ControlledAnswerService()
    withAnswerService(answers)
    fixture()
    setup {
      hallOfFame.seedMessageToCount("test-guild", "general", 0, count = 3)
      hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3, adminUserId = "admin")
    }

    scenario {
      val service: HallOfFameService by koin.inject()
      val guild = guild("test-guild")
      val message = message(channel(guild, "general"), 0, MessageOrder.OLDEST_FIRST)

      hallOfFame.recheckGuild(guild.id)
      hallOfFame.approveBacklogViaCommand(guild.id, "hof")
      val gate = CompletableDeferred<Unit>().also { answers.gate = it }

      withContext(Dispatchers.Default) {
        // background cycle claims the TO_SEND record and gets stuck sending
        val background = async { service.sendOldestPending(guild.id) }
        answers.sendStarted.await()
        // a reaction arrives at the same moment, as well as the next background cycle
        service.recheckMessage(message.id, guild.id)
        service.sendOldestPending(guild.id)
        gate.complete(Unit)
        background.await()
      }
      awaitAll()

      assertEquals(1, answers.delivered.get(), "only one Hall of Fame announcement must be sent")
      hallOfFame.expectQueued(message, isSent = true)
    }
  }
}
