package dev.sk2andy.materialbrowser.browser.safety.ota

import dev.sk2andy.materialbrowser.VolaProject
import dev.sk2andy.materialbrowser.blocking.CandyRuleValidator
import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import dev.sk2andy.materialbrowser.browser.safety.ThreatHostList
import java.net.URI
import java.util.Base64
import java.util.Locale
import org.json.JSONObject

internal data class SignedListOtaManifest(
    val schemaVersion: Int,
    val listId: String,
    val version: Long,
    val sha256: String,
    val sizeBytes: Long,
    val payloadUrl: String,
    val signatureBase64: String,
) {
    fun canonicalSigningMessage(): ByteArray =
        "vola-ota-v1\n$listId\n$version\n$sha256\n$sizeBytes\n$payloadUrl".toByteArray(Charsets.UTF_8)

    fun decodedSignature(): ByteArray? = runCatching {
        Base64.getDecoder().decode(signatureBase64)
    }.getOrNull()?.takeIf { it.size == Ed25519Verifier.SIGNATURE_BYTES }

    fun toJsonString(): String = JSONObject()
        .put("schemaVersion", schemaVersion)
        .put("listId", listId)
        .put("version", version)
        .put("sha256", sha256)
        .put("sizeBytes", sizeBytes)
        .put("payloadUrl", payloadUrl)
        .put("signatureBase64", signatureBase64)
        .toString()

    companion object {
        private val LIST_ID_REGEX = Regex("^[a-z0-9_]{1,48}$")
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun isValidListId(listId: String): Boolean = LIST_ID_REGEX.matches(listId)

        fun parseJson(text: String): SignedListOtaManifest? {
            if (text.length > SignedListOtaConfig.MAX_MANIFEST_BYTES) return null
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val schemaVersionLong = json.strictLong("schemaVersion") ?: return null
            if (schemaVersionLong != 1L) return null
            val schemaVersion = 1
            val listId = json.strictString("listId")?.takeIf(::isValidListId) ?: return null
            val version = json.strictLong("version")?.takeIf { it > 0L } ?: return null
            val sha256 = json.strictString("sha256")?.takeIf(SHA256_REGEX::matches) ?: return null
            val sizeBytes = json.strictLong("sizeBytes")
                ?.takeIf { it in 1L..SignedListOtaConfig.MAX_PAYLOAD_BYTES.toLong() }
                ?: return null
            val payloadUrl = json.strictString("payloadUrl")
                ?.takeIf(SignedListOtaConfig::isTrustedPayloadUrl)
                ?: return null
            val signatureBase64 = json.strictString("signatureBase64") ?: return null
            val manifest = SignedListOtaManifest(
                schemaVersion = schemaVersion,
                listId = listId,
                version = version,
                sha256 = sha256,
                sizeBytes = sizeBytes,
                payloadUrl = payloadUrl,
                signatureBase64 = signatureBase64,
            )
            if (manifest.decodedSignature() == null) return null
            return manifest
        }

        private fun JSONObject.strictLong(key: String): Long? {
            val value = opt(key) ?: return null
            return when (value) {
                is Int -> value.toLong()
                is Long -> value
                else -> null
            }
        }

        private fun JSONObject.strictString(key: String): String? =
            (opt(key) as? String)?.takeIf(String::isNotEmpty)
    }
}

internal data class SignedListOtaFeedSpec(
    val listId: String,
    val manifestUrl: String,
    val minVersion: Long,
    val publicKeys: List<ByteArray>,
    val payloadValidator: (ByteArray) -> Boolean,
)

internal object SignedListOtaConfig {
    const val MAX_MANIFEST_BYTES = 16_384
    const val MAX_PAYLOAD_BYTES = 8 * 1024 * 1024
    const val THREAT_HOSTS_MANIFEST_URL =
        "${VolaProject.RAW_CONTENT_URL}/main/ota/lists/threat_hosts.manifest.json"
    private val ALLOWED_PAYLOAD_HOSTS = setOf(
        "raw.githubusercontent.com",
        "github.com",
        "objects.githubusercontent.com",
    )

    fun isTrustedPayloadUrl(url: String): Boolean {
        if (url.any { it.isWhitespace() || it.isISOControl() }) return false
        if (!CandyRuleValidator.isSafeHttpsUrl(url)) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.port != -1 && uri.port != 443) return false
        if (uri.rawPath.isNullOrBlank()) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host in ALLOWED_PAYLOAD_HOSTS
    }

    /**
     * Pinned release Ed25519 public keys (32 bytes each). Empty until a release OTA signing key
     * is provisioned so updater/worker stay cleanly no-op without trusting unpinned payloads.
     */
    fun defaultPublicKeys(): List<ByteArray> = emptyList()

    fun defaultFeeds(): List<SignedListOtaFeedSpec> = listOf(
        SignedListOtaFeedSpec(
            listId = ThreatHostList.LIST_ID,
            manifestUrl = THREAT_HOSTS_MANIFEST_URL,
            minVersion = ThreatHostList.BUNDLED_VERSION,
            publicKeys = defaultPublicKeys(),
            payloadValidator = { bytes -> runCatching { SortedHostIndex.from(bytes) }.isSuccess },
        ),
    )
}
