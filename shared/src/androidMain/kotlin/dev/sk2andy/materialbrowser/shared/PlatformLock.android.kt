package dev.sk2andy.materialbrowser.shared

internal actual fun PlatformLock(): PlatformLock = object : PlatformLock {
    override fun <T> withLock(block: () -> T): T = synchronized(this, block)
}
