package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.utils.Logging

data class DuplicateImageServiceConfig(
  val hostname: String,
  val port: Int = DEFAULT_PORT,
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
    private val LOG = Logging.getLogger(DuplicateImageServiceConfig::class.java)

    const val DEFAULT_PORT = 50055
    const val DEFAULT_REQUEST_TIMEOUT_MS = 60_000L
    const val DEFAULT_MAX_ATTEMPTS = 4
    const val DEFAULT_STARTUP_MAX_ATTEMPTS = 8
    const val DEFAULT_INITIAL_BACKOFF_MS = 500L
    const val DEFAULT_MAX_BACKOFF_MS = 10_000L

    /**
     * Loads the config from the `.properties` file (path from the application config, or the
     * `/duplicate-image.properties` resource). `hostname` and `port` can be overridden by environment variables (see
     * [ConfigEnv]). With neither a file nor `hostname` from the environment the service is expected on `localhost`.
     */
    fun load(
      applicationConfig: ApplicationConfig,
      env: Map<String, String> = System.getenv()
    ): DuplicateImageServiceConfig {
      val stream = ConfigFiles.open(
        applicationConfig.duplicateImagePropertiesPath, "/duplicate-image.properties", "duplicate image service"
      )
      if (stream == null) {
        LOG.warn("No duplicate image service config found")
      }
      val hasFile = stream != null
      val source = ConfigSource.fromStream(stream, env)
      val hostname = source.string("hostname", ConfigEnv.DUPLICATE_IMAGE_HOSTNAME)
        ?: if (hasFile) throw IllegalArgumentException("Property hostname not found") else "localhost"
      return DuplicateImageServiceConfig(
        hostname = hostname,
        port = source.int("port", ConfigEnv.DUPLICATE_IMAGE_PORT) ?: DEFAULT_PORT,
        requestTimeoutMs = source.long("requestTimeoutMs") ?: DEFAULT_REQUEST_TIMEOUT_MS,
        maxAttempts = source.int("maxAttempts") ?: DEFAULT_MAX_ATTEMPTS,
        startupMaxAttempts = source.int("startupMaxAttempts") ?: DEFAULT_STARTUP_MAX_ATTEMPTS,
        initialBackoffMs = source.long("initialBackoffMs") ?: DEFAULT_INITIAL_BACKOFF_MS,
        maxBackoffMs = source.long("maxBackoffMs") ?: DEFAULT_MAX_BACKOFF_MS
      )
    }
  }
}
