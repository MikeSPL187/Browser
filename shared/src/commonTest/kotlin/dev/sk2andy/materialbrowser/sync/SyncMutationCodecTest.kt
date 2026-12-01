package dev.sk2andy.materialbrowser.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SyncMutationCodecTest {
    @Test
    fun `decodes extension navigate deltas with default ports underscores and trailing fqdn dot`() {
        val raw = """{"schemaVersion":2,"mutationId":"mut-1","targetDeviceId":"dev-1","type":"navigate","candyId":"tab-1","title":"Docs","url":"https://sub_domain.example.com.:443/path?q=1"}"""
        val decoded = SyncMutationCodec.decode(raw) as SyncPendingMutation.Navigate
        assertEquals("mut-1", decoded.mutationId)
        assertEquals("dev-1", decoded.targetDeviceId)
        assertEquals("tab-1", decoded.candyId)
        assertEquals("https://sub_domain.example.com./path?q=1", decoded.url)
    }

    @Test
    fun `decodes open mutation regardless of url normalization differences while rejecting non-http schemes`() {
        val valid = """{"schemaVersion":2,"mutationId":"mut-2","targetDeviceId":"dev-1","type":"open","tab":{"candyId":"tab-2","windowId":0,"index":0,"groupId":null,"active":true,"pinned":false,"title":"Home","url":"http://EXAMPLE.COM:80/"}}"""
        val decoded = SyncMutationCodec.decode(valid) as SyncPendingMutation.Open
        assertEquals("http://example.com/", decoded.tab.url)

        val invalidScheme = """{"schemaVersion":2,"mutationId":"mut-3","targetDeviceId":"dev-1","type":"navigate","candyId":"tab-3","title":"Bad","url":"javascript:alert(1)"}"""
        assertFailsWith<IllegalArgumentException> {
            SyncMutationCodec.decode(invalidScheme)
        }
    }
}
