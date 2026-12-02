package dev.sk2andy.materialbrowser.shared.sync.webdav

import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferPayloadCodec
import dev.sk2andy.materialbrowser.sync.SyncBase64
import dev.sk2andy.materialbrowser.sync.isJsonNull
import dev.sk2andy.materialbrowser.sync.parseStrictJsonObject
import dev.sk2andy.materialbrowser.sync.requireArray
import dev.sk2andy.materialbrowser.sync.requireObject
import dev.sk2andy.materialbrowser.sync.strictBoolean
import dev.sk2andy.materialbrowser.sync.strictInt
import dev.sk2andy.materialbrowser.sync.strictString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A connection as the adapter stores it, with the library [scope] (the profile) it syncs. */
class WebDavStoredAccount(val account: WebDavAccount, val scope: String)

/**
 * Isolated rollback-protection state kept separately from the evictable device cache:
 * this device's [sequence] and [ownEtag], [remembered] bookmark watermark, and per-peer
 * highest seen sequences ([peerSequences]).
 */
data class WebDavWatermark(
    val remembered: Map<String, WebDavBookmarkEntry>? = null,
    val sequence: Long = 0,
    val ownEtag: String? = null,
    val peerSequences: Map<String, Long> = emptyMap(),
)

/**
 * The adapter's own files, as JSON both ways: the account (kept encrypted under a keystore key),
 * the rollback-protection [WebDavWatermark], and the [WebDavSyncMemory] device cache. Reading is
 * strict and returns null for anything else.
 */
object WebDavSyncStateCodec {
    private const val VERSION = 1
    private const val MAX_FIELD_CHARS = 2_048
    private const val MAX_DEVICE_ID_CHARS = 64
    private const val MAX_PEER_SEQUENCES = 256

    fun encodeAccount(stored: WebDavStoredAccount): String = with(stored.account) {
        buildJsonObject {
            put("v", VERSION)
            put("root", root)
            put("host", host)
            put("login", login)
            put("password", appPassword)
            put("key", SyncBase64.encode(key))
            put("header", WebDavSyncFormat.encodeHeader(header))
            put("device", deviceId)
            put("scope", stored.scope)
        }.toString()
    }

    fun decodeAccount(json: String): WebDavStoredAccount? = runCatching {
        val root = parseStrictJsonObject(json)
        require(root.keys == setOf("v", "root", "host", "login", "password", "key", "header", "device", "scope"))
        require(root.strictInt("v") == VERSION)
        val address = root.strictString("root", maximum = MAX_FIELD_CHARS)
        require(address.startsWith("https://") && address.endsWith("/"))
        val header = WebDavSyncFormat.decodeHeader(root.strictString("header", maximum = WebDavSyncFormat.MAX_HEADER_CHARS))
            ?: throw IllegalArgumentException("Invalid header")
        val deviceId = root.strictString("device").also { require(WebDavSyncFormat.isDeviceId(it)) }
        WebDavStoredAccount(
            account = WebDavAccount(
                root = address,
                host = root.strictString("host", maximum = MAX_FIELD_CHARS),
                login = root.strictString("login", maximum = MAX_FIELD_CHARS),
                appPassword = root.strictString("password", minimum = 0, maximum = MAX_FIELD_CHARS),
                key = SyncBase64.decode(root.strictString("key"), expectedBytes = WebDavSyncFormat.KEY_BYTES),
                header = header,
                deviceId = deviceId,
            ),
            scope = root.strictString("scope", minimum = 0, maximum = MAX_FIELD_CHARS),
        )
    }.getOrNull()

    fun encodeWatermark(watermark: WebDavWatermark): String = buildJsonObject {
        put("v", VERSION)
        put("remembered", watermark.remembered?.let { entries -> buildJsonArray { entries.values.forEach { add(entry(it)) } } } ?: JsonNull)
        put("seq", watermark.sequence)
        put("etag", watermark.ownEtag?.let(::JsonPrimitive) ?: JsonNull)
        if (watermark.peerSequences.isNotEmpty()) {
            put(
                "peerSeq",
                buildJsonObject {
                    watermark.peerSequences.entries
                        .filter { WebDavSyncFormat.isDeviceId(it.key) && it.value >= 0 }
                        .take(MAX_PEER_SEQUENCES)
                        .forEach { (id, seq) -> put(id, seq) }
                },
            )
        }
    }.toString()

    fun decodeWatermark(json: String): WebDavWatermark? = runCatching {
        val root = parseStrictJsonObject(json)
        val allowed = setOf("v", "remembered", "seq", "etag", "peerSeq")
        val required = setOf("v", "remembered", "seq", "etag")
        require(root.keys.containsAll(required) && root.keys.all { it in allowed })
        require(root.strictInt("v") == VERSION)
        val remembered = decodeRemembered(root)
        val sequence = root.nonNegativeLong("seq")
        val ownEtag = root.optionalString("etag")
        val peerSequences = decodePeerSequences(root)
        WebDavWatermark(
            remembered = remembered,
            sequence = sequence,
            ownEtag = ownEtag,
            peerSequences = peerSequences,
        )
    }.getOrNull()

