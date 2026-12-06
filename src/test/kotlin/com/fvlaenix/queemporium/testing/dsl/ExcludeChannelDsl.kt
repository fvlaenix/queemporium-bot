package com.fvlaenix.queemporium.testing.dsl

import com.fvlaenix.queemporium.commands.ExcludeChannelCommand
import com.fvlaenix.queemporium.database.GuildInfoConnector
import com.fvlaenix.queemporium.testing.fixture.awaitAll
import com.fvlaenix.queemporium.testing.scenario.ScenarioBuilder
import com.fvlaenix.queemporium.testing.trace.ScenarioTraceCollector
import kotlinx.coroutines.runBlocking

/**
 * Excluded channels, driven by the real commands (QUEEMPORIUM-2, phase 3).
 *
 * The command works on the channel it is typed in and needs the `EXCLUDE_CHANNEL` feature:
 *  * [addViaCommand] sends [ExcludeChannelCommand.COMMAND_ADD_TO_EXCLUDE] (`/shogun-sama beg-remove-decree`): the
 *    channel stops being watched;
 *  * [removeViaCommand] sends [ExcludeChannelCommand.COMMAND_REMOVE_FROM_EXCLUDE] (`/shogun-sama beg-add-decree`): the
 *    channel is watched again.
 *
 * (The command texts read the other way round than what they do; the constants say what they do.)
 *
 * **Use commands to configure, connectors to verify.** Both methods check the outcome through
 * `GuildInfoConnector.isChannelExcluded`: with the default `expectReply = null` the command has to succeed (its
 * success reply, the channel is excluded / not excluded afterwards); with `expectReply = "..."` the command has to
 * answer with that text and leave the state as it was (no-op replies, the admin check, ...).
 *
 * Outside a `scenario { }` the command is processed before the method returns; inside a scenario it is queued as a
 * step and the returned [ExcludeChannelCommandResult] is filled when that step has run.
 *
 * The bot only reacts to commands once it has started, so the exclusion cannot be set this way for the scanners that
 * read it while starting (`UploadPicturesCommand`, `RevengePicturesCommand`); those tests seed
 * [DuplicateDsl.excludeChannel] instead.
 */
