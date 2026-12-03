package dev.sk2andy.materialbrowser.browser.engine

import dev.sk2andy.materialbrowser.BuildConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val relativePath = "src/systemwebview/java/dev/sk2andy/materialbrowser/browser/engine/SystemWebViewEngineFlavor.kt"
        val sourceFile = sequenceOf(File(relativePath), File("app/$relativePath")).firstOrNull(File::isFile)
        assertNotNull("Could not locate SystemWebViewEngineFlavor.kt", sourceFile)
        val source = requireNotNull(sourceFile).readText()

        assertTrue(source.contains("SystemWebViewBrowserEngineFactory(context)"))
        assertTrue(source.contains("AndroidBrowserEngineRules.capabilities("))
        assertTrue(source.contains("kind = AndroidBrowserEngineKind.SystemWebView"))
        assertTrue(source.contains("SystemWebViewBrowserEngineFactory.supportsMultiProfile()"))
        assertFalse(source.contains("org.mozilla.geckoview"))
        assertFalse(source.contains("browser.gecko"))
        assertFalse(source.contains("GeckoBrowserEngineFactory"))
    }

    private fun uninitializedContext(): android.content.Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(theUnsafe, android.content.ContextWrapper::class.java) as android.content.Context
    }
}