    fun encodeMemory(memory: WebDavSyncMemory): String = buildJsonObject {
        put("v", VERSION)
        put("remembered", memory.remembered?.let { entries -> buildJsonArray { entries.values.forEach { add(entry(it)) } } } ?: JsonNull)
        put("seq", memory.sequence)
        put("etag", memory.ownEtag?.let(::JsonPrimitive) ?: JsonNull)
        put(
            "devices",
            buildJsonArray {
                memory.devices.values.forEach { cached ->
                    add(
                        buildJsonObject {
                            put("etag", cached.etag?.let(::JsonPrimitive) ?: JsonNull)
                            put("record", WebDavSyncFormat.encodeRecord(cached.record))
                        },
                    )
                }
            },
        )
        if (memory.peerSequences.isNotEmpty()) {
            put(
                "peerSeq",
                buildJsonObject {
                    memory.peerSequences.entries
                        .filter { WebDavSyncFormat.isDeviceId(it.key) && it.value >= 0 }
                        .take(MAX_PEER_SEQUENCES)
                        .forEach { (id, seq) -> put(id, seq) }
                },
            )
        }
    }.toString()

    fun decodeMemory(json: String): WebDavSyncMemory? = runCatching {
        val root = parseStrictJsonObject(json)
        val required = setOf("v", "remembered", "seq", "etag", "devices")
        val allowed = required + "peerSeq"
        require(root.keys.containsAll(required) && root.keys.all { it in allowed })
        require(root.strictInt("v") == VERSION)
        val remembered = decodeRemembered(root)
        val devices = root.requireArray("devices").also { require(it.size <= WebDavSyncEngine.MAX_DEVICES) }.map { element ->
            val cached = element as? JsonObject ?: throw IllegalArgumentException("Invalid device")
            require(cached.keys == setOf("etag", "record"))
            val record = WebDavSyncFormat.decodeRecord(cached.strictString("record", maximum = WebDavSyncFormat.MAX_RECORD_BYTES))
                ?: throw IllegalArgumentException("Invalid record")
            WebDavCachedDevice(cached.optionalString("etag"), record)
        }
        WebDavSyncMemory(
            remembered = remembered,
            sequence = root.nonNegativeLong("seq"),
            ownEtag = root.optionalString("etag"),
            devices = devices.associateBy { it.record.deviceId },
            peerSequences = decodePeerSequences(root),
        )
    }.getOrNull()

    private fun decodeRemembered(root: JsonObject): Map<String, WebDavBookmarkEntry>? =
        if (root.isJsonNull("remembered")) {
            null
        } else {
            root.requireArray("remembered").also { require(it.size <= WebDavSyncFormat.MAX_BOOKMARK_ENTRIES) }
                .map { decodeEntry(it as? JsonObject ?: throw IllegalArgumentException("Invalid entry")) }
                .associateBy { it.key }
        }

    private fun decodePeerSequences(root: JsonObject): Map<String, Long> {
        if ("peerSeq" !in root || root.isJsonNull("peerSeq")) return emptyMap()
        val obj = root.requireObject("peerSeq")
        require(obj.size <= MAX_PEER_SEQUENCES)
        return obj.entries.associate { (id, elem) ->
            require(WebDavSyncFormat.isDeviceId(id))
            val prim = elem as? JsonPrimitive ?: throw IllegalArgumentException("Invalid peer seq")
            require(!prim.isString)
            val seq = prim.longOrNull?.takeIf { it >= 0 } ?: throw IllegalArgumentException("Invalid peer seq")
            id to seq
        }
    }

    private fun entry(entry: WebDavBookmarkEntry) = buildJsonObject {
        put("u", entry.url)
        put("t", entry.title)
        put("f", entry.folder)
        put("m", entry.modifiedAtMillis)
        put("d", entry.deleted)
        if (entry.modifiedLogical > 0) put("ml", entry.modifiedLogical)
        if (entry.modifiedByDeviceId.isNotEmpty()) put("md", entry.modifiedByDeviceId.take(MAX_DEVICE_ID_CHARS))
    }

    private fun decodeEntry(entry: JsonObject): WebDavBookmarkEntry {
        val required = setOf("u", "t", "f", "m", "d")
        val optional = setOf("ml", "md")
        require(entry.keys.containsAll(required) && entry.keys.all { it in required || it in optional })
        return WebDavBookmarkEntry(
            url = entry.strictString("u", maximum = LocalTransferPayloadCodec.MAX_URL_CHARS),
            title = entry.strictString("t", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_TITLE_CHARS),
            folder = entry.strictString("f", minimum = 0, maximum = LocalTransferPayloadCodec.MAX_FOLDER_CHARS),
            modifiedAtMillis = entry.nonNegativeLong("m"),
            deleted = entry.strictBoolean("d"),
            modifiedLogical = if ("ml" in entry) entry.strictInt("ml").also { require(it >= 0) } else 0,
            modifiedByDeviceId = if ("md" in entry) entry.strictString("md", minimum = 0, maximum = MAX_DEVICE_ID_CHARS) else "",
        )
    }

    private fun JsonObject.nonNegativeLong(name: String): Long {
        val primitive = get(name) as? JsonPrimitive ?: throw IllegalArgumentException("Invalid $name")
        require(!primitive.isString)
        return primitive.longOrNull?.takeIf { it >= 0 } ?: throw IllegalArgumentException("Invalid $name")
    }

    private fun JsonObject.optionalString(name: String): String? =
        if (isJsonNull(name)) null else strictString(name, maximum = MAX_FIELD_CHARS)
}
