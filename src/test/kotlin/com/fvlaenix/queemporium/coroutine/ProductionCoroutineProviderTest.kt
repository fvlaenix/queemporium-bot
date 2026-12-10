package com.fvlaenix.queemporium.coroutine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.fvlaenix.queemporium.metrics.bindCoroutinePools
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProductionCoroutineProviderTest {
  @Test
  fun failedJobDoesNotStopLaterJobs() = runBlocking {
    val provider = ProductionCoroutineProvider()
    try {
      val failedJob = provider.mainScope.launch(CoroutineExceptionHandler { _, _ -> }) {
        coroutineScope {
          launch {
            throw IllegalStateException("simulated message failure")
          }
        }
      }
      withTimeout(1_000) { failedJob.join() }

      assertTrue(provider.mainScope.coroutineContext.job.isActive)

      val nextMessageProcessed = CompletableDeferred<Unit>()
      val nextJob = provider.mainScope.launch {
        nextMessageProcessed.complete(Unit)
      }
      withTimeout(1_000) { nextMessageProcessed.await() }
      nextJob.join()
    } finally {
      provider.mainScope.cancel()
      provider.botPool.close()
    }
  }

  @Test
  fun databaseQueriesDoNotRunOnBotPool() = runBlocking {
    val provider = ProductionCoroutineProvider()
    try {
      val botThread = withContext(provider.botPool) { Thread.currentThread().name }
      val dbThread = withContext(provider.dbPool) { Thread.currentThread().name }

      assertTrue(botThread.startsWith("MainBotPool"), "bot pool thread was $botThread")
      assertFalse(dbThread.startsWith("MainBotPool"), "database work ran on the bot pool: $dbThread")
    } finally {
      provider.close()
    }
  }

  @Test
  fun closeCancelsScopeAndShutsDownBotPool() {
    val provider = ProductionCoroutineProvider()

    provider.close()

    assertTrue(provider.botPool.executor.let { (it as java.util.concurrent.ExecutorService).isShutdown })
    assertFalse(provider.mainScope.coroutineContext.job.isActive)
  }

  @Test
  fun testProviderReleasesItsPoolsOnClose() {
    val provider = TestCoroutineProvider()

    provider.close()

    assertTrue((provider.botPool.executor as java.util.concurrent.ExecutorService).isShutdown)
    assertFalse(provider.mainScope.coroutineContext.job.isActive)
  }

  @Test
  fun botPoolIsPlainThreadPoolSoMetricsCanBindIt() {
    val provider = ProductionCoroutineProvider()
    val metrics = com.fvlaenix.queemporium.metrics.MetricsServer(
      com.fvlaenix.queemporium.configuration.MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")
    ).start()
    try {
      assertTrue(provider.botPool.executor is java.util.concurrent.ThreadPoolExecutor)
      metrics.bindCoroutinePools(provider)
      assertTrue(metrics.registry.find("executor.pool.size").tag("name", "MainBotPool").gauge() != null)
    } finally {
      metrics.close()
      provider.close()
    }
  }
}
