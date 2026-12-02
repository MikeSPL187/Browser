package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.browser.BrowserContentFrame
import dev.sk2andy.materialbrowser.data.BrowserChromeStyle
import kotlin.math.roundToInt

/**
 * Where the page card of the framed shell sits in the window. The card keeps clear of the system
 * bars, leaves a thin aura gutter on the sides and stops just above the address bar; the Air style
 * and every fullscreen or chrome-less presentation keep the page edge to edge.
 */
internal object BrowserContentFrameRules {
    fun isFramed(
        chromeStyle: BrowserChromeStyle,
        browserChromeVisible: Boolean,
        isBlankPage: Boolean,
        compactMode: Boolean = false,
    ): Boolean = chromeStyle == BrowserChromeStyle.Frame &&
        browserChromeVisible &&
        !isBlankPage &&
        !compactMode

    /**
     * The unframed Gecko page (the Air style, Compact Mode) starts below the status bar. The window
     * layout moves the whole engine host there, as the framed card does: a native margin inside the
     * host, or a renderer safe area, left the page drawn right but its taps a status bar higher
     * (#123, H4).
     */
    fun belowStatusBar(safeTopPx: Int): BrowserContentFrame =
        if (safeTopPx > 0) BrowserContentFrame.None.copy(topPx = safeTopPx) else BrowserContentFrame.None

    /**
     * @param safeLeftPx … [safeBottomPx] the window's safe drawing insets (system bars and cutouts).
     * @param addressBarReservePx the height of the address bar and its own bottom margin, or 0 when
     *   the bar does not sit under the page (docked to a side edge).
     */
    fun resolve(
        framed: Boolean,
        safeLeftPx: Int,
        safeTopPx: Int,
        safeRightPx: Int,
        safeBottomPx: Int,
        sideGutterPx: Float,
        barGapPx: Float,
        addressBarReservePx: Float,
    ): BrowserContentFrame {
        if (!framed) return BrowserContentFrame.None
        val gutter = sideGutterPx.coerceAtLeast(0f).roundToInt()
        val reserve = addressBarReservePx.coerceAtLeast(0f)
        val bottomGap = if (reserve > 0f) barGapPx.coerceAtLeast(0f) else sideGutterPx.coerceAtLeast(0f)
        return BrowserContentFrame(
            leftPx = safeLeftPx.coerceAtLeast(0) + gutter,
            // No gutter under the status bar: the card starts right below it, as on the boards.
            topPx = maxOf(safeTopPx, gutter),
            rightPx = safeRightPx.coerceAtLeast(0) + gutter,
            bottomPx = safeBottomPx.coerceAtLeast(0) + (reserve + bottomGap).roundToInt(),
        )
    }
}

/** How many bottom pixels the dynamic bar covers while expanded vs collapsed into a strip. */
internal data class DynamicContentCover(
    val expandedPx: Int,
    val collapsedPx: Int,
) {
    fun targetPx(compactShown: Boolean): Int = if (compactShown) collapsedPx else expandedPx

    companion object {
        val None = DynamicContentCover(expandedPx = 0, collapsedPx = 0)
    }
}

/**
 * Dynamic-toolbar bounds for an unframed v5 Gecko page: the engine reserves [expandedPx] via
 * `setDynamicToolbarMaxHeight` and clips between [expandedPx] and [collapsedPx] via
 * `setVerticalClipping` without resizing the page layout itself.
 */
internal object DynamicContentFrameRules {
    fun isEnabled(
        unframedGeckoPage: Boolean,
        addressBarDocked: Boolean,
        supportsDynamicContentFrame: Boolean,
        bottomBarPresent: Boolean = true,
    ): Boolean = unframedGeckoPage && !addressBarDocked && supportsDynamicContentFrame && bottomBarPresent

    fun resolve(
        enabled: Boolean,
        expandedBarPx: Int,
        collapsedBarPx: Int,
        chromeOverheadPx: Int,
        navBottomPx: Int,
    ): DynamicContentCover {
        if (!enabled) return DynamicContentCover.None
        val overhead = chromeOverheadPx.coerceAtLeast(0)
        val nav = navBottomPx.coerceAtLeast(0)
        val expanded = (expandedBarPx.coerceAtLeast(0) + overhead + nav).coerceAtLeast(0)
        val collapsed = (collapsedBarPx.coerceAtLeast(0) + overhead + nav).coerceIn(0, expanded)
        return DynamicContentCover(expandedPx = expanded, collapsedPx = collapsed)
    }
}
