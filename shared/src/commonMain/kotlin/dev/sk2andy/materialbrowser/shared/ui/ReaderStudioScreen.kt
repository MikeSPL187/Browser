package dev.sk2andy.materialbrowser.shared.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sk2andy.materialbrowser.reader.ReaderBlock
import dev.sk2andy.materialbrowser.reader.ReaderBlockKind
import dev.sk2andy.materialbrowser.reader.ReaderDocument
import dev.sk2andy.materialbrowser.reader.ReaderExtractionFailure
import dev.sk2andy.materialbrowser.reader.ReaderExtractionResult
import dev.sk2andy.materialbrowser.reader.ReaderFont
import dev.sk2andy.materialbrowser.reader.ReaderLibraryDataSource
import dev.sk2andy.materialbrowser.reader.ReaderLibraryRules
import dev.sk2andy.materialbrowser.reader.ReaderLibraryState
import dev.sk2andy.materialbrowser.reader.ReaderSettings
import dev.sk2andy.materialbrowser.reader.ReaderSnapshot
import dev.sk2andy.materialbrowser.reader.ReaderSpanStyle
import dev.sk2andy.materialbrowser.reader.ReaderSpeech
import dev.sk2andy.materialbrowser.reader.ReaderSpeechRules
import dev.sk2andy.materialbrowser.reader.ReaderSpeechState
import dev.sk2andy.materialbrowser.reader.ReaderSpeechStatus
import dev.sk2andy.materialbrowser.reader.ReaderTextAlignment
import dev.sk2andy.materialbrowser.reader.ReaderTheme
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.shared.ui.theme.SharedUiTokens
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

object ReaderStudioTestTags {
    const val Screen = "reader_studio_screen"
    const val Loading = "reader_studio_loading"
    const val Error = "reader_studio_error"
    const val Article = "reader_studio_article"
    const val Progress = "reader_studio_progress"
    const val SiteLine = "reader_studio_site_line"
    const val Save = "reader_studio_save"
    const val Library = "reader_studio_library"
    const val HeaderLibrary = "reader_studio_header_library"
    const val StateLibrary = "reader_studio_state_library"
    const val PrivateNotice = "reader_studio_private_notice"
    const val SpeechPlay = "reader_studio_speech_play"
    const val SpeechPause = "reader_studio_speech_pause"
    const val SpeechStop = "reader_studio_speech_stop"
    const val SpeechTransport = "reader_studio_speech_transport"
    const val ThemeSegmented = "reader_studio_theme_segmented"
    const val FontSegmented = "reader_studio_font_segmented"
    const val FontFamily = "reader_studio_font_family"
    const val WideMargins = "reader_studio_wide_margins"
    const val SettingsButton = "reader_studio_settings_button"
    const val SettingsPanel = "reader_studio_settings_panel"
    const val SettingsRemembered = "reader_studio_settings_remembered"
    const val Original = "reader_studio_original"
}

enum class ReaderStudioLabel {
    Close,
    Title,
    Article,
    Original,
    OfflineCount,
    Extracting,
    ExtractionFailedTitle,
    ExtractionUnsupported,
    ExtractionEmpty,
    ExtractionInvalid,
    Retry,
    SaveOffline,
    ThemeLight,
    ThemePaper,
    ThemeDark,
    ReadingView,
    ReadingTime,
    /** Minutes still to read, in `value`. */
    ReadingTimeLeft,
    ReadingSettings,
    TextSize,
    FontSerif,
    FontSans,
    FontMono,
    WideMargins,
    Listen,
    SpeechStart,
    SpeechResume,
    SpeechPause,
    SpeechStop,
    PrivateNotice,
    OfflineLibrary,
    OfflineEmpty,
    ProgressPercent,
    DeleteSnapshot,
    /** The text size in use, as a percentage in `value`. */
    TextSizeValue,
    /** Where the reading settings apply. */
    SettingsRemembered,
}

enum class ReaderStudioIcon {
    Download,
    Library,
    Pause,
    Stop,
}

interface ReaderStudioResources {
    @Composable
    fun text(label: ReaderStudioLabel, value: Int? = null): String

    @Composable
    fun icon(
        icon: ReaderStudioIcon,
        modifier: Modifier,
        contentDescription: String?,
    )
}

internal object DefaultReaderStudioResources : ReaderStudioResources {
    @Composable
    override fun text(label: ReaderStudioLabel, value: Int?): String = when (label) {
        ReaderStudioLabel.Close -> "Close Reader Studio"
        ReaderStudioLabel.Title -> "Reader Studio"
        ReaderStudioLabel.Article -> "Article"
        ReaderStudioLabel.Original -> "Original"
        ReaderStudioLabel.OfflineCount -> "Offline (${requireNotNull(value)})"
        ReaderStudioLabel.Extracting -> "Preparing article on this device…"
        ReaderStudioLabel.ExtractionFailedTitle -> "Article could not be prepared"
        ReaderStudioLabel.ExtractionUnsupported ->
            "Reader Studio works with HTTP and HTTPS pages."
        ReaderStudioLabel.ExtractionEmpty ->
            "No sufficiently readable article text was found. The original page is unchanged."
        ReaderStudioLabel.ExtractionInvalid ->
            "The page changed or returned invalid content. Try again or return to the original."
        ReaderStudioLabel.Retry -> "Try again"
        ReaderStudioLabel.SaveOffline -> "Save offline"
        ReaderStudioLabel.ThemeLight -> "Light"
        ReaderStudioLabel.ThemePaper -> "Paper"
        ReaderStudioLabel.ThemeDark -> "Dark"
        ReaderStudioLabel.ReadingView -> "Reading view"
        ReaderStudioLabel.ReadingTime -> "${requireNotNull(value)} min"
        ReaderStudioLabel.ReadingTimeLeft -> "${requireNotNull(value)} left"
        ReaderStudioLabel.ReadingSettings -> "Reading view settings"
        ReaderStudioLabel.TextSize -> "Text size"
        ReaderStudioLabel.FontSerif -> "Serif"
        ReaderStudioLabel.FontSans -> "Sans serif"
        ReaderStudioLabel.FontMono -> "Monospace"
        ReaderStudioLabel.WideMargins -> "Wide margins"
        ReaderStudioLabel.Listen -> "Listen"
        ReaderStudioLabel.SpeechStart -> "Read aloud"
        ReaderStudioLabel.SpeechResume -> "Resume"
        ReaderStudioLabel.SpeechPause -> "Pause"
        ReaderStudioLabel.SpeechStop -> "Stop"
        ReaderStudioLabel.PrivateNotice ->
            "Private reading stays in memory. Progress, settings, and offline copies are not saved."
        ReaderStudioLabel.OfflineLibrary -> "Offline articles"
        ReaderStudioLabel.OfflineEmpty -> "No offline articles saved yet."
        ReaderStudioLabel.ProgressPercent -> "${requireNotNull(value)}% read"
        ReaderStudioLabel.DeleteSnapshot -> "Delete offline article"
        ReaderStudioLabel.TextSizeValue -> "${requireNotNull(value)}%"
        ReaderStudioLabel.SettingsRemembered -> "Remembered for all sites"
    }

