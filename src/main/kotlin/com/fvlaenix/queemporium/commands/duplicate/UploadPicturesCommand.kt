package com.fvlaenix.queemporium.commands.duplicate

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
  coroutineProvider: BotCoroutineProvider
) : ReportPictureCommand(
  guildInfoConnector, messageDataConnector, messageDuplicateDataConnector, dependencyConnector,
  answerService, duplicateImageService, coroutineProvider
) {
  override suspend fun onReadySuspend(event: ReadyEvent) {
    val compressSize = duplicateImageService.checkServerAliveness(event) ?: return
    runOverOld(event.jda, { true }) { message ->
      val messageId = message.id
      val messageData = MessageData(
        messageId = messageId,
        guildId = message.guildId,
        channelId = message.channelId,
        text = message.contentRaw,
        url = message.jumpUrl,
        authorId = message.author.id,
        epoch = message.timeCreated.toEpochSecond(),
      )
      val messageDuplicateData = MessageDuplicateData(
        messageId = messageId,
        hasSource = message.contentRaw.contains("http"),
        countImages = message.attachments.size + message.embeds.size,
        messageProblems = emptyList()
      )

      messageDataConnector.add(messageData)
      if (messageDuplicateDataConnector.exists(messageData.messageId)) return@runOverOld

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
  }
}