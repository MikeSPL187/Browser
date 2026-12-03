package dev.sk2andy.materialbrowser.sync

import kotlinx.serialization.json.JsonObject

data class SyncDeviceIconCatalog(val icons: List<SyncDeviceIconDefinition>) {
    init { require(icons.isNotEmpty()); require(icons.map(SyncDeviceIconDefinition::id).distinct().size == icons.size) }
    fun contains(id: String): Boolean = icons.any { it.id == id }
    companion object {
        private const val MAX_CATALOG_CHARS = 65_536

        @Throws(Exception::class)
        fun decode(raw: String): SyncDeviceIconCatalog {
            require(raw.length <= MAX_CATALOG_CHARS)
            val root = parseStrictJsonObject(raw)
            root.requireExactKeys("schemaVersion", "icons")
            require(root.strictInt("schemaVersion") == 1)
            val entries = root.requireArray("icons").also { require(it.size in 1..128) }
            val icons = entries.map { entry ->
                val obj = entry as? JsonObject ?: throw IllegalArgumentException("Invalid icon")
                obj.requireExactKeys("id", "emoji", "label")
                val id = obj.strictString("id", 1, 32).also { require(it.matches(CATALOG_ID)) }
                val emoji = obj.strictString("emoji", 1, 16)
                val label = obj.strictString("label", 1, 80)
                SyncDeviceIconDefinition(id, emoji, label)
            }
            return SyncDeviceIconCatalog(icons)
        }
    }
}

object SyncDeviceIconRules {
    fun requireValid(descriptor: SyncDeviceIconDescriptor) { require(descriptor.catalogId.matches(CATALOG_ID)); require(descriptor.accentHue in 0..359) }
    fun defaultForAndroid(fingerprint: String): SyncDeviceIconDescriptor {
        val bytes = SyncBase64.decode(fingerprint, expectedBytes = 32)
        val hueSeed = bytes[0].toInt().and(0xff) shl 8 or bytes[1].toInt().and(0xff)
        return SyncDeviceIconDescriptor("phone", hueSeed % 360)
    }
}

private val CATALOG_ID = Regex("[a-z][a-z0-9-]{0,31}")
