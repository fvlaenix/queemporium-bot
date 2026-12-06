package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.commands.advent.AdventData
import com.fvlaenix.queemporium.commands.advent.AdventDataConnector
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.MySQLContainer
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The migrations against a real MySQL 8 (Testcontainers), which H2 cannot replace: the SQL dialect, the real column
 * types and the way Flyway behaves on a schema that the old Exposed `SchemaUtils.create` code had already created
 * (`db/legacy-exposed-mysql-schema.sql`, a verbatim `SHOW CREATE TABLE` dump of that schema).
 *
 * Skipped when Docker is not available.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MysqlMigrationsTest {
  private var mysql: MySQLContainer<*>? = null

  @BeforeAll
  fun startMysql() {
    val dockerAvailable = try {
      DockerClientFactory.instance().isDockerAvailable
    } catch (_: Throwable) {
      false
    }
    assumeTrue(dockerAvailable, "Docker is not available, MySQL migration tests are skipped")
    mysql = MySQLContainer("mysql:8.0").withPassword(ROOT_PASSWORD).also { it.start() }
  }

  @AfterAll
  fun stopMysql() {
    mysql?.stop()
  }

  /** A fresh empty database on the shared container; closing the returned [Db] does not drop it. */
  private fun newDatabase(): Db {
    val container = mysql!!
    val name = "t_" + UUID.randomUUID().toString().replace("-", "").take(16)
    java.sql.DriverManager.getConnection(container.jdbcUrl, "root", ROOT_PASSWORD).use { c ->
      c.createStatement().use { it.execute("CREATE DATABASE `$name`") }
    }
    val dataSource = DatabaseConfiguration(
      url = container.jdbcUrl.substringBeforeLast('/') + "/$name",
      driver = container.driverClassName,
      user = "root",
      password = ROOT_PASSWORD,
      maximumPoolSize = 2
    ).createDataSource()
    return Db(name, dataSource)
  }

  private class Db(val name: String, val dataSource: HikariDataSource) : AutoCloseable {
    fun execute(sql: String) = dataSource.connection.use { c -> c.createStatement().use { it.execute(sql) } }

    fun <T> query(sql: String, row: (java.sql.ResultSet) -> T): List<T> = dataSource.connection.use { c ->
      c.createStatement().use { st -> st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(row(rs)) } } }
    }

    /** Columns and indexes of the database in a form that is comparable between databases. */
    fun snapshot(excludeTables: Set<String> = setOf(DatabaseMigrations.HISTORY_TABLE)): List<String> {
      val columns = query(
        """
        SELECT TABLE_NAME, COLUMN_NAME, ORDINAL_POSITION, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, COLLATION_NAME
        FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '$name' ORDER BY TABLE_NAME, ORDINAL_POSITION
        """.trimIndent()
      ) { rs -> "column " + (1..7).joinToString(" | ") { rs.getString(it) ?: "NULL" } }
      val indexes = query(
        """
        SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME, INDEX_TYPE
        FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = '$name' ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX
        """.trimIndent()
      ) { rs -> "index " + (1..6).joinToString(" | ") { rs.getString(it) ?: "NULL" } }
      return (columns + indexes).filterNot { line -> excludeTables.any { line.contains(" $it ") || line.contains("$it |") } }
    }

    fun historyVersions(): List<String> = query(
      "SELECT `version`, `success` FROM `${DatabaseMigrations.HISTORY_TABLE}` WHERE `version` IS NOT NULL ORDER BY `installed_rank`"
    ) { rs -> rs.getString(1) + ":" + rs.getBoolean(2) }

    fun tables(): Set<String> =
      query("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$name'") { it.getString(1) }.toSet()

    override fun close() = dataSource.close()
  }

  /** The statements of the legacy schema dump. */
  private fun legacyStatements(only: Set<String>? = null): List<String> {
    val sql = javaClass.getResource("/db/legacy-exposed-mysql-schema.sql")!!.readText()
    return sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n")
      .split(Regex(";\\s*(\\n|$)")).map { it.trim() }.filter { it.isNotEmpty() }
      .filter { statement -> only == null || only.any { statement.startsWith("CREATE TABLE `$it` ") } }
  }

  @Test
  fun `fresh database gets exactly the schema that the old Exposed code created`() {
    newDatabase().use { legacy ->
      newDatabase().use { fresh ->
        legacyStatements().forEach { legacy.execute(it) }

        assertTrue(DatabaseMigrations.migrate(fresh.dataSource).success)

        assertEquals(legacy.snapshot(), fresh.snapshot())
        assertEquals(DatabaseMigrationsTest.ALL_TABLES.size, legacy.snapshot().filter { it.startsWith("column ") }.map { it.split(" | ")[0] }.distinct().size)
        assertEquals(listOf("1:true"), fresh.historyVersions())
      }
    }
  }

  @Test
  fun `existing production-like schema is baselined without any change`() {
    newDatabase().use { db ->
      legacyStatements().forEach { db.execute(it) }
      db.execute("INSERT INTO `GuildInfo` VALUES ('g1', 'c1', '1,2')")
      db.execute("INSERT INTO `MessageData` VALUES ('m1', 'g1', 'c1', 'text', 'https://x', 'a1', 100)")
      db.execute("INSERT INTO `AdventData` VALUES ('m1', 'description', 'g1', 'c1', 100, 1)")
      db.execute("INSERT INTO `CorrectAuthorMapping` VALUES ('a', 'b')")
      val before = db.snapshot()

      val result = DatabaseMigrations.migrate(db.dataSource)

      assertTrue(result.success)
      assertEquals(before, db.snapshot(), "migration must not alter an existing schema")
      assertEquals(listOf("0:true", "1:true"), db.historyVersions())
      assertEquals(listOf("g1|c1|1,2"), db.query("SELECT * FROM `GuildInfo`") { "${it.getString(1)}|${it.getString(2)}|${it.getString(3)}" })
      assertEquals(listOf("m1"), db.query("SELECT `messageId` FROM `MessageData`") { it.getString(1) })
      assertEquals(listOf(1), db.query("SELECT `isRevealed` FROM `AdventData`") { it.getInt(1) })
      assertEquals(listOf("a|b"), db.query("SELECT * FROM `CorrectAuthorMapping`") { "${it.getString(1)}|${it.getString(2)}" })

      // Next start of the bot: nothing to do.
      assertEquals(0, DatabaseMigrations.migrate(db.dataSource).migrationsExecuted)
    }
  }

  @Test
  fun `partially created production schema is completed`() {
    // A connector created its table only when its feature was enabled, so production may lack some tables.
    newDatabase().use { db ->
      legacyStatements(only = setOf("GuildInfo", "MessageData")).forEach { db.execute(it) }
      db.execute("INSERT INTO `GuildInfo` VALUES ('g1', NULL, '')")

      assertTrue(DatabaseMigrations.migrate(db.dataSource).success)

      assertEquals(
        DatabaseMigrationsTest.ALL_TABLES.map { it.lowercase() }.toSet() + DatabaseMigrations.HISTORY_TABLE,
        db.tables().map { it.lowercase() }.toSet()
      )
      assertEquals(listOf("g1"), db.query("SELECT `guildId` FROM `GuildInfo`") { it.getString(1) })
    }
  }

  @Test
  fun `a failed baseline run can be repeated`() {
    // MySQL DDL is not transactional: a run interrupted after some statements leaves a partial schema. Every statement
    // is IF NOT EXISTS, so running the migration again finishes the job.
    newDatabase().use { db ->
      legacyStatements(only = setOf("AdventData", "AuthorData", "CorrectAuthorMapping")).forEach { db.execute(it) }
      DatabaseMigrations.migrate(db.dataSource)
      db.execute("DROP TABLE `queemporium_bot_schema_history`")
      DatabaseMigrations.migrate(db.dataSource)
      assertEquals(listOf("0:true", "1:true"), db.historyVersions())
    }
  }

  @Test
  fun `migrated schema matches the Exposed table definitions on MySQL`() {
    newDatabase().use { db ->
      DatabaseMigrations.migrate(db.dataSource)
      val database = Database.connect(db.dataSource)

      val missing = transaction(database) { SchemaUtils.statementsRequiredToActualizeScheme(*DatabaseMigrationsTest.EXPOSED_TABLES) }

      assertEquals(emptyList(), missing)
    }
  }

  @Test
  fun `connectors work on the migrated MySQL schema`() = runBlocking {
    newDatabase().use { db ->
      DatabaseMigrations.migrate(db.dataSource)
      val database = Database.connect(db.dataSource)
      val dispatcher = Dispatchers.IO
      val messages = MessageDataConnector(database, dispatcher)
      val emojis = EmojiDataConnector(database, dispatcher)
      val authors = AuthorDataConnector(database, dispatcher)
      val advent = AdventDataConnector(database, dispatcher)
      val duplicates = MessageDuplicateDataConnector(database, dispatcher)
      val hallOfFame = HallOfFameConnector(database, dispatcher)
      val mapping = CorrectAuthorMappingConnector(database, dispatcher)

      authors.replaceAuthors(listOf(AuthorData("a1", "g1", "Alice"), AuthorData("a2", "g1", "Bob")), "g1")
      for ((id, author) in listOf("m1" to "a1", "m2" to "a2", "m3" to "a1")) {
        messages.add(MessageData(id, "g1", "c1", "text $id", "https://discord/$id", author, 1_000L))
      }
      emojis.insert(
        listOf(
          EmojiData("m1", "e1", "u1"), EmojiData("m1", "e2", "u2"), EmojiData("m1", "e1", "u3"),
          EmojiData("m2", "e1", "u1"),
        )
      )
      emojis.insert(EmojiData("m1", "e1", "u1")) // duplicate, ignored by the connector

      val top = emojis.getTopMessages("g1", "c1", startEpoch = 0L, endEpoch = 10_000_000L, count = 2)
      assertEquals(listOf("m1" to 3, "m2" to 1), top.map { it.messageId to it.emojiesCount })
      assertEquals(listOf("Alice", "Bob"), top.map { it.authorName })
      assertEquals(listOf("m1"), emojis.getMessagesAboveThreshold("g1", 2))

      advent.initializeAdvent(listOf(AdventData("m1", "d", "g1", "c1", 5L, false)))
      advent.markAsRevealed("g1", "m1")
      assertEquals(listOf(true), advent.getAdvents().map { it.isRevealed })

      duplicates.add(MessageDuplicateData("m1", hasSource = true, countImages = 2, messageProblems = emptyList()))
      assertTrue(duplicates.exists("m1"))

      hallOfFame.setHallOfFameInfo("g1", "hof", 5)
      assertEquals(5, hallOfFame.getHallOfFameInfo("g1")?.threshold)
      assertTrue(hallOfFame.addMessage(HallOfFameMessage("m1", "g1", 1L, HallOfFameState.NOT_SELECTED, null, 2L)))
      assertEquals(HallOfFameState.NOT_SELECTED, hallOfFame.getMessage("m1")?.state)

      assertEquals(emptyList(), messages.get("missing")?.let { listOf(it) } ?: emptyList<MessageData>())
      assertEquals("https://discord/m1", messages.get("m1")?.url)
      assertTrue(mapping != null)
    }
  }

  companion object {
    private const val ROOT_PASSWORD = "test-root-password"
  }
}
