package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.metrics.BotMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq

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
  val guildId = varchar("guildId", 50)
  val channelId = varchar("channelId", 100)
  val threshold = integer("threshold")

  override val primaryKey = PrimaryKey(guildId)
}

object HallOfFameMessagesTable : Table() {
  val messageId = varchar("messageId", 400)
  val guildId = varchar("guildId", 50)
  val timestamp = long("timestamp")
  val state = varchar("state", 20)
  val hofMessageId = varchar("hofMessageId", 400).nullable()
  val thresholdCrossDetectedAt = long("thresholdCrossDetectedAt")

  override val primaryKey = PrimaryKey(messageId)

  init {
    index(false, guildId)
    index(false, timestamp)
    index(false, guildId, thresholdCrossDetectedAt)
  }
}

class HallOfFameConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  suspend fun setHallOfFameInfo(guildId: String, channelId: String, threshold: Int) = tx {
    val existing = HallOfFameInfoTable.selectAll().where { HallOfFameInfoTable.guildId eq guildId }.count() > 0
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

  suspend fun getHallOfFameInfo(guildId: String): HallOfFameInfo? = tx {
    HallOfFameInfoTable
      .selectAll().where { HallOfFameInfoTable.guildId eq guildId }
      .map {
        HallOfFameInfo(
          guildId = it[HallOfFameInfoTable.guildId],
          channelId = it[HallOfFameInfoTable.channelId],
          threshold = it[HallOfFameInfoTable.threshold]
        )
      }
      .singleOrNull()
  }

  suspend fun addMessage(message: HallOfFameMessage): Boolean = tx {
    val exists = HallOfFameMessagesTable
      .selectAll().where { HallOfFameMessagesTable.messageId eq message.messageId }
      .limit(1)
      .any()
    if (exists) {
      return@tx false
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
  suspend fun tryClaimNewForPosting(message: HallOfFameMessage): Boolean = try {
    tx {
      val exists = HallOfFameMessagesTable
        .selectAll().where { HallOfFameMessagesTable.messageId eq message.messageId }
        .limit(1)
        .any()
      if (exists) return@tx false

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
  suspend fun tryClaimForPosting(messageId: String, from: HallOfFameState): Boolean = tx {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq from.name)
    }) {
      it[state] = HallOfFameState.POSTING.name
    } > 0
  }

  /** Rolls a failed POSTING claim back to [to] (a record claimed from scratch is deleted instead, see [releaseNewClaim]). */
  suspend fun releaseClaim(messageId: String, to: HallOfFameState): Int = tx {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name)
    }) {
      it[state] = to.name
    }
  }

  /** Drops a record that was claimed from scratch by [tryClaimNewForPosting] after a failed send. */
  suspend fun releaseNewClaim(messageId: String): Int = tx {
    HallOfFameMessagesTable.deleteWhere {
      (HallOfFameMessagesTable.messageId eq messageId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name)
    }
  }

  /**
   * Crash recovery: claims left in POSTING by a previous process are returned to TO_SEND
   * (at-least-once, same as before for the background path).
   */
  suspend fun resetStalePosting(): Int = tx {
    HallOfFameMessagesTable.update({ HallOfFameMessagesTable.state eq HallOfFameState.POSTING.name }) {
      it[state] = HallOfFameState.TO_SEND.name
    }
  }

  suspend fun markAsPosted(messageId: String, hofMessageId: String): Int = tx {
    HallOfFameMessagesTable.update({ HallOfFameMessagesTable.messageId eq messageId }) {
      it[state] = HallOfFameState.POSTED.name
      it[HallOfFameMessagesTable.hofMessageId] = hofMessageId
    }
  }

  suspend fun getOldestToSendMessage(guildId: String): HallOfFameMessage? = tx {
    HallOfFameMessagesTable
      .selectAll().where {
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

  suspend fun getMessage(messageId: String): HallOfFameMessage? = tx {
    HallOfFameMessagesTable
      .selectAll().where { HallOfFameMessagesTable.messageId eq messageId }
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

  suspend fun getAll(): List<HallOfFameInfo> = tx {
    HallOfFameInfoTable.selectAll().map { resultRow ->
      HallOfFameInfo(
        guildId = resultRow[HallOfFameInfoTable.guildId],
        channelId = resultRow[HallOfFameInfoTable.channelId],
        threshold = resultRow[HallOfFameInfoTable.threshold],
      )
    }
  }

  suspend fun computeHistogram(guildId: String, threshold: Int, lookbackDays: Long): Map<Long, Int> = tx {
    val nowEpoch = System.currentTimeMillis() / 1000
    val messagesAboveThreshold = EmojiDataConnector.messagesAboveThreshold(guildId, threshold)
    val cutoffEpoch = nowEpoch - (lookbackDays * 24 * 60 * 60)

    val messageEpochs = messagesAboveThreshold.mapNotNull { messageId ->
      MessageDataConnector.getInTransaction(messageId)?.epoch
    }.filter { it >= cutoffEpoch }

    val bins = listOf(1L, 2L, 3L, 5L, 7L, 14L, 30L, 60L, 90L)

    bins.associateWith { days ->
      val binCutoff = nowEpoch - (days * 24 * 60 * 60)
      messageEpochs.count { it >= binCutoff }
    }
  }

  suspend fun markMessagesAsToSend(guildId: String, maxAgeMillis: Long, currentTimeMillis: Long = System.currentTimeMillis()) =
    tx {
      val cutoffEpochSeconds = ((currentTimeMillis - maxAgeMillis).coerceAtLeast(0L)) / 1000
      HallOfFameMessagesTable.update({
        (HallOfFameMessagesTable.guildId eq guildId) and
            (HallOfFameMessagesTable.state eq HallOfFameState.NOT_SELECTED.name) and
            (HallOfFameMessagesTable.timestamp greaterEq cutoffEpochSeconds)
      }) {
        it[state] = HallOfFameState.TO_SEND.name
      }
    }

  suspend fun updateOrInsertMessage(message: HallOfFameMessage) = tx {
    val existing = HallOfFameMessagesTable
      .selectAll().where { HallOfFameMessagesTable.messageId eq message.messageId }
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

  suspend fun cancelBacklog(guildId: String) = tx {
    HallOfFameMessagesTable.update({
      (HallOfFameMessagesTable.guildId eq guildId) and
          (HallOfFameMessagesTable.state eq HallOfFameState.TO_SEND.name)
    }) {
      it[state] = HallOfFameState.NOT_SELECTED.name
    }
  }

  /** Number of records in every [HallOfFameState] (zero for states with no record). */
  suspend fun countByState(): Map<HallOfFameState, Long> = tx {
    val counts = HallOfFameMessagesTable
      .select(HallOfFameMessagesTable.state, HallOfFameMessagesTable.messageId.count())
      .groupBy(HallOfFameMessagesTable.state)
      .associate { it[HallOfFameMessagesTable.state] to it[HallOfFameMessagesTable.messageId.count()] }
    HallOfFameState.entries.associateWith { counts[it.name] ?: 0L }
  }

  /**
   * Publishes [countByState] as the `queemporium_hall_of_fame_messages` gauges. Called after the places that change a
   * state; a failure here is logged by nobody and never reaches the caller: metrics must not break the feature.
   */
  suspend fun publishStateMetrics() {
    try {
      val counts = withContext(NonCancellable) { countByState() }
      BotMetrics.hallOfFameStates(counts.mapKeys { it.key.name })
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // the gauges keep their previous values
    }
  }
}
