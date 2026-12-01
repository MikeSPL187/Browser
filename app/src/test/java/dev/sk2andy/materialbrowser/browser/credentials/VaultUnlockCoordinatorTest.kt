package dev.sk2andy.materialbrowser.browser.credentials

import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultUnlockCoordinatorTest {
    @Test
    fun `closing host during unlock immediately locks vault and fails completion once`() = runBlocking {
        val closed = AtomicBoolean(false)
        val unlockStarted = CountDownLatch(1)
        val allowUnlockReturn = CountDownLatch(1)
        val lockedCount = AtomicInteger(0)
        val touchedCount = AtomicInteger(0)
        val openedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val finished = AtomicBoolean(false)

        val job = launch(Dispatchers.Default) {
            VaultUnlockCoordinator.executeUnlock(
                isClosed = { closed.get() },
                ioDispatcher = Dispatchers.IO,
                unlock = {
                    unlockStarted.countDown()
                    allowUnlockReturn.await(5, TimeUnit.SECONDS)
                    VaultOpenResult.Opened
                },
                lockOnClosed = { lockedCount.incrementAndGet() },
                touchSession = { touchedCount.incrementAndGet() },
                finished = finished,
                onOpened = { openedCount.incrementAndGet() },
                onFailed = { failedCount.incrementAndGet() },
            )
        }

        assertTrue(unlockStarted.await(5, TimeUnit.SECONDS))
        closed.set(true)
        allowUnlockReturn.countDown()
        job.join()

        assertEquals(1, lockedCount.get())
        assertEquals(0, touchedCount.get())
        assertEquals(0, openedCount.get())
        assertEquals(1, failedCount.get())
    }

    @Test
    fun `cancelling scope during unlock still locks vault and delivers single completion`() = runBlocking {
        val closed = AtomicBoolean(false)
        val unlockStarted = CountDownLatch(1)
        val allowUnlockReturn = CountDownLatch(1)
        val lockedCount = AtomicInteger(0)
        val openedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val finished = AtomicBoolean(false)

        val job = launch(Dispatchers.Default) {
            VaultUnlockCoordinator.executeUnlock(
                isClosed = { closed.get() },
                ioDispatcher = Dispatchers.IO,
                unlock = {
                    unlockStarted.countDown()
                    allowUnlockReturn.await(5, TimeUnit.SECONDS)
                    VaultOpenResult.Opened
                },
                lockOnClosed = { lockedCount.incrementAndGet() },
                touchSession = {},
                finished = finished,
                onOpened = { openedCount.incrementAndGet() },
                onFailed = { failedCount.incrementAndGet() },
            )
        }

        assertTrue(unlockStarted.await(5, TimeUnit.SECONDS))
        closed.set(true)
        job.cancel()
        allowUnlockReturn.countDown()
        job.join()

        assertEquals(1, lockedCount.get())
        assertEquals(0, openedCount.get())
        assertEquals(1, failedCount.get())
    }

    @Test
    fun `open host touches session and delivers onOpened once`() = runBlocking {
        val lockedCount = AtomicInteger(0)
        val touchedCount = AtomicInteger(0)
        val openedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val finished = AtomicBoolean(false)

        VaultUnlockCoordinator.executeUnlock(
            isClosed = { false },
            ioDispatcher = Dispatchers.IO,
            unlock = { VaultOpenResult.Opened },
            lockOnClosed = { lockedCount.incrementAndGet() },
            touchSession = { touchedCount.incrementAndGet() },
            finished = finished,
            onOpened = { openedCount.incrementAndGet() },
            onFailed = { failedCount.incrementAndGet() },
        )

        assertEquals(0, lockedCount.get())
        assertEquals(1, touchedCount.get())
        assertEquals(1, openedCount.get())
        assertEquals(0, failedCount.get())
    }
}
