package com.fvlaenix.queemporium.database

import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

enum class HallOfFameState {
  NOT_SELECTED,
  TO_SEND,

  /** The announcement is being sent right now; the record is claimed by exactly one poster. */
  POSTING,
  POSTED
}

data class HallOfFameInfo(
  val guildId: String,
  val channelId: String,
  val threshold: Int
)

data class HallOfFameMessage(
  val messageId: String,
  val guildId: String,
  val timestamp: Long,
  val state: HallOfFameState,
  val hofMessageId: String?,
  val thresholdCrossDetectedAt: Long
)

object HallOfFameInfoTable : Table() {
  val guildId = varchar("guildId", 50).primaryKey()
  val channelId = varchar("channelId", 100)
  val threshold = integer("threshold")
}

object HallOfFameMessagesTable : Table() {
  val messageId = varchar("messageId", 400).primaryKey()
  val guildId = varchar("guildId", 50)
  val timestamp = long("timestamp")
  val state = varchar("state", 20)
  val hofMessageId = varchar("hofMessageId", 400).nullable()
  val thresholdCrossDetectedAt = long("thresholdCrossDetectedAt")

  init {
    index(false, guildId)
    index(false, timestamp)
    index(false, guildId, thresholdCrossDetectedAt)
  }
}

class HallOfFameConnector(private val database: Database) {
  init {
    transaction(database) {
      SchemaUtils.create(HallOfFameInfoTable, HallOfFameMessagesTable)
    }
  }

  fun setHallOfFameInfo(guildId: String, channelId: String, threshold: Int) = transaction(database) {
    val existing = HallOfFameInfoTable.select { HallOfFameInfoTable.guildId eq guildId }.count() > 0
    if (existing) {
      HallOfFameInfoTable.update({ HallOfFameInfoTable.guildId eq guildId }) {
        it[HallOfFameInfoTable.channelId] = channelId
        it[HallOfFameInfoTable.threshold] = threshold
      }
    } else {
      HallOfFameInfoTable.insert {
        it[HallOfFameInfoTable.guildId] = guildId
        it[HallOfFameInfoTable.channelId] = channelId
        it[HallOfFameInfoTable.threshold] = threshold
      }
    }
  }

  fun getHallOfFameInfo(guildId: String): HallOfFameInfo? = transaction(database) {
    HallOfFameInfoTable
      .select { HallOfFameInfoTable.guildId eq guildId }
      .map {
        HallOfFameInfo(
          guildId = it[HallOfFameInfoTable.guildId],
          channelId = it[HallOfFameInfoTable.channelId],
          threshold = it[HallOfFameInfoTable.threshold]
        )
      }
      .singleOrNull()
  }

  fun addMessage(message: HallOfFameMessage): Boolean = transaction(database) {
    val exists = HallOfFameMessagesTable
      .select { HallOfFameMessagesTable.messageId eq message.messageId }
      .limit(1)
      .any()
    if (exists) {
      return@transaction false
    }

    HallOfFameMessagesTable.insert {
      it[messageId] = message.messageId
      it[guildId] = message.guildId
      it[timestamp] = message.timestamp
      it[state] = message.state.name
      it[hofMessageId] = message.hofMessageId
      it[thresholdCrossDetectedAt] = message.thresholdCrossDetectedAt
    }
    true
  }

  /**
   * Atomically claims a message that is not in the table yet for posting (online threshold crossing).
   * Returns false if somebody else already owns the record (any state), so the caller must not post.
   */
  fun tryClaimNewForPosting(message: HallOfFameMessage): Boolean = try {
    transaction(database) {
      val exists = HallOfFameMessagesTable
        .select { HallOfFameMessagesTable.messageId eq message.messageId }
        .limit(1)
        .any()
      if (exists) return@transaction false

      HallOfFameMessagesTable.insert {
        it[messageId] = message.messageId
        it[guildId] = message.guildId
        it[timestamp] = message.timestamp
        it[state] = HallOfFameState.POSTING.name
        it[hofMessageId] = null
        it[thresholdCrossDetectedAt] = message.thresholdCrossDetectedAt
      }
      true
    }
  } catch (e: org.jetbrains.exposed.exceptions.ExposedSQLException) {
    // Primary key violation: a concurrent claim inserted the record between our check and insert
    false
  }

