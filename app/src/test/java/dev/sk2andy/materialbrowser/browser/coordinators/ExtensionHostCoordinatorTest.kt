/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.view.View
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineCapabilities
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.DnsOverHttpsSettings
import dev.sk2andy.materialbrowser.browser.FirefoxExtensionOptionsTabChrome
import dev.sk2andy.materialbrowser.browser.HttpsOnlyMode
import dev.sk2andy.materialbrowser.browser.TabOrderController
import dev.sk2andy.materialbrowser.browser.UserScriptSaveOutcome
import dev.sk2andy.materialbrowser.browser.WebRtcProtectionMode
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineContentKind
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineEventSink
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreparedSession
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.BrowserWebContentColorScheme
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowsingData
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionKey
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionKind
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionChromeHost
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionCreateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionPopupIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionSessionIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionUpdateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEventSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingHostState
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingInteractionDelegate
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyResolver
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptMenuCommand
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptOpenTabRequest
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParseResult
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.data.ToppingCatalogRemoteSource
import dev.sk2andy.materialbrowser.data.ToppingCatalogRepository
import dev.sk2andy.materialbrowser.data.ToppingCatalogStore
import dev.sk2andy.materialbrowser.data.ToppingRemoteFailure
import dev.sk2andy.materialbrowser.data.ToppingRemoteResult
import dev.sk2andy.materialbrowser.data.UserScriptRepository
import dev.sk2andy.materialbrowser.data.UserScriptStore
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import dev.sk2andy.materialbrowser.shared.topping.ToppingFrameScope
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionHostCoordinatorTest {
    @Test
    fun `attachExtensionHost handles extension actions, popup release, and tab lifecycle`() {
        val harness = Harness()
        val tab1 = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://example.org/")
        harness.tabs += tab1
        harness.selectedTabId = "t1"
        harness.sessions["t1"] = FakeSessionPort("t1")
        val owner = GeckoExtensionSessionIdentity(tabId = "t1", profileId = "default", isPrivate = false, generation = 1L)
        harness.factory.identities["t1"] = owner

        harness.coordinator.attachExtensionHost(harness.factory)

        // Topping host state listener & delegate are always attached regardless of build flavor.
        harness.factory.toppingStateListener?.invoke(GeckoToppingHostState.Ready)
        harness.factory.toppingStateListener?.invoke(GeckoToppingHostState.Unavailable)
        assertEquals(listOf(true, false), harness.userScriptSupportChanges)

        if (!BuildConfig.SYSTEM_WEBVIEW_ONLY) {
            val chromeHost = requireNotNull(harness.factory.recordedChromeHost)
            val actionKey = GeckoExtensionActionKey("ext-1", null, GeckoExtensionActionKind.Browser)
            val action = GeckoExtensionActionState(
                key = actionKey,
                title = "Ext",
                enabled = true,
                badgeText = "3",
                badgeBackgroundColor = null,
                badgeTextColor = null,
            )
            chromeHost.onActionsChanged(listOf(action))
            assertEquals(listOf(action), harness.coordinator.firefoxExtensionActions.toList())
            assertTrue(harness.coordinator.clickFirefoxExtensionAction(actionKey))
            assertEquals(listOf(actionKey), harness.factory.clickedActions)

            // Open and release popup view.
            val popup = GeckoExtensionPopupIdentity("ext-1", owner, generation = 1L)
            val prepared = object : BrowserEnginePreparedSession {}
            assertTrue(chromeHost.openPopup(popup, prepared, toggle = true))
            val createdView = requireNotNull(harness.coordinator.firefoxExtensionPopupView)
            assertEquals(popup, harness.coordinator.firefoxExtensionPopupIdentity)

            // Closing mismatched popup does not release; dismissing releases and clears state.
            val otherPopup = popup.copy(generation = 2L)
            chromeHost.closePopup(otherPopup)
            assertSame(createdView, harness.coordinator.firefoxExtensionPopupView)

            harness.coordinator.dismissFirefoxExtensionPopup()
            assertTrue(harness.factory.popupDismissed)
            assertEquals(listOf(createdView), harness.factory.releasedPopupViews)
            assertNull(harness.coordinator.firefoxExtensionPopupView)
            assertNull(harness.coordinator.firefoxExtensionPopupIdentity)

            // Create/update/close tab through chrome host.
            val createdTabId = chromeHost.createTab(
                GeckoExtensionCreateTabRequest(
                    extensionId = "ext-1",
                    source = owner,
                    url = "https://example.org/ext",
                    active = true,
                    pinned = true,
                    index = null,
                    cookieStoreId = null,
                    discarded = false,
                    openInReaderMode = false,
                ),
                prepared,
            )
            assertNotNull(createdTabId)
            val newId = requireNotNull(createdTabId)
            val newIdentity = GeckoExtensionSessionIdentity(newId, "default", isPrivate = false, generation = 2L)
            harness.factory.identities[newId] = newIdentity

            assertTrue(
                chromeHost.updateTab(
                    GeckoExtensionUpdateTabRequest(
                        extensionId = "ext-1",
                        target = newIdentity,
                        url = null,
                        active = true,
                        pinned = true,
                        highlighted = null,
                        muted = true,
                        autoDiscardable = null,
                    ),
                ),
            )
            assertEquals(listOf(newId to true), harness.mutedChanges)
            assertTrue(chromeHost.closeTab(newIdentity))
            assertFalse(harness.tabs.any { it.id == newId })
        }

        harness.coordinator.destroy()
        assertNull(harness.factory.recordedChromeHost)
        assertSame(GeckoToppingInteractionDelegate.None, harness.factory.toppingDelegate)
        assertTrue(harness.coordinator.firefoxExtensionOptionsTabs.isEmpty())
        assertTrue(harness.coordinator.userScriptCommandsByTab.isEmpty())
    }

    @Test
    fun `user script menu commands, openTab gating, and options tab tracking work cleanly`() {
        val harness = Harness()
        val tab1 = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://example.org/")
        val tab2 = BrowserTab(id = "t2", lastAccessedAt = 2L, profileId = "default", url = "https://other.example/")
        harness.tabs += listOf(tab1, tab2)
        harness.selectedTabId = "t1"
        harness.sessions["t1"] = FakeSessionPort("t1")
        harness.sessions["t2"] = FakeSessionPort("t2")

        val grantedScript = sampleUserScript(
            id = "script-1",
            extraHeader = "// @grant GM.openInTab\n// @grant GM_registerMenuCommand",
            enabled = true,
        )
        harness.userScripts += grantedScript
        harness.coordinator.attachExtensionHost(harness.factory)

        val delegate = requireNotNull(harness.factory.toppingDelegate)
        val cmd1 = UserScriptMenuCommand(tabId = "t1", scriptId = "script-1", scriptName = "S1", commandId = "c1", caption = "Run")
        val cmdOtherTab = UserScriptMenuCommand(tabId = "t2", scriptId = "script-1", scriptName = "S1", commandId = "c2", caption = "Other")
        delegate.onMenuCommandsChanged("t1", listOf(cmd1))
        delegate.onMenuCommandsChanged("t2", listOf(cmdOtherTab))
        assertEquals(listOf(cmd1), harness.coordinator.selectedUserScriptMenuCommands)

        // Only selected tab's menu command invokes the engine factory.
        harness.coordinator.invokeUserScriptMenuCommand(cmdOtherTab)
        assertTrue(harness.factory.invokedCommands.isEmpty())
        harness.coordinator.invokeUserScriptMenuCommand(cmd1)
        assertEquals(listOf(cmd1), harness.factory.invokedCommands)

        // Clearing commands removes tab entry.
        delegate.onMenuCommandsChanged("t1", emptyList())
        assertTrue(harness.coordinator.selectedUserScriptMenuCommands.isEmpty())

        // UserScript openTab rejects unsafe URLs and unknown scripts, and accepts valid https URLs.
        delegate.onOpenTab(UserScriptOpenTabRequest("t1", "script-1", "javascript:alert(1)", active = true))
        delegate.onOpenTab(UserScriptOpenTabRequest("t1", "missing-script", "https://safe.example/", active = true))
        assertEquals(2, harness.tabs.size)

        delegate.onOpenTab(UserScriptOpenTabRequest("t1", "script-1", "https://safe.example/page", active = true))
        assertEquals(3, harness.tabs.size)
        assertEquals("https://safe.example/page", harness.tabs.last().url)

        // Options tab tracking & cleanup on removeTab.
        harness.coordinator.firefoxExtensionOptionsTabs["t1"] = FirefoxExtensionOptionsTabChrome(
            title = "Ext Options",
            scheme = "https",
            host = "example.org",
            port = -1,
        )
        assertTrue(harness.coordinator.isOptionsTab("t1"))
        harness.coordinator.removeTab("t1")
        assertFalse(harness.coordinator.isOptionsTab("t1"))
    }

    @Test
    fun `user script save validation, frame scope guards, and topping catalog installer wiring`() {
        val harness = Harness()
        val script = sampleUserScript(
            id = "s-top",
            extraHeader = "// @grant none",
            enabled = true,
        )
        harness.userScripts += script

        // Unknown ID on edit returns Missing.
        var missingOutcome: UserScriptSaveOutcome? = null
        harness.coordinator.saveUserScript("does-not-exist", "// ==UserScript==\n// ==/UserScript==") {
            missingOutcome = it
        }
        assertEquals(UserScriptSaveOutcome.Missing, missingOutcome)

        // Invalid script source returns Rejected.
        var rejectedOutcome: UserScriptSaveOutcome? = null
        harness.coordinator.saveUserScript(null, "") { rejectedOutcome = it }
        assertTrue(rejectedOutcome is UserScriptSaveOutcome.Rejected)

        // Collection limit check returns LimitReached.
        repeat(UserScriptParser.MAX_SCRIPTS - 1) { idx ->
            harness.userScripts += script.copy(id = "fill-$idx")
        }
        var limitOutcome: UserScriptSaveOutcome? = null
        harness.coordinator.saveUserScript(null, script.source) { limitOutcome = it }
        assertEquals(UserScriptSaveOutcome.LimitReached, limitOutcome)

        // Frame scope rejects scopes wider than declaredFrameScope and succeeds as no-op when unchanged.
        var sameOriginResult: Boolean? = null
        harness.coordinator.setUserScriptFrameScope("s-top", ToppingFrameScope.SameOrigin) {
            sameOriginResult = it
        }
        assertEquals(false, sameOriginResult)
        var allMatchingResult: Boolean? = null
        harness.coordinator.setUserScriptFrameScope("s-top", ToppingFrameScope.AllMatching) {
            allMatchingResult = it
        }
        assertEquals(false, allMatchingResult)
        assertEquals(
            ToppingFrameScope.Top,
            harness.userScripts.first { it.id == "s-top" }.allowedFrameScope,
        )

        var sameScopeResult: Boolean? = null
        harness.coordinator.setUserScriptFrameScope("s-top", script.allowedFrameScope) {
            sameScopeResult = it
        }
        assertEquals(true, sameScopeResult)

        // Enabling already-enabled script is a true no-op; missing script returns false.
        var alreadyEnabled: Boolean? = null
        harness.coordinator.setUserScriptEnabled("s-top", true) { alreadyEnabled = it }
        assertEquals(true, alreadyEnabled)
        var missingEnable: Boolean? = null
        harness.coordinator.setUserScriptEnabled("missing", false) { missingEnable = it }
        assertEquals(false, missingEnable)

        // Topping catalog installer wiring: refresh dispatches onto repository executor and sets loading state;
        // setEnabled/update return false before catalog is loaded.
        harness.coordinator.refreshToppingCatalog()
        assertTrue(harness.coordinator.isToppingCatalogLoading)
        assertEquals(1, harness.toppingExecutor.pendingCount())

        var enableBeforeCatalog: Boolean? = null
        harness.coordinator.setToppingEnabled("calm-reader", true) { enableBeforeCatalog = it }
        assertEquals(false, enableBeforeCatalog)

        var updateBeforeCatalog: Boolean? = null
        harness.coordinator.updateTopping("calm-reader") { updateBeforeCatalog = it }
        assertEquals(false, updateBeforeCatalog)
    }

    private fun sampleUserScript(
        id: String,
        extraHeader: String = "",
        enabled: Boolean = true,
    ): UserScript {
        val source = buildString {
            appendLine("// ==UserScript==")
            appendLine("// @name $id")
            appendLine("// @match https://example.org/*")
            if (extraHeader.isNotBlank()) appendLine(extraHeader)
            appendLine("// ==/UserScript==")
            appendLine("console.log('$id');")
        }
        return (UserScriptParser.parse(id = id, source = source, enabled = enabled) as UserScriptParseResult.Accepted).script
    }

    private class Harness {
        val tabs = mutableListOf<BrowserTab>()
        val sessions = mutableMapOf<String, FakeSessionPort>()
        val userScripts = mutableListOf<UserScript>()
        val userScriptSupportChanges = mutableListOf<Boolean>()
        val mutedChanges = mutableListOf<Pair<String, Boolean>>()
        val userScriptExecutor = RecordingExecutor()
        val toppingExecutor = RecordingExecutor()
        var selectedTabId = ""
        var nextTabCounter = 0

        val tabOrder = TabOrderController(
            tabs = tabs,
            activeTabs = { tabs.toList() },
            activeProfileId = { "default" },
            automaticSorting = { false },
            isEphemeral = { false },
            onPinnedChanged = { _, _ -> },
            onOrderChanged = {},
            persist = {},
        )

        val factory = FakeEngineFactory()

        val host = object : ExtensionHostCoordinator.Host {
            override val isDestroyed: Boolean = false
            override val usesGeckoEngine: Boolean = true
            override val selectedTabId: String get() = this@Harness.selectedTabId
            override val selectedTab: BrowserTab get() = tab(selectedTabId) ?: tabs.first()
            override val activeProfileId: String = "default"
            override val automaticTabSortingEnabled: Boolean = false
            override val tabs: List<BrowserTab> get() = this@Harness.tabs
            override val userScripts: MutableList<UserScript> get() = this@Harness.userScripts
            override val tabOrder: TabOrderController get() = this@Harness.tabOrder
            override val isEngineFactoryInitialized: Boolean = true
            override val engineFactory: AndroidBrowserEngineFactory get() = factory

            override fun popupHostContext(): Context = allocateStub(StubContext::class.java)
            override fun hasEngineSession(tabId: String): Boolean = tabId in sessions
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort =
                sessions.getOrPut(tabId) { FakeSessionPort(tabId) }
            override fun tab(tabId: String): BrowserTab? = this@Harness.tabs.firstOrNull { it.id == tabId }
            override fun createTab(isIncognito: Boolean, openerTabId: String?): String {
                val id = "new-${++nextTabCounter}"
                this@Harness.tabs += BrowserTab(id = id, lastAccessedAt = nextTabCounter.toLong(), isIncognito = isIncognito)
                this@Harness.selectedTabId = id
                return id
            }
            override fun createUrlTab(url: String, isIncognito: Boolean, openerTabId: String?): String {
                val id = "url-${++nextTabCounter}"
                this@Harness.tabs += BrowserTab(id = id, lastAccessedAt = nextTabCounter.toLong(), url = url, isIncognito = isIncognito)
                this@Harness.selectedTabId = id
                return id
            }
            override fun createBackgroundTab(
                initialUrl: String,
                openerTabId: String?,
                isIncognito: Boolean,
                transientPopup: Boolean,
            ): String {
                val id = "bg-${++nextTabCounter}"
                this@Harness.tabs += BrowserTab(id = id, lastAccessedAt = nextTabCounter.toLong(), url = initialUrl, isIncognito = isIncognito)
                return id
            }
            override fun removeTransientPopupMark(tabId: String) = Unit
            override fun selectTab(tabId: String) {
                this@Harness.selectedTabId = tabId
            }
            override fun closeTab(tabId: String) {
                this@Harness.tabs.removeAll { it.id == tabId }
                sessions.remove(tabId)
            }
            override fun setExtensionTabMuted(tabId: String, muted: Boolean): Boolean {
                mutedChanges += tabId to muted
                return true
            }
            override fun updateEngineUserScripts(scripts: List<UserScript>) = Unit
            override fun onUserScriptSupportChanged(supported: Boolean) {
                userScriptSupportChanges += supported
            }
            override fun postToMainThread(task: () -> Unit) = task()
        }

        val coordinator = ExtensionHostCoordinator(
            appContext = allocateStub(StubContext::class.java),
            userScriptRepository = createUserScriptRepo(userScriptExecutor),
            toppingCatalogRepository = createToppingRepo(toppingExecutor),
            host = host,
        )
    }

    private class RecordingExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun pendingCount(): Int = tasks.size
    }

    private class FakeEngineFactory : AndroidBrowserEngineFactory {
        override val kind = AndroidBrowserEngineKind.GeckoView
        override val capabilities = AndroidBrowserEngineCapabilities.GeckoView
        override val runtimeVersionName: String? = "161.0"

        var recordedChromeHost: GeckoExtensionChromeHost? = null
        var toppingStateListener: ((GeckoToppingHostState) -> Unit)? = null
        var toppingDelegate: GeckoToppingInteractionDelegate? = null
        val identities = mutableMapOf<String, GeckoExtensionSessionIdentity>()
        val clickedActions = mutableListOf<GeckoExtensionActionKey>()
        val releasedPopupViews = mutableListOf<View>()
        val invokedCommands = mutableListOf<UserScriptMenuCommand>()
        var popupDismissed = false

        override fun setExtensionChromeHost(host: GeckoExtensionChromeHost?) {
            recordedChromeHost = host
        }
        override fun clickExtensionAction(key: GeckoExtensionActionKey): Boolean {
            clickedActions += key
            return true
        }
        override fun dismissExtensionPopup() {
            popupDismissed = true
        }
        override fun extensionSessionIdentity(tabId: String): GeckoExtensionSessionIdentity? = identities[tabId]
        override fun prepareSession(tabId: String, session: BrowserEnginePreparedSession): Boolean = true
        override fun createExtensionPopupView(context: Context, session: BrowserEnginePreparedSession): View =
            allocateStub(StubView::class.java)
        override fun releaseExtensionPopupView(view: View) {
            releasedPopupViews += view
        }
        override fun reconcileToppings(scripts: List<UserScript>) = Unit
        override fun setToppingHostStateListener(listener: (GeckoToppingHostState) -> Unit) {
            toppingStateListener = listener
        }
        override fun setToppingInteractionDelegate(delegate: GeckoToppingInteractionDelegate) {
            toppingDelegate = delegate
        }
        override fun invokeToppingMenuCommand(command: UserScriptMenuCommand) {
            invokedCommands += command
        }
        override fun clearToppingValues(scriptId: String) = Unit
        override fun clearBrowsingData(data: GeckoBrowsingData, onComplete: (Boolean) -> Unit) = onComplete(true)
        override fun clearAllData(onComplete: (Boolean) -> Unit) = onComplete(true)
        override fun requestProfileDataDeletion(profileId: String): Boolean = true
        override fun setBlockThirdPartyCookies(blocked: Boolean) = Unit
        override fun setWebRtcProtectionMode(mode: WebRtcProtectionMode) = Unit
        override fun setWebContentFontSizeFactor(factor: Float) = Unit
        override fun create(
            tabId: String,
            profileId: String,
            isolationEnabled: Boolean,
            isPrivate: Boolean,
            contentKind: BrowserEngineContentKind,
            privacyPolicy: GeckoPrivacyPolicy,
            privacyEventSink: GeckoPrivacyEventSink,
            eventSink: BrowserEngineEventSink,
        ): AndroidBrowserEngineSessionPort = FakeSessionPort(tabId)
    }

    private class FakeSessionPort(override val tabId: String) : AndroidBrowserEngineSessionPort {
        override fun execute(command: BrowserEngineCommand) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit
        override fun setScrollListener(listener: BrowserEngineScrollListener?) = Unit
        override fun setContentTargetListener(listener: BrowserContentTargetListener?) = Unit
        override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) = Unit
        override fun setVideoAutoplayBlocked(blocked: Boolean) = Unit
        override fun setAudioMuted(muted: Boolean) = Unit
        override fun executeMediaCommand(command: GeckoMediaCommand) = Unit
        override fun seekMedia(positionMillis: Long) = Unit
        override fun goToHistoryIndex(index: Int) = Unit
        override fun historyUrlAtOffset(offset: Int): String? = null
        override fun extractPageForReader(onComplete: (String?) -> Unit) = onComplete(null)
        override fun updatePrivacyPolicy(
            policy: GeckoPrivacyPolicy,
            reloadOnCookiePermissionChange: Boolean,
            onReady: () -> Unit,
        ) = onReady()
        override fun createView(context: Context): View = throw UnsupportedOperationException()
        override fun awaitContentPresented(listener: () -> Unit) = Unit
        override fun releaseView(view: View) = Unit
        override fun capturePreview(
            targetWidthPx: Int,
            visibleViewHeightPx: Int,
            maximumTargetHeightPx: Int,
            onComplete: (Bitmap?) -> Unit,
        ): BrowserEnginePreviewCapture? = null
        override fun printPage(): Boolean = false
        override fun setDesktopMode(enabled: Boolean) = Unit
        override fun findInPage(query: String, forward: Boolean, onComplete: (GeckoFindResult?) -> Unit) =
            onComplete(null)
        override fun clearFindInPage() = Unit
    }

    private open class StubContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private open class StubView : View(allocateStub(StubContext::class.java))

    private open class StubHandler : Handler()

    private companion object {
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            @Suppress("UNCHECKED_CAST")
            return allocate.invoke(unsafe, clazz) as T
        }

        fun setField(target: Any, name: String, value: Any?) {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            field.set(target, value)
        }

        fun createUserScriptRepo(executor: Executor): UserScriptRepository {
            val repo = allocateStub(UserScriptRepository::class.java)
            setField(repo, "executor", executor)
            setField(repo, "store", allocateStub(UserScriptStore::class.java))
            setField(repo, "dependencyResolver", allocateStub(UserScriptDependencyResolver::class.java))
            return repo
        }

        fun createToppingRepo(executor: Executor): ToppingCatalogRepository {
            val remote = object : ToppingCatalogRemoteSource {
                override fun fetchManifest(): ToppingRemoteResult =
                    ToppingRemoteResult.Failure(ToppingRemoteFailure.Network)
                override fun fetchTopping(entry: dev.sk2andy.materialbrowser.browser.userscript.ToppingCatalogEntry): ToppingRemoteResult =
                    ToppingRemoteResult.Failure(ToppingRemoteFailure.Network)
            }
            return ToppingCatalogRepository(
                store = allocateStub(ToppingCatalogStore::class.java),
                remote = remote,
                executor = executor,
                mainHandler = allocateStub(StubHandler::class.java),
                clock = { 1000L },
            )
        }
    }
}
