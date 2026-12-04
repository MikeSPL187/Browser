@file:OptIn(ExperimentalLayoutApi::class)

package dev.sk2andy.materialbrowser.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserContentFrame
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.SplitViewFrames
import dev.sk2andy.materialbrowser.browser.SplitViewRules
import dev.sk2andy.materialbrowser.browser.SplitViewState
import dev.sk2andy.materialbrowser.ui.theme.VolaFrame
import dev.sk2andy.materialbrowser.ui.theme.VolaMotion
import dev.sk2andy.materialbrowser.ui.theme.VolaSplit
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type
import kotlin.math.roundToInt

/** Split View on screen: its state, the card it splits, and the two cards it makes. */
internal class SplitViewLayout(
    val state: SplitViewState,
    val companion: BrowserTab,
    val card: BrowserContentFrame,
    val frames: SplitViewFrames,
)

/**
 * Where the page sits: [primary] is the selected tab's card (the whole page card, or its half in
 * Split View), [coveredBottomPx] how much of its bottom the expanded address bar covers now.
 */
internal class BrowserPageFrames(
    val framed: Boolean,
    val primary: BrowserContentFrame,
    val split: SplitViewLayout?,
    val coveredBottomPx: () -> Float,
)

/**
 * Lays out the page card of the framed shell (and Split View's two cards) and tells the engines
 * about it. With a dynamic toolbar the engine lays the page out for the compact capsule and the
 * expanded bar only covers the card's bottom, so scrolling never resizes the page.
 */
