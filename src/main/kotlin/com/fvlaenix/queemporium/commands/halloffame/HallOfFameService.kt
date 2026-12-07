package com.fvlaenix.queemporium.commands.halloffame

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.hours

private val LOG = Logging.getLogger(HallOfFameService::class.java)
private const val FORWARD_FAILED_TEXT =
  "I can't forward this message here (an attachment may be too big). Please open it by the link above."

/**
 * Hall of Fame business logic: backfill of candidates, posting announcements, keeping counters up to date and the
 * background send/retrieve schedule. [HallOfFameCommand] is only a thin JDA listener on top of it.
 *
 * All announcements go through a single path ([post]). A post is idempotent: the record is first *claimed* with an
 * atomic DB transition to [HallOfFameState.POSTING], only the claim winner sends, and a failed send rolls the claim
 * back, so concurrent reactions or a concurrent background cycle can never produce two announcements.
 */
class HallOfFameService(
  private val hallOfFameConnector: HallOfFameConnector,
  private val messageDataConnector: MessageDataConnector,
  private val dependencyConnector: MessageDependencyConnector,
  private val emojiDataConnector: EmojiDataConnector,
  private val messageEmojiDataConnector: MessageEmojiDataConnector,
  private val answerService: AnswerService,
  private val coroutineProvider: BotCoroutineProvider,
  private val clock: java.time.Clock,
  private val debug: Boolean = false
) {
  private val updateDebouncer = HallOfFameUpdateDebouncer(
    coroutineProvider = coroutineProvider,
    clock = clock,
    debug = debug
  ) { messageId, guildId, newCount ->
    updatePostedMessage(messageId, guildId, newCount)
  }

  private var sendJob: Job? = null
  private var retrieveJob: Job? = null

  @Volatile
  private var jda: JDA? = null
  private val staleClaimsRecovered = AtomicBoolean(false)

  /** Remembers [jda] and (re)starts the periodic send and retrieve jobs. */
  suspend fun start(jda: JDA) {
    this.jda = jda
    hallOfFameConnector.publishStateMetrics()
    if (staleClaimsRecovered.compareAndSet(false, true)) {
      val reset = hallOfFameConnector.resetStalePosting()
      if (reset > 0) LOG.info("Returned $reset interrupted Hall of Fame postings to the send queue")
    }

    if (debug) LOG.debug("Starting Hall of Fame background jobs")
    sendJob?.cancel()
    retrieveJob?.cancel()

    sendJob = coroutineProvider.mainScope.launch(CoroutineName("Hall of Fame Send Part")) {
      while (true) {
        if (debug) LOG.debug("Running Hall of Fame send cycle")
        jda.guilds.forEach { guild ->
          sendOldestPending(guild.id)
        }
        coroutineProvider.safeDelay(6.hours)
      }
    }
    retrieveJob = coroutineProvider.mainScope.launch(CoroutineName("Hall of Fame Retrieve Part")) {
      while (true) {
        if (debug) LOG.debug("Running Hall of Fame retrieve cycle")
        hallOfFameConnector.getAll().forEach { info ->
          enqueueMessagesAboveThreshold(info)
        }
        coroutineProvider.safeDelay(9.hours)
      }
    }
  }

  /** Backfill: puts every message above the guild threshold into the Hall of Fame table (state NOT_SELECTED). */
  suspend fun enqueueMessagesAboveThreshold(hallOfFameInfo: HallOfFameInfo) {
    LOG.info("Updating Hall of Fame messages for guild ${hallOfFameInfo.guildId}")
    val messages = emojiDataConnector.getMessagesAboveThreshold(
      guildId = hallOfFameInfo.guildId,
      threshold = hallOfFameInfo.threshold,
    )

    if (debug) {
      LOG.debug("Guild ${hallOfFameInfo.guildId}: Found ${messages.size} messages above threshold ${hallOfFameInfo.threshold}")
    }

    messages.forEach { message ->
      val dataMessage = messageDataConnector.get(message) ?: return@forEach

      val inserted = hallOfFameConnector.addMessage(
        HallOfFameMessage(
          messageId = message,
          guildId = hallOfFameInfo.guildId,
          timestamp = dataMessage.epoch,
          state = HallOfFameState.NOT_SELECTED,
          hofMessageId = null,
          thresholdCrossDetectedAt = clock.millis()
        )
      )
      if (inserted) {
        if (debug) LOG.debug("Guild ${hallOfFameInfo.guildId}: Enqueued new message $message")
      } else {
        if (debug) LOG.debug("Hall of Fame entry $message already exists for guild ${hallOfFameInfo.guildId}, skipping enqueue")
      }
    }
    hallOfFameConnector.publishStateMetrics()
  }

  suspend fun recheckGuild(guildId: String) {
    if (debug) LOG.debug("Rechecking guild $guildId")
    val hallOfFameInfo = hallOfFameConnector.getHallOfFameInfo(guildId) ?: return
    enqueueMessagesAboveThreshold(hallOfFameInfo)
  }

  /** Background path: posts the oldest message of the guild that is waiting in TO_SEND. */
  suspend fun sendOldestPending(guildId: String) {
    if (debug) LOG.debug("Processing guild $guildId for Hall of Fame sending")
    if (hallOfFameConnector.getHallOfFameInfo(guildId) == null) return

    val message = hallOfFameConnector.getOldestToSendMessage(guildId)
    if (message == null) {
      if (debug) LOG.debug("No TO_SEND messages for guild $guildId")
      return
    }

    if (debug) LOG.debug("Attempting to send Hall of Fame message ${message.messageId} for guild $guildId")

    if (!hallOfFameConnector.tryClaimForPosting(message.messageId, HallOfFameState.TO_SEND)) {
      if (debug) LOG.debug("Hall of Fame message ${message.messageId} is no longer in TO_SEND, skipping")
      return
    }
    post(
      Claim(
        messageId = message.messageId,
        guildId = guildId,
        timestamp = message.timestamp,
        rollback = { hallOfFameConnector.releaseClaim(message.messageId, HallOfFameState.TO_SEND) }
      ),
      reactionCount = null
    )
  }

  /** Online path: called whenever the reaction counter of [messageId] changes. */
  suspend fun recheckMessage(messageId: String, guildId: String) {
    val hallOfFameInfo = hallOfFameConnector.getHallOfFameInfo(guildId)
    if (hallOfFameInfo == null) {
      if (debug) LOG.debug("Hall of Fame not configured for guild $guildId")
      return
    }

    val emojiCount = messageEmojiDataConnector.get(messageId)?.count ?: return

    if (debug) LOG.debug("Rechecking message $messageId in $guildId. Count: $emojiCount, Threshold: ${hallOfFameInfo.threshold}")

    if (emojiCount < hallOfFameInfo.threshold) {
      if (debug) LOG.debug("Message $messageId below threshold ($emojiCount < ${hallOfFameInfo.threshold})")
      return
    }

    val existingEntry = hallOfFameConnector.getMessage(messageId)
    when {
      existingEntry == null -> postOnlineCrossing(messageId, guildId, emojiCount)
      existingEntry.state == HallOfFameState.POSTED -> {
        if (debug) LOG.debug("Message $messageId already posted, debouncing update")
        updateDebouncer.emit(messageId, guildId, emojiCount)
      }

      existingEntry.state == HallOfFameState.NOT_SELECTED -> {
        // The backfill cycle only parks messages above the threshold; a live reaction means the message is still
        // being talked about, so it is posted now instead of waiting for a manual `hall-of-fame oldest`.
        LOG.info("Message $messageId was parked as NOT_SELECTED and got a new reaction ($emojiCount), posting it")
        postParked(existingEntry, emojiCount)
      }

      else -> {
        // TO_SEND is already queued for the send cycle; POSTING is being handled by another poster.
        LOG.info("Message $messageId is above the threshold but already in state ${existingEntry.state}, not posting online")
      }
    }
  }

  private suspend fun postParked(entry: HallOfFameMessage, reactionCount: Int) {
    if (jda == null) {
      LOG.warn("JDA not available, cannot post message immediately")
      return
    }
    if (!hallOfFameConnector.tryClaimForPosting(entry.messageId, HallOfFameState.NOT_SELECTED)) {
      if (debug) LOG.debug("Hall of Fame entry ${entry.messageId} is no longer NOT_SELECTED, skipping")
      return
    }
    post(
      Claim(
        messageId = entry.messageId,
        guildId = entry.guildId,
        timestamp = entry.timestamp,
        rollback = { hallOfFameConnector.releaseClaim(entry.messageId, HallOfFameState.NOT_SELECTED) }
      ),
      reactionCount = reactionCount
    )
  }

  private suspend fun postOnlineCrossing(messageId: String, guildId: String, reactionCount: Int) {
    if (jda == null) {
      LOG.warn("JDA not available, cannot post message immediately")
      return
    }
    val dataMessage = messageDataConnector.get(messageId) ?: run {
      LOG.warn("Message data not found for $messageId")
      return
    }

    if (debug) LOG.debug("Message $messageId crossed threshold online, posting immediately")
    val claimed = hallOfFameConnector.tryClaimNewForPosting(
      HallOfFameMessage(
        messageId = messageId,
        guildId = guildId,
        timestamp = dataMessage.epoch,
        state = HallOfFameState.POSTING,
        hofMessageId = null,
        thresholdCrossDetectedAt = clock.millis()
      )
    )
    if (!claimed) {
      if (debug) LOG.debug("Hall of Fame entry $messageId is already claimed by another poster, skipping")
      return
    }
    post(
      Claim(
        messageId = messageId,
        guildId = guildId,
        timestamp = dataMessage.epoch,
        rollback = { hallOfFameConnector.releaseNewClaim(messageId) }
      ),
      reactionCount = reactionCount
    )
  }

  /** A record already moved to POSTING by the current caller, with the way to undo it. */
  private class Claim(
    val messageId: String,
    val guildId: String,
    val timestamp: Long,
    val rollback: suspend () -> Unit
  )

  /**
   * The only place that sends a Hall of Fame announcement. Requires a won [claim]; on any failure before the
   * announcement is actually sent the claim is rolled back so the message can be retried later.
   */
  private suspend fun post(claim: Claim, reactionCount: Int?) {
    val messageId = claim.messageId
    var announced = false
    try {
      val sentIds = send(claim, reactionCount)
      if (sentIds == null) {
        BotMetrics.hallOfFamePost(BotMetrics.HallOfFamePost.SKIPPED)
        return
      }
      announced = true
      hallOfFameConnector.markAsPosted(messageId, sentIds.first())
      BotMetrics.hallOfFamePost(BotMetrics.HallOfFamePost.POSTED)
      sentIds.forEach { dependentId ->
        dependencyConnector.addDependency(MessageDependency(messageId, dependentId))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BotMetrics.handlerError("HallOfFameService", "post")
      BotMetrics.hallOfFamePost(BotMetrics.HallOfFamePost.FAILED)
      LOG.error("Failed to post Hall of Fame message $messageId", e)
    } finally {
      if (!announced) {
        // announcement was not sent (skipped, failed or cancelled): give the record back
        withContext(NonCancellable) { claim.rollback() }
      }
      hallOfFameConnector.publishStateMetrics()
    }
  }

  /** Returns ids of the sent messages (announcement first, then the forward), or null if nothing was sent. */
  private suspend fun send(claim: Claim, reactionCount: Int?): List<String>? {
    val messageId = claim.messageId
    val guildId = claim.guildId
    val currentJda = jda ?: run {
      LOG.warn("JDA not available, cannot post Hall of Fame message $messageId")
      return null
    }
    val hallOfFameInfo = hallOfFameConnector.getHallOfFameInfo(guildId) ?: return null

    val guild = currentJda.getGuildById(guildId) ?: run {
      LOG.warn("Guild $guildId not found, skipping message $messageId")
      return null
    }
    val dataMessage = messageDataConnector.get(messageId) ?: run {
      LOG.warn("Message data not found for $messageId, skipping")
      return null
    }
    val sourceChannel = guild.getTextChannelById(dataMessage.channelId) ?: run {
      LOG.warn("Source channel ${dataMessage.channelId} not found, skipping message $messageId")
      return null
    }
    val targetChannel = guild.getTextChannelById(hallOfFameInfo.channelId) ?: run {
      LOG.warn("Target channel ${hallOfFameInfo.channelId} not found, skipping message $messageId")
      return null
    }
    val sourceMessage = sourceChannel.retrieveMessageById(messageId).await() ?: run {
      LOG.warn("Source message $messageId not found, skipping")
      return null
    }

    val count = reactionCount ?: sourceMessage.reactions.sumOf { it.count }
    val sentMessageId = answerService.sendMessage(
      destination = targetChannel,
      text = "Message reached $count reactions! 🎉\nOriginal message: ${sourceMessage.jumpUrl}"
    ).await()

    if (sentMessageId == null) {
      LOG.warn("Hall of Fame announcement for $messageId failed to send; skipping")
      return null
    }

    // The announcement is already out: a failing forward must not roll the claim back (that would repost it later)
    val forwardMessage = try {
      answerService.forwardMessage(
        message = sourceMessage,
        destination = targetChannel,
        failedCallback = {
          BotMetrics.handlerError("HallOfFameService", "forward")
          LOG.error("Failed to forward message: $it")
        }
      ).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BotMetrics.handlerError("HallOfFameService", "forward")
      LOG.error("Failed to forward message $messageId to the Hall of Fame channel", e)
      null
    }

    // Without the forward the announcement is only a link, so say why instead of leaving it bare
    val followUp = forwardMessage ?: explainFailedForward(messageId, targetChannel)

    LOG.info("Posted Hall of Fame message $messageId with $count reactions")
    return listOfNotNull(sentMessageId, followUp)
  }

  /**
   * Sends [FORWARD_FAILED_TEXT] after the announcement. A separate message, so counter updates (which rewrite the
   * announcement) keep it. Returns its id, or null if it could not be sent either; never fails the post.
   */
  private suspend fun explainFailedForward(messageId: String, targetChannel: MessageChannel): String? = try {
    answerService.sendMessage(destination = targetChannel, text = FORWARD_FAILED_TEXT).await()
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    BotMetrics.handlerError("HallOfFameService", "forward_explanation")
    LOG.error("Failed to explain the missing forward of message $messageId", e)
    null
  }

  private suspend fun updatePostedMessage(messageId: String, guildId: String, newCount: Int) {
    if (debug) LOG.debug("Updating posted Hall of Fame message for $messageId in $guildId to count $newCount")
    val currentJda = jda ?: return

    val hallOfFameMessage = hallOfFameConnector.getMessage(messageId) ?: return
    val announcementMessageId = hallOfFameMessage.hofMessageId ?: run {
      if (debug) LOG.debug("No hofMessageId found for $messageId, falling back to dependencies")
      val dependencies = dependencyConnector.getDependencies(messageId)
      dependencies.firstOrNull() ?: return
    }

    val dataMessage = messageDataConnector.get(messageId) ?: return
    val hallOfFameInfo = hallOfFameConnector.getHallOfFameInfo(guildId) ?: return

    try {
      val guild = currentJda.getGuildById(guildId) ?: return
      val targetChannel = guild.getTextChannelById(hallOfFameInfo.channelId) ?: return

      val announcementMessage = targetChannel.retrieveMessageById(announcementMessageId).await()
      val newText = "Message reached $newCount reactions! 🎉\nOriginal message: ${dataMessage.url}"
      announcementMessage.editMessage(newText).queue()

      LOG.info("Updated Hall of Fame announcement for message $messageId: $newCount reactions")
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BotMetrics.handlerError("HallOfFameService", "update_announcement")
      LOG.error("Failed to update Hall of Fame announcement for $messageId", e)
    }
  }
}
