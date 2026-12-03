package dev.sk2andy.materialbrowser.browser.systemwebview

import dev.sk2andy.materialbrowser.browser.WebContentTopInsetScript
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemWebViewTopInsetBridgeTest {
    private val validToken = "a".repeat(32)
    private val sampleState = SystemWebViewTopInsetBridge.State(
        topInsetPx = 112,
        viewportCoverAllowed = true,
        navigationGeneration = 4,
        policyRevision = 9L,
        safeAreaLayoutQuietPeriodMillis = 350,
        safeAreaRequiredFailureCount = 2,
        nativeTopHeaderEnabled = true,
        performanceDiagnosticsEnabled = true,
    )

    @Test
    fun `stateMessageJson serializes version, type, reconfigure flag, and all state fields`() {
        val reconcileJson = JSONObject(
            SystemWebViewTopInsetBridge.stateMessageJson(sampleState, reconfigure = false),
        )
        assertEquals(1, reconcileJson.getInt("v"))
        assertEquals("state", reconcileJson.getString("type"))
        assertFalse(reconcileJson.getBoolean("reconfigure"))
        assertEquals(112, reconcileJson.getInt("topInsetPx"))
        assertTrue(reconcileJson.getBoolean("viewportCoverAllowed"))
        assertEquals(4, reconcileJson.getInt("navigationGeneration"))
        assertEquals(9L, reconcileJson.getLong("policyRevision"))
        assertEquals(350, reconcileJson.getInt("safeAreaLayoutQuietPeriodMillis"))
        assertEquals(2, reconcileJson.getInt("safeAreaRequiredFailureCount"))
        assertTrue(reconcileJson.getBoolean("nativeTopHeaderEnabled"))
        assertTrue(reconcileJson.getBoolean("performanceDiagnosticsEnabled"))

        val reconfigureJson = JSONObject(
            SystemWebViewTopInsetBridge.stateMessageJson(
                sampleState.copy(viewportCoverAllowed = false, performanceDiagnosticsEnabled = false),
                reconfigure = true,
            ),
        )
        assertTrue(reconfigureJson.getBoolean("reconfigure"))
        assertFalse(reconfigureJson.getBoolean("viewportCoverAllowed"))
        assertFalse(reconfigureJson.getBoolean("performanceDiagnosticsEnabled"))
    }

    @Test
    fun `parseClientMessage accepts valid ready and fallback messages and sanitizes themeColor`() {
        assertEquals(
            SystemWebViewTopInsetBridge.ClientMessage.Ready,
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"ready"}""",
                validToken,
            ),
        )

        val fallback = SystemWebViewTopInsetBridge.parseClientMessage(
            """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":3,"policyRevision":7,"themeColor":"  #112233  ","isTopHeader":true}""",
            validToken,
        ) as SystemWebViewTopInsetBridge.ClientMessage.Fallback
        assertEquals(3, fallback.navigationGeneration)
        assertEquals(7L, fallback.policyRevision)
        assertEquals("#112233", fallback.themeColor)
        assertTrue(fallback.isTopHeader)

        val longColor = "a".repeat(80)
        val truncatedFallback = SystemWebViewTopInsetBridge.parseClientMessage(
            """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":0,"policyRevision":0,"themeColor":"$longColor","isTopHeader":false}""",
            validToken,
        ) as SystemWebViewTopInsetBridge.ClientMessage.Fallback
        assertEquals("a".repeat(64), truncatedFallback.themeColor)
        assertFalse(truncatedFallback.isTopHeader)

        val controlCharFallback = SystemWebViewTopInsetBridge.parseClientMessage(
            """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":1,"policyRevision":2,"themeColor":"#fff\r\n","isTopHeader":false}""",
            validToken,
        ) as SystemWebViewTopInsetBridge.ClientMessage.Fallback
        assertNull(controlCharFallback.themeColor)
    }

    @Test
    fun `parseClientMessage rejects missing, oversized, wrong-version, bad-token, and negative messages`() {
        assertNull(SystemWebViewTopInsetBridge.parseClientMessage(null, validToken))
        assertNull(SystemWebViewTopInsetBridge.parseClientMessage("", validToken))
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                "x".repeat(SystemWebViewTopInsetBridge.MAX_MESSAGE_LENGTH + 1),
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":2,"token":"$validToken","type":"ready"}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"wrong-token","type":"ready"}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"unknown"}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":-1,"policyRevision":1}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":1,"policyRevision":-1}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"fallback","navigationGeneration":1.5,"policyRevision":1}""",
                validToken,
            ),
        )
    }

    @Test
    fun `script installs frozen bridge global with token and JSON stringify postMessage captured in closure`() {
        val script = SystemWebViewTopInsetBridge.script(validToken, sampleState)

        assertTrue(script.contains(SystemWebViewTopInsetBridge.NAME))
        assertTrue(script.contains("const stringify = JSON.stringify;"))
        assertTrue(script.contains("const parse = JSON.parse;"))
        assertTrue(script.contains("const post = bridge.postMessage.bind(bridge);"))
        assertTrue(script.contains("post(stringify({"))
        assertFalse(script.contains("bridge.postMessage(JSON.stringify("))
        assertTrue(script.contains("globalThis.${WebContentTopInsetScript.bridgeName} = Object.freeze("))
        assertTrue(script.contains("__candySystemTopInsetBridgeInstalled"))
        assertTrue(script.contains("__candyReconfigureContentTopInset"))
        assertTrue(script.contains("__candyReconcileContentTopInset"))
        assertTrue(script.contains("type: \"ready\""))
        assertFalse(script.contains("token: ()"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `script rejects invalid bridge token`() {
        SystemWebViewTopInsetBridge.script("short';alert(1);//", sampleState)
    }

    @Test
    fun `parseClientMessage accepts valid reader-available messages and rejects malformed ones`() {
        val parsed = SystemWebViewTopInsetBridge.parseClientMessage(
            """{"v":1,"token":"$validToken","type":"reader-available","navigationGeneration":5,"policyRevision":3,"available":true}""",
            validToken,
        ) as SystemWebViewTopInsetBridge.ClientMessage.ReaderAvailable
        assertEquals(5, parsed.navigationGeneration)
        assertEquals(3L, parsed.policyRevision)
        assertTrue(parsed.available)

        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"reader-available","navigationGeneration":5,"policyRevision":3,"available":"yes"}""",
                validToken,
            ),
        )
        assertNull(
            SystemWebViewTopInsetBridge.parseClientMessage(
                """{"v":1,"token":"$validToken","type":"reader-available","navigationGeneration":-1,"policyRevision":3,"available":true}""",
                validToken,
            ),
        )
        assertTrue(SystemWebViewTopInsetBridge.readerProbeScript.contains("__candyReportReaderAvailable"))
        assertTrue(SystemWebViewTopInsetBridge.readerProbeScript.contains("readerAvailable"))
    }
}
