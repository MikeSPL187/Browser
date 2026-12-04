package dev.sk2andy.materialbrowser.shared.ui

import dev.sk2andy.materialbrowser.shared.browser.BrowserTabOverviewLayoutRules
import dev.sk2andy.materialbrowser.shared.browser.BrowserTabPreviewCropLayout

object TabOverviewHeroRules {
    const val ENTRY_DURATION_MILLIS = 160
    const val EXIT_DURATION_MILLIS = 200

    data class CoverflowCardLayout(
        val width: Float,
        val aspectRatio: Float,
    )

    data class CardPreviewLayout(
        val sourceTopPx: Float,
        val sourceHeightPx: Float,
    )

    fun canStart(hasTargetBounds: Boolean): Boolean = hasTargetBounds

    fun isHeroVisible(hasTargetBounds: Boolean, progress: Float): Boolean =
        hasTargetBounds && progress < COMPLETION_THRESHOLD

    fun isCardVisible(
        isInitialCard: Boolean,
        progress: Float,
        isExitTarget: Boolean = false,
    ): Boolean = !isExitTarget && (!isInitialCard || progress >= COMPLETION_THRESHOLD)

    fun isGridPreviewVisible(
        isInitialCard: Boolean,
        isCardVisible: Boolean,
        isHeroVisible: Boolean,
    ): Boolean = isCardVisible && (!isInitialCard || !isHeroVisible)

    fun backgroundAlpha(entryProgress: Float, isExiting: Boolean): Float =
        if (isExiting) 1f else entryProgress

    fun contentAlpha(exitProgress: Float, isExiting: Boolean): Float =
        if (isExiting) {
            (1f - exitProgress * EXIT_CONTENT_FADE_MULTIPLIER).coerceIn(0f, 1f)
        } else {
            1f
        }

    fun targetFraction(
        entryProgress: Float,
        exitProgress: Float,
        isExiting: Boolean,
    ): Float = if (isExiting) {
        1f - exitProgress.coerceIn(0f, 1f)
    } else {
        entryProgress.coerceIn(0f, 1f)
    }

    fun chromeAlpha(
        entryProgress: Float,
        exitProgress: Float,
        isExiting: Boolean,
    ): Float = compactChromeAlpha(
        targetFraction(
            entryProgress = entryProgress,
            exitProgress = exitProgress,
            isExiting = isExiting,
        ),
    ) * contentAlpha(exitProgress = exitProgress, isExiting = isExiting)

    /**
     * How round the hero's top corners are, as a share of its target radius. A grid card's page
     * sits square under its title row, so the hero squares its top off while the title row fades
     * in and lands in the card's exact shape, in both directions.
     */
    fun topCornerFraction(targetFraction: Float, squareTopTarget: Boolean): Float =
        if (squareTopTarget) {
            ((1f - targetFraction) / (1f - COMPACT_CHROME_START)).coerceIn(0f, 1f)
        } else {
            1f
        }

    fun neighborAlpha(entryProgress: Float): Float =
        ((entryProgress - NEIGHBOR_ENTRY_START) / (1f - NEIGHBOR_ENTRY_START))
            .coerceIn(0f, 1f)

    fun compactChromeAlpha(targetFraction: Float): Float =
        ((targetFraction - COMPACT_CHROME_START) / (1f - COMPACT_CHROME_START))
            .coerceIn(0f, 1f)

    fun titleAlpha(entryProgress: Float): Float =
        ((entryProgress - TITLE_ENTRY_START) / (1f - TITLE_ENTRY_START))
            .coerceIn(0f, 1f)

    fun blankFavoritesAlpha(targetFraction: Float): Float =
        (1f - (targetFraction - BLANK_FAVORITES_FADE_START) /
            (BLANK_FAVORITES_FADE_END - BLANK_FAVORITES_FADE_START))
            .coerceIn(0f, 1f)

    fun blankPreviewSourceExtentPx(
        rootViewExtentPx: Int,
        configurationExtentPx: Float,
    ): Float = rootViewExtentPx.takeIf { it > 0 }?.toFloat() ?: configurationExtentPx

    fun incognitoVeilAlpha(entryProgress: Float): Float =
        (entryProgress.coerceIn(0f, 1f) / INCOGNITO_VEIL_END).coerceIn(0f, 1f)

    /** Interpolates live viewport [previewTopInsetPx] to 0 as hero travels into the card ([travel] 0..1). */
    fun interpolatedTopInsetPx(previewTopInsetPx: Int, travel: Float): Float {
        if (!travel.isFinite()) return 0f
        val inset = previewTopInsetPx.coerceAtLeast(0).toFloat()
        return inset * (1f - travel.coerceIn(0f, 1f))
    }

    /** Interpolates visible viewport height from `(sourceHeightPx - previewTopInsetPx)` to [targetHeightPx]. */
    fun interpolatedVisibleHeightPx(
        sourceHeightPx: Float,
        targetHeightPx: Float,
        previewTopInsetPx: Int,
        travel: Float,
    ): Float {
        if (!sourceHeightPx.isFinite() || !targetHeightPx.isFinite() || !travel.isFinite()) return 0f
        val t = travel.coerceIn(0f, 1f)
        val startHeight = (sourceHeightPx - previewTopInsetPx.coerceAtLeast(0)).coerceAtLeast(0f)
        return (startHeight + (targetHeightPx - startHeight) * t).coerceAtLeast(0f)
    }

    fun coverflowCardLayout(
        viewportWidth: Float,
        viewportHeight: Float,
    ): CoverflowCardLayout = BrowserTabOverviewLayoutRules.heroCard(
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
    ).let { layout ->
        CoverflowCardLayout(width = layout.width, aspectRatio = layout.aspectRatio)
    }

    fun cardPreviewLayout(
        rootWidthPx: Float,
        rootHeightPx: Float,
        targetWidthPx: Float,
        targetHeightPx: Float,
        cropTopFraction: Float,
    ): CardPreviewLayout = BrowserTabOverviewLayoutRules.previewCrop(
        rootWidth = rootWidthPx,
        rootHeight = rootHeightPx,
        targetWidth = targetWidthPx,
        targetHeight = targetHeightPx,
        cropTopFraction = cropTopFraction,
    ).let { layout ->
        CardPreviewLayout(
            sourceTopPx = layout.sourceTop,
            sourceHeightPx = layout.sourceHeight,
        )
    }

    fun cardPreviewFrame(
        startTopPx: Float,
        startHeightPx: Float,
        targetLayout: CardPreviewLayout,
        targetFraction: Float,
    ): CardPreviewLayout = BrowserTabOverviewLayoutRules.interpolatePreviewCrop(
        startTop = startTopPx,
        startHeight = startHeightPx,
        target = BrowserTabPreviewCropLayout(
            sourceTop = targetLayout.sourceTopPx,
            sourceHeight = targetLayout.sourceHeightPx,
        ),
        progress = targetFraction,
    ).let { layout ->
        CardPreviewLayout(
            sourceTopPx = layout.sourceTop,
            sourceHeightPx = layout.sourceHeight,
        )
    }

    private const val COMPLETION_THRESHOLD = 0.995f
    private const val EXIT_CONTENT_FADE_MULTIPLIER = 4f
    private const val NEIGHBOR_ENTRY_START = 0.55f
    private const val COMPACT_CHROME_START = 0.62f
    private const val TITLE_ENTRY_START = 0.72f
    private const val BLANK_FAVORITES_FADE_START = 0.35f
    private const val BLANK_FAVORITES_FADE_END = 0.78f
    private const val INCOGNITO_VEIL_END = 0.24f
}
