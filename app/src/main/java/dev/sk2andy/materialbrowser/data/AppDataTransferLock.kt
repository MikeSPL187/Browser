package dev.sk2andy.materialbrowser.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption
import java.util.UUID

internal interface AppDataTransferProcessInspector {
    fun processStartTicks(processId: Int): Long?
    fun processCommand(processId: Int): String?
}

internal object AppDataTransferLock {
    fun activate(context: Context, processId: Int): String? = activate(
        stateDirectory = stateDirectory(context),
        packageName = context.packageName,
        processId = processId,
    )

    internal fun activate(
        stateDirectory: File,
        packageName: String,
        processId: Int,
        inspector: AppDataTransferProcessInspector = ProcFsProcessInspector,
    ): String? = withGuard(stateDirectory) {
        val lock = lockFile(stateDirectory)
        readOwner(lock)?.let { owner ->
            if (owner.isAlive(packageName, inspector)) return@withGuard null
            lock.delete()
        }
        val owner = Owner(
            token = UUID.randomUUID().toString(),
            processId = processId,
            processStartTicks = inspector.processStartTicks(processId) ?: return@withGuard null,
        )
        if (!writeOwner(lock, owner)) return@withGuard null
        owner.token
    }

    fun claim(
        context: Context,
        token: String,
        expectedProcessId: Int,
        processId: Int,
    ): Boolean = claim(
        stateDirectory = stateDirectory(context),
        packageName = context.packageName,
        token = token,
        expectedProcessId = expectedProcessId,
        processId = processId,
    )

    internal fun claim(
        stateDirectory: File,
        packageName: String,
        token: String,
        expectedProcessId: Int,
        processId: Int,
        inspector: AppDataTransferProcessInspector = ProcFsProcessInspector,
    ): Boolean = withGuard(stateDirectory) {
        val lock = lockFile(stateDirectory)
        val owner = readOwner(lock) ?: return@withGuard false
        if (owner.token != token) return@withGuard false
        if (owner.processId == processId && owner.isAlive(packageName, inspector)) {
            return@withGuard true
        }
        val mayClaim =
            owner.processId == expectedProcessId || !owner.isAlive(packageName, inspector)
        if (!mayClaim) return@withGuard false
        val claimed = owner.copy(
            processId = processId,
            processStartTicks = inspector.processStartTicks(processId) ?: return@withGuard false,
        )
        writeOwner(lock, claimed)
    } ?: false

    fun isActive(context: Context): Boolean = isActive(
        stateDirectory = stateDirectory(context),
        packageName = context.packageName,
    )

    internal fun isActive(
        stateDirectory: File,
        packageName: String,
        inspector: AppDataTransferProcessInspector = ProcFsProcessInspector,
    ): Boolean {
        if (!lockFile(stateDirectory).exists()) return false
        return withGuard(stateDirectory) {
            val lock = lockFile(stateDirectory)
            if (!lock.exists()) return@withGuard false
            // Fail closed when a lock file exists but cannot be parsed or read (transient I/O or corruption).
            val owner = readOwner(lock) ?: return@withGuard true
            if (owner.isAlive(packageName, inspector)) return@withGuard true
            lock.delete()
            false
        } ?: true
    }

    fun release(context: Context, token: String) {
        release(stateDirectory(context), token)
    }

    internal fun release(stateDirectory: File, token: String) {
        withGuard(stateDirectory) {
            val lock = lockFile(stateDirectory)
            if (readOwner(lock)?.token == token) lock.delete()
        }
    }

    private fun <T> withGuard(stateDirectory: File, action: () -> T): T? =
        synchronized(IN_PROCESS_GUARD) {
            runCatching {
                stateDirectory.mkdirs()
                FileChannel.open(
                    guardFile(stateDirectory).toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                ).use { channel ->
                    channel.lock().use { action() }
                }
            }.getOrNull()
        }

    private fun writeOwner(file: File, owner: Owner): Boolean = runCatching {
        val temporary = File(file.parentFile, "${file.name}.${owner.processId}.tmp")
        val payload = "${owner.token}\n${owner.processId}\n${owner.processStartTicks}\n"
            .toByteArray(StandardCharsets.UTF_8)
        FileOutputStream(temporary).use { output ->
            output.write(payload)
            output.flush()
            output.channel.force(true)
        }
        if (!temporary.renameTo(file)) {
            temporary.delete()
            return@runCatching false
        }
        true
    }.getOrDefault(false)

    private fun readOwner(file: File): Owner? = runCatching {
        val values = file.readLines(StandardCharsets.UTF_8)
        Owner(
            token = values[0],
            processId = values[1].toInt(),
            processStartTicks = values[2].toLong(),
        )
    }.getOrNull()

    private fun Owner.isAlive(
        packageName: String,
        inspector: AppDataTransferProcessInspector,
    ): Boolean =
        inspector.processStartTicks(processId) == processStartTicks &&
            inspector.processCommand(processId)?.let { command ->
                command == packageName || command == "$packageName:dataTransfer"
            } == true

    internal val processInspector: AppDataTransferProcessInspector = ProcFsProcessInspector

    private object ProcFsProcessInspector : AppDataTransferProcessInspector {
        override fun processStartTicks(processId: Int): Long? = runCatching {
            File("/proc/$processId/stat").readText()
                .substringAfterLast(") ")
                .split(' ')[19]
                .toLong()
        }.getOrNull()

        override fun processCommand(processId: Int): String? = runCatching {
            File("/proc/$processId/cmdline").readText().substringBefore('\u0000')
        }.getOrNull()
    }

    private fun lockFile(stateDirectory: File) = File(stateDirectory, FILE_NAME)

    private fun guardFile(stateDirectory: File) = File(stateDirectory, GUARD_FILE_NAME)

    private fun stateDirectory(context: Context) =
        File(context.applicationInfo.dataDir, AppDataArchiveRules.TRANSFER_STATE_DIRECTORY_NAME)
            .also { directory -> directory.mkdirs() }

    private data class Owner(
        val token: String,
        val processId: Int,
        val processStartTicks: Long,
    )

    private val IN_PROCESS_GUARD = Any()
    private const val FILE_NAME = "app_data_transfer.lock"
    private const val GUARD_FILE_NAME = "app_data_transfer.guard"
}
