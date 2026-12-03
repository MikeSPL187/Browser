package dev.sk2andy.materialbrowser.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.data.DEFAULT_FLUSH_TIMEOUT_MILLIS
import dev.sk2andy.materialbrowser.data.ProtectionReportStore
import dev.sk2andy.materialbrowser.data.awaitIdle
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The report on the device preferences and the main thread [handler], with the local calendar; the
 * store is read and written on a serialized lane of its own.
 */
internal fun androidProtectionReportController(
    context: Context,
    handler: Handler,
): ProtectionReportController = ProtectionReportController(
    store = ProtectionReportStore(context),
    host = object : ProtectionReportController.Host {
        private val storeLane = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())

        override fun runInBackground(task: () -> Unit) = storeLane.execute { task() }

        override fun post(action: () -> Unit) {
            handler.post { action() }
        }

        override fun today(): Long = LocalDate.now().toEpochDay()

        override fun postDelayed(action: Runnable, delayMillis: Long) {
            handler.postDelayed(action, delayMillis)
        }

        override fun removeCallbacks(action: Runnable) = handler.removeCallbacks(action)

        override fun flushOnMain(action: () -> Unit): Boolean {
            if (Looper.myLooper() == handler.looper) {
                action()
                return true
            }
            val latch = CountDownLatch(1)
            val posted = handler.post {
                try {
                    action()
                } finally {
                    latch.countDown()
                }
            }
            return posted && latch.await(DEFAULT_FLUSH_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }

        override fun awaitIdle(): Boolean = storeLane.awaitIdle()
    },
)
