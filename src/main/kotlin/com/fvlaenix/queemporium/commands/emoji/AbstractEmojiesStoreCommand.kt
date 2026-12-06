package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.commands.CoroutineListenerAdapter
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.utils.CoroutineUtils.channelTransform
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.takeWhile
import net.dv8tion.jda.api.entities.Message
import kotlin.time.Duration

private val LOG = Logging.getLogger(AbstractEmojiesStoreCommand::class.java)

abstract class AbstractEmojiesStoreCommand(
  protected val messageDataConnector: MessageDataConnector,
  protected val messageEmojiDataConnector: MessageEmojiDataConnector,
  protected val emojiDataConnector: EmojiDataConnector,
  protected val messageEventStream: MessageEventStream,
  coroutineProvider: BotCoroutineProvider
) : CoroutineListenerAdapter(coroutineProvider) {

  /**
   * Stores the message and, if its reaction count changed since the last scan, re-reads its reactions.
   */
  private suspend fun computeMessage(message: Message, reactionThreshold: Int) {
    val messageId = message.id
    messageDataConnector.add(message.toMessageData())

    val messageEmojiData = messageEmojiDataConnector.get(messageId)
    if (messageEmojiData?.count == message.reactions.sumOf { it.count }) return

    messageEmojiDataConnector.delete(messageId)
    emojiDataConnector.delete(messageId)

    coroutineScope {
      val reactions = channelTransform(message.reactions, reactionThreshold) { messageReaction ->
        try {
          messageReaction.retrieveUsers().await().map { author ->
            Pair(author.id, messageReaction.emoji.name)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          LOG.error("Failed to get emoji", e)
          null
        }
      }
      channelTransform(reactions, reactionThreshold) { reactionList ->
        val emojiDatas = reactionList.map { reaction -> EmojiData(messageId, reaction.second, reaction.first) }
        emojiDataConnector.insert(emojiDatas)
      }
    }
    messageEmojiDataConnector.insert(MessageEmojiData(messageId, message.reactions.sumOf { it.count }))
  }

  /**
   * Walks the history shared through [MessageStoreService][com.fvlaenix.queemporium.service.MessageStoreService]
   * and collects emojis for every message younger than [takeDistance].
   */
  protected suspend fun collectEmojis(
    takeDistance: Duration,
    reactionThreshold: Int,
    isShuffle: Boolean
  ) {
    LOG.info(
      "Start emojies collect. Distance: $takeDistance, Reaction Threshold: $reactionThreshold, Shuffle: $isShuffle"
    )

    val startTime = System.currentTimeMillis() / 1000
    val timeFilter: (Message) -> Boolean = { message ->
      message.timeCreated.toEpochSecond() + takeDistance.inWholeSeconds > startTime
    }

    val messageStoreService = messageEventStream.messageStoreService.await()
    messageStoreService.registerConsumer()

    try {
      var totalGuilds = 0
      var totalChannels = 0
      var totalMessages = 0

      suspend fun processMessage(message: Message) {
        computeMessage(message, reactionThreshold)
        totalMessages++
        if (totalMessages % 100 == 0) {
          LOG.info("EmojiesStore: Processed $totalMessages messages")
        }
      }

      messageStoreService.guilds().collect { guild ->
        totalGuilds++
        LOG.info("EmojiesStore: Processing guild $totalGuilds")

        guild.channels().collect { channel ->
          totalChannels++
          LOG.info("EmojiesStore: Processing channel $totalChannels")

          if (isShuffle) {
            val batch = mutableListOf<Message>()
            suspend fun flushBatch() {
              batch.shuffled().forEach { processMessage(it) }
              batch.clear()
            }
            channel.messages().takeWhile(timeFilter).collect { message ->
              batch.add(message)
              if (batch.size == SHUFFLE_BATCH_SIZE) flushBatch()
            }
            if (batch.isNotEmpty()) flushBatch()
          } else {
            channel.messages().takeWhile(timeFilter).collect { message -> processMessage(message) }
          }
        }
      }

      LOG.info("EmojiesStore: Finish - processed $totalMessages messages across $totalChannels channels in $totalGuilds guilds")
    } finally {
      messageStoreService.unregisterConsumer()
    }
  }

  private companion object {
    const val SHUFFLE_BATCH_SIZE = 500
  }
}
