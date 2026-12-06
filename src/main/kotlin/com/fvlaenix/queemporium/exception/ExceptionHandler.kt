package com.fvlaenix.queemporium.exception

import com.fvlaenix.queemporium.utils.Logging
import kotlinx.coroutines.CoroutineExceptionHandler

class ExceptionHandler

private val LOG = Logging.getLogger(ExceptionHandler::class.java)

val EXCEPTION_HANDLER = CoroutineExceptionHandler { _, exception ->
  LOG.error("Exception while coroutine run", exception)
}