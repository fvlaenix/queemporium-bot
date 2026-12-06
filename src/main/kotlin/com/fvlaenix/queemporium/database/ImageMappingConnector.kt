package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction

object ImageMappingTable : Table() {
  val key = varchar("key", 255)
  val s3Path = varchar("s3Path", 1024)

  override val primaryKey = PrimaryKey(key)
}

class ImageMappingConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(ImageMappingTable)
    }
  }

  suspend fun get(key: String): String? = tx {
    ImageMappingTable
      .selectAll().where { ImageMappingTable.key eq key }
      .map { it[ImageMappingTable.s3Path] }
      .singleOrNull()
  }
}
