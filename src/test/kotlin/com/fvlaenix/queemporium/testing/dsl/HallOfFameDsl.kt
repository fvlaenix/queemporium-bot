package com.fvlaenix.queemporium.testing.dsl

import com.fvlaenix.queemporium.commands.halloffame.HallOfFameCommand
import com.fvlaenix.queemporium.database.EmojiData
import com.fvlaenix.queemporium.database.HallOfFameInfo
import com.fvlaenix.queemporium.database.HallOfFameState
import com.fvlaenix.queemporium.database.MessageEmojiData
import com.fvlaenix.queemporium.testing.fixture.awaitAll
import com.fvlaenix.queemporium.testing.trace.ScenarioTraceCollector
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.session.ReadyEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

class HallOfFameDsl(
  private val setupContext: BotTestSetupContext,
  private val scenarioBuilder: com.fvlaenix.queemporium.testing.scenario.ScenarioBuilder? = null
) {
  private val hallOfFameConnector get() = setupContext.hallOfFameConnector

  /**
   * Configures Hall of Fame by sending the real `/shogun-sama set-hall-of-fame <threshold> <channel>` command as an
   * admin (guild/admin checks, threshold and channel validation and the histogram reply all run for real), and then
   * checks the outcome: the success reply and, through `HallOfFameConnector.getHallOfFameInfo`, the stored
   * configuration.
   *
   * **Use commands to configure, connectors to verify.** Seed messages and reactions with the fixture or
   * [seedMessageToCount], configure with this method, verify with [expectQueued] / [expectNotQueued].
   *
   * By default the command is typed in the Hall of Fame channel itself (`this-channel`); pass [commandChannelId]
   * to type it elsewhere, which sends the channel id instead. Outside a `scenario { }` the command is processed
   * before the method returns; inside a scenario it is queued as a step and the returned
   * [HallOfFameCommandResult] is filled when that step has run.
   *
   * @param expectError when `null` the configuration must succeed; otherwise the command must be rejected (the stored
   * configuration stays as it was) with a reply containing this text, e.g. "Threshold must be a positive number".
   */
  fun configureViaCommand(
    guildId: String,
    hallOfFameChannelId: String,
    threshold: Int = 5,
    adminUserId: String = "admin",
    commandChannelId: String? = null,
    expectError: String? = null
  ): HallOfFameCommandResult {
    val targetChannelId = setupContext.channel(guildId, hallOfFameChannelId).id
    val channelSpec = if (commandChannelId == null) "this-channel" else targetChannelId
    return sendSetHallOfFame(
      guildId = guildId,
      commandChannelId = commandChannelId ?: hallOfFameChannelId,
      adminUserId = adminUserId,
      arguments = "$threshold $channelSpec",
      expectError = expectError,
      expectedInfo = HallOfFameInfo(setupContext.guild(guildId).id, targetChannelId, threshold)
    )
  }

  /**
   * Like [configureViaCommand], but sends [arguments] (everything after `/shogun-sama set-hall-of-fame`) as they are,
   * to test malformed input: `"0 this-channel"`, `"abc this-channel"`, `"5"`, `"5 no-such-channel"`.
   */
  fun configureViaCommand(
    guildId: String,
    commandChannelId: String,
    adminUserId: String = "admin",
    arguments: String,
    expectError: String? = null
  ): HallOfFameCommandResult = sendSetHallOfFame(guildId, commandChannelId, adminUserId, arguments, expectError, null)

  private fun sendSetHallOfFame(
    guildId: String,
    commandChannelId: String,
    adminUserId: String,
    arguments: String,
    expectError: String?,
    expectedInfo: HallOfFameInfo?
  ): HallOfFameCommandResult {
    val commandText = "$SET_HALL_OF_FAME_COMMAND $arguments"
    val realGuildId = setupContext.guild(guildId).id
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.configureViaCommand",
        "guildId" to guildId,
        "commandChannelId" to commandChannelId,
        "adminUserId" to adminUserId,
        "command" to commandText,
        "expectError" to expectError
      )
    )

    val result = HallOfFameCommandResult()
    var repliesBefore = 0
    var infoBefore: HallOfFameInfo? = null
    val remember: suspend () -> Unit = {
      repliesBefore = setupContext.answerService?.answers?.size ?: 0
      infoBefore = hallOfFameConnector.getHallOfFameInfo(realGuildId)
    }
    val verify: suspend () -> Unit = {
      val replies = setupContext.answerService?.answers?.drop(repliesBefore)?.map { it.text } ?: emptyList()
      val infoAfter = hallOfFameConnector.getHallOfFameInfo(realGuildId)
      result.fill(replies)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf("check" to "hof.configureViaCommand", "info" to infoAfter, "replies" to replies)
      )
      if (expectError == null) {
        if (replies.none { it.contains(CONFIGURED_REPLY) }) {
          throw AssertionError("`$commandText` was not accepted: expected '$CONFIGURED_REPLY', got $replies")
        }
        if (expectedInfo != null && infoAfter != expectedInfo) {
          throw AssertionError("Hall of Fame configuration is $infoAfter, expected $expectedInfo")
        }
      } else {
        if (replies.none { it.contains(expectError) }) {
          throw AssertionError("Expected a reply containing '$expectError' for `$commandText`, got: $replies")
        }
        if (infoAfter != infoBefore) {
          throw AssertionError("Rejected `$commandText` must not change the configuration: $infoBefore -> $infoAfter")
        }
      }
    }

    if (scenarioBuilder != null) {
      scenarioBuilder.expect("hof.configureViaCommand: remember state") { remember() }
      scenarioBuilder.sendMessage(guildId, commandChannelId, adminUserId, commandText)
      scenarioBuilder.awaitAll("hof.configureViaCommand")
      scenarioBuilder.expect("hof.configureViaCommand: check result") { verify() }
      return result
    }

    val guild = setupContext.guild(guildId)
    val channel = setupContext.channel(guild, commandChannelId)
    val adminUser = setupContext.resolveUser(adminUserId)
    runBlocking {
      remember()
      setupContext.envWithTime.environment.sendMessage(
        guildName = guild.name,
        channelName = channel.name,
        user = adminUser,
        message = commandText
      )
      setupContext.envWithTime.awaitAll()
      verify()
    }
    return result
  }

  /**
   * Approves the backlog like an admin does, with the real `/shogun-sama hall-of-fame oldest <max-age>` command
   * (needs the `HALL_OF_FAME_OLDEST` feature). Candidates above the threshold are queued by the command itself.
   * [maxAge] is `<n>h`, `<n>d` or `<n>w`. Expects the "Backlog approved!" reply, or, with [expectError], a rejection.
   */
  suspend fun approveBacklogViaCommand(
    guildId: String,
    commandChannelId: String,
    maxAge: String = "90d",
    adminUserId: String = "admin",
    expectError: String? = null
  ): HallOfFameCommandResult {
    val commandText = "$OLDEST_COMMAND $maxAge"
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.approveBacklogViaCommand",
        "guildId" to guildId,
        "command" to commandText,
        "expectError" to expectError
      )
    )
    val guild = setupContext.guild(guildId)
    val channel = setupContext.channel(guild, commandChannelId)
    val repliesBefore = setupContext.answerService?.answers?.size ?: 0
    setupContext.envWithTime.environment.sendMessage(
      guildName = guild.name,
      channelName = channel.name,
      user = setupContext.resolveUser(adminUserId),
      message = commandText
    )
    setupContext.envWithTime.awaitAll()

    val replies = setupContext.answerService?.answers?.drop(repliesBefore)?.map { it.text } ?: emptyList()
    val expected = expectError ?: "Backlog approved!"
    if (replies.none { it.contains(expected) }) {
      throw AssertionError("Expected a reply containing '$expected' for `$commandText`, got: $replies")
    }
    return HallOfFameCommandResult().also { it.fill(replies) }
  }

  @Deprecated(
    "Use configureViaCommand: it sends the same command and also checks the reply and the stored configuration",
    ReplaceWith("configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)")
  )
  fun configure(
    guildId: String,
    hallOfFameChannelId: String,
    threshold: Int = 5,
    adminUserId: String = "admin"
  ) {
    configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)
  }

  @Deprecated(
    "Use configureViaCommand",
    ReplaceWith("configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)")
  )
  fun configureBlocking(
    guildId: String,
    hallOfFameChannelId: String,
    threshold: Int = 5,
    adminUserId: String = "admin"
  ) {
    configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)
  }

  @Deprecated(
    "Use configureViaCommand",
    ReplaceWith("configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)")
  )
  fun configureHallOfFame(
    guildId: String,
    hallOfFameChannelId: String,
    threshold: Int = 5,
    adminUserId: String = "admin"
  ) {
    configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)
  }

  @Deprecated(
    "Use configureViaCommand",
    ReplaceWith("configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)")
  )
  fun configureHallOfFameBlocking(
    guildId: String,
    hallOfFameChannelId: String,
    threshold: Int = 5,
    adminUserId: String = "admin"
  ) {
    configureViaCommand(guildId, hallOfFameChannelId, threshold, adminUserId)
  }

  /**
   * Marks the backlog as approved straight in `HallOfFameConnector`, skipping the admin command.
   * Use [approveBacklogViaCommand] (`/shogun-sama hall-of-fame oldest <max-age>`) instead.
   */
  @Deprecated(
    "Writes to the connector. Send the real command: hallOfFame.approveBacklogViaCommand(guildId, channelId, \"90d\")",
    ReplaceWith("approveBacklogViaCommand(guildId, TODO(\"channel the command is typed in\"), \"\${maxAgeDays}d\")")
  )
  fun approveBacklog(

    guildId: String,
    maxAgeDays: Long = 90
  ) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.approveBacklog",
        "guildId" to guildId,
        "maxAgeDays" to maxAgeDays
      )
    )
    val currentTime =
      setupContext.envWithTime.timeController?.getCurrentTime()?.toEpochMilli() ?: System.currentTimeMillis()
    val maxAgeMillis = maxAgeDays * 24 * 60 * 60 * 1000
    runBlocking { hallOfFameConnector.markMessagesAsToSend(guildId, maxAgeMillis, currentTime) }
  }

  fun seedEmojiReactions(
    guildId: String,
    channelId: String,
    messageIndex: Int,
    emoji: String = "⭐",
    userIds: List<String>
  ) {
    val guild = setupContext.guild(guildId)
    val channel = setupContext.channel(guild, channelId)
    val message = setupContext.message(channel, messageIndex, MessageOrder.OLDEST_FIRST)
    seedEmojiReactions(message, emoji, userIds)
  }

  // TODO should be emojies service responsibility
  fun seedMessageToCount(
    guildId: String,
    channelId: String,
    messageIndex: Int,
    count: Int,
    emoji: String = "⭐"
  ) {
    val userIds = (1..count).map { "hof-reaction-$it" }
    val guild = setupContext.guild(guildId)
    userIds.forEach { id ->
      if (setupContext.envWithTime.userMap[id] == null) {
        val user = setupContext.envWithTime.environment.createUser(id)
        setupContext.envWithTime.environment.createMember(guild, user)
      }
    }
    seedEmojiReactions(guildId, channelId, messageIndex, emoji, userIds)
  }

  fun seedEmojiReactions(
    message: Message,
    emoji: String,
    userIds: List<String>
  ) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.seedEmojiReactions",
        "messageId" to message.id,
        "emoji" to emoji,
        "userIds" to userIds
      )
    )

    val emojiDataConnector = setupContext.emojiDataConnector
    val messageEmojiDataConnector = setupContext.messageEmojiDataConnector

    userIds.forEach { userId ->
      val user = setupContext.resolveUser(userId)
      runBlocking { emojiDataConnector.insert(
        EmojiData(
          messageId = message.id,
          emojiId = emoji,
          authorId = user.id
        )
      ) }
    }

    val newCount = (runBlocking { messageEmojiDataConnector.get(message.id) }?.count ?: 0) + userIds.size
    runBlocking { messageEmojiDataConnector.insert(MessageEmojiData(message.id, newCount)) }

    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "hof.seededEmojiCount",
        "messageId" to message.id,
        "count" to newCount
      )
    )
  }

  suspend fun triggerRetrieveJob() {
    ScenarioTraceCollector.logDslAction(
      mapOf("action" to "hof.triggerRetrieveJob")
    )
    advanceTimeInternal(9.hours, "hof.triggerRetrieveJob")
  }

  suspend fun triggerSendJob() {
    ScenarioTraceCollector.logDslAction(
      mapOf("action" to "hof.triggerSendJob")
    )
    advanceTimeInternal(6.hours, "hof.triggerSendJob")
  }

  suspend fun triggerBothJobs() {
    triggerRetrieveJob()
    triggerSendJob()
  }

  suspend fun recheckMessage(messageId: String, guildId: String) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.recheckMessage",
        "messageId" to messageId,
        "guildId" to guildId
      )
    )
    val command = org.koin.core.context.GlobalContext.get().get<HallOfFameCommand>()
    command.recheckMessage(messageId, guildId)
    setupContext.envWithTime.awaitAll()
  }

  suspend fun recheckMessage(message: Message, guildId: String) = recheckMessage(message.id, guildId)

  suspend fun recheckGuild(guildId: String) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "hof.recheckGuild",
        "guildId" to guildId
      )
    )
    val command = org.koin.core.context.GlobalContext.get().get<HallOfFameCommand>()
    command.recheckGuild(guildId)
    setupContext.envWithTime.awaitAll()
  }

  fun expectQueued(
    messageId: String,
    isSent: Boolean? = null
  ) {
    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "hof.expectQueued",
          "messageId" to messageId,
          "isSent" to isSent
        )
      )

      val entry = hallOfFameConnector.getMessage(messageId)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf(
          "check" to "hof.queueEntry",
          "messageId" to messageId,
          "entry" to entry
        )
      )
      if (entry == null) {
        throw AssertionError("Hall of Fame entry for $messageId is missing")
      }
      isSent?.let { expected ->
        val actualIsSent = entry.state == HallOfFameState.POSTED
        if (actualIsSent != expected) {
          throw AssertionError("Expected Hall of Fame entry isSent=$expected but was $actualIsSent (state=${entry.state})")
        }
      }
    }

    scenarioBuilder?.expect("hof.expectQueued") { assertion() } ?: runBlocking { assertion() }
  }

  fun expectNotQueued(messageId: String) {
    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "hof.expectNotQueued",
          "messageId" to messageId
        )
      )
      val entry = hallOfFameConnector.getMessage(messageId)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf(
          "check" to "hof.queueEntry",
          "messageId" to messageId,
          "entry" to entry
        )
      )
      if (entry != null) {
        throw AssertionError("Hall of Fame entry for $messageId should not exist")
      }
    }
    scenarioBuilder?.expect("hof.expectNotQueued") { assertion() } ?: runBlocking { assertion() }
  }

  fun expectAnnouncementUpdated(messageId: String, expectedCount: Int) {
    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "hof.expectAnnouncementUpdated",
          "messageId" to messageId,
          "expectedCount" to expectedCount
        )
      )
      val service = setupContext.answerService
        ?: throw AssertionError("MockAnswerService required to assert announcement updates")
      val found = service.answers.any { answer ->
        answer.text.contains("$expectedCount reactions")
      }
      if (!found) {
        throw AssertionError("Announcement for $messageId was not updated to $expectedCount reactions")
      }
    }
    scenarioBuilder?.expect("hof.expectAnnouncementUpdated") { assertion() } ?: runBlocking { assertion() }
  }

  fun expectQueued(message: Message, isSent: Boolean? = null) = expectQueued(message.id, isSent)

  fun expectNotQueued(message: Message) = expectNotQueued(message.id)

  fun restartJobs() {
    ScenarioTraceCollector.logDslAction(
      mapOf("action" to "hof.restartJobs")
    )
    val command = org.koin.core.context.GlobalContext.get().get<HallOfFameCommand>()
    val readyEvent = mockk<ReadyEvent>()
    every { readyEvent.jda } returns setupContext.envWithTime.environment.jda
    command.onEvent(readyEvent)
  }

  fun awaitProcessing(description: String = "hof.awaitProcessing") {
    if (scenarioBuilder != null) {
      scenarioBuilder.awaitAll(description)
    } else {
      runBlocking { setupContext.envWithTime.awaitAll() }
    }
  }

  private suspend fun advanceTimeInternal(duration: Duration, description: String) {
    val timeController = setupContext.envWithTime.timeController
      ?: throw IllegalStateException("TimeController is required for $description. Use withVirtualTime in test setup.")
    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "hof.timeAdvance",
        "durationMs" to duration.inWholeMilliseconds
      )
    )
    timeController.advanceTime(duration)
    setupContext.envWithTime.awaitAll()
  }
}

private const val SET_HALL_OF_FAME_COMMAND = "/shogun-sama set-hall-of-fame"
private const val OLDEST_COMMAND = "/shogun-sama hall-of-fame oldest"
private const val CONFIGURED_REPLY = "Hall of Fame configured successfully"

/**
 * The bot's replies to a Hall of Fame command. When the command was queued in a `scenario { }`, the replies are
 * filled in once that step has run.
 */
class HallOfFameCommandResult {
  var replies: List<String> = emptyList()
    private set

  internal fun fill(replies: List<String>) {
    this.replies = replies
  }
}
