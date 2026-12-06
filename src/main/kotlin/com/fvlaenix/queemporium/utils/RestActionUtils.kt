package com.fvlaenix.queemporium.utils

import kotlinx.coroutines.suspendCancellableCoroutine
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.utils.concurrent.Task
import java.util.concurrent.CompletionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Suspends until the request completes, without parking a thread of the coroutine pool (unlike [RestAction.complete]).
 * Failures are rethrown as the original exception (e.g. `ErrorResponseException`), the same as `complete()` does, and
 * cancelling the coroutine cancels the request.
 */
suspend fun <T> RestAction<T>.await(): T = suspendCancellableCoroutine { continuation ->
  val future = submit()
  continuation.invokeOnCancellation { future.cancel(false) }
  future.whenComplete { value, error ->
    if (error != null) {
      continuation.resumeWithException(if (error is CompletionException) error.cause ?: error else error)
    } else {
      @Suppress("UNCHECKED_CAST")
      continuation.resume(value as T)
    }
  }
}

/**
 * Suspends until the gateway [Task] (for example `Guild.loadMembers()`) finishes, instead of reacting in a callback that
 * runs on a JDA thread. Cancelling the coroutine cancels the task.
 */
suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
  continuation.invokeOnCancellation { cancel() }
  onSuccess { value -> continuation.resume(value) }
  onError { error -> continuation.resumeWithException(error) }
}
