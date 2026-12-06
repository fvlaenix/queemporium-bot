package com.fvlaenix.queemporium.features

import com.fvlaenix.queemporium.commands.*
import com.fvlaenix.queemporium.commands.advent.AdventCommand
import com.fvlaenix.queemporium.commands.duplicate.OnlinePictureCompare
import com.fvlaenix.queemporium.commands.duplicate.RevengePicturesCommand
import com.fvlaenix.queemporium.commands.duplicate.UploadPicturesCommand
import com.fvlaenix.queemporium.commands.emoji.LongTermEmojiesStoreCommand
import com.fvlaenix.queemporium.commands.emoji.OnlineEmojiesStoreCommand
import com.fvlaenix.queemporium.commands.halloffame.HallOfFameCommand
import com.fvlaenix.queemporium.commands.halloffame.HallOfFameOldestCommand
import com.fvlaenix.queemporium.commands.halloffame.HallOfFameService
import com.fvlaenix.queemporium.commands.halloffame.SetHallOfFameCommand
import com.fvlaenix.queemporium.configuration.commands.LongTermEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.configuration.commands.OnlineEmojiesStoreCommandConfig
import com.fvlaenix.queemporium.service.MessageEventStream
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.koin.core.module.Module
import org.koin.core.scope.Scope
import org.koin.dsl.bind
import org.koin.dsl.module

object FeatureKeys {
  const val DEBUG = "debug"
  const val PING = "ping"
  const val PERMISSIONS_INFO = "permissions-info"
  const val LOGGER = "logger-message"
  const val SEARCH = "search"
  const val PIXIV_DETECTOR = "pixiv-compressed-detector"
  const val AUTHOR_COLLECT = "author-collect"
  const val AUTHOR_MAPPING = "author-mapping"
  const val EXCLUDE_CHANNEL = "exclude-channel"
  const val MESSAGES_STORE = "messages-store"
  const val DEPENDENT_DELETER = "dependent-deleter"
  const val SET_DUPLICATE_CHANNEL = "set-duplicate-channel"
  const val UPLOAD_PICTURES = "upload-pictures"
  const val REVENGE_PICTURES = "revenge-pictures"
  const val ONLINE_COMPARE = "online-picture-compare"
  const val HALL_OF_FAME = "hall-of-fame"
  const val SET_HALL_OF_FAME = "set-hall-of-fame"
  const val HALL_OF_FAME_OLDEST = "hall-of-fame-oldest"
  const val ADVENT = "advent"
  const val ONLINE_EMOJI = "online-emoji-store"
  const val LONG_TERM_EMOJI = "long-term-emoji-store"
  const val SEND_IMAGE = "send-image"
}

/** A module with one singleton [T] that is also registered as a [ListenerAdapter], so the bot picks it up. */
private inline fun <reified T : ListenerAdapter> listenerModule(noinline create: Scope.() -> T): Module = module {
  single<T> { create() } bind ListenerAdapter::class
}

private val DATABASE = listOf(SharedModules.databaseModule)
private val DATABASE_AND_DUPLICATE_IMAGES = listOf(SharedModules.databaseModule, SharedModules.duplicateImageModule)

/**
 * All features of the bot. Core services (coroutine provider, answer service, clock) are provided by the host, so
 * features list only the shared modules they add on top.
 *
 * Features whose commands read another feature's services must list that feature in `dependsOn`: the loader then
 * fails at start with "feature X requires Y" instead of Koin failing on the first use. Dependent commands take the
 * needed service (e.g. [MessageEventStream], [HallOfFameService]) from Koin, never another command.
 */
