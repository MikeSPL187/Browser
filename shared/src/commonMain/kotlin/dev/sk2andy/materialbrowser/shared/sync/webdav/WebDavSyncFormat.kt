package dev.sk2andy.materialbrowser.shared.sync.webdav

import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferCrypto
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferMergeRules
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayloadCodec
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferProtocol
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferTab
import dev.sk2andy.materialbrowser.sync.SyncBase64
import dev.sk2andy.materialbrowser.sync.parseStrictJsonObject
import dev.sk2andy.materialbrowser.sync.requireArray
import dev.sk2andy.materialbrowser.sync.requireObject
import dev.sk2andy.materialbrowser.sync.strictBoolean
import dev.sk2andy.materialbrowser.sync.strictInt
import dev.sk2andy.materialbrowser.sync.strictString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The primitives the WebDAV sync needs from the platform: the transfer's symmetric ones,
 * Argon2id for the phrase, and HKDF-SHA-256 for domain-separated key derivation.
 */
interface WebDavSyncCrypto : LocalTransferCrypto {
    /** Argon2id with [WebDavSyncFormat]'s fixed cost: 64 MiB, 3 passes, 4 lanes, a 32-byte key. */
    fun argon2id(phrase: ByteArray, salt: ByteArray): ByteArray

    /** HKDF-SHA-256 extract-and-expand returning a 32-byte key. */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray
}

/** Hybrid Logical Clock timestamp providing a deterministic total order across devices. */
data class HlcTimestamp(
    val wallMillis: Long,
    val logical: Int = 0,
    val deviceId: String = "",
) : Comparable<HlcTimestamp> {
    override fun compareTo(other: HlcTimestamp): Int =
        compareValuesBy(this, other, HlcTimestamp::wallMillis, HlcTimestamp::logical, HlcTimestamp::deviceId)
}

/** The readable header: which space the files belong to and how to unwrap/verify its vault key. */
data class WebDavSyncHeader(
    /** A random id of this set of files; starting over makes a new one. */
    val spaceId: ByteArray,
    val salt: ByteArray,
    /** A fixed text sealed with the check key, so a wrong phrase is told apart without touching any file. */
    val checkNonce: ByteArray,
    val checkCiphertext: ByteArray,
    val version: Int = WebDavSyncFormat.VERSION,
    val keyEpoch: Int = WebDavSyncFormat.DEFAULT_KEY_EPOCH,
    val wrappedKeyNonce: ByteArray? = null,
    val wrappedKeyCiphertext: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean = other is WebDavSyncHeader &&
        version == other.version &&
        keyEpoch == other.keyEpoch &&
        spaceId.contentEquals(other.spaceId) &&
        salt.contentEquals(other.salt) &&
        checkNonce.contentEquals(other.checkNonce) &&
        checkCiphertext.contentEquals(other.checkCiphertext) &&
        nullableBytesEqual(wrappedKeyNonce, other.wrappedKeyNonce) &&
        nullableBytesEqual(wrappedKeyCiphertext, other.wrappedKeyCiphertext)

    override fun hashCode(): Int {
        var result = spaceId.contentHashCode()
        result = 31 * result + version
        result = 31 * result + keyEpoch
        return result
    }

    override fun toString(): String = "WebDavSyncHeader(v=$version, epoch=$keyEpoch, space=${SyncBase64.encode(spaceId)})"

    private fun nullableBytesEqual(first: ByteArray?, second: ByteArray?): Boolean = when {
        first == null && second == null -> true
        first != null && second != null -> first.contentEquals(second)
        else -> false
    }
}

/**
 * One bookmark's state in the sync, by [LocalTransferMergeRules.bookmarkKey] of [url]: live, or a
 * tombstone ([deleted]) that keeps a deletion from coming back from another device. The newer HLC
 * timestamp wins ([WebDavBookmarkRules.newer]).
 */
data class WebDavBookmarkEntry(
    val url: String,
    val title: String,
    val folder: String,
    val modifiedAtMillis: Long,
    val deleted: Boolean = false,
    val modifiedLogical: Int = 0,
    val modifiedByDeviceId: String = "",
) {
    val key: String get() = LocalTransferMergeRules.bookmarkKey(url)

    val hlc: HlcTimestamp get() = HlcTimestamp(modifiedAtMillis, modifiedLogical, modifiedByDeviceId)
}

