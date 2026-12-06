package com.fvlaenix.queemporium.commands.emoji

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes the writers of `EmojiData` / `message_emoji`: both scanners (online and long-term) and the online
 * reaction handlers share one instance (a Koin singleton). Two levels, always taken in this order:
 *
 *  1. [withMessage] is held for everything one writer does with one message, Discord requests included. A second
 *     scanner that reaches the same message waits, then finds it already up to date and skips the requests.
 *  2. [withWrite] is held only around a database write. It is global, not per message: "delete the rows of a
 *     message, insert them again" takes InnoDB next-key locks that reach into the neighbouring message's index
 *     range, so transactions for *different* messages deadlock too (`Deadlock found`, `Lock wait timeout exceeded`
 *     in production when the scanners start together). Writes are short, the Discord requests stay parallel.
 *
 * Message locks are striped by message id, so memory is constant. Holding one stripe (then the write lock) at a time
 * cannot deadlock.
 */
class EmojiMessageLocks(stripes: Int = DEFAULT_STRIPES) {
  private val messageMutexes = Array(stripes) { Mutex() }
  private val writeMutex = Mutex()

  suspend fun <T> withMessage(messageId: String, block: suspend () -> T): T =
    messageMutexes[Math.floorMod(messageId.hashCode(), messageMutexes.size)].withLock { block() }

  suspend fun <T> withWrite(block: suspend () -> T): T = writeMutex.withLock { block() }

  private companion object {
    const val DEFAULT_STRIPES = 256
  }
}
