package com.fvlaenix.queemporium.commands

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.MessageDataConnector
import com.fvlaenix.queemporium.database.MessageDependencyConnector
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.session.ReadyEvent

private val LOG = Logging.getLogger(DependentDeleterCommand::class.java)

class DependentDeleterCommand(
  private val messageDependencyConnector: MessageDependencyConnector,
  private val messageDataConnector: MessageDataConnector,
  coroutineProvider: BotCoroutineProvider,
  private val messageEventStream: MessageEventStream
) : CoroutineListenerAdapter(coroutineProvider) {
  private val flowCollectorScope = CoroutineScope(SupervisorJob() + coroutineProvider.botPool)
  private var collectorJob: Job? = null

  override suspend fun onReadySuspend(event: ReadyEvent) {
    collectorJob = messageEventStream.deleted
      .onEach { deleteEvent ->
        coroutineProvider.mainScope.launch(coroutineProvider.botPool) {
          handleMessageDelete(deleteEvent)
        }
      }
      .launchIn(flowCollectorScope)
  }

  private suspend fun handleMessageDelete(event: MessageDeleteEvent) {
    if (!event.isFromGuild) return

    val messageId = event.messageId

    val dependencyMessages = messageDependencyConnector.getDependencies(messageId)
    dependencyMessages.forEach { dependencyMessage ->
      try {
        val messageData = messageDataConnector.get(dependencyMessage) ?: return@forEach
        val jda: JDA = event.jda
        val channel: MessageChannel = if (messageData.guildId != null) {
          val guild: Guild = jda.getGuildById(messageData.guildId) ?: return
          guild.getTextChannelById(messageData.channelId) ?: return
        } else {
          jda.getPrivateChannelById(messageData.channelId) ?: return
        }
        val message: Message = channel.retrieveMessageById(messageData.messageId).await() ?: return
        message.delete().await()
        messageDependencyConnector.removeMessage(dependencyMessage)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        BotMetrics.handlerError("DependentDeleterCommand", "delete_dependent")
        LOG.error("Failed to delete dependent message: $dependencyMessage", e)
      }
    }
  }
}