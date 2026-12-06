package com.fvlaenix.queemporium.commands.emoji

import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.configuration.commands.LongTermEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.utils.Logging
import net.dv8tion.jda.api.events.session.ReadyEvent
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private val LOG = Logging.getLogger(LongTermEmojiesStoreCommand::class.java)

class LongTermEmojiesStoreCommand(
  messageDataConnector: MessageDataConnector,
  messageEmojiDataConnector: MessageEmojiDataConnector,
  emojiDataConnector: EmojiDataConnector,
  emojiLocks: EmojiMessageLocks,
  private val config: LongTermEmojiesStoreCommandConfig,
  coroutineProvider: BotCoroutineProvider,
  messageEventStream: MessageEventStream
) : AbstractEmojiesStoreCommand(
  messageDataConnector, messageEmojiDataConnector, emojiDataConnector, emojiLocks, messageEventStream, coroutineProvider
) {

  /**
   * Scans the history once. A failed scan (a database error, a Discord error) is logged and repeated after
   * [LongTermEmojiesStoreCommandConfig.retryDelaySeconds] until it succeeds: messages that are already up to date are
   * skipped quickly, so a repeat continues where the failed run stopped being useful.
   */
  override suspend fun onReadySuspend(event: ReadyEvent) {
    while (true) {
      try {
        collectEmojis(
          config.distanceInDays.days,
          config.emojisThreshold,
          config.isShuffle
        )
        return
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        LOG.error("Error while running emojies collect with MessageStoreService, retry in ${config.retryDelaySeconds} s", e)
      }
      coroutineProvider.safeDelay(config.retryDelaySeconds.seconds)
    }
  }
}
