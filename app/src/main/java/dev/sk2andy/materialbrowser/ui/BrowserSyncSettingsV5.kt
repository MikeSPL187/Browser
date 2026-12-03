package dev.sk2andy.materialbrowser.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.transfer.AndroidLocalTransferPort
import dev.sk2andy.materialbrowser.browser.transfer.LocalTransferViewfinder
import dev.sk2andy.materialbrowser.browser.transfer.applyTransfer
import dev.sk2andy.materialbrowser.browser.transfer.localTransferDeviceName
import dev.sk2andy.materialbrowser.browser.transfer.localTransferPayload
import dev.sk2andy.materialbrowser.browser.transfer.localTransferQrBitmap
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferFailure
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferHandle
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferMergeRules
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferOfferState
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayload
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayloadCodec
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferReceiveResult
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SyncColors
import dev.sk2andy.materialbrowser.ui.v5.V5SyncConfirmSheet
import dev.sk2andy.materialbrowser.ui.v5.V5SyncConfirmState
import dev.sk2andy.materialbrowser.ui.v5.V5SyncDone
import dev.sk2andy.materialbrowser.ui.v5.V5SyncDoneActions
import dev.sk2andy.materialbrowser.ui.v5.V5SyncDoneState
import dev.sk2andy.materialbrowser.ui.v5.V5SyncScan
import dev.sk2andy.materialbrowser.ui.v5.V5SyncScanAction
import dev.sk2andy.materialbrowser.ui.v5.V5SyncScanStatus
import dev.sk2andy.materialbrowser.ui.v5.V5SyncServerActions
import dev.sk2andy.materialbrowser.ui.v5.V5SyncSettings
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavDeleteFailedSheet
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavDisconnectSheet
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavError
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavPhraseMismatch
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavStartOverPhrasePage
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavStartOverSheet
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncConnectResult
import dev.sk2andy.materialbrowser.ui.v5.V5SyncShowCode
import dev.sk2andy.materialbrowser.ui.v5.V5SyncShowState

/*
 * Settings → Sync in v5 (V26 and V27, canvas «ф» and «х») bound to the local transfer — show a
 * code, scan one, confirm, done — and to the own server (BrowserRemoteSyncV5.kt), which replaces
 * the sync server of the current interface in v5 (owner's decision 17.10). The requirements of the transfer's
 * security review hold here: the code's screen is FLAG_SECURE and has no «Copy», a received
 * transfer lands only after «Accept», tabs arrive unloaded, and every offer or receive is
 * cancelled when its screen goes.
 */