    @Composable
    override fun icon(
        icon: ReaderStudioIcon,
        modifier: Modifier,
        contentDescription: String?,
    ) {
        Icon(
            imageVector = when (icon) {
                ReaderStudioIcon.Download -> VolaIcons.Download
                ReaderStudioIcon.Library -> VolaIcons.Folder
                ReaderStudioIcon.Pause -> VolaIcons.PauseFilled
                ReaderStudioIcon.Stop -> VolaIcons.StopFilled
            },
            contentDescription = contentDescription,
            modifier = modifier,
        )
    }
}

internal class SessionReaderLibraryDataSource : ReaderLibraryDataSource {
    private var state = ReaderLibraryState()
    private var nextSnapshotId = 1L

    override fun load(isPrivate: Boolean, onLoaded: (ReaderLibraryState) -> Unit) {
        onLoaded(ReaderLibraryRules.visibleState(state, isPrivate))
    }

    override fun updateSettings(
        settings: ReaderSettings,
        isPrivate: Boolean,
        onUpdated: (ReaderLibraryState) -> Unit,
    ) {
        state = ReaderLibraryRules.updateSettings(state, settings, isPrivate)
        onUpdated(ReaderLibraryRules.visibleState(state, isPrivate))
    }

    override fun updateProgress(sourceUrl: String, progress: Float, isPrivate: Boolean) {
        state = ReaderLibraryRules.updateProgress(state, sourceUrl, progress, isPrivate)
    }

    override fun saveSnapshot(
        document: ReaderDocument,
        progress: Float,
        isPrivate: Boolean,
        onUpdated: (ReaderLibraryState) -> Unit,
    ) {
        val snapshotId = nextSnapshotId++
        state = ReaderLibraryRules.saveSnapshot(
            state = state,
            snapshot = ReaderSnapshot(
                id = "reader-$snapshotId",
                document = document,
                progress = (progress.takeIf(Float::isFinite) ?: 0f).coerceIn(0f, 1f),
                savedAtMillis = snapshotId,
            ),
            isPrivate = isPrivate,
        )
        onUpdated(ReaderLibraryRules.visibleState(state, isPrivate))
    }

    override fun deleteSnapshot(
        snapshotId: String,
        isPrivate: Boolean,
        onUpdated: (ReaderLibraryState) -> Unit,
    ) {
        state = ReaderLibraryRules.deleteSnapshot(state, snapshotId, isPrivate)
        onUpdated(ReaderLibraryRules.visibleState(state, isPrivate))
    }
}

internal class UnavailableReaderSpeech : ReaderSpeech {
    override var state = ReaderSpeechState(status = ReaderSpeechStatus.Unavailable)
        private set

    override fun play(content: String) = Unit

    override fun pause() = Unit

    override fun stop() = Unit

    override fun close() {
        state = ReaderSpeechState(status = ReaderSpeechStatus.Closed)
    }
}

