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
 * Schema creation in `init` blocks stays plain blocking `transaction(database)`: connectors are created once while the
 * application starts, before any coroutine work begins.
 */
abstract class ExposedConnector(
  val database: Database,
  private val dispatcher: CoroutineDispatcher
) {
  /** Runs [statement] in one transaction on the database dispatcher. */
  protected suspend fun <T> tx(statement: Transaction.() -> T): T =
    withContext(dispatcher) { transaction(database, statement) }
}
