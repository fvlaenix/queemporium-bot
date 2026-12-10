package com.fvlaenix.queemporium.coroutine

import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import kotlinx.coroutines.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/**
 * Production implementation of BotCoroutineProvider.
 * Uses standard coroutine functionality.
 */
class ProductionCoroutineProvider : BotCoroutineProvider {
  /**
   * A plain [ThreadPoolExecutor] under the dispatcher (what `newFixedThreadPoolContext` builds is wrapped in a
   * delegating executor that Micrometer can't bind), so the pool metrics can be registered for it.
   */
  override val botPool: ExecutorCoroutineDispatcher = run {
    val counter = AtomicInteger()
    ThreadPoolExecutor(
      BOT_POOL_THREADS, BOT_POOL_THREADS, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue()
    ) { runnable ->
      Thread(runnable, "MainBotPool-${counter.incrementAndGet()}").apply { isDaemon = true }
    }.asCoroutineDispatcher()
  }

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
    private const val BOT_POOL_THREADS = 4
  }
}
