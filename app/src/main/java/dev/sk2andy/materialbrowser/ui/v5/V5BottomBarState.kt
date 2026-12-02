package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.takeOrElse
import dev.sk2andy.materialbrowser.ui.theme.v5.V5ColorScheme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTint
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTints

/** The bar's colors after the site tint (system-v5.md, section 1.3). */
@Immutable
internal data class V5BarColors(
    val container: Color,
    val onTint: Color,
    val onTintSecondary: Color,
    val field: Color,
)

/**
 * State holder for the v5 bar's animated and swipe-blended colors.
 * Reading [container] and [field] inside `drawBehind` / `graphicsLayer` updates the draw phase
 * at 120 Hz without recomposing the bottom bar subtree; [onTint] and [onTintSecondary] use
 * [derivedStateOf] so text and icon colors only invalidate composition when contrast flips.
 */
@Stable
internal class V5BarColorState(
    private val animatedContainer: State<Color>,
    private val tintState: State<V5SiteTint>,
    private val adjacentTintState: State<V5SiteTint?>,
    private val swipeFractionState: State<() -> Float>,
    private val themeColorsState: State<V5ColorScheme?>,
) {
    private val resolvedTintState: State<V5SiteTint> = derivedStateOf { resolveTint() }

    private val onTintState: State<Color> = derivedStateOf {
        resolvedTintState.value.onTint.takeOrElse { themeColorsState.value?.label ?: Color.Unspecified }
    }

    private val onTintSecondaryState: State<Color> = derivedStateOf {
        val resolved = resolvedTintState.value
        if (resolved.onTint == Color.Unspecified) {
            themeColorsState.value?.labelSecondary ?: Color.Unspecified
        } else {
            resolved.onTintSecondary
        }
    }

    fun resolveTint(): V5SiteTint {
        val fallback = themeColorsState.value
        val rawTint = tintState.value
        val baseContainer = animatedContainer.value.takeOrElse { fallback?.chrome ?: Color.Unspecified }
        val baseOnTint = rawTint.onTint.takeOrElse { fallback?.label ?: Color.Unspecified }
        val base = V5SiteTint(
            container = baseContainer,
            onTint = baseOnTint,
            neutral = rawTint.neutral,
        )
        val adjacent = adjacentTintState.value ?: return base
        val fraction = swipeFractionState.value().coerceIn(0f, 1f)
        if (fraction <= 0f || baseContainer == Color.Unspecified) return base
        return V5SiteTints.lerpOklab(base, adjacent, fraction)
    }

    /** Draw-phase color of the bar strip. */
    val container: Color
        get() = resolveTint().container.takeOrElse { themeColorsState.value?.chrome ?: Color.Unspecified }

    /** Settled target container color for composition-time defaults without 120 Hz invalidation. */
    val settledContainer: Color
        get() = tintState.value.container.takeOrElse { themeColorsState.value?.chrome ?: Color.Unspecified }

    /** Draw-phase color of the address capsule and round buttons. */
    val field: Color
        get() {
            val resolved = resolveTint()
            return if (resolved.container == Color.Unspecified || resolved.onTint == Color.Unspecified) {
                themeColorsState.value?.fill ?: Color.Unspecified
            } else {
                resolved.onTint.copy(alpha = V5_BAR_FIELD_ALPHA).compositeOver(resolved.container)
            }
        }

    /** Primary icon and text color (re-emitted only when contrast polarity changes). */
    val onTint: Color get() = onTintState.value

    /** Secondary icon color (72% of [onTint]). */
    val onTintSecondary: Color get() = onTintSecondaryState.value
}

internal val LocalV5BarColors = compositionLocalOf {
    V5BarColorState(
        animatedContainer = DefaultColorState,
        tintState = DefaultTintState,
        adjacentTintState = DefaultAdjacentTintState,
        swipeFractionState = DefaultSwipeFractionState,
        themeColorsState = DefaultThemeColorsState,
    )
}

private object DefaultColorState : State<Color> {
    override val value: Color get() = Color.Unspecified
}

private object DefaultTintState : State<V5SiteTint> {
    override val value: V5SiteTint = V5SiteTint(Color.Unspecified, Color.Unspecified, neutral = true)
}

private object DefaultAdjacentTintState : State<V5SiteTint?> {
    override val value: V5SiteTint? get() = null
}

private object DefaultSwipeFractionState : State<() -> Float> {
    override val value: () -> Float = { 0f }
}

private object DefaultThemeColorsState : State<V5ColorScheme?> {
    override val value: V5ColorScheme? get() = null
}

private const val V5_BAR_FIELD_ALPHA = 0.12f