/** What one device publishes: its name, its open tabs and its view of every bookmark. */
data class WebDavDeviceRecord(
    val deviceId: String,
    val name: String,
    /** Grows with each publish, so a server cannot hand back an older file unnoticed. */
    val sequence: Long,
    val updatedAtMillis: Long,
    val tabs: List<LocalTransferTab>,
    val bookmarks: Map<String, WebDavBookmarkEntry>,
)

/**
 * The files of the WebDAV sync, version 2 (with read compatibility for version 1). On the server,
 * in `Vola/`:
 * - `vola.json` — [WebDavSyncHeader] as plain JSON: the space id, key epoch, Argon2id salt,
 *   AES-256-GCM wrapped random 256-bit `vaultKey`, and a check value derived via HKDF-SHA-256.
 * - `devices/<id>.json` — one [WebDavDeviceRecord] per device, AES-256-GCM under a per-device
 *   key derived via HKDF-SHA-256 from `(vaultKey, spaceId, keyEpoch, deviceId)`, with space, epoch,
 *   and device id as associated data.
 *
 * Each device writes only its own file, so two devices never race for one file; the merge of the
 * bookmarks is [WebDavBookmarkRules.merge].
 */
object WebDavSyncFormat {
    const val VERSION_V1 = 1
    const val VERSION = 2
    const val DEFAULT_KEY_EPOCH = 1
    const val HEADER_FILE = "vola.json"
    const val DEVICES_FOLDER = "devices/"
    const val DEVICE_FILE_SUFFIX = ".json"
    const val SPACE_BYTES = 16
    const val SALT_BYTES = 16
    const val DEVICE_ID_BYTES = 16
    const val KEY_BYTES = 32

    /** Live bookmarks plus tombstones one device may publish. */
    const val MAX_BOOKMARK_ENTRIES = 2 * LocalTransferPayloadCodec.MAX_BOOKMARKS

    /**
     * The largest device record as UTF-8: 500 tabs and the favorites with room to spare. A
     * bigger file is skipped, so a hostile server cannot fill the phone's memory with one.
     */
    const val MAX_RECORD_BYTES = 4 * 1024 * 1024
    const val MAX_HEADER_CHARS = 2_048

    private const val TAG_BYTES = 16
    private const val MAX_CIPHERTEXT_BYTES = MAX_RECORD_BYTES + TAG_BYTES
    private const val MAX_CIPHERTEXT_CHARS = (MAX_CIPHERTEXT_BYTES * 4 + 2) / 3
    const val MAX_DEVICE_FILE_CHARS = MAX_CIPHERTEXT_CHARS + 1_024
    private const val MAX_DEVICE_ID_CHARS = 64

    private val deviceIdPattern = Regex("[A-Za-z0-9_-]{22}")

    fun isDeviceId(value: String): Boolean = deviceIdPattern.matches(value)

    fun newDeviceId(crypto: WebDavSyncCrypto): String = SyncBase64.encode(crypto.randomBytes(DEVICE_ID_BYTES))

    /**
     * Unwraps the v2 `vaultKey` using the Argon2id KEK derived from [phrase] and [header]'s salt,
     * returning null if AEAD unwrap fails (wrong passphrase); for v1 headers, derives the legacy key.
     * The caller zeroes [phrase] and the returned key after use.
     */
    fun deriveKey(phrase: ByteArray, header: WebDavSyncHeader, crypto: WebDavSyncCrypto): ByteArray? = when (header.version) {
        VERSION_V1 -> crypto.argon2id(phrase, header.salt).also { require(it.size == KEY_BYTES) }
        VERSION -> {
            val wrapNonce = header.wrappedKeyNonce ?: return null
            val wrappedKey = header.wrappedKeyCiphertext ?: return null
            val kek = crypto.argon2id(phrase, header.salt).also { require(it.size == KEY_BYTES) }
            try {
                crypto.aesGcmOpen(
                    key = kek,
                    nonce = wrapNonce,
                    ciphertext = wrappedKey,
                    aad = wrapAad(header.spaceId, header.keyEpoch),
                )?.also { require(it.size == KEY_BYTES) }
            } finally {
                kek.fill(0)
            }
        }
        else -> null
    }

