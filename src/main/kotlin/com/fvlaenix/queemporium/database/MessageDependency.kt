package com.fvlaenix.queemporium.database

import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction

data class MessageDependency(
  val targetMessage: String,
  val dependentMessage: String,
)

object MessageDependencyTable : Table() {
  val targetMessage = varchar("targetMessage", 300)
  val dependentMessage = varchar("dependentMessage", 300)

  init {
    index(false, targetMessage)
  }
}

class MessageDependencyConnector(
  database: Database,
  dispatcher: CoroutineDispatcher
) : ExposedConnector(database, dispatcher) {
  init {
    transaction(database) {
      SchemaUtils.create(MessageDependencyTable)
    }
  }

  suspend fun addDependency(messageDependency: MessageDependency) = tx {
    MessageDependencyTable.insert {
      it[targetMessage] = messageDependency.targetMessage
      it[dependentMessage] = messageDependency.dependentMessage
    }
  }

  suspend fun getDependencies(targetMessage: String): List<String> = tx {
    MessageDependencyTable.selectAll().where { MessageDependencyTable.targetMessage eq targetMessage }
      .map { it[MessageDependencyTable.dependentMessage] }
  }

  suspend fun removeMessage(messageId: String) = tx {
    MessageDependencyTable.deleteWhere {
      (MessageDependencyTable.targetMessage eq messageId) or
          (MessageDependencyTable.dependentMessage eq messageId)
    }
  }
}