@Composable
internal fun BrowserSyncSettingsV5(
    controller: BrowserController,
    onBack: () -> Unit,
    onOpenTabOverview: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    /** Opens another device's tab as a new ordinary tab and leaves Settings. */
    onOpenUrl: (String) -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf(BrowserSyncRules.Page.Main) }
    val remote = rememberBrowserRemoteSync(controller)
    val form = remember { BrowserRemoteSyncForm() }
    var deviceId by rememberRemoteSyncDeviceId()
    var mismatchHost by rememberSaveable { mutableStateOf("") }
    var disconnectAsked by remember { mutableStateOf(false) }
    var startOverAsked by remember { mutableStateOf(false) }
    var startOverAttempt by remember { mutableStateOf(0) }
    var mismatchStartingOver by remember { mutableStateOf(false) }
    var startOverPhrase by remember { mutableStateOf("") }
    var startOverPhraseRepeat by remember { mutableStateOf("") }
    var startOverConnecting by remember { mutableStateOf(false) }
    var startOverError by remember { mutableStateOf<V5WebDavError?>(null) }
    var deleteFailedHost by remember { mutableStateOf<String?>(null) }
    var sent by rememberSaveable { mutableStateOf(false) }
    var done by remember { mutableStateOf<BrowserSyncRules.Applied?>(null) }
    var undoFailed by remember { mutableStateOf(false) }
    val toMain = { page = BrowserSyncRules.Page.Main }
    when (page) {
        BrowserSyncRules.Page.Main -> V5SyncSettings(
            sent = sent,
            server = remote.server,
            serverActions = V5SyncServerActions(
                onConnect = { page = BrowserSyncRules.Page.Connect },
                onSyncNow = remote.port::syncNow,
                onOpenDevice = { id ->
                    deviceId = id
                    page = BrowserSyncRules.Page.Device
                },
                onDisconnect = { disconnectAsked = true },
                onStartOver = {
                    startOverPhrase = ""
                    startOverPhraseRepeat = ""
                    startOverError = null
                    startOverConnecting = false
                    page = BrowserSyncRules.Page.StartOverPhrase
                },
                onResetSync = {
                    remote.port.disconnect(deleteServerData = false) {}
                },
            ),
            onBack = onBack,
            onShowCode = {
                sent = false
                page = BrowserSyncRules.Page.Show
            },
            onScanCode = {
                sent = false
                page = BrowserSyncRules.Page.Scan
            },
        )
        BrowserSyncRules.Page.Connect -> {
            BackHandler(onBack = toMain)
            BrowserRemoteSyncConnect(
                sync = remote,
                form = form,
                onBack = toMain,
                onConnected = toMain,
                onMismatch = { host ->
                    mismatchHost = host
                    page = BrowserSyncRules.Page.Mismatch
                },
            )
        }
        BrowserSyncRules.Page.Mismatch -> {
            val retry = {
                startOverAttempt++
                mismatchStartingOver = false
                page = BrowserSyncRules.Page.Connect
            }
            BackHandler(onBack = retry)
            V5WebDavPhraseMismatch(
                host = mismatchHost,
                onRetry = retry,
                onStartOver = { if (!mismatchStartingOver) startOverAsked = true },
                busy = mismatchStartingOver,
            )
        }
        BrowserSyncRules.Page.StartOverPhrase -> {
            val cancelStartOver = {
                startOverAttempt++
                startOverPhrase = ""
                startOverPhraseRepeat = ""
                startOverConnecting = false
                startOverError = null
                toMain()
            }
            BackHandler(onBack = cancelStartOver)
            V5WebDavStartOverPhrasePage(
                host = remote.state.server.orEmpty(),
                phrase = startOverPhrase,
                phraseRepeat = startOverPhraseRepeat,
                connecting = startOverConnecting,
                error = startOverError,
                onPhrase = {
                    startOverPhrase = it
                    startOverError = null
                },
                onPhraseRepeat = {
                    startOverPhraseRepeat = it
                    startOverError = null
                },
                onBack = cancelStartOver,
                onConfirm = {
                    val attempt = ++startOverAttempt
                    val confirmedPhrase = startOverPhrase
                    startOverConnecting = true
                    startOverError = null
                    remote.port.startOver(confirmedPhrase) { result ->
                        if (attempt != startOverAttempt) return@startOver
                        startOverConnecting = false
                        when (result) {
                            RemoteSyncConnectResult.Connected -> {
                                startOverPhrase = ""
                                startOverPhraseRepeat = ""
                                toMain()
                            }
                            is RemoteSyncConnectResult.Failed -> {
                                startOverError = BrowserRemoteSyncRules.error(result.reason)
                            }
                        }
                    }
                },
            )
        }
        BrowserSyncRules.Page.Device -> {
            BackHandler(onBack = toMain)
            BrowserRemoteSyncDevice(remote, deviceId.orEmpty(), onBack = toMain, onOpenUrl = onOpenUrl)
        }
        BrowserSyncRules.Page.Show -> {
            BackHandler(onBack = toMain)
            SyncShowCode(controller, onBack = toMain) {
                sent = true
                page = BrowserSyncRules.Page.Main
            }
        }
        BrowserSyncRules.Page.Scan -> {
            BackHandler(onBack = toMain)
            SyncScan(controller, onClose = toMain) { result ->
                done = result
                undoFailed = false
                page = BrowserSyncRules.Page.Done
            }
        }
        BrowserSyncRules.Page.Done -> {
            val applied = done
            if (applied == null) {
                // The result does not outlive the process; the page it was on goes with it.
                LaunchedEffect(Unit) { toMain() }
            } else {
                val finish = {
                    done = null
                    undoFailed = false
                    toMain()
                }
                BackHandler(onBack = finish)
                V5SyncDone(
                    state = applied.state.copy(undoFailed = undoFailed),
                    actions = V5SyncDoneActions(
                        // The tabs came as one group of the tab overview; the bookmarks into Favorites.
                        onOpenGroup = {
                            finish()
                            onOpenTabOverview()
                        },
                        onOpenFavorites = {
                            finish()
                            onOpenFavorites()
                        },
                        onDone = finish,
                        // A failed undo stays on the page and says so; the button goes, as trying
                        // again would meet the same favorites.
                        onUndo = if (undoFailed) null else {
                            { if (applied.undo()) finish() else undoFailed = true }
                        },
                    ),
                )
            }
        }
    }
    // «Disconnect» keeps the server's data unless asked; «Start over» deletes it for every device.
    V5WebDavDisconnectSheet(
        visible = disconnectAsked,
        host = remote.state.server.orEmpty(),
        onDisconnect = {
            disconnectAsked = false
            remote.port.disconnect(deleteServerData = false) {}
        },
        onDisconnectAndDelete = {
            disconnectAsked = false
            val host = remote.state.server.orEmpty()
            remote.port.disconnect(deleteServerData = true) { deleted -> if (!deleted) deleteFailedHost = host }
        },
        onDismiss = { disconnectAsked = false },
    )
    // The server was not reached: its data stays, and so does the connection, for another try.
    V5WebDavDeleteFailedSheet(
        visible = deleteFailedHost != null,
        host = deleteFailedHost.orEmpty(),
        onRetry = {
            val host = deleteFailedHost.orEmpty()
            deleteFailedHost = null
            remote.port.disconnect(deleteServerData = true) { deleted -> if (!deleted) deleteFailedHost = host }
        },
        onDismiss = { deleteFailedHost = null },
    )
    V5WebDavStartOverSheet(
        visible = startOverAsked && !mismatchStartingOver,
        host = mismatchHost,
        onConfirm = {
            if (mismatchStartingOver) return@V5WebDavStartOverSheet
            val attempt = ++startOverAttempt
            startOverAsked = false
            mismatchStartingOver = true
            remote.port.startOver { result ->
                if (attempt != startOverAttempt) return@startOver
                mismatchStartingOver = false
                if (result == RemoteSyncConnectResult.Connected) {
                    form.clear()
                    toMain()
                } else if (result is RemoteSyncConnectResult.Failed) {
                    form.state = form.state.copy(error = BrowserRemoteSyncRules.error(result.reason))
                    page = BrowserSyncRules.Page.Connect
                }
            }
        },
        onDismiss = { startOverAsked = false },
    )
}

