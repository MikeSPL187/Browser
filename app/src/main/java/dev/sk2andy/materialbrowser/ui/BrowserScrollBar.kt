package dev.sk2andy.materialbrowser.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollMetrics
import dev.sk2andy.materialbrowser.browser.BrowserScrollBarRules
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private class ScrollBarSignalTracker {
    var lastSeenRevealNonce: Int = Int.MIN_VALUE
    var lastSeenDragging: Boolean = false
    var lastSeenHasGeometry: Boolean = false
}

@Composable
internal fun BrowserScrollBar(
    metrics: BrowserEngineScrollMetrics?,
    revealNonce: Int,
    onScrollToVerticalOffset: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var dragTargetOffsetPx by remember { mutableIntStateOf(0) }
    var isInteractable by remember { mutableStateOf(revealNonce > 0) }
    val alpha = remember { Animatable(0f) }
    val revealChannel = remember { Channel<Unit>(Channel.CONFLATED) }
    val signalTracker = remember { ScrollBarSignalTracker() }

    val minimumThumbLengthPx = with(density) { MINIMUM_THUMB_LENGTH.toPx() }
    val geometry = if (trackHeightPx > 0) {
        metrics?.let { snapshot ->
            BrowserScrollBarRules.geometry(
                metrics = snapshot,
                trackLengthPx = trackHeightPx.toFloat(),
                minimumThumbLengthPx = minimumThumbLengthPx,
            )
        }
    } else {
        null
    }
    val hasGeometry = geometry != null

    val currentGeometry by rememberUpdatedState(geometry)
    val currentMetrics by rememberUpdatedState(metrics)
    val currentOnScrollToVerticalOffset by rememberUpdatedState(onScrollToVerticalOffset)
    val currentRevealNonce by rememberUpdatedState(revealNonce)
    val currentIsDragging by rememberUpdatedState(isDragging)
    val currentHasGeometry by rememberUpdatedState(hasGeometry)

    if (revealNonce != signalTracker.lastSeenRevealNonce) {
        if (revealNonce > 0) {
            isInteractable = true
        } else if (!isDragging) {
            isInteractable = false
        }
    }

    SideEffect {
        if (
            signalTracker.lastSeenRevealNonce != revealNonce ||
            signalTracker.lastSeenDragging != isDragging ||
            signalTracker.lastSeenHasGeometry != hasGeometry
        ) {
            signalTracker.lastSeenRevealNonce = revealNonce
            signalTracker.lastSeenDragging = isDragging
            signalTracker.lastSeenHasGeometry = hasGeometry
            revealChannel.trySend(Unit)
        }
    }

    LaunchedEffect(Unit) {
        for (unused in revealChannel) {
            while (true) {
                if (!currentHasGeometry || (currentRevealNonce == 0 && !currentIsDragging)) {
                    alpha.snapTo(0f)
                    isInteractable = false
                    break
                }
                isInteractable = true
                if (alpha.value < 1f) {
                    alpha.snapTo(1f)
                }
                if (currentIsDragging) {
                    revealChannel.receive()
                    continue
                }
                val nextReveal = withTimeoutOrNull(HIDE_DELAY_MILLIS) {
                    revealChannel.receive()
                }
                if (nextReveal != null) {
                    continue
                }
                val fadeJob = launch {
                    alpha.animateTo(
                        targetValue = 0f,
                        animationSpec = if (V5Motion.animationsEnabled) {
                            V5Motion.effects.spec()
                        } else {
                            V5Motion.reducedFade()
                        },
                    )
                }
                val interrupted = select<Boolean> {
                    revealChannel.onReceive { true }
                    fadeJob.onJoin { false }
                }
                if (interrupted) {
                    fadeJob.cancel()
                    continue
                }
                if (alpha.value == 0f) {
                    isInteractable = false
                }
                break
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(SCROLL_BAR_TOUCH_WIDTH)
            .statusBarsPadding()
            .navigationBarsPadding()
            .onSizeChanged { trackHeightPx = it.height },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (geometry != null) {
            val activeMetrics = requireNotNull(metrics)
            val scrollFraction = activeMetrics.offsetPx.toFloat()
                .div(geometry.scrollRangePx.toFloat())
                .coerceIn(0f, 1f)
            val description = stringResource(R.string.scroll_bar_content_description)
            val thumbColor = MaterialTheme.colorScheme.primary
            Box(
                modifier = Modifier
                    .offset { IntOffset(x = 0, y = geometry.thumbOffsetPx.roundToInt()) }
                    .width(SCROLL_BAR_TOUCH_WIDTH)
                    .height(with(density) { geometry.thumbLengthPx.toDp() })
                    .semantics {
                        contentDescription = description
                        progressBarRangeInfo = ProgressBarRangeInfo(scrollFraction, 0f..1f)
                        setProgress { targetFraction ->
                            currentOnScrollToVerticalOffset(
                                (targetFraction.coerceIn(0f, 1f) * geometry.scrollRangePx)
                                    .roundToInt(),
                            )
                            true
                        }
                    }
                    .draggable(
                        state = rememberDraggableState { delta ->
                            val activeGeometry = currentGeometry
                                ?: return@rememberDraggableState
                            dragTargetOffsetPx = BrowserScrollBarRules.scrollOffsetAfterDrag(
                                currentOffsetPx = dragTargetOffsetPx,
                                dragDeltaPx = delta,
                                geometry = activeGeometry,
                            )
                            currentOnScrollToVerticalOffset(dragTargetOffsetPx)
                        },
                        orientation = Orientation.Vertical,
                        enabled = isInteractable || isDragging,
                        onDragStarted = {
                            dragTargetOffsetPx = currentMetrics?.offsetPx ?: 0
                            isDragging = true
                        },
                        onDragStopped = { isDragging = false },
                    )
                    .drawBehind {
                        val currentAlpha = alpha.value
                        if (currentAlpha <= 0f) return@drawBehind
                        val thumbWidthPx = THUMB_WIDTH.toPx()
                        val cornerRadiusPx = thumbWidthPx / 2f
                        drawRoundRect(
                            color = thumbColor,
                            topLeft = Offset(x = (size.width - thumbWidthPx) / 2f, y = 0f),
                            size = Size(width = thumbWidthPx, height = size.height),
                            cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                            alpha = currentAlpha,
                        )
                    },
            )
        }
    }
}

private val SCROLL_BAR_TOUCH_WIDTH = 28.dp
private val THUMB_WIDTH = 5.dp
private val MINIMUM_THUMB_LENGTH = 48.dp
private const val HIDE_DELAY_MILLIS = 700L
