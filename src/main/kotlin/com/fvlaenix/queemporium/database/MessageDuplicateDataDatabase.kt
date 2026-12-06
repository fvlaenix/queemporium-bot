package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction

data class MessageDuplicateData(
  val messageId: String,
  val hasSource: Boolean,
  val countImages: Int,
  val messageProblems: List<MessageProblem>
) {
  data class FullInfo(
    val messageId: String,
    val text: String,
    val hasSource: Boolean,
    val url: String,
    val author: String,
    val epoch: Long,
    val countImages: Int,
    val messageProblems: List<MessageProblem>
  )

  fun withMessageData(messageData: MessageData): FullInfo {
    require(messageData.messageId == messageId) { "Mismatched message ids" }
    return FullInfo(
      messageId,
      messageData.text,
      hasSource,
      messageData.url,
      messageData.authorId,
      messageData.epoch,
      countImages,
      messageProblems
    )
  }
}

object MessageDuplicateDataTable : Table() {
  val messageId = varchar("messageId", 400)
  val hasSource = bool("hasSource")
  val countImages = integer("countImages")
  val messageProblems = varchar("messageProblems", 5000)

  override val primaryKey = PrimaryKey(messageId)
}

class MessageDuplicateDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(MessageDuplicateDataTable)
    }
  }

  suspend fun add(messageDuplicateData: MessageDuplicateData) = tx {
    val existing =
      MessageDuplicateDataTable.selectAll().where { MessageDuplicateDataTable.messageId eq messageDuplicateData.messageId }
    if (existing.count() > 0) return@tx
    MessageDuplicateDataTable.insert {
      it[messageId] = messageDuplicateData.messageId
      it[hasSource] = messageDuplicateData.hasSource
      it[countImages] = messageDuplicateData.countImages
      it[messageProblems] = Json.encodeToString(messageDuplicateData.messageProblems)
    }
  }

  suspend fun exists(messageId: String): Boolean = tx {
    MessageDuplicateDataTable.selectAll().where { MessageDuplicateDataTable.messageId eq messageId }.count() > 0
  }

  suspend fun get(messageId: String) = tx {
    val result =
      MessageDuplicateDataTable.selectAll().where { MessageDuplicateDataTable.messageId eq messageId }
        .singleOrNull()
    result?.let { get(it) }
  }

  suspend fun delete(messageId: String) = tx {
    MessageDuplicateDataTable.deleteWhere { MessageDuplicateDataTable.messageId eq messageId }
  }

  companion object {
    fun get(resultRow: ResultRow): MessageDuplicateData = MessageDuplicateData(
      resultRow[MessageDuplicateDataTable.messageId],
      resultRow[MessageDuplicateDataTable.hasSource],
      resultRow[MessageDuplicateDataTable.countImages],
      Json.decodeFromString(resultRow[MessageDuplicateDataTable.messageProblems])
    )
  }
}
