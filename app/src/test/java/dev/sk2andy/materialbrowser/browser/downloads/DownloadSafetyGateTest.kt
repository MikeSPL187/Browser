package dev.sk2andy.materialbrowser.browser.downloads

import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSafetyGateTest {
    @Test
    fun `a request with findings waits and saves or cancels once`() {
        val gate = DownloadSafetyGate()
        val events = mutableListOf<String>()
        val request = BrowserDownloadRequest(
            url = "https://www.files.example/get?id=20",
            fileName = "invoice.pdf.apk",
            mimeType = "application/vnd.android.package-archive",
        )

        assertTrue(gate.hold(request, save = { events += "save" }, cancel = { events += "cancel" }))
        assertEquals("files.example", gate.pending?.sourceHost)
        gate.save()
        gate.cancel()

        assertEquals(listOf("save"), events)
        assertNull(gate.pending)
    }

    @Test
    fun `a second tap on a sheet does not answer for the next download`() {
        val gate = DownloadSafetyGate()
        val events = mutableListOf<String>()
        val findings = listOf(DownloadSafetyFinding.AndroidApp)
        gate.hold("first.apk", "files.example", findings, { events += "save first" }, { events += "cancel first" })
        gate.hold("second.apk", "files.example", findings, { events += "save second" }, { events += "cancel second" })

        val first = requireNotNull(gate.pending)
        gate.save(first)
        gate.save(first)
        gate.cancel(first)

        assertEquals(listOf("save first"), events)
        assertEquals("second.apk", gate.pending?.fileName)
    }

    @Test
    fun `a file checked by its caller is held by its own name and host`() {
        val gate = DownloadSafetyGate()
        val events = mutableListOf<String>()
        val findings = listOf(DownloadSafetyFinding.DisguisedName, DownloadSafetyFinding.AndroidApp)

        assertFalse(gate.hold("photo.png", "files.example", emptyList(), save = {}, cancel = {}))
        assertTrue(gate.hold("invoice.pdf.apk", "files.example", findings, { events += "save" }, { events += "cancel" }))

        val pending = requireNotNull(gate.pending)
        assertEquals("invoice.pdf.apk", pending.fileName)
        assertEquals("files.example", pending.sourceHost)
        assertEquals(findings, pending.findings)
        gate.cancel()
        assertEquals(listOf("cancel"), events)
    }

    @Test
    fun `final metadata of a context download asks when it brings a new finding`() {
        val gate = DownloadSafetyGate()
        val events = mutableListOf<String>()
        val guessed = BrowserDownloadRequest(
            url = "https://files.example/get?id=20",
            fileName = "get",
            mimeType = "application/octet-stream",
        )
        val final = BrowserDownloadRequest(
            url = "https://files.example/get?id=20",
            fileName = "invoice.pdf.apk",
            mimeType = "application/vnd.android.package-archive",
        )

        assertTrue(gate.holdFinal(guessed, final, { events += "save" }, { events += "cancel" }))
        val pending = requireNotNull(gate.pending)
        assertEquals("invoice.pdf.apk", pending.fileName)
        assertEquals(
            listOf(DownloadSafetyFinding.DisguisedName, DownloadSafetyFinding.AndroidApp),
            pending.findings,
        )
        gate.cancel()
        assertEquals(listOf("cancel"), events)
    }

    @Test
    fun `final metadata does not ask again for findings already answered`() {
        val gate = DownloadSafetyGate()
        val apkLink = BrowserDownloadRequest(
            url = "https://files.example/App.apk",
            fileName = "App.apk",
            mimeType = "application/vnd.android.package-archive",
        )
        val plainFile = BrowserDownloadRequest(
            url = "https://files.example/get?id=21",
            fileName = "report.pdf",
            mimeType = "application/pdf",
        )

        assertFalse(gate.holdFinal(apkLink, apkLink.copy(fileName = "App-1.2.apk"), save = {}, cancel = {}))
        assertFalse(gate.holdFinal(plainFile.copy(fileName = "get"), plainFile, save = {}, cancel = {}))
        assertNull(gate.pending)
        assertTrue(
            gate.holdFinal(
                plainFile,
                plainFile.copy(url = "http://files.example/report.pdf"),
                save = {},
                cancel = {},
            ),
        )
        assertEquals(listOf(DownloadSafetyFinding.InsecureSource), gate.pending?.findings)
    }

    @Test
    fun `hosts are named without www and only when the address has one`() {
        assertEquals("files.example", DownloadSafetyGate.hostOf("https://www.files.example/a"))
        assertEquals("files.example", DownloadSafetyGate.hostOf("https://www.files.example/a[1].apk"))
        assertEquals("malware.example", DownloadSafetyGate.hostOf("https://apple.com@malware.example/payload.apk"))
        assertEquals("files.example", DownloadSafetyGate.hostOf("https://user:pass@www.files.example:8443/app.apk"))
        assertTrue(DownloadSafetyGate.hostOf("https://аррӏе.com/a[1].apk")?.startsWith("xn--") == true)
        assertNull(DownloadSafetyGate.hostOf("blob:https://files.example/1"))
        assertNull(DownloadSafetyGate.hostOf(null))
        assertNull(DownloadSafetyGate.hostOf("not a url"))
    }

    @Test
    fun `hold flags DangerousSite when isDangerousUrl returns true`() {
        val gate = DownloadSafetyGate(isDangerousUrl = { it.contains("evil.example") })
        val request = BrowserDownloadRequest(
            url = "https://evil.example/report.pdf",
            fileName = "report.pdf",
            mimeType = "application/pdf",
        )

        assertTrue(gate.hold(request, save = {}, cancel = {}))
        assertEquals("evil.example", gate.pending?.sourceHost)
        assertEquals(listOf(DownloadSafetyFinding.DangerousSite), gate.pending?.findings)
    }

    @Test
    fun `holdFinal holds download when redirect lands on a dangerous URL`() {
        val gate = DownloadSafetyGate(isDangerousUrl = { it.contains("evil.example") })
        val checked = BrowserDownloadRequest(
            url = "https://good.example/redirect",
            fileName = "report.pdf",
            mimeType = "application/pdf",
        )
        val final = BrowserDownloadRequest(
            url = "https://evil.example/payload.pdf",
            fileName = "payload.pdf",
            mimeType = "application/pdf",
        )
        val events = mutableListOf<String>()

        assertTrue(gate.holdFinal(checked, final, save = { events += "save" }, cancel = { events += "cancel" }))
        val pending = requireNotNull(gate.pending)
        assertEquals("evil.example", pending.sourceHost)
        assertEquals(listOf(DownloadSafetyFinding.DangerousSite), pending.findings)
        gate.cancel()
        assertEquals(listOf("cancel"), events)
    }

    @Test
    fun `holdFinal does not re-prompt when checked URL was already dangerous and no new findings appear`() {
        val gate = DownloadSafetyGate(isDangerousUrl = { it.contains("evil.example") })
        val checked = BrowserDownloadRequest(
            url = "https://evil.example/start.pdf",
            fileName = "start.pdf",
            mimeType = "application/pdf",
        )
        val final = BrowserDownloadRequest(
            url = "https://evil.example/final.pdf",
            fileName = "final.pdf",
            mimeType = "application/pdf",
        )

        assertFalse(gate.holdFinal(checked, final, save = {}, cancel = {}))
        assertNull(gate.pending)
    }
}
