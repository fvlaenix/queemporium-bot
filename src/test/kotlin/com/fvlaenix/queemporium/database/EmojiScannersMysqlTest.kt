package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.commands.emoji.EmojiMessageLocks
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.MySQLContainer
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

/**
 * The online and the long-term emoji scanners start together and rewrite the `EmojiData` rows of the same messages.
 * On MySQL (InnoDB) that deadlocked (`Deadlock found`, `Lock wait timeout exceeded`), which H2 does not reproduce, so
 * this runs against a real MySQL 8 (Testcontainers). Skipped when Docker is not available.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EmojiScannersMysqlTest {
  private var mysql: MySQLContainer<*>? = null
  private lateinit var dataSource: HikariDataSource
  private lateinit var database: Database

  @BeforeAll
  fun startMysql() {
    val dockerAvailable = try {
      DockerClientFactory.instance().isDockerAvailable
    } catch (_: Throwable) {
      false
    }
    assumeTrue(dockerAvailable, "Docker is not available, MySQL emoji scanner tests are skipped")
    val container = MySQLContainer("mysql:8.0").withPassword(ROOT_PASSWORD).also { it.start() }
    mysql = container
    val name = "t_" + UUID.randomUUID().toString().replace("-", "").take(16)
    java.sql.DriverManager.getConnection(container.jdbcUrl, "root", ROOT_PASSWORD).use { c ->
      c.createStatement().use { it.execute("CREATE DATABASE `$name`") }
    }
    dataSource = DatabaseConfiguration(
      url = container.jdbcUrl.substringBeforeLast('/') + "/$name",
      driver = container.driverClassName,
      user = "root",
      password = ROOT_PASSWORD,
      maximumPoolSize = 8
    ).createDataSource()
    DatabaseMigrations.migrate(dataSource)
    database = Database.connect(dataSource)
  }

  @AfterAll
  fun stopMysql() {
    if (this::dataSource.isInitialized) dataSource.close()
    mysql?.stop()
  }

  private fun emojisOf(messageId: String, authors: Int) =
    listOf("👍", "❤️", "🎉").flatMap { emoji -> (1..authors).map { EmojiData(messageId, emoji, "user$it") } }

  /**
   * [scanners] scanners walk the same messages (half of them backwards, like the shuffled long-term scan) and rewrite
   * each of them [rounds] times, the way the scanners do on start-up. Returns the number of failed rewrites. Without
   * the locks of [EmojiMessageLocks] this fails with `Deadlock found` on MySQL 8 (checked while writing this test).
   */
  private fun runScanners(messages: Int, rounds: Int, authors: Int, scanners: Int = 4): Int = runBlocking {
    val emojis = EmojiDataConnector(database, Dispatchers.IO)
    val messageEmojis = MessageEmojiDataConnector(database, Dispatchers.IO)
    val locks = EmojiMessageLocks()
    val failures = AtomicInteger()

    suspend fun rewrite(messageId: String, round: Int) {
      try {
        locks.withMessage(messageId) {
          locks.withWrite { emojis.replaceMessageEmojis(messageId, emojisOf(messageId, authors), round) }
        }
      } catch (e: Exception) {
        failures.incrementAndGet()
        println("rewrite of $messageId failed: ${e.message?.lineSequence()?.first()}")
      }
    }

    (1..scanners).map { scanner ->
      async(Dispatchers.IO) {
        // Odd scanners walk forward, even ones backwards (like the shuffled long-term scan), so they cross each other.
        val order = (1..messages).let { if (scanner % 2 == 1) it.toList() else it.reversed() }
        for (round in 1..rounds) for (m in order) rewrite("m$m", round)
      }
    }.awaitAll()

    for (m in 1..messages) {
      assertEquals(3 * authors, emojis.rowCount("m$m"), "rows of m$m")
      assertEquals(true, messageEmojis.get("m$m") != null, "count of m$m")
    }
    failures.get()
  }

  private fun EmojiDataConnector.rowCount(messageId: String): Int =
    transaction(database) { EmojiDataTable.selectAll().where { EmojiDataTable.messageId eq messageId }.count().toInt() }

  @Test
  @Timeout(value = 5, unit = TimeUnit.MINUTES)
  fun `scanners rewriting the same messages do not deadlock`() {
    assertEquals(0, runScanners(messages = 40, rounds = 5, authors = 50))
  }

  companion object {
    private const val ROOT_PASSWORD = "test-root-password"
  }
}
