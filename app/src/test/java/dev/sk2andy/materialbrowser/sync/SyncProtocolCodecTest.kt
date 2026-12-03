package dev.sk2andy.materialbrowser.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.json.JSONObject

class SyncProtocolCodecTest {
    @Test
    fun `bootstrap requires exact versioned shape and immutable KDF parameters`() {
        val valid = """{
            "protocolVersion":1,"cryptoVersion":1,"workspaceId":"workspace_1",
            "serverEpoch":"epoch_1","initialized":false,
            "kdf":{"algorithm":"argon2id-v1","salt":"AAAAAAAAAAAAAAAAAAAAAA","memoryKiB":65536,"iterations":3,"parallelism":4,"keyBytes":32},
            "recoveryEnvelope":null
        }""".trimIndent()
        assertEquals("workspace_1", SyncProtocolCodec.decodeBootstrap(valid).workspaceId)
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeBootstrap(valid.replace("\"parallelism\":4", "\"parallelism\":1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeBootstrap(valid.replace("\"recoveryEnvelope\":null", "\"recoveryEnvelope\":null,\"passphrase\":\"leak\""))
        }
    }

    @Test
    fun `tab payload rejects extra fields duplicates and internal URLs`() {
        val valid = """{
            "schemaVersion":1,"capturedAt":"2026-09-02T10:00:00Z","tabs":[
              {"candyId":"tab-1","windowId":0,"index":0,"groupId":null,"active":true,"pinned":false,"title":"Tab","url":"https://example.com/"}
            ]
        }""".trimIndent()
        assertEquals("tab-1", SyncProtocolCodec.decodeTabSnapshot(valid).tabs.single().candyId)
        assertEquals(
            "tab:desktop.1",
            SyncProtocolCodec.decodeTabSnapshot(valid.replace("tab-1", "tab:desktop.1")).tabs.single().candyId,
        )
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeTabSnapshot(valid.replace("\"title\":\"Tab\"", "\"title\":\"Tab\",\"secret\":true"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeTabSnapshot(valid.replace("https://example.com/", "file:///secret"))
        }
        val duplicate = JSONObject(valid).also { root ->
            val tabs = root.getJSONArray("tabs")
            tabs.put(JSONObject(tabs.getJSONObject(0).toString()))
        }.toString()
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeTabSnapshot(duplicate)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeTabSnapshot("$valid {}")
        }
    }

    @Test
    fun `device icon accepts only shared descriptor shape`() {
        assertEquals(
            SyncDeviceIconDescriptor("phone", 42),
            SyncProtocolCodec.decodeDeviceIcon("""{"schemaVersion":1,"catalogId":"phone","accentHue":42}"""),
        )
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeDeviceIcon("""{"schemaVersion":1,"catalogId":"phone","accentHue":360}""")
        }
    }

    @Test
    fun `v2 delta accepts shared maximum ciphertext and rejects larger input`() {
        val ciphertext = "A".repeat(262_166)
        fun response(value: String) = """{
            "changes":[{
              "changeId":"change-1","mutationId":"mutation-1","workspaceId":"workspace-1",
              "deviceId":"writer-1","entity":"tabs","entityId":"target-1","operation":"delta",
              "baseRevision":"0","revision":"1","schemaVersion":2,"cryptoVersion":1,"keyVersion":1,
              "nonce":"AAAAAAAAAAAAAAAA","ciphertext":"$value"
            }],"nextCursor":"epoch-1.1","hasMore":false
        }""".trimIndent()

        assertEquals(ciphertext, SyncProtocolCodec.decodeDeltaPull(response(ciphertext)).changes.single().ciphertext)
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeDeltaPull(response("${ciphertext}A"))
        }
    }

    @Test
    fun `v2 delta pull accepts optional compactedBeforeSequence and rejects invalid values`() {
        val withCompacted = """{
            "changes":[],
            "nextCursor":"epoch-1.4",
            "hasMore":false,
            "compactedBeforeSequence":"2"
        }""".trimIndent()
        val page = SyncProtocolCodec.decodeDeltaPull(withCompacted)
        assertEquals(2L, page.compactedBeforeSequence)
        assertEquals("epoch-1.4", page.nextCursor)

        val withoutCompacted = """{"changes":[],"nextCursor":"epoch-1.4","hasMore":false}"""
        assertEquals(null, SyncProtocolCodec.decodeDeltaPull(withoutCompacted).compactedBeforeSequence)

        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeDeltaPull("""{"changes":[],"nextCursor":"epoch-1.4","hasMore":false,"compactedBeforeSequence":"01"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeDeltaPull("""{"changes":[],"nextCursor":"epoch-1.4","hasMore":false,"unexpected":"field"}""")
        }
    }

    @Test
    fun `v2 checkpoint plaintext and envelope codecs validate strict schema`() {
        val checkpoint = SyncTabCheckpoint(
            targetDeviceId = "desktop-1",
            revision = 5L,
            tabs = listOf(SyncTab("tab-1", 0, 0, null, true, false, "Home", "https://example.com/")),
        )
        val encodedPayload = SyncProtocolCodec.encodeTabCheckpoint(checkpoint)
        assertEquals(checkpoint, SyncProtocolCodec.decodeTabCheckpoint(encodedPayload))
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeTabCheckpoint(encodedPayload.replace("\"schemaVersion\":2", "\"schemaVersion\":1"))
        }

        val rawEnvelope = """{
            "workspaceId":"workspace-1","targetDeviceId":"desktop-1","revision":"5",
            "schemaVersion":2,"cryptoVersion":1,"keyVersion":1,
            "nonce":"AAAAAAAAAAAAAAAA","ciphertext":"AAAAAAAAAAAAAAAAAAAAAA",
            "updatedAt":"2026-12-03T12:00:00Z"
        }""".trimIndent()
        val decodedEnvelope = SyncProtocolCodec.decodeEncryptedCheckpoint(rawEnvelope)
        assertEquals("workspace-1", decodedEnvelope.workspaceId)
        assertEquals("desktop-1", decodedEnvelope.targetDeviceId)
        assertEquals(5L, decodedEnvelope.revision)
        assertEquals("2026-12-03T12:00:00Z", decodedEnvelope.updatedAt)

        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeEncryptedCheckpoint(rawEnvelope.replace("\"keyVersion\":1", "\"keyVersion\":2"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncProtocolCodec.decodeEncryptedCheckpoint(rawEnvelope.replace("\"updatedAt\":\"2026-12-03T12:00:00Z\"", "\"updatedAt\":\"2026-12-03T12:00:00Z\",\"extra\":1"))
        }
    }
}
