package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.koin.H2_MYSQL_MODE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.sql.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Connectors run blocking JDBC on the database dispatcher they are given, never on the pool of the caller, so a slow
 * or backed-up database cannot occupy the threads that handle live Discord events.
 */
class ExposedConnectorDispatcherTest {
  private val dbExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-db-thread") }
  private val botExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-bot-thread") }
  private val dbPool: CoroutineDispatcher = dbExecutor.asCoroutineDispatcher()
  private val botPool: CoroutineDispatcher = botExecutor.asCoroutineDispatcher()

  private lateinit var database: Database

  @BeforeEach
  fun setup() {
    val dbFile = File.createTempFile("test-dispatcher", ".db")
    dbFile.deleteOnExit()
    val url = "jdbc:h2:${dbFile.absolutePath};$H2_MYSQL_MODE"
    DatabaseConfiguration(url = url, driver = "org.h2.Driver", user = "", password = "")
      .createDataSource()
      .use { DatabaseMigrations.migrate(it) }
    database = Database.connect(url = url, driver = "org.h2.Driver")
  }

  @AfterEach
  fun cleanup() {
    dbExecutor.shutdownNow()
    botExecutor.shutdownNow()
  }

  /** Exposes what thread a query really runs on. */
  private class ThreadProbeConnector(database: Database, dispatcher: CoroutineDispatcher) :
    ExposedConnector(database, dispatcher) {
    suspend fun threadOfQuery(): String = tx { Thread.currentThread().name }
  }

  @Test
  fun `query runs on the database dispatcher and the caller resumes on its own pool`() = runBlocking {
    val probe = ThreadProbeConnector(database, dbPool)

    // coroutine debug mode appends " @coroutine#N" to the thread name
    val (queryThread, callerThreadAfter) = withContext(botPool) {
      assertTrue(Thread.currentThread().name.startsWith("test-bot-thread"))
      probe.threadOfQuery() to Thread.currentThread().name
    }

    assertTrue(queryThread.startsWith("test-db-thread"), "query ran on $queryThread")
    assertTrue(callerThreadAfter.startsWith("test-bot-thread"), "caller resumed on $callerThreadAfter")
  }

  @Test
  fun `real connector queries are not executed on the bot pool`() = runBlocking {
    val connector = GuildInfoConnector(database, dbPool)

    withContext(botPool) {
      connector.addExcludingChannel("guild", "channel")
      assertTrue(connector.isChannelExcluded("guild", "channel"))
    }
  }

  @Test
  fun `busy database dispatcher does not block the bot pool`() = runBlocking {
    val connector = GuildInfoConnector(database, dbPool)
    val release = CountDownLatch(1)
    val dbOccupied = CompletableDeferred<Unit>()

    // A slow query (a heavy start-up scan, say) holds the only database thread.
    val slowQuery = launch(dbPool) {
      dbOccupied.complete(Unit)
      release.await() // a real blocking wait, like a JDBC call
    }
    try {
      dbOccupied.await()

      // A live event queues its own query behind it ...
      val liveQuery = async(botPool) { connector.isChannelExcluded("guild", "channel") }

      // ... but the bot pool thread is free: other event work on the same single thread still runs.
      val otherEventWork = withTimeout(2_000) { async(botPool) { Thread.currentThread().name }.await() }
      assertTrue(otherEventWork.startsWith("test-bot-thread"))
      assertTrue(liveQuery.isActive, "the live query has to wait for the busy database thread")

      release.countDown()
      slowQuery.join()
      assertEquals(false, withTimeout(5_000) { liveQuery.await() })
    } finally {
      release.countDown() // never leave the database thread blocked if an assertion above fails
    }
  }
}
