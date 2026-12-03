package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.sk2andy.materialbrowser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class AndroidBackupRulesInstrumentedTest {
    @Test
    fun encryptedCloudBackupCarriesOnlyUserConfigurationFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0)
        val parser = context.resources.getXml(R.xml.data_extraction_rules)
        var inCloudBackup = false
        var inDeviceTransfer = false
        var encryptedCloudBackup = false
        var hasDeviceTransfer = false
        val cloudBackupIncluded = mutableSetOf<Pair<String, String>>()
        val deviceTransferIncluded = mutableSetOf<Pair<String, String>>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "cloud-backup" -> {
                        inCloudBackup = true
                        encryptedCloudBackup = parser.getAttributeValue(
                            null,
                            "disableIfNoEncryptionCapabilities",
                        ) == "true"
                    }
                    "device-transfer" -> {
                        hasDeviceTransfer = true
                        inDeviceTransfer = true
                    }
                    "include" -> {
                        val entry = parser.getAttributeValue(null, "domain") to
                            parser.getAttributeValue(null, "path")
                        if (inCloudBackup) cloudBackupIncluded += entry
                        if (inDeviceTransfer) deviceTransferIncluded += entry
                    }
                }
            } else if (parser.eventType == XmlPullParser.END_TAG) {
                when (parser.name) {
                    "cloud-backup" -> inCloudBackup = false
                    "device-transfer" -> inDeviceTransfer = false
                }
            }
            parser.next()
        }

        val expectedAllowlist = setOf(
            "file" to "candy_filter_rules.json",
            "file" to "candy_filter_rules.json.bak",
            "file" to "user_scripts.json",
            "file" to "user_scripts.json.bak",
        )
        assertTrue(encryptedCloudBackup)
        assertTrue(hasDeviceTransfer)
        // Shared preferences hold tabs, history, favorites and sync credentials.
        listOf(cloudBackupIncluded, deviceTransferIncluded).forEach { included ->
            assertTrue(included.none { (domain, _) -> domain == "sharedpref" })
            assertTrue(included.none { (domain, _) -> domain == "database" })
            assertFalse(("root" to ".") in included)
            assertEquals(expectedAllowlist, included)
        }
    }
}
