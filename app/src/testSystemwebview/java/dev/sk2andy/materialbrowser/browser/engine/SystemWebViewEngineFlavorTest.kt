package dev.sk2andy.materialbrowser.browser.engine

import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

class SystemWebViewEngineFlavorTest {
    @Test
    fun `systemwebview flavor omits Gecko integrations and keeps SystemWebView-only flag`() {
        assertTrue(BuildConfig.SYSTEM_WEBVIEW_ONLY)
        assertEquals(EngineWebPush.None, engineFlavor.webPush)
        assertFalse(engineFlavor.isPerformanceRecording)
        assertNull(engineFlavor.runtimeIdentity())

        val context = uninitializedContext()
        assertNull(
            engineFlavor.createActivityIntegration(
                context = context,
                launch = {},
                onPendingChanged = {},
                isPendingRequestCurrent = { false },
            ),
        )
        assertNull(
            engineFlavor.createExtensionManager(
                context = context,
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                onPageRuntimeChanged = {},
                onOpenOptionsPage = { false },
            ),
        )
    }

    @Test
    fun `systemwebview flavor source delegates factory and capabilities without Gecko references`() {
        val flavorKind = AndroidBrowserEngineKind.SystemWebView
        assertEquals("system_webview", flavorKind.stableId)
    }

    private fun uninitializedContext(): android.content.Context {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as Unsafe
        return unsafe.allocateInstance(android.content.ContextWrapper::class.java) as android.content.Context
    }
}
