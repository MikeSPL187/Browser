package dev.sk2andy.materialbrowser.browser.safety

import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import dev.sk2andy.materialbrowser.browser.safety.ota.Ed25519Verifier
import dev.sk2andy.materialbrowser.browser.safety.ota.OtaInstallResult
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaConfig
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaManifest
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaStore
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThreatHostListTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val index = SortedHostIndex.from(
        "# Header\nevil.example\nlogin.bank-help.top\nxn--pple-43d.com\n".toByteArray(),
    )
    private val list = ThreatHostList(CompletableFuture.completedFuture(index))

    @Test
    fun `a listed host and its subdomains are found`() {
        assertTrue(list.contains("evil.example"))
        assertTrue(list.contains("cdn.evil.example"))
        assertTrue(list.contains("EVIL.example."))
    }

    @Test
    fun `parents and neighbours of a listed subdomain are not`() {
        assertTrue(list.contains("login.bank-help.top"))
        assertFalse(list.contains("bank-help.top"))
        assertFalse(list.contains("example"))
        assertFalse(list.contains("good.example"))
    }

    @Test
    fun `an international name is looked up in punycode`() {
        assertTrue(list.contains("аpple.com"))
        assertFalse(list.contains("apple.com"))
    }

    @Test
    fun `nothing is listed while the list is still loading`() {
        val loading = ThreatHostList(CompletableFuture())
        assertFalse(loading.contains("evil.example"))
    }

    @Test
    fun `cancelled and exceptionally completed futures fail open cleanly without throwing`() {
        val cancelled = CompletableFuture<SortedHostIndex>().apply { cancel(true) }
        val cancelledList = ThreatHostList(cancelled, initialWaitMillis = 50L)
        assertFalse(cancelledList.contains("evil.example"))
        assertFalse(cancelledList.contains("evil.example"))

        val failed = CompletableFuture<SortedHostIndex>().apply {
            completeExceptionally(IllegalStateException("load failed"))
        }
        val failedList = ThreatHostList(failed, initialWaitMillis = 50L)
        assertFalse(failedList.contains("evil.example"))
        assertFalse(failedList.contains("evil.example"))

        val zeroWaitFailed = ThreatHostList(failed, initialWaitMillis = 0L)
        assertFalse(zeroWaitFailed.contains("evil.example"))
    }

    @Test
    fun `delayed index completing within initial wait blocks boundedly and catches threat`() {
        val delayed = CompletableFuture<SortedHostIndex>()
        val started = CountDownLatch(1)
        val loader = thread {
            started.countDown()
            Thread.sleep(40)
            delayed.complete(index)
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        val bounded = ThreatHostList(delayed, initialWaitMillis = 500L)

        assertTrue(bounded.contains("evil.example"))
        assertTrue(bounded.contains("sub.evil.example"))
        loader.join(2_000)
    }

    @Test
    fun `never-completing index waits once then fails open immediately without stacking waits`() {
        var nowNanos = 1_000_000_000L
        val loading = ThreatHostList(
            index = CompletableFuture(),
            initialWaitMillis = 80L,
            nanoTime = { nowNanos },
        )

        val firstStart = System.nanoTime()
        assertFalse(loading.contains("evil.example"))
        val firstElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstStart)
        assertTrue("expected first lookup to wait near initialWaitMillis, took ${firstElapsedMs}ms", firstElapsedMs >= 50L)

        // Advance past the shared initial deadline; subsequent calls must return immediately.
        nowNanos += TimeUnit.MILLISECONDS.toNanos(100L)
        val secondStart = System.nanoTime()
        assertFalse(loading.contains("evil.example"))
        assertFalse(loading.contains("login.bank-help.top"))
        val secondElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - secondStart)
        assertTrue("subsequent lookup must not re-wait, took ${secondElapsedMs}ms", secondElapsedMs < 40L)
    }

    @Test
    fun `swapIndex atomically replaces active index even over pending or existing index`() {
        val pendingList = ThreatHostList(CompletableFuture(), initialWaitMillis = 0L)
        assertFalse(pendingList.contains("ota-phish.example"))

        val otaIndex = SortedHostIndex.from("ota-phish.example\n".toByteArray())
        pendingList.swapIndex(otaIndex)
        assertTrue(pendingList.contains("ota-phish.example"))
        assertTrue(pendingList.contains("sub.ota-phish.example"))
        assertFalse(pendingList.contains("evil.example"))

        list.swapIndex(otaIndex)
        assertTrue(list.contains("ota-phish.example"))
        assertFalse(list.contains("evil.example"))
    }

    @Test
    fun `initial future completion while resolveIndex waits never overwrites a newer OTA swapIndex`() {
        val initialFuture = CompletableFuture<SortedHostIndex>()
        val otaIndex = SortedHostIndex.from("ota-fresh.example\n".toByteArray())
        val bundledIndex = SortedHostIndex.from("bundled-stale.example\n".toByteArray())
        val threatList = ThreatHostList(initialFuture, initialWaitMillis = 2_000L)

        val lookupEntered = CountDownLatch(1)
        val lookupFinished = CountDownLatch(1)
        var lookupSawOta = false
        val caller = thread {
            lookupEntered.countDown()
            lookupSawOta = threatList.contains("ota-fresh.example")
            lookupFinished.countDown()
        }

        assertTrue(lookupEntered.await(2, TimeUnit.SECONDS))
        Thread.sleep(30)
        // OTA update completes before initial bundled future finishes.
        threatList.swapIndex(otaIndex)
        initialFuture.complete(bundledIndex)

        assertTrue(lookupFinished.await(2, TimeUnit.SECONDS))
        caller.join(2_000)

        assertTrue("waiting lookup must observe OTA index", lookupSawOta)
        assertTrue("subsequent lookups must keep OTA index", threatList.contains("ota-fresh.example"))
        assertFalse("stale bundled index must not overwrite OTA index", threatList.contains("bundled-stale.example"))
    }

    @Test
    fun `verified OTA snapshot takes precedence and corrupt or absent OTA falls back to bundled asset`() {
        val store = SignedListOtaStore(tempFolder.newFolder("ota"))
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val pubRaw = keyPair.public.encoded.let { der -> der.copyOfRange(der.size - Ed25519Verifier.PUBLIC_KEY_BYTES, der.size) }

        val otaBytes = "ota-only.example\n".toByteArray()
        val version = ThreatHostList.BUNDLED_VERSION + 1L
        val payloadUrl = "${SignedListOtaConfig.THREAT_HOSTS_MANIFEST_URL.substringBeforeLast('/')}/threat_hosts.txt"
        val sha = SignedListOtaStore.sha256Hex(otaBytes)
        val sigMsg = "vola-ota-v1\n${ThreatHostList.LIST_ID}\n$version\n$sha\n${otaBytes.size}\n$payloadUrl"
            .toByteArray(Charsets.UTF_8)
        val sigBytes = Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(sigMsg)
            sign()
        }
        val manifest = SignedListOtaManifest(
            schemaVersion = 1,
            listId = ThreatHostList.LIST_ID,
            version = version,
            sha256 = sha,
            sizeBytes = otaBytes.size.toLong(),
            payloadUrl = payloadUrl,
            signatureBase64 = Base64.getEncoder().encodeToString(sigBytes),
        )
        assertEquals(
            OtaInstallResult.Installed,
            store.installVerified(
                listId = ThreatHostList.LIST_ID,
                manifest = manifest,
                payload = otaBytes,
                publicKeys = listOf(pubRaw),
                minVersion = ThreatHostList.BUNDLED_VERSION,
                payloadValidator = { bytes -> runCatching { SortedHostIndex.from(bytes) }.isSuccess },
            ),
        )

        val verifiedBytes = store.readVerified(
            listId = ThreatHostList.LIST_ID,
            publicKeys = listOf(pubRaw),
            minVersion = ThreatHostList.BUNDLED_VERSION,
        )
        val active = ThreatHostList(
            CompletableFuture.completedFuture(
                verifiedBytes?.let(SortedHostIndex::from) ?: bundledAssetIndex(),
            ),
        )
        assertTrue(active.contains("ota-only.example"))

        // Tamper stored payload on disk -> readVerified returns null and falls back to bundled asset.
        File(tempFolder.root, "ota/${ThreatHostList.LIST_ID}.dat").writeText("tampered.example\n")
        assertNull(
            store.readVerified(
                listId = ThreatHostList.LIST_ID,
                publicKeys = listOf(pubRaw),
                minVersion = ThreatHostList.BUNDLED_VERSION,
            ),
        )
        val fallback = ThreatHostList(CompletableFuture.completedFuture(bundledAssetIndex()))
        assertFalse(fallback.contains("ota-only.example"))
        assertTrue(fallback.contains("0--4.com"))
    }

    @Test
    fun `default OTA feed spec configures threat_hosts with bundled version floor`() {
        assertEquals(250L, ThreatHostList.DEFAULT_INITIAL_WAIT_MILLIS)
        val feed = SignedListOtaConfig.defaultFeeds().single { it.listId == ThreatHostList.LIST_ID }
        assertEquals(ThreatHostList.BUNDLED_VERSION, feed.minVersion)
        assertTrue(feed.payloadValidator("a.example\nb.example\n".toByteArray()))
        assertFalse(feed.payloadValidator("b.example\na.example\n".toByteArray()))
    }

    private fun bundledAssetIndex(): SortedHostIndex {
        val asset = sequenceOf(
            File("src/main/assets/threat_hosts.txt"),
            File("app/src/main/assets/threat_hosts.txt"),
        ).first(File::isFile)
        return asset.inputStream().use { SortedHostIndex.from(it.readBytes()) }
    }
}
