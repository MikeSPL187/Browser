package dev.sk2andy.materialbrowser.browser.gecko

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamEntry
import dev.sk2andy.materialbrowser.browser.engine.MediaStoreDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.engine.ResumableGeckoDownloadStreamEntry

@RunWith(AndroidJUnit4::class)
class MediaStoreDownloadStreamSinkInstrumentedTest {
    @Test
    fun committedDownloadUsesConfiguredSubdirectory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val store = BrowserSessionStore(context)
        val originalSettings = store.loadDownloadSettings()
        val subdirectory = "CandyTest-${System.nanoTime()}"
        var entry: GeckoDownloadStreamEntry? = null

        try {
            store.saveDownloadSettings(
                originalSettings.copy(downloadSubdirectory = subdirectory),
            )
            val opened = MediaStoreDownloadStreamSink(context).open(
                fileName = "folder-fixture.txt",
                mimeType = "text/plain",
            )
            entry = opened
            opened.output.write("Candy folder fixture".toByteArray(StandardCharsets.UTF_8))
            opened.commit()

            resolver.query(
                opened.uri,
                arrayOf(MediaStore.Downloads.RELATIVE_PATH),
                null,
                null,
                null,
            )?.use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(
                    "Download/$subdirectory",
                    cursor.getString(0).trimEnd('/'),
                )
            } ?: error("MediaStore did not return the committed download")
        } finally {
            entry?.let { resolver.delete(it.uri, null, null) }
            store.saveDownloadSettings(originalSettings)
        }
    }

    @Test
    fun pauseStreamAndReopenForAppendAppendsBytesBeforeCommit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        var entry: GeckoDownloadStreamEntry? = null

        try {
            val opened = MediaStoreDownloadStreamSink(context).open(
                fileName = "append-fixture-${System.nanoTime()}.bin",
                mimeType = "application/octet-stream",
            )
            entry = opened
            assertTrue(opened is ResumableGeckoDownloadStreamEntry)
            val resumable = opened as ResumableGeckoDownloadStreamEntry

            resumable.output.write("first-half-".toByteArray(StandardCharsets.UTF_8))
            resumable.pauseStream()

            val appendedOutput = resumable.reopenForAppend()
            appendedOutput.write("second-half".toByteArray(StandardCharsets.UTF_8))
            resumable.commit()

            val saved = resolver.openInputStream(resumable.uri)?.use { it.readBytes() }
                ?: error("MediaStore did not return appended download")
            assertArrayEquals(
                "first-half-second-half".toByteArray(StandardCharsets.UTF_8),
                saved,
            )
        } finally {
            entry?.let { resolver.delete(it.uri, null, null) }
        }
    }

    @Test
    fun pauseStreamAndReopenForOverwriteTruncatesEarlierBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        var entry: GeckoDownloadStreamEntry? = null

        try {
            val opened = MediaStoreDownloadStreamSink(context).open(
                fileName = "overwrite-fixture-${System.nanoTime()}.bin",
                mimeType = "application/octet-stream",
            )
            entry = opened
            assertTrue(opened is ResumableGeckoDownloadStreamEntry)
            val resumable = opened as ResumableGeckoDownloadStreamEntry

            resumable.output.write("initial-much-longer-payload-0123456789".toByteArray(StandardCharsets.UTF_8))
            resumable.pauseStream()

            val overwrittenOutput = resumable.reopenForOverwrite()
            overwrittenOutput.write("short".toByteArray(StandardCharsets.UTF_8))
            resumable.commit()

            val saved = resolver.openInputStream(resumable.uri)?.use { it.readBytes() }
                ?: error("MediaStore did not return overwritten download")
            assertArrayEquals(
                "short".toByteArray(StandardCharsets.UTF_8),
                saved,
            )
        } finally {
            entry?.let { resolver.delete(it.uri, null, null) }
        }
    }
}
