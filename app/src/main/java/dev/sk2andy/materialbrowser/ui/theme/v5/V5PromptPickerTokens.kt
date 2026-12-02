package dev.sk2andy.materialbrowser.ui.theme.v5

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal object V5PromptPickerTokens {
    val datePickerMaxHeight: Dp = 520.dp
    val colorPreviewHeight: Dp = 56.dp
    val colorSwatchSize: Dp = 32.dp
    val colorSwatchSelectedBorder: Dp = 2.dp
    val colorSwatchSpacing: Dp = 8.dp
    val monthChipHeight: Dp = 44.dp
    val monthGridColumns: Int = 3
    val monthChipSpacing: Dp = 8.dp

    val curatedSwatches: List<String> = listOf(
        "#ef4444",
        "#f97316",
        "#f59e0b",
        "#eab308",
        "#84cc16",
        "#22c55e",
        "#10b981",
        "#14b8a6",
        "#06b6d4",
        "#0ea5e9",
        "#3b82f6",
        "#6366f1",
        "#8b5cf6",
        "#a855f7",
        "#d946ef",
        "#ec4899",
        "#111827",
        "#6b7280",
        "#d1d5db",
        "#ffffff",
    )

    fun colorFromHex(hex: String): Color =
        runCatching { Color(android.graphics.Color.parseColor(hex)) }
            .getOrElse { Color.Transparent }
}