/** «Show code»: one offer at a time, a new code when the old one expires, cancelled on leaving. */
@Composable
private fun SyncShowCode(controller: BrowserController, onBack: () -> Unit, onSent: () -> Unit) {
    val context = LocalContext.current
    val port = remember(context) { AndroidLocalTransferPort.create(context.applicationContext) }
    val payload = remember(controller) { controller.localTransferPayload(localTransferDeviceName(context)) }
    val sizePx = with(LocalDensity.current) { V5Sizes.syncCode.roundToPx() }
    val currentOnSent by rememberUpdatedState(onSent)
    var code by remember { mutableStateOf<ImageBitmap?>(null) }
    var expiresAt by remember { mutableStateOf<Long?>(null) }
    var noWifi by remember { mutableStateOf(false) }
    // Each round is one offer: a code that expired or met too many wrong requests is replaced,
    // and Wi-Fi coming back starts one where there was none.
    var round by remember { mutableIntStateOf(0) }
    SecureWindow()
    WifiArrivals { if (noWifi) round++ }
    DisposableEffect(port, round) {
        code = null
        expiresAt = null
        noWifi = false
        val handle = port.offer(payload) { state ->
            when (state) {
                is LocalTransferOfferState.Waiting -> {
                    code = localTransferQrBitmap(
                        state.code,
                        sizePx,
                        V5SyncColors.codeInk.toArgb(),
                        V5SyncColors.codePaper.toArgb(),
                    ).asImageBitmap()
                    expiresAt = state.expiresAtEpochSeconds
                }
                LocalTransferOfferState.Sent -> currentOnSent()
                is LocalTransferOfferState.Failed ->
                    if (BrowserSyncRules.offersAgain(state.reason)) round++ else noWifi = true
            }
        }
        onDispose { handle.cancel() }
    }
    V5SyncShowCode(
        state = V5SyncShowState(
            code = code,
            onWifi = !noWifi,
            // Android names the Wi-Fi only with the location permission; the page says «the same
            // Wi-Fi» instead of asking for it.
            networkName = null,
            tabs = payload.tabs.size.coerceAtMost(LocalTransferPayloadCodec.MAX_TABS),
            bookmarks = payload.bookmarks.size.coerceAtMost(LocalTransferPayloadCodec.MAX_BOOKMARKS),
            expiresAtEpochSeconds = expiresAt,
        ),
        onBack = onBack,
    )
}

