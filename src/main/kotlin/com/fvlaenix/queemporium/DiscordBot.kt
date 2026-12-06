package com.fvlaenix.queemporium

import com.fvlaenix.queemporium.utils.Logging
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.ChunkingFilter
import net.dv8tion.jda.api.utils.MemberCachePolicy
import net.dv8tion.jda.api.utils.cache.CacheFlag
import java.util.EnumSet

private val LOG = Logging.getLogger(DiscordBot::class.java)

class DiscordBot(
  token: String,
  listeners: List<ListenerAdapter>
) {

  private val jda: JDABuilder = JDABuilder
    .createDefault(token, INTENTS)
    .setChunkingFilter(ChunkingFilter.ALL)
    .setMemberCachePolicy(MemberCachePolicy.ALL)
    .disableCache(CacheFlag.VOICE_STATE, CacheFlag.EMOJI, CacheFlag.STICKER, CacheFlag.SCHEDULED_EVENTS)
    .addEventListeners(*listeners.toTypedArray())
    .setActivity(Activity.customStatus("Dominates Emporium"))

  companion object {
    /**
     * The only gateway intents the bot asks Discord for. [JDABuilder.createDefault] with an explicit list REPLACES the
     * default set, so every event a listener relies on needs its intent here: without [GatewayIntent.GUILD_MESSAGE_REACTIONS]
     * Discord never sends reaction add/remove events and the online emoji counter (and so Hall of Fame) stays silent.
     */
    val INTENTS: EnumSet<GatewayIntent> = EnumSet.of(
      GatewayIntent.GUILD_MESSAGES,
      GatewayIntent.DIRECT_MESSAGES,
      GatewayIntent.MESSAGE_CONTENT,
      GatewayIntent.GUILD_MEMBERS,
      GatewayIntent.GUILD_MESSAGE_REACTIONS
    )
  }

  fun run() {
    LOG.info("Build bot")
    val bot = jda.build()
    LOG.info("Staring bot")
    bot.awaitReady()
  }
}