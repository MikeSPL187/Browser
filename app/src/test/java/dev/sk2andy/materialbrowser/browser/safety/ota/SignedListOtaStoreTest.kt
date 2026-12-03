package dev.sk2andy.materialbrowser.browser.safety.ota

import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SignedListOtaStoreTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val listId = "threat_hosts"

    @Test
    fun `valid signed payload installs atomically with zero leftover temp files`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\nb.example\n".toByteArray()
        val manifest = signedManifest(kp, listId = listId, version = 2026120105L, payload = payload)

        val result = store.installVerified(
            listId = listId,
            manifest = manifest,
            payload = payload,
            publicKeys = listOf(pub),
            minVersion = 2026120100L,
            payloadValidator = ::isSortedHosts,
        )

        assertEquals(OtaInstallResult.Installed, result)
        assertEquals(2026120105L, store.currentVersion(listId, listOf(pub), minVersion = 2026120100L))
        assertArrayEquals(payload, store.readVerified(listId, listOf(pub), minVersion = 2026120100L))
        val files = dir.listFiles().orEmpty().map(File::getName).sorted()
        assertEquals(listOf("threat_hosts.dat", "threat_hosts.meta.json"), files)
        assertFalse(files.any { ".tmp." in it })
    }

    @Test
    fun `tampered payload is rejected with HashMismatch and preserves previous snapshot`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val v1Payload = "a.example\n".toByteArray()
        val v1Manifest = signedManifest(kp, listId = listId, version = 10L, payload = v1Payload)
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, v1Manifest, v1Payload, listOf(pub), 1L, ::isSortedHosts),
        )

        val v2Payload = "b.example\n".toByteArray()
        val v2Manifest = signedManifest(kp, listId = listId, version = 11L, payload = v2Payload)
        val tamperedPayload = "c.example\n".toByteArray()

        assertEquals(
            OtaInstallResult.HashMismatch,
            store.installVerified(listId, v2Manifest, tamperedPayload, listOf(pub), 1L, ::isSortedHosts),
        )
        assertEquals(10L, store.currentVersion(listId, listOf(pub)))
        assertArrayEquals(v1Payload, store.readVerified(listId, listOf(pub), 1L))
    }

    @Test
    fun `tampered manifest, wrong key, and invalid signature are rejected and preserve previous snapshot`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val otherKp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val otherPub = rawPublicKey(otherKp)

        val v1Payload = "a.example\n".toByteArray()
        val v1Manifest = signedManifest(kp, listId = listId, version = 10L, payload = v1Payload)
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, v1Manifest, v1Payload, listOf(pub), 1L, ::isSortedHosts),
        )

        val v2Payload = "b.example\n".toByteArray()
        val v2Manifest = signedManifest(kp, listId = listId, version = 11L, payload = v2Payload)

        // Wrong key
        assertEquals(
            OtaInstallResult.InvalidSignature,
            store.installVerified(listId, v2Manifest, v2Payload, listOf(otherPub), 1L, ::isSortedHosts),
        )
        // Tampered manifest field after signing
        val tamperedManifest = v2Manifest.copy(version = 12L)
        assertEquals(
            OtaInstallResult.InvalidSignature,
            store.installVerified(listId, tamperedManifest, v2Payload, listOf(pub), 1L, ::isSortedHosts),
        )
        // Corrupt signature bytes
        val sigBytes = Base64.getDecoder().decode(v2Manifest.signatureBase64).also {
            it[5] = (it[5].toInt() xor 0xFF).toByte()
        }
        val badSigManifest = v2Manifest.copy(signatureBase64 = Base64.getEncoder().encodeToString(sigBytes))
        assertEquals(
            OtaInstallResult.InvalidSignature,
            store.installVerified(listId, badSigManifest, v2Payload, listOf(pub), 1L, ::isSortedHosts),
        )

        assertEquals(10L, store.currentVersion(listId, listOf(pub)))
        assertArrayEquals(v1Payload, store.readVerified(listId, listOf(pub), 1L))
    }

    @Test
    fun `cross-list substitution is rejected`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\n".toByteArray()
        val otherListManifest = signedManifest(kp, listId = "other_list", version = 20L, payload = payload)

        assertEquals(
            OtaInstallResult.InvalidManifest,
            store.installVerified(listId, otherListManifest, payload, listOf(pub), 1L, ::isSortedHosts),
        )
        assertNull(store.currentVersion(listId, listOf(pub)))
    }

    @Test
    fun `anti-rollback rejects version less than or equal to current or below minVersion`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)

        val payload10 = "a.example\n".toByteArray()
        val manifest10 = signedManifest(kp, listId = listId, version = 10L, payload = payload10)
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, manifest10, payload10, listOf(pub), 10L, ::isSortedHosts),
        )

        // Same version
        assertEquals(
            OtaInstallResult.RollbackOrStale,
            store.installVerified(listId, manifest10, payload10, listOf(pub), 10L, ::isSortedHosts),
        )
        // Older version
        val manifest9 = signedManifest(kp, listId = listId, version = 9L, payload = payload10)
        assertEquals(
            OtaInstallResult.RollbackOrStale,
            store.installVerified(listId, manifest9, payload10, listOf(pub), 1L, ::isSortedHosts),
        )
        // Above current=0 on fresh list, but below minVersion=100
        val manifest50 = signedManifest(kp, listId = "fresh_list", version = 50L, payload = payload10)
        assertEquals(
            OtaInstallResult.RollbackOrStale,
            store.installVerified("fresh_list", manifest50, payload10, listOf(pub), 100L, ::isSortedHosts),
        )

        assertEquals(10L, store.currentVersion(listId, listOf(pub)))
        assertArrayEquals(payload10, store.readVerified(listId, listOf(pub), 10L))
    }

    @Test
    fun `payload validator failure aborts before atomic swap and leaves previous snapshot intact`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)

        val validPayload = "a.example\n".toByteArray()
        val validManifest = signedManifest(kp, listId = listId, version = 10L, payload = validPayload)
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, validManifest, validPayload, listOf(pub), 1L, ::isSortedHosts),
        )

        val unsortedPayload = "z.example\na.example\n".toByteArray()
        val unsortedManifest = signedManifest(kp, listId = listId, version = 11L, payload = unsortedPayload)
        assertEquals(
            OtaInstallResult.InvalidPayload,
            store.installVerified(listId, unsortedManifest, unsortedPayload, listOf(pub), 1L, ::isSortedHosts),
        )
        assertEquals(10L, store.currentVersion(listId, listOf(pub)))
        assertArrayEquals(validPayload, store.readVerified(listId, listOf(pub), 1L))
        assertFalse(dir.listFiles().orEmpty().any { ".tmp." in it.name })
    }

    @Test
    fun `on-disk tampering is detected and purged by readVerified while empty publicKeys does not purge`() {
        val dir = tempFolder.newFolder("ota")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\n".toByteArray()
        val manifest = signedManifest(kp, listId = listId, version = 10L, payload = payload)
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, manifest, payload, listOf(pub), 1L, ::isSortedHosts),
        )

        // Empty publicKeys guard must return null without touching disk files.
        assertNull(store.readVerified(listId, emptyList(), 1L))
        assertTrue(File(dir, "$listId.dat").isFile)
        assertTrue(File(dir, "$listId.meta.json").isFile)

        // Tamper .dat on disk -> readVerified returns null and purges corrupt snapshot.
        File(dir, "$listId.dat").writeText("tampered.example\n")
        assertNull(store.readVerified(listId, listOf(pub), 1L))
        assertFalse(File(dir, "$listId.dat").exists())
        assertFalse(File(dir, "$listId.meta.json").exists())
    }

    @Test
    fun `manifest rejects overflowing schemaVersion 4294967297 and path-traversal listId`() {
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\n".toByteArray()
        val validManifest = signedManifest(kp, listId = listId, version = 10L, payload = payload)

        // 2^32 + 1 truncates to 1 if cast to Int before checking == 1L; must be rejected.
        val overflowSchemaJson = JSONObject(validManifest.toJsonString())
            .put("schemaVersion", 4294967297L)
            .toString()
        assertNull(SignedListOtaManifest.parseJson(overflowSchemaJson))
        assertNull(
            SignedListOtaManifest.parseJson(
                JSONObject(validManifest.toJsonString()).put("schemaVersion", 2L).toString(),
            ),
        )

        // Path traversal listId rejected in manifest parsing and every store operation.
        assertFalse(SignedListOtaManifest.isValidListId("../evil"))
        val traversalJson = JSONObject(validManifest.toJsonString())
            .put("listId", "../evil")
            .toString()
        assertNull(SignedListOtaManifest.parseJson(traversalJson))

        val dir = tempFolder.newFolder("ota-traversal")
        val store = SignedListOtaStore(dir)
        val traversalManifest = signedManifest(kp, listId = "../evil", version = 10L, payload = payload)
        assertEquals(
            OtaInstallResult.InvalidManifest,
            store.installVerified("../evil", traversalManifest, payload, listOf(pub), 1L, ::isSortedHosts),
        )
        assertNull(store.currentVersion("../evil", listOf(pub)))
        assertNull(store.readVerified("../evil", listOf(pub), 1L))
        store.delete("../evil")
    }

    @Test
    fun `payloadUrl is bound into signature and restricted to repository hosts`() {
        val dir = tempFolder.newFolder("ota-url-pin")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)
        val payload = "a.example\n".toByteArray()

        val signedRaw = signedManifest(
            kp,
            listId = listId,
            version = 10L,
            payload = payload,
            payloadUrl = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/$listId.txt",
        )
        // Swapping payloadUrl across even trusted hosts without re-signing fails InvalidSignature.
        val swappedUrl = signedRaw.copy(
            payloadUrl = "https://github.com/MikeSPL187/Browser/releases/download/v1/$listId.txt",
        )
        assertEquals(
            OtaInstallResult.InvalidSignature,
            store.installVerified(listId, swappedUrl, payload, listOf(pub), 1L, ::isSortedHosts),
        )

        // Untrusted payload hosts are rejected both in parseJson and installVerified.
        listOf(
            "https://updates.example.com/$listId.txt",
            "https://evil.raw.githubusercontent.com/$listId.txt",
            "https://raw.githubusercontent.com.attacker.example/$listId.txt",
            "http://raw.githubusercontent.com/MikeSPL187/Browser/main/$listId.txt",
            "https://raw.githubusercontent.com:8443/MikeSPL187/Browser/main/$listId.txt",
            "https://user@raw.githubusercontent.com/MikeSPL187/Browser/main/$listId.txt",
        ).forEach { badUrl ->
            val badManifest = signedManifest(kp, listId = listId, version = 10L, payload = payload, payloadUrl = badUrl)
            assertNull("Expected parseJson to reject $badUrl", SignedListOtaManifest.parseJson(badManifest.toJsonString()))
            assertEquals(
                OtaInstallResult.InvalidManifest,
                store.installVerified(listId, badManifest, payload, listOf(pub), 1L, ::isSortedHosts),
            )
        }

        // All three GitHub repository hosts are accepted when properly signed.
        listOf(
            "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/$listId.txt",
            "https://github.com/MikeSPL187/Browser/releases/download/v1/$listId.txt",
            "https://objects.githubusercontent.com/github-production-release-asset/$listId.txt",
        ).forEachIndexed { idx, trustedUrl ->
            val manifest = signedManifest(
                kp,
                listId = listId,
                version = 10L + idx,
                payload = payload,
                payloadUrl = trustedUrl,
            )
            assertEquals(
                OtaInstallResult.Installed,
                store.installVerified(listId, manifest, payload, listOf(pub), 1L, ::isSortedHosts),
            )
        }
    }

    @Test
    fun `orphaned or invalid metadata is purged by readVerified and currentVersion`() {
        val dir = tempFolder.newFolder("ota-orphans")
        val store = SignedListOtaStore(dir)
        val kp1 = generateKeyPair()
        val kp2 = generateKeyPair()
        val pub1 = rawPublicKey(kp1)
        val pub2 = rawPublicKey(kp2)
        val payload = "a.example\n".toByteArray()
        val manifest = signedManifest(kp1, listId = listId, version = 500L, payload = payload)

        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, manifest, payload, listOf(pub1), 1L, ::isSortedHosts),
        )

        // Delete .dat -> orphaned .meta.json is purged by readVerified and currentVersion.
        assertTrue(File(dir, "$listId.dat").delete())
        assertNull(store.readVerified(listId, listOf(pub1), 1L))
        assertFalse(File(dir, "$listId.meta.json").exists())

        // Reinstall, delete .meta.json -> orphaned .dat is purged by currentVersion.
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, manifest, payload, listOf(pub1), 1L, ::isSortedHosts),
        )
        assertTrue(File(dir, "$listId.meta.json").delete())
        assertNull(store.currentVersion(listId, listOf(pub1)))
        assertFalse(File(dir, "$listId.dat").exists())

        // Key rotation K1 -> K2: old K1-signed files do not pin currentVersion under K2 and are purged.
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, manifest, payload, listOf(pub1), 1L, ::isSortedHosts),
        )
        assertNull(store.currentVersion(listId, listOf(pub2), 1L))
        assertFalse(File(dir, "$listId.meta.json").exists())
        assertFalse(File(dir, "$listId.dat").exists())
    }

    @Test
    fun `concurrent installVerified and readVerified stay consistent without corrupt reads or leftover temp files`() {
        val dir = tempFolder.newFolder("ota-concurrent")
        val store = SignedListOtaStore(dir)
        val kp = generateKeyPair()
        val pub = rawPublicKey(kp)

        val v1 = "v1.example\n".toByteArray()
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(listId, signedManifest(kp, listId, 1L, v1), v1, listOf(pub), 1L, ::isSortedHosts),
        )

        val startLatch = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<Throwable>()

        val writers = (0 until 3).map { writerIdx ->
            thread {
                try {
                    startLatch.await(2, TimeUnit.SECONDS)
                    for (step in 2..25) {
                        val version = (step * 10 + writerIdx).toLong()
                        val payload = "a-$version.example\nb-$version.example\n".toByteArray()
                        val manifest = signedManifest(kp, listId, version, payload)
                        val result = store.installVerified(
                            listId = listId,
                            manifest = manifest,
                            payload = payload,
                            publicKeys = listOf(pub),
                            minVersion = 1L,
                            payloadValidator = ::isSortedHosts,
                        )
                        if (result != OtaInstallResult.Installed && result != OtaInstallResult.RollbackOrStale) {
                            errors += AssertionError("Unexpected concurrent install result: $result")
                        }
                    }
                } catch (t: Throwable) {
                    errors += t
                }
            }
        }

        val readers = (0 until 4).map {
            thread {
                try {
                    startLatch.await(2, TimeUnit.SECONDS)
                    repeat(60) {
                        val bytes = store.readVerified(listId, listOf(pub), 1L)
                        if (bytes == null) {
                            errors += AssertionError("readVerified returned null during concurrent updates")
                        } else {
                            SortedHostIndex.from(bytes)
                        }
                    }
                } catch (t: Throwable) {
                    errors += t
                }
            }
        }

        startLatch.countDown()
        writers.forEach { it.join(10_000) }
        readers.forEach { it.join(10_000) }

        assertTrue("concurrent errors: $errors", errors.isEmpty())
        val finalVersion = store.currentVersion(listId, listOf(pub))
        assertTrue("expected final version >= 250, got $finalVersion", (finalVersion ?: 0L) >= 250L)
        val files = dir.listFiles().orEmpty().map(File::getName).sorted()
        assertEquals(listOf("threat_hosts.dat", "threat_hosts.meta.json"), files)
    }

    private fun isSortedHosts(bytes: ByteArray): Boolean =
        runCatching { SortedHostIndex.from(bytes) }.isSuccess

    private fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun rawPublicKey(keyPair: KeyPair): ByteArray {
        val encoded = keyPair.public.encoded
        return encoded.copyOfRange(encoded.size - Ed25519Verifier.PUBLIC_KEY_BYTES, encoded.size)
    }

    private fun signedManifest(
        keyPair: KeyPair,
        listId: String,
        version: Long,
        payload: ByteArray,
        payloadUrl: String = "https://raw.githubusercontent.com/MikeSPL187/Browser/main/ota/lists/$listId.txt",
    ): SignedListOtaManifest {
        val sha256 = SignedListOtaStore.sha256Hex(payload)
        val unsigned = SignedListOtaManifest(
            schemaVersion = 1,
            listId = listId,
            version = version,
            sha256 = sha256,
            sizeBytes = payload.size.toLong(),
            payloadUrl = payloadUrl,
            signatureBase64 = Base64.getEncoder().encodeToString(ByteArray(Ed25519Verifier.SIGNATURE_BYTES)),
        )
        val sigBytes = Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(unsigned.canonicalSigningMessage())
            sign()
        }
        return unsigned.copy(signatureBase64 = Base64.getEncoder().encodeToString(sigBytes))
    }
}
