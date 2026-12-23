package com.saveslot.app.core.coroutines

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * `runCatching` for suspending code.
 *
 * The standard `runCatching` also catches `CancellationException`, so a cancelled coroutine keeps
 * running past the point where it should have stopped: a cancelled discovery load would go on to
 * overwrite the state of the load that replaced it, and a screen that had been left would still
 * publish results.
 *
 * This variant turns failures into [Result] like `runCatching`, but rethrows when the *calling*
 * coroutine has been cancelled. A `TimeoutCancellationException` from a `withTimeout` inside
 * [block] is still an ordinary failure, because the caller itself is still active.
 */
suspend inline fun <T> suspendRunCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (error: Throwable) {
        currentCoroutineContext().ensureActive()
        Result.failure(error)
    }
