package dev.sk2andy.materialbrowser.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Compile-time gate for Candy's selectable Android browser engines. */
class AndroidBrowserEngineArchitectureTest {
    @Test
    fun `build includes Gecko and AndroidX WebKit without a compile time engine flag`() {
        val buildScript = source("app/build.gradle.kts")
        val versionCatalog = source("gradle/libs.versions.toml")

        assertTrue(versionCatalog.contains("org.mozilla.geckoview:geckoview"))
        assertTrue(versionCatalog.contains("androidx.webkit:webkit"))
        assertTrue(buildScript.contains("libs.geckoview"))
        assertTrue(buildScript.contains("libs.androidx.webkit"))
        assertFalse(buildScript.contains("USE_GECKO_ENGINE"))
    }

    @Test
    fun `system WebView implementation stays inside its adapter package`() {
        val webViewImport = Regex("(?m)^import (?:android|androidx)\\.webkit\\.")
        val importsOutsideAdapter = productionKotlinFiles()
            .filter { file -> webViewImport.containsMatchIn(file.readText()) }
            .filterNot { file ->
                file.invariantSeparatorsPath.contains("/browser/systemwebview/") ||
                    file.invariantSeparatorsPath.contains("/browser/userscript/")
            }
            .map { file -> file.relativeTo(repositoryRoot).invariantSeparatorsPath }
            .sorted()
            .toList()

        assertTrue("WebView imports escaped adapter edges: $importsOutsideAdapter", importsOutsideAdapter.isEmpty())
    }

    @Test
    fun `only the full build compiles Gecko`() {
        val geckoImport = Regex("(?m)^import (?:org\\.mozilla\\.geckoview|dev\\.sk2andy\\.materialbrowser\\.browser\\.gecko)\\.")
        val shared = repositoryRoot.resolve("app/src/main/java")
            .walkTopDown()
            .filter { file -> file.isFile && file.extension in setOf("kt", "java") }
            .filter { file -> geckoImport.containsMatchIn(file.readText()) }
            .map { file -> file.relativeTo(repositoryRoot).invariantSeparatorsPath }
            .sorted()
            .toList()

        assertTrue("Gecko reached the shared source set; use engineFlavor (#500): $shared", shared.isEmpty())
        assertFalse(source("app/build.gradle.kts").contains("systemwebviewCompileOnly"))
    }

    @Test
    fun `native Gecko trust uses the explicit build channel`() {
        val settings = source(
            "app/src/full/java/dev/sk2andy/materialbrowser/browser/gecko/GeckoRuntimeSettingsFactory.kt",
        )
        val runtime = source(
            "app/src/full/java/dev/sk2andy/materialbrowser/browser/gecko/GeckoViewRuntimeHandle.kt",
        )

        assertTrue(settings.contains("trustUserCertificates: Boolean = BuildConfig.TRUST_USER_CERTIFICATES"))
        assertTrue(settings.contains(".enterpriseRootsEnabled(trustUserCertificates)"))
        assertTrue(runtime.contains("GeckoRuntimeSettingsFactory.create("))
        assertTrue(runtime.contains("contentBlocking = contentBlocking"))
        assertTrue(runtime.contains("val store = BrowserSessionStore.getInstance(appContext)"))
        assertTrue(runtime.contains("dnsOverHttpsSettings = store.loadDnsOverHttpsSettings()"))
        assertTrue(runtime.contains("httpsOnlyMode = store.loadHttpsOnlyMode()"))
    }

    @Test
    fun `BrowserController does not import SystemWebViewBrowserEngineFactory`() {
        val controller = source(
            "app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserController.kt",
        )
        val forbiddenImport = Regex("(?m)^import\\s+dev\\.sk2andy\\.materialbrowser\\.browser\\.systemwebview\\.SystemWebViewBrowserEngineFactory\\b")

        assertFalse(
            "BrowserController.kt must obtain engine factories through engineFlavor instead of importing SystemWebViewBrowserEngineFactory",
            forbiddenImport.containsMatchIn(controller),
        )
        assertFalse(
            "BrowserController.kt must not reference SystemWebViewBrowserEngineFactory directly",
            controller.contains("SystemWebViewBrowserEngineFactory"),
        )
    }

    @Test
    fun `EngineFlavor implementations expose factory, capabilities, and multi-profile dispatch cleanly`() {
        val port = source("app/src/main/java/dev/sk2andy/materialbrowser/browser/engine/EngineFlavor.kt")
        val full = source("app/src/full/java/dev/sk2andy/materialbrowser/browser/engine/FullEngineFlavor.kt")
        val webView = source("app/src/systemwebview/java/dev/sk2andy/materialbrowser/browser/engine/SystemWebViewEngineFlavor.kt")

        for (method in listOf("fun createSessionFactory(", "fun capabilitiesFor(", "fun supportsMultiProfile(")) {
            assertTrue("EngineFlavor missing $method", port.contains(method))
            assertTrue("FullEngineFlavor missing override $method", full.contains("override $method"))
            assertTrue("SystemWebViewEngineFlavor missing override $method", webView.contains("override $method"))
        }
        assertFalse(webView.contains("GeckoBrowserEngineSessionFactory"))
        assertFalse(webView.contains("AndroidBrowserEngineKind.GeckoView"))
        assertFalse(webView.contains("org.mozilla.geckoview"))
    }

    @Test
    fun `production code uses BrowserSessionStore singleton getInstance instead of direct construction`() {
        val storeSource = source(
            "app/src/main/java/dev/sk2andy/materialbrowser/data/BrowserSessionStore.kt",
        )
        assertTrue(storeSource.contains("fun getInstance(context: Context): BrowserSessionStore"))
        assertTrue(storeSource.contains("BrowserSessionStore(context.applicationContext)"))

        val directConstruction = Regex("""\bBrowserSessionStore\s*\(""")
        val staleCallers = productionKotlinFiles()
            .filterNot { file ->
                file.invariantSeparatorsPath.endsWith("/data/BrowserSessionStore.kt")
            }
            .filter { file -> directConstruction.containsMatchIn(file.readText()) }
            .map { file -> file.relativeTo(repositoryRoot).invariantSeparatorsPath }
            .sorted()
            .toList()

        assertTrue(
            "Production files must use BrowserSessionStore.getInstance(context): $staleCallers",
            staleCallers.isEmpty(),
        )
    }

    private fun source(relativePath: String): String {
        val file = repositoryRoot.resolve(relativePath)
        assertTrue("Missing architecture source: $relativePath", file.isFile)
        return file.readText()
    }

    private val repositoryRoot: File by lazy {
        val workingDirectory = requireNotNull(System.getProperty("user.dir"))
        generateSequence(File(workingDirectory).absoluteFile, File::getParentFile)
            .firstOrNull { candidate -> candidate.resolve("app/build.gradle.kts").isFile }
            ?: error("Could not locate Candy repository root")
    }

    private fun productionKotlinFiles(): Sequence<File> =
        listOf("main", "full", "systemwebview", "debug")
            .asSequence()
            .map { sourceSet -> repositoryRoot.resolve("app/src/$sourceSet/java") }
            .filter(File::isDirectory)
            .flatMap(File::walkTopDown)
            .filter { file -> file.isFile && file.extension == "kt" }
}
