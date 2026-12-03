package dev.sk2andy.materialbrowser.browser.safety.ota

import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import dev.sk2andy.materialbrowser.blocking.SsrfSafeDns
import dev.sk2andy.materialbrowser.blocking.SsrfSafeOkHttp
import java.io.File
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SignedListOtaUpdaterTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `empty pinnedPublicKeys returns SkippedNoTrustedKeys with zero HTTP calls`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val calls = AtomicInteger(0)
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient {
                calls.incrementAndGet()
                error("should not hit network")
            },
        )
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = "https://updates.example.com/threat_hosts.manifest.json",
            minVersion = 100L,
            publicKeys = emptyList(),
            payloadValidator = { true },
        )

        assertEquals(OtaUpdateOutcome.SkippedNoTrustedKeys("threat_hosts"), updater.updateFeed(spec))
        assertEquals(0, calls.get())
    }

    @Test
    fun `non-https manifestUrl and payloadUrl are rejected without downloading payload`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val calls = AtomicInteger(0)
        val payload = "evil.example\n".toByteArray()
        val manifestWithHttpPayload = signedManifestJson(
            keyPair = kp,
            listId = "threat_hosts",
            version = 200L,
            payload = payload,
            payloadUrl = "http://updates.example.com/threat_hosts.txt",
        )
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                calls.incrementAndGet()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(manifestWithHttpPayload.toByteArray().toResponseBody("application/json".toMediaTypeOrNull()))
                    .build()
            },
        )

        val httpManifestSpec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = "http://updates.example.com/threat_hosts.manifest.json",
            minVersion = 100L,
            publicKeys = listOf(pub),
            payloadValidator = { true },
        )
        assertEquals(
            OtaUpdateOutcome.InvalidResponse("threat_hosts", "unsafe-manifest-url"),
            updater.updateFeed(httpManifestSpec),
        )
        assertEquals(0, calls.get())

        val httpsManifestSpec = httpManifestSpec.copy(
            manifestUrl = "https://updates.example.com/threat_hosts.manifest.json",
        )
        val outcome = updater.updateFeed(httpsManifestSpec)
        assertTrue(outcome is OtaUpdateOutcome.InvalidResponse)
        assertEquals(1, calls.get())
    }

    @Test
    fun `ssrf private ip resolution is blocked with VerificationFailed blocked-address`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val ssrfClient = SsrfSafeOkHttp.newClient(
            dns = SsrfSafeDns { listOf(InetAddress.getByName("127.0.0.1")) },
        )
        val updater = SignedListOtaUpdater(store = store, callFactory = ssrfClient)
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = "https://updates.example.com/threat_hosts.manifest.json",
            minVersion = 100L,
            publicKeys = listOf(pub),
            payloadValidator = { true },
        )

        assertEquals(
            OtaUpdateOutcome.VerificationFailed("threat_hosts", "blocked-address"),
            updater.updateFeed(spec),
        )
    }

    @Test
    fun `invalid manifest signature fails before payload download`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val trustedKp = generateKeyPair()
        val untrustedKp = generateKeyPair()
        val trustedPub = rawPublicKey(trustedKp)
        val payload = "evil.example\n".toByteArray()
        val untrustedManifest = signedManifestJson(
            keyPair = untrustedKp,
            listId = "threat_hosts",
            version = 200L,
            payload = payload,
            payloadUrl = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/threat_hosts.txt",
        )
        val payloadCalls = AtomicInteger(0)
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                val url = request.url.toString()
                if (url.endsWith(".manifest.json")) {
                    okResponse(request, untrustedManifest.toByteArray(), "application/json")
                } else {
                    payloadCalls.incrementAndGet()
                    okResponse(request, payload, "text/plain")
                }
            },
        )
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = "https://updates.example.com/threat_hosts.manifest.json",
            minVersion = 100L,
            publicKeys = listOf(trustedPub),
            payloadValidator = { true },
        )

        assertEquals(
            OtaUpdateOutcome.VerificationFailed("threat_hosts", "invalid-signature"),
            updater.updateFeed(spec),
        )
        assertEquals(0, payloadCalls.get())
    }

    @Test
    fun `valid signed feed installs atomically, invokes onListUpdated, and skips redundant payload on rerun`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\nevil.example\n".toByteArray()
        val manifestUrl = "https://updates.example.com/threat_hosts.manifest.json"
        val payloadUrl = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/threat_hosts.txt"
        val manifestJson = signedManifestJson(
            keyPair = kp,
            listId = "threat_hosts",
            version = 2026120200L,
            payload = payload,
            payloadUrl = payloadUrl,
        )
        val payloadFetches = AtomicInteger(0)
        val updatedIds = mutableListOf<String>()
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                when (request.url.toString()) {
                    manifestUrl -> okResponse(request, manifestJson.toByteArray(), "application/json")
                    payloadUrl -> {
                        payloadFetches.incrementAndGet()
                        okResponse(request, payload, "text/plain")
                    }
                    else -> error("unexpected url ${request.url}")
                }
            },
            onListUpdated = { updatedIds += it },
        )
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = manifestUrl,
            minVersion = 2026120100L,
            publicKeys = listOf(pub),
            payloadValidator = { bytes -> runCatching { SortedHostIndex.from(bytes) }.isSuccess },
        )

        assertEquals(OtaUpdateOutcome.Updated("threat_hosts", 2026120200L), updater.updateFeed(spec))
        assertEquals(listOf("threat_hosts"), updatedIds)
        assertEquals(1, payloadFetches.get())
        assertArrayEquals(payload, store.readVerified("threat_hosts", listOf(pub), 2026120100L))

        // Second run sees current version == 2026120200L and returns UpToDate without re-fetching payload.
        assertEquals(OtaUpdateOutcome.UpToDate("threat_hosts", 2026120200L), updater.updateFeed(spec))
        assertEquals(1, payloadFetches.get())
        assertEquals(listOf("threat_hosts"), updatedIds)
    }

    @Test
    fun `trusted-signed manifest with untrusted payloadUrl host is rejected before payload fetch`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "evil.example\n".toByteArray()
        val manifestUrl = "https://updates.example.com/threat_hosts.manifest.json"
        val payloadUrl = "https://updates.example.com/threat_hosts.txt"
        val manifestJson = signedManifestJson(
            keyPair = kp,
            listId = "threat_hosts",
            version = 2026120200L,
            payload = payload,
            payloadUrl = payloadUrl,
        )
        val payloadFetches = AtomicInteger(0)
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                when (request.url.toString()) {
                    manifestUrl -> okResponse(request, manifestJson.toByteArray(), "application/json")
                    else -> {
                        payloadFetches.incrementAndGet()
                        okResponse(request, payload, "text/plain")
                    }
                }
            },
        )
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = manifestUrl,
            minVersion = 2026120100L,
            publicKeys = listOf(pub),
            payloadValidator = { bytes -> runCatching { SortedHostIndex.from(bytes) }.isSuccess },
        )

        val outcome = updater.updateFeed(spec)
        assertTrue(outcome is OtaUpdateOutcome.InvalidResponse)
        assertEquals(0, payloadFetches.get())
    }

    @Test
    fun `rewriting payloadUrl across trusted hosts breaks signature before payload fetch`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "evil.example\n".toByteArray()
        val manifestUrl = "https://updates.example.com/threat_hosts.manifest.json"
        val signedPayloadUrl = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/threat_hosts.txt"
        val swappedPayloadUrl = "https://github.com/MikeSPL187/Browser/raw/main/ota/lists/threat_hosts.txt"
        val tamperedManifestJson = signedManifestJson(
            keyPair = kp,
            listId = "threat_hosts",
            version = 2026120200L,
            payload = payload,
            payloadUrl = signedPayloadUrl,
        ).replace(signedPayloadUrl, swappedPayloadUrl)
        val payloadFetches = AtomicInteger(0)
        val updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                when (request.url.toString()) {
                    manifestUrl -> okResponse(request, tamperedManifestJson.toByteArray(), "application/json")
                    else -> {
                        payloadFetches.incrementAndGet()
                        okResponse(request, payload, "text/plain")
                    }
                }
            },
        )
        val spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = manifestUrl,
            minVersion = 2026120100L,
            publicKeys = listOf(pub),
            payloadValidator = { true },
        )

        assertEquals(
            OtaUpdateOutcome.VerificationFailed("threat_hosts", "invalid-signature"),
            updater.updateFeed(spec),
        )
        assertEquals(0, payloadFetches.get())
    }

    @Test
    fun `orphaned high-version metadata and rotated signing key do not stick UpToDate`() {
        val otaDir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(otaDir)
        val k1 = generateKeyPair()
        val k2 = generateKeyPair()
        val pubK1 = rawPublicKey(k1)
        val pubK2 = rawPublicKey(k2)
        val manifestUrl = "https://updates.example.com/threat_hosts.manifest.json"
        val payloadUrl = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/threat_hosts.txt"
        val v1Payload = "old.example\n".toByteArray()
        val v2Payload = "new.example\n".toByteArray()

        // Plant orphaned metadata claiming Long.MAX_VALUE without any .dat file.
        val orphanMeta = File(otaDir, "threat_hosts.meta.json")
        orphanMeta.writeText(
            signedManifestJson(
                keyPair = k1,
                listId = "threat_hosts",
                version = Long.MAX_VALUE,
                payload = v1Payload,
                payloadUrl = payloadUrl,
            ),
            Charsets.UTF_8,
        )

        val k1ManifestJson = signedManifestJson(
            keyPair = k1,
            listId = "threat_hosts",
            version = 2026120200L,
            payload = v1Payload,
            payloadUrl = payloadUrl,
        )
        val k1Updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                when (request.url.toString()) {
                    manifestUrl -> okResponse(request, k1ManifestJson.toByteArray(), "application/json")
                    payloadUrl -> okResponse(request, v1Payload, "text/plain")
                    else -> error("unexpected url ${request.url}")
                }
            },
        )
        val k1Spec = SignedListOtaFeedSpec(
            listId = "threat_hosts",
            manifestUrl = manifestUrl,
            minVersion = 2026120100L,
            publicKeys = listOf(pubK1),
            payloadValidator = { bytes -> runCatching { SortedHostIndex.from(bytes) }.isSuccess },
        )

        assertEquals(OtaUpdateOutcome.Updated("threat_hosts", 2026120200L), k1Updater.updateFeed(k1Spec))
        assertArrayEquals(v1Payload, store.readVerified("threat_hosts", listOf(pubK1), 2026120100L))

        // Key rotation K1 -> K2 at the same version must purge K1 snapshot and install K2 snapshot.
        val k2ManifestJson = signedManifestJson(
            keyPair = k2,
            listId = "threat_hosts",
            version = 2026120200L,
            payload = v2Payload,
            payloadUrl = payloadUrl,
        )
        val k2Updater = SignedListOtaUpdater(
            store = store,
            callFactory = mockClient { request ->
                when (request.url.toString()) {
                    manifestUrl -> okResponse(request, k2ManifestJson.toByteArray(), "application/json")
                    payloadUrl -> okResponse(request, v2Payload, "text/plain")
                    else -> error("unexpected url ${request.url}")
                }
            },
        )
        val k2Spec = k1Spec.copy(publicKeys = listOf(pubK2))

        assertEquals(OtaUpdateOutcome.Updated("threat_hosts", 2026120200L), k2Updater.updateFeed(k2Spec))
        assertArrayEquals(v2Payload, store.readVerified("threat_hosts", listOf(pubK2), 2026120100L))
    }

    private fun okResponse(request: okhttp3.Request, bytes: ByteArray, mimeType: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody(mimeType.toMediaTypeOrNull()))
            .build()

    private fun mockClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun rawPublicKey(keyPair: KeyPair): ByteArray {
        val encoded = keyPair.public.encoded
        return encoded.copyOfRange(encoded.size - Ed25519Verifier.PUBLIC_KEY_BYTES, encoded.size)
    }

    private fun signedManifestJson(
        keyPair: KeyPair,
        listId: String,
        version: Long,
        payload: ByteArray,
        payloadUrl: String,
    ): String {
        val sha256 = SignedListOtaStore.sha256Hex(payload)
        val signingMessage = "vola-ota-v1\n$listId\n$version\n$sha256\n${payload.size}\n$payloadUrl"
            .toByteArray(Charsets.UTF_8)
        val sigBytes = Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(signingMessage)
            sign()
        }
        return SignedListOtaManifest(
            schemaVersion = 1,
            listId = listId,
            version = version,
            sha256 = sha256,
            sizeBytes = payload.size.toLong(),
            payloadUrl = payloadUrl,
            signatureBase64 = Base64.getEncoder().encodeToString(sigBytes),
        ).toJsonString()
    }
}
