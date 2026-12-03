package dev.sk2andy.materialbrowser.browser.credentials

import dev.sk2andy.materialbrowser.blocking.SsrfSafeDns
import java.net.InetAddress
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangePasswordPageTest {
    @Test
    fun `rejects non-https and non-http schemes without network calls or ClassCastException`() {
        val unusedFactory = mockClient { error("should not execute network call") }

        listOf(
            "http://example.com",
            "file:///etc/passwd",
            "ftp://example.com",
            "jar:file:///tmp/a.jar!/b",
            "javascript:alert(1)",
            "not a url",
        ).forEach { origin ->
            assertEquals(
                origin.trimEnd('/') + "/",
                ChangePasswordPage.resolve(origin, unusedFactory),
            )
        }
    }

    @Test
    fun `uses HEAD with GET fallback on 405 and resolves well-known page when missing probe is 404`() {
        val methodsSeen = mutableListOf<String>()
        val client = mockClient { request ->
            methodsSeen += "${request.method} ${request.url.encodedPath}"
            when {
                request.url.encodedPath == "/.well-known/change-password" && request.method == "HEAD" ->
                    response(request, 405)
                request.url.encodedPath == "/.well-known/change-password" && request.method == "GET" ->
                    response(request, 200)
                else -> response(request, 404)
            }
        }

        val target = ChangePasswordPage.resolve("https://Example.COM:443", client)

        assertEquals("https://example.com/.well-known/change-password", target)
        assertEquals(
            listOf(
                "HEAD /.well-known/change-password",
                "GET /.well-known/change-password",
                "HEAD /.well-known/resource-that-should-not-exist-whose-status-code-should-not-be-200",
            ),
            methodsSeen,
        )
    }

    @Test
    fun `follows bounded safe HTTPS redirects and rejects redirect loops, http downgrades, and SSRF targets`() {
        val safeRedirectClient = mockClient { request ->
            when (request.url.toString()) {
                "https://example.com/.well-known/change-password" ->
                    response(request, 302, location = "https://accounts.example.com/password")
                "https://accounts.example.com/password" ->
                    response(request, 200)
                else -> response(request, 404)
            }
        }
        assertEquals(
            "https://example.com/.well-known/change-password",
            ChangePasswordPage.resolve("https://example.com", safeRedirectClient),
        )

        // Redirect to loopback literal is rejected -> falls back to origin root.
        val loopbackRedirectClient = mockClient { request ->
            if (request.url.encodedPath == "/.well-known/change-password") {
                response(request, 302, location = "https://127.0.0.1/admin")
            } else {
                response(request, 404)
            }
        }
        assertEquals(
            "https://example.com/",
            ChangePasswordPage.resolve("https://example.com", loopbackRedirectClient),
        )

        // Redirect downgrade to plain HTTP is rejected.
        val downgradeClient = mockClient { request ->
            if (request.url.encodedPath == "/.well-known/change-password") {
                response(request, 301, location = "http://example.com/change-password")
            } else {
                response(request, 404)
            }
        }
        assertNull(ChangePasswordPage.status("https://example.com/.well-known/change-password", downgradeClient))

        // Redirect chain exceeding MAX_REDIRECTS fails closed.
        val loopClient = mockClient { request ->
            response(request, 302, location = "https://example.com/hop")
        }
        assertNull(ChangePasswordPage.status("https://example.com/.well-known/change-password", loopClient))

        // Default HTTP client uses SSRF-safe DNS, disables automatic redirects, and sets callTimeout.
        val ssrfClient = ChangePasswordPage.newHttpClient(
            dns = SsrfSafeDns { listOf(InetAddress.getByName("127.0.0.1")) },
        )
        assertFalse(ssrfClient.followRedirects)
        assertFalse(ssrfClient.followSslRedirects)
        assertTrue(ssrfClient.callTimeoutMillis in 1..10_000)
        assertNull(ChangePasswordPage.status("https://internal.example/.well-known/change-password", ssrfClient))
    }

    private fun mockClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun response(request: Request, code: Int, location: String? = null): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Status $code")
            .apply { if (location != null) header("Location", location) }
            .body(ByteArray(0).toResponseBody("text/plain".toMediaTypeOrNull()))
            .build()
}
