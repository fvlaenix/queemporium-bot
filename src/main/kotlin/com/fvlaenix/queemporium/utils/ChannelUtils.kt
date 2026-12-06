package com.fvlaenix.queemporium.utils

import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.random.Random

private val LOG = Logging.getLogger(ChannelUtils::class.java)

object ChannelUtils {
  const val STANDARD_IMAGE_CHANNEL_SIZE = 50 * 1024 * 1024 // 50 mb

  /**
   * Backoff schedule used by [retryOnUnavailable]: the delay before retry N is
   * `min(initialBackoffMs * 2^(N-1), maxBackoffMs)`, randomized by ±[JITTER_FRACTION].
   */
  data class RetryPolicy(
    val maxAttempts: Int,
    val initialBackoffMs: Long,
    val maxBackoffMs: Long
  ) {
    init {
      require(maxAttempts >= 1) { "maxAttempts must be >= 1, got $maxAttempts" }
      require(initialBackoffMs >= 0) { "initialBackoffMs must be >= 0, got $initialBackoffMs" }
      require(maxBackoffMs >= initialBackoffMs) { "maxBackoffMs must be >= initialBackoffMs" }
    }

    internal fun backoffBeforeRetry(retryNumber: Int): Long {
      val exponent = (retryNumber - 1).coerceIn(0, 30)
      val base = minOf(initialBackoffMs.coerceAtMost(maxBackoffMs) shl exponent, maxBackoffMs)
        .coerceAtLeast(0)
      if (base == 0L) return 0L
      val jitter = (base * JITTER_FRACTION).toLong()
      return if (jitter == 0L) base else base + Random.nextLong(-jitter, jitter + 1)
    }
  }

  private const val JITTER_FRACTION = 0.2

  fun isUnavailable(e: Throwable): Boolean = when (e) {
    is StatusException -> e.status.code == Status.Code.UNAVAILABLE
    is StatusRuntimeException -> e.status.code == Status.Code.UNAVAILABLE
    else -> false
  }

  /**
   * Runs [block], retrying with exponential backoff while it fails with gRPC `UNAVAILABLE`.
   * Other failures (including `DEADLINE_EXCEEDED`) are not retried, since the request may have been processed.
   * The wait between attempts is non-blocking. The last failure is rethrown once attempts are exhausted.
   */
  suspend fun <T> retryOnUnavailable(
    policy: RetryPolicy,
    description: String,
    block: suspend () -> T
  ): T {
    var attempt = 1
    while (true) {
      try {
        return block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (!isUnavailable(e) || attempt >= policy.maxAttempts) throw e
        val backoff = policy.backoffBeforeRetry(attempt)
        LOG.warn("$description: service unavailable (attempt $attempt of ${policy.maxAttempts}), retrying in $backoff ms")
        delay(backoff)
        attempt++
      }
    }
  }
}
