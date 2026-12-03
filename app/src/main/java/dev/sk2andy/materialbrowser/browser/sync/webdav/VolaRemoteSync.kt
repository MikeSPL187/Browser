package dev.sk2andy.materialbrowser.browser.sync.webdav

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.transfer.LocalTransferLibraryRules
import dev.sk2andy.materialbrowser.browser.transfer.localTransferDeviceName
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.sync.webdav.AndroidWebDavSyncStore
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncFailure
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncPort
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavBookmarkChanges
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavLocalState
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavRemoteSync
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncEngine
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncFormat
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncLibrary
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncRunner
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferBookmark
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * The app's one WebDAV sync: network, keystore, and bookmark persistence on one background
 * thread, UI reloads posted to the main thread, syncing when Vola comes to the foreground and when
 * it leaves it, with a WorkManager background push fallback if the process is frozen or killed
 * before the push finishes. Works on both GeckoView and System WebView builds.
 */
internal object VolaRemoteSync {
    @Volatile
    private var instance: WebDavRemoteSync? = null
    @Volatile
    private var attachedLibrary: ControllerLibrary? = null
    private val headlessReloadLock = Any()
    private val pendingHeadlessReloadScopes = mutableSetOf<String>()

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var observing = false

    /** The sync, created on first use; call on the main thread. */
    fun port(context: Context): WebDavRemoteSync = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it }
    }

    /**
     * Lets the sync read and change [controller]'s tabs and favorites, then follows the app's
     * lifecycle. A newer controller (the activity was recreated) replaces the older one.
     */
    fun attach(context: Context, controller: BrowserController) {
        val appContext = context.applicationContext
        val port = port(appContext)
        val library = attachedLibrary?.takeIf { it.matches(controller) }
            ?: ControllerLibrary(
                host = BrowserControllerHost(WeakReference(controller)),
                context = appContext,
                postMain = { task -> mainHandler.post(task) },
            ).also { attachedLibrary = it }
        port.attach(library)
        val reloadPending = synchronized(headlessReloadLock) {
            pendingHeadlessReloadScopes.remove(library.currentScope())
        }
        if (reloadPending) {
            controller.reloadFavorites()
        }
        if (observing) return
        observing = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = port.onAppOpened()

                override fun onStop(owner: LifecycleOwner) = onAppLeft(appContext, port)
            },
        )
    }

    /** Detaches [controller] if it is still the active controller, without clobbering a newer one. */
    fun detach(controller: BrowserController) {
        val current = attachedLibrary ?: return
        if (!current.matches(controller)) return
        attachedLibrary = null
        instance?.detach(current)
    }

    internal fun onAppLeft(context: Context, port: WebDavRemoteSync = port(context)) {
        if (port.state.connected || !port.isInitialized()) {
            enqueueBackgroundFallback(context.applicationContext)
        }
        port.onAppLeft()
    }

    internal suspend fun syncHeadlessAndAwait(context: Context): WebDavSyncOutcome {
        val appContext = context.applicationContext
        return withContext(Dispatchers.Main.immediate) {
            val port = port(appContext)
            if (!port.hasLibrary()) {
                port.attach(HeadlessStoreLibrary(appContext))
            }
            val failure = suspendCancellableCoroutine<RemoteSyncFailure?> { cont ->
                port.awaitCurrentOrTriggerSync { result ->
                    if (cont.isActive) cont.resume(result)
                }
            }
            WebDavSyncOutcome(failure)
        }
    }

    internal data class WebDavSyncOutcome(val failure: RemoteSyncFailure?)

    private fun enqueueBackgroundFallback(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<WebDavSyncWorker>()
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WebDavSyncWorker.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    private fun cancelBackgroundFallback(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WebDavSyncWorker.UNIQUE_WORK_NAME)
        }
    }

    private fun create(context: Context): WebDavRemoteSync {
        val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "vola-webdav-sync").apply { isDaemon = true } }
        val runner = object : WebDavSyncRunner {
            override fun background(block: () -> Unit) = worker.execute(block)

            override fun main(block: () -> Unit) {
                mainHandler.post(block)
            }
        }
        return WebDavRemoteSync(
            engine = WebDavSyncEngine(OkHttpWebDavTransport(), AndroidWebDavSyncCrypto),
            store = AndroidWebDavSyncStore(context),
            runner = runner,
            newDeviceId = { WebDavSyncFormat.newDeviceId(AndroidWebDavSyncCrypto) },
            nowMillis = System::currentTimeMillis,
            onSyncSettled = { failure ->
                if (failure == null) cancelBackgroundFallback(context)
            },
        )
    }

    internal interface LibraryHost {
        val store: BrowserSessionStore?
        val activeProfileId: String
        val activeTabs: List<BrowserTab>
        fun reloadFavorites()
        fun matches(controller: BrowserController): Boolean = false
    }

    internal class BrowserControllerHost(
        private val controllerReference: WeakReference<BrowserController>,
    ) : LibraryHost {
        private fun activeController(): BrowserController? =
            controllerReference.get()?.takeUnless(BrowserController::isDestroyed)

        override val store: BrowserSessionStore?
            get() = activeController()?.store

        override val activeProfileId: String
            get() = activeController()?.activeProfileId.orEmpty()

        override val activeTabs: List<BrowserTab>
            get() = activeController()?.activeTabs.orEmpty()

        override fun reloadFavorites() {
            activeController()?.reloadFavorites()
        }

        override fun matches(controller: BrowserController): Boolean =
            controllerReference.get() === controller
    }

    private fun readStoreLocal(
        store: BrowserSessionStore,
        deviceName: () -> String,
        scope: String,
        tabsOverride: List<BrowserTab>? = null,
    ): WebDavLocalState? {
        val (profiles, _) = store.loadProfiles()
        if (profiles.none { it.id == scope }) return null
        val profileTabs = tabsOverride ?: store.loadTabs().first.filter { it.profileId == scope }
        val bookmarks = LocalTransferLibraryRules.bookmarks(store.loadFavoriteLibrary(scope))
        return WebDavLocalState(
            deviceName = deviceName(),
            tabs = LocalTransferLibraryRules.tabs(profileTabs),
            bookmarks = bookmarks,
        )
    }

    private fun applyStoreChanges(
        store: BrowserSessionStore,
        scope: String,
        changes: WebDavBookmarkChanges,
        expectedSnapshot: List<LocalTransferBookmark>?,
        onCommitted: () -> Unit,
    ): List<LocalTransferBookmark> {
        val current = store.loadFavoriteLibrary(scope)
        val before = LocalTransferLibraryRules.bookmarks(current)
        val read = expectedSnapshot ?: before
        if (before != read) return read
        if (changes.isEmpty) return before
        val next = runCatching {
            WebDavFavoriteRules.apply(current, changes, System.currentTimeMillis()) { UUID.randomUUID().toString() }
        }.getOrNull() ?: return before
        if (!store.saveFavoriteLibraryCommitted(next, current, scope)) return before
        onCommitted()
        return LocalTransferLibraryRules.bookmarks(next)
    }

    /**
     * Headless [WebDavSyncLibrary] backed directly by [BrowserSessionStore] for cold-start
     * WorkManager background execution when no UI [BrowserController] is attached.
     */
    private class HeadlessStoreLibrary(private val context: Context) : WebDavSyncLibrary {
        private val store = BrowserSessionStore.getInstance(context.applicationContext)
        @Volatile
        private var snapshot: List<LocalTransferBookmark>? = null

        override fun currentScope(): String = store.loadActiveProfileId()

        override fun local(scope: String): WebDavLocalState? {
            val state = readStoreLocal(
                store = store,
                deviceName = { localTransferDeviceName(context) },
                scope = scope,
            ) ?: return null
            snapshot = state.bookmarks
            return state
        }

        override fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark> =
            applyStoreChanges(
                store = store,
                scope = scope,
                changes = changes,
                expectedSnapshot = snapshot,
            ) {
                synchronized(headlessReloadLock) {
                    pendingHeadlessReloadScopes.add(scope)
                }
                mainHandler.post {
                    val active = attachedLibrary
                    if (active != null && active.reloadIfActive(scope)) {
                        synchronized(headlessReloadLock) {
                            pendingHeadlessReloadScopes.remove(scope)
                        }
                    }
                }
            }
    }

    /**
     * The synced profile's tabs and favorites. When [scope] matches the active UI profile, tabs
     * are read from [LibraryHost.activeTabs]; when the user switched to another profile while WebDAV
     * remains bound to [scope], reads and writes delegate directly to [BrowserSessionStore].
     */
    internal class ControllerLibrary(
        private val host: LibraryHost,
        private val context: Context,
        private val postMain: (() -> Unit) -> Unit,
        private val deviceName: () -> String = { localTransferDeviceName(context) },
    ) : WebDavSyncLibrary {
        /** The bookmarks the last [local] handed out, to notice an edit made while the sync ran. */
        @Volatile
        private var snapshot: List<LocalTransferBookmark>? = null

        fun matches(controller: BrowserController): Boolean = host.matches(controller)

        fun reloadIfActive(scope: String): Boolean {
            if (host.store == null || scope != host.activeProfileId) return false
            host.reloadFavorites()
            return true
        }

        override fun currentScope(): String = host.activeProfileId

        override fun local(scope: String): WebDavLocalState? {
            val store = host.store ?: return null
            val tabsOverride = if (scope == host.activeProfileId) host.activeTabs else null
            val state = readStoreLocal(
                store = store,
                deviceName = deviceName,
                scope = scope,
                tabsOverride = tabsOverride,
            ) ?: return null
            snapshot = state.bookmarks
            return state
        }

        /**
         * Applies [changes] on the sync worker when the favorites are still as [local] read them.
         * After an edit made meanwhile it applies nothing and answers with that earlier state, so
         * the next sync sees the edit as an edit: a bookmark deleted meanwhile becomes a deletion,
         * an added one an addition.
         */
        override fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark> {
            val store = host.store ?: return snapshot.orEmpty()
            return applyStoreChanges(
                store = store,
                scope = scope,
                changes = changes,
                expectedSnapshot = snapshot,
            ) {
                postMain {
                    if (host.store != null && scope == host.activeProfileId) host.reloadFavorites()
                }
            }
        }
    }
}
