package dev.sk2andy.materialbrowser.browser.engine

import android.app.PendingIntent
import android.content.Context
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineCapabilities
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineRules
import dev.sk2andy.materialbrowser.browser.systemwebview.SystemWebViewBrowserEngineFactory
import kotlinx.coroutines.CoroutineScope

/** The `systemwebview` build: no GeckoView, so nothing Gecko-only exists to create or clean up. */
internal val engineFlavor: EngineFlavor = object : EngineFlavor {
    override fun createSessionFactory(
        context: Context,
        kind: AndroidBrowserEngineKind,
    ): AndroidBrowserEngineFactory = SystemWebViewBrowserEngineFactory(context)

    override fun capabilitiesFor(
        kind: AndroidBrowserEngineKind,
    ): AndroidBrowserEngineCapabilities = AndroidBrowserEngineRules.capabilities(
        kind = AndroidBrowserEngineKind.SystemWebView,
        systemWebViewToppingsSupported = SystemWebViewBrowserEngineFactory.isToppingsSupported(),
    )

    override fun supportsMultiProfile(kind: AndroidBrowserEngineKind): Boolean =
        SystemWebViewBrowserEngineFactory.supportsMultiProfile()

    override fun createActivityIntegration(
        context: Context,
        launch: (PendingIntent) -> Unit,
        onPendingChanged: (Boolean) -> Unit,
        isPendingRequestCurrent: () -> Boolean,
    ): EngineActivityIntegration? = null

    override fun createExtensionManager(
        context: Context,
        scope: CoroutineScope,
        onPageRuntimeChanged: () -> Unit,
        onOpenOptionsPage: (GeckoExtensionOptionsTarget) -> Boolean,
    ): GeckoExtensionManager? = null

    override val webPush: EngineWebPush = EngineWebPush.None

    override val isPerformanceRecording: Boolean = false

    override fun runtimeIdentity(): String? = null
}
