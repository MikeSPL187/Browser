package dev.sk2andy.materialbrowser.data.sync.webdav

import android.content.Context
import android.util.AtomicFile
import dev.sk2andy.materialbrowser.data.sync.AndroidSyncSecretProtector
import dev.sk2andy.materialbrowser.data.writeSafely
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavStoreReadResult
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavStoredAccount
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncMemory
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncStateCodec
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncStore
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavWatermark
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.GeneralSecurityException
import org.json.JSONException

/**
 * The WebDAV sync's files:
 * - `vola_webdav_account_v1` — app password and the vault key.
 * - `vola_webdav_watermark_v1` — isolated rollback-protection state (`sequence`, `ownEtag`,
 *   `remembered`, and per-peer `peerSequences`), kept separate from the evictable device cache.
 * - `vola_webdav_memory_v1` — evictable cache of the other devices' records (bounded to 32).
 *
 * All files are AES-GCM under a key in the Android KeyStore and live in `noBackupFilesDir`.
 */
internal class AndroidWebDavSyncStore(
    context: Context,
    private val protector: AndroidSyncSecretProtector = AndroidSyncSecretProtector(KEY_ALIAS),
) : WebDavSyncStore {
    private val context = context.applicationContext

    /** Resolved on first use, on the sync's thread: `noBackupFilesDir` touches the disk. */
    private val accountFile by lazy { AtomicFile(File(this.context.noBackupFilesDir, "vola_webdav_account_v1")) }
    private val watermarkFile by lazy { AtomicFile(File(this.context.noBackupFilesDir, "vola_webdav_watermark_v1")) }
    private val memoryFile by lazy { AtomicFile(File(this.context.noBackupFilesDir, "vola_webdav_memory_v1")) }

    @Synchronized
    override fun loadAccount(): WebDavStoredAccount? =
        (loadAccountResult() as? WebDavStoreReadResult.Found)?.value

    @Synchronized
    override fun loadAccountResult(): WebDavStoreReadResult<WebDavStoredAccount> =
        readDecoded(accountFile, ACCOUNT_AAD, MAX_ACCOUNT_BYTES, WebDavSyncStateCodec::decodeAccount)

    @Synchronized
    override fun saveAccount(stored: WebDavStoredAccount): Boolean =
        write(accountFile, ACCOUNT_AAD, WebDavSyncStateCodec.encodeAccount(stored), MAX_ACCOUNT_BYTES)

    @Synchronized
    override fun loadMemory(): WebDavSyncMemory? =
        (loadMemoryResult() as? WebDavStoreReadResult.Found)?.value

    @Synchronized
    override fun loadMemoryResult(): WebDavStoreReadResult<WebDavSyncMemory> {
        val watermarkResult = readDecoded(
            watermarkFile,
            WATERMARK_AAD,
            MAX_WATERMARK_BYTES,
            WebDavSyncStateCodec::decodeWatermark,
        )
        val cacheResult = readDecoded(
            memoryFile,
            MEMORY_AAD,
            MAX_MEMORY_BYTES,
            WebDavSyncStateCodec::decodeMemory,
        )
        return when (watermarkResult) {
            is WebDavStoreReadResult.Found -> {
                val watermark = watermarkResult.value
                val cachedDevices = (cacheResult as? WebDavStoreReadResult.Found)?.value?.devices.orEmpty()
                WebDavStoreReadResult.Found(
                    WebDavSyncMemory(
                        remembered = watermark.remembered,
                        sequence = watermark.sequence,
                        ownEtag = watermark.ownEtag,
                        devices = cachedDevices,
                        peerSequences = watermark.peerSequences,
                    ),
                )
            }
            WebDavStoreReadResult.Missing -> cacheResult
            WebDavStoreReadResult.KeyStoreError -> WebDavStoreReadResult.KeyStoreError
            WebDavStoreReadResult.Corrupted -> WebDavStoreReadResult.Corrupted
        }
    }

    @Synchronized
    override fun saveMemory(memory: WebDavSyncMemory): Boolean {
        val watermark = WebDavWatermark(
            remembered = memory.remembered,
            sequence = memory.sequence,
            ownEtag = memory.ownEtag,
            peerSequences = memory.peerSequences,
        )
        val watermarkJson = boundWatermark(watermark, MAX_WATERMARK_BYTES)
        val watermarkSaved = write(watermarkFile, WATERMARK_AAD, watermarkJson, MAX_WATERMARK_BYTES)
        val boundedCache = boundMemoryDevices(
            WebDavSyncMemory(
                remembered = null,
                sequence = memory.sequence,
                ownEtag = memory.ownEtag,
                devices = memory.devices,
                peerSequences = emptyMap(),
            ),
            MAX_MEMORY_BYTES,
        )
        val cacheSaved = write(memoryFile, MEMORY_AAD, boundedCache, MAX_MEMORY_BYTES)
        return watermarkSaved && cacheSaved
    }

    private fun boundWatermark(watermark: WebDavWatermark, maximumBytes: Int): String {
        val encoded = WebDavSyncStateCodec.encodeWatermark(watermark)
        if (encoded.toByteArray(Charsets.UTF_8).size <= maximumBytes) return encoded
        // Preserve rollback-protection sequence, ownEtag, and peerSequences if remembered overflows.
        val minimal = watermark.copy(remembered = null)
        return WebDavSyncStateCodec.encodeWatermark(minimal)
    }

    private fun boundMemoryDevices(memory: WebDavSyncMemory, maximumBytes: Int): String {
        val ordered = memory.devices.entries
            .sortedByDescending { it.value.record.updatedAtMillis }
            .take(MAX_CACHED_DEVICES)
        var keep = ordered.size
        while (true) {
            val candidate = if (keep == memory.devices.size && memory.devices.size <= MAX_CACHED_DEVICES) {
                memory
            } else {
                memory.copy(devices = ordered.take(keep).associate { it.key to it.value })
            }
            val json = WebDavSyncStateCodec.encodeMemory(candidate)
            if (json.toByteArray(Charsets.UTF_8).size <= maximumBytes || keep == 0) return json
            keep = (keep / 2).coerceAtMost(keep - 1)
        }
    }

    @Synchronized
    override fun clear() {
        accountFile.delete()
        watermarkFile.delete()
        memoryFile.delete()
    }

    private fun <T> readDecoded(
        file: AtomicFile,
        aad: ByteArray,
        maximum: Int,
        decode: (String) -> T?,
    ): WebDavStoreReadResult<T> {
        if (!file.baseFile.exists() && !File("${file.baseFile.path}.bak").exists()) {
            return WebDavStoreReadResult.Missing
        }
        val encrypted = try {
            file.openRead().use { it.readLimited(maximum * 2) }
        } catch (_: FileNotFoundException) {
            return WebDavStoreReadResult.Missing
        } catch (_: IllegalArgumentException) {
            return WebDavStoreReadResult.Corrupted
        } catch (_: Exception) {
            return WebDavStoreReadResult.Corrupted
        }
        val plaintext = try {
            protector.decrypt(encrypted, aad)
        } catch (_: GeneralSecurityException) {
            return WebDavStoreReadResult.KeyStoreError
        } catch (_: JSONException) {
            return WebDavStoreReadResult.Corrupted
        } catch (_: IllegalArgumentException) {
            return WebDavStoreReadResult.Corrupted
        } catch (_: Exception) {
            return WebDavStoreReadResult.Corrupted
        }
        val json = try {
            plaintext.toString(Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
        val decoded = decode(json) ?: return WebDavStoreReadResult.Corrupted
        return WebDavStoreReadResult.Found(decoded)
    }

    private fun write(file: AtomicFile, aad: ByteArray, json: String, maximum: Int): Boolean = runCatching {
        val plaintext = json.toByteArray(Charsets.UTF_8)
        try {
            require(plaintext.size <= maximum)
            val encrypted = protector.encrypt(plaintext, aad)
            file.writeSafely { it.write(encrypted) }
        } finally {
            plaintext.fill(0)
        }
    }.getOrDefault(false)

    private fun InputStream.readLimited(maximum: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            require(output.size() + read <= maximum)
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private companion object {
        const val KEY_ALIAS = "vola_webdav_local_v1"
        val ACCOUNT_AAD = "vola-webdav/android-account/v1".toByteArray()
        val WATERMARK_AAD = "vola-webdav/android-watermark/v1".toByteArray()
        val MEMORY_AAD = "vola-webdav/android-memory/v1".toByteArray()
        const val MAX_ACCOUNT_BYTES = 16 * 1_024
        const val MAX_WATERMARK_BYTES = 2 * 1024 * 1024

        /** The protector's envelope takes at most 9 MiB of ciphertext. */
        const val MAX_MEMORY_BYTES = 8 * 1_024 * 1_024
        const val MAX_CACHED_DEVICES = 32
    }
}
