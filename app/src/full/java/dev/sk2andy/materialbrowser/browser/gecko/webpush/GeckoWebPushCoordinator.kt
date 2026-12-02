package dev.sk2andy.materialbrowser.browser.gecko.webpush

import android.content.Context
import androidx.annotation.UiThread
import dev.sk2andy.materialbrowser.AppDataTransferContract
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.gecko.GeckoRuntimeOwner
import dev.sk2andy.materialbrowser.data.AppDataArchiveRestore
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebPushController
import org.mozilla.geckoview.WebPushDelegate
import org.mozilla.geckoview.WebPushSubscription
import dev.sk2andy.materialbrowser.browser.engine.EngineWebPush

/** Owns Gecko's process-wide Web Push delegate and FOSS delivery transport. */
internal object GeckoWebPushCoordinator : EngineWebPush {
    private val scope = BrowserDispatchers.newIoScope(BrowserDispatchers.exceptionHandler("GeckoWebPush"))
    private val lock = Any()
    private val workerStartingRuntime = AtomicBoolean(false)

    @Volatile
    private var transport: FossWebPushTransport? = null

    @Volatile
    private var controller: WebPushController? = null

    @Volatile
    private var appContext: Context? = null

    @UiThread
    fun attach(context: Context, runtime: GeckoRuntime) {
        val appContext = context.applicationContext
        this.appContext = appContext
        controller = runtime.webPushController
        runtime.webPushController.setDelegate(delegate(appContext))
        val reconnectOnAttach = !workerStartingRuntime.get()
        val fossTransport = transport(appContext)
        scope.launch {
            val hasPendingWork = fossTransport.hasPendingWork()
            FossWebPushTransport.schedulePeriodicReconnect(
                context = appContext,
                enabled = hasPendingWork,
            )
            if (hasPendingWork && reconnectOnAttach) {
                fossTransport.reconnectOnce()
            }
        }
    }

    suspend fun reconnectOnce(context: Context): Boolean {
        if (BuildConfig.SYSTEM_WEBVIEW_ONLY) return true
        val appContext = context.applicationContext
        this.appContext = appContext
        return reconnectOnce(
            isTransferBlocked = {
                AppDataTransferLock.isActive(appContext) ||
                    AppDataArchiveRestore.hasInterruptedRestore(
                        AppDataTransferContract.restoreRecoveryMarker(appContext),
                    )
            },
            loadEngineKind = { BrowserSessionStore.getInstance(appContext).loadAndroidBrowserEngineKind() },
            runReconnect = { transport(appContext).reconnectOnce() },
        )
    }

    internal suspend fun reconnectOnce(
        isTransferBlocked: () -> Boolean,
        loadEngineKind: () -> AndroidBrowserEngineKind,
        runReconnect: suspend () -> Boolean,
    ): Boolean {
        if (isTransferBlocked()) return false
        if (loadEngineKind() != AndroidBrowserEngineKind.GeckoView) return true
        return runReconnect()
    }

    override fun onBrowserEngineChanged(context: Context, kind: AndroidBrowserEngineKind) {
        val appContext = context.applicationContext
        if (kind != AndroidBrowserEngineKind.GeckoView) {
            FossWebPushTransport.schedulePeriodicReconnect(appContext, enabled = false)
            return
        }
        scope.launch {
            val enabled = transport(appContext).hasPendingWork()
            FossWebPushTransport.schedulePeriodicReconnect(appContext, enabled)
        }
    }

    override suspend fun clearAllData(context: Context): Boolean {
        val appContext = context.applicationContext
        val clearedScopes = transport(appContext).clearAllData() ?: return false
        FossWebPushTransport.schedulePeriodicReconnect(appContext, enabled = false)
        onSubscriptionsInvalidated(clearedScopes)
        return true
    }

    override suspend fun removeProfileSubscriptions(context: Context, profileId: String): Boolean {
        val appContext = context.applicationContext
        val fossTransport = transport(appContext)
        val removedScopes = fossTransport.removeProfileSubscriptions(profileId) ?: return false
        onSubscriptionsInvalidated(removedScopes)
        FossWebPushTransport.schedulePeriodicReconnect(
            appContext,
            enabled = fossTransport.hasPendingWork(),
        )
        return true
    }

