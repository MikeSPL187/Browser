package dev.sk2andy.materialbrowser.shared

internal interface PlatformLock {
    fun <T> withLock(block: () -> T): T
}

internal expect fun PlatformLock(): PlatformLock
