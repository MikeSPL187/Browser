package dev.sk2andy.materialbrowser.data

import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.ProfileLockTrigger
import dev.sk2andy.materialbrowser.browser.ProfileProtection
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHistoryRulesTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 8, 20)
    private val nowMillis = today.atTime(12, 0).atZone(berlin).toInstant().toEpochMilli()

    @Test
    fun `statuses distinguish active and terminal downloads`() {
        assertTrue(DownloadStatus.Pending.isActive)
        assertTrue(DownloadStatus.Running.isActive)
        assertTrue(DownloadStatus.Paused.isActive)
        assertFalse(DownloadStatus.Successful.isActive)
        assertFalse(DownloadStatus.Failed.isActive)
        assertFalse(DownloadStatus.Cancelled.isActive)
        assertTrue(DownloadStatus.Successful.isTerminal)
        assertFalse(DownloadStatus.Running.isTerminal)
    }

    @Test
    fun `search matches the file name ignoring case and whitespace`() {
        val named = entry(id = 1, name = "Candy Manual.pdf", source = "https://example.com")
        val sourced = entry(id = 2, name = "Archive.zip", source = "https://CANDY.example")
        val unrelated = entry(id = 3, name = "Notes.txt", source = "https://other.example")

        assertEquals(
            listOf(named),
            visible(listOf(named, unrelated, sourced), query = "  candy  "),
        )
    }

    @Test
    fun `search finds a file the same way while it downloads and after it finishes`() {
        val downloading = entry(
            id = -4,
            name = "research-notes.pdf",
            source = "https://research.example/notes",
            status = DownloadStatus.Running,
        )
        val finished = downloading.copy(id = 40, source = "", status = DownloadStatus.Successful)

        assertEquals(listOf(downloading), visible(listOf(downloading), query = "research"))
        assertEquals(listOf(finished), visible(listOf(finished), query = "research"))
        assertEquals(emptyList<DownloadEntry>(), visible(listOf(downloading), query = "research.example"))
        assertEquals(emptyList<DownloadEntry>(), visible(listOf(finished), query = "research.example"))
    }

    @Test
    fun `entries are ordered newest first with stable id tie breaker`() {
        val older = entry(id = 9, lastModified = 10)
        val tiedLowerId = entry(id = 2, lastModified = 20)
        val tiedHigherId = entry(id = 3, lastModified = 20)

        assertEquals(
            listOf(tiedHigherId, tiedLowerId, older),
            visible(listOf(older, tiedLowerId, tiedHigherId)),
        )
    }

    @Test
    fun `today filter uses local day boundary`() {
        val beforeToday = entry(
            id = 1,
            lastModified = today.minusDays(1).atTime(23, 59).atZone(berlin).toInstant().toEpochMilli(),
        )
        val atToday = entry(
            id = 2,
            lastModified = today.atStartOfDay(berlin).toInstant().toEpochMilli(),
        )

        assertEquals(
            listOf(atToday),
            visible(listOf(beforeToday, atToday), timeFilter = DownloadTimeFilter.Today),
        )
    }

    @Test
    fun `seven and thirty day filters include complete local boundary day`() {
        val sevenDayBoundary = entry(id = 7, lastModified = startOfDay(today.minusDays(6)))
        val beforeSevenDays = entry(id = 8, lastModified = startOfDay(today.minusDays(7)))
        val thirtyDayBoundary = entry(id = 30, lastModified = startOfDay(today.minusDays(29)))
        val beforeThirtyDays = entry(id = 31, lastModified = startOfDay(today.minusDays(30)))

        assertEquals(
            listOf(sevenDayBoundary),
            visible(
                listOf(beforeSevenDays, sevenDayBoundary),
                timeFilter = DownloadTimeFilter.Last7Days,
            ),
        )
        assertEquals(
            listOf(sevenDayBoundary, beforeSevenDays, thirtyDayBoundary),
            visible(
                listOf(beforeThirtyDays, thirtyDayBoundary, beforeSevenDays, sevenDayBoundary),
                timeFilter = DownloadTimeFilter.Last30Days,
            ),
        )
    }

    @Test
    fun `all filter retains entries regardless of age`() {
        val old = entry(id = 1, lastModified = startOfDay(today.minusDays(365)))

        assertEquals(listOf(old), visible(listOf(old), timeFilter = DownloadTimeFilter.All))
    }

    @Test
    fun `progress clamps byte counts and keeps unknown totals indeterminate`() {
        assertEquals(0f, DownloadHistoryRules.progress(entry(bytes = -10, total = 100)))
        assertEquals(0.25f, DownloadHistoryRules.progress(entry(bytes = 25, total = 100)))
        assertEquals(1f, DownloadHistoryRules.progress(entry(bytes = 125, total = 100)))
        assertNull(DownloadHistoryRules.progress(entry(bytes = 25, total = 0)))
        assertNull(DownloadHistoryRules.progress(entry(bytes = 25, total = -1)))
    }

    @Test
    fun `clearable IDs contain only terminal downloads`() {
        val entries = DownloadStatus.entries.mapIndexed { index, status ->
            entry(id = index.toLong(), status = status)
        }

        assertEquals(
            setOf(3L, 4L, 5L),
            DownloadHistoryRules.clearableTerminalIds(entries),
        )
    }

    @Test
    fun `recents preview is disabled when protected profiles or private downloads exist`() {
        val home = BrowserProfile(id = "candy", emoji = "🏠")
        val workProtected = BrowserProfile(
            id = "work",
            emoji = "💼",
            protection = ProfileProtection(ProfileLockTrigger.AppBackgrounded),
        )
        val regularDownload = entry(id = 1, isPrivate = false)
        val privateDownload = entry(id = 2, status = DownloadStatus.Failed, isPrivate = true)

        assertTrue(
            DownloadHistoryRules.shouldEnableRecentsPreview(
                profiles = listOf(home),
                profilesEnabled = true,
                downloads = listOf(regularDownload),
                hasRuntimePrivateDownloads = false,
            ),
        )
        assertFalse(
            DownloadHistoryRules.shouldEnableRecentsPreview(
                profiles = listOf(home, workProtected),
                profilesEnabled = true,
                downloads = listOf(regularDownload),
                hasRuntimePrivateDownloads = false,
            ),
        )
        assertTrue(
            DownloadHistoryRules.shouldEnableRecentsPreview(
                profiles = listOf(home, workProtected),
                profilesEnabled = false,
                downloads = listOf(regularDownload),
                hasRuntimePrivateDownloads = false,
            ),
        )
        assertFalse(
            DownloadHistoryRules.shouldEnableRecentsPreview(
                profiles = listOf(home),
                profilesEnabled = true,
                downloads = listOf(regularDownload, privateDownload),
                hasRuntimePrivateDownloads = false,
            ),
        )
        assertFalse(
            DownloadHistoryRules.shouldEnableRecentsPreview(
                profiles = listOf(home),
                profilesEnabled = true,
                downloads = emptyList(),
                hasRuntimePrivateDownloads = true,
            ),
        )
    }

    private fun visible(
        entries: List<DownloadEntry>,
        query: String = "",
        timeFilter: DownloadTimeFilter = DownloadTimeFilter.All,
    ): List<DownloadEntry> = DownloadHistoryRules.visibleEntries(
        entries = entries,
        query = query,
        timeFilter = timeFilter,
        nowMillis = nowMillis,
        zoneId = berlin,
    )

    private fun startOfDay(date: LocalDate): Long =
        date.atStartOfDay(berlin).toInstant().toEpochMilli()

    private fun entry(
        id: Long = 1,
        name: String = "file.bin",
        source: String = "https://example.com/file.bin",
        status: DownloadStatus = DownloadStatus.Successful,
        bytes: Long = 100,
        total: Long = 100,
        lastModified: Long = nowMillis,
        mime: String = "application/octet-stream",
        isPrivate: Boolean = false,
    ) = DownloadEntry(
        id = id,
        name = name,
        source = source,
        status = status,
        bytes = bytes,
        total = total,
        lastModified = lastModified,
        mime = mime,
        isPrivate = isPrivate,
    )
}
