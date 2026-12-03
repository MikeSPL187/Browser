package dev.sk2andy.materialbrowser.browser.gecko.webpush

import java.lang.reflect.Proxy
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.WebSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FossWebPushProtocolTest {
    @Test
    fun `first hello omits persistent identifier and subsequent hello restores channels`() {
        val first = Json.parseToJsonElement(FossWebPushProtocol.hello(null, emptyList())) as JsonObject
        assertFalse("uaid" in first)
        assertEquals(JsonPrimitive(true), first["use_webpush"])

        val next = Json.parseToJsonElement(
            FossWebPushProtocol.hello(
                uaid = "0123456789abcdef0123456789abcdef",
                channelIds = listOf("11111111-2222-3333-4444-555555555555"),
            ),
        ) as JsonObject
        assertEquals(JsonPrimitive("0123456789abcdef0123456789abcdef"), next["uaid"])
        assertEquals(1, (next["channelIDs"] as JsonArray).size)
    }

    @Test
    fun `register sends padded VAPID key and acknowledgement keeps opaque version`() {
        val key = ByteArray(65) { it.toByte() }
        val request = Json.parseToJsonElement(
            FossWebPushProtocol.register("11111111-2222-3333-4444-555555555555", key),
        ) as JsonObject
        assertEquals(
            Base64.getUrlEncoder().encodeToString(key),
            (request["key"] as JsonPrimitive).content,
        )

        val ack = Json.parseToJsonElement(
            FossWebPushProtocol.acknowledge(
                "11111111-2222-3333-4444-555555555555",
                JsonPrimitive("opaque:version"),
            ),
        ) as JsonObject
        val update = (ack["updates"] as JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive("opaque:version"), update["version"])
        assertEquals(JsonPrimitive(100), update["code"])
    }

    @Test
    fun `notification parser preserves headers and rejects oversized data`() {
        val message = FossWebPushProtocol.decode(
            """{"messageType":"notification","channelID":"11111111-2222-3333-4444-555555555555","version":"v1","data":"AQID","headers":{"encoding":"aes128gcm"}}""",
        ) as FossWebPushServerMessage.Notification
        assertEquals("v1", (message.version as JsonPrimitive).content)
        assertEquals("AQID", message.data)
        assertEquals("aes128gcm", message.headers["encoding"])
        assertNull(FossWebPushProtocol.decode("{"))
        assertNull(FossWebPushProtocol.decode("x".repeat(128 * 1_024 + 1)))
    }

    @Test
    fun `private Gecko origin attributes never qualify for persistence`() {
        assertTrue(FossWebPushScopeRules.isPersistentScope("https://example.com/sw/"))
        assertTrue(FossWebPushScopeRules.isPersistentScope("https://example.com/sw/^userContextId=2"))
        assertFalse(FossWebPushScopeRules.isPersistentScope("https://example.com/sw/^privateBrowsingId=1"))
        assertFalse(FossWebPushScopeRules.isPersistentScope("https://example.com/sw/^userContextId=2&privateBrowsingId=2"))
        assertFalse(FossWebPushScopeRules.isPersistentScope("https://example.com/sw/", isPrivate = true))
        assertFalse(FossWebPushScopeRules.isPersistentScope("http://example.com/sw/"))
        assertFalse(FossWebPushScopeRules.isSecureEndpoint("http://push.example.com/endpoint"))
    }

    @Test
    fun `isolated profile matching requires exact Gecko context attribute`() {
        val owned = "https://example.com/sw/^geckoViewSessionContextId=gvctx616c706861"
        assertTrue(FossWebPushScopeRules.belongsToIsolatedProfile(owned, "alpha"))
        assertFalse(FossWebPushScopeRules.belongsToIsolatedProfile(owned, "alph"))
        assertFalse(FossWebPushScopeRules.belongsToIsolatedProfile(
            "https://example.com/sw/^geckoViewSessionContextId=gvctx616c70686100",
            "alpha",
        ))
        assertFalse(FossWebPushScopeRules.belongsToIsolatedProfile(
            "https://example.com/sw/^geckoViewSessionContextId=gvctx616c706861&geckoViewSessionContextId=gvctx616c706861",
            "alpha",
        ))
        assertFalse(FossWebPushScopeRules.belongsToIsolatedProfile("https://example.com/sw/", "alpha"))
    }

    @Test
    fun `decodePayload classifies malformed Base64url and oversized payloads as invalid for acknowledgement`() {
        assertEquals(
            FossWebPushTransport.DecodedPayload.Valid(null),
            FossWebPushTransport.decodePayload(null),
        )
        val valid = FossWebPushTransport.decodePayload("AQID")
        assertTrue(valid is FossWebPushTransport.DecodedPayload.Valid)
        assertTrue(
            byteArrayOf(1, 2, 3).contentEquals(
                (valid as FossWebPushTransport.DecodedPayload.Valid).bytes,
            ),
        )
        assertEquals(
            FossWebPushTransport.DecodedPayload.Invalid,
            FossWebPushTransport.decodePayload("not!valid!base64***"),
        )
        val oversized = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ByteArray(FossWebPushTransport.MAX_PAYLOAD_BYTES + 1),
        )
        assertEquals(
            FossWebPushTransport.DecodedPayload.Invalid,
            FossWebPushTransport.decodePayload(oversized),
        )
    }

    @Test
    fun `removeProfileSubscriptions trims pendingUnregister to cap instead of failing profile deletion`() {
        val dummyKeys = WebPushKeyMaterial(
            publicKey = ByteArray(65) { 1 },
            privateKeyPkcs8 = ByteArray(32) { 2 },
            authSecret = ByteArray(16) { 3 },
        )
        val alphaScope1 = "https://site1.example/sw/^geckoViewSessionContextId=gvctx616c706861"
        val alphaScope2 = "https://site2.example/sw/^geckoViewSessionContextId=gvctx616c706861"
        val otherScope = "https://site3.example/sw/^geckoViewSessionContextId=gvctx62657461"
        val existingPending = List(FossWebPushTransport.MAX_PENDING_UNREGISTER) { idx -> "old-$idx" }
        val state = FossWebPushState(
            uaid = "0123456789abcdef0123456789abcdef",
            subscriptions = listOf(
                FossPushSubscription(alphaScope1, "https://push.example/1", "ch-alpha-1", null, dummyKeys),
                FossPushSubscription(alphaScope2, "https://push.example/2", "ch-alpha-2", null, dummyKeys),
                FossPushSubscription(otherScope, "https://push.example/3", "ch-other-1", null, dummyKeys),
            ),
            pendingUnregister = existingPending,
            deliveredVersions = mapOf(
                "ch-alpha-1" to listOf("v1"),
                "ch-other-1" to listOf("v2"),
            ),
        )

        val (updated, removedScopes) = FossWebPushTransport.removeProfileSubscriptionsFromState(state, "alpha")

        assertEquals(listOf(alphaScope1, alphaScope2), removedScopes)
        assertEquals(listOf("ch-other-1"), updated.subscriptions.map(FossPushSubscription::channelId))
        assertEquals(FossWebPushTransport.MAX_PENDING_UNREGISTER, updated.pendingUnregister.size)
        assertEquals(listOf("ch-alpha-1", "ch-alpha-2"), updated.pendingUnregister.takeLast(2))
        assertFalse("old-0" in updated.pendingUnregister)
        assertFalse("old-1" in updated.pendingUnregister)
        assertFalse("ch-alpha-1" in updated.deliveredVersions)
        assertEquals(listOf("v2"), updated.deliveredVersions["ch-other-1"])
    }

    @Test
    fun `web push client sets connectTimeout and non-graceful close cancels socket immediately`() {
        val client = FossWebPushTransport.newWebSocketClient()
        assertEquals(FossWebPushTransport.OPEN_TIMEOUT_MILLIS.toInt(), client.connectTimeoutMillis)

        var closeCount = 0
        var cancelCount = 0
        var lastCloseCode: Int? = null
        val fakeSocket = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, args ->
            when (method.name) {
                "close" -> {
                    closeCount++
                    lastCloseCode = args?.getOrNull(0) as? Int
                    true
                }
                "cancel" -> {
                    cancelCount++
                    Unit
                }
                else -> null
            }
        } as WebSocket

        FossWebPushTransport.closeSocket(fakeSocket, graceful = false)
        assertEquals(1, cancelCount)
        assertEquals(0, closeCount)

        FossWebPushTransport.closeSocket(fakeSocket, graceful = true)
        assertEquals(1, cancelCount)
        assertEquals(1, closeCount)
        assertEquals(1000, lastCloseCode)
    }
}
