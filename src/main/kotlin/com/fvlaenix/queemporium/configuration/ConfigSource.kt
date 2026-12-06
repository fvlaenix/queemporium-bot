package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.utils.Logging
import java.io.InputStream
import java.util.*
import kotlin.io.path.Path
import kotlin.io.path.inputStream

private val LOG = Logging.getLogger(ConfigSource::class.java)

/** Names of the environment variables that override values from configuration files. */
object ConfigEnv {
  const val APP_CONFIG_PATH = "APP_CONFIG_PATH"

  const val BOT_PROPERTIES_PATH = "QUEEMPORIUM_BOT_PROPERTIES_PATH"
  const val DATABASE_PROPERTIES_PATH = "QUEEMPORIUM_DATABASE_PROPERTIES_PATH"
  const val SEARCH_PROPERTIES_PATH = "QUEEMPORIUM_SEARCH_PROPERTIES_PATH"
  const val DUPLICATE_IMAGE_PROPERTIES_PATH = "QUEEMPORIUM_DUPLICATE_IMAGE_PROPERTIES_PATH"
  const val S3_PROPERTIES_PATH = "QUEEMPORIUM_S3_PROPERTIES_PATH"

  const val METRICS_ENABLED = "QUEEMPORIUM_METRICS_ENABLED"
  const val METRICS_PORT = "QUEEMPORIUM_METRICS_PORT"
  const val METRICS_BIND_ADDRESS = "QUEEMPORIUM_METRICS_BIND_ADDRESS"

  const val BOT_TOKEN = "QUEEMPORIUM_BOT_TOKEN"

  const val DB_URL = "QUEEMPORIUM_DB_URL"
  const val DB_DRIVER = "QUEEMPORIUM_DB_DRIVER"
  const val DB_USER = "QUEEMPORIUM_DB_USER"
  const val DB_PASSWORD = "QUEEMPORIUM_DB_PASSWORD"
  const val DB_MAX_POOL_SIZE = "QUEEMPORIUM_DB_MAX_POOL_SIZE"

  const val SEARCH_API_KEY = "QUEEMPORIUM_SEARCH_API_KEY"

  const val DUPLICATE_IMAGE_HOSTNAME = "QUEEMPORIUM_DUPLICATE_IMAGE_HOSTNAME"
  const val DUPLICATE_IMAGE_PORT = "QUEEMPORIUM_DUPLICATE_IMAGE_PORT"

  const val S3_ACCESS_KEY = "QUEEMPORIUM_S3_ACCESS_KEY"
  const val S3_SECRET_KEY = "QUEEMPORIUM_S3_SECRET_KEY"
  const val S3_REGION = "QUEEMPORIUM_S3_REGION"
  const val S3_BUCKET_NAME = "QUEEMPORIUM_S3_BUCKET_NAME"
}

/**
 * A single configuration section: values read from a `.properties` file plus optional overrides from environment
 * variables. Priority: a non-blank environment variable, then the file value, then the caller's default.
 *
 * The environment is opt-in: when no override variable is set, behaviour is exactly that of the file alone.
 * Values (which may be secrets) are never logged, only the names of the overriding variables.
 */
class ConfigSource(
  private val properties: Properties,
  private val env: Map<String, String> = System.getenv()
) {
  /** Returns the value for [key]: from [envName] when it is set and not blank, otherwise from the file. */
  fun string(key: String, envName: String? = null): String? {
    val fromEnv = envName?.let { env[it] }?.takeIf { it.isNotBlank() }
    if (fromEnv != null) {
      LOG.info("Property $key is overridden by environment variable $envName")
      return fromEnv
    }
    return properties.getProperty(key)
  }

  fun requireString(key: String, envName: String? = null): String =
    string(key, envName) ?: throw IllegalArgumentException(
      "Property $key not found" + (envName?.let { " (set it in the config file or in environment variable $it)" } ?: "")
    )

  fun long(key: String, envName: String? = null): Long? {
    val raw = string(key, envName)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return raw.toLongOrNull() ?: throw IllegalArgumentException(
      "Property $key must be a number" + (envName?.let { " (also checked environment variable $it)" } ?: "")
    )
  }

  fun int(key: String, envName: String? = null): Int? = long(key, envName)?.toInt()

  companion object {
    fun empty(env: Map<String, String> = System.getenv()) = ConfigSource(Properties(), env)

    /** Reads [stream] (closing it) as a `.properties` file. A `null` stream gives a source with no file values. */
    fun fromStream(stream: InputStream?, env: Map<String, String> = System.getenv()): ConfigSource {
      val properties = Properties()
      stream?.use { properties.load(it) }
      return ConfigSource(properties, env)
    }
  }
}

/** Opening of configuration files, shared by all loaders. */
object ConfigFiles {
  /**
   * Opens a configuration file: the file at [path] when it is set (failing if it can't be opened), otherwise the
   * classpath resource [defaultResource]. Returns `null` when neither exists.
   *
   * @param description human readable name of the config (e.g. "database"), used in logs and errors.
   */
  fun open(path: String?, defaultResource: String, description: String): InputStream? {
    if (path != null) {
      LOG.info("Using $description config path: $path")
      try {
        return Path(path).inputStream()
      } catch (e: Exception) {
        throw Exception("Can't open $description config file", e)
      }
    }
    val resourceStream = ConfigFiles::class.java.getResourceAsStream(defaultResource)
    if (resourceStream != null) {
      LOG.info("Using default $description config file")
      return resourceStream
    }
    return null
  }
}
