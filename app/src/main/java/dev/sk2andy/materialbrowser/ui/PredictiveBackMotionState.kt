package dev.sk2andy.materialbrowser.ui

import androidx.activity.BackEventCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Shapes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Overlays in [BrowserScreen] that track predictive back progress 1:1 with the finger. */
internal enum class PredictiveBackOverlayTarget {
    Settings,
    TabOverview,
    AddressEditor,
    ReaderStudio,
}

/** Pure JVM-testable rules for predictive back progress, direction, and cancellation. */
internal object PredictiveBackMotionRules {
    fun clampedProgress(progress: Float): Float = progress.coerceIn(0f, 1f)

    fun edgeSign(swipeEdge: Int, leftEdge: Int = 0): Int = if (swipeEdge == leftEdge) 1 else -1

    fun isTracked(target: PredictiveBackOverlayTarget): Boolean = when (target) {
        PredictiveBackOverlayTarget.Settings,
        PredictiveBackOverlayTarget.TabOverview,
        PredictiveBackOverlayTarget.AddressEditor,
        PredictiveBackOverlayTarget.ReaderStudio,
        -> true
    }

    fun cancelTargetProgress(): Float = 0f

    fun commitTargetProgress(): Float = 1f
}

/** Per-overlay predictive back progress channel read in the `graphicsLayer` phase. */
@Stable
internal class PredictiveBackChannel {
    val progress = Animatable(0f)
    var edgeSign by mutableIntStateOf(1)
    var committed by mutableStateOf(false)

    suspend fun snapProgress(rawProgress: Float, swipeEdge: Int) {
        edgeSign = PredictiveBackMotionRules.edgeSign(swipeEdge, BackEventCompat.EDGE_LEFT)
        progress.snapTo(PredictiveBackMotionRules.clampedProgress(rawProgress))
    }

    suspend fun animateCommit() {
        committed = true
        val target = PredictiveBackMotionRules.commitTargetProgress()
        if (!V5Motion.animationsEnabled) {
            progress.snapTo(target)
            return
        }
        val remaining = PredictiveBackMotion.remainingDurationMillis(progress.value)
        if (remaining > 0) {
            progress.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = remaining, easing = FastOutSlowInEasing),
            )
        } else {
            progress.snapTo(target)
        }
    }

    fun animateCancel(scope: CoroutineScope) {
        committed = false
        val target = PredictiveBackMotionRules.cancelTargetProgress()
        scope.launch {
            if (V5Motion.animationsEnabled) {
                progress.animateTo(
                    targetValue = target,
                    animationSpec = V5Motion.tabSwipe.spec(),
                )
            } else {
                progress.snapTo(target)
            }
        }
    }

    suspend fun reset() {
        committed = false
        if (progress.value > 0f) {
            progress.snapTo(0f)
        }
    }
}

/** Holds live predictive back channels for Settings, TabOverview, AddressEditor, and ReaderStudio. */
@Stable
internal class PredictiveBackMotionState {
    val settings = PredictiveBackChannel()
    val tabOverview = PredictiveBackChannel()
    val addressEditor = PredictiveBackChannel()
    val readerStudio = PredictiveBackChannel()

    fun channelFor(target: PredictiveBackOverlayTarget): PredictiveBackChannel = when (target) {
        PredictiveBackOverlayTarget.Settings -> settings
        PredictiveBackOverlayTarget.TabOverview -> tabOverview
        PredictiveBackOverlayTarget.AddressEditor -> addressEditor
        PredictiveBackOverlayTarget.ReaderStudio -> readerStudio
    }
}

@Composable
internal fun rememberPredictiveBackMotionState(): PredictiveBackMotionState =
    remember { PredictiveBackMotionState() }

@Composable
internal fun BrowserPredictiveBackSyncEffects(
    state: PredictiveBackMotionState,
    settingsVisible: Boolean,
    tabOverviewVisible: Boolean,
    addressEditorVisible: Boolean,
    readerStudioVisible: Boolean,
) {
    LaunchedEffect(settingsVisible) {
        if (settingsVisible) {
            state.settings.committed = false
            state.settings.reset()
        } else if (state.settings.progress.value > 0f) {
            delay(PredictiveBackMotion.EXIT_DURATION_MILLIS.toLong())
            state.settings.reset()
        }
    }
    LaunchedEffect(tabOverviewVisible) {
        if (tabOverviewVisible) {
            state.tabOverview.committed = false
            state.tabOverview.reset()
        } else if (state.tabOverview.progress.value > 0f) {
            delay(PredictiveBackMotion.EXIT_DURATION_MILLIS.toLong())
            state.tabOverview.reset()
        }
    }
    LaunchedEffect(addressEditorVisible) {
        if (addressEditorVisible) {
            state.addressEditor.committed = false
        }
        state.addressEditor.reset()
    }
    LaunchedEffect(readerStudioVisible) {
        if (readerStudioVisible) {
            state.readerStudio.committed = false
        }
        state.readerStudio.reset()
    }
}

/** Applies [channel]'s predictive back transform inside `graphicsLayer` with zero recompositions. */
@Composable
internal fun Modifier.predictiveBackSurface(channel: PredictiveBackChannel): Modifier {
    val cornerSteps = remember { V5Shapes.smoothCornerSteps(V5Shapes.radiusXl) }
    val moves = V5Motion.rememberAnimationsEnabled()
    return graphicsLayer {
        val clampedProgress = PredictiveBackMotionRules.clampedProgress(channel.progress.value)
        if (!moves) {
            translationX = 0f
            scaleX = 1f
            scaleY = 1f
            clip = false
            return@graphicsLayer
        }
        val transform = PredictiveBackMotion.transform(
            progress = clampedProgress,
            width = size.width,
            swipeEdgeSign = channel.edgeSign,
        )
        translationX = transform.translationX
        scaleX = transform.scale
        scaleY = transform.scale
        shape = V5Shapes.stepShape(cornerSteps, clampedProgress)
        clip = clampedProgress > 0f
    }
}
