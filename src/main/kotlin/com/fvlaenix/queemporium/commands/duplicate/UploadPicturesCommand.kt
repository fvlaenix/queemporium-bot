package com.fvlaenix.queemporium.commands.duplicate

import com.fvlaenix.queemporium.commands.MessagesStoreCommand
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.utils.CoroutineUtils
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.events.session.ReadyEvent
import kotlin.coroutines.coroutineContext

class UploadPicturesCommand(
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

    val messageStoreService = messagesStoreCommand.messageStoreService.await()
    messageStoreService.registerConsumer()
    try {
      scanChannelsOldestFirst(messageStoreService, "UploadPictures", takeWhile = { true }) { message ->
        val messageId = message.id
        val messageData = message.toMessageData()
        val messageDuplicateData = MessageDuplicateData(
          messageId = messageId,
          hasSource = message.contentRaw.contains("http"),
          countImages = message.attachments.size + message.embeds.size,
          messageProblems = emptyList()
        )

        messageDataConnector.add(messageData)
        if (messageDuplicateDataConnector.exists(messageData.messageId)) return@scanChannelsOldestFirst

        withContext(coroutineContext + CoroutineUtils.CurrentMessageMessageProblemHandler()) {
          check(coroutineContext[CoroutineUtils.CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY] != null) {
            "Message problem handler is missing in coroutine context"
          }
          duplicateImageService.addImageWithCheck(
            message = message,
            compressSize = compressSize,
            withHistoryReload = false
          ) {}
          val messageProblemsHandler = coroutineContext[CoroutineUtils.CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY]!!
          messageDuplicateDataConnector.add(messageDuplicateData.copy(messageProblems = messageProblemsHandler.messageProblems))
        }
      }
    } finally {
      messageStoreService.unregisterConsumer()
    }
  }
}
