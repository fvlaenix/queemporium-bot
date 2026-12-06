package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.ApplicationConfig
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.util.concurrent.ExecutorService

/**
 * Koin module of the metrics endpoint. [MetricsServer] is a singleton that Koin closes on `stopKoin()`.
 * The host starts it with `get<MetricsServer>().start()` as early as possible, so that nothing recorded before the
 * registry exists (database migrations, for one) is missed.
 */
val metricsModule = module {
  single { MetricsServer(get<ApplicationConfig>().metrics) } onClose { it?.close() }
}

/**
 * Publishes the sizes of the coroutine pools: the thread pool of the bot handlers (queue, active threads, completed
 * tasks) when it is an executor service, and the number of live child jobs of the main scope.
 */
fun MetricsServer.bindCoroutinePools(provider: BotCoroutineProvider) {
  (provider.botPool as? ExecutorCoroutineDispatcher)?.executor
    ?.let { it as? ExecutorService }
    ?.let { ExecutorServiceMetrics(it, "MainBotPool", emptyList()).bindTo(registry) }
  provider.mainScope.coroutineContext[Job]?.let { job ->
    Gauge.builder("queemporium_coroutines_active", job) { it.children.count().toDouble() }
      .description("Live child coroutines of the main scope (running handlers and background jobs)")
      .tag("scope", "main")
      .register(registry)
  }
}
