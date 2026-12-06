package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.utils.Logging
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.micrometer.core.instrument.Metrics
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics
import io.micrometer.core.instrument.binder.jvm.JvmInfoMetrics
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics
import io.micrometer.core.instrument.binder.system.FileDescriptorMetrics
import io.micrometer.core.instrument.binder.system.ProcessorMetrics
import io.micrometer.core.instrument.binder.system.UptimeMetrics
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The Prometheus scrape endpoint: `GET /metrics` on its own port, served by the JDK [HttpServer] (no framework).
 *
 * Creating the server adds its [registry] to Micrometer's global registry, so everything recorded through
 * [BotMetrics] (and by the Hikari pool, which registers itself there) shows up in the scrape; [close] removes it again
 * and stops the server. JVM and process metrics are bound to the [registry] itself.
 */
class MetricsServer(private val configuration: MetricsConfiguration) : AutoCloseable {
  val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
  private val gcMetrics = JvmGcMetrics()
  private var server: HttpServer? = null

  /** Port the server listens on (differs from the configured one when that is 0); `null` until [start]. */
  val port: Int? get() = server?.address?.port

  init {
    Metrics.addRegistry(registry)
    JvmInfoMetrics().bindTo(registry)
    JvmMemoryMetrics().bindTo(registry)
    gcMetrics.bindTo(registry)
    JvmThreadMetrics().bindTo(registry)
    ClassLoaderMetrics().bindTo(registry)
    ProcessorMetrics().bindTo(registry)
    UptimeMetrics().bindTo(registry)
    FileDescriptorMetrics().bindTo(registry)
  }

  /**
   * Starts listening. A port that can't be bound is logged and the bot goes on without the endpoint: metrics are
   * observability, they must not take the bot down.
   */
  fun start(): MetricsServer {
    try {
      val httpServer = HttpServer.create(InetSocketAddress(configuration.bindAddress, configuration.port), BACKLOG)
      httpServer.createContext(METRICS_PATH, ::handle)
      httpServer.executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "metrics-http").apply { isDaemon = true }
      }
      httpServer.start()
      server = httpServer
      LOG.info(
        "Metrics endpoint is available on {}:{}{}",
        configuration.bindAddress,
        httpServer.address.port,
        METRICS_PATH
      )
    } catch (e: Exception) {
      LOG.error(
        "Can't start the metrics endpoint on ${configuration.bindAddress}:${configuration.port}, " +
          "the bot goes on without it",
        e
      )
    }
    return this
  }

  private fun handle(exchange: HttpExchange) {
    exchange.use {
      if (it.requestURI.path != METRICS_PATH) {
        it.sendResponseHeaders(404, -1)
        return
      }
      if (it.requestMethod != "GET" && it.requestMethod != "HEAD") {
        it.responseHeaders.add("Allow", "GET, HEAD")
        it.sendResponseHeaders(405, -1)
        return
      }
      val body = registry.scrape().toByteArray(Charsets.UTF_8)
      it.responseHeaders.add("Content-Type", CONTENT_TYPE)
      if (it.requestMethod == "HEAD") {
        it.sendResponseHeaders(200, -1)
      } else {
        it.sendResponseHeaders(200, body.size.toLong())
        it.responseBody.use { out -> out.write(body) }
      }
    }
  }

  override fun close() {
    server?.let {
      it.stop(0)
      (it.executor as? ExecutorService)?.shutdown()
    }
    server = null
    gcMetrics.close()
    Metrics.removeRegistry(registry)
    registry.close()
  }

  companion object {
    private val LOG = Logging.getLogger(MetricsServer::class.java)

    const val METRICS_PATH = "/metrics"
    private const val CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8"
    private const val BACKLOG = 0
  }
}
