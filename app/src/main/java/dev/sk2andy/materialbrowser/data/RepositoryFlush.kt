package dev.sk2andy.materialbrowser.data

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

internal fun Executor.awaitIdle(): Boolean = runCatching {
    if (this is ExecutorService && isShutdown) return false
    val latch = CountDownLatch(1)
    execute { latch.countDown() }
    latch.await()
    true
}.getOrDefault(false)

internal fun <T> Executor.executeBlocking(block: () -> T): T {
    val result = arrayOfNulls<Any?>(1)
    val failure = arrayOfNulls<Throwable>(1)
    val latch = CountDownLatch(1)
    execute {
        try {
            result[0] = block()
        } catch (error: Throwable) {
            failure[0] = error
        } finally {
            latch.countDown()
        }
    }
    latch.await()
    failure[0]?.let { throw it }
    @Suppress("UNCHECKED_CAST")
    return result[0] as T
}
