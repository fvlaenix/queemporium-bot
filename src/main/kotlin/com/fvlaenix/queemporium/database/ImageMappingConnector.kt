package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.transactions.transaction

object ImageMappingTable : Table() {
  val key = varchar("key", 255).primaryKey()
  val s3Path = varchar("s3Path", 1024)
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
      .select { ImageMappingTable.key eq key }
      .map { it[ImageMappingTable.s3Path] }
      .singleOrNull()
  }
}
