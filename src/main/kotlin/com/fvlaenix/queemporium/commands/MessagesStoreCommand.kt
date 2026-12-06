package com.fvlaenix.queemporium.commands

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.MessageDataConnector
import com.fvlaenix.queemporium.database.toMessageData
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.service.MessageStoreService
import com.fvlaenix.queemporium.utils.Logging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.session.ReadyEvent

private val LOG = Logging.getLogger(MessagesStoreCommand::class.java)

class MessagesStoreCommand(
  private val messageDataConnector: MessageDataConnector,
  coroutineProvider: BotCoroutineProvider,
  private val eventStream: MessageEventStream
) : CoroutineListenerAdapter(coroutineProvider) {

  private suspend fun computeMessage(message: Message) {
    messageDataConnector.add(message.toMessageData())
  }

  override suspend fun onReadySuspend(event: ReadyEvent) {
    if (!eventStream.messageStoreService.isCompleted) {
      val service = MessageStoreService(event.jda, coroutineProvider)
      service.initialize()
      eventStream.publishMessageStoreService(service)
      LOG.info("StoreCommand: MessageStoreService initialized")
    }

    val service = eventStream.messageStoreService.await()
    service.registerConsumer()

    LOG.info("StoreCommand: Starting message store scan")
    var totalMessages = 0
    var totalChannels = 0
    var totalGuilds = 0

    try {
      service.guilds().collect { guild ->
        totalGuilds++
        LOG.info("StoreCommand: Processing guild ${totalGuilds}")

        guild.channels().collect { channel ->
          totalChannels++
          LOG.info("StoreCommand: Processing channel ${totalChannels}")

          channel.messages().takeWhile { message ->
            val exists = messageDataConnector.get(message.id) != null
            if (exists) {
              LOG.debug("StoreCommand: Skipping message ${message.id} (already exists)")
            }
            !exists
          }.collect { message ->
            LOG.debug("StoreCommand: Processing message ${message.id}")
            computeMessage(message)
            totalMessages++
            if (totalMessages % 100 == 0) {
              LOG.info("StoreCommand: Processed $totalMessages messages")
            }
          }
        }
      }
    } finally {
      service.unregisterConsumer()
    }

    LOG.info("StoreCommand: Finish onReady - processed $totalMessages messages across $totalChannels channels in $totalGuilds guilds")

    if (eventStream.completeInitialScan()) {
      LOG.info("StoreCommand: Initial scan complete signal sent")
    }
  }

  override suspend fun onMessageReceivedSuspend(event: MessageReceivedEvent) {
    try {
      computeMessage(event.message)
      coroutineProvider.mainScope.launch(coroutineProvider.botPool) {
        eventStream.emitReceived(event)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      LOG.error("Persist failed for ${event.messageId}", e)
    }
  }

  override suspend fun onMessageDeleteSuspend(event: MessageDeleteEvent) {
    try {
      messageDataConnector.delete(event.messageId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      LOG.error("Delete failed for ${event.messageId}", e)
    }
    coroutineProvider.mainScope.launch(coroutineProvider.botPool) {
      eventStream.emitDeleted(event)
    }
  }
}
