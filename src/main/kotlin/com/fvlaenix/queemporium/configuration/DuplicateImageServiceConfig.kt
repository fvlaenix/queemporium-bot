package com.fvlaenix.queemporium.configuration

import java.io.InputStream
import java.util.*
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.io.path.Path
import kotlin.io.path.inputStream

data class DuplicateImageServiceConfig(
  val hostname: String,
  val port: Int = 50055,
  /** Deadline for each individual gRPC call (one attempt). */
  val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
  /** Total attempts (first call + retries on UNAVAILABLE) for a regular call. */
  val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
  /** Total attempts for the startup availability probe; larger, so the bot waits for a slow-starting service. */
  val startupMaxAttempts: Int = DEFAULT_STARTUP_MAX_ATTEMPTS,
  val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
  val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS
) {
  companion object {
    const val DEFAULT_REQUEST_TIMEOUT_MS = 60_000L
    const val DEFAULT_MAX_ATTEMPTS = 4
    const val DEFAULT_STARTUP_MAX_ATTEMPTS = 8
    const val DEFAULT_INITIAL_BACKOFF_MS = 500L
    const val DEFAULT_MAX_BACKOFF_MS = 10_000L

    private val LOG = Logger.getLogger(DuplicateImageServiceConfig::class.java.name)

    private fun getResourceStream(applicationConfig: ApplicationConfig): InputStream? {
      val duplicateImagePropertiesPath = applicationConfig.duplicateImagePropertiesPath
      if (duplicateImagePropertiesPath != null) {
        LOG.log(
          Level.INFO,
          "Using duplicate image service hostname from application config: $duplicateImagePropertiesPath"
        )
        try {
          return Path(duplicateImagePropertiesPath).inputStream()
        } catch (e: Exception) {
          throw Exception("Can't open database config file", e)
        }
      }

      val defaultStream = DuplicateImageServiceConfig::class.java.getResourceAsStream("/duplicate-image.properties")
      if (defaultStream != null) {
        LOG.log(Level.INFO, "Using default duplicate image service config file")
        return defaultStream
      }

      LOG.log(Level.WARNING, "No duplicate image service config found")
      return null
    }

    fun load(applicationConfig: ApplicationConfig): DuplicateImageServiceConfig {
      val inputStream =
        getResourceStream(applicationConfig) ?: return DuplicateImageServiceConfig(hostname = "localhost")
      val properties = Properties().apply { load(inputStream) }
      return DuplicateImageServiceConfig(
        hostname = properties.getProperty("hostname")
          ?: throw IllegalArgumentException("Property hostname not found"),
        requestTimeoutMs = properties.optionalLong("requestTimeoutMs", DEFAULT_REQUEST_TIMEOUT_MS),
        maxAttempts = properties.optionalInt("maxAttempts", DEFAULT_MAX_ATTEMPTS),
        startupMaxAttempts = properties.optionalInt("startupMaxAttempts", DEFAULT_STARTUP_MAX_ATTEMPTS),
        initialBackoffMs = properties.optionalLong("initialBackoffMs", DEFAULT_INITIAL_BACKOFF_MS),
        maxBackoffMs = properties.optionalLong("maxBackoffMs", DEFAULT_MAX_BACKOFF_MS)
      )
    }

    private fun Properties.optionalLong(name: String, default: Long): Long {
      val raw = getProperty(name)?.trim()?.takeIf { it.isNotEmpty() } ?: return default
      return raw.toLongOrNull() ?: throw IllegalArgumentException("Property $name must be a number, got '$raw'")
    }

    private fun Properties.optionalInt(name: String, default: Int): Int = optionalLong(name, default.toLong()).toInt()
  }
}