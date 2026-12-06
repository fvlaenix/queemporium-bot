package com.fvlaenix.queemporium.commands.duplicate

import com.fvlaenix.queemporium.commands.MessagesStoreCommand
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.utils.Logging
import net.dv8tion.jda.api.events.session.ReadyEvent

private val LOG = Logging.getLogger(RevengePicturesCommand::class.java)

class RevengePicturesCommand(
  guildInfoConnector: GuildInfoConnector,
  messageDataConnector: MessageDataConnector,
  messageDuplicateDataConnector: MessageDuplicateDataConnector,
  dependencyConnector: MessageDependencyConnector,
  answerService: AnswerService,
  duplicateImageService: DuplicateImageService,
  coroutineProvider: BotCoroutineProvider,
  private val messagesStoreCommand: MessagesStoreCommand
) : ReportPictureCommand(
  guildInfoConnector, messageDataConnector, messageDuplicateDataConnector, dependencyConnector,
  answerService, duplicateImageService, coroutineProvider
) {
  override suspend fun onReadySuspend(event: ReadyEvent) {
    val compressSize = duplicateImageService.checkServerAliveness(event) ?: return

    // Register as a consumer BEFORE waiting for scan to complete
    // This prevents the cache from being cleared when MessagesStoreCommand unregisters
    val messageStoreService = messagesStoreCommand.messageStoreService.await()
    messageStoreService.registerConsumer()

    // Wait for MessagesStoreCommand to finish persisting all messages before we start scanning
    LOG.info("Waiting for MessagesStoreCommand to complete initial scan")
    messagesStoreCommand.initialScanComplete.await()
    LOG.info("MessagesStoreCommand initial scan complete, starting revenge pictures scan")

    LOG.info("Starting revenge pictures scan using MessageStoreService")

    try {
      scanChannelsOldestFirst(
        messageStoreService,
        "RevengePictures",
        takeWhile = { message -> !messageDuplicateDataConnector.exists(message.id) }
      ) { message -> getMessage(compressSize, message) }
    } finally {
      messageStoreService.unregisterConsumer()
    }
  }
}
