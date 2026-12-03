package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * A key that changes each time a sheet opens, for the drafts its fields keep with rememberSaveable:
 * the draft starts afresh on opening and keeps what it showed while the sheet slides away, whatever
 * the values it started from change to once «Save» applied them.
 */
@Composable
internal fun rememberSheetOpening(visible: Boolean): Int {
    val opening = remember { SheetOpening() }
    if (visible && !opening.shown) opening.count++
    opening.shown = visible
    return opening.count
}

/** Not state: the key is read in the same composition that changes it. */
private class SheetOpening {
    var count = 0
    var shown = false
}

/**
 * Keeps the last non-null request visible while a sheet slides away and bumps [opening]
 * synchronously on each new or reopened request, avoiding a 1-frame flash of previous sheet state.
 */
internal data class V5SheetRequest<T : Any>(
    val value: T,
    val opening: Int,
)

@Composable
internal fun <T : Any> rememberSheetRequest(request: T?): V5SheetRequest<T>? {
    val tracker = remember { SheetRequestTracker<T>() }
    if (request != tracker.active) {
        tracker.active = request
        if (request != null) {
            tracker.shown = request
            tracker.opening++
        }
    }
    val value = request ?: tracker.shown ?: return null
    return V5SheetRequest(value = value, opening = tracker.opening)
}

/** Not state: updated synchronously during composition alongside [rememberSheetOpening]. */
private class SheetRequestTracker<T : Any> {
    var active: T? = null
    var shown: T? = null
    var opening = 0
}
