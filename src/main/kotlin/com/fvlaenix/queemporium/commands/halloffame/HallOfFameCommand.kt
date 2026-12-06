package com.fvlaenix.queemporium.commands.halloffame

import com.fvlaenix.queemporium.commands.CoroutineListenerAdapter
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import net.dv8tion.jda.api.events.session.ReadyEvent

/**
 * Thin JDA listener: starts the Hall of Fame schedule once the bot is ready. All logic lives in [HallOfFameService].
 */
class HallOfFameCommand(
  private val service: HallOfFameService,
  coroutineProvider: BotCoroutineProvider,
  private val debug: Boolean = false
) : CoroutineListenerAdapter(coroutineProvider) {

  override suspend fun onReadySuspend(event: ReadyEvent) {
    service.start(event.jda)
  }

  suspend fun recheckMessage(messageId: String, guildId: String) = service.recheckMessage(messageId, guildId)

  suspend fun recheckGuild(guildId: String) = service.recheckGuild(guildId)
}
