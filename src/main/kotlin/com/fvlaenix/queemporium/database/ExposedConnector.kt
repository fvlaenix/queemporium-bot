package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.transactions.transaction

/**
 * Base of every database connector. JDBC is blocking, so each query runs on [dispatcher] (the bot's dedicated database
 * pool, see `BotCoroutineProvider.dbPool`) and never on a pool that handles Discord events.
 *
 * Connectors do not create or alter tables: the schema belongs to the Flyway migrations (see [DatabaseMigrations],
 * `src/main/resources/db/migration`). A change to a table object here needs a new migration next to it.
 */
abstract class ExposedConnector(
  val database: Database,
  private val dispatcher: CoroutineDispatcher
) {
  /** Runs [statement] in one transaction on the database dispatcher. */
  protected suspend fun <T> tx(statement: Transaction.() -> T): T =
    withContext(dispatcher) { transaction(database, statement) }
}