/** «Scan code»: the camera after its permission, then the confirm sheet before anything lands. */
@Composable
private fun SyncScan(controller: BrowserController, onClose: () -> Unit, onApplied: (BrowserSyncRules.Applied) -> Unit) {
    val context = LocalContext.current
    val port = remember(context) { AndroidLocalTransferPort.create(context.applicationContext) }
    var granted by remember { mutableStateOf(hasCameraPermission(context)) }
    var status by rememberSaveable { mutableStateOf(V5SyncScanStatus.Scanning) }
    var received by remember { mutableStateOf<LocalTransferPayload?>(null) }
    var handle by remember { mutableStateOf<LocalTransferHandle?>(null) }
    var applying by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (!allowed) status = V5SyncScanStatus.NoCamera
    }
    LaunchedEffect(Unit) {
        // The status outlives a recreated activity, the request it was waiting for does not.
        if (status == V5SyncScanStatus.Receiving && handle == null) status = V5SyncScanStatus.Scanning
        if (!granted) permission.launch(Manifest.permission.CAMERA)
    }
    // Back from the system settings with the camera allowed: scan at once.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = hasCameraPermission(context)
                if (granted && status == V5SyncScanStatus.NoCamera) status = V5SyncScanStatus.Scanning
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(port) { onDispose { handle?.cancel() } }
    val plan = remember(received) {
        received?.let { payload -> LocalTransferMergeRules.plan(payload, controller.favorites.map { it.url }) }
    }
    V5SyncScan(
        status = status,
        onClose = onClose,
        onAction = { action ->
            when (action) {
                V5SyncScanAction.Retry -> {
                    received = null
                    status = V5SyncScanStatus.Scanning
                }
                V5SyncScanAction.OpenSettings -> context.openAppSettings()
            }
        },
    ) {
        if (granted) {
            LocalTransferViewfinder(
                onCode = { scanned ->
                    if (status == V5SyncScanStatus.Scanning) {
                        status = V5SyncScanStatus.Receiving
                        handle = port.receive(scanned) { result ->
                            handle = null
                            when (result) {
                                is LocalTransferReceiveResult.Received -> received = result.payload
                                is LocalTransferReceiveResult.Failed -> status = BrowserSyncRules.scanStatus(result.reason)
                            }
                        }
                    }
                },
                onNoCamera = { status = V5SyncScanStatus.NoCamera },
            )
        }
    }
    V5SyncConfirmSheet(
        state = plan?.takeIf { !applying }?.let { V5SyncConfirmState(it.tabGroupDeviceName, it.tabs.size, it.bookmarks.size) },
        onAccept = {
            val payload = received
            if (plan != null && payload != null && !applying) {
                applying = true
                val applied = controller.applyTransfer(plan)
                onApplied(
                    BrowserSyncRules.Applied(
                        state = V5SyncDoneState(
                            deviceName = plan.tabGroupDeviceName,
                            tabs = applied.tabsOpened,
                            bookmarksAdded = applied.bookmarksAdded,
                            bookmarksExisting = payload.bookmarks.size - plan.bookmarks.size,
                            bookmarksSkipped = applied.bookmarksSkipped,
                        ),
                        undo = applied.undo,
                    ),
                )
            }
        },
        onDismiss = {
            received = null
            onClose()
        },
    )
}

/** Keeps the window out of screenshots, screen recording and Recents while the code is shown. */
@Composable
private fun SecureWindow() {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val alreadySecure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (!alreadySecure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!alreadySecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** Calls [onAvailable] on the main thread whenever a Wi-Fi network comes up while this is shown. */
@Composable
private fun WifiArrivals(onAvailable: () -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(onAvailable)
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = current()
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val registered = manager != null &&
            runCatching { manager.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper())) }.isSuccess
        onDispose { if (registered) runCatching { manager?.unregisterNetworkCallback(callback) } }
    }
}

private fun Context.openAppSettings() {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Pure decisions of the sync binding, for unit tests. */
internal object BrowserSyncRules {
    enum class Page { Main, Show, Scan, Done, Connect, Mismatch, StartOverPhrase, Device }

    /** A transfer that landed: what the done page shows and how to take it back. */
    class Applied(val state: V5SyncDoneState, val undo: () -> Boolean)

    /** Whether a failed offer is simply replaced by a new code rather than shown as «no Wi-Fi». */
    fun offersAgain(reason: LocalTransferFailure): Boolean =
        reason == LocalTransferFailure.Expired || reason == LocalTransferFailure.TooManyAttempts

    /** What the scan screen says about a failed receive. */
    fun scanStatus(reason: LocalTransferFailure): V5SyncScanStatus = when (reason) {
        LocalTransferFailure.Expired -> V5SyncScanStatus.CodeExpired
        LocalTransferFailure.Unreachable, LocalTransferFailure.Unavailable -> V5SyncScanStatus.NotFound
        LocalTransferFailure.InvalidCode,
        LocalTransferFailure.TooManyAttempts,
        LocalTransferFailure.Corrupt,
        LocalTransferFailure.TooLarge,
        -> V5SyncScanStatus.Failed
    }
}