    private fun delegate(context: Context): WebPushDelegate = object : WebPushDelegate {
        override fun onSubscribe(
            scope: String,
            appServerKey: ByteArray?,
        ): GeckoResult<WebPushSubscription> {
            val result = GeckoResult<WebPushSubscription>()
            this@GeckoWebPushCoordinator.scope.launch {
                val subscription = runCatching {
                    transport(context).subscribe(
                        scope = scope,
                        appServerKey = appServerKey,
                        keys = WebPushCrypto.generateKeyMaterial(),
                        isPrivate = scope.contains("privateBrowsingId=1"),
                    )
                }.getOrNull()
                if (subscription == null) {
                    result.completeExceptionally(IllegalStateException("Web Push subscription unavailable"))
                } else {
                    FossWebPushTransport.schedulePeriodicReconnect(context, enabled = true)
                    result.complete(subscription.toGeckoSubscription())
                }
            }
            return result
        }

        override fun onGetSubscription(scope: String): GeckoResult<WebPushSubscription> {
            val result = GeckoResult<WebPushSubscription>()
            this@GeckoWebPushCoordinator.scope.launch {
                val subscription = runCatching {
                    transport(context).get(scope)
                }.getOrNull()
                result.complete(subscription?.toGeckoSubscription())
            }
            return result
        }

        override fun onUnsubscribe(scope: String): GeckoResult<Void> {
            val result = GeckoResult<Void>()
            this@GeckoWebPushCoordinator.scope.launch {
                if (runCatching { transport(context).unsubscribe(scope) }.getOrDefault(false)) {
                    FossWebPushTransport.schedulePeriodicReconnect(
                        context,
                        enabled = transport(context).hasPendingWork(),
                    )
                    result.complete(null)
                } else {
                    result.completeExceptionally(IllegalStateException("Web Push unsubscribe failed"))
                }
            }
            return result
        }
    }

    private fun transport(context: Context): FossWebPushTransport {
        val applicationContext = context.applicationContext
        appContext = applicationContext
        return transport ?: synchronized(lock) {
            transport ?: FossWebPushTransport(
                context = applicationContext,
                onMessage = ::onMessage,
                onSubscriptionsInvalidated = ::onSubscriptionsInvalidated,
            ).also { created -> transport = created }
        }
    }

    private suspend fun onMessage(message: FossPushMessage): Boolean =
        onMessage(
            message = message,
            deliverOnMain = { scope, plaintext ->
                withContext(Dispatchers.Main) {
                    deliverToController(
                        scope = scope,
                        plaintext = plaintext,
                        ensureRuntime = {
                            val context = appContext
                                ?: throw IllegalStateException("Application context unavailable")
                            GeckoRuntimeOwner.getOrCreate(context)
                        },
                    )
                }
            },
        )

    internal suspend fun onMessage(
        message: FossPushMessage,
        deliverOnMain: suspend (scope: String, plaintext: ByteArray?) -> Boolean,
    ): Boolean {
        val plaintext = message.encryptedPayload?.let { payload ->
            // A malformed or undecryptable payload will not improve on retry.
            WebPushCrypto.decryptAes128Gcm(payload, message.subscription.keys) ?: return true
        }
        return deliverOnMain(message.subscription.scope, plaintext)
    }

    internal fun deliverToController(
        scope: String,
        plaintext: ByteArray?,
        hasController: () -> Boolean = { controller != null },
        ensureRuntime: () -> Unit,
        dispatchPushEvent: (String, ByteArray?) -> Unit = { eventScope, eventPayload ->
            val pushController = controller
                ?: throw IllegalStateException("WebPushController unavailable after runtime init")
            if (eventPayload == null) pushController.onPushEvent(eventScope)
            else pushController.onPushEvent(eventScope, eventPayload)
        },
    ): Boolean = runCatching {
        if (!hasController()) {
            workerStartingRuntime.set(true)
            try {
                ensureRuntime()
            } finally {
                workerStartingRuntime.set(false)
            }
        }
        dispatchPushEvent(scope, plaintext)
        true
    }.getOrDefault(false)

    internal fun isWorkerStartingRuntimeForTesting(): Boolean = workerStartingRuntime.get()

    private fun onSubscriptionsInvalidated(scopes: List<String>) {
        scope.launch(Dispatchers.Main) {
            controller?.let { pushController ->
                scopes.forEach(pushController::onSubscriptionChanged)
            }
        }
    }

    private fun FossPushSubscription.toGeckoSubscription() = WebPushSubscription(
        scope,
        endpoint,
        appServerKey,
        keys.publicKey,
        keys.authSecret,
    )
}
