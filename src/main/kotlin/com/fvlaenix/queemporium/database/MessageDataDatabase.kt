package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import net.dv8tion.jda.api.entities.Message
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction

data class MessageData(
  val messageId: String,
  val guildId: String?,
  val channelId: String,
  val text: String,
  val url: String,
  val authorId: String,
  val epoch: Long,
)

/** Builds the stored [MessageData] snapshot of a JDA [Message]. */
fun Message.toMessageData(): MessageData = MessageData(
  messageId = id,
  guildId = guildId,
  channelId = channelId,
  text = contentRaw,
  url = jumpUrl,
  authorId = author.id,
  epoch = timeCreated.toEpochSecond(),
)

object MessageDataTable : Table() {
  val messageId = varchar("messageId", 400)
  val guildId = varchar("guildId", 100).nullable()
  val channelId = varchar("channelId", 100)
  val text = varchar("text", 5000)
  val url = varchar("url", 300)
  val authorId = varchar("authorId", 100)
  val epoch = long("epoch")

  override val primaryKey = PrimaryKey(messageId)
}

class MessageDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(MessageDataTable)
    }
  }

  suspend fun add(messageData: MessageData) = tx {
    val message = MessageDataTable.selectAll().where { MessageDataTable.messageId eq messageData.messageId }
    if (message.count() > 0) return@tx
    MessageDataTable.insert {
      it[messageId] = messageData.messageId
      it[guildId] = messageData.guildId
      it[channelId] = messageData.channelId
      it[text] = messageData.text
      it[url] = messageData.url
      it[authorId] = messageData.authorId
      it[epoch] = messageData.epoch
    }
  }

  suspend fun get(messageId: String): MessageData? = tx { getInTransaction(messageId) }

  suspend fun delete(messageId: String) = tx {
    MessageDataTable.deleteWhere { MessageDataTable.messageId eq messageId }
  }

  companion object {
    /** Must be called inside a transaction. */
    internal fun getInTransaction(messageId: String): MessageData? =
      MessageDataTable.selectAll().where { MessageDataTable.messageId eq messageId }.map { get(it) }.singleOrNull()

    fun get(resultRow: ResultRow): MessageData = MessageData(
      resultRow[MessageDataTable.messageId],
      resultRow[MessageDataTable.guildId],
      resultRow[MessageDataTable.channelId],
      resultRow[MessageDataTable.text],
      resultRow[MessageDataTable.url],
      resultRow[MessageDataTable.authorId],
      resultRow[MessageDataTable.epoch],
    )
  }
}
