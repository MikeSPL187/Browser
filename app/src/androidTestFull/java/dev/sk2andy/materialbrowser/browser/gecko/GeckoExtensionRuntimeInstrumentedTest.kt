package dev.sk2andy.materialbrowser.browser.gecko

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtension
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionManagementContext
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionMutationResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionPermissionDecision

@RunWith(AndroidJUnit4::class)
class GeckoExtensionRuntimeInstrumentedTest {
    @Test
    fun mozillaSignedXpiUsesUserInstallPipelineAndAppearsInInventory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val completed = CountDownLatch(1)
        val result = AtomicReference<GeckoExtensionMutationResult>()
        val installedId = AtomicReference<String?>()
        var runtime: GeckoViewRuntimeHandle? = null
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val activeRuntime = GeckoRuntimeOwner.getOrCreate(context) as GeckoViewRuntimeHandle
                runtime = activeRuntime
                val repository = GeckoExtensionRepository(activeRuntime.extensions) {
                    GeckoExtensionPermissionDecision(
                        grantPermissions = true,
                        allowInPrivateBrowsing = false,
                    )
                }
                CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
                    val installed = activeRuntime.extensions.listInstalled()
                    installed
                        .filter { extension ->
                            !extension.isBuiltIn &&
                                extension.name.orEmpty().contains("uBlock", ignoreCase = true)
                        }
                        .forEach { existing ->
                            activeRuntime.extensions.uninstall(existing.id)
                        }
                    val mutation = repository.installSignedXpi(
                        rawUri = SIGNED_EXTENSION_URI,
                        context = GeckoExtensionManagementContext(
                            profileId = "firefox-extension-install",
                            isPrivate = false,
                        ),
                    )
                    if (mutation is GeckoExtensionMutationResult.Applied) {
                        installedId.set(mutation.extensionId)
                    }
                    result.set(mutation)
                    completed.countDown()
                }
            }

            assertTrue("Mozilla-signed XPI install did not finish", completed.await(45, TimeUnit.SECONDS))
            val applied = result.get() as GeckoExtensionMutationResult.Applied
            val extension = checkNotNull(applied.snapshot.extension(applied.extensionId))
            assertFalse(extension.isBuiltIn)
            assertTrue(extension.enabled)
            assertFalse(extension.allowedInPrivateBrowsing)
            assertTrue(extension.name.orEmpty().contains("uBlock", ignoreCase = true))
            Log.i(TEST_TAG, "Installed Mozilla-signed extension id=${extension.id}")
        } finally {
            val idToUninstall = installedId.get()
            val activeRuntime = runtime
            if (idToUninstall != null && activeRuntime != null) {
                val cleaned = CountDownLatch(1)
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
                        runCatching { activeRuntime.extensions.uninstall(idToUninstall) }
                        cleaned.countDown()
                    }
                }
                cleaned.await(15, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun installedBuiltInFixtureIsListedAndRunsAcrossRealisticNavigation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FixtureServer().use { server ->
            val installed = CountDownLatch(1)
            lateinit var runtime: GeckoViewRuntimeHandle
            var regularSession: GeckoBrowserSession? = null
            var regularView: View? = null
            try {
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    runtime = GeckoRuntimeOwner.getOrCreate(context) as GeckoViewRuntimeHandle
                    runtime.ensureBuiltInExtensionFixture()
                        .withHandler(Handler(Looper.getMainLooper()))
                        .accept(
                            { extension ->
                                if (extension?.id == FIXTURE_ID) installed.countDown()
                            },
                            { error -> throw AssertionError("Firefox extension fixture failed", error) },
                        )
                }
                assertTrue("Firefox extension fixture was not installed", installed.await(20, TimeUnit.SECONDS))

                val listed = CountDownLatch(1)
                val registered = AtomicReference<GeckoExtension>()
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
                        registered.set(
                            runtime.extensions.listInstalled().single { extension ->
                                extension.id == FIXTURE_ID
                            },
                        )
                        listed.countDown()
                    }
                }
                assertTrue("Firefox extension fixture was not listed", listed.await(20, TimeUnit.SECONDS))
                assertTrue(registered.get().enabled)
                assertTrue(registered.get().isBuiltIn)

                val googleMarked = CountDownLatch(1)
                val redditMarked = CountDownLatch(1)
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    val session = runtime.createSession("firefox-extension-regular", isPrivate = false)
                    regularSession = session
                    regularView = session.createView(context)
                    session.setStateListener { state ->
                        when (state.title) {
                            "$MARKER_PREFIX$GOOGLE_HOST" -> googleMarked.countDown()
                            "$MARKER_PREFIX$REDDIT_HOST" -> redditMarked.countDown()
                        }
                    }
                    assertTrue(session.loadUrl(server.url(GOOGLE_HOST)))
                }

                assertTrue("Fixture did not run on Google-like page", googleMarked.await(20, TimeUnit.SECONDS))
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    assertTrue(checkNotNull(regularSession).loadUrl(server.url(REDDIT_HOST)))
                }
                assertTrue("Fixture did not run after Reddit-like navigation", redditMarked.await(20, TimeUnit.SECONDS))
            } finally {
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    regularView?.let { view -> regularSession?.releaseView(view) }
                    regularSession?.close()
                }
            }
        }
    }

    private class FixtureServer : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val thread = Thread({ serve() }, "gecko-extension-fixture").apply {
            isDaemon = true
            start()
        }

        fun url(host: String): String = "http://$host:${socket.localPort}/feed"

        // Each connection gets its own thread: Gecko may open one ahead of a navigation and send
        // nothing on it, and a server waiting on that one never answers the next page.
        private fun serve() {
            while (!socket.isClosed) {
                val connection = try {
                    socket.accept()
                } catch (error: SocketException) {
                    if (socket.isClosed) return else continue
                }
                Thread({ respond(connection) }, "gecko-extension-fixture-connection").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        private fun respond(connection: Socket) {
            runCatching {
                connection.use {
                    connection.soTimeout = READ_TIMEOUT_MILLIS
                    val reader = connection.getInputStream().bufferedReader()
                    if (reader.readLine().isNullOrEmpty()) return@use
                    while (!reader.readLine().isNullOrEmpty()) {
                        // Consume request headers.
                    }
                    val body = "<html><head><title>$ORIGINAL_TITLE</title></head><body>feed</body></html>"
                        .toByteArray()
                    connection.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\n".toByteArray())
                        write("Content-Type: text/html; charset=utf-8\r\n".toByteArray())
                        write("Content-Length: ${body.size}\r\n".toByteArray())
                        write("Connection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }

        override fun close() {
            socket.close()
            thread.join(2_000)
        }
    }

    private companion object {
        const val FIXTURE_ID = "candy-firefox-fixture@sk2andy.dev"
        const val READ_TIMEOUT_MILLIS = 30_000
        const val SIGNED_EXTENSION_URI =
            "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
        const val GOOGLE_HOST = "google.candy.localhost"
        const val REDDIT_HOST = "reddit.candy.localhost"
        const val MARKER_PREFIX = "Candy Firefox Extension: "
        const val ORIGINAL_TITLE = "Original"
        const val TEST_TAG = "CandyExtensionE2E"
    }
}
