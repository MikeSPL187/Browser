package dev.sk2andy.materialbrowser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Shapes
import dev.sk2andy.materialbrowser.ui.theme.v5.writeSmoothRectPath
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.TabOverviewHeroRules
import dev.sk2andy.materialbrowser.shared.ui.WorkspaceIcons
import dev.sk2andy.materialbrowser.browser.AddressResolver
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.integration.markedSensitive
import dev.sk2andy.materialbrowser.browser.isSynced
import dev.sk2andy.materialbrowser.data.TabDeletionRules
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.VolaV5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.v5.V5OverviewPrivateLock
import dev.sk2andy.materialbrowser.ui.v5.V5ProfileDots
import dev.sk2andy.materialbrowser.ui.v5.V5ProfileDotsRules
import dev.sk2andy.materialbrowser.ui.v5.V5OverviewState
import dev.sk2andy.materialbrowser.ui.v5.V5PromptAction
import dev.sk2andy.materialbrowser.ui.v5.V5PromptRole
import dev.sk2andy.materialbrowser.ui.v5.V5PromptSheet
import dev.sk2andy.materialbrowser.ui.v5.V5OverviewTab
import dev.sk2andy.materialbrowser.ui.v5.V5RecentlyClosedSheet
import dev.sk2andy.materialbrowser.ui.v5.V5TabCard
import dev.sk2andy.materialbrowser.ui.v5.V5TabCardActionsSheet
import dev.sk2andy.materialbrowser.ui.v5.V5TabOverview
import dev.sk2andy.materialbrowser.ui.v5.V5TabOverviewRules

/**
 * The v5 tab overview (V10a) bound to the browser: the profile's tabs, their snapshots and icons,
 * and the same select, close, new tab and «Close all» as the current overview. On the way in the
 * page's snapshot shrinks into its card and on the way out the chosen card grows back into the
 * page, both on the overviewEnter spring (V10b); without a snapshot, or without animations, the
 * overview fades in instead.
 */
@Composable
internal fun BrowserTabOverviewV5(
    controller: BrowserController,
    visible: Boolean,
    onClose: () -> Unit,
    onSelect: (String) -> Unit,
    onNewTab: () -> Unit,
    onEntryHeroStarted: (Boolean) -> Unit,
    onEntryHeroCompleted: () -> Unit,
    /** A new tab straight in private, never an ordinary one turned private (О-2, М-6). */
    onNewPrivateTab: () -> Unit = onNewTab,
    modifier: Modifier = Modifier,
) {
    // The current bar waits for the overview's entry hero before it gets out of the way; the v5
    // hero is drawn inside the overview, above the page, so the bar can go at once.
    LaunchedEffect(visible) {
        if (visible) {
            onEntryHeroStarted(false)
            onEntryHeroCompleted()
        }
    }
    val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_SHELL_LUMINANCE
    val moves = V5Motion.rememberAnimationsEnabled()
    val heroOnEntry = moves && heroPreview(controller, controller.selectedTabId) != null
    AnimatedVisibility(
        visible = visible,
        enter = if (heroOnEntry) {
            EnterTransition.None
        } else if (moves) {
            fadeIn(V5Motion.overviewEnter.spec<Float>()) +
                scaleIn(V5Motion.overviewEnter.spec<Float>(), initialScale = ENTER_SCALE)
        } else {
            fadeIn(V5Motion.reducedFade<Float>())
        },
        exit = fadeOut(if (moves) V5Motion.effects.spec<Float>() else V5Motion.reducedFade<Float>()),
        modifier = modifier,
    ) {
        OverviewContent(controller, visible, darkShell, heroOnEntry, onClose, onSelect, onNewTab, onNewPrivateTab)
    }
}

/** The snapshot a hero can fly: none for private tabs, whose page the overview never shows. */
private fun heroPreview(controller: BrowserController, tabId: String?): ImageBitmap? {
    val tab = controller.activeTabs.firstOrNull { it.id == tabId } ?: return null
    if (tab.isIncognito) return null
    return controller.previews[tab.id]?.takeUnless(Bitmap::isRecycled)?.asImageBitmap()
}

