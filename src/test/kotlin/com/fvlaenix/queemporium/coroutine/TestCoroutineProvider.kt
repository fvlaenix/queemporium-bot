package com.fvlaenix.queemporium.coroutine

import com.fvlaenix.queemporium.testing.time.VirtualClock
import kotlinx.coroutines.*
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.time.Duration

private data class PendingDelay(
  val targetTime: Instant,
  val continuation: CancellableContinuation<Unit>
) : Comparable<PendingDelay> {
  override fun compareTo(other: PendingDelay): Int {
    return targetTime.compareTo(other.targetTime)
  }
}

/**
 * Fixed thread pool that counts the tasks handed to it: how many were ever submitted and how many are not finished yet.
 * Every coroutine dispatched to [TestCoroutineProvider.botPool] (a start or a resume) is one such task, including
 * coroutines outside `mainScope`, such as the `MessageEventStream` collectors of the features.
 */
private class CountingThreadPool(threads: Int, name: String) : ThreadPoolExecutor(
  threads,
  threads,
  0L,
  TimeUnit.MILLISECONDS,
  LinkedBlockingQueue(),
  { runnable -> Thread(runnable, "$name-${threadNumber.incrementAndGet()}").apply { isDaemon = true } }
) {
  private val unfinished = AtomicInteger(0)
  private val submitted = AtomicLong(0)

  val unfinishedTasks: Int get() = unfinished.get()
  val submittedTasks: Long get() = submitted.get()

  override fun execute(command: Runnable) {
    // `unfinished` goes up before `submitted`, see [TestCoroutineProvider.awaitRegularJobs].
    unfinished.incrementAndGet()
    submitted.incrementAndGet()
    try {
      super.execute {
        try {
          command.run()
        } finally {
          unfinished.decrementAndGet()
        }
      }
    } catch (e: RejectedExecutionException) {
      unfinished.decrementAndGet()
      throw e
    }
  }

  private companion object {
    val threadNumber = AtomicInteger(0)
  }
}

class TestCoroutineProvider(
  private val virtualClock: VirtualClock? = null
) : BotCoroutineProvider {
  private val firstIterationCompletions = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
  private val loopIterationCounts = ConcurrentHashMap<String, AtomicInteger>()
  private val pendingDelays = PriorityBlockingQueue<PendingDelay>()

  private val botPoolExecutor = CountingThreadPool(2, "TestBotPool")

  override val botPool: ExecutorCoroutineDispatcher = botPoolExecutor.asCoroutineDispatcher()

  /**
   * Database queries are real blocking JDBC and do not depend on the virtual clock, so a bounded slice of the IO threads
   * is enough here (it owns nothing to close).
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  override val dbPool: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)

  override val mainScope = CoroutineScope(Dispatchers.Default + CoroutineExceptionHandler { _, ex ->
    if (ex !is CancellationException || ex.message?.contains("after first iteration") == true) {
      println("Error in test coroutine: ${ex.message}")
      ex.printStackTrace()
    }
  })

  init {
    virtualClock?.addListener { oldTime, newTime ->
      processDelaysUntil(newTime)
    }
  }

  override suspend fun safeDelay(duration: Duration) {
    if (virtualClock != null) {
      delayWithVirtualClock(duration)
    } else {
      delayWithInfiniteLoopHandling(duration)
    }
  }

  private suspend fun delayWithVirtualClock(duration: Duration) {
    val targetTime = virtualClock!!.getCurrentTime().plusMillis(duration.inWholeMilliseconds)

    suspendCancellableCoroutine { continuation ->
      val pendingDelay = PendingDelay(targetTime, continuation)
      continuation.invokeOnCancellation {
        pendingDelays.removeIf { it.continuation == continuation }
      }
      pendingDelays.add(pendingDelay)
    }
  }

  private suspend fun delayWithInfiniteLoopHandling(duration: Duration) {
    val coroutineName = coroutineContext[CoroutineName]?.name ?: "unknown"

    if (duration.inWholeHours >= 1) {
      val count = loopIterationCounts.computeIfAbsent(coroutineName) { AtomicInteger(0) }.incrementAndGet()

      if (count == 1) {
        firstIterationCompletions.computeIfAbsent(coroutineName) { CompletableDeferred() }.complete(Unit)
        delay(10)
      } else {
        throw CancellationException("Test environment: stopping infinite loop after first iteration")
      }
    } else {
      delay(duration.inWholeMilliseconds)
    }
  }

  private fun processDelaysUntil(newTime: Instant) {
    val delaysToResume = mutableListOf<PendingDelay>()

    while (true) {
      val nextDelay = pendingDelays.peek()
      if (nextDelay == null || nextDelay.targetTime.isAfter(newTime)) {
        break
      }
      pendingDelays.poll()
      delaysToResume.add(nextDelay)
    }

    delaysToResume.forEach { delay ->
      if (delay.continuation.isActive) {
        delay.continuation.resume(Unit)
      }
    }
  }

  override fun close() {
    mainScope.cancel()
    botPool.close()
  }

  suspend fun awaitFirstIterations() {
    firstIterationCompletions.values.forEach { it.await() }
  }

  suspend fun awaitRegularJobs() {
    var consecutiveQuiescentChecks = 0
    val requiredQuiescentChecks = 3

    while (true) {
      // A job of mainScope can finish after it handed work to a coroutine outside mainScope: an event emitted into
      // MessageEventStream is handled by a feature collector that runs in its own scope and only then launches the
      // handler into mainScope. That collector is dispatched to botPool, so mainScope counts as idle only if botPool
      // had no unfinished task before the jobs were checked and got no new task while they were checked.
      val submittedBefore = botPoolExecutor.submittedTasks
      val botPoolWasIdle = botPoolExecutor.unfinishedTasks == 0
      val children = mainScope.coroutineContext.job.children.toList()
      val activeChildren = children.filter { it.isActive }
      val botPoolIdle = botPoolWasIdle && botPoolExecutor.submittedTasks == submittedBefore

      if (activeChildren.isEmpty() && botPoolIdle) {
        break
      }

      // Only timer jobs are quiescent. Counting delays can mistake a command that is
      // still running for a timer job when another timer is being cancelled.
      val waitingJobs = pendingDelays.mapNotNull { it.continuation.context[Job] }.toSet()
      if (botPoolIdle && activeChildren.all { it in waitingJobs }) {
        consecutiveQuiescentChecks++
        if (consecutiveQuiescentChecks >= requiredQuiescentChecks) {
          break
        }
      } else {
        consecutiveQuiescentChecks = 0
      }

      // Wait a bit and check again. We can't join() because it blocks until completion.
      delay(10)
    }
  }

  fun getPendingDelaysCount(): Int = pendingDelays.size

  fun getNextDelayTime(): Instant? = pendingDelays.peek()?.targetTime
}
