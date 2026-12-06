package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.database.DatabaseMigrations
import com.fvlaenix.queemporium.koin.createInMemoryDatabaseConfig
import io.micrometer.core.instrument.Metrics
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetricsServerTest {
  private lateinit var server: MetricsServer
  private val client = HttpClient.newHttpClient()

  @BeforeEach
  fun start() {
    server = MetricsServer(MetricsConfiguration(port = 0, bindAddress = "127.0.0.1")).start()
  }

  @AfterEach
  fun stop() {
    server.close()
  }

  private fun request(path: String, method: String = "GET"): HttpResponse<String> {
    val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}$path"))
      .method(method, HttpRequest.BodyPublishers.noBody())
      .build()
    return client.send(request, HttpResponse.BodyHandlers.ofString())
  }

  private fun scrape(): String = request("/metrics").body()

  @Test
  fun `endpoint answers in the Prometheus text format with the JVM metrics`() {
    val response = request("/metrics")

    assertEquals(200, response.statusCode())
    assertTrue(response.headers().firstValue("Content-Type").get().startsWith("text/plain; version=0.0.4"))
    val body = response.body()
    val expectedMetrics = listOf(
      "jvm_memory_used_bytes",
      "jvm_threads_live_threads",
      "process_uptime_seconds",
      "system_cpu_count"
    )
    for (expected in expectedMetrics) {
      assertTrue(body.contains(expected), "scrape must contain $expected")
    }
    assertTrue(body.contains("# TYPE jvm_memory_used_bytes gauge"))
  }

  @Test
  fun `other paths and methods are rejected`() {
    assertEquals(404, request("/").statusCode())
    assertEquals(404, request("/metrics/extra").statusCode())
    assertEquals(405, request("/metrics", "POST").statusCode())
    assertEquals(200, request("/metrics", "HEAD").statusCode())
  }

  @Test
  fun `handler counters grow with the events`() {
    fun counter(): Double = server.registry.find("queemporium_events_processed_total")
      .tags("handler", "SampleHandler", "event", "message_received")
      .counter()?.count() ?: 0.0

    BotMetrics.eventHandled("SampleHandler", BotMetrics.Event.MESSAGE_RECEIVED, 1_000_000)
    assertEquals(1.0, counter())
    BotMetrics.eventHandled("SampleHandler", BotMetrics.Event.MESSAGE_RECEIVED, 2_000_000)
    BotMetrics.handlerError("SampleHandler", "message_received")

    assertEquals(2.0, counter())
    val body = scrape()
    val processed = body.lines().filter {
      it.startsWith("queemporium_events_processed_total{") && it.contains("handler=\"SampleHandler\"")
    }
    assertTrue(processed.single().endsWith(" 2.0"), "scrape must show the counter: $body")
    val errorLine = "queemporium_handler_errors_total{handler=\"SampleHandler\",operation=\"message_received\"} 1.0"
    assertTrue(body.contains(errorLine))
    val durationLine =
      "queemporium_event_duration_seconds_count{event=\"message_received\",handler=\"SampleHandler\"} 2"
    assertTrue(body.contains(durationLine))
  }

  @Test
  fun `database pool and migrations are exposed`() {
    val dataSource = createInMemoryDatabaseConfig().createDataSource()
    try {
      DatabaseMigrations.migrate(dataSource)
      dataSource.connection.use { }
      val body = scrape()

      assertTrue(body.contains("hikaricp_connections_active{pool=\"queemporium-db\"}"), "hikari metrics are missing")
      assertTrue(body.contains("hikaricp_connections_max{pool=\"queemporium-db\"}"))
      val applied = server.registry.find("queemporium_flyway_migrations_applied").gauge()
      assertNotNull(applied)
      assertTrue(applied.value() >= 1.0, "all migrations are applied on an empty database")
      val registry = server.registry
      assertEquals(0.0, registry.find("queemporium_flyway_migrations_pending").gauge()?.value())
      assertTrue(registry.find("queemporium_flyway_schema_version").gauge()!!.value() >= 1.0)
      assertTrue(registry.find("queemporium_flyway_migrations_executed_total").counter()!!.count() >= 1.0)
    } finally {
      dataSource.close()
    }
  }

  @Test
  fun `closing stops the endpoint and detaches the registry`() {
    val port = server.port!!
    server.close()

    assertNull(server.port)
    ServerSocket(port).use { } // the port is free again
    assertTrue(Metrics.globalRegistry.registries.none { it === server.registry })
    // the fixture closes the server a second time: that must be harmless
  }
}