@Composable
private fun OverviewContent(
    controller: BrowserController,
    visible: Boolean,
    darkShell: Boolean,
    heroOnEntry: Boolean,
    onClose: () -> Unit,
    onSelect: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
) {
    val rootView = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val moves = V5Motion.rememberAnimationsEnabled()
    // The hero: 0 is the page filling the overview, 1 is the page in its card.
    val cardBounds = remember { mutableStateMapOf<String, Rect>() }
    var overviewBounds by remember { mutableStateOf(Rect.Zero) }
    var heroTabId by remember { mutableStateOf(if (heroOnEntry) controller.selectedTabId else null) }
    val hero = remember { Animatable(0f) }
    // Set when the card was not laid out in time: the page then fades out where it is.
    var heroFades by remember { mutableStateOf(false) }
    // Set as a card is chosen: until the overview is gone, further taps do nothing.
    var exiting by remember { mutableStateOf(false) }
    var selectJob by remember { mutableStateOf<Job?>(null) }
    val currentVisible by rememberUpdatedState(visible)
    LaunchedEffect(visible) {
        if (!visible) {
            selectJob?.cancel()
            selectJob = null
            return@LaunchedEffect
        }
        if (exiting) {
            // Reopened while the last exit still fades out: show the overview as it is.
            exiting = false
            heroTabId = null
            hero.snapTo(0f)
            return@LaunchedEffect
        }
        val tabId = heroTabId ?: return@LaunchedEffect
        // The page covers the overview until its card is laid out; then it flies into the card.
        // Without a card in time the page fades into the overview instead.
        val landed = withTimeoutOrNull(HERO_TARGET_WAIT_MILLIS) {
            snapshotFlow { cardBounds[tabId] }.filterNotNull().first()
        }
        heroFades = landed == null
        hero.animateTo(1f, if (landed != null) V5Motion.overviewEnter.spec() else V5Motion.effects.spec())
        heroTabId = null
        heroFades = false
    }
    val untitledProfile = stringResource(R.string.v5_profile_untitled)
    val allTabsById by remember(controller) {
        derivedStateOf { controller.tabs.associateBy { it.id } }
    }
    val profileNames by remember(controller, untitledProfile) {
        derivedStateOf {
            controller.profiles.associate { item ->
                item.id to (item.name.ifBlank { null } ?: untitledProfile)
            }
        }
    }
    val unlockedProfiles by remember(controller) {
        derivedStateOf { controller.profiles.filterNot { it.id in controller.lockedProfileIds } }
    }
    val unlockedProfileIds by remember(controller) {
        derivedStateOf { unlockedProfiles.mapTo(hashSetOf()) { it.id } }
    }
    val activeTabsModel by remember(controller, untitledProfile) {
        derivedStateOf {
            controller.activeTabs.map {
                V5OverviewTab(it.id, it.title, it.url, it.isIncognito, it.profileId, profileNames[it.profileId])
            }
        }
    }
    val allTabsModel by remember(controller, untitledProfile) {
        derivedStateOf {
            controller.tabs.map {
                V5OverviewTab(it.id, it.title, it.url, it.isIncognito, it.profileId, profileNames[it.profileId])
            }
        }
    }
    val lockedIds by remember(controller) {
        derivedStateOf {
            controller.tabs.filter(controller.privateTabsLock::hides).mapTo(hashSetOf()) { it.id }
        }
    }
    val hidden: (V5OverviewTab) -> Boolean = remember(lockedIds) { { it.id in lockedIds } }
    val counts by remember(controller, untitledProfile) {
        derivedStateOf { V5TabOverviewRules.counts(activeTabsModel) }
    }
    val lockedPrivate by remember(controller, untitledProfile, hidden) {
        derivedStateOf { V5TabOverviewRules.lockedPrivate(activeTabsModel, hidden) }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var privateSegment by rememberSaveable {
        mutableStateOf(V5TabOverviewRules.initialSegmentIsPrivate(controller.selectedTab.isIncognito, counts))
    }
    DisposableEffect(visible, privateSegment) {
        controller.privateTabsLock.onPrivateOverviewVisibilityChanged(visible && privateSegment)
        onDispose { controller.privateTabsLock.onPrivateOverviewVisibilityChanged(false) }
    }
    // The tabs «Close all» asked about: the ones on screen when it was chosen (О-1).
    var closeAllIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val visibleModel = remember(
        controller.profilesEnabled,
        controller.activeProfileId,
        allTabsModel,
        activeTabsModel,
        unlockedProfileIds,
        privateSegment,
        query,
        hidden,
    ) {
        if (controller.profilesEnabled) {
            V5TabOverviewRules.crossProfileVisibleTabs(
                allTabs = allTabsModel,
                activeProfileId = controller.activeProfileId,
                unlockedProfileIds = unlockedProfileIds,
                privateSegment = privateSegment,
                query = query,
                hidden = hidden,
            )
        } else {
            V5TabOverviewRules.visibleTabs(activeTabsModel, privateSegment, query, hidden)
        }
    }
    val previewCache = remember { HashMap<Bitmap, ImageBitmap>() }
    val faviconCache = remember { HashMap<Bitmap, ImageBitmap>() }
    val activePreviewBitmaps by remember(controller) { derivedStateOf { controller.previews.values.toSet() } }
    val activeFaviconBitmaps by remember(controller) { derivedStateOf { controller.favicons.values.toSet() } }
    SideEffect {
        previewCache.keys.retainAll(activePreviewBitmaps)
        faviconCache.keys.retainAll(activeFaviconBitmaps)
    }
    val cards = visibleModel.mapNotNull { item ->
        val tab = allTabsById[item.id] ?: return@mapNotNull null
        val otherProfile = tab.profileId != controller.activeProfileId
        V5TabCard(
            id = tab.id,
            title = displayTabTitle(tab),
            selected = tab.id == controller.selectedTabId,
            // A private tab's page is not shown in the overview, as in the current one.
            preview = controller.previews[tab.id]?.takeUnless { tab.isIncognito || it.isRecycled }?.let { bitmap ->
                previewCache.getOrPut(bitmap) { bitmap.asImageBitmap() }
            },
            favicon = controller.favicons[tab.id]?.takeUnless(Bitmap::isRecycled)?.let { bitmap ->
                faviconCache.getOrPut(bitmap) { bitmap.asImageBitmap() }
            },
            closable = TabDeletionRules.canDelete(tab),
            profileBadge = item.profileName.takeIf { otherProfile },
        )
    }
    // Closed tabs and other segments leave no bounds behind for a hero to fly to.
    val cardIds = cards.mapTo(hashSetOf()) { it.id }
    SideEffect { cardBounds.keys.filter { it !in cardIds }.forEach { cardBounds.remove(it) } }
    // The profile's tab groups (V12a): the same groups the data keeps, in their order.
    val groups = controller.tabStackController.activeStacks.map { it.v5Group() }
    var groupSheet by remember { mutableStateOf<TabGroupSheetTarget?>(null) }
    var cardActionsTabId by remember { mutableStateOf<String?>(null) }
    var moveToProfileTabId by remember { mutableStateOf<String?>(null) }
    var recentlyClosedVisible by remember { mutableStateOf(false) }
    var profileSheet by remember { mutableStateOf(false) }
    val profile = controller.profiles.firstOrNull { it.id == controller.activeProfileId }
    // The profiles the bar pages through, in the sheet's order (canvas «Overview»: dots on the chip).
    val profileIds = V5ProfileRules.order(controller.profiles).map { it.id }
    val profileDots = V5ProfileDots(profileIds.size, profileIds.indexOf(controller.activeProfileId))
        .takeIf { controller.profilesEnabled && it.count > 1 && it.active >= 0 }
    VolaV5Theme(dark = darkShell, privateBrowsing = privateSegment) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { overviewBounds = it.boundsInRoot() }) {
            V5TabOverview(
                state = V5OverviewState(
                    cards = cards,
                    privateSegment = privateSegment,
                    counts = counts,
                    query = query,
                    profileLabel = profile?.name?.ifBlank { null } ?: stringResource(R.string.v5_profile_untitled),
                    profileIcon = profile?.let { WorkspaceIcons.vector(it.emoji) },
                    groups = groups,
                    canOpenPrivate = controller.canOpenLinkInPrivate,
                    privateLock = V5OverviewPrivateLock(
                        count = counts.private,
                        unlockAvailable = controller.isProfileProtectionSupported,
                    ).takeIf { lockedPrivate > 0 },
                    profileDots = profileDots,
                ),
                // A locked profile asks to be opened first, as from the profiles sheet.
                onProfileStep = profileDots?.let { dots ->
                    { step ->
                        V5ProfileDotsRules.target(dots, step)?.let { index ->
                            if (!exiting) controller.requestProfileSelection(profileIds[index]) {}
                        }
                    }
                },
                onUnlockPrivate = controller.privateTabsLock::unlock,
                onCloseAllPrivate = { if (!exiting) controller.closeAllPrivateTabs() },
                onQueryChange = { query = it },
                onSegmentChange = { privateSegment = it },
                // The browser's select hands the card's snapshot over to the page until it draws; first
                // the card grows back into the page.
                onSelect = select@{ tabId ->
                    if (exiting) return@select
                    val targetTab = allTabsById[tabId]
                    if (targetTab != null && targetTab.profileId != controller.activeProfileId) {
                        exiting = true
                        if (controller.selectProfile(targetTab.profileId)) {
                            onSelect(tabId)
                        }
                        onClose()
                        return@select
                    }
                    exiting = true
                    if (moves && heroTabId == null &&
                        heroPreview(controller, tabId) != null && cardBounds[tabId] != null
                    ) {
                        selectJob?.cancel()
                        selectJob = scope.launch {
                            hero.snapTo(1f)
                            heroTabId = tabId
                            hero.animateTo(0f, V5Motion.overviewEnter.spec())
                            if (currentVisible) {
                                onSelect(tabId)
                                onClose()
                            }
                        }
                    } else {
                        onSelect(tabId)
                        onClose()
                    }
                },
                onClose = { tabId -> if (!exiting) controller.closeTabFromUser(tabId) },
                // The overview stays open when no new tab comes (a blank one is reused), so this
                // does not mark the exit.
                onNewTab = {
                    if (!exiting) {
                        // Checked before the tab is made: a refusal after it would leave an ordinary tab.
                        when {
                            !privateSegment -> onNewTab()
                            controller.canOpenLinkInPrivate -> onNewPrivateTab()
                        }
                    }
                },
                onDone = {
                    if (!exiting) {
                        exiting = true
                        onClose()
                    }
                },
                onCloseAll = {
                    if (!exiting) closeAllIds = V5TabOverviewRules.closeAllIds(cards)
                },
                onCloseRefused = { V5Feedback.show(context, R.string.v5_overview_pinned_stays) },
                modifier = Modifier.graphicsLayer { alpha = if (heroTabId != null) hero.value.coerceIn(0f, 1f) else 1f },
                // Written only when a card moved: a layout pass without a change writes nothing (О-8).
                onCardBounds = { id, bounds -> if (cardBounds[id] != bounds) cardBounds[id] = bounds },
                heroCardId = heroTabId,
                onToggleGroup = { id -> if (!exiting) controller.tabStackController.toggleCollapsed(id) },
                onCardLongPress = { id -> if (!exiting) cardActionsTabId = id },
                onGroupLongPress = { id -> if (!exiting) groupSheet = TabGroupSheetTarget.Edit(id) },
                onProfiles = { if (!exiting) profileSheet = true }.takeIf { controller.profilesEnabled },
                onRecentlyClosed = { if (!exiting) recentlyClosedVisible = true },
            )
            val heroId = heroTabId
            val heroBitmap = heroId?.let { heroPreview(controller, it) }
            if (heroBitmap != null) {
                OverviewHero(
                    bitmap = heroBitmap,
                    from = overviewBounds,
                    to = if (heroFades) null else cardBounds[heroId],
                    previewTopInsetPx = controller.previewTopInsetPx(heroId),
                    progress = { hero.value },
                )
            }
            val actionTab = cardActionsTabId?.let(allTabsById::get)
            val canMoveActionTabToProfile = actionTab != null &&
                controller.profilesEnabled &&
                unlockedProfiles.any { candidate ->
                    candidate.id != actionTab.profileId &&
                        (!actionTab.isIncognito || !candidate.isSynced)
                }
            val actionTabInActiveProfile = actionTab?.profileId == controller.activeProfileId
            val copyUrlLabel = stringResource(R.string.v5_tab_action_copy_url)
            V5TabCardActionsSheet(
                visible = actionTab != null,
                title = if (actionTab != null) displayTabTitle(actionTab) else "",
                subtitle = actionTab?.url?.takeUnless { it == BLANK_URL }?.let(AddressResolver::displayText),
                isPinned = actionTab?.isPinned == true,
                canMoveToGroup = actionTabInActiveProfile,
                canPin = actionTab != null && actionTabInActiveProfile && !actionTab.isIncognito,
                canMoveToProfile = canMoveActionTabToProfile,
                canCopyUrl = actionTab != null && actionTab.url != BLANK_URL,
                canDuplicate = actionTab != null && actionTab.url != BLANK_URL,
                onMoveToGroup = {
                    val id = actionTab?.id ?: return@V5TabCardActionsSheet
                    groupSheet = TabGroupSheetTarget.Move(id)
                },
                onTogglePin = {
                    val tab = actionTab ?: return@V5TabCardActionsSheet
                    if (controller.tabOrder.setPinned(tab.id, !tab.isPinned)) {
                        rootView.performV5Haptic(V5Haptic.Confirm)
                    }
                },
                onMoveToProfile = {
                    val id = actionTab?.id ?: return@V5TabCardActionsSheet
                    moveToProfileTabId = id
                },
                onCopyUrl = {
                    val tab = actionTab ?: return@V5TabCardActionsSheet
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(copyUrlLabel, tab.url).markedSensitive(tab.isIncognito))
                    V5Feedback.show(context, R.string.v5_tab_url_copied)
                },
                onDuplicate = {
                    val tab = actionTab ?: return@V5TabCardActionsSheet
                    if (tab.profileId != controller.activeProfileId && !controller.selectProfile(tab.profileId)) {
                        return@V5TabCardActionsSheet
                    }
                    if (tab.id != controller.selectedTabId) {
                        controller.selectTab(tab.id)
                    }
                    if (controller.selectedTabId == tab.id && controller.duplicateSelectedTab() != null) {
                        rootView.performV5Haptic(V5Haptic.Confirm)
                    }
                },
                onDismiss = { cardActionsTabId = null },
            )
            val moveProfileTab = moveToProfileTabId?.let(allTabsById::get)
            if (moveProfileTab != null) {
                MoveTabToProfileDialog(
                    tab = moveProfileTab,
                    profiles = unlockedProfiles,
                    onMove = { destinationProfileId ->
                        controller.moveTabToProfile(moveProfileTab.id, destinationProfileId)
                        moveToProfileTabId = null
                    },
                    onDismiss = { moveToProfileTabId = null },
                )
            }
            V5RecentlyClosedSheet(
                visible = recentlyClosedVisible,
                entries = controller.closedTabsHistory.entriesForProfile(controller.activeProfileId),
                onReopen = { record ->
                    val previousSelectedId = controller.selectedTabId
                    val newTabId = controller.createTab(initialUrl = record.url, isIncognito = false)
                    if (newTabId != previousSelectedId) {
                        controller.closedTabsHistory.remove(record.id)
                        exiting = true
                        onSelect(newTabId)
                        onClose()
                    }
                },
                onClear = { controller.closedTabsHistory.clearProfile(controller.activeProfileId) },
                onDismiss = { recentlyClosedVisible = false },
            )
            BrowserTabGroupSheetsV5(controller, groupSheet, onTargetChange = { groupSheet = it })
            BrowserProfileSheetV5(controller, visible = profileSheet, onDismiss = { profileSheet = false })
        }
    }
    // «Close all tabs» asks first, in red as an action that removes, and closes what it counted: the
    // segment's cards in front (О-1). The title keeps its count while the sheet lowers, so it never
    // reads «Close 0 tabs»; the pinned-tabs note shows only where pinned tabs stay.
    var shownCount by remember { mutableIntStateOf(1) }
    LaunchedEffect(closeAllIds.size) {
        if (closeAllIds.isNotEmpty()) shownCount = closeAllIds.size
    }
    val pinnedStay = cards.any { !it.closable }
    VolaV5Theme(dark = darkShell, privateBrowsing = privateSegment) {
        V5PromptSheet(
            visible = closeAllIds.isNotEmpty(),
            title = pluralStringResource(R.plurals.close_all_tabs_title, shownCount, shownCount),
            message = stringResource(R.string.close_all_tabs_pinned_supporting_text).takeIf { pinnedStay },
            actions = listOf(
                V5PromptAction(
                    label = stringResource(R.string.action_close_all_tabs),
                    role = V5PromptRole.Destructive,
                    onClick = {
                        val ids = closeAllIds
                        closeAllIds = emptyList()
                        ids.forEach(controller::closeTab)
                        if (ids.isNotEmpty()) rootView.performConfirmHaptic()
                    },
                ),
            ),
            onDismiss = { closeAllIds = emptyList() },
        )
    }
}

