package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

data class MessageEmojiData(
  val messageId: String,
  val count: Int
)

object MessageEmojiDataTable : Table() {
  val messageId = varchar("messageId", 400).primaryKey()
  val count = integer("count")
}

class MessageEmojiDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(MessageEmojiDataTable)
    }
  }

  suspend fun insert(message: MessageEmojiData) = tx {
    if (MessageEmojiDataTable.select { MessageEmojiDataTable.messageId eq message.messageId }.count() > 0) {
      MessageEmojiDataTable.update({ MessageEmojiDataTable.messageId eq message.messageId }) {
        it[messageId] = message.messageId
        it[count] = message.count
      }
    } else {
      MessageEmojiDataTable.insert {
        it[messageId] = message.messageId
        it[count] = message.count
      }
    }
  }

  suspend fun get(messageId: String) = tx {
    MessageEmojiDataTable.select { MessageEmojiDataTable.messageId eq messageId }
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