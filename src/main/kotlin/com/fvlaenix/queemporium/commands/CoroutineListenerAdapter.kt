package com.fvlaenix.queemporium.commands

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.metrics.BotMetrics.Event
import com.fvlaenix.queemporium.utils.LogContextKeys
import com.fvlaenix.queemporium.utils.Logging
import com.fvlaenix.queemporium.utils.mdcCoroutineContext
import kotlinx.coroutines.*
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.message.MessageUpdateEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEvent
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.jetbrains.annotations.TestOnly

private val LOG = Logging.getLogger(CoroutineListenerAdapter::class.java)

open class CoroutineListenerAdapter(val coroutineProvider: BotCoroutineProvider) : ListenerAdapter() {
  private fun getCoroutinePool(): ExecutorCoroutineDispatcher = coroutineProvider.botPool
  private fun getCoroutineScope(): CoroutineScope = coroutineProvider.mainScope

  /** Metric label of this handler: the class name, so every feature has its own series. */
  private val handlerName: String = javaClass.simpleName.ifEmpty { "anonymous" }

  /** Names of the `on...Suspend` functions this handler overrides: events it ignores are not counted as processed. */
  private val overriddenSuspendHandlers: Set<String> by lazy {
    generateSequence<Class<*>>(javaClass) { it.superclass }
      .takeWhile { it != CoroutineListenerAdapter::class.java }
      .flatMap { it.declaredMethods.asSequence() }
      .map { it.name }
      .filter { it.endsWith("Suspend") }
      .toSet()
  }

  /**
   * Runs [block] (the handler of [event]) and records it: the event counter and duration for handlers that override
   * [suspendName], and an error counter when it throws. The exception is rethrown for the caller's `Global Panic` log.
   */
  private suspend fun instrumented(event: Event, suspendName: String, block: suspend () -> Unit) {
    if (suspendName !in overriddenSuspendHandlers) return block()
    val start = System.nanoTime()
    try {
      block()
    } catch (e: Exception) {
      if (e !is CancellationException) BotMetrics.handlerError(handlerName, event.tag)
      throw e
    } finally {
      BotMetrics.eventHandled(handlerName, event, System.nanoTime() - start)
    }
  }

  @TestOnly
  fun testCoroutineScope(): CoroutineScope = getCoroutineScope()
  protected fun messageInfo(message: Message): String =
    "message from ${message.author.name} with url: ${message.jumpUrl}"

  protected fun Message.isFromAdmin(): Boolean = member?.hasPermission(Permission.ADMINISTRATOR) == true

  protected fun Message.isFromRoleAdmin(): Boolean {
    val roles = member?.roles ?: return false
    return roles.any { role -> role.name.equals("admin", ignoreCase = true) }
  }

  open suspend fun onReadySuspend(event: ReadyEvent) {}

  override fun onReady(event: ReadyEvent) {
    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext()) {
      try {
        instrumented(Event.READY, "onReadySuspend") { onReadySuspend(event) }
      } catch (e: Exception) {
        if (e !is CancellationException) {
          LOG.error("Global Panic: Can't finish ready event", e)
        }
      }
    }
  }

  protected open fun receiveMessageFilter(event: MessageReceivedEvent): Boolean = true

  open suspend fun onMessageReceivedSuspend(event: MessageReceivedEvent) {}

  override fun onMessageReceived(event: MessageReceivedEvent) {
    if (!receiveMessageFilter(event)) return

    val contextMap = mutableMapOf<String, String>()
    if (event.isFromGuild) {
      contextMap[LogContextKeys.GUILD_ID] = event.guild.id
    }
    contextMap[LogContextKeys.CHANNEL_ID] = event.channel.id
    contextMap[LogContextKeys.USER_ID] = event.author.id

    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext(contextMap)) {
      try {
        instrumented(Event.MESSAGE_RECEIVED, "onMessageReceivedSuspend") { onMessageReceivedSuspend(event) }
      } catch (e: Exception) {
        LOG.error("Global Panic: Received ${messageInfo(event.message)}", e)
      }
    }
  }

  open suspend fun onMessageUpdateSuspend(event: MessageUpdateEvent) {}

  override fun onMessageUpdate(event: MessageUpdateEvent) {
    val contextMap = mutableMapOf<String, String>()
    if (event.isFromGuild) {
      contextMap[LogContextKeys.GUILD_ID] = event.guild.id
    }
    contextMap[LogContextKeys.CHANNEL_ID] = event.channel.id
    contextMap[LogContextKeys.USER_ID] = event.author.id

    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext(contextMap)) {
      try {
        instrumented(Event.MESSAGE_UPDATE, "onMessageUpdateSuspend") { onMessageUpdateSuspend(event) }
      } catch (e: Exception) {
        LOG.error("Global Panic: Updated ${messageInfo(event.message)}", e)
      }
    }
  }

  open suspend fun onMessageDeleteSuspend(event: MessageDeleteEvent) {}

  override fun onMessageDelete(event: MessageDeleteEvent) {
    val contextMap = mutableMapOf<String, String>()
    if (event.isFromGuild) {
      contextMap[LogContextKeys.GUILD_ID] = event.guild.id
    }
    contextMap[LogContextKeys.CHANNEL_ID] = event.channel.id

    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext(contextMap)) {
      try {
        instrumented(Event.MESSAGE_DELETE, "onMessageDeleteSuspend") { onMessageDeleteSuspend(event) }
      } catch (e: Exception) {
        LOG.error("Global Panic: Deleted message with id ${event.messageId}", e)
      }
    }
  }

  open suspend fun onMessageReactionAddSuspend(event: MessageReactionAddEvent) {}

  override fun onMessageReactionAdd(event: MessageReactionAddEvent) {
    val contextMap = mutableMapOf<String, String>()
    if (event.isFromGuild) {
      contextMap[LogContextKeys.GUILD_ID] = event.guild.id
    }
    contextMap[LogContextKeys.CHANNEL_ID] = event.channel.id
    contextMap[LogContextKeys.USER_ID] = event.userId

    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext(contextMap)) {
      try {
        instrumented(Event.REACTION_ADD, "onMessageReactionAddSuspend") { onMessageReactionAddSuspend(event) }
      } catch (e: Exception) {
        LOG.error("Global Panic: Reaction add event for message ${event.messageId}", e)
      }
    }
  }

  open suspend fun onMessageReactionRemoveSuspend(event: MessageReactionRemoveEvent) {}

  override fun onMessageReactionRemove(event: MessageReactionRemoveEvent) {
    val contextMap = mutableMapOf<String, String>()
    if (event.isFromGuild) {
      contextMap[LogContextKeys.GUILD_ID] = event.guild.id
    }
    contextMap[LogContextKeys.CHANNEL_ID] = event.channel.id
    contextMap[LogContextKeys.USER_ID] = event.userId

    getCoroutineScope().launch(getCoroutinePool() + EXCEPTION_HANDLER + mdcCoroutineContext(contextMap)) {
      try {
        instrumented(Event.REACTION_REMOVE, "onMessageReactionRemoveSuspend") { onMessageReactionRemoveSuspend(event) }
      } catch (e: Exception) {
        LOG.error("Global Panic: Reaction remove event for message ${event.messageId}", e)
      }
    }
  }
}
