package com.fvlaenix.queemporium.configuration.commands

import com.fvlaenix.queemporium.features.FeatureKeys
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

class LongTermEmojiesStoreCommandConfig(
  val distanceInDays: Int,
  val emojisThreshold: Int,
  val isShuffle: Boolean,
  /** Pause before a failed scan is repeated. */
  val retryDelaySeconds: Int = 300
) {
  init {
    require(distanceInDays > 0) { "distanceInDays must be positive" }
    require(emojisThreshold > 0) { "emojisThreshold must be positive" }
    require(retryDelaySeconds > 0) { "retryDelaySeconds must be positive" }
  }

  companion object {
    fun fromParams(params: JsonObject): LongTermEmojiesStoreCommandConfig {
      DeprecatedParams.warnIfPresent(FeatureKeys.LONG_TERM_EMOJI, params, DeprecatedParams.EMOJI_SCAN_THRESHOLDS)
      return LongTermEmojiesStoreCommandConfig(
        distanceInDays = params["distanceInDays"]?.jsonPrimitive?.intOrNull ?: 7,
        emojisThreshold = params["emojisThreshold"]?.jsonPrimitive?.intOrNull ?: 16,
        isShuffle = params["isShuffle"]?.jsonPrimitive?.booleanOrNull ?: true,
        retryDelaySeconds = params["retryDelaySeconds"]?.jsonPrimitive?.intOrNull ?: 300
      )
    }
  }
}
