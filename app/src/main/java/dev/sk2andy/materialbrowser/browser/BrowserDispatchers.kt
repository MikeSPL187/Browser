/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser

import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
internal object BrowserDispatchers {
    @Volatile
    private var ioOverride: CoroutineDispatcher? = null

    @Volatile
    private var mainImmediateOverride: CoroutineDispatcher? = null

    val io: CoroutineDispatcher
        get() = ioOverride ?: Dispatchers.IO

    val mainImmediate: CoroutineDispatcher
        get() = mainImmediateOverride ?: Dispatchers.Main.immediate

    fun singleLane(): CoroutineDispatcher = io.limitedParallelism(1)

    fun limited(parallelism: Int): CoroutineDispatcher {
        require(parallelism >= 1) { "parallelism must be >= 1" }
        return io.limitedParallelism(parallelism)
    }

    fun exceptionHandler(tag: String = TAG): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            runCatching { Log.e(tag, "Uncaught coroutine failure", throwable) }
        }

    fun newControllerScope(
        handler: CoroutineExceptionHandler = exceptionHandler(),
    ): CoroutineScope = CoroutineScope(SupervisorJob() + mainImmediate + handler)

    fun newIoScope(
        handler: CoroutineExceptionHandler = exceptionHandler(),
    ): CoroutineScope = CoroutineScope(SupervisorJob() + io + handler)

    fun asExecutor(dispatcher: CoroutineDispatcher = singleLane()): Executor = Executor { task ->
        dispatcher.dispatch(EmptyCoroutineContext, task)
    }

    internal class ScopedExecutor(
        private val scope: CoroutineScope,
        private val dispatcher: CoroutineDispatcher,
    ) : Executor {
        override fun execute(task: Runnable) {
            if (!scope.isActive) throw RejectedExecutionException("Controller scope is cancelled")
            val job = scope.launch(dispatcher) {
                task.run()
            }
            if (!scope.isActive && job.isCancelled) {
                throw RejectedExecutionException("Controller scope is cancelled")
            }
        }

        fun executeOrCancel(task: Runnable, onCancelled: () -> Unit) {
            if (!scope.isActive) {
                onCancelled()
                return
            }
            val settled = AtomicBoolean(false)
            val cancelGate = Job(scope.coroutineContext[Job])
            cancelGate.invokeOnCompletion { cause ->
                if (cause != null && settled.compareAndSet(false, true)) {
                    onCancelled()
                }
            }
            try {
                val job = scope.launch(dispatcher) {
                    if (settled.compareAndSet(false, true)) {
                        cancelGate.complete()
                        task.run()
                    }
                }
                job.invokeOnCompletion {
                    cancelGate.complete()
                    if (settled.compareAndSet(false, true)) {
                        onCancelled()
                    }
                }
            } catch (error: Throwable) {
                cancelGate.complete()
                if (settled.compareAndSet(false, true)) {
                    onCancelled()
                }
                throw error
            }
        }
    }

    fun scopedExecutor(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher = singleLane(),
    ): Executor = ScopedExecutor(scope, dispatcher)

    @VisibleForTesting
    fun setOverridesForTesting(
        io: CoroutineDispatcher? = null,
        mainImmediate: CoroutineDispatcher? = null,
    ) {
        ioOverride = io
        mainImmediateOverride = mainImmediate
    }

    @VisibleForTesting
    fun resetForTesting() {
        ioOverride = null
        mainImmediateOverride = null
    }

    private const val TAG = "BrowserDispatchers"
}
