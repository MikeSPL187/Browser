package dev.sk2andy.materialbrowser.browser.gecko

import android.content.Context
import android.view.View
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollEvent
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.actions.WebContentTarget
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineContentKind
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEvent
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineEventSink
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.EngineSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowserHistoryState
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowserHistoryStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowserSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoCloseRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoFullscreenStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoMainFrameNavigationRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowserSessionState

class GeckoBrowserEngineAdapterTest {
    @Test
    fun `scroll events are forwarded only while adapter is open`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        val scrollPositions = mutableListOf<Int>()
        adapter.setScrollListener { event -> scrollPositions += event.scrollYPx }

        session.emitScroll(32)
        adapter.execute(BrowserEngineCommands.close())
        session.emitScroll(64)

        assertEquals(listOf(32), scrollPositions)
    }

    @Test
    fun `shared commands are translated to the Gecko session`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.execute(BrowserEngineCommands.load("https://example.com"))
        adapter.execute(BrowserEngineCommands.replaceHistory("https://example.com/source"))
        adapter.execute(BrowserEngineCommands.back())
        adapter.execute(BrowserEngineCommands.forward())
        adapter.execute(BrowserEngineCommands.reload())
        adapter.execute(BrowserEngineCommands.stop())

        assertEquals("https://example.com", session.loadedUrl)
        assertEquals(
            listOf(
                "replace:https://example.com/source",
                "back",
                "forward",
                "reload",
                "stop",
            ),
            session.actions,
        )
    }

    @Test
    fun `trail traversal delegates an exact Gecko history index`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.goToHistoryIndex(2)

        assertEquals(2, session.historyIndex)
    }

    @Test
    fun `history target lookup stays read only and is unavailable after close`() {
        val session = FakeGeckoBrowserSession().apply {
            historyUrls = listOf("https://example.com/one", "https://example.com/two")
            historyCurrentIndex = 1
        }
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        assertEquals("https://example.com/one", adapter.historyUrlAtOffset(-1))
        assertEquals(1, session.historyCurrentIndex)
        adapter.execute(BrowserEngineCommands.close())
        assertNull(adapter.historyUrlAtOffset(-1))
    }

    @Test
    fun `preview capture is delegated with bounded viewport dimensions`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.capturePreview(
            targetWidthPx = 480,
            visibleViewHeightPx = 900,
            maximumTargetHeightPx = 1_440,
            onComplete = {},
        )

        assertEquals(listOf(480, 900, 1_440), session.previewRequest)
    }

    @Test
    fun `find reader and print actions stay behind Gecko session port`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.findInPage(query = "candy", forward = false, onComplete = {})
        adapter.clearFindInPage()
        var readerResult: String? = null
        adapter.extractPageForReader { result -> readerResult = result }

        assertEquals("candy" to false, session.findRequest)
        assertEquals("{\"title\":\"Candy\"}", readerResult)
        assertEquals(listOf("clear-find", "reader"), session.actions)
        assertTrue(adapter.printPage())
        assertEquals(listOf("clear-find", "reader", "print"), session.actions)
    }

    @Test
    fun `idle stop or stop before a later load does not suppress NavigationFailed`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { events += it },
        )

        // Stopping while idle must not arm stopRequested for a subsequent failed navigation.
        adapter.execute(BrowserEngineCommands.stop())
        adapter.execute(BrowserEngineCommands.load("https://unreachable.example"))
        session.emit(
            GeckoBrowserSessionState(
                url = "https://unreachable.example",
                isLoading = true,
                lastNavigationSucceeded = null,
            ),
        )
        session.emit(
            GeckoBrowserSessionState(
                url = "https://unreachable.example",
                isLoading = false,
                lastNavigationSucceeded = false,
                failureDescription = "Host not found",
            ),
        )

        assertEquals(
            listOf(
                BrowserEngineEventType.NavigationStarted,
                BrowserEngineEventType.NavigationFailed,
            ),
            events.map(BrowserEngineEvent::type),
        )
        assertEquals("Host not found", events.last().failureDescription)
    }

    @Test
    fun `privacy gate failure emits NavigationFailed directly without synthetic NavigationStarted`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { events += it },
        )

        session.emit(
            GeckoBrowserSessionState(
                url = "https://mail.example",
                isLoading = false,
                progress = 100,
                lastNavigationSucceeded = false,
                failureDescription = "Candy Privacy host timed out",
            ),
        )

        assertEquals(listOf(BrowserEngineEventType.NavigationFailed), events.map(BrowserEngineEvent::type))
        assertEquals("Candy Privacy host timed out", events.single().failureDescription)
    }

    @Test
    fun `close clears notificationPermissionDecisionProvider on the underlying Gecko session`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setNotificationPermissionDecisionProvider {
            dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision.Allow
        }
        assertTrue(session.notificationPermissionDecisionProvider != null)

        adapter.execute(BrowserEngineCommands.close())
        assertNull(session.notificationPermissionDecisionProvider)
    }

    @Test
    fun `desktop mode stays behind Gecko session port`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setDesktopMode(true)

        assertEquals(true, session.desktopMode)
    }

    @Test
    fun `opaque Gecko state stays behind adapter and rejects restore after close`() {
        val session = FakeGeckoBrowserSession().apply { serializedState = "{native-state}" }
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        assertEquals("{native-state}", adapter.sessionStateSnapshot())
        assertTrue(adapter.restoreSessionState("{restore}"))
        assertEquals("{restore}", session.restoredState)
        adapter.execute(BrowserEngineCommands.close())
        assertNull(adapter.sessionStateSnapshot())
        assertFalse(adapter.restoreSessionState("{stale}"))
    }

    @Test
    fun `engine-neutral EngineSessionState capture and restore stay behind Gecko adapter`() {
        val session = FakeGeckoBrowserSession().apply { serializedState = "{encoded-gecko}" }
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        assertEquals(
            EngineSessionState.Encoded("{encoded-gecko}"),
            adapter.captureSessionState(transient = false),
        )
        assertEquals(
            EngineSessionState.Encoded("{encoded-gecko}"),
            adapter.captureSessionState(transient = true),
        )
        assertTrue(adapter.restoreEngineSessionState(EngineSessionState.Encoded("{restored-gecko}")))
        assertEquals("{restored-gecko}", session.restoredState)

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val platformBundle = allocateInstance.invoke(theUnsafe, android.os.Bundle::class.java) as android.os.Bundle
        assertFalse(
            adapter.restoreEngineSessionState(
                EngineSessionState.PlatformBundle(platformBundle, expectedUrl = "https://example.com/"),
            ),
        )
        assertEquals("{restored-gecko}", session.restoredState)

        adapter.execute(BrowserEngineCommands.close())
        assertNull(adapter.captureSessionState(transient = false))
        assertFalse(adapter.restoreEngineSessionState(EngineSessionState.Encoded("{closed}")))
    }

    @Test
    fun `autoplay policy stays behind Gecko session port`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setVideoAutoplayBlocked(true)

        assertEquals(true, session.autoplayBlocked)
    }

    @Test
    fun `domain mute stays behind Gecko media session port until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setAudioMuted(true)
        adapter.execute(BrowserEngineCommands.close())
        adapter.setAudioMuted(false)

        assertEquals(listOf(true), session.audioMutedStates)
    }

    @Test
    fun `media commands stay behind Gecko session port`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.executeMediaCommand(GeckoMediaCommand.Play)
        adapter.seekMedia(12_500)

        assertEquals(GeckoMediaCommand.Play, session.mediaCommand)
        assertEquals(12_500L, session.seekPositionMillis)
    }

    @Test
    fun `picture in picture compositor state stays behind Gecko session port until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.notifyPictureInPictureModeChanged(true)
        adapter.notifyPictureInPictureModeChanged(true)
        adapter.notifyPictureInPictureModeChanged(false)
        adapter.notifyPictureInPictureModeChanged(false)
        adapter.execute(BrowserEngineCommands.close())
        adapter.notifyPictureInPictureModeChanged(true)

        assertEquals(listOf(true, false), session.pictureInPictureStates)
    }

    @Test
    fun `picture in picture playback intent stays behind Gecko session port until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setPictureInPicturePlaybackExpected(true)
        adapter.setPictureInPicturePlaybackExpected(false)
        adapter.execute(BrowserEngineCommands.close())
        adapter.setPictureInPicturePlaybackExpected(true)

        assertEquals(listOf(true, false), session.pictureInPicturePlaybackStates)
    }

    @Test
    fun `picture in picture restoration acknowledgement stays behind live session`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        val results = mutableListOf<Boolean>()

        adapter.restorePictureInPicturePresentation(results::add)
        adapter.execute(BrowserEngineCommands.close())
        adapter.restorePictureInPicturePresentation(results::add)

        assertEquals(listOf(true, false), results)
        assertEquals(1, session.pictureInPictureRestorationCount)
    }

    @Test
    fun `fullscreen lifecycle stays behind Gecko session port until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        val fullscreenStates = mutableListOf<Boolean>()

        adapter.setFullscreenStateListener { fullscreenStates += it }
        session.emitFullscreen(true)
        adapter.exitFullscreen()
        adapter.execute(BrowserEngineCommands.close())
        session.emitFullscreen(false)
        adapter.exitFullscreen()

        assertEquals(listOf(true), fullscreenStates)
        assertEquals(1, session.exitFullscreenCount)
    }

    @Test
    fun `active tab state is forwarded to Gecko extensions until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        adapter.setActive(true)
        adapter.setActive(false)
        adapter.execute(BrowserEngineCommands.close())
        adapter.setActive(true)

        assertEquals(listOf(true, false), session.activeStates)
    }

    @Test
    fun `long press content targets cross the adapter until close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        val targets = mutableListOf<WebContentTarget>()
        adapter.setContentTargetListener(targets::add)

        session.emitContentTarget(WebContentTarget(linkUrl = "https://example.com/one"))
        adapter.execute(BrowserEngineCommands.close())
        session.emitContentTarget(WebContentTarget(linkUrl = "https://example.com/stale"))

        assertEquals(
            listOf(WebContentTarget(linkUrl = "https://example.com/one")),
            targets,
        )
    }

    @Test
    fun `main frame navigation requests cross adapter and are detached on close`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        val requests = mutableListOf<GeckoMainFrameNavigationRequest>()
        adapter.setNavigationRequestListener { request ->
            requests += request
            GeckoNavigationRequestDecision.Deny
        }
        val request = GeckoMainFrameNavigationRequest(
            url = "https://outside.example/",
            isRedirect = false,
            hasUserGesture = true,
            isDirectNavigation = false,
        )

        assertEquals(GeckoNavigationRequestDecision.Deny, session.emitNavigationRequest(request))
        adapter.execute(BrowserEngineCommands.close())
        assertEquals(GeckoNavigationRequestDecision.Allow, session.emitNavigationRequest(request))

        assertEquals(listOf(request), requests)
    }

    @Test
    fun `Gecko loading transitions become shared navigation events`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        session.emit(
            GeckoBrowserSessionState(
                url = "https://example.com",
                isLoading = true,
                canGoBack = true,
            ),
        )
        session.emit(
            GeckoBrowserSessionState(
                url = "https://example.com/",
                title = "Example",
                isLoading = false,
                progress = 100,
                canGoBack = true,
                lastNavigationSucceeded = true,
            ),
        )

        assertEquals(
            listOf(
                BrowserEngineEventType.NavigationStarted,
                BrowserEngineEventType.NavigationCommitted,
            ),
            events.map(BrowserEngineEvent::type),
        )
        assertEquals("Example", events.last().title)
        assertTrue(events.last().canGoBack)
        assertFalse(events.last().canGoForward)
    }

    @Test
    fun `same document Gecko changes update shared chrome without ending a load`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        session.emit(
            GeckoBrowserSessionState(
                url = "https://example.com/#details",
                title = "Details",
                canGoBack = true,
            ),
        )

        assertEquals(listOf(BrowserEngineEventType.StateChanged), events.map(BrowserEngineEvent::type))
        assertEquals("https://example.com/#details", events.single().address)
        assertEquals("Details", events.single().title)
    }

    @Test
    fun `failed or rejected loads emit failure and close is final`() {
        val session = FakeGeckoBrowserSession(loadAccepted = false)
        val events = mutableListOf<BrowserEngineEvent>()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        adapter.execute(BrowserEngineCommands.load("file:///private.txt"))
        adapter.execute(BrowserEngineCommands.close())
        adapter.execute(BrowserEngineCommands.reload())
        var readerCallbackCount = 0
        var closedReaderResult: String? = "unexpected"
        adapter.extractPageForReader { result ->
            readerCallbackCount += 1
            closedReaderResult = result
        }
        session.emit(GeckoBrowserSessionState(isLoading = true))

        assertEquals(
            listOf(BrowserEngineEventType.NavigationFailed, BrowserEngineEventType.Closed),
            events.map(BrowserEngineEvent::type),
        )
        assertEquals(1, session.closeCount)
        assertEquals(1, readerCallbackCount)
        assertNull(closedReaderResult)
        assertTrue(session.actions.isEmpty())
    }

    @Test
    fun `privacy gate failure is emitted even when it completed before listener attachment`() {
        val session = FakeGeckoBrowserSession(
            initialState = GeckoBrowserSessionState(
                lastNavigationSucceeded = false,
                failureDescription = "Candy Privacy host initialization timed out",
            ),
        )
        val events = mutableListOf<BrowserEngineEvent>()

        GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        assertEquals(listOf(BrowserEngineEventType.NavigationFailed), events.map { it.type })
        assertEquals(
            "Candy Privacy host initialization timed out",
            events.single().failureDescription,
        )
    }

    @Test
    fun `stopped load is not reported as navigation failure`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )
        session.emit(GeckoBrowserSessionState(isLoading = true))

        adapter.execute(BrowserEngineCommands.stop())
        session.emit(
            GeckoBrowserSessionState(
                isLoading = false,
                lastNavigationSucceeded = false,
            ),
        )

        assertEquals(
            listOf(BrowserEngineEventType.NavigationStarted, BrowserEngineEventType.StateChanged),
            events.map(BrowserEngineEvent::type),
        )
    }

    @Test
    fun `late main frame HTTP status is forwarded as shared state`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        session.emit(
            GeckoBrowserSessionState(url = "https://example.com/missing", isLoading = true),
        )
        session.emit(
            GeckoBrowserSessionState(
                url = "https://example.com/missing",
                isLoading = false,
                lastNavigationSucceeded = true,
            ),
        )
        session.emit(
            GeckoBrowserSessionState(
                url = "https://example.com/missing",
                isLoading = false,
                lastNavigationSucceeded = true,
                httpStatusCode = 404,
            ),
        )

        assertEquals(
            listOf(
                BrowserEngineEventType.NavigationStarted,
                BrowserEngineEventType.NavigationCommitted,
                BrowserEngineEventType.StateChanged,
            ),
            events.map(BrowserEngineEvent::type),
        )
        assertEquals(404, events.last().httpStatusCode)
    }

    @Test
    fun `Gecko content process termination detaches dead session but preserves recovery event`() {
        val session = FakeGeckoBrowserSession()
        val events = mutableListOf<BrowserEngineEvent>()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = events::add,
        )

        session.emit(GeckoBrowserSessionState(crashed = true))
        adapter.execute(BrowserEngineCommands.reload())

        assertEquals(listOf(BrowserEngineEventType.Crashed), events.map(BrowserEngineEvent::type))
        assertEquals("Gecko content process terminated", events.single().failureDescription)
        assertTrue(session.actions.isEmpty())
    }

    @Test
    fun `a link preview lets go of its session without closing it`() {
        val session = FakeGeckoBrowserSession()
        var closedCallbacks = 0
        val preview = GeckoBrowserEngineSessionAdapter(
            tabId = "link-peek-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
            contentKind = BrowserEngineContentKind.LinkPeek,
            onClosed = { closedCallbacks++ },
        )

        assertSame(session, preview.detachForAdoption())
        preview.execute(BrowserEngineCommands.reload())

        assertEquals(0, session.closeCount)
        assertEquals(1, closedCallbacks)
        assertTrue(session.actions.isEmpty())
        assertNull(preview.detachForAdoption())
    }

    @Test
    fun `only a link preview hands its session over`() {
        val session = FakeGeckoBrowserSession()
        val tab = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )

        assertNull(tab.detachForAdoption())
        tab.execute(BrowserEngineCommands.reload())
        assertEquals(listOf("reload"), session.actions)
    }

    @Test
    fun `a preview is adopted only into a tab of its own context`() {
        val preview = GeckoBrowserEngineSessionAdapter(
            tabId = "link-peek-1",
            session = FakeGeckoBrowserSession(),
            eventSink = BrowserEngineEventSink { },
            contentKind = BrowserEngineContentKind.LinkPeek,
        )

        assertTrue(preview.sharesContext("profile", isolationEnabled = false, isPrivate = false))
        assertFalse(preview.sharesContext("other", isolationEnabled = false, isPrivate = false))
        assertFalse(preview.sharesContext("profile", isolationEnabled = true, isPrivate = false))
        assertFalse(preview.sharesContext("profile", isolationEnabled = false, isPrivate = true))
    }

    @Test
    fun `an adopted page is announced as a navigation that started and finished`() {
        val loaded = GeckoBrowserSessionState(
            url = "https://example.com/article",
            title = "Article",
            progress = 100,
            canGoBack = true,
            lastNavigationSucceeded = true,
        )
        val events = mutableListOf<BrowserEngineEvent>()
        val tab = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-2",
            session = FakeGeckoBrowserSession(initialState = loaded),
            eventSink = BrowserEngineEventSink { event -> events += event },
            adopted = true,
        )
        events.clear()

        tab.announceAdoptedPage()

        assertEquals(
            listOf(BrowserEngineEventType.NavigationStarted, BrowserEngineEventType.NavigationCommitted),
            events.map(BrowserEngineEvent::type),
        )
        assertEquals(true, events.first().isLoading)
        assertEquals("https://example.com/article", events.last().address)
        assertEquals("Article", events.last().title)
        assertTrue(events.last().canGoBack)
        assertEquals("tab-2", events.last().tabId)
    }

    @Test
    fun `an adopted page still loading is announced as started and finishes on its own`() {
        val loading = GeckoBrowserSessionState(url = "https://example.com/slow", isLoading = true)
        val events = mutableListOf<BrowserEngineEvent>()
        val tab = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-2",
            session = FakeGeckoBrowserSession(initialState = loading),
            eventSink = BrowserEngineEventSink { event -> events += event },
            adopted = true,
        )
        events.clear()

        tab.announceAdoptedPage()

        assertEquals(listOf(BrowserEngineEventType.NavigationStarted), events.map(BrowserEngineEvent::type))
    }

    @Test
    fun `a failed adopted page is announced as a failed navigation`() {
        val failed = GeckoBrowserSessionState(url = "https://example.com/down", lastNavigationSucceeded = false)
        val events = mutableListOf<BrowserEngineEvent>()
        val tab = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-2",
            session = FakeGeckoBrowserSession(initialState = failed),
            eventSink = BrowserEngineEventSink { event -> events += event },
            adopted = true,
        )
        events.clear()

        tab.announceAdoptedPage()

        assertEquals(
            listOf(BrowserEngineEventType.NavigationStarted, BrowserEngineEventType.NavigationFailed),
            events.map(BrowserEngineEvent::type),
        )
    }

    @Test
    fun `a tab that adopted nothing announces nothing`() {
        val loaded = GeckoBrowserSessionState(url = "https://example.com/", lastNavigationSucceeded = true)
        val events = mutableListOf<BrowserEngineEvent>()
        val tab = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = FakeGeckoBrowserSession(initialState = loaded),
            eventSink = BrowserEngineEventSink { event -> events += event },
        )
        events.clear()

        tab.announceAdoptedPage()

        assertTrue(events.isEmpty())
    }

    @Test
    fun `window close requests forward while adapter is open`() {
        val session = FakeGeckoBrowserSession()
        val adapter = GeckoBrowserEngineSessionAdapter(
            tabId = "tab-1",
            session = session,
            eventSink = BrowserEngineEventSink { },
        )
        var closeCount = 0
        adapter.setCloseRequestListener { closeCount += 1 }

        session.emitCloseRequest()
        adapter.execute(BrowserEngineCommands.close())
        session.emitCloseRequest()

        assertEquals(1, closeCount)
    }
}

