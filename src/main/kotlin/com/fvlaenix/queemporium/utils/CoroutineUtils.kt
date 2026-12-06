package com.fvlaenix.queemporium.utils

import com.fvlaenix.queemporium.database.MessageProblem
import com.fvlaenix.queemporium.exception.EXCEPTION_HANDLER
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.CoroutineContext

object CoroutineUtils {
  class CurrentMessageMessageProblemHandler(val messageProblems: MutableList<MessageProblem> = mutableListOf()) :
    CoroutineContext.Element {
    override val key = CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY
  }

  val CURRENT_MESSAGE_EXCEPTION_CONTEXT_KEY = object : CoroutineContext.Key<CurrentMessageMessageProblemHandler> {}

  suspend fun <INPUT, OUTPUT> CoroutineScope.channelTransform(
    inputChannel: Channel<INPUT>,
    threshold: Int,
    convert: suspend (INPUT) -> OUTPUT?
  ): Channel<OUTPUT> {
    val jobs = mutableListOf<Job>()
    val semaphore = Semaphore(threshold)
    val outputChannel = Channel<OUTPUT>(Channel.UNLIMITED)

    launch(EXCEPTION_HANDLER) {
      for (element in inputChannel) {
        semaphore.withPermit {
          val result = convert(element) ?: return@withPermit
          outputChannel.send(result)
        }
      }
      launch(EXCEPTION_HANDLER) {
        jobs.joinAll()
        outputChannel.close()
      }
    }
    return outputChannel
  }

  suspend fun <INPUT, OUTPUT> CoroutineScope.channelTransform(
    input: Collection<INPUT>,
    threshold: Int,
    convert: suspend (INPUT) -> OUTPUT?
  ): Channel<OUTPUT> {
    val inputChannel = Channel<INPUT>(Channel.UNLIMITED)
    for (element in input) {
      inputChannel.send(element)
    }
    inputChannel.close()
    return channelTransform(inputChannel, threshold, convert)
  }
}
