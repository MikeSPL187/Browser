package dev.sk2andy.materialbrowser.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncConnectionRulesTest {
    private val catalog = SyncDeviceIconCatalog(
        listOf(SyncDeviceIconDefinition("phone", "📱", "Phone")),
    )

    @Test
    fun `normalization trims existing local profile identity`() {
        val normalized = SyncConnectionRules.normalize(
            settings(localProfileId = "  personal  "),
            catalog,
        )

        assertEquals("personal", normalized?.localProfileId)
    }

    @Test
    fun `normalization rejects missing or oversized local profile identity`() {
        assertNull(SyncConnectionRules.normalize(settings(localProfileId = "   "), catalog))
        assertNull(SyncConnectionRules.normalize(settings(localProfileId = "p".repeat(129)), catalog))
    }

    @Test
    fun `normalization rejects remote cleartext HTTP endpoints while allowing HTTPS and loopback`() {
        assertNull(
            SyncConnectionRules.normalize(
                settings(localProfileId = "personal").copy(endpoint = "http://sync.example/"),
                catalog,
            ),
        )
        assertEquals(
            "https://sync.example/",
            SyncConnectionRules.normalize(
                settings(localProfileId = "personal").copy(endpoint = "https://sync.example"),
                catalog,
            )?.endpoint,
        )
        assertEquals(
            "http://127.0.0.1:8080/",
            SyncConnectionRules.normalize(
                settings(localProfileId = "personal").copy(endpoint = "http://127.0.0.1:8080"),
                catalog,
            )?.endpoint,
        )
    }

    private fun settings(localProfileId: String) = SyncConnectionSettings(
        endpoint = "https://sync.example/",
        username = "candy",
        deviceName = "Phone",
        iconCatalogId = "phone",
        iconAccentHue = 312,
        localProfileId = localProfileId,
    )
}
