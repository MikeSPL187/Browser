package dev.sk2andy.materialbrowser.browser

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Lets go of background tabs when the system runs short of memory, on the main thread: at a
 * warning it asks [trim] for a smaller number of live sessions
 * ([BrowserSessionResidencyRules.pressureLimit]) than [limit], the person's setting, which itself
 * stays. A UI-hidden notification schedules a delayed trim down to
 * [BrowserSessionResidencyRules.LOW_MEMORY_LIMIT] so quick task switches keep tabs warm while
 * prolonged backgrounding frees RAM; returning to foreground (`ON_START`) cancels it. A
 * low-memory call counts as the most severe warning. [close] stops listening; the application
 * context holds no reference after it.
 */
internal class BrowserMemoryPressure(
    context: Context,
    private val limit: () -> Int,
    private val trim: (limit: Int) -> Unit,
    private val trimVisualCaches: () -> Unit = {},
    postDelayed: (Runnable, Long) -> Unit = { task, delayMillis ->
        defaultMainHandler().postDelayed(task, delayMillis)
    },
    removeCallbacks: (Runnable) -> Unit = { task ->
        defaultMainHandler().removeCallbacks(task)
    },
    uiHiddenTrimDelayMillis: Long = BrowserSessionResidencyRules.UI_HIDDEN_TRIM_DELAY_MILLIS,
    private val lifecycleOwner: LifecycleOwner? = context as? LifecycleOwner,
) : ComponentCallbacks2, AutoCloseable {
    private val application = context.applicationContext
    private var listening = true
    private val delayedUiHiddenTrim = DelayedUiHiddenTrim(
        postDelayed = postDelayed,
        removeCallbacks = removeCallbacks,
        limit = limit,
        trim = trim,
        delayMillis = uiHiddenTrimDelayMillis,
    )
    private val foregroundObserver = LifecycleEventObserver { _, event ->
        delayedUiHiddenTrim.onLifecycleEvent(event)
    }

    init {
        application.registerComponentCallbacks(this)
        lifecycleOwner?.lifecycle?.addObserver(foregroundObserver)
    }

    override fun onTrimMemory(level: Int) {
        if (!listening) return
        if (BrowserSessionResidencyRules.shouldTrimVisualCaches(level)) trimVisualCaches()
        val immediateLimit = BrowserSessionResidencyRules.pressureLimit(level, limit())
        if (immediateLimit != null) {
            delayedUiHiddenTrim.cancel()
            trim(immediateLimit)
            return
        }
        delayedUiHiddenTrim.onTrimMemory(level)
    }

    fun cancelDelayedBackgroundTrim() {
        delayedUiHiddenTrim.cancel()
    }

    @Deprecated("Deprecated in Android; kept for the systems that still call it.")
    @Suppress("DEPRECATION") // TRIM_MEMORY_COMPLETE is deprecated on Android 14 but still the most severe level.
    override fun onLowMemory() = onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun close() {
        if (!listening) return
        listening = false
        delayedUiHiddenTrim.cancel()
        lifecycleOwner?.lifecycle?.removeObserver(foregroundObserver)
        application.unregisterComponentCallbacks(this)
    }

    private companion object {
        private val mainHandler by lazy(LazyThreadSafetyMode.NONE) {
            Handler(Looper.getMainLooper())
        }

        fun defaultMainHandler(): Handler = mainHandler
    }
}

/**
 * Pure-JVM scheduler for the delayed background trim after `TRIM_MEMORY_UI_HIDDEN`.
 */
internal class DelayedUiHiddenTrim(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val limit: () -> Int,
    private val trim: (limit: Int) -> Unit,
    private val delayMillis: Long = BrowserSessionResidencyRules.UI_HIDDEN_TRIM_DELAY_MILLIS,
) {
    private var scheduled = false
    private val trimTask = Runnable {
        if (!scheduled) return@Runnable
        scheduled = false
        BrowserSessionResidencyRules.delayedUiHiddenLimit(limit())?.let(trim)
    }

    fun onTrimMemory(level: Int) {
        if (BrowserSessionResidencyRules.pressureLimit(level, limit()) != null) {
            cancel()
            return
        }
        if (
            !scheduled &&
            BrowserSessionResidencyRules.shouldScheduleDelayedUiHiddenTrim(level) &&
            BrowserSessionResidencyRules.delayedUiHiddenLimit(limit()) != null
        ) {
            scheduled = true
            postDelayed(trimTask, delayMillis)
        }
    }

    fun onLifecycleEvent(event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_START) cancel()
    }

    fun cancel() {
        if (!scheduled) return
        scheduled = false
        removeCallbacks(trimTask)
    }
}
