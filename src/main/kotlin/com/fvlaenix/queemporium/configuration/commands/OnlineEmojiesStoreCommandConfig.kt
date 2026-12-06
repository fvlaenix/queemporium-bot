package com.fvlaenix.queemporium.configuration.commands

import com.fvlaenix.queemporium.features.FeatureKeys
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

class OnlineEmojiesStoreCommandConfig(
  val distanceInDays: Int,
  val emojisThreshold: Int
) {
  init {
    require(distanceInDays > 0) { "distanceInDays must be positive" }
    require(emojisThreshold > 0) { "emojisThreshold must be positive" }
  }

  companion object {
    fun fromParams(params: JsonObject): OnlineEmojiesStoreCommandConfig {
      DeprecatedParams.warnIfPresent(FeatureKeys.ONLINE_EMOJI, params, DeprecatedParams.EMOJI_SCAN_THRESHOLDS)
      return OnlineEmojiesStoreCommandConfig(
        distanceInDays = params["distanceInDays"]?.jsonPrimitive?.intOrNull ?: 7,
        emojisThreshold = params["emojisThreshold"]?.jsonPrimitive?.intOrNull ?: 16
      )
    }
  }
}
