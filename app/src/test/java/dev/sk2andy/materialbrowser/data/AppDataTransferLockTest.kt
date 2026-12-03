package dev.sk2andy.materialbrowser.data

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppDataTransferLockTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `claim is reentrant for the same live transfer process and rejects other live processes`() {
        val stateDir = temporaryFolder.newFolder("transfer-state")
        val packageName = "io.github.mikespl187.vola"
        val mainPid = 1001
        val transferPid = 1002
        val otherPid = 1003
        val inspector = FakeProcessInspector(
            ticks = mutableMapOf(
                mainPid to 10L,
                transferPid to 20L,
                otherPid to 30L,
            ),
            commands = mutableMapOf(
                mainPid to packageName,
                transferPid to "$packageName:dataTransfer",
                otherPid to "$packageName:dataTransfer",
            ),
        )

        val token = AppDataTransferLock.activate(stateDir, packageName, mainPid, inspector)
        assertNotNull(token)
        requireNotNull(token)

        assertTrue(AppDataTransferLock.claim(stateDir, packageName, token, mainPid, transferPid, inspector))
        assertTrue(AppDataTransferLock.claim(stateDir, packageName, token, mainPid, transferPid, inspector))
        assertFalse(AppDataTransferLock.claim(stateDir, packageName, token, mainPid, otherPid, inspector))
        assertFalse(AppDataTransferLock.claim(stateDir, packageName, "wrong-token", mainPid, transferPid, inspector))
        assertTrue(AppDataTransferLock.isActive(stateDir, packageName, inspector))

        inspector.ticks.remove(transferPid)
        assertFalse(AppDataTransferLock.isActive(stateDir, packageName, inspector))
    }

    @Test
    fun `isActive fails closed when an existing lock file is corrupt or unreadable`() {
        val stateDir = temporaryFolder.newFolder("corrupt-transfer-state")
        val lock = java.io.File(stateDir, "app_data_transfer.lock")
        lock.writeText("corrupted-without-pid\n")

        assertTrue(AppDataTransferLock.isActive(stateDir, "io.github.mikespl187.vola"))
        assertTrue(lock.exists())
    }

    @Test
    fun `isActive fast-paths without creating state directory when no lock file exists`() {
        val missingDir = java.io.File(temporaryFolder.root, "absent-transfer-state")
        assertFalse(missingDir.exists())
        assertFalse(AppDataTransferLock.isActive(missingDir, "io.github.mikespl187.vola"))
        assertFalse(missingDir.exists())
    }

    @Test
    fun `concurrent intra-process activate isActive and release never fail with OverlappingFileLockException`() {
        val stateDir = temporaryFolder.newFolder("concurrent-transfer-state")
        val packageName = "io.github.mikespl187.vola"
        val mainPid = 2001
        val inspector = FakeProcessInspector(
            ticks = mutableMapOf(mainPid to 55L),
            commands = mutableMapOf(mainPid to packageName),
        )
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val failed = AtomicBoolean(false)
        try {
            val futures = (0 until 4).map {
                pool.submit {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(25) {
                        val token = AppDataTransferLock.activate(stateDir, packageName, mainPid, inspector)
                        if (token != null) {
                            if (!AppDataTransferLock.isActive(stateDir, packageName, inspector)) {
                                failed.set(true)
                            }
                            AppDataTransferLock.release(stateDir, token)
                        } else {
                            AppDataTransferLock.isActive(stateDir, packageName, inspector)
                        }
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertFalse(failed.get())
            assertFalse(AppDataTransferLock.isActive(stateDir, packageName, inspector))
        } finally {
            pool.shutdownNow()
        }
    }

    private class FakeProcessInspector(
        val ticks: MutableMap<Int, Long>,
        val commands: MutableMap<Int, String>,
    ) : AppDataTransferProcessInspector {
        override fun processStartTicks(processId: Int): Long? = ticks[processId]

        override fun processCommand(processId: Int): String? = commands[processId]
    }
}
