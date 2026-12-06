package com.fvlaenix.queemporium.coroutine

import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import kotlinx.coroutines.*
import kotlin.time.Duration

/**
 * Production implementation of BotCoroutineProvider.
 * Uses standard coroutine functionality.
 */
class ProductionCoroutineProvider : BotCoroutineProvider {
  @OptIn(DelicateCoroutinesApi::class)
  override val botPool = newFixedThreadPoolContext(4, "MainBotPool")

  /**
   * A bounded slice of the shared IO threads, so it owns nothing that has to be closed. It stays below the default
   * HikariCP pool size (see `DatabaseConfiguration.DEFAULT_MAXIMUM_POOL_SIZE`), so queries do not queue for connections
   * on top of queueing for threads.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  override val dbPool: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(DB_PARALLELISM)

  override val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + EXCEPTION_HANDLER)

  override suspend fun safeDelay(duration: Duration) {
    delay(duration.inWholeMilliseconds)
  }

  override fun close() {
    mainScope.cancel()
    botPool.close()
  }

  companion object {
    const val DB_PARALLELISM = 8
  }
}
