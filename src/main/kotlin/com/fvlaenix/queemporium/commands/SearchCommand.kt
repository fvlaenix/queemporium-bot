package com.fvlaenix.queemporium.commands

import com.fvlaenix.queemporium.configuration.ApplicationConfig
import com.fvlaenix.queemporium.configuration.ConfigEnv
import com.fvlaenix.queemporium.configuration.ConfigFiles
import com.fvlaenix.queemporium.configuration.ConfigSource
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.SearchService
import com.fvlaenix.queemporium.utils.Logging
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import java.io.InputStream
import java.util.*

private val LOG = Logging.getLogger(SearchCommand::class.java)

data class SearchConfiguration(
  val apiKey: String
) {
  companion object {
    /**
     * Loads the search config from the `.properties` file (path from the application config, or the
     * `/search.properties` resource). `API_KEY` can be overridden by [ConfigEnv.SEARCH_API_KEY]. Returns `null`
     * when there is neither a file nor the environment variable.
     */
    fun load(applicationConfig: ApplicationConfig, env: Map<String, String> = System.getenv()): SearchConfiguration? {
      val stream = ConfigFiles.open(applicationConfig.searchPropertiesPath, "/search.properties", "search")
      if (stream == null && env[ConfigEnv.SEARCH_API_KEY].isNullOrBlank()) {
        LOG.warn("No search config file found")
        return null
      }
      val source = ConfigSource.fromStream(stream, env)
      return SearchConfiguration(apiKey = source.requireString("API_KEY", ConfigEnv.SEARCH_API_KEY))
    }

    fun Properties.getSafeProperty(name: String): String =
      getProperty(name) ?: throw IllegalArgumentException("Property $name not found")
  }

  constructor(properties: Properties) : this(
    apiKey = properties.getSafeProperty("API_KEY")
  )

  constructor(inputStream: InputStream) : this(Properties().apply { load(inputStream) })
}

class SearchCommand(
  val answerService: AnswerService,
  val searchService: SearchService,
  coroutineProvider: BotCoroutineProvider
) : CoroutineListenerAdapter(coroutineProvider) {
  override fun receiveMessageFilter(event: MessageReceivedEvent): Boolean =
    event.message.contentRaw.startsWith("/shogun-sama search") || event.message.contentRaw.startsWith("/s s")

  override suspend fun onMessageReceivedSuspend(event: MessageReceivedEvent) {
    val message = event.message
    val attachmentsUrl = message.attachments.filter { it.isImage }.map { it.url }
    attachmentsUrl.forEach { url ->
      val parts = try {
        searchService.search(url)
      } catch (e: Exception) {
        LOG.error("Couldn't search '$url'", e)
        answerService.sendReply(message, "No sources found: Internal error")
        return
      }
      if (parts.isEmpty()) {
        answerService.sendReply(message, "No sources found")
      }
      parts.forEach { part ->
        answerService.sendReply(message, part)
      }
    }
  }
}
