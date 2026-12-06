package com.fvlaenix.queemporium.configuration

/**
 * Settings of the Prometheus `/metrics` endpoint. They live in the master `application.properties` (keys
 * `metrics.enabled`, `metrics.port`, `metrics.bind`) and can be overridden by environment variables (see [ConfigEnv]).
 * Nothing needs to be configured: by default the endpoint is on and listens on [DEFAULT_PORT] on all interfaces.
 */
data class MetricsConfiguration(
  val enabled: Boolean = true,
  val port: Int = DEFAULT_PORT,
  val bindAddress: String = DEFAULT_BIND_ADDRESS
) {
  companion object {
    const val DEFAULT_PORT = 9090
    const val DEFAULT_BIND_ADDRESS = "0.0.0.0"

    fun from(source: ConfigSource): MetricsConfiguration {
      val enabled = source.string("metrics.enabled", ConfigEnv.METRICS_ENABLED)?.trim()?.lowercase()?.let {
        when (it) {
          "true" -> true
          "false" -> false
          "" -> null
          else -> throw IllegalArgumentException(
            "Property metrics.enabled must be true or false (also checked environment variable " +
              "${ConfigEnv.METRICS_ENABLED})"
          )
        }
      } ?: true
      val port = source.int("metrics.port", ConfigEnv.METRICS_PORT) ?: DEFAULT_PORT
      require(port in 0..65535) { "Property metrics.port must be a port number (0..65535), got $port" }
      return MetricsConfiguration(
        enabled = enabled,
        port = port,
        bindAddress = source.string("metrics.bind", ConfigEnv.METRICS_BIND_ADDRESS)?.takeIf { it.isNotBlank() }
          ?: DEFAULT_BIND_ADDRESS
      )
    }
  }
}
