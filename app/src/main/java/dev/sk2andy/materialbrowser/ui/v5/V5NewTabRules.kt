package dev.sk2andy.materialbrowser.ui.v5

import dev.sk2andy.materialbrowser.data.EssentialsRules
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Tile
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * How the v5 new tab (V13a, canvas screen «а», system-v5.md section 11) lays out pinned sites and
 * labels the report card's week.
 */
object V5NewTabRules {
    /** One cell of the pinned grid: a site, or «Add» after the last one. */
    sealed interface Cell {
        data class Site(val index: Int) : Cell
        data object Add : Cell
    }

    /** Accessibility threshold where narrow screens drop from four pinned columns to three. */
    const val NARROW_LARGE_FONT_SCALE = 1.8f
    const val NARROW_WIDTH_DP = 360f
    const val PINNED_COLUMNS_NARROW_LARGE_FONT = 3

    /** Pinned tiles per row for [widthDp] at system [fontScale]. */
    fun columns(widthDp: Float, fontScale: Float = 1f): Int =
        if (fontScale.isFinite() && fontScale >= NARROW_LARGE_FONT_SCALE && widthDp < NARROW_WIDTH_DP) {
            PINNED_COLUMNS_NARROW_LARGE_FONT
        } else {
            V5Sizes.PINNED_COLUMNS
        }

    /**
     * [count] pinned sites and, when [canAdd], «Add» after them, in rows of [columns]
     * (default [V5Sizes.PINNED_COLUMNS]); the last row may be short.
     */
    fun rows(count: Int, canAdd: Boolean, columns: Int = V5Sizes.PINNED_COLUMNS): List<List<Cell>> {
        val cells = List(count) { Cell.Site(it) } + if (canAdd) listOf(Cell.Add) else emptyList()
        return cells.chunked(columns.coerceAtLeast(1))
    }

    /** Pinned grid columns adapting to window width across Compact/Medium/Expanded and large fonts. */
    fun columnsForWindow(widthDp: Float, fontScale: Float = 1f): Int =
        if (fontScale.isFinite() && fontScale >= NARROW_LARGE_FONT_SCALE && widthDp < NARROW_WIDTH_DP) {
            PINNED_COLUMNS_NARROW_LARGE_FONT
        } else {
            V5TabletLayoutRules.newTabPinnedColumns(widthDp)
        }

    /** A line under «Pinned» that says what the grid alone does not. */
    enum class PinnedNote {
        /** Nothing pinned yet: what pinning is for (Н-4). */
        Empty,

        /** The grid is full and «Add» is gone: why, and how to make room (Н-3). */
        Full,
    }

    /** The note for [pinnedCount] sites; none while editing, where the tiles say it all. */
    fun pinnedNote(pinnedCount: Int, canAdd: Boolean, editing: Boolean): PinnedNote? = when {
        editing -> null
        pinnedCount == 0 -> PinnedNote.Empty
        !canAdd && pinnedCount >= EssentialsRules.MAX_ENTRIES -> PinnedNote.Full
        else -> null
    }

    /**
     * [order] with [id] taken out and put back at [toIndex], as the data's own move does: the grid
     * shows this while a tile is dragged, before the drop saves it.
     */
    fun moved(order: List<String>, id: String, toIndex: Int): List<String> {
        val from = order.indexOf(id)
        if (from < 0) return order
        val target = toIndex.coerceIn(0, order.lastIndex)
        if (target == from) return order
        return order.toMutableList().apply { add(target, removeAt(from)) }
    }

    /** Tile colors for a site without an icon: the vivid ones, never gray. */
    private val letterTiles = V5Tile.entries.filterNot { it == V5Tile.Gray }

    /** The same site always gets the same color. */
    fun letterTile(key: String): V5Tile = letterTiles[Math.floorMod(key.hashCode(), letterTiles.size)]

    /** The letter of a site without an icon: the first letter or digit of its name. */
    fun letter(label: String): String =
        label.firstOrNull(Char::isLetterOrDigit)?.uppercaseChar()?.toString() ?: "•"

    /** Short weekday names under the report card's bars, the oldest first, ending on [lastEpochDay]. */
    fun weekdays(lastEpochDay: Long, days: Int, locale: Locale): List<String> =
        (days - 1 downTo 0).map { back ->
            LocalDate.ofEpochDay(lastEpochDay - back).dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                .replaceFirstChar { it.titlecase(locale) }
        }

    /** Downscaled tile backdrop size: an 8 px image stretched with bilinear filtering replaces GPU blur. */
    const val PINNED_BLUR_PX = 8

    /** Pinned tiles draw the blurred icon backdrop only when an icon exists and transparency is allowed. */
    fun showsPinnedBlur(hasIcon: Boolean, opaque: Boolean): Boolean = hasIcon && !opaque

    /**
     * The shrunk size for a [width] × [height] pinned icon: at most [PINNED_BLUR_PX] on its longest
     * side, keeping aspect ratio, or `0 to 0` when either dimension is non-positive.
     */
    fun pinnedBlurredSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        return if (width >= height) {
            val targetWidth = PINNED_BLUR_PX.coerceAtMost(width)
            val targetHeight = max(1, (height.toFloat() * targetWidth / width).roundToInt())
            targetWidth to targetHeight
        } else {
            val targetHeight = PINNED_BLUR_PX.coerceAtMost(height)
            val targetWidth = max(1, (width.toFloat() * targetHeight / height).roundToInt())
            targetWidth to targetHeight
        }
    }
}
