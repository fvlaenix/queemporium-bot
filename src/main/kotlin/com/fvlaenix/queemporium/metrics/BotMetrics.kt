package com.fvlaenix.queemporium.metrics

import io.grpc.Status
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.Metrics
import io.micrometer.core.instrument.Timer
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Application metrics of the bot, recorded into the Micrometer global registry ([Metrics.globalRegistry]).
 *
 * The global registry records nothing until a real registry is added to it (the `/metrics` endpoint does that, see
 * [MetricsServer]), so code can call these functions unconditionally: in tests and with metrics disabled they cost a
 * map lookup. Every tag value comes from a small fixed set (class names of the handlers, event kinds, gRPC methods and
 * status codes, Hall of Fame states): never ids of messages, users, channels or guilds.
 */
object BotMetrics {
  private val registry get() = Metrics.globalRegistry

  // ---- Discord event handlers ----

  /** Kinds of events a handler receives; the value of the `event` tag. */
  enum class Event(val tag: String) {
    READY("ready"),
    MESSAGE_RECEIVED("message_received"),
    MESSAGE_UPDATE("message_update"),
    MESSAGE_DELETE("message_delete"),
    REACTION_ADD("reaction_add"),
    REACTION_REMOVE("reaction_remove")
  }

  /** Counts an event handled by [handler] (its class name, so one handler is one feature), however it ended. */
  fun eventHandled(handler: String, event: Event, durationNanos: Long) {
    Counter.builder("queemporium_events_processed_total")
      .description("Discord events processed by a feature handler (successfully or not)")
      .tags("handler", handler, "event", event.tag)
      .register(registry)
      .increment()
    Timer.builder("queemporium_event_duration_seconds")
      .description("Time a feature handler spent on a Discord event")
      .tags("handler", handler, "event", event.tag)
      .register(registry)
      .record(durationNanos, java.util.concurrent.TimeUnit.NANOSECONDS)
  }

  /**
   * Counts an error that a handler caught and logged. [operation] is a short fixed name of what failed (for example
   * `message_received`, `compare_picture`, `post`), the same place that writes the `Failed to ...` log line.
   */
  fun handlerError(handler: String, operation: String) {
    Counter.builder("queemporium_handler_errors_total")
      .description("Errors caught and logged by feature handlers")
      .tags("handler", handler, "operation", operation)
      .register(registry)
      .increment()
  }

  // ---- gRPC calls to the duplicate images service ----

  /**
   * One attempt of a gRPC call (a retry is another attempt): [status] is the gRPC status code name, `OK` when it
   * succeeded. The latency is not split by status, errors are counted in the `status` tag of the counter.
   */
  fun duplicateImageCall(method: String, status: String, durationNanos: Long) {
    Counter.builder("queemporium_duplicate_image_requests_total")
      .description("gRPC calls (attempts) to the duplicate images service by method and gRPC status code")
      .tags("method", method, "status", status)
      .register(registry)
      .increment()
    Timer.builder("queemporium_duplicate_image_request_duration_seconds")
      .description("Latency of gRPC calls (attempts) to the duplicate images service")
      .tag("method", method)
      .register(registry)
      .record(durationNanos, java.util.concurrent.TimeUnit.NANOSECONDS)
  }

  /** gRPC status code name of [error]; failures that carry no gRPC status are `NOT_GRPC`. */
  fun grpcStatusName(error: Throwable): String = Status.fromThrowable(error).code.name.let {
    // fromThrowable maps anything without a status to UNKNOWN; keep a call that never reached gRPC apart from it
    if (it == Status.Code.UNKNOWN.name && !hasGrpcStatus(error)) "NOT_GRPC" else it
  }

  private fun hasGrpcStatus(error: Throwable): Boolean {
    var cause: Throwable? = error
    while (cause != null) {
      if (cause is io.grpc.StatusException || cause is io.grpc.StatusRuntimeException) return true
      cause = cause.cause
    }
    return false
  }

  // ---- Images of messages ----