class ExcludeChannelDsl(
  private val setupContext: BotTestSetupContext,
  private val scenarioBuilder: ScenarioBuilder? = null
) {
  private val guildInfoConnector by lazy { org.koin.core.context.GlobalContext.get().get<GuildInfoConnector>() }

  /** Excludes [channelId] (typed in that channel by [userId], an admin by default). */
  fun addViaCommand(
    guildId: String,
    channelId: String,
    userId: String = "admin",
    expectReply: String? = null
  ): ExcludeChannelCommandResult = send(
    guildId, channelId, userId, ExcludeChannelCommand.COMMAND_ADD_TO_EXCLUDE,
    expectedExcluded = true, successReply = ADDED_REPLY, expectReply = expectReply
  )

  /** Makes [channelId] watched again (typed in that channel by [userId], an admin by default). */
  fun removeViaCommand(
    guildId: String,
    channelId: String,
    userId: String = "admin",
    expectReply: String? = null
  ): ExcludeChannelCommandResult = send(
    guildId, channelId, userId, ExcludeChannelCommand.COMMAND_REMOVE_FROM_EXCLUDE,
    expectedExcluded = false, successReply = REMOVED_REPLY, expectReply = expectReply
  )

  fun expectExcluded(guildId: String, channelId: String) = expectState(guildId, channelId, true)

  fun expectNotExcluded(guildId: String, channelId: String) = expectState(guildId, channelId, false)

  private fun expectState(guildId: String, channelId: String, excluded: Boolean) {
    val realGuildId = setupContext.guild(guildId).id
    val realChannelId = setupContext.channel(guildId, channelId).id
    val assertion: suspend () -> Unit = {
      val actual = guildInfoConnector.isChannelExcluded(realGuildId, realChannelId)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf("check" to "excludeChannel.isChannelExcluded", "channelId" to realChannelId, "excluded" to actual)
      )
      if (actual != excluded) {
        throw AssertionError("Channel $channelId excluded=$actual, expected $excluded")
      }
    }
    scenarioBuilder?.expect("excludeChannel.expect${if (excluded) "" else "Not"}Excluded") { assertion() }
      ?: runBlocking { assertion() }
  }

  private fun send(
    guildId: String,
    channelId: String,
    userId: String,
    commandText: String,
    expectedExcluded: Boolean,
    successReply: String,
    expectReply: String?
  ): ExcludeChannelCommandResult {
    val realGuildId = setupContext.guild(guildId).id
    val realChannelId = setupContext.channel(guildId, channelId).id
    ScenarioTraceCollector.logDslAction(
      mapOf(
        "action" to "excludeChannel.viaCommand",
        "guildId" to guildId,
        "channelId" to channelId,
        "userId" to userId,
        "command" to commandText,
        "expectReply" to expectReply
      )
    )

    val result = ExcludeChannelCommandResult()
    var repliesBefore = 0
    var excludedBefore = false
    val remember: suspend () -> Unit = {
      repliesBefore = setupContext.answerService?.answers?.size ?: 0
      excludedBefore = guildInfoConnector.isChannelExcluded(realGuildId, realChannelId)
    }
    val verify: suspend () -> Unit = {
      val replies = setupContext.answerService?.answers?.drop(repliesBefore)?.map { it.text } ?: emptyList()
      val excludedAfter = guildInfoConnector.isChannelExcluded(realGuildId, realChannelId)
      result.fill(replies, excludedAfter)
      ScenarioTraceCollector.logDslDbCheck(
        mapOf(
          "check" to "excludeChannel.viaCommand",
          "excludedBefore" to excludedBefore,
          "excludedAfter" to excludedAfter,
          "replies" to replies
        )
      )
      if (expectReply == null) {
        if (replies.none { it.contains(successReply) }) {
          throw AssertionError("`$commandText` was not accepted: expected '$successReply', got $replies")
        }
        if (excludedAfter != expectedExcluded) {
          throw AssertionError("After `$commandText` the channel is excluded=$excludedAfter, expected $expectedExcluded")
        }
      } else {
        if (replies.none { it.contains(expectReply) }) {
          throw AssertionError("Expected a reply containing '$expectReply' for `$commandText`, got: $replies")
        }
        if (excludedAfter != excludedBefore) {
          throw AssertionError("`$commandText` must not change the channel: excluded $excludedBefore -> $excludedAfter")
        }
      }
    }

    if (scenarioBuilder != null) {
      scenarioBuilder.expect("excludeChannel.viaCommand: remember state") { remember() }
      scenarioBuilder.sendMessage(guildId, channelId, userId, commandText)
      scenarioBuilder.awaitAll("excludeChannel.viaCommand")
      scenarioBuilder.expect("excludeChannel.viaCommand: check result") { verify() }
      return result
    }

    val guild = setupContext.guild(guildId)
    val channel = setupContext.channel(guild, channelId)
    val user = setupContext.resolveUser(userId)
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

  companion object {
    const val ADDED_REPLY = "if you beg me"
    const val REMOVED_REPLY = "I'm eyeing this channel now"
    const val ALREADY_EXCLUDED_REPLY = "I don't watch this channel anyway"
    const val NOT_EXCLUDED_REPLY = "I'm watching this channel as it is"
    const val ADMINS_ONLY_REPLY = "only admins can use this"
  }
}

/**
 * The bot's replies to an exclude-channel command and whether the channel was excluded afterwards. When the command
 * was queued in a `scenario { }`, the values are filled in once that step has run.
 */
class ExcludeChannelCommandResult {
  var replies: List<String> = emptyList()
    private set
  var excludedAfter: Boolean = false
    private set

  internal fun fill(replies: List<String>, excludedAfter: Boolean) {
    this.replies = replies
    this.excludedAfter = excludedAfter
  }
}
