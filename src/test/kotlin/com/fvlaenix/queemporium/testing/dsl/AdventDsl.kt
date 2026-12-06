package com.fvlaenix.queemporium.testing.dsl

import com.fvlaenix.queemporium.commands.advent.AdventCommand
import com.fvlaenix.queemporium.commands.advent.AdventData
import com.fvlaenix.queemporium.testing.fixture.awaitAll
import com.fvlaenix.queemporium.testing.trace.ScenarioTraceCollector
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.session.ReadyEvent
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AdventDsl(
  private val setupContext: BotTestSetupContext,
  private val scenarioBuilder: com.fvlaenix.queemporium.testing.scenario.ScenarioBuilder? = null
) {
  private val adventDataConnector get() = setupContext.adventDataConnector
  private val answerService get() = setupContext.answerService
  private val envWithTime get() = setupContext.envWithTime

  /**
   * Configures the Advent calendar by sending the real `/shogun-sama start-advent` command as an admin
   * (command parsing, admin check, top-messages query and scheduling all run for real).
   *
   * **Use commands to configure, connectors to verify.** Seed the data the command works on (messages with
   * different numbers of reactions, see [adventMessage]) through the fixture, call this method, and check the result via
   * [expectQueue] / [expectEntryPosted] (they read the state through `AdventDataConnector`).
   *
   * The command takes the top-`count` messages of the year by reactions and spreads them between `start` and
   * `finish` (the lowest ranked is revealed first). Every line after the first one is a separate batch of
   * parameters, so [command] may hold several lines, one batch per line:
   *
   * ```
   * advent.configureViaCommand(
   *   guildId = "test-guild", postChannelId = "advent-reveals",
   *   command = """
   *     start:01-12-2024-00:00 finish:01-01-2025-00:00 count:24
   *     start:01-12-2024-00:00 finish:01-01-2025-00:00 count:3 channelId:<id>
   *   """.trimIndent()
   * )
   * ```
   *
   * Outside a scenario the command is processed before this method returns. Inside a `scenario { }` it is queued as a
   * step, so the returned [AdventCommandResult] is filled in when that step has run.
   *
   * @param expectError when `null` the command must schedule at least one entry; otherwise it must be rejected
   * (nothing scheduled) with a reply containing this text.
   */
  fun configureViaCommand(
    guildId: String,
    postChannelId: String,
    adminUserId: String = "admin",
    command: String,
    expectError: String? = null
  ): AdventCommandResult = sendStartAdvent(guildId, postChannelId, adminUserId, command, expectError)

  /**
   * Same as the [command] overload, but builds the single parameter line from named arguments.
   * `null` arguments are left out, so the command defaults (derived from the clock) apply.
   */
  fun configureViaCommand(
    guildId: String,
    postChannelId: String,
    adminUserId: String = "admin",
    start: String? = null,
    finish: String? = null,
    count: Int? = null,
    year: Int? = null,
    sourceChannelId: String? = null,
    expectError: String? = null
  ): AdventCommandResult {
    val parts = mutableListOf<String>()
    start?.let { parts.add("start:$it") }
    finish?.let { parts.add("finish:$it") }
    count?.let { parts.add("count:$it") }
    year?.let { parts.add("year:$it") }
    sourceChannelId?.let { parts.add("channelId:${setupContext.channel(guildId, it).id}") }
    return sendStartAdvent(guildId, postChannelId, adminUserId, parts.joinToString(" "), expectError)
  }

  /**
   * Replacement for the old `scheduleMultipleEntries`: [count] entries, the first at [start], then one every
   * [interval] (the last one at `start + interval * (count - 1)`). The command works with minute precision,
   * so both must be whole minutes. [year] picks the 01-12-(year-1) .. 01-12-year window of messages; by default
   * it comes from the clock, like in production.
   */
  fun configureViaCommand(
    guildId: String,
    postChannelId: String,
    adminUserId: String = "admin",
    start: Instant,
    interval: Duration,
    count: Int,
    year: Int? = null,
    expectError: String? = null
  ): AdventCommandResult {
    require(interval.inWholeMilliseconds % 60_000 == 0L && start.toEpochMilli() % 60_000 == 0L) {
      "start-advent works with minute precision: start=$start interval=$interval"
    }
    val finish = start.plusMillis(interval.inWholeMilliseconds * (count - 1))
    return configureViaCommand(
      guildId = guildId,
      postChannelId = postChannelId,
      adminUserId = adminUserId,
      start = ADVENT_COMMAND_FORMAT.format(start),
      finish = ADVENT_COMMAND_FORMAT.format(finish),
      count = count,
      year = year,
      expectError = expectError
    )
  }

  private fun sendStartAdvent(
    guildId: String,
    postChannelId: String,
    adminUserId: String,
    parameterLines: String,
    expectError: String?
  ): AdventCommandResult {
    val commandText = if (parameterLines.isBlank()) AdventCommand.COMMAND_PREFIX
    else "${AdventCommand.COMMAND_PREFIX}\n$parameterLines"
    val result = AdventCommandResult()
    val postGuildId = setupContext.guild(guildId).id

    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.configureViaCommand",
        "guildId" to guildId,
        "postChannelId" to postChannelId,
        "adminUserId" to adminUserId,
        "command" to commandText,
        "expectError" to expectError
      )
    )

    var repliesBefore = 0
    var entriesBefore = 0
    val remember: suspend () -> Unit = {
      repliesBefore = answerService?.answers?.size ?: 0
      entriesBefore = adventDataConnector.getAdvents().count { it.guildPostId == postGuildId }
    }
    val verify: suspend () -> Unit = {
      val replies = answerService?.answers?.drop(repliesBefore)?.map { it.text } ?: emptyList()
      val entriesAfter = adventDataConnector.getAdvents().count { it.guildPostId == postGuildId }
      result.fill(replies, entriesAfter - entriesBefore)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf(
          "check" to "adventData.configureViaCommand",
          "scheduled" to result.scheduledEntries,
          "replies" to replies
        )
      )
      if (expectError == null) {
        if (result.scheduledEntries <= 0) {
          throw AssertionError("`$commandText` scheduled no advent entries; replies: $replies")
        }
      } else {
        if (result.scheduledEntries != 0) {
          throw AssertionError("`$commandText` should have been rejected, but scheduled ${result.scheduledEntries} entries")
        }
        if (replies.none { it.contains(expectError) }) {
          throw AssertionError("Expected a reply containing '$expectError' for `$commandText`, got: $replies")
        }
      }
    }

    if (scenarioBuilder != null) {
      scenarioBuilder.expect("advent.configureViaCommand: remember state") { remember() }
      scenarioBuilder.sendMessage(guildId, postChannelId, adminUserId, commandText)
      scenarioBuilder.awaitAll("advent.configureViaCommand")
      scenarioBuilder.expect("advent.configureViaCommand: check result") { verify() }
      return result
    }

    val guild = setupContext.guild(guildId)
    val channel = setupContext.channel(guild, postChannelId)
    val user = resolveUser(adminUserId)

    runBlocking {
      remember()
      setupContext.envWithTime.environment.sendMessage(
        guildName = guild.name,
        channelName = channel.name,
        user = user,
        message = commandText
      )
      setupContext.envWithTime.awaitAll()
      verify()
    }
    return result
  }

  /**
   * Writes entries straight into `AdventDataConnector`, bypassing the command (no parsing, no admin check, no top
   * query, descriptions are made up by the test).
   *
   * Migration (QUEEMPORIUM-2): give the fixture messages different numbers of reactions
   * ([adventMessage]), then call [configureViaCommand]; the posts are then announced with the
   * command's own texts, so assert with [expectEntryPosted] (which message was forwarded) instead of the
   * old custom descriptions. Keep the connector for reading the state only.
   */
  @Deprecated(
    "Seeds the Advent queue through the connector. Send the real command instead: " +
        "advent.configureViaCommand(guildId, postChannelId, start = ..., interval = ..., count = ...)",
    ReplaceWith("configureViaCommand(guildId, postChannelId, start = TODO(), interval = TODO(), count = entries.size)")
  )
  fun scheduleEntries(
    guildId: String,
    postChannelId: String,
    entries: List<Triple<String, String, Instant>>,
    restartLoop: Boolean = true
  ) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.scheduleEntries",
        "guildId" to guildId,
        "postChannelId" to postChannelId,
        "entries" to entries.map {
          mapOf(
            "messageId" to it.first,
            "description" to it.second,
            "epoch" to it.third.toEpochMilli()
          )
        },
        "restartLoop" to restartLoop
      )
    )

    val adventDataList = entries.map { (messageId, description, revealTime) ->
      AdventData(
        messageId = messageId,
        messageDescription = description,
        guildPostId = setupContext.guild(guildId).id,
        channelPostId = setupContext.channel(guildId, postChannelId).id,
        epoch = revealTime.toEpochMilli(),
        isRevealed = false
      )
    }

    runBlocking { adventDataConnector.initializeAdvent(adventDataList) }

    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "adventData.initialize",
        "inserted" to adventDataList.size,
        "total" to runBlocking { adventDataConnector.getAdvents() }.size
      )
    )

    if (restartLoop) {
      restartAdventLoop()
      val timeController = envWithTime.timeController
      if (timeController != null) {
        val currentTime = timeController.getCurrentTime()
        val hasOnlyFutureEntries = adventDataList.all { it.epoch > currentTime.toEpochMilli() }
        if (hasOnlyFutureEntries) {
          runBlocking { envWithTime.awaitAll() }
        }
      }
    }
  }

  /** See [scheduleEntries] for the migration steps. */
  @Deprecated(
    "Seeds the Advent queue through the connector. Send the real command instead: " +
        "advent.configureViaCommand(guildId, postChannelId, start = startTime, interval = interval, count = entries.size)",
    ReplaceWith("configureViaCommand(guildId, postChannelId, start = startTime, interval = interval, count = entries.size)")
  )
  fun scheduleMultipleEntries(
    guildId: String,
    postChannelId: String,
    entries: List<Pair<String, String>>,
    startTime: Instant,
    interval: Duration,
    restartLoop: Boolean = true
  ) {
    val triples = entries.mapIndexed { index, (messageId, description) ->
      val revealTime = startTime.plusMillis(interval.inWholeMilliseconds * index)
      Triple(messageId, description, revealTime)
    }
    @Suppress("DEPRECATION")
    scheduleEntries(guildId, postChannelId, triples, restartLoop)
  }

  suspend fun advanceToNextReveal() {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.advanceToNextReveal"
      )
    )
    val timeController = envWithTime.timeController
      ?: throw IllegalStateException("TimeController is required for advanceToNextReveal. Use withVirtualTime in test setup.")

    val nextEntry = adventDataConnector.getAdvents()
      .filter { !it.isRevealed }
      .minByOrNull { it.epoch }
      ?: throw IllegalStateException("No unrevealed Advent entries found")

    val currentTime = timeController.getCurrentTime()
    val nextRevealTime = Instant.ofEpochMilli(nextEntry.epoch)
    val duration = java.time.Duration.between(currentTime, nextRevealTime)

    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "adventData.nextUnrevealed",
        "nextMessageId" to nextEntry.messageId,
        "nextEpoch" to nextEntry.epoch,
        "currentEpoch" to currentTime.toEpochMilli()
      )
    )

    if (duration.toMillis() > 0) {
      timeController.advanceTime(duration.toMillis().milliseconds)
    }
    envWithTime.awaitAll()
  }

  suspend fun revealAllEntries() {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.revealAllEntries"
      )
    )
    val timeController = envWithTime.timeController
      ?: throw IllegalStateException("TimeController is required for revealAllEntries. Use withVirtualTime in test setup.")

    val lastEntry = adventDataConnector.getAdvents()
      .filter { !it.isRevealed }
      .maxByOrNull { it.epoch }
      ?: return

    val currentTime = timeController.getCurrentTime()
    val lastRevealTime = Instant.ofEpochMilli(lastEntry.epoch)
    val duration = java.time.Duration.between(currentTime, lastRevealTime)

    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "adventData.lastUnrevealed",
        "lastMessageId" to lastEntry.messageId,
        "lastEpoch" to lastEntry.epoch,
        "currentEpoch" to currentTime.toEpochMilli()
      )
    )

    if (duration.toMillis() > 0) {
      timeController.advanceTime(duration.toMillis().milliseconds)
    }
    envWithTime.awaitAll()
  }

  suspend fun advanceTime(
    duration: Duration
  ) {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.advanceTime",
        "durationMs" to duration.inWholeMilliseconds
      )
    )
    val timeController = envWithTime.timeController
      ?: throw IllegalStateException("TimeController is required for advanceTime. Use withVirtualTime in test setup.")

    timeController.advanceTime(duration)
    envWithTime.awaitAll()
  }

  fun expectQueue(
    description: String = "advent.expectQueue",
    block: AdventQueueExpectation.() -> Unit
  ) {
    val expectation = AdventQueueExpectation().apply(block)
    val desc = "$description(${expectation.expectedUnrevealedCount}:${expectation.expectedRevealedCount})"

    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "advent.expectQueue",
          "expectedUnrevealed" to expectation.expectedUnrevealedCount,
          "expectedRevealed" to expectation.expectedRevealedCount
        )
      )

      val unrevealed = getUnrevealedCount()
      val revealed = getRevealedCount()

      ScenarioTraceCollector.logDslDbCheck(
        mapOf(
          "check" to "adventData.queueCounts",
          "unrevealed" to unrevealed,
          "revealed" to revealed
        )
      )

      expectation.expectedUnrevealedCount?.let { expected ->
        if (unrevealed != expected) {
          throw AssertionError("Expected $expected unrevealed entries, but found $unrevealed")
        }
      }

      expectation.expectedRevealedCount?.let { expected ->
        if (revealed != expected) {
          throw AssertionError("Expected $expected revealed entries, but found $revealed")
        }
      }
    }

    scenarioBuilder?.expect(desc) { assertion() } ?: runBlocking { assertion() }
  }

  fun expectMessagePosted(
    channelId: String,
    textContains: String
  ) {
    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "advent.expectMessagePosted",
          "channelId" to channelId,
          "textContains" to textContains
        )
      )

      val service = answerService ?: throw AssertionError("MockAnswerService is required to assert advent messages")
      val found = service.answers.any { it.channelId == channelId && it.text.contains(textContains) }
      if (!found) {
        throw AssertionError("No advent message in channel $channelId contains '$textContains'")
      }
    }

    scenarioBuilder?.expect("advent.expectMessagePosted") { assertion() } ?: runBlocking { assertion() }
  }

  /**
   * Checks that the original message [originalMessageId] was forwarded to [channelId], i.e. that the calendar
   * revealed exactly this entry (the announcement text itself is produced by the command and ranks messages by reactions).
   */
  fun expectEntryPosted(
    channelId: String,
    originalMessageId: String
  ) {
    val assertion: suspend () -> Unit = {
      ScenarioTraceCollector.logDslAssert(
        mapOf(
          "assert" to "advent.expectEntryPosted",
          "channelId" to channelId,
          "originalMessageId" to originalMessageId
        )
      )
      val service = answerService ?: throw AssertionError("MockAnswerService is required to assert advent messages")
      val found = service.answers.any { it.channelId == channelId && it.forwardFrom == originalMessageId }
      if (!found) {
        throw AssertionError("Message $originalMessageId was not forwarded to channel $channelId")
      }
    }

    scenarioBuilder?.expect("advent.expectEntryPosted") { assertion() } ?: runBlocking { assertion() }
  }

  fun getRevealedCount(): Int {
    val count = runBlocking { adventDataConnector.getAdvents() }.count { it.isRevealed }
    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "adventData.revealedCount",
        "count" to count
      )
    )
    return count
  }

  fun getUnrevealedCount(): Int {
    val count = runBlocking { adventDataConnector.getAdvents() }.count { !it.isRevealed }
    ScenarioTraceCollector.logDslDbCheck(
      mapOf(
        "check" to "adventData.unrevealedCount",
        "count" to count
      )
    )
    return count
  }

  fun restartAdventLoop() {
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "advent.restartAdventLoop"
      )
    )
    val adventCommand = org.koin.core.context.GlobalContext.get().get<AdventCommand>()
    val readyEvent = mockk<ReadyEvent>()
    every { readyEvent.jda } returns envWithTime.environment.jda
    adventCommand.onEvent(readyEvent)
  }

  private fun resolveUser(idOrName: String): User {
    setupContext.envWithTime.userMap[idOrName]?.let { return it }

    setupContext.envWithTime.environment.jda.users.find { it.id == idOrName || it.name == idOrName }?.let { return it }

    setupContext.envWithTime.environment.jda.guilds
      .flatMap { it.members }
      .map { it.user }
      .firstOrNull { it.id == idOrName || it.name == idOrName }
      ?.let { return it }

    return setupContext.envWithTime.environment.createUser(idOrName, false)
  }
}

private val ADVENT_COMMAND_FORMAT: java.time.format.DateTimeFormatter =
  java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy-HH:mm").withZone(java.time.ZoneOffset.UTC)

/**
 * What the bot did in response to `/shogun-sama start-advent`: its replies and how many queue entries were created.
 * When the command was queued in a `scenario { }`, the fields are filled once that step has run.
 */
class AdventCommandResult {
  var replies: List<String> = emptyList()
    private set
  var scheduledEntries: Int = 0
    private set

  internal fun fill(replies: List<String>, scheduledEntries: Int) {
    this.replies = replies
    this.scheduledEntries = scheduledEntries
  }
}

class AdventQueueExpectation {
  internal var expectedUnrevealedCount: Int? = null
    private set
  internal var expectedRevealedCount: Int? = null
    private set

  fun unrevealedCount(expected: Int) {
    expectedUnrevealedCount = expected
  }

  fun revealedCount(expected: Int) {
    expectedRevealedCount = expected
  }
}
