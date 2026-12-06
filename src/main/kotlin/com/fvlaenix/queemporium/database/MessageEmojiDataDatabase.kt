package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greater
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.lessEq

data class MessageEmojiData(
  val messageId: String,
  val count: Int
)

object MessageEmojiDataTable : Table() {
  val messageId = varchar("messageId", 400)
  val count = integer("count")

  override val primaryKey = PrimaryKey(messageId)
}

class MessageEmojiDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  /** Stores [message], replacing the count of the same message; atomic, so concurrent writers cannot collide. */
  suspend fun insert(message: MessageEmojiData) = tx {
    MessageEmojiDataTable.upsert {
      it[messageId] = message.messageId
      it[count] = message.count
    }
  }

  suspend fun get(messageId: String) = tx {
    MessageEmojiDataTable.selectAll().where { MessageEmojiDataTable.messageId eq messageId }
      .singleOrNull()?.let { get(it) }
  }

  suspend fun delete(messageId: String) = tx {
    MessageEmojiDataTable.deleteWhere { MessageEmojiDataTable.messageId eq messageId }
  }

  companion object {
    fun get(resultRow: ResultRow) = MessageEmojiData(
      resultRow[MessageEmojiDataTable.messageId],
      resultRow[MessageEmojiDataTable.count]
    )
  }
}