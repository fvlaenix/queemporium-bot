package com.fvlaenix.queemporium.features

import com.fvlaenix.queemporium.configuration.FeatureToggle
import org.koin.core.module.Module

/**
 * Describes one feature of the bot.
 *
 * @property dependsOn keys of features that must be enabled too: this feature takes their services from Koin.
 * [FeatureLoader] refuses to start when one of them is missing ("feature X requires Y").
 * @property optionalDependsOn keys of features this one can work without, but with reduced behaviour. The loader only
 * logs when they are absent; the feature itself must look the services up with `getOrNull()`.
 */
data class FeatureDefinition(
  val key: String,
  val requiredSharedModules: List<Module> = emptyList(),
  val dependsOn: List<String> = emptyList(),
  val optionalDependsOn: List<String> = emptyList(),
  val modules: FeatureModuleBuilder
)

typealias FeatureModuleBuilder = (FeatureToggle) -> List<Module>
