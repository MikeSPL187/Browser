package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes

/**
 * The sides v5 keeps its content clear of: a phone turned sideways has its camera cutout on one
 * side and, with three-button navigation, the navigation bar on the other. Backgrounds still run
 * edge to edge; only what can be read or touched moves in.
 */
internal val V5SafeSides: WindowInsets
    @Composable get() = WindowInsets.displayCutout
        .union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal)

/** Centers content up to [V5Sizes.wideColumnMax] while keeping edge-to-edge backgrounds untouched. */
@Composable
internal fun V5WideColumn(
    modifier: Modifier = Modifier,
    safeSides: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .then(if (safeSides) Modifier.windowInsetsPadding(V5SafeSides) else Modifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            Modifier
                .widthIn(max = V5Sizes.wideColumnMax)
                .fillMaxWidth(),
            content = content,
        )
    }
}
