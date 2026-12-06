package com.fvlaenix.queemporium.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent

/**
 * Shared message event stream, provided by the `messages-store` feature.
 *
 * It owns everything other commands used to take straight from `MessagesStoreCommand`: the flows of persisted
 * message events, the history access ([MessageStoreService]) and the "initial scan finished" signal. Dependent
 * commands inject this service instead of another command, so they only know about the contract, not about who
 * fills it. Only `MessagesStoreCommand` publishes into it.
 */
class MessageEventStream {
  private val storeService = CompletableDeferred<MessageStoreService>()
  private val initialScan = CompletableDeferred<Unit>()

  /** Messages that were received and already persisted. Replays the last 128 events to late subscribers. */
  val received: SharedFlow<MessageReceivedEvent>
    get() = receivedFlow

  /** Messages that were deleted and already removed from storage. Replays the last 128 events. */
  val deleted: SharedFlow<MessageDeleteEvent>
    get() = deletedFlow

  /** Completes with the history access once the bot is ready (JDA is needed to create it). */
  val messageStoreService: Deferred<MessageStoreService> = storeService

  /** Completes when `messages-store` has persisted the whole history after the first ready event. */
  val initialScanComplete: Deferred<Unit> = initialScan

  private val receivedFlow = MutableSharedFlow<MessageReceivedEvent>(
    replay = REPLAY,
    extraBufferCapacity = 0,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )

  private val deletedFlow = MutableSharedFlow<MessageDeleteEvent>(
    replay = REPLAY,
    extraBufferCapacity = 0,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )

  suspend fun emitReceived(event: MessageReceivedEvent) = receivedFlow.emit(event)

  suspend fun emitDeleted(event: MessageDeleteEvent) = deletedFlow.emit(event)

  /** Publishes the history access. Returns `false` if it was already published. */
  fun publishMessageStoreService(service: MessageStoreService): Boolean = storeService.complete(service)

  /** Signals that the initial scan is done. Returns `false` if it was already signalled. */
  fun completeInitialScan(): Boolean = initialScan.complete(Unit)

  private companion object {
    const val REPLAY = 128
  }
}
