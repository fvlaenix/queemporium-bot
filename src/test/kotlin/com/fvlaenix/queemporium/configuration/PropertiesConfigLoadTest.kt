package com.fvlaenix.queemporium.configuration

import com.fvlaenix.queemporium.commands.SearchConfiguration
import com.fvlaenix.queemporium.testing.log.TestLogCapture
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Loads real `.properties` files and checks that environment variables are an optional, higher priority layer. */
class PropertiesConfigLoadTest {
  @TempDir
  lateinit var dir: Path

  private fun file(name: String, text: String): String {
    val file = dir.resolve(name)
    file.writeText(text)
    return file.toString()
  }

  private val noFiles = ApplicationConfig(null, null, null, null, null)

  // ---- ApplicationConfig ----

  @Test
  fun `application config reads paths from file at APP_CONFIG_PATH`() {
    val master = file(
      "application.properties",
      """
      bot.properties.path=/etc/bot.yaml
      database.properties.path=/etc/db.properties
      search.properties.path=/etc/search.properties
      duplicate.image.properties.path=/etc/dup.properties
      s3.properties.path=/etc/s3.properties
      """.trimIndent()
    )
    val config = ApplicationConfig.load(mapOf(ConfigEnv.APP_CONFIG_PATH to master))
    assertEquals(
      ApplicationConfig(
        databasePropertiesPath = "/etc/db.properties",
        botPropertiesPath = "/etc/bot.yaml",
        searchPropertiesPath = "/etc/search.properties",
        duplicateImagePropertiesPath = "/etc/dup.properties",
        s3PropertiesPath = "/etc/s3.properties"
      ),
      config
    )
  }

  @Test
  fun `application config path from environment overrides file`() {
    val master = file("application.properties", "bot.properties.path=/etc/bot.yaml")
    val config = ApplicationConfig.load(
      mapOf(
        ConfigEnv.APP_CONFIG_PATH to master,
        ConfigEnv.BOT_PROPERTIES_PATH to "/run/secrets/bot.yaml",
        ConfigEnv.S3_PROPERTIES_PATH to "/run/secrets/s3.properties"
      )
    )
    assertEquals("/run/secrets/bot.yaml", config.botPropertiesPath)
    assertEquals("/run/secrets/s3.properties", config.s3PropertiesPath)
    assertNull(config.databasePropertiesPath)
  }

  @Test
  fun `application config fails when APP_CONFIG_PATH points to a missing file`() {
    val e = assertThrows<Exception> {
      ApplicationConfig.load(mapOf(ConfigEnv.APP_CONFIG_PATH to dir.resolve("nope").toString()))
    }
    assertEquals("Can't open master config file", e.message)
  }

  @Test
  fun `application config without any file has no paths`() {
    assertEquals(noFiles, ApplicationConfig.load(emptyMap()))
  }

  // ---- DatabaseConfiguration ----

  private val dbFile = """
    url=jdbc:h2:mem:file
    driver=org.h2.Driver
    user=file-user
    password=file-password
    maximumPoolSize=12
  """.trimIndent()

  private fun dbApp(text: String = dbFile) = noFiles.copy(databasePropertiesPath = file("database.properties", text))

  @Test
  fun `database config reads the properties file`() {
    val config = DatabaseConfiguration.load(dbApp(), emptyMap())
    assertEquals(DatabaseConfiguration("jdbc:h2:mem:file", "org.h2.Driver", "file-user", "file-password", 12), config)
  }

  @Test
  fun `database pool size defaults when absent`() {
    val config = DatabaseConfiguration.load(dbApp(dbFile.replace("maximumPoolSize=12", "")), emptyMap())
    assertEquals(DatabaseConfiguration.DEFAULT_MAXIMUM_POOL_SIZE, config.maximumPoolSize)
  }

  @Test
  fun `database environment overrides file values`() {
    val config = DatabaseConfiguration.load(
      dbApp(),
      mapOf(ConfigEnv.DB_PASSWORD to "env-password", ConfigEnv.DB_MAX_POOL_SIZE to "3", ConfigEnv.DB_USER to " ")
    )
    assertEquals("env-password", config.password)
    assertEquals(3, config.maximumPoolSize)
    assertEquals("file-user", config.user) // blank variable does not override
    assertEquals("jdbc:h2:mem:file", config.url)
  }

  @Test
  fun `database config may be supplied entirely by environment`() {
    val config = DatabaseConfiguration.load(
      noFiles,
      mapOf(
        ConfigEnv.DB_URL to "jdbc:h2:mem:env",
        ConfigEnv.DB_DRIVER to "org.h2.Driver",
        ConfigEnv.DB_USER to "u",
        ConfigEnv.DB_PASSWORD to "p"
      )
    )
    assertEquals(DatabaseConfiguration("jdbc:h2:mem:env", "org.h2.Driver", "u", "p"), config)
  }

  @Test
  fun `database config fails and names the variable when a value is missing`() {
    val e = assertThrows<IllegalArgumentException> {
      DatabaseConfiguration.load(dbApp(dbFile.replace("password=file-password", "")), emptyMap())
    }
    assertTrue(e.message!!.contains("password"))
    assertTrue(e.message!!.contains(ConfigEnv.DB_PASSWORD))
  }

  @Test
  fun `database config fails when no file and no environment`() {
    assertThrows<IllegalArgumentException> { DatabaseConfiguration.load(noFiles, emptyMap()) }
  }

  @Test
  fun `database config fails when a configured file does not exist`() {
    val app = noFiles.copy(databasePropertiesPath = dir.resolve("missing").toString())
    assertThrows<Exception> { DatabaseConfiguration.load(app, emptyMap()) }
  }

