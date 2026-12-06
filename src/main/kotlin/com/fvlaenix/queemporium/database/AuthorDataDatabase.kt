package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction

data class AuthorData(
  val authorId: String,
  val guildId: String,
  val authorName: String
)

object AuthorDataTable : Table() {
  val authorId = varchar("authorId", 100)
  val guildId = varchar("guildId", 50)
  val authorName = varchar("authorName", 100)

  init {
    index(true, authorId, guildId)
  }
}

class AuthorDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(AuthorDataTable)
    }
  }

  suspend fun replaceAuthors(authors: List<AuthorData>, guildId: String) = tx {
    AuthorDataTable.deleteWhere { AuthorDataTable.guildId eq guildId }

    authors.forEach { author ->
      AuthorDataTable.insert {
        it[authorId] = author.authorId
        it[AuthorDataTable.guildId] = author.guildId
        it[authorName] = author.authorName
      }
    }
  }

  suspend fun getAuthorsByGuildId(guildId: String): List<AuthorData> = tx {
    AuthorDataTable.selectAll().where { AuthorDataTable.guildId eq guildId }
      .map { row ->
        AuthorData(
          authorId = row[AuthorDataTable.authorId],
          guildId = row[AuthorDataTable.guildId],
          authorName = row[AuthorDataTable.authorName]
        )
      }
  }

  suspend fun hasAuthor(guildId: String, authorId: String): Boolean = tx {
    AuthorDataTable.selectAll().where {
      (AuthorDataTable.guildId eq guildId) and
          (AuthorDataTable.authorId eq authorId)
    }.count() > 0
  }
}