package dev.sk2andy.materialbrowser.browser.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferCrypto
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferFailure
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferHandle
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferOfferState
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPairing
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPairingRules
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayload
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayloadCodec
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPort
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferProtocol
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferReceiveResult
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * [LocalTransferPort] on plain sockets in the phone's Wi-Fi (V26). An offer binds an ephemeral
 * port on the Wi-Fi address only, answers one proven request and closes — after sending, after
 * two minutes, after too many wrong requests or on [LocalTransferHandle.cancel]. Nothing runs
 * when no offer is open. Callbacks are posted to the main thread.
 */
internal class AndroidLocalTransferPort(
    private val localAddress: () -> Inet4Address?,
    private val crypto: LocalTransferCrypto = AndroidLocalTransferCrypto,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1_000 },
    private val postToMain: (() -> Unit) -> Unit = mainThreadPoster(),
    /** The socket address behind a code's host; tests map the private address to loopback. */
    private val socketAddress: (String) -> InetAddress = InetAddress::getByName,
    /**
     * A socket for the receiving side, bound to the Wi-Fi so a VPN cannot carry the request
     * elsewhere; null when there is no Wi-Fi network to bind it to. Called off the main thread, and
     * it may throw [IOException] when the network goes away while the socket is bound.
     */
    private val clientSocket: () -> Socket? = ::Socket,
    /** How long one connection may take to send its request, in all; tests shorten it. */
    private val requestBudgetMillis: Int = REQUEST_BUDGET_MILLIS,
    /** How long one connection may take to write/read its response, in all; tests shorten it. */
    private val responseBudgetMillis: Int = RESPONSE_BUDGET_MILLIS,
    /** Writes the HTTP response body; tests inject a stalling writer to exercise budget timeout. */
    private val writeHttpResponse: (OutputStream, Int, String) -> Unit = LocalTransferHttp::writeResponse,
) : LocalTransferPort {
    private val scope = CoroutineScope(
        SupervisorJob() + BrowserDispatchers.io + BrowserDispatchers.exceptionHandler("AndroidLocalTransferPort"),
    )

    override fun offer(payload: LocalTransferPayload, onState: (LocalTransferOfferState) -> Unit): LocalTransferHandle {
        val cancelled = AtomicBoolean(false)
        val serverRef = AtomicReference<ServerSocket?>(null)
        val clientRef = AtomicReference<Socket?>(null)
        val deliver = { state: LocalTransferOfferState -> postToMain { if (!cancelled.get()) onState(state) } }
        val job = scope.launch {
            val address = localAddress()?.hostAddress?.takeIf(LocalTransferPairingRules::isLocalHost)
            if (address == null) {
                deliver(LocalTransferOfferState.Failed(LocalTransferFailure.Unavailable))
                return@launch
            }
            if (LocalTransferPayloadCodec.encode(payload).encodeToByteArray().size > LocalTransferPayloadCodec.MAX_PAYLOAD_BYTES) {
                deliver(LocalTransferOfferState.Failed(LocalTransferFailure.TooLarge))
                return@launch
            }
            val server = try {
                ServerSocket().apply { bind(InetSocketAddress(socketAddress(address), 0), BACKLOG) }
            } catch (_: IOException) {
                deliver(LocalTransferOfferState.Failed(LocalTransferFailure.Unavailable))
                return@launch
            }
            serverRef.set(server)
            if (cancelled.get()) {
                runCatching { server.close() }
                return@launch
            }
            val expires = nowEpochSeconds() + LocalTransferPairingRules.LIFETIME_SECONDS
            val pairing = LocalTransferPairing(
                host = address,
                port = server.localPort,
                sessionId = crypto.randomBytes(LocalTransferPairingRules.SESSION_ID_BYTES),
                key = crypto.randomBytes(LocalTransferPairingRules.KEY_BYTES),
                expiresAtEpochSeconds = expires,
            )
            deliver(LocalTransferOfferState.Waiting(LocalTransferPairingRules.format(pairing), expires))
            val offer = LocalTransferOffer(pairing, payload, crypto)
            runCatching { serve(server, offer, expires, cancelled, clientRef, deliver) }
                .onFailure { deliver(LocalTransferOfferState.Failed(LocalTransferFailure.Unavailable)) }
        }
        return LocalTransferHandle {
            cancelled.set(true)
            job.cancel()
            runCatching { clientRef.getAndSet(null)?.close() }
            runCatching { serverRef.getAndSet(null)?.close() }
        }
    }

    override fun receive(code: String, onResult: (LocalTransferReceiveResult) -> Unit): LocalTransferHandle {
        val now = nowEpochSeconds()
        val pairing = LocalTransferPairingRules.parse(code, now)
        if (pairing == null) {
            val reason = if (isExpired(code, now)) LocalTransferFailure.Expired else LocalTransferFailure.InvalidCode
            postToMain { onResult(LocalTransferReceiveResult.Failed(reason)) }
            return LocalTransferHandle.Done
        }
        val cancelled = AtomicBoolean(false)
        val socketInUse = AtomicReference<Socket?>(null)
        val job = scope.launch {
            val result = runCatching {
                val socket = try {
                    clientSocket()
                } catch (_: IOException) {
                    null
                } ?: return@runCatching LocalTransferReceiveResult.Failed(LocalTransferFailure.Unavailable)
                socketInUse.set(socket)
                // Cancelled while the socket was being made: nobody closed it yet.
                if (cancelled.get()) runCatching { socket.close() }
                fetch(socket, pairing)
            }.getOrElse { LocalTransferReceiveResult.Failed(LocalTransferFailure.Corrupt) }
            postToMain { if (!cancelled.get()) onResult(result) }
        }
        return LocalTransferHandle {
            cancelled.set(true)
            job.cancel()
            runCatching { socketInUse.get()?.close() }
        }
    }

    private fun serve(
        server: ServerSocket,
        offer: LocalTransferOffer,
        expires: Long,
        cancelled: AtomicBoolean,
        clientRef: AtomicReference<Socket?>,
        deliver: (LocalTransferOfferState) -> Unit,
    ) {
        server.use {
            server.soTimeout = ACCEPT_POLL_MILLIS
            while (!cancelled.get()) {
                if (nowEpochSeconds() > expires) return deliver(LocalTransferOfferState.Failed(LocalTransferFailure.Expired))
                val connection = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    return
                }
                clientRef.set(connection)
                if (cancelled.get()) {
                    clientRef.compareAndSet(connection, null)
                    runCatching { connection.close() }
                    return
                }
                val reply = try {
                    connection.use { client ->
                        runCatching {
                            client.soTimeout = IO_TIMEOUT_MILLIS
                            val request = LocalTransferHttp.readRequest(
                                DeadlineSocketInput(client, requestBudgetMillis),
                                LocalTransferProtocol.MAX_REQUEST_CHARS,
                            )
                            offer.answer(request).also { response ->
                                writeResponseWithBudget(client, response.status, response.body, cancelled)
                            }
                        }.getOrNull()
                    }
                } finally {
                    clientRef.compareAndSet(connection, null)
                } ?: when (offer.outcome) {
                    LocalTransferOffer.Outcome.Open -> continue
                    // The payload was sealed but the answer could not be written: the offer is spent.
                    LocalTransferOffer.Outcome.Sent -> return deliver(LocalTransferOfferState.Failed(LocalTransferFailure.Unreachable))
                    LocalTransferOffer.Outcome.TooManyAttempts ->
                        return deliver(LocalTransferOfferState.Failed(LocalTransferFailure.TooManyAttempts))
                }
                when (reply.outcome) {
                    LocalTransferOffer.Outcome.Open -> Unit
                    LocalTransferOffer.Outcome.Sent -> return deliver(LocalTransferOfferState.Sent)
                    LocalTransferOffer.Outcome.TooManyAttempts ->
                        return deliver(LocalTransferOfferState.Failed(LocalTransferFailure.TooManyAttempts))
                }
            }
        }
    }

    private fun writeResponseWithBudget(
        client: Socket,
        status: Int,
        body: String,
        cancelled: AtomicBoolean,
    ) {
        val writingDone = AtomicBoolean(false)
        val watchdog = scope.launch(Dispatchers.Default) {
            delay(responseBudgetMillis.toLong())
            if (writingDone.compareAndSet(false, true)) {
                runCatching { client.close() }
            }
        }
        try {
            writeHttpResponse(client.getOutputStream(), status, body)
        } finally {
            writingDone.set(true)
            watchdog.cancel()
        }
        if (cancelled.get() || client.isClosed) {
            throw IOException("Transfer response closed")
        }
    }

    private fun fetch(socket: Socket, pairing: LocalTransferPairing): LocalTransferReceiveResult {
        val request = LocalTransferProtocol.request(pairing, crypto)
        val response = try {
            socket.use {
                socket.connect(InetSocketAddress(socketAddress(pairing.host), pairing.port), IO_TIMEOUT_MILLIS)
                socket.soTimeout = IO_TIMEOUT_MILLIS
                LocalTransferHttp.writeRequest(socket.getOutputStream(), pairing.host, pairing.port, LocalTransferProtocol.path(pairing), request.body)
                LocalTransferHttp.readResponse(DeadlineSocketInput(socket, responseBudgetMillis), LocalTransferProtocol.MAX_RESPONSE_CHARS)
            }
        } catch (_: IOException) {
            return LocalTransferReceiveResult.Failed(LocalTransferFailure.Unreachable)
        } ?: return LocalTransferReceiveResult.Failed(LocalTransferFailure.Corrupt)
        return when (response.status) {
            200 -> LocalTransferProtocol.open(pairing, request.nonce, response.body, crypto)
                ?.let { payload -> LocalTransferReceiveResult.Received(payload) }
                ?: LocalTransferReceiveResult.Failed(LocalTransferFailure.Corrupt)
            410 -> LocalTransferReceiveResult.Failed(LocalTransferFailure.Expired)
            429 -> LocalTransferReceiveResult.Failed(LocalTransferFailure.TooManyAttempts)
            else -> LocalTransferReceiveResult.Failed(LocalTransferFailure.Corrupt)
        }
    }

    companion object {
        private const val BACKLOG = 4
        private const val ACCEPT_POLL_MILLIS = 500
        private const val IO_TIMEOUT_MILLIS = 5_000

        /** All the time a stranger's connection gets to send its request: a request is a few hundred bytes. */
        private const val REQUEST_BUDGET_MILLIS = 5_000

        /** All the time a sender gets to answer, whatever it trickles: the payload is at most 16 MB on the Wi-Fi. */
        private const val RESPONSE_BUDGET_MILLIS = 30_000

        /** Whether [code] is a well-formed offer whose time has run out, to tell that apart from a bad code. */
        internal fun isExpired(code: String, nowEpochSeconds: Long): Boolean {
            val expires = code.substringAfter("&e=", missingDelimiterValue = "").substringBefore('&').toLongOrNull() ?: return false
            return LocalTransferPairingRules.parse(code, expires) != null && !LocalTransferPairingRules.isOpen(expires, nowEpochSeconds)
        }

        fun create(context: Context): LocalTransferPort {
            val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
                ?: return LocalTransferPort.Unavailable
            return AndroidLocalTransferPort(
                localAddress = { wifiAddress(connectivity) },
                clientSocket = {
                    // Without a Wi-Fi network the request would leave through the default route, a VPN
                    // among them, to an address that only a code decided: so there is no socket then.
                    wifiNetwork(connectivity)?.let { network -> Socket().also { socket -> network.bindSocket(socket) } }
                },
            )
        }

        /**
         * Physical Wi-Fi or Ethernet network that is not a VPN and carries a private IPv4 address.
         * Falls back to scanning [ConnectivityManager.getAllNetworks] when [ConnectivityManager.getActiveNetwork]
         * is a VPN layered over Wi-Fi (Android 12+).
         */
        @Suppress("DEPRECATION")
        private fun wifiNetwork(connectivity: ConnectivityManager): Network? {
            fun candidate(network: Network): LocalNetworkCandidate<Network>? {
                val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
                return LocalNetworkCandidate(
                    network = network,
                    hasWifiOrEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                    hasVpnTransport = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    hasNotVpnCapability = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                    hasLocalIpv4 = localIpv4(connectivity, network) != null,
                )
            }
            val active = connectivity.activeNetwork?.let(::candidate)
            val all = connectivity.allNetworks.mapNotNull(::candidate)
            return LocalTransferNetworkRules.selectPhysicalLocalNetwork(active, all)
        }

        /** The phone's private IPv4 address on Wi-Fi or Ethernet; null on mobile data or without a network. */
        private fun wifiAddress(connectivity: ConnectivityManager): Inet4Address? {
            val network = wifiNetwork(connectivity) ?: return null
            return localIpv4(connectivity, network)
        }

        private fun localIpv4(connectivity: ConnectivityManager, network: Network): Inet4Address? =
            connectivity.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull { address -> address.hostAddress?.let(LocalTransferPairingRules::isLocalHost) == true }
    }
}

internal data class LocalNetworkCandidate<T>(
    val network: T,
    val hasWifiOrEthernet: Boolean,
    val hasVpnTransport: Boolean,
    val hasNotVpnCapability: Boolean,
    val hasLocalIpv4: Boolean,
)

internal object LocalTransferNetworkRules {
    fun <T> selectPhysicalLocalNetwork(
        active: LocalNetworkCandidate<T>?,
        all: List<LocalNetworkCandidate<T>>,
    ): T? {
        fun LocalNetworkCandidate<T>.isPhysicalLocal(): Boolean =
            hasWifiOrEthernet && !hasVpnTransport && hasNotVpnCapability && hasLocalIpv4
        if (active != null && active.isPhysicalLocal()) return active.network
        return all.firstOrNull(LocalNetworkCandidate<T>::isPhysicalLocal)?.network
    }
}

private fun mainThreadPoster(): (() -> Unit) -> Unit {
    val handler = Handler(Looper.getMainLooper())
    return { task -> handler.post { task() } }
}
