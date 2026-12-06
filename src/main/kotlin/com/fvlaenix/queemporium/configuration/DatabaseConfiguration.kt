package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.utils.Logging
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.io.InputStream
import java.util.*
import kotlin.io.path.Path
import kotlin.io.path.inputStream

data class DatabaseConfiguration(
  val url: String,
  val driver: String,
  val user: String,
  val password: String,
  val maximumPoolSize: Int = DEFAULT_MAXIMUM_POOL_SIZE,
) {
  companion object {
    private val LOG = Logging.getLogger(DatabaseConfiguration::class.java)

    const val DEFAULT_MAXIMUM_POOL_SIZE = 10

    private fun Properties.getSafeProperty(name: String): String =
      getProperty(name) ?: throw IllegalArgumentException("Property $name not found")

    private fun getResourceStream(applicationConfig: ApplicationConfig): InputStream {
      val applicationConfigPropertyPath = applicationConfig.databasePropertiesPath
      if (applicationConfigPropertyPath != null) {
        LOG.info("Using database path from application config: $applicationConfigPropertyPath")
        try {
          return Path(applicationConfigPropertyPath).inputStream()
        } catch (e: Exception) {
          throw Exception("Can't open database config file", e)
        }
      }

      val defaultStream = DatabaseConfiguration::class.java.getResourceAsStream("/database.properties")
      if (defaultStream != null) {
        LOG.info("Using default database config file")
        return defaultStream
      }

      throw IllegalStateException("No database config file found")
    }

    fun load(applicationConfig: ApplicationConfig): DatabaseConfiguration {
      val inputStream = getResourceStream(applicationConfig)
      val properties = Properties().apply { load(inputStream) }
      return DatabaseConfiguration(
        url = properties.getSafeProperty("url"),
        driver = properties.getSafeProperty("driver"),
        user = properties.getSafeProperty("user"),
        password = properties.getSafeProperty("password"),
        maximumPoolSize = properties.getProperty("maximumPoolSize")?.toIntOrNull() ?: DEFAULT_MAXIMUM_POOL_SIZE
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
  })
}
