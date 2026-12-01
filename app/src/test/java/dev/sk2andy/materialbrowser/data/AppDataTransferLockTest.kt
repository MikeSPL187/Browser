package dev.sk2andy.materialbrowser.data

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
    fun `isActive fast-paths without creating state directory when no lock file exists`() {
        val missingDir = java.io.File(temporaryFolder.root, "absent-transfer-state")
        assertFalse(missingDir.exists())
        assertFalse(AppDataTransferLock.isActive(missingDir, "io.github.mikespl187.vola"))
        assertFalse(missingDir.exists())
    }

    private class FakeProcessInspector(
        val ticks: MutableMap<Int, Long>,
        val commands: MutableMap<Int, String>,
    ) : AppDataTransferProcessInspector {
        override fun processStartTicks(processId: Int): Long? = ticks[processId]

        override fun processCommand(processId: Int): String? = commands[processId]
    }
}
