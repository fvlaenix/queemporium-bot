package com.fvlaenix.queemporium.features

import com.fvlaenix.queemporium.commands.emoji.EmojiMessageLocks
import com.fvlaenix.queemporium.commands.SearchConfiguration
import com.fvlaenix.queemporium.commands.advent.AdventDataConnector
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.configuration.S3Configuration
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.database.*
import com.fvlaenix.queemporium.di.duplicateImageServiceModule
import com.fvlaenix.queemporium.service.S3FileService
import com.fvlaenix.queemporium.service.S3FileServiceImpl
import com.fvlaenix.queemporium.service.SearchService
import com.fvlaenix.queemporium.service.SearchServiceImpl
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import org.koin.dsl.module
import org.koin.dsl.onClose
import javax.sql.DataSource

/**
 * Modules shared by several features. Core services (coroutine provider, answer service, clock) are not here: the host
 * loads `coreServiceModule` before the features.
 */
object SharedModules {
  /**
   * Loads [DatabaseConfiguration] from the application config. Kept apart from [databaseModule] so that tests (or any
   * other caller) can provide their own configuration and still get the pooled [Database] and connectors.
   */
  val databaseConfigModule = module {
    single { DatabaseConfiguration.load(get()) }
  }

  /**
   * The only place where a [Database] is created: one HikariCP pool and one Exposed [Database] for the whole bot,
   * plus one singleton per connector. The schema is migrated with Flyway ([DatabaseMigrations]) before the [Database]
   * exists, so no connector is ever built on an outdated schema.
   * Requires a [DatabaseConfiguration] in Koin (see [databaseConfigModule]).
   */
  val databaseModule = module {
    single<HikariDataSource> { get<DatabaseConfiguration>().createDataSource() } onClose { it?.close() }
    single<Database> {
      val dataSource = get<HikariDataSource>()
      DatabaseMigrations.migrate(dataSource)
      dataSource.toDatabase()
    }

    single { AuthorDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { CorrectAuthorMappingConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { EmojiDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { GuildInfoConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { HallOfFameConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { ImageMappingConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { MessageDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { MessageDependencyConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { MessageDuplicateDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { MessageEmojiDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { AdventDataConnector(get(), get<BotCoroutineProvider>().dbPool) }
    single { EmojiMessageLocks() }
  }

  val duplicateImageModule = duplicateImageServiceModule

  val searchModule = module {
    single {
      SearchConfiguration.load(get())
        ?: throw IllegalStateException("Search configuration is required for search feature")
    }
    single<SearchService> { SearchServiceImpl(get()) }
  }

  val s3Module = module {
    single { S3Configuration.load(get()) }
    single<S3FileService> { S3FileServiceImpl(get()) }
  }
}

private fun DataSource.toDatabase(): Database = Database.connect(this).apply {
  if (!transaction(this) {
      try {
        !connection.isClosed
      } catch (e: Exception) {
        throw Exception("Test connection failed", e)
      }
    })
    throw Exception("Test connection failed: closed")
}
