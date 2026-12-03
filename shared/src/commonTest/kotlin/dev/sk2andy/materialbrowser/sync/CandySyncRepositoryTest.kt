package dev.sk2andy.materialbrowser.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandySyncRepositoryTest {
    private val workspaceId = "workspace-1"
    private val localDeviceId = "android-1"
    private val remoteDeviceId = "desktop-1"
    private val validPublicKey = SyncBase64.encode(ByteArray(91) { 1 })
    private val validFingerprint = SyncBase64.encode(ByteArray(32) { 2 })
    private val validNonce = SyncBase64.encode(ByteArray(12) { 3 })
    private val iconCatalog = SyncDeviceIconCatalog(
        listOf(
            SyncDeviceIconDefinition("phone", "P", "Phone"),
            SyncDeviceIconDefinition("browser", "B", "Browser"),
        ),
    )

    private fun testSettings() = SyncConnectionSettings(
        endpoint = "https://sync.example/",
        username = "alice",
        deviceName = "Android",
        iconCatalogId = "phone",
        iconAccentHue = 120,
    )

    private fun testSecrets() = SyncVaultSecrets(
        workspaceId = workspaceId,
        deviceId = localDeviceId,
        deviceToken = "token-1",
        workspaceKey = ByteArray(32) { (it + 1).toByte() },
        devicePrivateKeyPkcs8 = ByteArray(32) { 9 },
    )

    private fun remoteDeviceRecord() = SyncDeviceRecord(
        deviceId = remoteDeviceId,
        publicKey = validPublicKey,
        encryptedName = SyncEncryptedValue(validNonce, "Desktop"),
        encryptedIcon = null,
        capabilities = setOf("tabs"),
        status = SyncDeviceStatus.Active,
        createdAt = "2026-12-01T00:00:00Z",
        lastSeenAt = "2026-12-03T12:00:00Z",
    )

    private fun localDeviceRecord() = SyncDeviceRecord(
        deviceId = localDeviceId,
        publicKey = validPublicKey,
        encryptedName = SyncEncryptedValue(validNonce, "Android"),
        encryptedIcon = null,
        capabilities = setOf("tabs"),
        status = SyncDeviceStatus.Active,
        createdAt = "2026-12-01T00:00:00Z",
        lastSeenAt = "2026-12-03T12:00:00Z",
    )

    private fun makeCheckpoint(targetDeviceId: String, revision: Long, tabs: List<SyncTab>): SyncEncryptedCheckpoint {
        val payload = SyncProtocolCodec.encodeTabCheckpoint(SyncTabCheckpoint(targetDeviceId, revision, tabs))
        return SyncEncryptedCheckpoint(
            workspaceId = workspaceId,
            targetDeviceId = targetDeviceId,
            revision = revision,
            nonce = validNonce,
            ciphertext = payload,
            updatedAt = "2026-12-03T12:00:00Z",
        )
    }

    private fun makeDelta(
        changeId: String,
        mutation: SyncPendingMutation,
        baseRevision: Long,
        revision: Long,
    ): SyncEncryptedDelta = SyncEncryptedDelta(
        changeId = changeId,
        mutationId = mutation.mutationId,
        workspaceId = workspaceId,
        writerDeviceId = mutation.targetDeviceId,
        targetDeviceId = mutation.targetDeviceId,
        baseRevision = baseRevision,
        revision = revision,
        nonce = validNonce,
        ciphertext = SyncMutationCodec.encode(mutation),
    )

    private fun createRepository(
        initialCache: SyncCache,
        transport: SyncTransport,
    ): Pair<CandySyncRepository, InMemoryCacheStore> {
        val cacheStore = InMemoryCacheStore(initialCache)
        val repository = CandySyncRepository(
            settingsStore = InMemorySettingsStore(testSettings()),
            vaultStore = InMemoryVaultStore(testSecrets()),
            cacheStore = cacheStore,
            iconCatalog = iconCatalog,
            transportFactory = { transport },
            crypto = FakeCrypto(validFingerprint, validNonce),
            recoveryKeyDeriver = object : SyncRecoveryKeyDeriver {
                override fun derive(passphrase: ByteArray, kdf: SyncRecoveryKdf): ByteArray = ByteArray(32) { 4 }
            },
            dispatch = ImmediateDispatch(),
        )
        return repository to cacheStore
    }

    @Test
    fun `fresh v2 client hydrates compacted checkpoint and applies subsequent delta without Incompatible status`() {
        val checkpointTab = SyncTab("tab-1", 0, 0, null, true, false, "Docs", "https://docs.example/")
        val nextTab = SyncTab("tab-2", 0, 1, null, false, false, "News", "https://news.example/")
        val delta6 = makeDelta(
            changeId = "ch-6",
            mutation = SyncPendingMutation.Open("mut-6", remoteDeviceId, nextTab),
            baseRevision = 5L,
            revision = 6L,
        )
        val transport = FakeV2Transport(
            devices = listOf(localDeviceRecord(), remoteDeviceRecord()),
            checkpoints = mapOf(remoteDeviceId to makeCheckpoint(remoteDeviceId, 5L, listOf(checkpointTab))),
            onPullDeltas = { cursor ->
                assertEquals("", cursor)
                SyncDeltaPullPage(
                    changes = listOf(delta6),
                    nextCursor = "epoch-1.6",
                    hasMore = false,
                    compactedBeforeSequence = 5L,
                )
            },
        )
        val (repository, cacheStore) = createRepository(
            initialCache = SyncCache(cursor = "epoch-1.0", profiles = emptyMap(), deltaCursor = ""),
            transport = transport,
        )

        var refreshed = false
        repository.refresh { refreshed = it }

        assertTrue(refreshed)
        assertEquals(SyncStatus.Ready, repository.currentState().status)
        val desktop = cacheStore.value.profiles[remoteDeviceId]!!
        assertEquals(6L, desktop.revision)
        assertEquals(listOf("tab-1", "tab-2"), desktop.tabs.map(SyncTab::candyId))
        assertEquals("epoch-1.6", cacheStore.value.deltaCursor)
    }

    @Test
    fun `410 cursor_reset hydrates v2 checkpoints and applies post-checkpoint deltas cleanly`() {
        val checkpointTab = SyncTab("tab-cp", 0, 0, null, true, false, "Checkpoint", "https://cp.example/")
        val navDelta = makeDelta(
            changeId = "ch-6",
            mutation = SyncPendingMutation.Navigate(
                mutationId = "mut-6",
                targetDeviceId = remoteDeviceId,
                candyId = "tab-cp",
                title = "Updated",
                url = "https://cp.example/next",
            ),
            baseRevision = 5L,
            revision = 6L,
        )
        var pullCalls = 0
        val transport = FakeV2Transport(
            devices = listOf(localDeviceRecord(), remoteDeviceRecord()),
            checkpoints = mapOf(remoteDeviceId to makeCheckpoint(remoteDeviceId, 5L, listOf(checkpointTab))),
            onPullDeltas = { cursor ->
                pullCalls++
                if (cursor == "epoch-1.2") {
                    throw SyncTransportException(410, "cursor_reset")
                }
                assertEquals("", cursor)
                SyncDeltaPullPage(
                    changes = listOf(navDelta),
                    nextCursor = "epoch-1.6",
                    hasMore = false,
                    compactedBeforeSequence = 5L,
                )
            },
        )
        val initialDesktop = SyncProfile(
            deviceId = remoteDeviceId,
            displayName = "Desktop",
            icon = SyncDeviceIconDescriptor("browser", 120),
            revision = 2L,
            tabs = emptyList(),
            lastSeenAt = "2026-12-03T11:00:00Z",
        )
        val (repository, cacheStore) = createRepository(
            initialCache = SyncCache(
                cursor = "epoch-1.0",
                profiles = mapOf(remoteDeviceId to initialDesktop),
                deltaCursor = "epoch-1.2",
            ),
            transport = transport,
        )

        var refreshed = false
        repository.refresh { refreshed = it }

        assertTrue(refreshed)
        assertEquals(2, pullCalls)
        assertEquals(SyncStatus.Ready, repository.currentState().status)
        val desktop = cacheStore.value.profiles[remoteDeviceId]!!
        assertEquals(6L, desktop.revision)
        assertEquals("https://cp.example/next", desktop.tabs.single().url)
        assertEquals("Updated", desktop.tabs.single().title)
    }

    @Test
    fun `delta revision gap hydrates checkpoint on demand instead of entering Incompatible status`() {
        val checkpointTab = SyncTab("tab-1", 0, 0, null, true, false, "Mid", "https://mid.example/")
        val delta6 = makeDelta(
            changeId = "ch-6",
            mutation = SyncPendingMutation.SetPinned("mut-6", remoteDeviceId, "tab-1", pinned = true),
            baseRevision = 5L,
            revision = 6L,
        )
        val transport = FakeV2Transport(
            devices = listOf(localDeviceRecord(), remoteDeviceRecord()),
            checkpoints = mapOf(remoteDeviceId to makeCheckpoint(remoteDeviceId, 5L, listOf(checkpointTab))),
            onPullDeltas = { _ ->
                SyncDeltaPullPage(
                    changes = listOf(delta6),
                    nextCursor = "epoch-1.6",
                    hasMore = false,
                    compactedBeforeSequence = 5L,
                )
            },
        )
        val staleDesktop = SyncProfile(
            deviceId = remoteDeviceId,
            displayName = "Desktop",
            icon = SyncDeviceIconDescriptor("browser", 120),
            revision = 2L,
            tabs = emptyList(),
            lastSeenAt = "2026-12-03T11:00:00Z",
        )
        val (repository, cacheStore) = createRepository(
            initialCache = SyncCache(
                cursor = "epoch-1.0",
                profiles = mapOf(remoteDeviceId to staleDesktop),
                deltaCursor = "epoch-1.5",
            ),
            transport = transport,
        )

        var refreshed = false
        repository.refresh { refreshed = it }

        assertTrue(refreshed)
        assertEquals(SyncStatus.Ready, repository.currentState().status)
        val desktop = cacheStore.value.profiles[remoteDeviceId]!!
        assertEquals(6L, desktop.revision)
        assertTrue(desktop.tabs.single().pinned)
    }

    @Test
    fun `unrecoverable delta revision gap without checkpoint still transitions to Incompatible`() {
        val tab = SyncTab("tab-1", 0, 0, null, true, false, "Gap", "https://gap.example/")
        val delta6 = makeDelta(
            changeId = "ch-6",
            mutation = SyncPendingMutation.Open("mut-6", remoteDeviceId, tab),
            baseRevision = 5L,
            revision = 6L,
        )
        val transport = FakeV2Transport(
            devices = listOf(localDeviceRecord(), remoteDeviceRecord()),
            checkpoints = emptyMap(),
            onPullDeltas = { _ ->
                SyncDeltaPullPage(
                    changes = listOf(delta6),
                    nextCursor = "epoch-1.6",
                    hasMore = false,
                )
            },
        )
        val staleDesktop = SyncProfile(
            deviceId = remoteDeviceId,
            displayName = "Desktop",
            icon = SyncDeviceIconDescriptor("browser", 120),
            revision = 2L,
            tabs = emptyList(),
            lastSeenAt = "2026-12-03T11:00:00Z",
        )
        val (repository, _) = createRepository(
            initialCache = SyncCache(
                cursor = "epoch-1.0",
                profiles = mapOf(remoteDeviceId to staleDesktop),
                deltaCursor = "epoch-1.2",
            ),
            transport = transport,
        )

        var refreshed = true
        repository.refresh { refreshed = it }

        assertFalse(refreshed)
        assertEquals(SyncStatus.Incompatible, repository.currentState().status)
    }

    private class ImmediateDispatch : SyncDispatch {
        override fun dispatch(block: () -> Unit) = block()
        override fun dispatchAfter(seconds: Long, block: () -> Unit) = Unit
    }

    private class InMemorySettingsStore(private var value: SyncConnectionSettings?) : SyncSettingsStore {
        override fun load(): SyncConnectionSettings? = value
        override fun save(value: SyncConnectionSettings): Boolean {
            this.value = value
            return true
        }
        override fun clear(): Boolean {
            value = null
            return true
        }
    }

    private class InMemoryVaultStore(private var value: SyncVaultSecrets?) : SyncVaultStore {
        override fun load(): SyncVaultSecrets? = value?.copyForUse()
        override fun save(value: SyncVaultSecrets): Boolean {
            this.value = value.copyForUse()
            return true
        }
        override fun clear() {
            value?.clear()
            value = null
        }
    }

    private class InMemoryCacheStore(var value: SyncCache) : SyncCacheStore {
        override fun load(): SyncCache = value
        override fun save(value: SyncCache): Boolean {
            this.value = value
            return true
        }
        override fun clear() {
            value = SyncCache(cursor = "", profiles = emptyMap())
        }
    }

    private class FakeCrypto(
        private val fingerprintValue: String,
        private val nonceValue: String,
    ) : SyncCryptoProvider {
        private var nextId = 1

        override fun randomBytes(size: Int): ByteArray = ByteArray(size) { 5 }
        override fun newChangeId(): String = "change-${nextId++}"
        override fun nowIso8601(): String = "2026-12-03T12:00:00Z"
        override fun generateDeviceIdentity(): SyncDeviceIdentity = SyncDeviceIdentity(
            privateKeyPkcs8 = ByteArray(32) { 1 },
            publicKeySpki = ByteArray(91) { 1 },
            fingerprint = fingerprintValue,
        )
        override fun fingerprint(publicKeySpki: ByteArray): String = fingerprintValue
        override fun createRecoveryEnvelope(recoveryKey: ByteArray, workspaceKey: ByteArray, workspaceId: String) =
            SyncRecoveryEnvelope(nonce = nonceValue, ciphertext = SyncBase64.encode(ByteArray(48)))
        override fun unlockRecoveryEnvelope(recoveryKey: ByteArray, envelope: SyncRecoveryEnvelope, workspaceId: String) =
            ByteArray(32) { 1 }
        override fun encryptDeviceName(workspaceKey: ByteArray, workspaceId: String, fingerprint: String, name: String) =
            SyncEncryptedValue(nonceValue, name)
        override fun decryptDeviceName(workspaceKey: ByteArray, workspaceId: String, fingerprint: String, encrypted: SyncEncryptedValue) =
            encrypted.ciphertext
        override fun encryptDeviceIcon(workspaceKey: ByteArray, workspaceId: String, fingerprint: String, descriptor: SyncDeviceIconDescriptor) =
            SyncEncryptedValue(nonceValue, SyncProtocolCodec.encodeDeviceIcon(descriptor))
        override fun decryptDeviceIcon(workspaceKey: ByteArray, workspaceId: String, fingerprint: String, encrypted: SyncEncryptedValue) =
            SyncProtocolCodec.decodeDeviceIcon(encrypted.ciphertext)
        override fun encryptTabSnapshot(workspaceKey: ByteArray, metadata: SyncEncryptedChange, snapshot: SyncTabSnapshot) =
            metadata.copy(nonce = nonceValue, ciphertext = SyncProtocolCodec.encodeTabSnapshot(snapshot))
        override fun decryptTabSnapshot(workspaceKey: ByteArray, change: SyncEncryptedChange) =
            SyncProtocolCodec.decodeTabSnapshot(change.ciphertext)
        override fun encryptTabMutation(workspaceKey: ByteArray, metadata: SyncEncryptedDelta, mutation: SyncPendingMutation) =
            metadata.copy(nonce = nonceValue, ciphertext = SyncMutationCodec.encode(mutation))
        override fun decryptTabMutation(workspaceKey: ByteArray, change: SyncEncryptedDelta) =
            SyncMutationCodec.decode(change.ciphertext)
        override fun encryptTabCheckpoint(workspaceKey: ByteArray, metadata: SyncEncryptedCheckpoint, checkpoint: SyncTabCheckpoint) =
            metadata.copy(nonce = nonceValue, ciphertext = SyncProtocolCodec.encodeTabCheckpoint(checkpoint))
        override fun decryptTabCheckpoint(workspaceKey: ByteArray, checkpoint: SyncEncryptedCheckpoint) =
            SyncProtocolCodec.decodeTabCheckpoint(checkpoint.ciphertext)
    }

    private class FakeV2Transport(
        private val devices: List<SyncDeviceRecord>,
        private val checkpoints: Map<String, SyncEncryptedCheckpoint>,
        private val onPullDeltas: (String) -> SyncDeltaPullPage,
    ) : SyncTransport {
        override fun discover() = Unit
        override fun bootstrap(username: String, password: ByteArray): SyncBootstrap =
            error("Unexpected bootstrap")
        override fun enroll(
            username: String,
            password: ByteArray,
            identity: SyncDeviceIdentity,
            encryptedName: SyncEncryptedValue,
            encryptedIcon: SyncEncryptedValue,
            recoveryEnvelope: SyncRecoveryEnvelope?,
        ): SyncEnrollmentResponse = error("Unexpected enroll")
        override fun listDevices(token: String): List<SyncDeviceRecord> = devices
        override fun pull(token: String, cursor: String): SyncPullPage =
            SyncPullPage(changes = emptyList(), nextCursor = cursor.ifEmpty { "epoch-1.0" }, hasMore = false)
        override fun snapshot(token: String): SyncServerSnapshot =
            SyncServerSnapshot(changes = emptyList(), cursor = "epoch-1.0")
        override fun putTabs(token: String, change: SyncEncryptedChange): SyncPutResponse =
            error("Unexpected putTabs")
        override fun acknowledge(token: String, cursor: String) = Unit
        override fun supportsTabMutationsV2(): Boolean = true
        override fun supportsCheckpointsV2(): Boolean = true
        override fun pullDeltas(token: String, cursor: String): SyncDeltaPullPage = onPullDeltas(cursor)
        override fun getCheckpoint(token: String, targetDeviceId: String): SyncEncryptedCheckpoint? =
            checkpoints[targetDeviceId]
    }
}
