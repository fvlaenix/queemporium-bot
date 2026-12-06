package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

data class GuildInfo(
  val guildId: String,
  val duplicateChannelInfo: String?,
  val excludedChannelsIds: Set<String>
)

object GuildInfoTable : Table() {
  val guildId = varchar("guildId", 50)
  val duplicateChannelInfo = varchar("duplicateChannelInfo", length = 100).nullable()
  val excludedChannelsIds = varchar("excludedChannelsIds", length = 10000)

  override val primaryKey = PrimaryKey(guildId)
}

class GuildInfoConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(GuildInfoTable)
    }
  }

  suspend fun getGuildInfo(guildId: String): GuildInfo? = tx {
    val guild = GuildInfoTable.selectAll().where { GuildInfoTable.guildId eq guildId }
    if (guild.count() > 0) get(guild.single())
    else null
  }

  private suspend fun setGuildInfo(guildId: String, duplicateId: String?, excludedChannelsId: Set<String>) =
    tx {
      val excludedChannelIdsString = Json.encodeToString(excludedChannelsId)
      val guild = GuildInfoTable.selectAll().where { GuildInfoTable.guildId eq guildId }
      if (guild.count() > 0) {
        GuildInfoTable.update({ GuildInfoTable.guildId eq guildId }) {
          it[excludedChannelsIds] = excludedChannelIdsString
          it[duplicateChannelInfo] = duplicateId
        }
      } else {
        GuildInfoTable.insert {
          it[GuildInfoTable.guildId] = guildId
          it[excludedChannelsIds] = excludedChannelIdsString
          it[duplicateChannelInfo] = duplicateId
        }
      }
    }

  suspend fun setDuplicateInfo(guildId: String, duplicateId: String?) {
    val guild = getGuildInfo(guildId) ?: getEmptyChannel(guildId)
    setGuildInfo(guild.guildId, duplicateId, guild.excludedChannelsIds)
  }

  suspend fun addExcludingChannel(guildId: String, channelId: String) {
    val guild = getGuildInfo(guildId) ?: getEmptyChannel(guildId)
    setGuildInfo(guild.guildId, guild.duplicateChannelInfo, guild.excludedChannelsIds + channelId)
  }

  suspend fun removeExcludingChannel(guildId: String, channelId: String) {
    val guild = getGuildInfo(guildId) ?: getEmptyChannel(guildId)
    setGuildInfo(guild.guildId, guild.duplicateChannelInfo, guild.excludedChannelsIds - channelId)
  }

  suspend fun getDuplicateInfoChannel(guildId: String): String? {
    val guild = getGuildInfo(guildId) ?: getEmptyChannel(guildId)
    return guild.duplicateChannelInfo
  }

  suspend fun isChannelExcluded(guildId: String, channelId: String): Boolean {
    val guild = getGuildInfo(guildId) ?: getEmptyChannel(guildId)
    return guild.excludedChannelsIds.contains(channelId)
  }

  suspend fun getAllGuilds(): List<GuildInfo> = tx {
    return@tx GuildInfoTable.selectAll().map { get(it) }
  }

  companion object {
    fun get(resultRow: ResultRow): GuildInfo = GuildInfo(
      resultRow[GuildInfoTable.guildId],
      resultRow[GuildInfoTable.duplicateChannelInfo],
      Json.decodeFromString(resultRow[GuildInfoTable.excludedChannelsIds])
    )

    fun getEmptyChannel(guildId: String): GuildInfo = GuildInfo(
      guildId, null, setOf()
    )
  }
}