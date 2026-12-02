package dev.sk2andy.materialbrowser.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.sk2andy.materialbrowser.browser.BrowserController

/**
 * The tab overview: the v5 overview (V10a) on every width.
 */
@Composable
internal fun TabOverview(
    controller: BrowserController,
    visible: Boolean,
    onClose: () -> Unit,
    onSelect: (String) -> Unit,
    onNewTab: () -> Unit,
    /** v5 only: a new tab straight in private (О-2, М-6). */
    onNewPrivateTab: () -> Unit = onNewTab,
    onEntryHeroStarted: (Boolean) -> Unit,
    onEntryHeroCompleted: () -> Unit,
    onHeroPagerSnapshotObserved: ((HeroPagerSnapshotObservation) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BrowserTabOverviewV5(
        controller = controller,
        visible = visible,
        onClose = onClose,
        onSelect = onSelect,
        onNewTab = onNewTab,
        onEntryHeroStarted = onEntryHeroStarted,
        onEntryHeroCompleted = onEntryHeroCompleted,
        onNewPrivateTab = onNewPrivateTab,
        modifier = modifier,
    )
}
