package com.fvlaenix.queemporium.database

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import com.fvlaenix.queemporium.commands.advent.AdventDataTable
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.koin.H2_MYSQL_MODE
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Flyway migrations on H2 (MySQL mode). The same scripts are checked against a real MySQL in [MysqlMigrationsTest]. */
class DatabaseMigrationsTest {
  private lateinit var dataSource: HikariDataSource

  @BeforeEach
  fun setup() {
    dataSource = DatabaseConfiguration(
      url = "jdbc:h2:mem:migrations_${UUID.randomUUID()};$H2_MYSQL_MODE;DB_CLOSE_DELAY=-1",
      driver = "org.h2.Driver",
      user = "sa",
      password = ""
    ).createDataSource()
  }

  @AfterEach
  fun cleanup() {
    dataSource.close()
  }

  private fun tableNames(): Set<String> = dataSource.connection.use { connection ->
    connection.metaData.getTables(null, connection.schema, "%", arrayOf("TABLE")).use { rs ->
      buildSet { while (rs.next()) add(rs.getString("TABLE_NAME").lowercase()) }
    }
  }

  private fun historyVersions(): List<Pair<String, Boolean>> = dataSource.connection.use { connection ->
    connection.createStatement().use { st ->
      st.executeQuery("SELECT \"version\", \"success\" FROM \"${DatabaseMigrations.HISTORY_TABLE}\" WHERE \"version\" IS NOT NULL ORDER BY \"installed_rank\"")
        .use { rs -> buildList { while (rs.next()) add(rs.getString(1) to rs.getBoolean(2)) } }
    }
  }

  @Test
  fun `empty database gets every table`() {
    val result = DatabaseMigrations.migrate(dataSource)

    assertTrue(result.success)
    assertEquals(ALL_TABLES, tableNames() - DatabaseMigrations.HISTORY_TABLE)
    assertEquals(listOf("1" to true), historyVersions())
  }

  @Test
  fun `start log shows the current schema version when nothing is migrated`() {
    DatabaseMigrations.migrate(dataSource)
    val logger = LoggerFactory.getLogger(DatabaseMigrations::class.java) as Logger
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    logger.addAppender(appender)
    try {
      DatabaseMigrations.migrate(dataSource)
    } finally {
      logger.detachAppender(appender)
    }

    val message = appender.list.single { it.formattedMessage.startsWith("Database schema is at version") }
    assertEquals("Database schema is at version 1; migrations applied: 0", message.formattedMessage)
  }

  @Test
  fun `second run changes nothing`() {
    DatabaseMigrations.migrate(dataSource)
    val result = DatabaseMigrations.migrate(dataSource)

    assertEquals(0, result.migrationsExecuted)
    assertEquals(listOf("1" to true), historyVersions())
  }

  @Test
  fun `existing schema without history is baselined and keeps its data`() {
    // The schema and the rows that production has, created by the old code before Flyway existed.
    dataSource.connection.use { connection ->
      connection.createStatement().use { st ->
        st.execute("CREATE TABLE `GuildInfo` (`guildId` VARCHAR(50) NOT NULL, `duplicateChannelInfo` VARCHAR(100) NULL, `excludedChannelsIds` VARCHAR(10000) NOT NULL, PRIMARY KEY (`guildId`))")
        st.execute("INSERT INTO `GuildInfo` VALUES ('g1', 'c1', 'x,y')")
      }
    }

    val result = DatabaseMigrations.migrate(dataSource)

    assertTrue(result.success)
    assertEquals(listOf("0" to true, "1" to true), historyVersions())
    // Tables that production never had (a feature that was never enabled) are created, the existing one is untouched.
    assertEquals(ALL_TABLES, tableNames() - DatabaseMigrations.HISTORY_TABLE)
    val rows = dataSource.connection.use { connection ->
      connection.createStatement().use { st ->
        st.executeQuery("SELECT `guildId`, `duplicateChannelInfo`, `excludedChannelsIds` FROM `GuildInfo`").use { rs ->
          buildList { while (rs.next()) add(listOf(rs.getString(1), rs.getString(2), rs.getString(3))) }
        }
      }
    }
    assertEquals(listOf(listOf("g1", "c1", "x,y")), rows)
  }

  @Test
  fun `migrated schema matches the Exposed table definitions`() {
    DatabaseMigrations.migrate(dataSource)
    val database = Database.connect(dataSource)

    val missing = transaction(database) { SchemaUtils.statementsRequiredToActualizeScheme(*EXPOSED_TABLES) }

    assertEquals(emptyList(), missing, "Exposed table objects and db/migration drifted apart")
  }

  @Test
  fun `booleans and nullable columns round-trip through the migrated schema`() {
    DatabaseMigrations.migrate(dataSource)
    val database = Database.connect(dataSource)

    transaction(database) {
      AdventDataTable.insert {
        it[messageId] = "m"
        it[messageDescription] = "d"
        it[guildPostId] = "g"
        it[channelPostId] = "c"
        it[epoch] = 5L
        it[isRevealed] = true
      }
      assertTrue(AdventDataTable.selectAll().single()[AdventDataTable.isRevealed])
    }
  }

  companion object {
    val ALL_TABLES = setOf(
      "adventdata", "authordata", "correctauthormapping", "emojidata", "guildinfo", "halloffameinfo",
      "halloffamemessages", "imagemapping", "messagedata", "messagedependency", "messageduplicatedata",
      "messageemojidata"
    )

    val EXPOSED_TABLES: Array<Table> = arrayOf(
      AdventDataTable, AuthorDataTable, CorrectAuthorMappingTable, EmojiDataTable, GuildInfoTable,
      HallOfFameInfoTable, HallOfFameMessagesTable, ImageMappingTable, MessageDataTable, MessageDependencyTable,
      MessageDuplicateDataTable, MessageEmojiDataTable
    )
  }
}
