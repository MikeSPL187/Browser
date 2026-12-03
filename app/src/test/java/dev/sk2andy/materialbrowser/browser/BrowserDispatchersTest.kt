/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.data.awaitIdle
import dev.sk2andy.materialbrowser.data.executeBlocking
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class BrowserDispatchersTest {
    @After
    fun tearDown() {
        BrowserDispatchers.resetForTesting()
    }

    @Test
    fun `singleLane preserves strict FIFO ordering and never runs concurrently`() {
        val executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
        val count = 100
        val done = CountDownLatch(count)
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        for (index in 0 until count) {
            executor.execute {
                val active = inFlight.incrementAndGet()
                maxInFlight.updateAndGet { prev -> maxOf(prev, active) }
                try {
                    order.add(index)
                } finally {
                    inFlight.decrementAndGet()
                    done.countDown()
                }
            }
        }

        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals((0 until count).toList(), order)
        assertEquals(1, maxInFlight.get())
    }

    @Test
    fun `limited rejects non-positive parallelism`() {
        val invalid = runCatching { BrowserDispatchers.limited(0) }
        assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)

        val negative = runCatching { BrowserDispatchers.limited(-2) }
        assertTrue(negative.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `asExecutor dispatches onto provided custom dispatcher`() {
        val threadPool = Executors.newSingleThreadExecutor { task ->
            Thread(task, "dispatcher-test-io")
        }
        try {
            val customDispatcher = threadPool.asCoroutineDispatcher()
            val executor = BrowserDispatchers.asExecutor(customDispatcher)
            val ranOnThread = AtomicInteger(0)
            val latch = CountDownLatch(1)
            var observedThreadName: String? = null

            executor.execute {
                observedThreadName = Thread.currentThread().name
                ranOnThread.incrementAndGet()
                latch.countDown()
            }

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(1, ranOnThread.get())
            assertEquals("dispatcher-test-io", observedThreadName)
        } finally {
            threadPool.shutdownNow()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `scopedExecutor runs while active and cancels pending or future work on scope cancel`() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val singleThread = Executors.newSingleThreadExecutor { task ->
            Thread(task, "scoped-lane")
        }
        try {
            val testIo = singleThread.asCoroutineDispatcher()
            BrowserDispatchers.setOverridesForTesting(
                io = testIo,
                mainImmediate = Dispatchers.Unconfined,
            )
            val controllerScope = BrowserDispatchers.newControllerScope()
            val scoped = BrowserDispatchers.scopedExecutor(controllerScope, BrowserDispatchers.singleLane())

            // Running coroutine awaits cancellation inside controllerScope.
            controllerScope.launch(testIo) {
                started.countDown()
                try {
                    awaitCancellation()
                } catch (cancel: CancellationException) {
                    cancelled.countDown()
                    throw cancel
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))

            // Synchronous task on singleLane runs while scope is active.
            val activeRan = CountDownLatch(1)
            scoped.execute { activeRan.countDown() }
            assertTrue(activeRan.await(5, TimeUnit.SECONDS))

            // Hold singleLane with a blocker, enqueue a pending task, then cancel before releasing.
            val blockerEntered = CountDownLatch(1)
            val pendingRuns = AtomicInteger(0)
            scoped.execute {
                blockerEntered.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS))
            scoped.execute { pendingRuns.incrementAndGet() }

            // Cancel controllerScope: in-flight coroutine and queued pending task cancel, and
            // subsequent submissions reject with RejectedExecutionException.
            controllerScope.cancel()
            gate.countDown()
            assertFalse(controllerScope.isActive)
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))

            val afterCancelRuns = AtomicInteger(0)
            val rejected = runCatching {
                scoped.execute { afterCancelRuns.incrementAndGet() }
            }.exceptionOrNull()
            assertTrue(rejected is RejectedExecutionException)
            // Drain singleThread to verify neither the pending nor the rejected task executes.
            val drain = CountDownLatch(1)
            singleThread.execute { drain.countDown() }
            assertTrue(drain.await(5, TimeUnit.SECONDS))
            assertEquals(0, pendingRuns.get())
            assertEquals(0, afterCancelRuns.get())
        } finally {
            gate.countDown()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `setOverridesForTesting and resetForTesting switch and restore dispatchers`() {
        val customIo = RecordingDispatcher()
        val customMain = RecordingDispatcher()

        BrowserDispatchers.setOverridesForTesting(
            io = customIo,
            mainImmediate = customMain,
        )

        assertSame(customIo, BrowserDispatchers.io)
        assertSame(customMain, BrowserDispatchers.mainImmediate)

        val scope = BrowserDispatchers.newControllerScope()
        scope.launch { }
        assertTrue(customMain.dispatchedCount > 0)
        scope.cancel()

        val ioScope = BrowserDispatchers.newIoScope()
        ioScope.launch { }
        assertTrue(customIo.dispatchedCount > 0)
        ioScope.cancel()

        BrowserDispatchers.resetForTesting()
        assertSame(Dispatchers.IO, BrowserDispatchers.io)
    }

    @Test
    fun `awaitIdle and executeOrCancel do not deadlock when scopedExecutor cancels before task starts`() {
        val queued = mutableListOf<Runnable>()
        val manualDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued += block
            }
        }
        val scope = BrowserDispatchers.newControllerScope()
        val scoped = BrowserDispatchers.scopedExecutor(scope, manualDispatcher)

        val cancelledCallback = AtomicBoolean(false)
        scoped.executeOrCancel(
            task = { error("Task should not run after scope cancellation") },
            onCancelled = { cancelledCallback.set(true) },
        )
        scope.cancel()

        assertTrue(cancelledCallback.get())
        assertFalse(scoped.awaitIdle(timeoutMillis = 500L))
        val blockingFailure = runCatching { scoped.executeBlocking(500L) { 42 } }.exceptionOrNull()
        assertTrue(blockingFailure is java.util.concurrent.CancellationException)
    }

    @Test
    fun `awaitIdle and executeBlocking honor bounded timeout on stalled executor`() {
        val stalled = Executor { /* intentionally never runs */ }
        assertFalse(stalled.awaitIdle(timeoutMillis = 50L))
        val failure = runCatching { stalled.executeBlocking(50L) { "never" } }.exceptionOrNull()
        assertTrue(failure is TimeoutException)
    }

    private class RecordingDispatcher : CoroutineDispatcher() {
        var dispatchedCount = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchedCount++
            block.run()
        }
    }
}
