package com.fvlaenix.queemporium

import net.dv8tion.jda.api.requests.GatewayIntent
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class DiscordBotIntentsTest {

  /**
   * Listeners react to these events, and Discord sends each of them only when the matching intent was requested.
   * `JDABuilder.createDefault(token, intents)` replaces the default intents, so forgetting one silently disables a feature
   * (this is how Hall of Fame went quiet in production: no `GUILD_MESSAGE_REACTIONS`, no reaction events).
   */
  @Test
  fun `bot requests the intents that its listeners depend on`() {
    val required = mapOf(
      GatewayIntent.GUILD_MESSAGES to "message received/updated/deleted in guilds",
      GatewayIntent.DIRECT_MESSAGES to "direct messages",
      GatewayIntent.MESSAGE_CONTENT to "message text, attachments and embeds",
      GatewayIntent.GUILD_MEMBERS to "member cache and join events",
      GatewayIntent.GUILD_MESSAGE_REACTIONS to "reaction add/remove (online emoji counter, Hall of Fame)"
    )
    required.forEach { (intent, reason) ->
      assertTrue(intent in DiscordBot.INTENTS, "DiscordBot.INTENTS must contain $intent: $reason")
    }
  }
}
