package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncConnectResult
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncDevice
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncFailure
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncHandle
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncPort
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncState
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncTab
import dev.sk2andy.materialbrowser.ui.v5.V5SyncServer
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavDevice
import dev.sk2andy.materialbrowser.ui.v5.V5WebDavError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRemoteSyncRulesTest {
    private val time = { millis: Long -> "t$millis" }

    private class FakePort(override val state: RemoteSyncState) : RemoteSyncPort {
        override fun addListener(listener: (RemoteSyncState) -> Unit) = RemoteSyncHandle.Done
        override fun connect(address: String, login: String, appPassword: String, phrase: String, onResult: (RemoteSyncConnectResult) -> Unit) = Unit
        override fun syncNow() = Unit
        override fun deviceTabs(deviceId: String): List<RemoteSyncTab> = emptyList()
        override fun disconnect(deleteServerData: Boolean, onDone: (Boolean) -> Unit) = Unit
        override fun startOver(phrase: String?, onResult: (RemoteSyncConnectResult) -> Unit) = Unit
    }

    @Test
    fun theStatusCardShowsTheServerTimesAndDevices() {
        val state = RemoteSyncState(
            server = "cloud.example.org",
            lastSyncedAtMillis = 42,
            syncing = true,
            lastError = RemoteSyncFailure.Unreachable,
            devices = listOf(RemoteSyncDevice("tablet", "Tablet", tabCount = 8, updatedAtMillis = 7)),
        )
        val status = BrowserRemoteSyncRules.status(state, time)
        assertEquals("cloud.example.org", status.host)
        assertEquals("t42", status.lastSynced)
        assertEquals(true, status.syncing)
        assertEquals(V5WebDavError.Unreachable, status.error)
        assertEquals(listOf(V5WebDavDevice("tablet", "Tablet", 8, "t7")), status.devices)
    }

    @Test
    fun neverSyncedAndNoErrorStayEmpty() {
        val status = BrowserRemoteSyncRules.status(RemoteSyncState(server = "s"), time)
        assertNull(status.lastSynced)
        assertNull(status.error)
    }

    @Test
    fun everyFailureHasItsScreenError() {
        val errors = RemoteSyncFailure.entries.map(BrowserRemoteSyncRules::error)
        assertEquals(errors.size, errors.toSet().size)
        assertEquals(V5WebDavError.PhraseMismatch, BrowserRemoteSyncRules.error(RemoteSyncFailure.PhraseMismatch))
        // A newer format must not reach the mismatch page, whose «Start over» deletes the data.
        assertEquals(V5WebDavError.NewerFormat, BrowserRemoteSyncRules.error(RemoteSyncFailure.NewerFormat))
        assertEquals(V5WebDavError.RemoteDataDeleted, BrowserRemoteSyncRules.error(RemoteSyncFailure.RemoteDataDeleted))
        assertEquals(V5WebDavError.LocalStorageError, BrowserRemoteSyncRules.error(RemoteSyncFailure.LocalStorageError))
        assertEquals(V5WebDavError.LocalStorageCorrupted, BrowserRemoteSyncRules.error(RemoteSyncFailure.LocalStorageCorrupted))
    }

    @Test
    fun theMismatchPageNamesTheHost() {
        assertEquals("cloud.example.org", BrowserRemoteSyncRules.host(" https://anna@cloud.example.org/remote.php/dav "))
        assertEquals("cloud.example.org", BrowserRemoteSyncRules.host("cloud.example.org"))
    }

    @Test
    fun serverSurfacesRecoveryEvenWhenNotConnectedAndIsAvailableByDefault() {
        val defaultSync = BrowserRemoteSync(FakePort(RemoteSyncState()))
        assertTrue(defaultSync.available)
        assertEquals(V5SyncServer.NotConnected, defaultSync.server)

        assertEquals(
            V5SyncServer.Unavailable,
            BrowserRemoteSync(FakePort(RemoteSyncState()), available = false).server,
        )
        assertEquals(
            V5SyncServer.Recovery(V5WebDavError.LocalStorageError),
            BrowserRemoteSync(FakePort(RemoteSyncState(server = null, lastError = RemoteSyncFailure.LocalStorageError))).server,
        )
        assertEquals(
            V5SyncServer.Recovery(V5WebDavError.LocalStorageCorrupted),
            BrowserRemoteSync(FakePort(RemoteSyncState(server = null, lastError = RemoteSyncFailure.LocalStorageCorrupted))).server,
        )
        assertEquals(
            V5SyncServer.Recovery(V5WebDavError.RemoteDataDeleted),
            BrowserRemoteSync(FakePort(RemoteSyncState(server = null, lastError = RemoteSyncFailure.RemoteDataDeleted))).server,
        )

        val connectedDeleted = BrowserRemoteSync(
            FakePort(RemoteSyncState(server = "cloud.example.org", lastError = RemoteSyncFailure.RemoteDataDeleted)),
        ).server
        assertTrue(connectedDeleted is V5SyncServer.Connected)
        assertEquals(V5WebDavError.RemoteDataDeleted, (connectedDeleted as V5SyncServer.Connected).state.error)
    }
}