  /** Why an image of a message was not read (and so not checked for duplicates); the value of the `reason` tag. */
  enum class ImageNotRead(val tag: String) {
    /** The download failed on every attempt. */
    DOWNLOAD("download"),

    /** No image reader for the format (AVIF, HEIC, not an image at all). */
    UNSUPPORTED_FORMAT("unsupported_format"),

    /** The reader failed on the data: truncated or broken file. */
    CORRUPT("corrupt"),

    /** Anything else thrown while decoding. */
    UNEXPECTED("unexpected")
  }

  /**
   * Counts an image skipped by the download code. [source] is `attachment` or `embed`; [format] is the format detected
   * from the content (`png`, `jpeg`, `gif`, `webp`, `avif`, `heic`, `bmp`, `tiff`, `unknown`).
   */
  fun imageNotRead(source: String, reason: ImageNotRead, format: String) {
    Counter.builder("queemporium_images_not_read_total")
      .description("Images of messages that were not read and so not checked for duplicates, by reason")
      .tags("source", source, "reason", reason.tag, "format", format)
      .register(registry)
      .increment()
  }

  // ---- Hall of Fame ----

  /** Outcome of one attempt to announce a message; the value of the `result` tag. */
  enum class HallOfFamePost(val tag: String) {
    POSTED("posted"),
    FAILED("failed"),
    SKIPPED("skipped")
  }

  fun hallOfFamePost(result: HallOfFamePost) {
    Counter.builder("queemporium_hall_of_fame_posts_total")
      .description("Hall of Fame announcements by outcome (skipped = nothing was sent and the claim was given back)")
      .tag("result", result.tag)
      .register(registry)
      .increment()
  }

  private val hallOfFameStates = AtomicReference<Map<String, Long>>(emptyMap())
  private val hallOfFameStateGauges = HashSet<String>()

  /**
   * Publishes the number of Hall of Fame records per state (`NOT_SELECTED`, `TO_SEND`, `POSTING`, `POSTED`). The values
   * are snapshots taken by the service after each cycle and each change, not read from the database on scrape.
   */
  fun hallOfFameStates(counts: Map<String, Long>) {
    hallOfFameStates.set(counts)
    synchronized(hallOfFameStateGauges) {
      counts.keys.filter { hallOfFameStateGauges.add(it) }.forEach { state ->
        Gauge.builder("queemporium_hall_of_fame_messages", hallOfFameStates) { (it.get()[state] ?: 0L).toDouble() }
          .description("Hall of Fame records by state, as of the last refresh")
          .tag("state", state)
          .register(registry)
      }
    }
  }

  // ---- Flyway ----

  private val flywaySchemaVersion = AtomicLong(0)
  private val flywayMigrationsApplied = AtomicLong(0)
  private val flywayMigrationsPending = AtomicLong(0)

  init {
    Gauge.builder("queemporium_flyway_schema_version", flywaySchemaVersion) { it.get().toDouble() }
      .description("Current schema version (numeric part of the latest applied migration, 0 for a baseline)")
      .register(registry)
    Gauge.builder("queemporium_flyway_migrations_applied", flywayMigrationsApplied) { it.get().toDouble() }
      .description("Migrations recorded as applied in the Flyway history table")
      .register(registry)
    Gauge.builder("queemporium_flyway_migrations_pending", flywayMigrationsPending) { it.get().toDouble() }
      .description("Migrations found on the classpath that are not applied yet (0 after a successful start)")
      .register(registry)
  }

  /** Records the state of the schema after `Flyway.migrate()` and how many migrations that run executed. */
  fun flywayMigrated(schemaVersion: Long, applied: Int, pending: Int, executedNow: Int) {
    flywaySchemaVersion.set(schemaVersion)
    flywayMigrationsApplied.set(applied.toLong())
    flywayMigrationsPending.set(pending.toLong())
    Counter.builder("queemporium_flyway_migrations_executed_total")
      .description("Migrations executed by this process since it started")
      .register(registry)
      .increment(executedNow.toDouble())
  }
}
