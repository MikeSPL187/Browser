package dev.sk2andy.materialbrowser.browser.integration

import dev.sk2andy.materialbrowser.data.HistoryClearRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryActivityContractTest {
    @Test
    fun `null intent yields no snapshot id, navigation request, or clear requests`() {
        assertNull(HistoryActivityContract.readLaterSnapshotIdFrom(null))
        assertNull(HistoryActivityContract.navigationRequestFrom(null))
        assertEquals(
            emptyList<HistoryClearRequest>(),
            HistoryActivityContract.clearRequestsFrom(null as android.content.Intent?),
        )
    }

    @Test
    fun `normalizeSnapshotId rejects null and blank values`() {
        assertNull(HistoryActivityContract.normalizeSnapshotId(null))
        assertNull(HistoryActivityContract.normalizeSnapshotId(""))
        assertNull(HistoryActivityContract.normalizeSnapshotId("   \t\n"))
        assertEquals("snapshot-42", HistoryActivityContract.normalizeSnapshotId("snapshot-42"))
    }
}
