package dev.sk2andy.materialbrowser.browser.safety.ota

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal enum class OtaInstallResult {
    Installed,
    RollbackOrStale,
    InvalidSignature,
    HashMismatch,
    SizeMismatch,
    InvalidPayload,
    InvalidManifest,
    NoTrustedKeys,
    IoError,
}

internal class SignedListOtaStore(private val directory: File) {
    private val lock: ReentrantLock = lockFor(directory)

    fun currentVersion(
        listId: String,
        publicKeys: List<ByteArray>,
        minVersion: Long = 1L,
    ): Long? {
        if (publicKeys.isEmpty()) return null
        if (!SignedListOtaManifest.isValidListId(listId)) return null
        return lock.withLock {
            readVerifiedEntryLocked(listId, publicKeys, minVersion)?.first?.version
        }
    }

    fun installVerified(
        listId: String,
        manifest: SignedListOtaManifest,
        payload: ByteArray,
        publicKeys: List<ByteArray>,
        minVersion: Long,
        payloadValidator: (ByteArray) -> Boolean,
    ): OtaInstallResult = lock.withLock {
        if (publicKeys.isEmpty()) return@withLock OtaInstallResult.NoTrustedKeys
        if (!SignedListOtaManifest.isValidListId(listId) ||
            manifest.schemaVersion != 1 ||
            manifest.listId != listId ||
            !SignedListOtaConfig.isTrustedPayloadUrl(manifest.payloadUrl)
        ) {
            return@withLock OtaInstallResult.InvalidManifest
        }
        if (manifest.version < minVersion) {
            return@withLock OtaInstallResult.RollbackOrStale
        }
        val signature = manifest.decodedSignature() ?: return@withLock OtaInstallResult.InvalidSignature
        val signingMessage = manifest.canonicalSigningMessage()
        if (publicKeys.none { key -> Ed25519Verifier.verify(key, signingMessage, signature) }) {
            return@withLock OtaInstallResult.InvalidSignature
        }
        val current = readVerifiedEntryLocked(listId, publicKeys, minVersion)?.first?.version ?: 0L
        if (manifest.version <= current) {
            return@withLock OtaInstallResult.RollbackOrStale
        }
        if (payload.isEmpty() ||
            payload.size > SignedListOtaConfig.MAX_PAYLOAD_BYTES ||
            manifest.sizeBytes != payload.size.toLong()
        ) {
            return@withLock OtaInstallResult.SizeMismatch
        }
        if (sha256Hex(payload) != manifest.sha256) {
            return@withLock OtaInstallResult.HashMismatch
        }
        if (!payloadValidator(payload)) {
            return@withLock OtaInstallResult.InvalidPayload
        }

        if (!directory.exists() && !directory.mkdirs()) {
            return@withLock OtaInstallResult.IoError
        }
        cleanTempFilesLocked(listId)
        val nonce = UUID.randomUUID().toString()
        val tmpData = File(directory, "$listId.dat.tmp.$nonce")
        val tmpMeta = File(directory, "$listId.meta.tmp.$nonce")
        val targetData = dataFile(listId)
        val targetMeta = metaFile(listId)
        try {
            FileOutputStream(tmpData).use { out ->
                out.write(payload)
                out.flush()
                out.fd.sync()
            }
            FileOutputStream(tmpMeta).use { out ->
                out.write(manifest.toJsonString().toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            moveAtomically(tmpData, targetData)
            moveAtomically(tmpMeta, targetMeta)
            OtaInstallResult.Installed
        } catch (_: Exception) {
            OtaInstallResult.IoError
        } finally {
            tmpData.delete()
            tmpMeta.delete()
        }
    }

    fun readVerified(
        listId: String,
        publicKeys: List<ByteArray>,
        minVersion: Long,
    ): ByteArray? {
        if (publicKeys.isEmpty()) return null
        if (!SignedListOtaManifest.isValidListId(listId)) return null
        return lock.withLock {
            readVerifiedEntryLocked(listId, publicKeys, minVersion)?.second
        }
    }

    fun delete(listId: String) {
        if (!SignedListOtaManifest.isValidListId(listId)) return
        lock.withLock {
            purgeLocked(listId)
            cleanTempFilesLocked(listId)
        }
    }

    private fun readVerifiedEntryLocked(
        listId: String,
        publicKeys: List<ByteArray>,
        minVersion: Long,
    ): Pair<SignedListOtaManifest, ByteArray>? {
        val meta = metaFile(listId)
        val data = dataFile(listId)
        if (!meta.isFile || !data.isFile) {
            if (meta.isFile != data.isFile || meta.exists() || data.exists()) {
                purgeLocked(listId)
            }
            return null
        }
        if (meta.length() !in 1L..SignedListOtaConfig.MAX_MANIFEST_BYTES.toLong() ||
            data.length() !in 1L..SignedListOtaConfig.MAX_PAYLOAD_BYTES.toLong()
        ) {
            purgeLocked(listId)
            return null
        }
        val manifest = runCatching {
            SignedListOtaManifest.parseJson(meta.readText(Charsets.UTF_8))
        }.getOrNull()
        if (manifest == null || manifest.listId != listId || manifest.version < minVersion) {
            purgeLocked(listId)
            return null
        }
        val signature = manifest.decodedSignature()
        val message = manifest.canonicalSigningMessage()
        if (signature == null ||
            publicKeys.none { key -> Ed25519Verifier.verify(key, message, signature) }
        ) {
            purgeLocked(listId)
            return null
        }
        val payload = runCatching { data.readBytes() }.getOrNull()
        if (payload == null ||
            payload.size.toLong() != manifest.sizeBytes ||
            sha256Hex(payload) != manifest.sha256
        ) {
            purgeLocked(listId)
            return null
        }
        return manifest to payload
    }

    private fun purgeLocked(listId: String) {
        dataFile(listId).delete()
        metaFile(listId).delete()
    }

    private fun cleanTempFilesLocked(listId: String) {
        val dataPrefix = "$listId.dat.tmp."
        val metaPrefix = "$listId.meta.tmp."
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith(dataPrefix) || file.name.startsWith(metaPrefix)) {
                file.delete()
            }
        }
    }

    private fun dataFile(listId: String): File = File(directory, "$listId.dat")

    private fun metaFile(listId: String): File = File(directory, "$listId.meta.json")

    private fun moveAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            if (!source.renameTo(destination)) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }

    companion object {
        private val LOCKS = ConcurrentHashMap<File, ReentrantLock>()

        private fun lockFor(directory: File): ReentrantLock {
            val canonical = runCatching { directory.canonicalFile }.getOrElse { directory.absoluteFile }
            return LOCKS.computeIfAbsent(canonical) { ReentrantLock() }
        }

        fun defaultFor(context: Context): SignedListOtaStore =
            SignedListOtaStore(File(context.applicationContext.noBackupFilesDir, "ota_lists"))

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                hex.append(HEX_CHARS[v ushr 4])
                hex.append(HEX_CHARS[v and 0x0F])
            }
            return hex.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}