    /** A new v2 header and its random 256-bit vault key wrapped under [phrase]: fresh space id and salt. */
    fun newHeader(phrase: ByteArray, crypto: WebDavSyncCrypto): Pair<WebDavSyncHeader, ByteArray> {
        val spaceId = crypto.randomBytes(SPACE_BYTES)
        val salt = crypto.randomBytes(SALT_BYTES)
        val vaultKey = crypto.randomBytes(KEY_BYTES).also { require(it.size == KEY_BYTES) }
        val kek = crypto.argon2id(phrase, salt).also { require(it.size == KEY_BYTES) }
        return try {
            val keyEpoch = DEFAULT_KEY_EPOCH
            val wrapNonce = crypto.randomBytes(LocalTransferProtocol.GCM_NONCE_BYTES)
            val wrappedKey = crypto.aesGcmSeal(kek, wrapNonce, vaultKey, wrapAad(spaceId, keyEpoch))
            val checkKey = checkKeyV2(vaultKey, spaceId, keyEpoch, crypto)
            try {
                val checkNonce = crypto.randomBytes(LocalTransferProtocol.GCM_NONCE_BYTES)
                val checkCiphertext = crypto.aesGcmSeal(
                    key = checkKey,
                    nonce = checkNonce,
                    plaintext = CHECK_LABEL_V2,
                    aad = checkAadV2(spaceId, keyEpoch),
                )
                WebDavSyncHeader(
                    spaceId = spaceId,
                    salt = salt,
                    checkNonce = checkNonce,
                    checkCiphertext = checkCiphertext,
                    version = VERSION,
                    keyEpoch = keyEpoch,
                    wrappedKeyNonce = wrapNonce,
                    wrappedKeyCiphertext = wrappedKey,
                ) to vaultKey
            } finally {
                checkKey.fill(0)
            }
        } catch (t: Throwable) {
            vaultKey.fill(0)
            throw t
        } finally {
            kek.fill(0)
        }
    }

    /** Starts over with a fresh space id, fresh salt, and fresh random 256-bit vault key for [phrase]. */
    fun restartedHeader(phrase: ByteArray, crypto: WebDavSyncCrypto): Pair<WebDavSyncHeader, ByteArray> =
        newHeader(phrase, crypto)

    internal fun newV1HeaderForTesting(phrase: ByteArray, crypto: WebDavSyncCrypto): Pair<WebDavSyncHeader, ByteArray> {
        val spaceId = crypto.randomBytes(SPACE_BYTES)
        val salt = crypto.randomBytes(SALT_BYTES)
        val key = crypto.argon2id(phrase, salt).also { require(it.size == KEY_BYTES) }
        val encKey = encryptionKeyV1(key, crypto)
        return try {
            val nonce = crypto.randomBytes(LocalTransferProtocol.GCM_NONCE_BYTES)
            val check = crypto.aesGcmSeal(encKey, nonce, CHECK_LABEL_V1, CHECK_LABEL_V1 + spaceId)
            WebDavSyncHeader(
                spaceId = spaceId,
                salt = salt,
                checkNonce = nonce,
                checkCiphertext = check,
                version = VERSION_V1,
                keyEpoch = DEFAULT_KEY_EPOCH,
                wrappedKeyNonce = null,
                wrappedKeyCiphertext = null,
            ) to key
        } finally {
            encKey.fill(0)
        }
    }