@Composable
fun ReaderStudioScreen(
    result: ReaderExtractionResult?,
    sourceUrl: String,
    isPrivate: Boolean,
    repository: ReaderLibraryDataSource,
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    /** The voice for one article; the app's may go on speaking after the reader closes. */
    speechFactory: (ReaderDocument) -> ReaderSpeech,
    /** Registers a system back handler; shared code has none of its own. */
    backHandler: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenOriginal: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    /** Opens with «Reading view» shown, for previews. */
    initialSettingsVisible: Boolean = false,
    initialSnapshot: ReaderSnapshot? = null,
) {
    var library by remember(isPrivate) { mutableStateOf(ReaderLibraryState()) }
    var activeDocument by remember(result, initialSnapshot) {
        mutableStateOf(initialSnapshot?.document ?: (result as? ReaderExtractionResult.Success)?.document)
    }
    var activeSnapshot by remember(initialSnapshot) { mutableStateOf(initialSnapshot) }
    var libraryVisible by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(initialSettingsVisible) }
    var libraryLoaded by remember(isPrivate) { mutableStateOf(isPrivate) }
    var sessionSettings by remember(library.settings, isPrivate) {
        mutableStateOf(library.settings)
    }
    val browserDark = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
    val colors = style.palette(sessionSettings.theme, browserDark)
    // Offline copies are never shown in private mode; elsewhere they stay reachable even when
    // the current page is still loading or could not be prepared.
    val showLibrary: (() -> Unit)? = if (isPrivate) {
        null
    } else {
        {
            settingsVisible = false
            libraryVisible = true
        }
    }
    LaunchedEffect(result, isPrivate) {
        libraryLoaded = false
        repository.load(isPrivate) { loaded ->
            library = loaded
            libraryLoaded = true
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag(ReaderStudioTestTags.Screen),
        color = colors.background,
        contentColor = colors.content,
    ) {
        val settingsOverlayVisible = settingsVisible && activeDocument != null && !libraryVisible
        Column(modifier = Modifier.safeDrawingPadding()) {
            ReaderStudioHeader(
                resources = resources,
                style = style,
                colors = colors,
                document = activeDocument,
                settingsAvailable = activeDocument != null && !libraryVisible,
                libraryVisible = libraryVisible,
                onShowLibrary = showLibrary,
                onSettings = { settingsVisible = !settingsVisible },
                onShowArticle = { libraryVisible = false },
                onDismiss = onDismiss,
                modifier = Modifier.clearSemanticsWhen(settingsOverlayVisible),
            )
            if (libraryVisible && !isPrivate) {
                ReaderLibraryContent(
                    resources = resources,
                    snapshots = library.snapshots,
                    progressByUrl = library.progressByUrl,
                    colors = colors,
                    maxWidth = style.maxArticleWidth,
                    onOpen = { snapshot ->
                        activeSnapshot = snapshot
                        activeDocument = snapshot.document
                        libraryVisible = false
                    },
                    onDelete = { snapshot ->
                        if (activeSnapshot?.id == snapshot.id) activeSnapshot = null
                        repository.deleteSnapshot(snapshot.id, isPrivate = false) { updated ->
                            library = updated
                        }
                    },
                )
            } else {
                when {
                    result == null && activeDocument == null ->
                        ReaderLoading(resources, colors, onShowLibrary = showLibrary)
                    result is ReaderExtractionResult.Failure && activeDocument == null ->
                        ReaderError(
                            resources,
                            result.reason,
                            colors,
                            style.maxSheetWidth,
                            onRetry,
                            onOpenOriginal = { onOpenOriginal(sourceUrl) },
                            onShowLibrary = showLibrary,
                        )
                    activeDocument != null -> ReaderArticle(
                        document = checkNotNull(activeDocument),
                        snapshotProgress = activeSnapshot?.progress,
                        isPrivate = isPrivate,
                        settings = sessionSettings,
                        library = library,
                        libraryLoaded = libraryLoaded,
                        repository = repository,
                        resources = resources,
                        style = style,
                        browserDark = browserDark,
                        speechFactory = speechFactory,
                        colors = colors,
                        settingsVisible = settingsVisible,
                        onSettingsDismiss = { settingsVisible = false },
                        onSettingsChanged = { settings ->
                            sessionSettings = settings
                            if (!isPrivate) {
                                repository.updateSettings(
                                    settings,
                                    isPrivate = false,
                                ) { updated ->
                                    library = updated
                                }
                            }
                        },
                        onLibraryChanged = { updatedLibrary ->
                            library = updatedLibrary
                            activeSnapshot = library.snapshots.firstOrNull {
                                it.document.sourceUrl == activeDocument?.sourceUrl
                            }
                        },
                        onShowLibrary = { showLibrary?.invoke() },
                        onOpenOriginal = {
                            onOpenOriginal(activeDocument?.sourceUrl ?: sourceUrl)
                        },
                        onOpenLink = onOpenLink,
                    )
                }
            }
        }
    }
    backHandler(settingsVisible || libraryVisible) {
        if (settingsVisible) settingsVisible = false else libraryVisible = false
    }
}

private const val DARK_LUMINANCE = 0.5f

/**
 * The site and how long the article takes to read on the left, «Aa» for the reading view and
 * close on the right (board W-Reader).
 */
@Composable
private fun ReaderStudioHeader(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    colors: ReaderPalette,
    document: ReaderDocument?,
    settingsAvailable: Boolean,
    libraryVisible: Boolean,
    /** Opens the offline articles; null in private mode. */
    onShowLibrary: (() -> Unit)?,
    onSettings: () -> Unit,
    onShowArticle: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(style.headerPadding),
        horizontalArrangement = Arrangement.spacedBy(style.headerGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (document != null && style.articleSiteLine) {
            Spacer(Modifier.weight(1f))
        } else if (document != null) {
            Box(
                modifier = Modifier
                    .size(style.siteGemSize)
                    .background(colors.accent, style.siteGemShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = document.siteName.trim().take(1).uppercase(),
                    color = colors.onAccent,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = document.siteName + " · " + resources.text(
                    ReaderStudioLabel.ReadingTime,
                    remember(document) {
                        ReaderLibraryRules.readingMinutes(document.speechText)
                    },
                ),
                modifier = Modifier.weight(1f),
                color = colors.muted,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text(
                text = resources.text(ReaderStudioLabel.Title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        if (libraryVisible && document != null) {
            TextButton(onClick = onShowArticle) {
                Text(resources.text(ReaderStudioLabel.Article), color = colors.content)
            }
        }
        if (onShowLibrary != null && !libraryVisible) {
            IconButton(
                onClick = onShowLibrary,
                modifier = Modifier.testTag(ReaderStudioTestTags.HeaderLibrary),
                colors = IconButtonDefaults.iconButtonColors(containerColor = colors.card),
            ) {
                resources.icon(
                    icon = ReaderStudioIcon.Library,
                    modifier = Modifier.size(style.iconSize),
                    contentDescription = resources.text(ReaderStudioLabel.OfflineLibrary),
                )
            }
        }
        if (settingsAvailable) {
            val settingsDescription = resources.text(ReaderStudioLabel.ReadingSettings)
            IconButton(
                onClick = onSettings,
                modifier = Modifier
                    .testTag(ReaderStudioTestTags.SettingsButton)
                    .semantics { contentDescription = settingsDescription },
                colors = IconButtonDefaults.iconButtonColors(containerColor = colors.card),
            ) {
                Text(
                    text = "Aa",
                    modifier = Modifier.clearAndSetSemantics { },
                    fontFamily = style.serifFontFamily,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            colors = IconButtonDefaults.iconButtonColors(containerColor = colors.card),
        ) {
            Icon(
                VolaIcons.Close,
                contentDescription = resources.text(ReaderStudioLabel.Close),
            )
        }
    }
}

@Composable
private fun ReaderLoading(
    resources: ReaderStudioResources,
    colors: ReaderPalette,
    onShowLibrary: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(ReaderStudioTestTags.Loading),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = colors.accent)
            Spacer(Modifier.height(16.dp))
            Text(resources.text(ReaderStudioLabel.Extracting))
            if (onShowLibrary != null) ReaderStateLibraryButton(resources, onShowLibrary)
        }
    }
}

@Composable
private fun ReaderError(
    resources: ReaderStudioResources,
    failure: ReaderExtractionFailure,
    colors: ReaderPalette,
    maxWidth: Dp,
    onRetry: () -> Unit,
    onOpenOriginal: () -> Unit,
    onShowLibrary: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag(ReaderStudioTestTags.Error),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = maxWidth),
            shape = SharedUiTokens.errorCardShape,
            color = colors.card,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    resources.text(ReaderStudioLabel.ExtractionFailedTitle),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    resources.text(
                        when (failure) {
                            ReaderExtractionFailure.UnsupportedPage ->
                                ReaderStudioLabel.ExtractionUnsupported
                            ReaderExtractionFailure.EmptyArticle -> ReaderStudioLabel.ExtractionEmpty
                            ReaderExtractionFailure.InvalidResponse ->
                                ReaderStudioLabel.ExtractionInvalid
                        },
                    ),
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onOpenOriginal) {
                        Text(resources.text(ReaderStudioLabel.Original))
                    }
                    Button(onClick = onRetry) {
                        Text(resources.text(ReaderStudioLabel.Retry))
                    }
                }
                if (onShowLibrary != null) ReaderStateLibraryButton(resources, onShowLibrary)
            }
        }
    }
}

