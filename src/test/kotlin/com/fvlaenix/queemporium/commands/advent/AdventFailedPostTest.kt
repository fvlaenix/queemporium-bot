package com.fvlaenix.queemporium.commands.advent

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.EmojiDataConnector
import com.fvlaenix.queemporium.database.MessageData
import com.fvlaenix.queemporium.database.MessageDataConnector
import com.fvlaenix.queemporium.metrics.MetricsServer
import com.fvlaenix.queemporium.service.AnswerService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.requests.RestAction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the reveal does when the message can't be forwarded: a note in the channel, a log line and a metric. */
class AdventFailedPostTest {
  private lateinit var metrics: MetricsServer
  private val messages = mockk<MessageDataConnector>()
  private val answers = mockk<AnswerService>()
  private val jda = mockk<JDA>()
  private val postChannel = mockk<TextChannel>()
  private val sourceMessage = mockk<Message>()
  private val data = AdventData("m1", "description", "g1", "c1", 0L, false)
  private val messageData = MessageData("m1", "g1", "src", "text", "url", "author", 0L)
  private lateinit var command: AdventCommand

  @BeforeEach
  fun setup() {
    metrics = MetricsServer(MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")).start()
    val postGuild = mockk<Guild>()
    every { jda.getGuildById("g1") } returns postGuild
    every { postGuild.getTextChannelById("c1") } returns postChannel
    every { postGuild.getTextChannelById("src") } returns null
    every { postChannel.id } returns "c1"
    every { jda.getTextChannelById("src") } returns null
    every { jda.getChannelById(GuildMessageChannel::class.java, "src") } returns null
    coEvery { answers.sendMessage(any(), any(), any()) } returns CompletableDeferred("sent")
    coEvery { answers.forwardMessage(any(), any(), any(), any()) } returns CompletableDeferred("forwarded")
    command = AdventCommand(
      mockk<EmojiDataConnector>(), mockk<AdventDataConnector>(), messages, answers, mockk<BotCoroutineProvider>()
    )
  }

  @AfterEach
  fun stop() {
    metrics.close()
  }

  private fun errors(operation: String): Double? =
    metrics.registry.find("queemporium_handler_errors_total")
      .tags("handler", "AdventCommand", "operation", operation).counter()?.count()

  private fun <T> action(result: () -> T): RestAction<T> {
    val action = mockk<RestAction<T>>()
    every { action.submit() } answers { CompletableFuture.supplyAsync { result() } }
    return action
  }

  private fun verifyCantSendNote() {
    coVerify(exactly = 1) {
      answers.sendMessage(postChannel, match { it.contains("can't forward") }, any())
    }
  }

  @Test
  fun `message missing in the database is reported`() = runBlocking {
    coEvery { messages.get("m1") } returns null

    command.postMessage(jda, data)

    assertEquals(1.0, errors("message_not_found"))
    verifyCantSendNote()
  }

  @Test
  fun `unknown source channel is reported`() = runBlocking {
    coEvery { messages.get("m1") } returns messageData.copy(guildId = null)

    command.postMessage(jda, data)

    assertEquals(1.0, errors("source_channel_unsupported"))
    verifyCantSendNote()
  }

  @Test
  fun `source message that can't be retrieved is reported`() = runBlocking {
    val source = mockk<TextChannel>()
    every { jda.getTextChannelById("src") } returns source
    every { source.retrieveMessageById("m1") } returns action<Message> { throw IllegalStateException("gone") }
    coEvery { messages.get("m1") } returns messageData

    command.postMessage(jda, data)

    assertEquals(1.0, errors("retrieve_message"))
    verifyCantSendNote()
  }

  @Test
  fun `forward that returns nothing is reported`() = runBlocking {
    val source = mockk<TextChannel>()
    every { jda.getTextChannelById("src") } returns source
    every { source.retrieveMessageById("m1") } returns action { sourceMessage }
    coEvery { messages.get("m1") } returns messageData
    coEvery { answers.forwardMessage(any(), any(), any(), any()) } returns CompletableDeferred<String?>().apply { complete(null) }

    command.postMessage(jda, data)

    assertEquals(1.0, errors("forward_message"))
    verifyCantSendNote()
  }

  @Test
  fun `source in a thread is found as a guild message channel`() = runBlocking {
    val thread = mockk<ThreadChannel>()
    every { jda.getChannelById(GuildMessageChannel::class.java, "src") } returns thread
    every { thread.retrieveMessageById("m1") } returns action { sourceMessage }
    coEvery { messages.get("m1") } returns messageData

    command.postMessage(jda, data)

    coVerify(exactly = 1) { answers.forwardMessage(sourceMessage, postChannel, any(), any()) }
    assertNull(errors("source_channel_unsupported"))
  }
}
