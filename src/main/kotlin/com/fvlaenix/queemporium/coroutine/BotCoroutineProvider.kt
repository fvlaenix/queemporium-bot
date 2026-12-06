package com.fvlaenix.queemporium.coroutine

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlin.time.Duration

/**
 * Provider interface for bot coroutine resources.
 * Allows different implementations for production and testing.
 */
interface BotCoroutineProvider : AutoCloseable {
  /** Thread pool for bot processing */
  val botPool: ExecutorCoroutineDispatcher

  /**
   * Bounded dispatcher for blocking JDBC. Database connectors run every query here, so a slow query or a heavy
   * start-up scan cannot occupy the threads of [botPool] that handle live Discord events.
   */
  val dbPool: CoroutineDispatcher

  /** Main coroutine scope for launching tasks */
  val mainScope: CoroutineScope

  /**
   * Controlled delay function for bot operations.
   * In production, behaves like normal delay.
   * In tests, can control infinite loops.
   */
  suspend fun safeDelay(duration: Duration)

  /** Cancels [mainScope] and releases the thread pools this provider created. */
  override fun close()
}
