package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.metrics.BotMetrics
import com.fvlaenix.queemporium.utils.Logging
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.output.MigrateResult
import javax.sql.DataSource

/**
 * Brings the database schema up to date with the Flyway migrations in `db/migration` (classpath).
 * It is the only place that creates or changes tables: connectors never do.
 *
 * The bot used to create its tables with Exposed `SchemaUtils.create`, so production already holds a schema without any
 * Flyway history. [baselineOnMigrate] makes Flyway treat such a non-empty schema as already being at version
 * [BASELINE_VERSION] (= before `V1`) instead of failing, and `V1__baseline_schema.sql` is idempotent
 * (`CREATE TABLE IF NOT EXISTS`), so on an existing schema it changes nothing and only fills in tables that were never
 * created. On an empty database (fresh install, tests) all migrations simply run in order.
 */
object DatabaseMigrations {
  private val LOG = Logging.getLogger(DatabaseMigrations::class.java)

  const val LOCATION = "classpath:db/migration"

  /** Own history table, so it cannot clash with another application that uses Flyway in the same schema. */
  const val HISTORY_TABLE = "queemporium_bot_schema_history"

  /** Version assigned to a pre-Flyway schema. Lower than every migration, so `V1` is still executed. */
  const val BASELINE_VERSION = "0"

  fun migrate(dataSource: DataSource): MigrateResult {
    val flyway = Flyway.configure()
      .dataSource(dataSource)
      .locations(LOCATION)
      .table(HISTORY_TABLE)
      .baselineOnMigrate(true)
      .baselineVersion(BASELINE_VERSION)
      .baselineDescription("Schema created by Exposed SchemaUtils.create before Flyway")
      .validateOnMigrate(true)
      .cleanDisabled(true)
      .load()

    val result = flyway.migrate()
    recordMetrics(flyway, result)
    LOG.info(
      "Database schema is at version {}; migrations applied: {}",
      currentVersion(flyway) ?: result.targetSchemaVersion ?: BASELINE_VERSION,
      result.migrationsExecuted
    )
    return result
  }

  /** Current schema version from the history table (`targetSchemaVersion` of the result is null when nothing ran). */
  private fun currentVersion(flyway: Flyway): String? = try {
    flyway.info().current()?.version?.version
  } catch (e: Exception) {
    LOG.warn("Can't read the current Flyway version", e)
    null
  }

  private fun recordMetrics(flyway: Flyway, result: MigrateResult) {
    try {
      val info = flyway.info()
      val version = info.current()?.version?.version?.substringBefore('.')?.toLongOrNull() ?: 0L
      BotMetrics.flywayMigrated(
        schemaVersion = version,
        applied = info.applied().count { it.type.toString() != "BASELINE" },
        pending = info.pending().size,
        executedNow = result.migrationsExecuted
      )
    } catch (e: Exception) {
      LOG.warn("Can't read the Flyway state for metrics", e)
    }
  }
}
