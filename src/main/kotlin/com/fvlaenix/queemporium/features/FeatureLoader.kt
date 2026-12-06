package com.fvlaenix.queemporium.features

import com.fvlaenix.queemporium.configuration.BotConfiguration
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.configuration.DuplicateImageServiceConfig
import com.fvlaenix.queemporium.configuration.FeatureToggle
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.S3FileService
import com.fvlaenix.queemporium.service.SearchService
import com.fvlaenix.queemporium.utils.Logging
import org.jetbrains.exposed.sql.Database
import org.koin.core.Koin
import org.koin.core.context.loadKoinModules
import org.koin.core.module.Module

/**
 * Loads the Koin modules of the enabled features.
 *
 * The host must already provide the core services ([com.fvlaenix.queemporium.di.coreServiceModule]: coroutine
 * provider, answer service, clock). Before anything is loaded the loader checks `dependsOn` of every enabled feature
 * and fails with [FeatureDependencyException] when a required feature is not enabled, so a misconfigured bot stops at
 * start instead of failing on the first event. Features are loaded dependencies first.
 */
class FeatureLoader(
  private val koin: Koin,
  private val registry: FeatureRegistry = FeatureRegistry
) {
  private val log = Logging.getLogger(FeatureLoader::class.java)

  fun load(botConfiguration: BotConfiguration): LoadedFeatures {
    val enabled = LinkedHashMap<String, FeatureDefinitionWithToggle>()
    botConfiguration.features.forEach { (key, toggle) ->
      val definition = registry.definitions[key]
      if (definition == null) {
        log.warn("Unknown feature key: $key")
        return@forEach
      }
      if (!toggle.enabled) return@forEach
      enabled[key] = FeatureDefinitionWithToggle(definition, toggle)
    }

    val order = FeatureDependencies.resolveLoadOrder(enabled.mapValues { it.value.definition })
    logMissingOptionalDependencies(enabled)

    val modulesToLoad = LinkedHashSet<Module>()
    order.forEach { key ->
      val (definition, toggle) = enabled.getValue(key)
      definition.requiredSharedModules
        .filter { shouldLoadSharedModule(it) }
        .forEach {
          if (it === SharedModules.databaseModule && koin.getOrNull<DatabaseConfiguration>() == null) {
            modulesToLoad.add(SharedModules.databaseConfigModule)
          }
          modulesToLoad.add(it)
        }
      modulesToLoad.addAll(definition.modules(toggle))
    }

    if (modulesToLoad.isNotEmpty()) {
      log.info("Loading modules for features: $order")
      loadKoinModules(modulesToLoad.toList())
    } else {
      log.info("No feature modules to load")
    }
    return LoadedFeatures(order)
  }

  private fun logMissingOptionalDependencies(enabled: Map<String, FeatureDefinitionWithToggle>) {
    enabled.forEach { (key, value) ->
      value.definition.optionalDependsOn
        .filter { it !in enabled }
        .forEach {
          log.info("Feature '$key' works without optional feature '$it': it is not enabled, so that part is off")
        }
    }
  }

  private fun shouldLoadSharedModule(module: Module): Boolean =
    when (module) {
      SharedModules.databaseModule -> koin.getOrNull<Database>() == null
      SharedModules.duplicateImageModule -> koin.getOrNull<DuplicateImageService>() == null &&
          koin.getOrNull<DuplicateImageServiceConfig>() == null

      SharedModules.searchModule -> koin.getOrNull<SearchService>() == null
      SharedModules.s3Module -> koin.getOrNull<S3FileService>() == null
      else -> true
    }

  private data class FeatureDefinitionWithToggle(
    val definition: FeatureDefinition,
    val toggle: FeatureToggle
  )
}

/** Keys of the features that were loaded, dependencies before the features that need them. */
data class LoadedFeatures(val keys: List<String>)

/** The enabled features cannot be started together; [message] says which feature needs which. */
class FeatureDependencyException(message: String) : IllegalStateException(message)

internal object FeatureDependencies {
  /**
   * Checks that every dependency of the [enabled] features is enabled too and returns their keys with dependencies
   * first. Among independent features the order of [enabled] (the config order) is kept.
   *
   * @throws FeatureDependencyException when a dependency is not enabled or the dependencies form a cycle
   */
  fun resolveLoadOrder(enabled: Map<String, FeatureDefinition>): List<String> {
    val problems = enabled.values.flatMap { definition ->
      definition.dependsOn
        .filter { it !in enabled }
        .map {
          "feature '${definition.key}' requires feature '$it', which is not enabled " +
            "(enable '$it' in the features config)"
        }
    }
    if (problems.isNotEmpty()) {
      throw FeatureDependencyException("Cannot start the bot: " + problems.joinToString("; "))
    }

    val result = ArrayList<String>(enabled.size)
    val done = HashSet<String>()
    val inProgress = LinkedHashSet<String>()

    fun visit(key: String) {
      if (key in done) return
      if (!inProgress.add(key)) {
        val cycle = inProgress.dropWhile { it != key } + key
        throw FeatureDependencyException(
          "Cannot start the bot: features depend on each other in a cycle: ${cycle.joinToString(" -> ")}"
        )
      }
      enabled.getValue(key).dependsOn.forEach(::visit)
      inProgress.remove(key)
      done.add(key)
      result.add(key)
    }
    enabled.keys.forEach(::visit)
    return result
  }
}
