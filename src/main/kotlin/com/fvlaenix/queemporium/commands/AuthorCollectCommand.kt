package com.fvlaenix.queemporium.commands

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.AuthorData
import com.fvlaenix.queemporium.database.AuthorDataConnector
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.await
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.events.session.ReadyEvent
import org.jetbrains.annotations.TestOnly
import kotlin.time.Duration.Companion.days

private val LOG = Logging.getLogger(AuthorCollectCommand::class.java)

class AuthorCollectCommand(
  private val authorDataConnector: AuthorDataConnector,
  coroutineProvider: BotCoroutineProvider
) : CoroutineListenerAdapter(coroutineProvider) {
  private suspend fun runCollect(jda: JDA) {
    LOG.info("Start author collect")
    jda.guilds.forEach { guild ->
      val guildId = guild.id
      try {
        val members = guild.loadMembers().await()
        val authorsData = members.map { member -> AuthorData(member.id, guildId, member.user.name) }
        authorDataConnector.replaceAuthors(authorsData, guild.id)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        BotMetrics.handlerError("AuthorCollectCommand", "collect_authors")
        LOG.error("Failed to collect authors of guild $guildId", e)
      }
    }
  }

  override suspend fun onReadySuspend(event: ReadyEvent) {
    while (true) {
      runCollect(event.jda)
      coroutineProvider.safeDelay(1.days)
    }
  }

  @TestOnly
  suspend fun runTestCollect(jda: JDA) {
    runCollect(jda)
  }
}