package dev.sk2andy.materialbrowser.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDeviceIconCatalogTest {
    @Test
    fun `shared catalog exposes Android profile icons exactly once`() {
        val root = File(System.getProperty("user.dir").orEmpty())
        val catalogFile = listOf(
            File(root, "sync/protocol/device-icons-v1.json"),
            File(root, "../sync/protocol/device-icons-v1.json"),
        ).first(File::isFile)
        val catalog = SyncDeviceIconCatalog.decode(catalogFile.readText())
        assertEquals(54, catalog.icons.size)
        assertTrue(catalog.contains("phone"))
        assertTrue(catalog.contains("computer"))
        assertTrue(catalog.icons.all { it.emoji.isNotBlank() && it.label.isNotBlank() })
    }

    @Test
    fun `decode uses strict json parsing for reordered keys and rejects malformed or extra fields`() {
        val reordered = """{"icons":[{"label":"Phone","emoji":"📱","id":"phone"}],"schemaVersion":1}"""
        val catalog = SyncDeviceIconCatalog.decode(reordered)
        assertEquals(listOf(SyncDeviceIconDefinition("phone", "📱", "Phone")), catalog.icons)

        assertThrows(IllegalArgumentException::class.java) {
            SyncDeviceIconCatalog.decode("""{"schemaVersion":1,"icons":[{"id":"phone","emoji":"📱","label":"Phone","extra":true}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncDeviceIconCatalog.decode("""{"schemaVersion":1,"icons":[{"id":"phone","emoji":"📱","label":"Phone"}]} trailing""")
        }
    }
}
