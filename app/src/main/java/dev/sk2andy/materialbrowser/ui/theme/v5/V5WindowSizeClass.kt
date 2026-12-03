/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui.theme.v5

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp

/**
 * Window width breakpoints following Android adaptive layout guidelines (system-v5.md):
 * - [Compact]: < 600 dp (phones, folded cover screens, narrow multi-window splits)
 * - [Medium]: 600..839 dp (7-8" tablets, unfolded foldables, medium splits)
 * - [Expanded]: >= 840 dp (tablets, landscape foldables, desktop windows)
 */
enum class V5WidthSizeClass {
    Compact,
    Medium,
    Expanded,
}

enum class V5HeightSizeClass {
    Compact,
    Medium,
    Expanded,
}

@Immutable
data class V5WindowSizeClass(
    val widthSizeClass: V5WidthSizeClass,
    val heightSizeClass: V5HeightSizeClass,
    val widthDp: Float,
    val heightDp: Float,
) {
    val isCompactWidth: Boolean
        get() = widthSizeClass == V5WidthSizeClass.Compact

    val isTabletLayout: Boolean
        get() = widthSizeClass != V5WidthSizeClass.Compact &&
            heightSizeClass != V5HeightSizeClass.Compact

    val showsTabletTabStrip: Boolean
        get() = isTabletLayout

    val showsTabletSidebarByDefault: Boolean
        get() = isTabletLayout && widthSizeClass == V5WidthSizeClass.Expanded

    val horizontalMargin: Dp
        get() = if (isTabletLayout) V5Spacing.marginTablet else V5Spacing.marginPhone

    companion object {
        const val MEDIUM_WIDTH_MIN_DP = 600f
        const val EXPANDED_WIDTH_MIN_DP = 840f
        const val MEDIUM_HEIGHT_MIN_DP = 480f
        const val EXPANDED_HEIGHT_MIN_DP = 900f

        fun widthClassFor(widthDp: Float): V5WidthSizeClass {
            if (!widthDp.isFinite() || widthDp < MEDIUM_WIDTH_MIN_DP) return V5WidthSizeClass.Compact
            return if (widthDp < EXPANDED_WIDTH_MIN_DP) V5WidthSizeClass.Medium else V5WidthSizeClass.Expanded
        }

        fun heightClassFor(heightDp: Float): V5HeightSizeClass {
            if (!heightDp.isFinite() || heightDp < MEDIUM_HEIGHT_MIN_DP) return V5HeightSizeClass.Compact
            return if (heightDp < EXPANDED_HEIGHT_MIN_DP) V5HeightSizeClass.Medium else V5HeightSizeClass.Expanded
        }

        fun fromDp(widthDp: Float, heightDp: Float): V5WindowSizeClass {
            val safeWidth = if (widthDp.isFinite() && widthDp >= 0f) widthDp else 0f
            val safeHeight = if (heightDp.isFinite() && heightDp >= 0f) heightDp else 0f
            return V5WindowSizeClass(
                widthSizeClass = widthClassFor(safeWidth),
                heightSizeClass = heightClassFor(safeHeight),
                widthDp = safeWidth,
                heightDp = safeHeight,
            )
        }
    }
}

private val DefaultV5WindowSizeClass = V5WindowSizeClass.fromDp(390f, 844f)

val LocalV5WindowSizeClass = compositionLocalOf { DefaultV5WindowSizeClass }
private val LocalHasV5WindowSizeClass = staticCompositionLocalOf { false }

/**
 * Computes the reactive [V5WindowSizeClass] from [LocalWindowInfo.current]'s `containerSize`
 * (reactive to multi-window resizing, foldable hinge/unfold, and orientation changes without extra
 * dependencies), falling back to [LocalConfiguration] when container size is unmeasured.
 */
@Composable
fun rememberV5WindowSizeClass(): V5WindowSizeClass {
    val containerSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val widthDp = if (containerSize.width > 0) {
        with(density) { containerSize.width.toDp().value }
    } else {
        configuration.screenWidthDp.toFloat()
    }
    val heightDp = if (containerSize.height > 0) {
        with(density) { containerSize.height.toDp().value }
    } else {
        configuration.screenHeightDp.toFloat()
    }
    return remember(widthDp, heightDp) { V5WindowSizeClass.fromDp(widthDp, heightDp) }
}

@Composable
internal fun ProvideV5WindowSizeClass(
    windowSizeClass: V5WindowSizeClass = rememberV5WindowSizeClass(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalV5WindowSizeClass provides windowSizeClass,
        LocalHasV5WindowSizeClass provides true,
        content = content,
    )
}

@Composable
internal fun currentV5WindowSizeClass(): V5WindowSizeClass {
    val current = LocalV5WindowSizeClass.current
    return if (LocalHasV5WindowSizeClass.current || current != DefaultV5WindowSizeClass) {
        current
    } else {
        rememberV5WindowSizeClass()
    }
}