object FeatureRegistry {
  val definitions: Map<String, FeatureDefinition> = listOf(
    FeatureDefinition(key = FeatureKeys.DEBUG) { _ ->
      listOf(listenerModule { DebugCommand(get()) })
    },
    FeatureDefinition(key = FeatureKeys.PING) { _ ->
      listOf(listenerModule { PingCommand(get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.PERMISSIONS_INFO) { _ ->
      listOf(listenerModule { PermissionsInfoCommand(get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.LOGGER) { _ ->
      listOf(listenerModule { LoggerMessageCommand(get()) })
    },
    FeatureDefinition(
      key = FeatureKeys.SEARCH,
      requiredSharedModules = listOf(SharedModules.searchModule)
    ) { _ ->
      listOf(listenerModule { SearchCommand(get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.PIXIV_DETECTOR, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { PixivCompressedDetectorCommand(get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.AUTHOR_COLLECT, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { AuthorCollectCommand(get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.AUTHOR_MAPPING, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { AuthorMappingCommand(get(), get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.EXCLUDE_CHANNEL, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { ExcludeChannelCommand(get(), get(), get()) })
    },
    // Persists messages and publishes them through MessageEventStream for the features that depend on it.
    FeatureDefinition(key = FeatureKeys.MESSAGES_STORE, requiredSharedModules = DATABASE) { _ ->
      listOf(
        module { single { MessageEventStream() } },
        listenerModule { MessagesStoreCommand(get(), get(), get()) }
      )
    },
    FeatureDefinition(
      key = FeatureKeys.DEPENDENT_DELETER,
      requiredSharedModules = DATABASE,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE)
    ) { _ ->
      listOf(listenerModule { DependentDeleterCommand(get(), get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.SET_DUPLICATE_CHANNEL, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { SetDuplicateChannelCommand(get(), get(), get()) })
    },
    FeatureDefinition(
      key = FeatureKeys.UPLOAD_PICTURES,
      requiredSharedModules = DATABASE_AND_DUPLICATE_IMAGES,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE)
    ) { _ ->
      listOf(listenerModule { UploadPicturesCommand(get(), get(), get(), get(), get(), get(), get(), get()) })
    },
    FeatureDefinition(
      key = FeatureKeys.REVENGE_PICTURES,
      requiredSharedModules = DATABASE_AND_DUPLICATE_IMAGES,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE)
    ) { _ ->
      listOf(listenerModule { RevengePicturesCommand(get(), get(), get(), get(), get(), get(), get(), get()) })
    },
    FeatureDefinition(
      key = FeatureKeys.ONLINE_COMPARE,
      requiredSharedModules = DATABASE_AND_DUPLICATE_IMAGES,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE)
    ) { _ ->
      listOf(listenerModule { OnlinePictureCompare(get(), get(), get(), get(), get(), get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.HALL_OF_FAME, requiredSharedModules = DATABASE) { toggle ->
      val debug = toggle.params["debug"]?.jsonPrimitive?.booleanOrNull ?: false
      listOf(
        module {
          single { HallOfFameService(get(), get(), get(), get(), get(), get(), get(), get(), debug) }
        },
        listenerModule { HallOfFameCommand(get(), get(), debug) }
      )
    },
    FeatureDefinition(key = FeatureKeys.SET_HALL_OF_FAME, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { SetHallOfFameCommand(get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.HALL_OF_FAME_OLDEST, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { HallOfFameOldestCommand(get(), get(), get(), get(), get(), get()) })
    },
    FeatureDefinition(key = FeatureKeys.ADVENT, requiredSharedModules = DATABASE) { _ ->
      listOf(listenerModule { AdventCommand(get(), get(), get(), get(), get(), get()) })
    },
    FeatureDefinition(
      key = FeatureKeys.ONLINE_EMOJI,
      requiredSharedModules = DATABASE,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE),
      // Without hall-of-fame, reactions are still stored but do not trigger Hall of Fame posting
      optionalDependsOn = listOf(FeatureKeys.HALL_OF_FAME)
    ) { toggle ->
      val config = OnlineEmojiesStoreCommandConfig.fromParams(toggle.params)
      listOf(
        module { single { config } },
        listenerModule {
          OnlineEmojiesStoreCommand(get(), get(), get(), get(), get(), get(), get(), getOrNull<HallOfFameService>())
        }
      )
    },
    FeatureDefinition(
      key = FeatureKeys.LONG_TERM_EMOJI,
      requiredSharedModules = DATABASE,
      dependsOn = listOf(FeatureKeys.MESSAGES_STORE)
    ) { toggle ->
      val config = LongTermEmojiesStoreCommandConfig.fromParams(toggle.params)
      listOf(
        module { single { config } },
        listenerModule { LongTermEmojiesStoreCommand(get(), get(), get(), get(), get(), get(), get()) }
      )
    },
    FeatureDefinition(
      key = FeatureKeys.SEND_IMAGE,
      requiredSharedModules = listOf(SharedModules.databaseModule, SharedModules.s3Module)
    ) { _ ->
      listOf(listenerModule { SendImageCommand(get(), get(), get(), get()) })
    }
  ).associateBy { it.key }
}