  @Test
  fun `database config rejects a non numeric pool size from environment`() {
    assertThrows<IllegalArgumentException> {
      DatabaseConfiguration.load(dbApp(), mapOf(ConfigEnv.DB_MAX_POOL_SIZE to "many"))
    }
  }

  @Test
  fun `secret values are never written to the log`() {
    TestLogCapture.clearCapturedLogs()
    DatabaseConfiguration.load(dbApp(), mapOf(ConfigEnv.DB_PASSWORD to "env-secret-password"))
    S3Configuration.load(
      noFiles,
      mapOf(
        ConfigEnv.S3_ACCESS_KEY to "env-access-key", ConfigEnv.S3_SECRET_KEY to "env-secret-key",
        ConfigEnv.S3_REGION to "eu", ConfigEnv.S3_BUCKET_NAME to "bucket"
      )
    )
    val logged = TestLogCapture.getCapturedLogs().joinToString("\n") { it.message }
    assertTrue(logged.contains(ConfigEnv.DB_PASSWORD), "the overriding variable name is logged")
    listOf("env-secret-password", "file-password", "env-access-key", "env-secret-key").forEach {
      assertFalse(logged.contains(it), "log must not contain secret value")
    }
  }

  // ---- S3Configuration ----

  @Test
  fun `s3 config reads file and environment overrides`() {
    val app = noFiles.copy(
      s3PropertiesPath = file("s3.properties", "accessKey=ak\nsecretKey=sk\nregion=eu-north-1\nbucketName=b")
    )
    assertEquals(S3Configuration("ak", "sk", "eu-north-1", "b"), S3Configuration.load(app, emptyMap()))
    assertEquals(
      S3Configuration("ak", "env-sk", "eu-north-1", "b"),
      S3Configuration.load(app, mapOf(ConfigEnv.S3_SECRET_KEY to "env-sk"))
    )
  }

  @Test
  fun `s3 config fails when incomplete`() {
    val app = noFiles.copy(s3PropertiesPath = file("s3.properties", "accessKey=ak"))
    assertThrows<IllegalArgumentException> { S3Configuration.load(app, emptyMap()) }
  }

  // ---- SearchConfiguration ----

  @Test
  fun `search config reads file and environment overrides`() {
    val app = noFiles.copy(searchPropertiesPath = file("search.properties", "API_KEY=file-key"))
    assertEquals("file-key", SearchConfiguration.load(app, emptyMap())?.apiKey)
    assertEquals("env-key", SearchConfiguration.load(app, mapOf(ConfigEnv.SEARCH_API_KEY to "env-key"))?.apiKey)
  }

  @Test
  fun `search config is null without file and environment but works from environment alone`() {
    assertNull(SearchConfiguration.load(noFiles, emptyMap()))
    assertEquals("env-key", SearchConfiguration.load(noFiles, mapOf(ConfigEnv.SEARCH_API_KEY to "env-key"))?.apiKey)
  }

  // ---- DuplicateImageServiceConfig ----

  @Test
  fun `duplicate image config defaults to localhost without file`() {
    assertEquals(DuplicateImageServiceConfig(hostname = "localhost"), DuplicateImageServiceConfig.load(noFiles, emptyMap()))
  }

  @Test
  fun `duplicate image config reads file`() {
    val app = noFiles.copy(
      duplicateImagePropertiesPath = file(
        "dup.properties", "hostname=dup-host\nport=1234\nrequestTimeoutMs=500\nmaxAttempts=2"
      )
    )
    val config = DuplicateImageServiceConfig.load(app, emptyMap())
    assertEquals("dup-host", config.hostname)
    assertEquals(1234, config.port)
    assertEquals(500L, config.requestTimeoutMs)
    assertEquals(2, config.maxAttempts)
    assertEquals(DuplicateImageServiceConfig.DEFAULT_STARTUP_MAX_ATTEMPTS, config.startupMaxAttempts)
  }

  @Test
  fun `duplicate image config environment overrides file and works without file`() {
    val app = noFiles.copy(duplicateImagePropertiesPath = file("dup.properties", "hostname=dup-host"))
    val overridden = DuplicateImageServiceConfig.load(
      app, mapOf(ConfigEnv.DUPLICATE_IMAGE_HOSTNAME to "env-host", ConfigEnv.DUPLICATE_IMAGE_PORT to "6000")
    )
    assertEquals("env-host", overridden.hostname)
    assertEquals(6000, overridden.port)

    val fromEnvOnly = DuplicateImageServiceConfig.load(noFiles, mapOf(ConfigEnv.DUPLICATE_IMAGE_HOSTNAME to "env-host"))
    assertEquals("env-host", fromEnvOnly.hostname)
    assertEquals(DuplicateImageServiceConfig.DEFAULT_PORT, fromEnvOnly.port)
  }

  @Test
  fun `duplicate image config file without hostname is an error`() {
    val app = noFiles.copy(duplicateImagePropertiesPath = file("dup.properties", "port=1"))
    assertThrows<IllegalArgumentException> { DuplicateImageServiceConfig.load(app, emptyMap()) }
  }

  // ---- shared helper ----

  @Test
  fun `config files helper opens path and reports a missing file`() {
    val path = file("any.properties", "a=b")
    assertEquals("a=b", ConfigFiles.open(path, "/does-not-matter", "any")!!.bufferedReader().use { it.readText() })
    assertNull(ConfigFiles.open(null, "/definitely-not-a-resource.properties", "any"))
    val e = assertThrows<Exception> { ConfigFiles.open(dir.resolve("missing").toString(), "/x", "any") }
    assertEquals("Can't open any config file", e.message)
  }
}
