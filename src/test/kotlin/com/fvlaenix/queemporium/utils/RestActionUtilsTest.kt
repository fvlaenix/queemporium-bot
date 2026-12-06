package com.fvlaenix.queemporium.utils

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.utils.concurrent.Task
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RestActionUtilsTest {
  private fun restAction(future: CompletableFuture<String>): RestAction<String> =
    mockk<RestAction<String>>().also { every { it.submit() } returns future }

  @Test
  fun `await returns the result of the request`() = runBlocking {
    assertEquals("done", restAction(CompletableFuture.completedFuture("done")).await())
  }

  @Test
  fun `await suspends until the request completes`() = runBlocking {
    val future = CompletableFuture<String>()
    val result = async { restAction(future).await() }
    yield()
    assertTrue(result.isActive)

    future.complete("late")

    assertEquals("late", result.await())
  }

  @Test
  fun `await rethrows the original failure`() {
    val failure = IllegalStateException("discord said no")
    val future = CompletableFuture<String>().also { it.completeExceptionally(failure) }

    val thrown = assertFailsWith<IllegalStateException> { runBlocking { restAction(future).await() } }

    assertFailure(failure, thrown)
  }

  @Test
  fun `await unwraps CompletionException`() {
    val failure = IllegalStateException("wrapped")
    val future = CompletableFuture<String>().also { it.completeExceptionally(CompletionException(failure)) }

    val thrown = assertFailsWith<IllegalStateException> { runBlocking { restAction(future).await() } }

    assertFailure(failure, thrown)
  }

  @Test
  fun `cancelling the coroutine cancels the request`() = runBlocking {
    val future = CompletableFuture<String>()
    val result = async { restAction(future).await() }
    yield()

    result.cancel()

    assertFailsWith<CancellationException> { result.await() }
    assertTrue(future.isCancelled, "the pending request has to be cancelled together with the coroutine")
  }

  @Test
  fun `task await returns result and rethrows failure`() = runBlocking {
    val ok = CompletableFuture.completedFuture("members")
    assertEquals("members", gatewayTask(ok).await())

    val failure = IllegalStateException("gateway down")
    val failed = CompletableFuture<String>().also { it.completeExceptionally(failure) }
    assertFailure(failure, assertFailsWith<IllegalStateException> { gatewayTask(failed).await() })
  }

  @Test
  fun `cancelling the coroutine cancels the gateway task`() = runBlocking {
    val future = CompletableFuture<String>()
    var cancelled = false
    val result = async { gatewayTask(future) { cancelled = true }.await() }
    yield()

    result.cancel()
    result.join()

    assertTrue(cancelled)
  }

  /** Coroutines may hand the exception back as a stack-trace-recovered copy, so compare type and message. */
  private fun assertFailure(expected: Throwable, actual: Throwable) {
    assertEquals(expected::class, actual::class)
    assertEquals(expected.message, actual.message)
    assertTrue(actual !is CompletionException, "CompletionException must be unwrapped")
  }

  private fun gatewayTask(future: CompletableFuture<String>, onCancel: () -> Unit = {}): Task<String> =
    net.dv8tion.jda.internal.utils.concurrent.task.GatewayTask(future, onCancel)
}
