package dev.sk2andy.materialbrowser.browser.credentials

import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultUnlockCoordinatorTest {
    @Test
    fun `closing host during unlock immediately locks vault and fails completion once`() = runBlocking {
        val closed = AtomicBoolean(false)
        val unlockStarted = CountDownLatch(1)
        val allowUnlockReturn = CountDownLatch(1)
        val lockedVaultCount = AtomicInteger(0)
        val lockedSessionCount = AtomicInteger(0)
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
                lockVaultOnly = { lockedVaultCount.incrementAndGet() },
                lockSessionOnMain = { lockedSessionCount.incrementAndGet() },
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

        assertEquals(1, lockedVaultCount.get())
        assertEquals(1, lockedSessionCount.get())
        assertEquals(0, touchedCount.get())
        assertEquals(0, openedCount.get())
        assertEquals(1, failedCount.get())
    }

    @Test
    fun `cancelling scope during unlock still locks vault and delivers single completion`() = runBlocking {
        val closed = AtomicBoolean(false)
        val unlockStarted = CountDownLatch(1)
        val allowUnlockReturn = CountDownLatch(1)
        val lockedVaultCount = AtomicInteger(0)
        val lockedSessionCount = AtomicInteger(0)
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
                lockVaultOnly = { lockedVaultCount.incrementAndGet() },
                lockSessionOnMain = { lockedSessionCount.incrementAndGet() },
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

        assertEquals(1, lockedVaultCount.get())
        assertEquals(1, lockedSessionCount.get())
        assertEquals(0, openedCount.get())
        assertEquals(1, failedCount.get())
    }

    @Test
    fun `open host touches session and delivers onOpened once`() = runBlocking {
        val lockedVaultCount = AtomicInteger(0)
        val lockedSessionCount = AtomicInteger(0)
        val touchedCount = AtomicInteger(0)
        val openedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val finished = AtomicBoolean(false)

        VaultUnlockCoordinator.executeUnlock(
            isClosed = { false },
            ioDispatcher = Dispatchers.IO,
            unlock = { VaultOpenResult.Opened },
            lockVaultOnly = { lockedVaultCount.incrementAndGet() },
            lockSessionOnMain = { lockedSessionCount.incrementAndGet() },
            touchSession = { touchedCount.incrementAndGet() },
            finished = finished,
            onOpened = { openedCount.incrementAndGet() },
            onFailed = { failedCount.incrementAndGet() },
        )

        assertEquals(0, lockedVaultCount.get())
        assertEquals(0, lockedSessionCount.get())
        assertEquals(1, touchedCount.get())
        assertEquals(1, openedCount.get())
        assertEquals(0, failedCount.get())
    }

    @Test
    fun `lockVaultOnly runs on IO while lockSessionOnMain runs on caller main thread`() = runBlocking {
        val fakeMainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val fakeIoExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }
        try {
            val mainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
            val ioDispatcher = fakeIoExecutor.asCoroutineDispatcher()
            val lockVaultThread = AtomicReference<String>()
            val lockSessionThread = AtomicReference<String>()
            val onFailedThread = AtomicReference<String>()
            val finished = AtomicBoolean(false)

            val job = launch(mainDispatcher) {
                VaultUnlockCoordinator.executeUnlock(
                    isClosed = { true },
                    ioDispatcher = ioDispatcher,
                    unlock = { VaultOpenResult.Opened },
                    lockVaultOnly = { lockVaultThread.set(Thread.currentThread().name) },
                    lockSessionOnMain = { lockSessionThread.set(Thread.currentThread().name) },
                    touchSession = {},
                    finished = finished,
                    onOpened = {},
                    onFailed = { onFailedThread.set(Thread.currentThread().name) },
                )
            }
            job.join()

            assertEquals("fake-io", lockVaultThread.get())
            assertEquals("fake-main", lockSessionThread.get())
            assertEquals("fake-main", onFailedThread.get())
            assertNotEquals(lockVaultThread.get(), lockSessionThread.get())
        } finally {
            fakeMainExecutor.shutdownNow()
            fakeIoExecutor.shutdownNow()
        }
    }

    @Test
    fun `closing between IO return and main finally still locks session and vault on main`() = runBlocking {
        val fakeMainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val fakeIoExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }
        try {
            val mainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
            val ioDispatcher = fakeIoExecutor.asCoroutineDispatcher()
            val isClosedCalls = AtomicInteger(0)
            val lockVaultOnlyCount = AtomicInteger(0)
            val lockSessionOnMainCount = AtomicInteger(0)
            val lockSessionThread = AtomicReference<String>()
            val touchedCount = AtomicInteger(0)
            val openedCount = AtomicInteger(0)
            val failedOutcome = AtomicReference<VaultOpenResult?>()
            val finished = AtomicBoolean(false)

            val job = launch(mainDispatcher) {
                VaultUnlockCoordinator.executeUnlock(
                    isClosed = {
                        // First check happens on IO inside withContext -> false;
                        // subsequent checks happen in finally on Main -> true (race).
                        isClosedCalls.incrementAndGet() > 1
                    },
                    ioDispatcher = ioDispatcher,
                    unlock = { VaultOpenResult.Opened },
                    lockVaultOnly = { lockVaultOnlyCount.incrementAndGet() },
                    lockSessionOnMain = {
                        lockSessionThread.set(Thread.currentThread().name)
                        lockSessionOnMainCount.incrementAndGet()
                    },
                    touchSession = { touchedCount.incrementAndGet() },
                    finished = finished,
                    onOpened = { openedCount.incrementAndGet() },
                    onFailed = { outcome -> failedOutcome.set(outcome) },
                )
            }
            job.join()

            assertEquals(0, lockVaultOnlyCount.get())
            assertEquals(1, lockSessionOnMainCount.get())
            assertEquals("fake-main", lockSessionThread.get())
            assertEquals(0, touchedCount.get())
            assertEquals(0, openedCount.get())
            assertEquals(VaultOpenResult.Opened, failedOutcome.get())
        } finally {
            fakeMainExecutor.shutdownNow()
            fakeIoExecutor.shutdownNow()
        }
    }
}
