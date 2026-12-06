package com.fvlaenix.queemporium.configuration.commands

import com.fvlaenix.queemporium.utils.Logging
import kotlinx.serialization.json.JsonObject

/**
 * Parameters that features no longer read. They may still be present in a deployed YAML (e.g. in a Kubernetes
 * Secret): such keys never break the startup, they are only reported once while the feature config is built.
 */
object DeprecatedParams {
  /** Thresholds of the removed `runOverOld` scan, see [OnlineEmojiesStoreCommandConfig] and [LongTermEmojiesStoreCommandConfig]. */
  val EMOJI_SCAN_THRESHOLDS = listOf("guildThreshold", "channelThreshold", "messageThreshold")

  private val LOG = Logging.getLogger(DeprecatedParams::class.java)

  /** Logs a warning for each of [deprecated] keys present in [params]. Only key names are logged, never values. */
  fun warnIfPresent(feature: String, params: JsonObject, deprecated: Collection<String>) {
    deprecated.filter { it in params }.forEach { key ->
      LOG.warn("Parameter '$key' of feature '$feature' is deprecated and ignored: remove it from the bot YAML")
    }
  }
}