@Composable
internal fun rememberBrowserPageFrames(
    controller: BrowserController,
    selectedTab: BrowserTab,
    chromeVisible: Boolean,
    addressBarDocked: Boolean,
    addressBarCompactShown: Boolean,
    browserHeightPx: Float,
    tabletChromeVisible: Boolean = false,
    compactBarAtTop: Boolean = false,
    topBarBottomPx: FloatState? = null,
    addressEditorVisible: Boolean = false,
): BrowserPageFrames {
    val density = LocalDensity.current
    val splitState = controller.splitView.state
    LaunchedEffect(controller.activeTabs, controller.selectedTabId) {
        controller.splitView.reconcile(
            activeTabs = controller.activeTabs,
            selectedTab = controller.selectedTab,
        )
    }
    val companion = splitState?.let { state ->
        controller.activeTabs.firstOrNull { tab -> tab.id == state.companionTabId }
    }
    // A locked private companion stays out of sight, as the selected private page does.
    val splitShown = companion != null &&
        chromeVisible &&
        !controller.isActiveProfileLocked &&
        !controller.privateTabsLock.hides(companion)
    // v5 has no page card: the page runs edge to edge above the opaque bar strip. Split View alone
    // is framed: two cards on the aura.
    val contentFramed = splitShown
    // In full immersive mode the system bars only come over the page for a moment (with the
    // keyboard, or a swipe from the edge); counting them moved the page by a navigation bar (#317).
    val frameSafeInsets = if (controller.isFullImmersiveModeEnabled) {
        WindowInsets.displayCutout
    } else {
        WindowInsets.systemBars.union(WindowInsets.displayCutout)
    }
    val topChromeCoversStatusBar = tabletChromeVisible || compactBarAtTop
    val barExpandedDp = if (density.fontScale >= V5Type.LARGE_FONT_SCALE) {
        V5Sizes.barLargeFont
    } else {
        V5Sizes.bar
    }
    // Keep a stable top reserve when the compact bar is docked at the top so scroll transitions
    // never trigger a 1-frame viewport reflow jump, while expanding for any top accessory row.
    val measuredTopBarReservePx = topBarBottomPx?.floatValue
        ?.takeIf { it.isFinite() && it > 0f }
        ?.roundToInt()
        ?: 0
    val staticCompactTopReservePx = frameSafeInsets.getTop(density) +
        with(density) { (barExpandedDp + V5Spacing.hairline + V5Sizes.barProgress).roundToPx() }
    val compactTopReservePx = if (compactBarAtTop) {
        maxOf(staticCompactTopReservePx, measuredTopBarReservePx)
    } else {
        0
    }
    val unframedGeckoPage = !contentFramed && chromeVisible && controller.usesGeckoEngine &&
        selectedTab.url != BLANK_URL
    fun framedContent(addressBarHeight: Dp): BrowserContentFrame = when {
        !contentFramed && chromeVisible && compactBarAtTop && selectedTab.url != BLANK_URL ->
            BrowserContentFrameRules.belowStatusBar(compactTopReservePx)
        unframedGeckoPage -> if (tabletChromeVisible) {
            BrowserContentFrame.None
        } else {
            BrowserContentFrameRules.belowStatusBar(frameSafeInsets.getTop(density))
        }
        else -> BrowserContentFrameRules.resolve(
        framed = contentFramed,
        safeLeftPx = frameSafeInsets.getLeft(density, LayoutDirection.Ltr),
        safeTopPx = when {
            tabletChromeVisible -> 0
            compactBarAtTop -> compactTopReservePx
            else -> frameSafeInsets.getTop(density)
        },
        safeRightPx = frameSafeInsets.getRight(density, LayoutDirection.Ltr),
        safeBottomPx = frameSafeInsets.getBottom(density),
        sideGutterPx = with(density) { VolaFrame.sideGutter.toPx() },
        barGapPx = with(density) { VolaFrame.barGap.toPx() },
        addressBarReservePx = if (addressBarDocked || topChromeCoversStatusBar) {
            0f
        } else {
            with(density) { (addressBarHeight + ADDRESS_BAR_VERTICAL_MARGIN).toPx() }
        },
        )
    }
    val contentFrame = framedContent(
        addressBarExpandedHeight(controller.appearanceSettings.addressBarStyle),
    )
    val dynamicContentFrame = DynamicContentFrameRules.isEnabled(
        unframedGeckoPage = unframedGeckoPage,
        addressBarDocked = addressBarDocked,
        supportsDynamicContentFrame = controller.supportsDynamicContentFrame,
        bottomBarPresent = !topChromeCoversStatusBar,
    )
    val navBottomPx = if (controller.isFullImmersiveModeEnabled) {
        0
    } else {
        WindowInsets.navigationBars.union(WindowInsets.mandatorySystemGestures).getBottom(density)
    }
    val dynamicCover = DynamicContentFrameRules.resolve(
        enabled = dynamicContentFrame,
        expandedBarPx = with(density) { barExpandedDp.roundToPx() },
        collapsedBarPx = with(density) { V5Sizes.barCollapsed.roundToPx() },
        chromeOverheadPx = with(density) { (V5Spacing.hairline + V5Sizes.barProgress).roundToPx() },
        navBottomPx = navBottomPx,
    )
    val dynamicBottomMaxPx = dynamicCover.expandedPx
    val split = if (splitShown && splitState != null && companion != null) {
        SplitViewLayout(
            state = splitState,
            companion = companion,
            card = contentFrame,
            frames = SplitViewRules.frames(
                card = contentFrame,
                heightPx = browserHeightPx.roundToInt(),
                dividerPx = with(density) { VolaSplit.dividerHeight.roundToPx() },
                topRatio = splitState.topRatio,
            ),
        )
    } else {
        null
    }
    val primaryFrame = split?.frames?.of(split.state.activePane) ?: contentFrame
    val coveredBottomPx = remember { Animatable(0f) }
    var coveredBottomMaxPx by remember { mutableIntStateOf(0) }
    val animationsEnabled = V5Motion.rememberAnimationsEnabled()
    val hiddenByPageKeyboard = !topChromeCoversStatusBar && AddressBarInsetRules.hiddenByPageKeyboard(
        imeVisible = WindowInsets.isImeVisible,
        browserChromeOwnsIme = BrowserPageFrameRules.chromeOwnsIme(
            addressEditorVisible = addressEditorVisible,
            findInPageActive = controller.findInPageState != null,
        ),
    )
    LaunchedEffect(dynamicCover, addressBarCompactShown, hiddenByPageKeyboard, animationsEnabled) {
        val target = BrowserPageFrameRules.coveredBottomTargetPx(
            dynamicCover = dynamicCover,
            addressBarCompactShown = addressBarCompactShown,
            hiddenByPageKeyboard = hiddenByPageKeyboard,
        )
        if (coveredBottomMaxPx != dynamicBottomMaxPx || !animationsEnabled) {
            // A new card size (or reduced motion) is not a spatial bar transition: settle at once.
            coveredBottomMaxPx = dynamicBottomMaxPx
            coveredBottomPx.snapTo(target)
        } else {
            coveredBottomPx.animateTo(target, VolaMotion.standard())
        }
    }
    LaunchedEffect(controller, dynamicBottomMaxPx) {
        snapshotFlow { coveredBottomPx.value.roundToInt() }.collect { coveredPx ->
            controller.updateContentFrameCoveredBottom(dynamicBottomMaxPx, coveredPx)
        }
    }
    SideEffect {
        controller.updateContentFrame(primaryFrame)
        controller.updateSplitCompanionFrame(
            split?.frames?.of(split.state.companionPane) ?: BrowserContentFrame.None,
        )
    }
    DisposableEffect(controller) {
        onDispose {
            controller.updateContentFrame(BrowserContentFrame.None)
            controller.updateSplitCompanionFrame(BrowserContentFrame.None)
            controller.updateContentFrameCoveredBottom(maxPx = 0, coveredPx = 0)
        }
    }
    return BrowserPageFrames(
        framed = contentFramed,
        primary = primaryFrame,
        split = split,
        coveredBottomPx = { coveredBottomPx.value },
    )
}

internal object BrowserPageFrameRules {
    fun chromeOwnsIme(
        addressEditorVisible: Boolean,
        findInPageActive: Boolean,
    ): Boolean = addressEditorVisible || findInPageActive

    fun coveredBottomTargetPx(
        dynamicCover: DynamicContentCover,
        addressBarCompactShown: Boolean,
        hiddenByPageKeyboard: Boolean,
    ): Float = if (hiddenByPageKeyboard) {
        0f
    } else {
        dynamicCover.targetPx(addressBarCompactShown).toFloat()
    }
}