/** «Offline articles» under the loading and error states, so saved copies stay reachable. */
@Composable
private fun ReaderStateLibraryButton(
    resources: ReaderStudioResources,
    onShowLibrary: () -> Unit,
) {
    TextButton(
        onClick = onShowLibrary,
        modifier = Modifier.testTag(ReaderStudioTestTags.StateLibrary),
    ) {
        Text(resources.text(ReaderStudioLabel.OfflineLibrary))
    }
}

@Composable
private fun ReaderArticle(
    document: ReaderDocument,
    snapshotProgress: Float?,
    isPrivate: Boolean,
    settings: ReaderSettings,
    library: ReaderLibraryState,
    libraryLoaded: Boolean,
    repository: ReaderLibraryDataSource,
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    browserDark: Boolean,
    speechFactory: (ReaderDocument) -> ReaderSpeech,
    colors: ReaderPalette,
    settingsVisible: Boolean,
    onSettingsDismiss: () -> Unit,
    onSettingsChanged: (ReaderSettings) -> Unit,
    onLibraryChanged: (ReaderLibraryState) -> Unit,
    onShowLibrary: () -> Unit,
    onOpenOriginal: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val scrollState = rememberScrollState()
    val speech = remember(document.sourceUrl) { speechFactory(document) }
    var restored by remember(document.sourceUrl) { mutableStateOf(false) }
    val currentLibrary by rememberUpdatedState(library)
    val currentOnLibraryChanged by rememberUpdatedState(onLibraryChanged)
    val currentProgress = { ReaderLibraryRules.progress(scrollState.value, scrollState.maxValue) }
    val fontFamily = style.fontFamily(settings.font)

    DisposableEffect(speech) { onDispose(speech::close) }
    LaunchedEffect(document.sourceUrl, scrollState.maxValue, libraryLoaded) {
        if (restored || !libraryLoaded || scrollState.maxValue <= 0) return@LaunchedEffect
        val savedProgress = ReaderLibraryRules.resumeProgress(
            state = currentLibrary,
            snapshotProgress = snapshotProgress,
            sourceUrl = document.sourceUrl,
        )
        scrollState.scrollTo((scrollState.maxValue * savedProgress).toInt())
        restored = true
    }
    LaunchedEffect(scrollState.isScrollInProgress, restored) {
        if (restored && !scrollState.isScrollInProgress) {
            delay(350)
            val persisted = currentProgress()
            repository.updateProgress(document.sourceUrl, persisted, isPrivate)
            currentOnLibraryChanged(
                ReaderLibraryRules.updateProgress(currentLibrary, document.sourceUrl, persisted, isPrivate),
            )
        }
    }
    DisposableEffect(document.sourceUrl, isPrivate) {
        onDispose {
            if (isPrivate || !restored) return@onDispose
            val finalProgress = currentProgress()
            repository.updateProgress(document.sourceUrl, finalProgress, isPrivate)
            currentOnLibraryChanged(
                ReaderLibraryRules.updateProgress(currentLibrary, document.sourceUrl, finalProgress, isPrivate),
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clearSemanticsWhen(settingsVisible),
        ) {
            LinearProgressIndicator(
                progress = currentProgress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(style.progressHeight)
                    .testTag(ReaderStudioTestTags.Progress),
                color = colors.accent,
                trackColor = colors.card,
                drawStopIndicator = {},
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = style.maxArticleWidth)
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (settings.wideMargins) {
                                style.wideArticlePadding
                            } else {
                                style.articlePadding
                            },
                        )
                        .testTag(ReaderStudioTestTags.Article),
                ) {
                Spacer(Modifier.height(style.articleGap))
                if (style.articleSiteLine) {
                    ReaderSiteLine(document, scrollState, resources, colors)
                    Spacer(Modifier.height(style.articleGap))
                }
                Text(
                    document.title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = style.titleFontSize * settings.fontScale,
                        lineHeight = style.titleLineHeight * settings.fontScale,
                    ),
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.SemiBold,
                )
                document.byline?.takeIf(String::isNotBlank)?.let { author ->
                    Spacer(Modifier.height(style.headerGap))
                    Text(
                        text = author,
                        color = colors.muted,
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = fontFamily,
                    )
                }
                Spacer(Modifier.height(style.articleGap))
                document.blocks.forEach { block ->
                    ReaderBlockContent(
                        block = block,
                        fontScale = settings.fontScale,
                        textAlignment = settings.textAlignment,
                        fontFamily = fontFamily,
                        studioStyle = style,
                        colors = colors,
                        onOpenLink = onOpenLink,
                    )
                }
                Spacer(
                    Modifier
                        .navigationBarsPadding()
                        .height(style.articleGap),
                )
                }
            }
        }
        if (settingsVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { onSettingsDismiss() } },
            )
        }
        AnimatedVisibility(
            visible = settingsVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (style.animationsEnabled) {
                slideInVertically { it } + fadeIn()
            } else {
                fadeIn(tween(durationMillis = style.reducedFadeMillis))
            },
            exit = if (style.animationsEnabled) {
                slideOutVertically { it } + fadeOut()
            } else {
                fadeOut(tween(durationMillis = style.reducedFadeMillis))
            },
        ) {
            ReaderSettingsPanel(
                resources = resources,
                style = style,
                settings = settings,
                browserDark = browserDark,
                isPrivate = isPrivate,
                snapshotCount = library.snapshots.size,
                speechStatus = speech.state.status,
                speechExcerpt = ReaderSpeechRules.currentExcerpt(
                    document.speechText,
                    speech.state.characterOffset,
                ),
                onSettingsChanged = onSettingsChanged,
                onPlay = { speech.play(document.speechText) },
                onPause = speech::pause,
                onStop = speech::stop,
                onSave = {
                    repository.saveSnapshot(document, currentProgress(), isPrivate, onLibraryChanged)
                },
                onShowLibrary = onShowLibrary,
                onOpenOriginal = onOpenOriginal,
            )
        }
    }
}