    /** Whether [key] is the vault key of [header]: its check value opens. */
    fun opens(header: WebDavSyncHeader, key: ByteArray?, crypto: WebDavSyncCrypto): Boolean {
        if (key == null || key.size != KEY_BYTES) return false
        return when (header.version) {
            VERSION -> {
                val checkKey = checkKeyV2(key, header.spaceId, header.keyEpoch, crypto)
                try {
                    val check = crypto.aesGcmOpen(
                        key = checkKey,
                        nonce = header.checkNonce,
                        ciphertext = header.checkCiphertext,
                        aad = checkAadV2(header.spaceId, header.keyEpoch),
                    ) ?: return false
                    try {
                        LocalTransferProtocol.constantTimeEquals(check, CHECK_LABEL_V2)
                    } finally {
                        check.fill(0)
                    }
                } finally {
                    checkKey.fill(0)
                }
            }
            VERSION_V1 -> {
                val encKey = encryptionKeyV1(key, crypto)
                try {
                    val check = crypto.aesGcmOpen(
                        key = encKey,
                        nonce = header.checkNonce,
                        ciphertext = header.checkCiphertext,
                        aad = CHECK_LABEL_V1 + header.spaceId,
                    ) ?: return false
                    try {
                        LocalTransferProtocol.constantTimeEquals(check, CHECK_LABEL_V1)
                    } finally {
                        check.fill(0)
                    }
                } finally {
                    encKey.fill(0)
                }
            }
            else -> false
        }
    }

    fun encodeHeader(header: WebDavSyncHeader): String = when (header.version) {
        VERSION_V1 -> buildJsonObject {
            put("v", VERSION_V1)
            put("space", SyncBase64.encode(header.spaceId))
            put(
                "kdf",
                buildJsonObject {
                    put("alg", KDF_ALGORITHM)
                    put("salt", SyncBase64.encode(header.salt))
                    put("m", KDF_MEMORY_KIB)
                    put("t", KDF_ITERATIONS)
                    put("p", KDF_PARALLELISM)
                },
            )
            put("iv", SyncBase64.encode(header.checkNonce))
            put("check", SyncBase64.encode(header.checkCiphertext))
        }.toString()
        else -> buildJsonObject {
            put("v", VERSION)
            put("space", SyncBase64.encode(header.spaceId))
            put("epoch", header.keyEpoch)
            put(
                "kdf",
                buildJsonObject {
                    put("alg", KDF_ALGORITHM)
                    put("salt", SyncBase64.encode(header.salt))
                    put("m", KDF_MEMORY_KIB)
                    put("t", KDF_ITERATIONS)
                    put("p", KDF_PARALLELISM)
                },
            )
            put("wrapIv", SyncBase64.encode(requireNotNull(header.wrappedKeyNonce)))
            put("wrapKey", SyncBase64.encode(requireNotNull(header.wrappedKeyCiphertext)))
            put("iv", SyncBase64.encode(header.checkNonce))
            put("check", SyncBase64.encode(header.checkCiphertext))
        }.toString()
    }

    /**
     * The header in [json]; null for anything else, including another Argon2 cost: a server that
     * lowers it cannot make this phone derive a weaker key, the phrase just stops fitting.
     */
    fun decodeHeader(json: String): WebDavSyncHeader? = runCatching {
        require(json.length <= MAX_HEADER_CHARS)
        val root = parseStrictJsonObject(json)
        val version = root.strictInt("v")
        when (version) {
            VERSION_V1 -> {
                require(root.keys == setOf("v", "space", "kdf", "iv", "check"))
                val kdf = decodeKdf(root.requireObject("kdf"))
                WebDavSyncHeader(
                    spaceId = SyncBase64.decode(root.strictString("space"), expectedBytes = SPACE_BYTES),
                    salt = kdf,
                    checkNonce = SyncBase64.decode(root.strictString("iv"), expectedBytes = LocalTransferProtocol.GCM_NONCE_BYTES),
                    checkCiphertext = SyncBase64.decode(root.strictString("check"), expectedBytes = CHECK_LABEL_V1.size + TAG_BYTES),
                    version = VERSION_V1,
                    keyEpoch = DEFAULT_KEY_EPOCH,
                    wrappedKeyNonce = null,
                    wrappedKeyCiphertext = null,
                )
            }
            VERSION -> {
                require(root.keys == setOf("v", "space", "epoch", "kdf", "wrapIv", "wrapKey", "iv", "check"))
                val keyEpoch = root.strictInt("epoch").also { require(it >= 1) }
                val salt = decodeKdf(root.requireObject("kdf"))
                WebDavSyncHeader(
                    spaceId = SyncBase64.decode(root.strictString("space"), expectedBytes = SPACE_BYTES),
                    salt = salt,
                    checkNonce = SyncBase64.decode(root.strictString("iv"), expectedBytes = LocalTransferProtocol.GCM_NONCE_BYTES),
                    checkCiphertext = SyncBase64.decode(root.strictString("check"), expectedBytes = CHECK_LABEL_V2.size + TAG_BYTES),
                    version = VERSION,
                    keyEpoch = keyEpoch,
                    wrappedKeyNonce = SyncBase64.decode(root.strictString("wrapIv"), expectedBytes = LocalTransferProtocol.GCM_NONCE_BYTES),
                    wrappedKeyCiphertext = SyncBase64.decode(root.strictString("wrapKey"), expectedBytes = KEY_BYTES + TAG_BYTES),
                )
            }
            else -> throw IllegalArgumentException("Unsupported header version $version")
        }
    }.getOrNull()

