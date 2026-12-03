package dev.sk2andy.materialbrowser.blocking

import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CandySubscriptionClientTest {
    @Test
    fun `ssrf validator rejects loopback, private, cgnat, link-local, multicast, ula, and embedded ipv4`() {
        val blocked = listOf(
            "127.0.0.1",
            "127.255.0.1",
            "0.0.0.0",
            "10.0.0.1",
            "100.64.0.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.0.0.1",
            "192.168.1.1",
            "198.18.0.1",
            "169.254.169.254",
            "224.0.0.1",
            "240.0.0.1",
            "::1",
            "::",
            "fe80::1",
            "fec0::1",
            "fc00::1",
            "fd12:3456::1",
            "ff02::1",
            "100::1",
            "2001:0000:5ef5:79fd::80ff:fffe",
            "2001:2::1",
            "2001:db8::1",
            "::ffff:127.0.0.1",
            "::ffff:169.254.169.254",
            "::ffff:10.0.0.1",
            "::ffff:192.168.0.1",
            "64:ff9b::127.0.0.1",
            "2002:7f00:0001::1",
        )
        blocked.forEach { ip ->
            assertFalse("expected $ip to be rejected", SsrfAddressValidator.isPublicRoutable(InetAddress.getByName(ip)))
        }

        // Explicitly construct raw Inet6Address instances for ::ffff:0:0/96, ::/96, ::ffff:0:0:0/96, and 64:ff9b:1::/48
        // since InetAddress.getByName("...") normalizes ::ffff:127.0.0.1 to Inet4Address on JVM.
        val ipv4MappedLoopback = Inet6Address.getByAddress(
            null,
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1),
            -1,
        )
        val ipv4CompatiblePrivate = Inet6Address.getByAddress(
            null,
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1),
            -1,
        )
        val ipv4TranslatedMetadata = Inet6Address.getByAddress(
            null,
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 0, 0, -87, -2, -87, -2),
            -1,
        )
        val nat64LocalPrivate = Inet6Address.getByAddress(
            null,
            byteArrayOf(0x00, 0x64, -1, -101, 0x00, 0x01, 0, 0, 0, 0, 0, 0, -64, -88, 1, 1),
            -1,
        )
        assertFalse(SsrfAddressValidator.isPublicRoutable(ipv4MappedLoopback))
        assertFalse(SsrfAddressValidator.isPublicRoutable(ipv4CompatiblePrivate))
        assertFalse(SsrfAddressValidator.isPublicRoutable(ipv4TranslatedMetadata))
        assertFalse(SsrfAddressValidator.isPublicRoutable(nat64LocalPrivate))
    }

    @Test
    fun `ssrf validator accepts public unicast ipv4 and ipv6 addresses`() {
        val allowed = listOf(
            "93.184.216.34",
            "1.1.1.1",
            "172.32.0.1",
            "100.128.0.1",
            "2606:4700:4700::1111",
        )
        allowed.forEach { ip ->
            assertTrue("expected $ip to be accepted", SsrfAddressValidator.isPublicRoutable(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun `ssrf safe dns rejects single private ip, mixed public-plus-private rebinding records, and empty results`() {
        val privateDns = SsrfSafeDns { listOf(InetAddress.getByName("127.0.0.1")) }
        try {
            privateDns.lookup("internal.example")
            fail("expected SsrfBlockedException")
        } catch (_: SsrfBlockedException) {
            // Expected
        }

        val mixedDns = SsrfSafeDns {
            listOf(
                InetAddress.getByName("93.184.216.34"),
                InetAddress.getByName("10.0.0.5"),
            )
        }
        try {
            mixedDns.lookup("rebind.example")
            fail("expected SsrfBlockedException on mixed DNS response")
        } catch (_: SsrfBlockedException) {
            // Expected
        }

        val emptyDns = SsrfSafeDns { emptyList() }
        try {
            emptyDns.lookup("missing.example")
            fail("expected UnknownHostException")
        } catch (_: UnknownHostException) {
            // Expected
        }

        val publicAddrs = listOf(InetAddress.getByName("1.1.1.1"))
        val publicDns = SsrfSafeDns { publicAddrs }
        assertEquals(publicAddrs, publicDns.lookup("public.example"))
    }

    @Test
    fun `fetch rejects non-https, ip literals, and private dns resolutions`() {
        val unusedFactory = mockClient { error("should not execute network call") }

        assertEquals(
            CandySubscriptionResult.Error("https-required"),
            CandySubscriptionClient.fetch("http://filters.example/list.txt", unusedFactory),
        )
        assertEquals(
            CandySubscriptionResult.Error("https-required"),
            CandySubscriptionClient.fetch("https://127.0.0.1/list.txt", unusedFactory),
        )
        assertEquals(
            CandySubscriptionResult.Error("https-required"),
            CandySubscriptionClient.fetch("https://[::1]/list.txt", unusedFactory),
        )

        val ssrfClient = CandySubscriptionClient.newHttpClient(
            dns = SsrfSafeDns { listOf(InetAddress.getByName("169.254.169.254")) },
        )
        assertEquals(
            CandySubscriptionResult.Error("blocked-address"),
            CandySubscriptionClient.fetch("https://metadata.example/list.txt", ssrfClient),
        )
    }

    @Test
    fun `fetch disables redirects and rejects 302 and oversized responses`() {
        val defaultLikeClient = CandySubscriptionClient.newHttpClient()
        assertFalse(defaultLikeClient.followRedirects)
        assertFalse(defaultLikeClient.followSslRedirects)
        assertEquals(SsrfSafeOkHttp.DEFAULT_CALL_TIMEOUT_MS.toInt(), defaultLikeClient.callTimeoutMillis)

        val customTimeoutClient = SsrfSafeOkHttp.newClient(callTimeoutMs = 5_000L)
        assertEquals(5_000, customTimeoutClient.callTimeoutMillis)

        listOf(301, 302, 307, 308).forEach { redirectCode ->
            val redirectClient = mockClient { request ->
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(redirectCode)
                    .message("Redirect")
                    .header("Location", "https://127.0.0.1/secret")
                    .body(ByteArray(0).toResponseBody("text/plain".toMediaTypeOrNull()))
                    .build()
            }
            assertEquals(
                CandySubscriptionResult.Error("http-$redirectCode"),
                CandySubscriptionClient.fetch("https://filters.example/list.txt", redirectClient),
            )
        }

        val oversizedHeaderClient = mockClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(ByteArray(CandySubscriptionRules.MAX_BYTES + 1).toResponseBody("text/plain".toMediaTypeOrNull()))
                .build()
        }
        assertEquals(
            CandySubscriptionResult.Error("size-limit"),
            CandySubscriptionClient.fetch("https://filters.example/huge.txt", oversizedHeaderClient),
        )

        val oversizedStreamClient = mockClient { request ->
            val chunkedBody = object : ResponseBody() {
                private val data = ByteArray(CandySubscriptionRules.MAX_BYTES + 16) { 'a'.code.toByte() }
                override fun contentType() = "text/plain".toMediaTypeOrNull()
                override fun contentLength(): Long = -1L
                override fun source(): BufferedSource = Buffer().write(data)
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(chunkedBody)
                .build()
        }
        assertEquals(
            CandySubscriptionResult.Error("size-limit"),
            CandySubscriptionClient.fetch("https://filters.example/stream.txt", oversizedStreamClient),
        )
    }

    @Test
    fun `fetch returns preview on valid public https filter list`() {
        val validClient = mockClient { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("||tracker.example^\n".toByteArray().toResponseBody("text/plain".toMediaTypeOrNull()))
                .build()
        }

        val result = CandySubscriptionClient.fetch("https://filters.example/list.txt", validClient)
        assertTrue(result is CandySubscriptionResult.Preview)
        val preview = result as CandySubscriptionResult.Preview
        assertEquals("https://filters.example/list.txt", preview.sourceUrl)
        assertTrue(preview.preview.isApplicable)
        assertEquals(listOf("tracker.example"), preview.preview.rules.map { it.requestHost })
    }

    private fun mockClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
}
