package com.fvlaenix.queemporium.koin

import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import java.util.*

/**
 * H2 options that make the in-memory database accept the same migrations as production MySQL: MySQL mode (backtick
 * quoting, `KEY` clauses) and case-insensitive identifiers (MySQL table names are written in mixed case).
 */
const val H2_MYSQL_MODE = "MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"

fun createInMemoryDatabaseConfig(additionalInfo: String? = null): DatabaseConfiguration {
  val dbId = UUID.randomUUID().toString()
  return DatabaseConfiguration(
    url = "jdbc:h2:mem:test_db_$dbId${if (additionalInfo != null) "_$additionalInfo" else ""};$H2_MYSQL_MODE;DB_CLOSE_DELAY=-1",
    driver = "org.h2.Driver",
    user = "sa",
    password = ""
  )
}