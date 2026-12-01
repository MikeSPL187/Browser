package dev.sk2andy.materialbrowser.ui.passwords

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.sk2andy.materialbrowser.browser.integration.markedSensitive

internal object SensitiveClipboardRules {
    const val LABEL = "Vola password"
    const val CLEAR_AFTER_MILLIS = 60_000L

    fun isExpired(copiedAtMillis: Long?, deadlineMillis: Long?, nowMillis: Long): Boolean {
        val due = deadlineMillis ?: return false
        if (nowMillis >= due) return true
        return copiedAtMillis != null && nowMillis < copiedAtMillis
    }

    fun shouldClear(descriptionLabel: CharSequence?, ownedLabel: String = LABEL): Boolean =
        descriptionLabel == null || descriptionLabel == ownedLabel
}

/**
 * Copies a login or password marked as sensitive (Android hides it from the clipboard preview and
 * keyboard suggestions) and clears it a minute later. While Vola is in the background Android does
 * not say what the clipboard holds; if clearing fails while backgrounded, the deadline stays armed
 * so [clearIfExpired] clears it immediately when Vola returns to the foreground.
 *
 * The minute is real time: the timer itself stops while the phone sleeps, so the browser and
 * Passwords screens also clear an expired clip when they come back ([clearIfExpired]).
 */
internal object SensitiveClipboard {
    private val handler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null

    /** When the copied clip was written and when it expires, on the elapsed clock. */
    private var copiedAt: Long? = null
    private var deadline: Long? = null

    fun copy(context: Context, text: String) {
        val app = context.applicationContext
        runOnMain {
            val clipboard = app.getSystemService(ClipboardManager::class.java) ?: return@runOnMain
            clipboard.setPrimaryClip(ClipData.newPlainText(SensitiveClipboardRules.LABEL, text).markedSensitive())
            pendingClear?.let(handler::removeCallbacks)
            val now = SystemClock.elapsedRealtime()
            copiedAt = now
            deadline = now + SensitiveClipboardRules.CLEAR_AFTER_MILLIS
            val clear = Runnable { clear(clipboard) }
            pendingClear = clear
            handler.postDelayed(clear, SensitiveClipboardRules.CLEAR_AFTER_MILLIS)
        }
    }

    /** Clears Vola's clip now if its minute ran out while the timer slept or while backgrounded. */
    fun clearIfExpired(context: Context) {
        val app = context.applicationContext
        runOnMain {
            if (!SensitiveClipboardRules.isExpired(copiedAt, deadline, SystemClock.elapsedRealtime())) return@runOnMain
            val clipboard = app.getSystemService(ClipboardManager::class.java) ?: return@runOnMain
            clear(clipboard)
        }
    }

    private fun clear(clipboard: ClipboardManager) {
        pendingClear?.let(handler::removeCallbacks)
        pendingClear = null
        val description = runCatching { clipboard.primaryClipDescription }.getOrNull()
        if (!SensitiveClipboardRules.shouldClear(description?.label)) {
            copiedAt = null
            deadline = null
            return
        }
        val cleared = runCatching { clipboard.clearPrimaryClip() }.isSuccess
        // While backgrounded, primaryClipDescription is null and Android 10+ may silently ignore
        // clearPrimaryClip() without focus. Keep the expired deadline armed until a foreground check
        // confirms either our clip was cleared or another clip replaced it.
        if (cleared && description != null) {
            copiedAt = null
            deadline = null
        }
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }
}
