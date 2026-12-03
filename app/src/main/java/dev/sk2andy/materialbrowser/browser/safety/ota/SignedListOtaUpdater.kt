package dev.sk2andy.materialbrowser.browser.safety.ota

import dev.sk2andy.materialbrowser.blocking.CandyRuleValidator
import dev.sk2andy.materialbrowser.blocking.SsrfBlockedException
import dev.sk2andy.materialbrowser.blocking.SsrfSafeOkHttp
import java.io.ByteArrayOutputStream
import java.io.IOException
import okhttp3.Call
import okhttp3.Request

internal sealed interface OtaUpdateOutcome {
    data class Updated(val listId: String, val version: Long) : OtaUpdateOutcome
    data class UpToDate(val listId: String, val version: Long) : OtaUpdateOutcome
    data class SkippedNoTrustedKeys(val listId: String) : OtaUpdateOutcome
    data class VerificationFailed(val listId: String, val reason: String) : OtaUpdateOutcome
    data class NetworkError(val listId: String, val reason: String) : OtaUpdateOutcome
    data class InvalidResponse(val listId: String, val reason: String) : OtaUpdateOutcome
}

internal class SignedListOtaUpdater(
    private val store: SignedListOtaStore,
    private val callFactory: Call.Factory = SsrfSafeOkHttp.newClient(
        connectTimeoutMs = CONNECT_TIMEOUT_MS,
        readTimeoutMs = READ_TIMEOUT_MS,
    ),
    private val onListUpdated: (String) -> Unit = {},
) {
    fun updateAll(
        feeds: List<SignedListOtaFeedSpec> = SignedListOtaConfig.defaultFeeds(),
    ): List<OtaUpdateOutcome> = feeds.map(::updateFeed)

    fun updateFeed(spec: SignedListOtaFeedSpec): OtaUpdateOutcome {
        if (spec.publicKeys.isEmpty()) {
            return OtaUpdateOutcome.SkippedNoTrustedKeys(spec.listId)
        }
        if (!CandyRuleValidator.isSafeHttpsUrl(spec.manifestUrl)) {
            return OtaUpdateOutcome.InvalidResponse(spec.listId, "unsafe-manifest-url")
        }

        val manifestBytes = when (val fetched = fetchBounded(spec.listId, spec.manifestUrl, SignedListOtaConfig.MAX_MANIFEST_BYTES)) {
            is FetchResult.Ok -> fetched.bytes
            is FetchResult.Failed -> return fetched.outcome
        }
        val manifest = SignedListOtaManifest.parseJson(manifestBytes.toString(Charsets.UTF_8))
            ?: return OtaUpdateOutcome.InvalidResponse(spec.listId, "invalid-manifest")
        if (manifest.listId != spec.listId) {
            return OtaUpdateOutcome.VerificationFailed(spec.listId, "list-id-mismatch")
        }

        val currentVersion = store.currentVersion(spec.listId, spec.publicKeys, spec.minVersion) ?: 0L
        if (manifest.version <= currentVersion) {
            return OtaUpdateOutcome.UpToDate(spec.listId, currentVersion)
        }
        if (manifest.version < spec.minVersion) {
            return OtaUpdateOutcome.VerificationFailed(spec.listId, "rollback-below-bundled")
        }

        val signature = manifest.decodedSignature()
        val signingMessage = manifest.canonicalSigningMessage()
        if (signature == null ||
            spec.publicKeys.none { key -> Ed25519Verifier.verify(key, signingMessage, signature) }
        ) {
            return OtaUpdateOutcome.VerificationFailed(spec.listId, "invalid-signature")
        }

        if (!SignedListOtaConfig.isTrustedPayloadUrl(manifest.payloadUrl)) {
            return OtaUpdateOutcome.InvalidResponse(spec.listId, "unsafe-payload-url")
        }

        val payloadBytes = when (val fetched = fetchBounded(spec.listId, manifest.payloadUrl, SignedListOtaConfig.MAX_PAYLOAD_BYTES)) {
            is FetchResult.Ok -> fetched.bytes
            is FetchResult.Failed -> return fetched.outcome
        }

        return when (
            val installed = store.installVerified(
                listId = spec.listId,
                manifest = manifest,
                payload = payloadBytes,
                publicKeys = spec.publicKeys,
                minVersion = spec.minVersion,
                payloadValidator = spec.payloadValidator,
            )
        ) {
            OtaInstallResult.Installed -> {
                onListUpdated(spec.listId)
                OtaUpdateOutcome.Updated(spec.listId, manifest.version)
            }
            OtaInstallResult.RollbackOrStale -> {
                OtaUpdateOutcome.UpToDate(
                    spec.listId,
                    store.currentVersion(spec.listId, spec.publicKeys, spec.minVersion) ?: spec.minVersion,
                )
            }
            OtaInstallResult.NoTrustedKeys -> OtaUpdateOutcome.SkippedNoTrustedKeys(spec.listId)
            OtaInstallResult.IoError -> OtaUpdateOutcome.NetworkError(spec.listId, "store-io")
            else -> OtaUpdateOutcome.VerificationFailed(spec.listId, installed.name)
        }
    }

    private sealed interface FetchResult {
        data class Ok(val bytes: ByteArray) : FetchResult
        data class Failed(val outcome: OtaUpdateOutcome) : FetchResult
    }

    private fun fetchBounded(listId: String, url: String, maxBytes: Int): FetchResult {
        val request = runCatching {
            Request.Builder()
                .url(url)
                .header("User-Agent", "Vola-ListOTA/1")
                .build()
        }.getOrElse {
            return FetchResult.Failed(OtaUpdateOutcome.InvalidResponse(listId, "invalid-url"))
        }
        return try {
            callFactory.newCall(request).execute().use { response ->
                val code = response.code
                if (code !in 200..299) {
                    return FetchResult.Failed(OtaUpdateOutcome.InvalidResponse(listId, "http-$code"))
                }
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > maxBytes) {
                    return FetchResult.Failed(OtaUpdateOutcome.InvalidResponse(listId, "size-limit"))
                }
                val bytes = body.byteStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1_024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            return FetchResult.Failed(OtaUpdateOutcome.InvalidResponse(listId, "size-limit"))
                        }
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray()
                }
                FetchResult.Ok(bytes)
            }
        } catch (error: IOException) {
            val blocked = generateSequence<Throwable>(error) { it.cause }.any { it is SsrfBlockedException }
            FetchResult.Failed(
                if (blocked) {
                    OtaUpdateOutcome.VerificationFailed(listId, "blocked-address")
                } else {
                    OtaUpdateOutcome.NetworkError(listId, "network")
                },
            )
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val READ_TIMEOUT_MS = 15_000L
    }
}