    private fun decodeKdf(kdf: JsonObject): ByteArray {
        require(kdf.keys == setOf("alg", "salt", "m", "t", "p"))
        require(kdf.strictString("alg") == KDF_ALGORITHM)
        require(kdf.strictInt("m") == KDF_MEMORY_KIB && kdf.strictInt("t") == KDF_ITERATIONS && kdf.strictInt("p") == KDF_PARALLELISM)
        return SyncBase64.decode(kdf.strictString("salt"), expectedBytes = SALT_BYTES)
    }

    /**
     * Whether [json] is a header of a later format than [VERSION]: a newer Vola started the data,
     * so this one must not read it as a wrong phrase and offer to delete it.
     */
    fun isNewerHeader(json: String): Boolean = runCatching {
        require(json.length <= MAX_HEADER_CHARS)
        parseStrictJsonObject(json).strictInt("v") > VERSION
    }.getOrDefault(false)

    /** [record] sealed for its device file under [header] (matching [header.version]). */
    fun sealRecord(record: WebDavDeviceRecord, header: WebDavSyncHeader, key: ByteArray, crypto: WebDavSyncCrypto): String {
        require(isDeviceId(record.deviceId))
        val version = when (header.version) {
            VERSION_V1 -> VERSION_V1
            VERSION -> VERSION
            else -> throw IllegalArgumentException("Unsupported header version ${header.version}")
        }
        val plaintext = encodeRecord(record, version).encodeToByteArray()
        val recordKey = deviceRecordKey(key, header, record.deviceId, crypto)
        return try {
            require(plaintext.size <= MAX_RECORD_BYTES) { "Record too large" }
            val nonce = crypto.randomBytes(LocalTransferProtocol.GCM_NONCE_BYTES)
            val ciphertext = crypto.aesGcmSeal(recordKey, nonce, plaintext, recordAad(header, record.deviceId, version))
            buildJsonObject {
                put("v", version)
                put("iv", SyncBase64.encode(nonce))
                put("ct", SyncBase64.encode(ciphertext))
            }.toString()
        } finally {
            plaintext.fill(0)
            recordKey.fill(0)
        }
    }

    /**
     * The record in the device file [body] of [deviceId]; null when it does not open with [key]
     * for this space and device, or is not a valid record within the limits.
     */
    fun openRecord(body: String, deviceId: String, header: WebDavSyncHeader, key: ByteArray, crypto: WebDavSyncCrypto): WebDavDeviceRecord? =
        runCatching {
            require(isDeviceId(deviceId) && body.length <= MAX_DEVICE_FILE_CHARS)
            val root = parseStrictJsonObject(body)
            require(root.keys == setOf("v", "iv", "ct"))
            val bodyVersion = root.strictInt("v")
            require(bodyVersion == header.version && (bodyVersion == VERSION_V1 || bodyVersion == VERSION))
            val nonce = SyncBase64.decode(root.strictString("iv"), expectedBytes = LocalTransferProtocol.GCM_NONCE_BYTES)
            val ciphertext = SyncBase64.decode(root.strictString("ct", maximum = MAX_CIPHERTEXT_CHARS), maxBytes = MAX_CIPHERTEXT_BYTES)
            val recordKey = deviceRecordKey(key, header, deviceId, crypto)
            val plaintext = try {
                crypto.aesGcmOpen(recordKey, nonce, ciphertext, recordAad(header, deviceId, bodyVersion))
            } finally {
                recordKey.fill(0)
            } ?: return@runCatching null
            try {
                decodeRecord(plaintext.decodeToString(throwOnInvalidSequence = true))?.takeIf { it.deviceId == deviceId }
            } finally {
                plaintext.fill(0)
            }
        }.getOrNull()

