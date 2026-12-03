package dev.sk2andy.materialbrowser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

/**
 * The v5 pull to refresh gesture over the engine view (V16). It only recognizes the pull (from the
 * top zone, downward, while the page is at its top), and reports how far the finger went; the
 * page's offset, the indicator, the springs and the haptics are Compose's ([V5PullRefreshState]).
 */
internal class V5PullGestureLayout(
    context: Context,
    internal val contentView: View,
) : FrameLayout(context) {
    interface Listener {
        fun onPull(distancePx: Float)

        fun onRelease()

        fun onCancel()
    }

    var listener: Listener? = null
    var pullEnabled = false
    var canContentScrollUp: () -> Boolean = { true }
    var topInsetPx = 0

    /** How far the page is moved down: the gap above it is where the indicator shows. */
    var pageOffsetPx: Float
        get() = contentView.translationY
        set(value) {
            contentView.translationY = value
        }

    private val zoneHeightPx = (PULL_ZONE_HEIGHT_DP * resources.displayMetrics.density).roundToInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var startY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var direction = BrowserPullGestureDirection.Undecided
    private var pulling = false

    init {
        addView(contentView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!pullEnabled) {
            direction = BrowserPullGestureDirection.PassThrough
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                pulling = false
                direction = if (BrowserPullGestureRules.canStartInTopZone(downY, topInsetPx, zoneHeightPx)) {
                    BrowserPullGestureDirection.Undecided
                } else {
                    BrowserPullGestureDirection.PassThrough
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false
                direction = BrowserPullGestureRules.resolve(
                    current = direction,
                    deltaX = event.getX(pointerIndex) - downX,
                    deltaY = event.getY(pointerIndex) - downY,
                    touchSlop = touchSlop,
                )
                if (direction == BrowserPullGestureDirection.Pull && !pulling) {
                    if (canContentScrollUp()) {
                        direction = BrowserPullGestureDirection.PassThrough
                    } else {
                        pulling = true
                        startY = event.getY(pointerIndex)
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> direction = BrowserPullGestureDirection.PassThrough
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activePointerId = MotionEvent.INVALID_POINTER_ID
        }
        return pulling
    }

    @SuppressLint("ClickableViewAccessibility") // The pull has an accessible twin: «Reload» in the menu.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!pulling) return false
        if (!pullEnabled) {
            pulling = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            listener?.onCancel()
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex >= 0) {
                    listener?.onPull((event.getY(pointerIndex) - startY).coerceAtLeast(0f))
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIndex = event.actionIndex
                if (event.getPointerId(liftedIndex) == activePointerId) {
                    val nextIndex = if (liftedIndex == 0) 1 else 0
                    if (nextIndex < event.pointerCount) {
                        val currentPull = (event.getY(liftedIndex) - startY).coerceAtLeast(0f)
                        activePointerId = event.getPointerId(nextIndex)
                        startY = event.getY(nextIndex) - currentPull
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                pulling = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                listener?.onRelease()
            }
            MotionEvent.ACTION_CANCEL -> {
                pulling = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                listener?.onCancel()
            }
        }
        return true
    }
}

internal enum class BrowserPullGestureDirection {
    Undecided,
    Pull,
    PassThrough,
}

internal object BrowserPullGestureRules {
    fun canStartInTopZone(
        touchY: Float,
        topInsetPx: Int,
        zoneHeightPx: Int,
    ): Boolean =
        touchY.isFinite() &&
            touchY >= 0f &&
            topInsetPx >= 0 &&
            zoneHeightPx > 0 &&
            touchY.toDouble() <= topInsetPx.toDouble() + zoneHeightPx

    fun resolve(
        current: BrowserPullGestureDirection,
        deltaX: Float,
        deltaY: Float,
        touchSlop: Float,
    ): BrowserPullGestureDirection {
        if (current != BrowserPullGestureDirection.Undecided) return current
        if (!deltaX.isFinite() || !deltaY.isFinite() || !touchSlop.isFinite() || touchSlop < 0f) {
            return BrowserPullGestureDirection.PassThrough
        }
        if (deltaX.absoluteValue <= touchSlop && deltaY.absoluteValue <= touchSlop) {
            return BrowserPullGestureDirection.Undecided
        }
        return if (deltaY > 0f && deltaY.absoluteValue > deltaX.absoluteValue) {
            BrowserPullGestureDirection.Pull
        } else {
            BrowserPullGestureDirection.PassThrough
        }
    }
}

/** The pull starts only this far below the top inset: inner scrollers lower down keep their gestures. */
internal const val PULL_ZONE_HEIGHT_DP = 160f
