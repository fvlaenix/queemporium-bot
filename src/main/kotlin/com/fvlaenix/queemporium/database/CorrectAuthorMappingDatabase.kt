package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import com.fvlaenix.queemporium.author.AuthorMapper
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction

data class CorrectAuthorMappingData(
  val from: String,
  val to: String
)

object CorrectAuthorMappingTable : Table() {
  val from = varchar("from", 255)
  val to = varchar("to", 255)

  init {
    index(true, from, to)
  }
}

class CorrectAuthorMappingConnector(
  val database: Database,
  private val dispatcher: CoroutineDispatcher
) : AuthorMapper() {
  init {
    transaction(database) {
      SchemaUtils.create(CorrectAuthorMappingTable)
    }
  }

  override suspend fun authorMapping(): Map<List<String>, List<String>> = withContext(dispatcher) {
    transaction(database) {
      CorrectAuthorMappingTable
        .selectAll()
        .associate {
          it[CorrectAuthorMappingTable.from].split("/").map { it.trim() } to
              it[CorrectAuthorMappingTable.to].split("/").map { it.trim() }
        }
    }
  }
}
