package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.commands.halloffame.HallOfFameService
import com.fvlaenix.queemporium.configuration.commands.OnlineEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.await
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEvent
import net.dv8tion.jda.api.events.session.ReadyEvent
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private val LOG = Logging.getLogger(OnlineEmojiesStoreCommand::class.java)

class OnlineEmojiesStoreCommand(
  messageDataConnector: MessageDataConnector,
  messageEmojiDataConnector: MessageEmojiDataConnector,
  emojiDataConnector: EmojiDataConnector,
  emojiLocks: EmojiMessageLocks,
  private val config: OnlineEmojiesStoreCommandConfig,
  coroutineProvider: BotCoroutineProvider,
  messageEventStream: MessageEventStream,
  /** Present only when the hall-of-fame feature is enabled. */
  private val hallOfFameService: HallOfFameService? = null
) : AbstractEmojiesStoreCommand(
  messageDataConnector, messageEmojiDataConnector, emojiDataConnector, emojiLocks, messageEventStream, coroutineProvider
) {
  override suspend fun onReadySuspend(event: ReadyEvent) {
    while (true) {
      runCatching {
        collectEmojis(
          config.distanceInDays.days,
          config.emojisThreshold,
          false
        )
      }.onFailure { exception ->
        if (exception is CancellationException) throw exception
        LOG.error("Error while running emojies collect", exception)
      }

      coroutineProvider.safeDelay(12.hours)
    }
  }

  override suspend fun onMessageReactionAddSuspend(event: MessageReactionAddEvent) {
    if (!event.isFromGuild) return

    val messageId = event.messageId
    val guildId = event.guild.id

    val messageExists = messageDataConnector.get(messageId) != null
    if (!messageExists) {
      LOG.info("Reaction added to unknown message $messageId, skipping real-time processing")
      return
    }

    val emojiId = event.emoji.name
    val authorId = event.userId

    try {
      // Under the message lock together with the retrieval, so a scanner cannot rewrite the message in between.
      val totalReactions = emojiLocks.withMessage(messageId) {
        emojiLocks.withWrite { emojiDataConnector.insert(EmojiData(messageId, emojiId, authorId)) }

        val message = event.channel.retrieveMessageById(messageId).await()
        message.reactions.sumOf { it.count }.also {
          emojiLocks.withWrite { messageEmojiDataConnector.insert(MessageEmojiData(messageId, it)) }
        }
      }

      LOG.info("Updated emoji count for message $messageId: $totalReactions reactions")

      hallOfFameService?.recheckMessage(messageId, guildId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BotMetrics.handlerError("OnlineEmojiesStoreCommand", "reaction_add")
      LOG.error("Failed to process reaction add event for message $messageId", e)
    }
  }

  override suspend fun onMessageReactionRemoveSuspend(event: MessageReactionRemoveEvent) {
    if (!event.isFromGuild) return

    val messageId = event.messageId
    val guildId = event.guild.id

    val messageExists = messageDataConnector.get(messageId) != null
    if (!messageExists) {
      LOG.debug("Reaction removed from unknown message $messageId, skipping")
      return
    }

    try {
      val totalReactions = emojiLocks.withMessage(messageId) {
        val message = event.channel.retrieveMessageById(messageId).await()
        message.reactions.sumOf { it.count }.also {
          emojiLocks.withWrite { messageEmojiDataConnector.insert(MessageEmojiData(messageId, it)) }
        }
      }

      LOG.info("Updated emoji count for message $messageId: $totalReactions reactions (removed)")

      hallOfFameService?.recheckMessage(messageId, guildId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BotMetrics.handlerError("OnlineEmojiesStoreCommand", "reaction_remove")
      LOG.error("Failed to process reaction remove event for message $messageId", e)
    }
  }
}
