package com.fvlaenix.queemporium.configuration

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory
import io.micrometer.core.instrument.Metrics

data class DatabaseConfiguration(
  val url: String,
  val driver: String,
  val user: String,
  val password: String,
  val maximumPoolSize: Int = DEFAULT_MAXIMUM_POOL_SIZE,
) {
  companion object {
    const val DEFAULT_MAXIMUM_POOL_SIZE = 10

    /**
     * Loads the database config from the `.properties` file (path from the application config, or the
     * `/database.properties` resource). Each value can be overridden by an environment variable (see [ConfigEnv]),
     * so the file may be absent or incomplete as long as the environment supplies the required values.
     */
    fun load(applicationConfig: ApplicationConfig, env: Map<String, String> = System.getenv()): DatabaseConfiguration {
      val stream = ConfigFiles.open(applicationConfig.databasePropertiesPath, "/database.properties", "database")
      val source = ConfigSource.fromStream(stream, env)
      return DatabaseConfiguration(
        url = source.requireString("url", ConfigEnv.DB_URL),
        driver = source.requireString("driver", ConfigEnv.DB_DRIVER),
        user = source.requireString("user", ConfigEnv.DB_USER),
        password = source.requireString("password", ConfigEnv.DB_PASSWORD),
        maximumPoolSize = source.int("maximumPoolSize", ConfigEnv.DB_MAX_POOL_SIZE) ?: DEFAULT_MAXIMUM_POOL_SIZE
      )
    }
  }

  /**
   * Creates the HikariCP connection pool for this configuration. The caller owns the returned data source and must
   * close it (the DI module does it when Koin stops).
   */
  fun createDataSource(): HikariDataSource = HikariDataSource(HikariConfig().apply {
    poolName = "queemporium-db"
    jdbcUrl = url
    driverClassName = driver
    username = user
    password = this@DatabaseConfiguration.password
    maximumPoolSize = this@DatabaseConfiguration.maximumPoolSize
    // pool metrics (hikaricp_*) go to the global registry, which the metrics endpoint exposes
    metricsTrackerFactory = MicrometerMetricsTrackerFactory(Metrics.globalRegistry)
  })
}