    internal fun encodeRecord(record: WebDavDeviceRecord, version: Int = VERSION): String = buildJsonObject {
        put("v", version)
        put("device", record.deviceId)
        put("name", record.name.take(LocalTransferPayloadCodec.MAX_DEVICE_NAME_CHARS))
        put("seq", record.sequence)
        put("updated", record.updatedAtMillis)
        put(
            "tabs",
            buildJsonArray {
                record.tabs.filter { LocalTransferPayloadCodec.isTransferable(it.url) }.take(LocalTransferPayloadCodec.MAX_TABS).forEach { tab ->
                    add(buildJsonObject { put("u", tab.url); put("t", tab.title.take(LocalTransferPayloadCodec.MAX_TITLE_CHARS)) })
                }
            },
        )
        put(
            "bookmarks",
            buildJsonArray {
                record.bookmarks.values
                    .filter { LocalTransferPayloadCodec.isTransferable(it.url) }
                    .take(MAX_BOOKMARK_ENTRIES)
                    .forEach { entry ->
                        add(
                            buildJsonObject {
                                put("u", entry.url)
                                put("t", entry.title.take(LocalTransferPayloadCodec.MAX_TITLE_CHARS))
                                put("f", entry.folder.take(LocalTransferPayloadCodec.MAX_FOLDER_CHARS))
                                put("m", entry.modifiedAtMillis)
                                put("d", entry.deleted)
                                if (entry.modifiedLogical > 0) put("ml", entry.modifiedLogical)
                                if (entry.modifiedByDeviceId.isNotEmpty()) {
                                    put("md", entry.modifiedByDeviceId.take(MAX_DEVICE_ID_CHARS))
                                }
                            },
                        )
                    }
            },
        )
    }.toString()

    internal fun decodeRecord(json: String): WebDavDeviceRecord? = runCatching {
        require(json.length <= MAX_RECORD_BYTES)
        val root = parseStrictJsonObject(json)
        require(root.keys == setOf("v", "device", "name", "seq", "updated", "tabs", "bookmarks"))
        val version = root.strictInt("v")
        require(version == VERSION_V1 || version == VERSION)
        val deviceId = root.strictString("device").also { require(isDeviceId(it)) }
        val tabs = root.requireArray("tabs").also { require(it.size <= LocalTransferPayloadCodec.MAX_TABS) }.map { element ->
            val tab = element.asObject(setOf("u", "t"))
            LocalTransferTab(tab.url(), tab.strictString("t", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_TITLE_CHARS))
        }
        val entries = root.requireArray("bookmarks").also { require(it.size <= MAX_BOOKMARK_ENTRIES) }.map { element ->
            val entry = element.asObjectWithOptional(
                required = setOf("u", "t", "f", "m", "d"),
                optional = setOf("ml", "md"),
            )
            WebDavBookmarkEntry(
                url = entry.url(),
                title = entry.strictString("t", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_TITLE_CHARS),
                folder = entry.strictString("f", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_FOLDER_CHARS),
                modifiedAtMillis = entry.strictTime("m"),
                deleted = entry.strictBoolean("d"),
                modifiedLogical = if ("ml" in entry) entry.strictInt("ml").also { require(it >= 0) } else 0,
                modifiedByDeviceId = if ("md" in entry) entry.strictString("md", minimum = 0, maximum = MAX_DEVICE_ID_CHARS) else "",
            )
        }
        val bookmarks = entries.associateBy { it.key }
        require(bookmarks.size == entries.size) { "A bookmark twice" }
        WebDavDeviceRecord(
            deviceId = deviceId,
            name = displayName(root.strictString("name", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_DEVICE_NAME_CHARS)),
            sequence = root.strictTime("seq"),
            updatedAtMillis = root.strictTime("updated"),
            tabs = tabs,
            bookmarks = bookmarks,
        )
    }.getOrNull()