/**
 * «Reading view» (board W-Reader): listen, the reading theme, text size, the typeface, wide
 * margins, and the offline copy. It sits on the browser's own surface, not the reading theme,
 * so the swatches show each theme as it is.
 */
/** «polar-notes.ru» on the left, «8 min · 5 left» on the right (canvas «Reader»). */
@Composable
private fun ReaderSiteLine(
    document: ReaderDocument,
    scrollState: ScrollState,
    resources: ReaderStudioResources,
    colors: ReaderPalette,
) {
    val total = remember(document) { ReaderLibraryRules.readingMinutes(document.speechText) }
    val left by remember(scrollState, total) {
        derivedStateOf {
            ReaderLibraryRules.minutesLeft(
                total,
                ReaderLibraryRules.progress(scrollState.value, scrollState.maxValue),
            )
        }
    }
    val time = resources.text(ReaderStudioLabel.ReadingTime, total)
    val timeLeft = if (left in 1 until total) resources.text(ReaderStudioLabel.ReadingTimeLeft, left) else null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ReaderStudioTestTags.SiteLine),
        horizontalArrangement = Arrangement.spacedBy(SharedUiTokens.siteLineGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = document.siteName,
            modifier = Modifier.weight(1f),
            color = colors.muted,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = listOfNotNull(time, timeLeft).joinToString(" · "),
            color = colors.muted,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReaderSettingsPanel(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    settings: ReaderSettings,
    browserDark: Boolean,
    isPrivate: Boolean,
    snapshotCount: Int,
    speechStatus: ReaderSpeechStatus,
    speechExcerpt: String,
    onSettingsChanged: (ReaderSettings) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSave: () -> Unit,
    onShowLibrary: () -> Unit,
    onOpenOriginal: () -> Unit,
) {
    val controls = style.controls
    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(style.panelPadding),
            verticalArrangement = Arrangement.spacedBy(style.panelGap),
        ) {
            // The app's panel draws its own handle.
            if (controls == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(style.handleWidth, style.handleHeight)
                        .background(MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    resources.text(ReaderStudioLabel.ReadingView),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                ReaderListenControl(
                    resources = resources,
                    style = style,
                    status = speechStatus,
                    onPlay = onPlay,
                    onPause = onPause,
                    onStop = onStop,
                )
            }
            if (
                speechStatus == ReaderSpeechStatus.Speaking ||
                speechStatus == ReaderSpeechStatus.Paused
            ) {
                Text(
                    speechExcerpt,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // The app's sheet leads with the typeface, as Safari's (canvas screen «ReaderSettings»).
            if (controls == null) {
                ReaderThemeSwatches(
                    resources = resources,
                    style = style,
                    settings = settings,
                    browserDark = browserDark,
                    onSettingsChanged = onSettingsChanged,
                )
                ReaderTextSize(
                    resources = resources,
                    style = style,
                    settings = settings,
                    onSettingsChanged = onSettingsChanged,
                )
                ReaderFontFamilyChoice(
                    resources = resources,
                    style = style,
                    settings = settings,
                    onSettingsChanged = onSettingsChanged,
                )
            } else {
                ReaderFontFamilyChoice(
                    resources = resources,
                    style = style,
                    settings = settings,
                    onSettingsChanged = onSettingsChanged,
                )
                ReaderTextSize(
                    resources = resources,
                    style = style,
                    settings = settings,
                    onSettingsChanged = onSettingsChanged,
                )
                ReaderThemeSwatches(
                    resources = resources,
                    style = style,
                    settings = settings,
                    browserDark = browserDark,
                    onSettingsChanged = onSettingsChanged,
                )
            }
            ReaderWideMargins(
                resources = resources,
                style = style,
                settings = settings,
                onSettingsChanged = onSettingsChanged,
            )
            if (controls != null && !isPrivate) {
                controls.Footnote(
                    resources.text(ReaderStudioLabel.SettingsRemembered),
                    Modifier.fillMaxWidth().testTag(ReaderStudioTestTags.SettingsRemembered),
                )
            }
            if (!isPrivate) {
                Row(horizontalArrangement = Arrangement.spacedBy(style.panelGap)) {
                    FilledTonalButton(
                        onClick = onSave,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = style.buttonHeight)
                            .testTag(ReaderStudioTestTags.Save),
                    ) {
                        resources.icon(
                            icon = ReaderStudioIcon.Download,
                            modifier = Modifier.size(style.iconSize),
                            contentDescription = null,
                        )
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(
                            resources.text(ReaderStudioLabel.SaveOffline),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onShowLibrary,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = style.buttonHeight)
                            .testTag(ReaderStudioTestTags.Library),
                    ) {
                        Text(
                            resources.text(ReaderStudioLabel.OfflineCount, snapshotCount),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            TextButton(
                onClick = onOpenOriginal,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .testTag(ReaderStudioTestTags.Original),
            ) {
                Text(resources.text(ReaderStudioLabel.Original))
            }
            if (isPrivate) {
                Text(
                    resources.text(ReaderStudioLabel.PrivateNotice),
                    modifier = Modifier.testTag(ReaderStudioTestTags.PrivateNotice),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
    val panelPaneTitle = resources.text(ReaderStudioLabel.ReadingSettings)
    val panelModifier = Modifier
        .widthIn(max = style.maxSheetWidth)
        .fillMaxWidth()
        .semantics {
            paneTitle = panelPaneTitle
            isTraversalGroup = true
        }
    if (controls != null) {
        controls.Panel(
            panelModifier.testTag(ReaderStudioTestTags.SettingsPanel),
            content,
        )
        return
    }
    Surface(
        modifier = panelModifier
            .padding(style.panelMargin)
            .testTag(ReaderStudioTestTags.SettingsPanel),
        shape = style.panelShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = style.panelElevation,
        content = content,
    )
}

/** «Listen» until speech starts, then pause or resume and stop. */
@Composable
private fun ReaderListenControl(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    status: ReaderSpeechStatus,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
) {
    val isSpeaking = status == ReaderSpeechStatus.Speaking
    val isPaused = status == ReaderSpeechStatus.Paused
    Row(
        modifier = Modifier.testTag(ReaderStudioTestTags.SpeechTransport),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSpeaking || isPaused) {
            FilledIconButton(
                onClick = if (isSpeaking) onPause else onPlay,
                modifier = Modifier.testTag(
                    if (isSpeaking) {
                        ReaderStudioTestTags.SpeechPause
                    } else {
                        ReaderStudioTestTags.SpeechPlay
                    },
                ),
            ) {
                val description = resources.text(
                    if (isSpeaking) {
                        ReaderStudioLabel.SpeechPause
                    } else {
                        ReaderStudioLabel.SpeechResume
                    },
                )
                if (isSpeaking) {
                    resources.icon(
                        icon = ReaderStudioIcon.Pause,
                        modifier = Modifier.size(style.iconSize),
                        contentDescription = description,
                    )
                } else {
                    Icon(VolaIcons.PlayArrowFilled, contentDescription = description)
                }
            }
            IconButton(
                onClick = onStop,
                modifier = Modifier.testTag(ReaderStudioTestTags.SpeechStop),
            ) {
                resources.icon(
                    icon = ReaderStudioIcon.Stop,
                    modifier = Modifier.size(style.iconSize),
                    contentDescription = resources.text(ReaderStudioLabel.SpeechStop),
                )
            }
        } else {
            FilledTonalButton(
                onClick = onPlay,
                enabled = status == ReaderSpeechStatus.Ready,
                modifier = Modifier.testTag(ReaderStudioTestTags.SpeechPlay),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(
                    VolaIcons.Headphones,
                    contentDescription = null,
                    modifier = Modifier.size(style.iconSize),
                )
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(resources.text(ReaderStudioLabel.Listen))
            }
        }
    }
}

/** Light, Paper and Dark, each drawn in its own colors; the one in use is outlined. */
@Composable
private fun ReaderThemeSwatches(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    settings: ReaderSettings,
    browserDark: Boolean,
    onSettingsChanged: (ReaderSettings) -> Unit,
) {
    val current = settings.theme.resolved(browserDark)
    val controls = style.controls
    if (controls != null) {
        val palettes = READER_SWATCH_THEMES.map { style.palette(it, browserDark) }
        controls.Themes(
            names = READER_SWATCH_THEMES.map { theme -> resources.text(theme.swatchLabel()) },
            backgrounds = palettes.map(ReaderPalette::background),
            contents = palettes.map(ReaderPalette::content),
            sampleFontFamily = style.serifFontFamily,
            selected = READER_SWATCH_THEMES.indexOf(current),
            onSelect = { index -> onSettingsChanged(settings.copy(theme = READER_SWATCH_THEMES[index])) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ReaderStudioTestTags.ThemeSegmented),
        )
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup()
            .testTag(ReaderStudioTestTags.ThemeSegmented),
        horizontalArrangement = Arrangement.spacedBy(style.panelGap),
    ) {
        READER_SWATCH_THEMES.forEach { theme ->
            val palette = style.palette(theme, browserDark)
            val selected = current == theme
            Surface(
                selected = selected,
                onClick = { onSettingsChanged(settings.copy(theme = theme)) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = style.swatchHeight)
                    .semantics { role = Role.RadioButton },
                shape = style.swatchShape,
                color = palette.background,
                contentColor = palette.content,
                border = if (selected) {
                    BorderStroke(style.swatchSelectedBorder, MaterialTheme.colorScheme.primary)
                } else {
                    BorderStroke(Dp.Hairline, MaterialTheme.colorScheme.outlineVariant)
                },
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "Aa",
                        modifier = Modifier.clearAndSetSemantics { },
                        fontFamily = style.serifFontFamily,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        resources.text(theme.swatchLabel()),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun ReaderTheme.swatchLabel(): ReaderStudioLabel = when (this) {
    ReaderTheme.Paper -> ReaderStudioLabel.ThemePaper
    ReaderTheme.Dark -> ReaderStudioLabel.ThemeDark
    ReaderTheme.System,
    ReaderTheme.Light,
    -> ReaderStudioLabel.ThemeLight
}

private val READER_SWATCH_THEMES = listOf(ReaderTheme.Light, ReaderTheme.Paper, ReaderTheme.Dark)
private val READER_FONTS = listOf(ReaderFont.Sans, ReaderFont.Serif, ReaderFont.Mono)

@Composable
private fun ReaderTextSize(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
) {
    val description = resources.text(ReaderStudioLabel.TextSize)
    val range = ReaderLibraryRules.MIN_FONT_SCALE..ReaderLibraryRules.MAX_FONT_SCALE
    val onScale = { scale: Float ->
        if (scale != settings.fontScale) onSettingsChanged(settings.copy(fontScale = scale))
    }
    val controls = style.controls
    if (controls != null) {
        controls.TextSize(
            title = description,
            valueText = resources.text(ReaderStudioLabel.TextSizeValue, (settings.fontScale * 100).roundToInt()),
            value = settings.fontScale,
            onValueChange = onScale,
            valueRange = range,
            steps = ReaderLibraryRules.FONT_SCALE_STEPS,
            sampleFontFamily = style.serifFontFamily,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ReaderStudioTestTags.FontSegmented),
        )
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ReaderStudioTestTags.FontSegmented),
        horizontalArrangement = Arrangement.spacedBy(style.panelGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "A",
            modifier = Modifier.clearAndSetSemantics { },
            fontFamily = style.serifFontFamily,
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = settings.fontScale,
            onValueChange = onScale,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = description },
            valueRange = range,
            steps = ReaderLibraryRules.FONT_SCALE_STEPS,
        )
        Text(
            "A",
            modifier = Modifier.clearAndSetSemantics { },
            fontFamily = style.serifFontFamily,
            style = MaterialTheme.typography.headlineSmall,
        )
    }
}

@Composable
private fun ReaderFontFamilyChoice(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
) {
    val controls = style.controls
    if (controls != null) {
        val names = READER_FONTS.map { font ->
            resources.text(
                when (font) {
                    ReaderFont.Sans -> ReaderStudioLabel.FontSans
                    ReaderFont.Serif -> ReaderStudioLabel.FontSerif
                    ReaderFont.Mono -> ReaderStudioLabel.FontMono
                },
            )
        }
        controls.Choice(
            labels = READER_FONTS.map { "Aa" },
            descriptions = names,
            fontFamilies = READER_FONTS.map(style::fontFamily),
            selected = READER_FONTS.indexOf(settings.font),
            onSelect = { index -> onSettingsChanged(settings.copy(font = READER_FONTS[index])) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ReaderStudioTestTags.FontFamily),
        )
        return
    }
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ReaderStudioTestTags.FontFamily),
    ) {
        // Each typeface shows itself as «Aa»; its name is for TalkBack, so three fit at any text size.
        READER_FONTS.forEachIndexed { index, font ->
            val name = resources.text(
                when (font) {
                    ReaderFont.Sans -> ReaderStudioLabel.FontSans
                    ReaderFont.Serif -> ReaderStudioLabel.FontSerif
                    ReaderFont.Mono -> ReaderStudioLabel.FontMono
                },
            )
            SegmentedButton(
                selected = settings.font == font,
                onClick = { onSettingsChanged(settings.copy(font = font)) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = READER_FONTS.size),
                modifier = Modifier.semantics { contentDescription = name },
                label = {
                    Text(
                        "Aa",
                        modifier = Modifier.clearAndSetSemantics { },
                        fontFamily = style.fontFamily(font),
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

@Composable
private fun ReaderWideMargins(
    resources: ReaderStudioResources,
    style: ReaderStudioStyle,
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
) {
    Surface(
        shape = style.cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = style.buttonHeight)
                .toggleable(
                    value = settings.wideMargins,
                    role = Role.Switch,
                    onValueChange = { onSettingsChanged(settings.copy(wideMargins = it)) },
                )
                .padding(style.cardPadding)
                .testTag(ReaderStudioTestTags.WideMargins),
            horizontalArrangement = Arrangement.spacedBy(style.panelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                VolaIcons.FormatSize,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                resources.text(ReaderStudioLabel.WideMargins),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            val controls = style.controls
            if (controls != null) controls.Switch(settings.wideMargins) else Switch(checked = settings.wideMargins, onCheckedChange = null)
        }
    }
}

@Composable
private fun ReaderBlockContent(
    block: ReaderBlock,
    fontScale: Float,
    textAlignment: ReaderTextAlignment,
    fontFamily: FontFamily,
    studioStyle: ReaderStudioStyle,
    colors: ReaderPalette,
    onOpenLink: (String) -> Unit,
) {
    if (block.kind == ReaderBlockKind.Figure) {
        ReaderFigureBlock(
            block = block,
            fontScale = fontScale,
            fontFamily = fontFamily,
            style = studioStyle,
            colors = colors,
            onOpenLink = onOpenLink,
        )
        return
    }
    val justify = ReaderLibraryRules.shouldJustify(block.kind, textAlignment)
    val style = when (block.kind) {
        ReaderBlockKind.Heading -> MaterialTheme.typography.headlineSmall.copy(
            fontSize = (24 - block.level.coerceAtLeast(1)).sp * fontScale,
            lineHeight = 29.sp * fontScale,
            fontWeight = FontWeight.Bold,
        )
        ReaderBlockKind.Quote -> MaterialTheme.typography.bodyLarge.copy(
            fontSize = 18.sp * fontScale,
            lineHeight = 29.sp * fontScale,
            fontWeight = FontWeight.Medium,
        )
        ReaderBlockKind.ListItem,
        ReaderBlockKind.Paragraph,
        -> MaterialTheme.typography.bodyLarge.copy(
            fontSize = 18.sp * fontScale,
            lineHeight = 29.sp * fontScale,
        )
        // A listing in a fixed-width face, its lines unwrapped and scrolled sideways.
        ReaderBlockKind.Code -> MaterialTheme.typography.bodyMedium.copy(
            fontSize = MaterialTheme.typography.bodyMedium.fontSize * fontScale,
            lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * fontScale,
        )
        ReaderBlockKind.Figure -> MaterialTheme.typography.bodyMedium
    }
    val code = block.kind == ReaderBlockKind.Code
    val boxed = block.kind == ReaderBlockKind.Quote || code
    val prefix = if (block.kind == ReaderBlockKind.ListItem) "•  " else ""
    val renderedText = remember(block.text, block.spans, prefix, colors.accent, colors.card) {
        buildReaderBlockAnnotatedString(
            prefix = prefix,
            text = block.text,
            spans = block.spans,
            colors = colors,
            onOpenLink = onOpenLink,
        )
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (boxed) colors.card else Color.Transparent,
        shape = studioStyle.cardShape,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (boxed) studioStyle.articlePadding else 0.dp,
                    vertical = studioStyle.headerGap,
                ),
        ) {
            Text(
                text = renderedText,
                modifier = when {
                    block.kind == ReaderBlockKind.Heading -> Modifier.semantics { heading() }
                    code -> Modifier.horizontalScroll(rememberScrollState())
                    else -> Modifier
                },
                softWrap = !code,
                style = style.copy(
                    fontFamily = if (code) FontFamily.Monospace else fontFamily,
                    textAlign = if (justify) TextAlign.Justify else TextAlign.Start,
                    hyphens = if (justify) Hyphens.Auto else Hyphens.None,
                ),
            )
            block.links.forEach { link ->
                Surface(
                    onClick = { onOpenLink(link.url) },
                    modifier = Modifier.padding(top = studioStyle.headerGap),
                    color = colors.accent.copy(alpha = 0.12f),
                    contentColor = colors.accent,
                    shape = CircleShape,
                ) {
                    Text(
                        "↗ ${link.label}",
                        modifier = Modifier.padding(studioStyle.cardPadding),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderFigureBlock(
    block: ReaderBlock,
    fontScale: Float,
    fontFamily: FontFamily,
    style: ReaderStudioStyle,
    colors: ReaderPalette,
    onOpenLink: (String) -> Unit,
) {
    val caption = block.imageCaption ?: block.text
    val imageUrl = block.imageUrl
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = style.headerGap),
        color = colors.card,
        shape = style.cardShape,
        onClick = { if (imageUrl != null) onOpenLink(imageUrl) },
        enabled = imageUrl != null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(style.cardPadding),
            verticalArrangement = Arrangement.spacedBy(style.headerGap),
        ) {
            if (caption.isNotBlank()) {
                Text(
                    text = caption,
                    color = colors.content,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize * fontScale,
                        lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * fontScale,
                        fontStyle = FontStyle.Italic,
                    ),
                    fontFamily = fontFamily,
                )
            }
            if (imageUrl != null) {
                Text(
                    text = "↗ ${imageUrl.substringAfter("://").substringBefore('/')}",
                    color = colors.accent,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun buildReaderBlockAnnotatedString(
    prefix: String,
    text: String,
    spans: List<dev.sk2andy.materialbrowser.reader.ReaderInlineSpan>,
    colors: ReaderPalette,
    onOpenLink: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    append(prefix)
    val offset = prefix.length
    append(text)
    spans.forEach { span ->
        val start = offset + span.start.coerceIn(0, text.length)
        val end = offset + span.end.coerceIn(0, text.length)
        if (start >= end) return@forEach
        when (span.style) {
            ReaderSpanStyle.Bold -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
            ReaderSpanStyle.Italic -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
            ReaderSpanStyle.Code -> addStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = colors.card),
                start,
                end,
            )
            ReaderSpanStyle.Link -> {
                val url = span.url ?: return@forEach
                addLink(
                    LinkAnnotation.Clickable(
                        tag = "reader_link",
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = colors.accent,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ),
                        linkInteractionListener = { onOpenLink(url) },
                    ),
                    start = start,
                    end = end,
                )
            }
        }
    }
}

@Composable
private fun ReaderLibraryContent(
    resources: ReaderStudioResources,
    snapshots: List<ReaderSnapshot>,
    progressByUrl: Map<String, Float>,
    colors: ReaderPalette,
    maxWidth: Dp,
    onOpen: (ReaderSnapshot) -> Unit,
    onDelete: (ReaderSnapshot) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(
        modifier = Modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .padding(18.dp),
    ) {
        Text(
            resources.text(ReaderStudioLabel.OfflineLibrary),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(16.dp))
        if (snapshots.isEmpty()) {
            Text(resources.text(ReaderStudioLabel.OfflineEmpty), color = colors.muted)
        }
        snapshots.forEach { snapshot ->
            Surface(
                onClick = { onOpen(snapshot) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                color = colors.card,
                shape = RoundedCornerShape(24.dp),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(snapshot.document.title, fontWeight = FontWeight.Bold, maxLines = 2)
                        Text(snapshot.document.siteName, color = colors.muted)
                        Text(
                            resources.text(
                                ReaderStudioLabel.ProgressPercent,
                                (
                                    progressByUrl[snapshot.document.sourceUrl]
                                        ?: snapshot.progress
                                    ).times(100).toInt(),
                            ),
                            color = colors.muted,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    IconButton(onClick = { onDelete(snapshot) }) {
                        Icon(
                            VolaIcons.Delete,
                            contentDescription = resources.text(ReaderStudioLabel.DeleteSnapshot),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    }
}

private fun Modifier.clearSemanticsWhen(hidden: Boolean): Modifier =
    this then ClearSemanticsWhenElement(hidden)

private data class ClearSemanticsWhenElement(
    val hidden: Boolean,
) : ModifierNodeElement<ClearSemanticsWhenNode>() {
    override fun create() = ClearSemanticsWhenNode(hidden)

    override fun update(node: ClearSemanticsWhenNode) {
        if (node.hidden != hidden) {
            node.hidden = hidden
            node.invalidateSemantics()
        }
    }
}

private class ClearSemanticsWhenNode(var hidden: Boolean) : Modifier.Node(), SemanticsModifierNode {
    override val shouldClearDescendantSemantics: Boolean
        get() = hidden

    override fun SemanticsPropertyReceiver.applySemantics() = Unit
}
