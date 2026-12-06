package com.fvlaenix.queemporium.configuration

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.decodeFromStream
import com.fvlaenix.queemporium.utils.Logging
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class BotConfiguration(
  val token: String,
  val features: Map<String, FeatureToggle> = emptyMap()
) {
  companion object {
    private val LOG = Logging.getLogger(BotConfiguration::class.java)

    /**
     * Loads the bot YAML. The `token` key may be omitted from the YAML when the token is supplied through the
     * [ConfigEnv.BOT_TOKEN] environment variable, which has priority over the YAML value.
     */
    fun load(applicationConfig: ApplicationConfig, env: Map<String, String> = System.getenv()): BotConfiguration {
      val botPropertiesPath = applicationConfig.botPropertiesPath
        ?: throw IllegalStateException("bot.properties.path is not set")

      LOG.info("Using bot configuration path from application config: $botPropertiesPath")
      val inputStream = ConfigFiles.open(botPropertiesPath, "", "bot")
        ?: throw Exception("Can't open bot config file")

      val raw = try {
        inputStream.use { Yaml.default.decodeFromStream(RawBotConfiguration.serializer(), it) }
      } catch (e: Exception) {
        throw Exception("Failed to parse bot configuration YAML", e)
      }

      val envToken = env[ConfigEnv.BOT_TOKEN]?.takeIf { it.isNotBlank() }
      if (envToken != null) {
        LOG.info("Bot token is taken from environment variable ${ConfigEnv.BOT_TOKEN}")
      }
      val token = envToken ?: raw.token?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException(
          "Bot token is not set: add `token` to the bot YAML or set environment variable ${ConfigEnv.BOT_TOKEN}"
        )
      return BotConfiguration(token, raw.features)
    }
  }
}

/** Shape of the bot YAML file: the same as [BotConfiguration], but the token may be absent (supplied by env). */
@Serializable
private data class RawBotConfiguration(
  val token: String? = null,
  val features: Map<String, FeatureToggle> = emptyMap()
)

@Serializable
data class FeatureToggle(
  val enabled: Boolean = false,
  @SerialName("params")
  @Serializable(with = YamlJsonObjectSerializer::class)
  val params: JsonObject = JsonObject(emptyMap())
)