    /**
     * [name] without control and bidirectional-override characters: another device's name is
     * shown on this phone, and such characters could make it read as something else.
     */
    internal fun displayName(name: String): String =
        name.filterNot { it.isISOControl() || it.code in 0x202A..0x202E || it.code in 0x2066..0x2069 || it.code == 0x200F || it.code == 0x200E }

    private fun deviceRecordKey(
        vaultKey: ByteArray,
        header: WebDavSyncHeader,
        deviceId: String,
        crypto: WebDavSyncCrypto,
    ): ByteArray = when (header.version) {
        VERSION -> crypto.hkdfSha256(
            ikm = vaultKey,
            salt = header.spaceId + intToBe(header.keyEpoch),
            info = "vola-webdav/v2/device/$deviceId".encodeToByteArray(),
        )
        VERSION_V1 -> encryptionKeyV1(vaultKey, crypto)
        else -> throw IllegalArgumentException("Unsupported header version ${header.version}")
    }

    private fun checkKeyV2(
        vaultKey: ByteArray,
        spaceId: ByteArray,
        keyEpoch: Int,
        crypto: WebDavSyncCrypto,
    ): ByteArray = crypto.hkdfSha256(
        ikm = vaultKey,
        salt = spaceId + intToBe(keyEpoch),
        info = CHECK_INFO_V2,
    )

    private fun encryptionKeyV1(key: ByteArray, crypto: WebDavSyncCrypto): ByteArray =
        crypto.hmacSha256(key, ENCRYPTION_LABEL_V1)

    private fun wrapAad(spaceId: ByteArray, keyEpoch: Int): ByteArray =
        WRAP_LABEL + spaceId + intToBe(keyEpoch)

    private fun checkAadV2(spaceId: ByteArray, keyEpoch: Int): ByteArray =
        CHECK_LABEL_V2 + spaceId + intToBe(keyEpoch)

    private fun recordAad(header: WebDavSyncHeader, deviceId: String, version: Int): ByteArray = when (version) {
        VERSION -> DEVICE_LABEL_V2 + header.spaceId + intToBe(header.keyEpoch) + deviceId.encodeToByteArray()
        else -> DEVICE_LABEL_V1 + header.spaceId + deviceId.encodeToByteArray()
    }

    private fun intToBe(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun JsonElement.asObject(keys: Set<String>): JsonObject =
        (this as? JsonObject)?.takeIf { it.keys == keys } ?: throw IllegalArgumentException("Invalid entry")

    private fun JsonElement.asObjectWithOptional(required: Set<String>, optional: Set<String>): JsonObject =
        (this as? JsonObject)?.takeIf {
            it.keys.containsAll(required) && it.keys.all { key -> key in required || key in optional }
        } ?: throw IllegalArgumentException("Invalid entry")

    private fun JsonObject.url(): String = strictString("u", maximum = LocalTransferPayloadCodec.MAX_URL_CHARS)
        .takeIf { LocalTransferPayloadCodec.isTransferable(it) } ?: throw IllegalArgumentException("Invalid url")

    /** A non-negative whole number such as a time in milliseconds. */
    private fun JsonObject.strictTime(name: String): Long {
        val primitive = get(name) as? JsonPrimitive ?: throw IllegalArgumentException("Invalid $name")
        require(!primitive.isString)
        return primitive.longOrNull?.takeIf { it >= 0 } ?: throw IllegalArgumentException("Invalid $name")
    }

    private const val KDF_ALGORITHM = "argon2id"
    const val KDF_MEMORY_KIB = 65_536
    const val KDF_ITERATIONS = 3
    const val KDF_PARALLELISM = 4
    private val ENCRYPTION_LABEL_V1 = "vola-webdav/v1/encryption-key".encodeToByteArray()
    private val CHECK_LABEL_V1 = "vola-webdav/v1/check".encodeToByteArray()
    private val DEVICE_LABEL_V1 = "vola-webdav/v1/device".encodeToByteArray()
    private val WRAP_LABEL = "vola-webdav/v2/wrap".encodeToByteArray()
    private val CHECK_INFO_V2 = "vola-webdav/v2/check".encodeToByteArray()
    private val CHECK_LABEL_V2 = "vola-webdav/v2/check".encodeToByteArray()
    private val DEVICE_LABEL_V2 = "vola-webdav/v2/device".encodeToByteArray()
}
