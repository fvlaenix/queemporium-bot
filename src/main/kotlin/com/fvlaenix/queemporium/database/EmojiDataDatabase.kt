package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greater
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.lessEq
import org.jetbrains.exposed.sql.transactions.transaction

data class EmojiData(
  val messageId: String,
  val emojiId: String,
  val authorId: String
)

data class EmojiTopMessageData(
  val messageId: String,
  val authorName: String,
  val url: String,
  val emojiesCount: Int
)

object EmojiDataTable : Table() {
  val messageId = varchar("messageId", 400)
  val emojiId = varchar("emojiId", 100)
  val authorId = varchar("authorId", 100)

  init {
    index(false, authorId)
    index(true, messageId, emojiId, authorId)
  }
}

class EmojiDataConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(EmojiDataTable)
    }
  }

  private fun insertUnderTransaction(emojiData: EmojiData) {
    if (EmojiDataTable.selectAll().where {
        (EmojiDataTable.emojiId eq emojiData.emojiId) and
            (EmojiDataTable.messageId eq emojiData.messageId) and
            (EmojiDataTable.authorId eq emojiData.authorId)
      }.count() > 0) return
    EmojiDataTable.insert {
      it[messageId] = emojiData.messageId
      it[emojiId] = emojiData.emojiId
      it[authorId] = emojiData.authorId
    }
  }

  suspend fun insert(emojiData: EmojiData) = tx {
    insertUnderTransaction(emojiData)
  }

  suspend fun insert(emojiDatas: Collection<EmojiData>) = tx {
    emojiDatas.forEach { emojiData ->
      insertUnderTransaction(emojiData)
    }
  }

  suspend fun delete(messageId: String) = tx {
    EmojiDataTable.deleteWhere { EmojiDataTable.messageId eq messageId }
  }

  /** Messages of [guildId] (optionally of one channel) created in `(startEpoch, endEpoch]`, epochs in milliseconds. */
  private fun timeAndGuildChannelFilter(
    guildId: String,
    channelId: String?,
    startEpoch: Long,
    endEpoch: Long
  ): Op<Boolean> {
    val inGuildAndTime = (MessageDataTable.epoch greater startEpoch / 1000) and
        (MessageDataTable.epoch lessEq endEpoch / 1000) and
        (MessageDataTable.guildId eq guildId)
    return if (channelId != null) inGuildAndTime and (MessageDataTable.channelId eq channelId) else inGuildAndTime
  }

  suspend fun getTopMessages(
    guildId: String,
    channelId: String?,
    startEpoch: Long,
    endEpoch: Long,
    count: Int
  ): List<EmojiTopMessageData> = tx {
    val countEmojis = EmojiDataTable.messageId.count().alias("count_emojis")

    MessageDataTable
      .join(
        EmojiDataTable,
        JoinType.LEFT,
        additionalConstraint = { MessageDataTable.messageId eq EmojiDataTable.messageId }
      )
      .join(
        AuthorDataTable,
        JoinType.INNER,
        additionalConstraint = {
          (MessageDataTable.authorId eq AuthorDataTable.authorId) and
              (AuthorDataTable.guildId eq guildId)
        }
      )
      .select(
        MessageDataTable.messageId,
        AuthorDataTable.authorName,
        MessageDataTable.url,
        countEmojis
      )
      .where(timeAndGuildChannelFilter(guildId, channelId, startEpoch, endEpoch))
      .groupBy(
        MessageDataTable.messageId,
        AuthorDataTable.authorName,
        MessageDataTable.url
      )
      .orderBy(countEmojis, SortOrder.DESC)
      .limit(count)
      .map { row ->
        EmojiTopMessageData(
          messageId = row[MessageDataTable.messageId],
          authorName = row[AuthorDataTable.authorName],
          url = row[MessageDataTable.url],
          emojiesCount = row[countEmojis].toInt()
        )
      }
  }

  suspend fun getMessagesAboveThreshold(
    guildId: String,
    threshold: Int,
  ): List<String> = tx { messagesAboveThreshold(guildId, threshold) }

  companion object {
    /** Must be called inside a transaction. */
    internal fun messagesAboveThreshold(guildId: String, threshold: Int): List<String> =
      (EmojiDataTable.join(MessageDataTable, JoinType.INNER) {
        EmojiDataTable.messageId eq MessageDataTable.messageId
      })
        .select(EmojiDataTable.messageId, EmojiDataTable.messageId.count())
        .where { MessageDataTable.guildId eq guildId }
        .groupBy(EmojiDataTable.messageId)
        .having { EmojiDataTable.messageId.count() greaterEq threshold.toLong() }
        .map { it[EmojiDataTable.messageId] }
  }
}