private class FakeGeckoBrowserSession(
    private val loadAccepted: Boolean = true,
    private val initialState: GeckoBrowserSessionState = GeckoBrowserSessionState(),
) : GeckoBrowserSession {
    override val profileId = "profile"
    override val isPrivate = false

    var loadedUrl: String? = null
    val actions = mutableListOf<String>()
    var closeCount = 0
    var previewRequest: List<Int>? = null
    var findRequest: Pair<String, Boolean>? = null
    var desktopMode: Boolean? = null
    var serializedState: String? = null
    var restoredState: String? = null
    var autoplayBlocked: Boolean? = null
    val audioMutedStates = mutableListOf<Boolean>()
    var mediaCommand: GeckoMediaCommand? = null
    var seekPositionMillis: Long? = null
    var historyIndex: Int? = null
    var historyUrls: List<String> = emptyList()
    var historyCurrentIndex: Int = -1
    val activeStates = mutableListOf<Boolean>()
    val pictureInPictureStates = mutableListOf<Boolean>()
    val pictureInPicturePlaybackStates = mutableListOf<Boolean>()
    var pictureInPictureRestorationCount = 0
    var exitFullscreenCount = 0
    private var listener: GeckoBrowserSessionStateListener? = null
    private var historyListener: GeckoBrowserHistoryStateListener? = null
    private var scrollListener: BrowserEngineScrollListener? = null
    private var contentTargetListener: BrowserContentTargetListener? = null
    private var navigationRequestListener: GeckoNavigationRequestListener? = null
    private var closeRequestListener: GeckoCloseRequestListener? = null
    private var fullscreenStateListener: GeckoFullscreenStateListener? = null
    @JvmField
    var notificationPermissionDecisionProvider: ((String) -> dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision)? = null

    override fun setNotificationPermissionDecisionProvider(
        provider: ((String) -> dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision)?,
    ) {
        notificationPermissionDecisionProvider = provider
    }

    override fun setStateListener(listener: GeckoBrowserSessionStateListener?) {
        this.listener = listener
        listener?.onStateChanged(initialState)
    }

    override fun setHistoryStateListener(listener: GeckoBrowserHistoryStateListener?) {
        historyListener = listener
    }

    override fun setContentTargetListener(listener: BrowserContentTargetListener?) {
        contentTargetListener = listener
    }

    override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) {
        navigationRequestListener = listener
    }

    override fun setCloseRequestListener(listener: GeckoCloseRequestListener?) {
        closeRequestListener = listener
    }

    override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit

    override fun setFullscreenStateListener(listener: GeckoFullscreenStateListener?) {
        fullscreenStateListener = listener
    }

    override fun setScrollListener(listener: BrowserEngineScrollListener?) {
        scrollListener = listener
    }

    override fun setVideoAutoplayBlocked(blocked: Boolean) {
        autoplayBlocked = blocked
    }

    override fun setAudioMuted(muted: Boolean) {
        audioMutedStates += muted
    }

    override fun executeMediaCommand(command: GeckoMediaCommand) {
        mediaCommand = command
    }

    override fun seekMedia(positionMillis: Long) {
        seekPositionMillis = positionMillis
    }

    override fun notifyPictureInPictureModeChanged(inPictureInPicture: Boolean) {
        pictureInPictureStates += inPictureInPicture
    }

    override fun setPictureInPicturePlaybackExpected(expected: Boolean) {
        pictureInPicturePlaybackStates += expected
    }

    override fun restorePictureInPicturePresentation(onResult: (Boolean) -> Unit) {
        pictureInPictureRestorationCount++
        onResult(true)
    }

    override fun exitFullscreen() {
        exitFullscreenCount++
    }

    override fun goToHistoryIndex(index: Int) {
        historyIndex = index
    }

    override fun historyUrlAtOffset(offset: Int): String? =
        historyUrls.getOrNull(historyCurrentIndex + offset)

    override fun createView(context: Context): View = error("Not used by this unit test")

    override fun awaitContentPresented(listener: () -> Unit) = listener()

    override fun releaseView(view: View) = Unit

    override fun setActive(active: Boolean) {
        activeStates += active
    }

    fun emitFullscreen(fullscreen: Boolean) {
        fullscreenStateListener?.onStateChanged(fullscreen)
    }

    override fun capturePreview(
        targetWidthPx: Int,
        visibleViewHeightPx: Int,
        maximumTargetHeightPx: Int,
        onComplete: (android.graphics.Bitmap?) -> Unit,
    ): BrowserEnginePreviewCapture {
        previewRequest = listOf(targetWidthPx, visibleViewHeightPx, maximumTargetHeightPx)
        return BrowserEnginePreviewCapture { }
    }

    override fun findInPage(
        query: String,
        forward: Boolean,
        onComplete: (GeckoFindResult?) -> Unit,
    ) {
        findRequest = query to forward
        onComplete(
            GeckoFindResult(
                activeMatchOrdinal = 0,
                matchCount = 1,
                isDoneCounting = true,
            ),
        )
    }

    override fun clearFindInPage() {
        actions += "clear-find"
    }

    override fun extractPageForReader(onComplete: (String?) -> Unit) {
        actions += "reader"
        onComplete("{\"title\":\"Candy\"}")
    }

    override fun printPage(): Boolean {
        actions += "print"
        return true
    }

    override fun setDesktopMode(enabled: Boolean) {
        desktopMode = enabled
    }

    override fun sessionStateSnapshot(): String? = serializedState

    override fun restoreSessionState(encodedState: String): Boolean {
        restoredState = encodedState
        return true
    }

    override fun loadUrl(url: String): Boolean {
        loadedUrl = url
        return loadAccepted
    }

    override fun replaceHistoryUrl(url: String): Boolean {
        actions += "replace:$url"
        return loadAccepted
    }

    override fun goBack() {
        actions += "back"
    }

    override fun goForward() {
        actions += "forward"
    }

    override fun reload() {
        actions += "reload"
    }

    override fun stop() {
        actions += "stop"
    }

    override fun close() {
        closeCount += 1
    }

    fun emit(state: GeckoBrowserSessionState) {
        listener?.onStateChanged(state)
    }

    fun emitHistory(state: GeckoBrowserHistoryState) {
        historyListener?.onHistoryStateChanged(state)
    }

    fun emitScroll(scrollYPx: Int) {
        scrollListener?.onScrollChanged(BrowserEngineScrollEvent(scrollYPx))
    }

    fun emitContentTarget(target: WebContentTarget) {
        contentTargetListener?.onLongPress(target)
    }

    fun emitNavigationRequest(
        request: GeckoMainFrameNavigationRequest,
    ): GeckoNavigationRequestDecision = navigationRequestListener?.onNavigationRequest(request)
        ?: GeckoNavigationRequestDecision.Allow

    fun emitCloseRequest() {
        closeRequestListener?.onCloseRequest()
    }
}
