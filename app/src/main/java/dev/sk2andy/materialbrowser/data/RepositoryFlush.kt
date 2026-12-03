package dev.sk2andy.materialbrowser.data

import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

internal const val DEFAULT_FLUSH_TIMEOUT_MILLIS = 15_000L

internal fun Executor.awaitIdle(timeoutMillis: Long = DEFAULT_FLUSH_TIMEOUT_MILLIS): Boolean =
    runCatching {
        if (this is ExecutorService && isShutdown) return false
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        if (this is BrowserDispatchers.ScopedExecutor) {
            executeOrCancel(
                task = Runnable {
                    completed.set(true)
                    latch.countDown()
                },
                onCancelled = { latch.countDown() },
            )
        } else {
            execute {
                completed.set(true)
                latch.countDown()
            }
        }
        latch.await(timeoutMillis, TimeUnit.MILLISECONDS) && completed.get()
    }.getOrDefault(false)

internal fun <T> Executor.executeBlocking(block: () -> T): T =
    executeBlocking(DEFAULT_FLUSH_TIMEOUT_MILLIS, block)

internal fun <T> Executor.executeBlocking(timeoutMillis: Long, block: () -> T): T {
    val result = arrayOfNulls<Any?>(1)
    val failure = arrayOfNulls<Throwable>(1)
    val latch = CountDownLatch(1)
    val work = Runnable {
        try {
            result[0] = block()
        } catch (error: Throwable) {
            failure[0] = error
        } finally {
            latch.countDown()
        }
    }
    if (this is BrowserDispatchers.ScopedExecutor) {
        executeOrCancel(
            task = work,
            onCancelled = {
                failure[0] = CancellationException("Executor scope cancelled before task started")
                latch.countDown()
            },
        )
    } else {
        execute(work)
    }
    if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
        throw TimeoutException("Timed out waiting for executor after ${timeoutMillis}ms")
    }
    failure[0]?.let { throw it }
    @Suppress("UNCHECKED_CAST")
    return result[0] as T
}
