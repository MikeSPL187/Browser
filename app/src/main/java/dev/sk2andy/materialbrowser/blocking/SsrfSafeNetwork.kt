package dev.sk2andy.materialbrowser.blocking

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient

internal class SsrfBlockedException(message: String) : UnknownHostException(message)

/**
 * Validates resolved IP addresses to prevent SSRF and DNS rebinding attacks against loopback,
 * private (RFC 1918), CGNAT, link-local, multicast, ULA, and IPv4-embedded IPv6 addresses.
 */
internal object SsrfAddressValidator {
    fun isPublicRoutable(address: InetAddress): Boolean {
        if (
            address.isLoopbackAddress ||
            address.isAnyLocalAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        return when (address) {
            is Inet4Address -> isPublicIpv4Bytes(address.address)
            is Inet6Address -> isPublicIpv6Bytes(address.address)
            else -> false
        }
    }

    private fun isPublicIpv4Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        return when {
            b0 == 0 -> false // 0.0.0.0/8 ("this network")
            b0 == 10 -> false // 10.0.0.0/8 (RFC 1918)
            b0 == 100 && (b1 and 0xC0) == 64 -> false // 100.64.0.0/10 (CGNAT)
            b0 == 127 -> false // 127.0.0.0/8 (loopback)
            b0 == 169 && b1 == 254 -> false // 169.254.0.0/16 (link-local / cloud metadata)
            b0 == 172 && b1 in 16..31 -> false // 172.16.0.0/12 (RFC 1918)
            b0 == 192 && b1 == 0 && b2 == 0 -> false // 192.0.0.0/24 (IETF protocol assignments)
            b0 == 192 && b1 == 168 -> false // 192.168.0.0/16 (RFC 1918)
            b0 == 198 && (b1 and 0xFE) == 18 -> false // 198.18.0.0/15 (benchmarking)
            (b0 and 0xF0) == 224 -> false // 224.0.0.0/4 (multicast)
            (b0 and 0xF0) == 240 -> false // 240.0.0.0/4 (reserved / broadcast)
            else -> true
        }
    }

    private fun isPublicIpv6Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        val allZeroPrefix12 = (0..11).all { bytes[it] == 0.toByte() }
        val allZeroPrefix10 = (0..9).all { bytes[it] == 0.toByte() }
        val allZeroPrefix8 = (0..7).all { bytes[it] == 0.toByte() }

        // ::/128 (unspecified) and ::1/128 (loopback)
        if (allZeroPrefix12 && bytes[12] == 0.toByte() && bytes[13] == 0.toByte() && bytes[14] == 0.toByte()) {
            val last = bytes[15].toInt() and 0xFF
            if (last == 0 || last == 1) return false
        }
        // 0100::/64 (Discard-Only, RFC 6666)
        if (b0 == 0x01 && b1 == 0x00 && (2..7).all { bytes[it] == 0.toByte() }) return false
        // 2001:0000::/32 (Teredo, RFC 4380)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return false
        // 2001:0002::/48 (Benchmarking, RFC 5180)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02 &&
            bytes[4] == 0.toByte() && bytes[5] == 0.toByte()
        ) {
            return false
        }
        // 2001:0db8::/32 (Documentation, RFC 3849)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false
        // fc00::/7 (Unique Local Address)
        if ((b0 and 0xFE) == 0xFC) return false
        // fe80::/10 (link-local)
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
        // fec0::/10 (deprecated site-local)
        if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return false
        // ff00::/8 (multicast)
        if (b0 == 0xFF) return false

        // IPv4-mapped (::ffff:0:0/96)
        if (allZeroPrefix10 && bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // IPv4-compatible (::/96)
        if (allZeroPrefix12) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // IPv4-translated (::ffff:0:0:0/96)
        if (allZeroPrefix8 &&
            bytes[8] == 0xFF.toByte() && bytes[9] == 0xFF.toByte() &&
            bytes[10] == 0.toByte() && bytes[11] == 0.toByte()
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // NAT64 well-known (64:ff9b::/96)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B &&
            (4..11).all { bytes[it] == 0.toByte() }
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // NAT64 local-use (64:ff9b:1::/48)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B &&
            bytes[4] == 0x00.toByte() && bytes[5] == 0x01.toByte()
        ) {
            return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        // 6to4 (2002::/16) embeds IPv4 in bytes 2..5
        if (b0 == 0x20 && b1 == 0x02) {
            return isPublicIpv4Bytes(bytes.copyOfRange(2, 6))
        }
        return true
    }
}

/**
 * Resolves [hostname] once per OkHttp call and rejects the connection if ANY returned IP address is
 * non-public, preventing SSRF and TOCTOU DNS rebinding.
 */
internal class SsrfSafeDns(
    private val delegate: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate(hostname)
        if (addresses.isEmpty()) throw UnknownHostException("No addresses for $hostname")
        if (addresses.any { !SsrfAddressValidator.isPublicRoutable(it) }) {
            throw SsrfBlockedException("Blocked non-public address for $hostname")
        }
        return addresses
    }
}

internal object SsrfSafeOkHttp {
    internal const val DEFAULT_CALL_TIMEOUT_MS = 30_000L

    fun newClient(
        connectTimeoutMs: Long = CandySubscriptionRules.CONNECT_TIMEOUT_MS.toLong(),
        readTimeoutMs: Long = CandySubscriptionRules.READ_TIMEOUT_MS.toLong(),
        callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
        dns: Dns = SsrfSafeDns(),
    ): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(dns)
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}