  /**
   * Atomically moves an existing record [from] -> POSTING with a single conditional UPDATE.
   * Returns true only for the caller that actually performed the transition.
   */
  fun tryClaimForPosting(messageId: String, from: HallOfFameState): Boolean = transaction(database) {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq from.name)
    }) {
      it[state] = HallOfFameState.POSTING.name
    } > 0
  }

  /** Rolls a failed POSTING claim back to [to] (a record claimed from scratch is deleted instead, see [releaseNewClaim]). */
  fun releaseClaim(messageId: String, to: HallOfFameState): Int = transaction(database) {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name)
    }) {
      it[state] = to.name
    }
  }

  /** Drops a record that was claimed from scratch by [tryClaimNewForPosting] after a failed send. */
  fun releaseNewClaim(messageId: String): Int = transaction(database) {
    HallOfFameMessagesTable.deleteWhere {
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name)
    }
  }

  /**
   * Crash recovery: claims left in POSTING by a previous process are returned to TO_SEND
   * (at-least-once, same as before for the background path).
   */
  fun resetStalePosting(): Int = transaction(database) {
    HallOfFameMessagesTable.update({ HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name }) {
      it[state] = HallOfFameState.TO_SEND.name
    }
  }

  fun markAsPosted(messageId: String, hofMessageId: String): Int = transaction(database) {
    HallOfFameMessagesTable.update({ HallOfFameMessagesTable.messageId eq messageId }) {
      it[state] = HallOfFameState.POSTED.name
      it[HallOfFameMessagesTable.hofMessageId] = hofMessageId
    }
  }

  fun getOldestToSendMessage(guildId: String): HallOfFameMessage? = transaction(database) {
    HallOfFameMessagesTable
      .select {
        (HallOfFameMessagesTable.guildId eq guildId) and
            (HallOfFameMessagesTable.state eq HallOfFameState.TO_SEND.name)
      }
      .orderBy(
        HallOfFameMessagesTable.thresholdCrossDetectedAt to SortOrder.ASC,
        HallOfFameMessagesTable.timestamp to SortOrder.ASC
      )
      .map {
        HallOfFameMessage(
          messageId = it[HallOfFameMessagesTable.messageId],
          guildId = it[HallOfFameMessagesTable.guildId],
          timestamp = it[HallOfFameMessagesTable.timestamp],
          state = HallOfFameState.valueOf(it[HallOfFameMessagesTable.state]),
          hofMessageId = it[HallOfFameMessagesTable.hofMessageId],
          thresholdCrossDetectedAt = it[HallOfFameMessagesTable.thresholdCrossDetectedAt]
        )
      }
      .firstOrNull()
  }

  fun getMessage(messageId: String): HallOfFameMessage? = transaction(database) {
    HallOfFameMessagesTable
      .select { HallOfFameMessagesTable.messageId eq messageId }
      .map {
        HallOfFameMessage(
          messageId = it[HallOfFameMessagesTable.messageId],
          guildId = it[HallOfFameMessagesTable.guildId],
          timestamp = it[HallOfFameMessagesTable.timestamp],
          state = HallOfFameState.valueOf(it[HallOfFameMessagesTable.state]),
          hofMessageId = it[HallOfFameMessagesTable.hofMessageId],
          thresholdCrossDetectedAt = it[HallOfFameMessagesTable.thresholdCrossDetectedAt]
        )
      }
      .singleOrNull()
  }

  fun getAll(): List<HallOfFameInfo> = transaction(database) {
    HallOfFameInfoTable.selectAll().map { resultRow ->
      HallOfFameInfo(
        guildId = resultRow[HallOfFameInfoTable.guildId],
        channelId = resultRow[HallOfFameInfoTable.channelId],
        threshold = resultRow[HallOfFameInfoTable.threshold],
      )
    }
  }

  fun computeHistogram(guildId: String, threshold: Int, lookbackDays: Long): Map<Long, Int> = transaction(database) {
    val emojiDataConnector = EmojiDataConnector(database)
    val messageDataConnector = MessageDataConnector(database)

    val nowEpoch = System.currentTimeMillis() / 1000
    val messagesAboveThreshold = emojiDataConnector.getMessagesAboveThreshold(guildId, threshold)
    val cutoffEpoch = nowEpoch - (lookbackDays * 24 * 60 * 60)

    val messageEpochs = messagesAboveThreshold.mapNotNull { messageId ->
      messageDataConnector.get(messageId)?.epoch
    }.filter { it >= cutoffEpoch }

    val bins = listOf(1L, 2L, 3L, 5L, 7L, 14L, 30L, 60L, 90L)

    bins.associateWith { days ->
      val binCutoff = nowEpoch - (days * 24 * 60 * 60)
      messageEpochs.count { it >= binCutoff }
    }
  }

  fun markMessagesAsToSend(guildId: String, maxAgeMillis: Long, currentTimeMillis: Long = System.currentTimeMillis()) =
    transaction(database) {
      val cutoffEpochSeconds = ((currentTimeMillis - maxAgeMillis).coerceAtLeast(0L)) / 1000
      HallOfFameMessagesTable.update({
        (HallOfFameMessagesTable.guildId eq guildId) and
            (HallOfFameMessagesTable.state eq HallOfFameState.NOT_SELECTED.name) and
            (HallOfFameMessagesTable.timestamp greaterEq cutoffEpochSeconds)
      }) {
        it[state] = HallOfFameState.TO_SEND.name
      }
    }

  fun updateOrInsertMessage(message: HallOfFameMessage) = transaction(database) {
    val existing = HallOfFameMessagesTable
      .select { HallOfFameMessagesTable.messageId eq message.messageId }
      .limit(1)
      .any()

    if (existing) {
      HallOfFameMessagesTable.update({ HallOfFameMessagesTable.messageId eq message.messageId }) {
        it[state] = message.state.name
        it[hofMessageId] = message.hofMessageId
        it[thresholdCrossDetectedAt] = message.thresholdCrossDetectedAt
      }
    } else {
      HallOfFameMessagesTable.insert {
        it[messageId] = message.messageId
        it[guildId] = message.guildId
        it[timestamp] = message.timestamp
        it[state] = message.state.name
        it[hofMessageId] = message.hofMessageId
        it[thresholdCrossDetectedAt] = message.thresholdCrossDetectedAt
      }
    }
  }

  fun cancelBacklog(guildId: String) = transaction(database) {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.guildId eq guildId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.TO_SEND.name)
    }) {
      it[state] = HallOfFameState.NOT_SELECTED.name
    }
  }
}
