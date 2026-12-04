package dev.sk2andy.materialbrowser.shared.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** Shared motion and measure defaults for reader and settings UI when platform tokens are omitted. */
object SharedUiTokens {
    const val REDUCED_FADE_MILLIS = 150
    val maxArticleWidth = 680.dp
    val maxSheetWidth = 640.dp
    val errorCardShape = RoundedCornerShape(32.dp)
    val siteLineGap = 12.dp
}