/**
 * The page's snapshot between the whole overview ([from]) and its card ([to]), both in root
 * coordinates; the corners round into the card's as it lands. Until the card is laid out, or the
 * overview itself, the page fills the overview and only fades with [progress].
 */
@Composable
private fun OverviewHero(
    bitmap: ImageBitmap,
    from: Rect,
    to: Rect?,
    previewTopInsetPx: Int,
    progress: () -> Float,
) {
    val clipPath = remember { Path() }
    val currentFrom by rememberUpdatedState(from)
    val currentTo by rememberUpdatedState(to)
    val currentTopInsetPx by rememberUpdatedState(previewTopInsetPx)
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.FillWidth,
        alignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val travel = progress().coerceIn(0f, 1f)
                val source = currentFrom
                val target = currentTo
                val topInset = TabOverviewHeroRules.interpolatedTopInsetPx(currentTopInsetPx, travel)
                if (target != null && source != Rect.Zero && source.width > 0f && source.height > 0f) {
                    val currentWidth = source.width + (target.width - source.width) * travel
                    val scale = (currentWidth / source.width).coerceAtLeast(MIN_HERO_SCALE)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = scale
                    scaleY = scale
                    translationX = (target.left - source.left) * travel
                    translationY = (target.top - source.top) * travel + topInset
                    clip = false
                    alpha = 1f
                } else {
                    transformOrigin = TransformOrigin.Center
                    scaleX = 1f
                    scaleY = 1f
                    translationX = 0f
                    translationY = topInset
                    clip = false
                    alpha = 1f - travel
                }
            }
            .drawWithContent {
                val travel = progress().coerceIn(0f, 1f)
                val source = currentFrom
                val target = currentTo
                if (target != null && source != Rect.Zero && source.width > 0f && source.height > 0f && travel > 0f) {
                    val currentWidth = source.width + (target.width - source.width) * travel
                    val currentHeight = TabOverviewHeroRules.interpolatedVisibleHeightPx(
                        sourceHeightPx = source.height,
                        targetHeightPx = target.height,
                        previewTopInsetPx = currentTopInsetPx,
                        travel = travel,
                    )
                    val scale = (currentWidth / source.width).coerceAtLeast(MIN_HERO_SCALE)
                    val visibleHeight = (currentHeight / scale).coerceIn(0f, size.height)
                    val radiusPx = (V5Shapes.radiusM.toPx() * travel / scale).coerceAtLeast(0f)
                    writeSmoothRectPath(
                        path = clipPath,
                        size = Size(size.width, visibleHeight),
                        topLeft = radiusPx,
                        topRight = radiusPx,
                        bottomRight = radiusPx,
                        bottomLeft = radiusPx,
                    )
                    clipPath(clipPath) {
                        this@drawWithContent.drawContent()
                    }
                } else {
                    drawContent()
                }
            },
    )
}

private const val MIN_HERO_SCALE = 0.001f

/** How long the hero waits for its card to be laid out before the overview just shows. */
private const val HERO_TARGET_WAIT_MILLIS = 300L

/** Below this background luminance the current theme is dark. */
private const val DARK_SHELL_LUMINANCE = 0.5f

/** Cards grow into place from this scale (system-v5.md, section 7, overviewEnter). */
private const val ENTER_SCALE = 0.92f
