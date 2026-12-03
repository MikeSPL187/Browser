/*
 * Copyright 2026 The Vola Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.sk2andy.materialbrowser

import dev.sk2andy.materialbrowser.data.AppDataTransferProcessInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataTransferProcessTest {
    @Test
    fun stopMainProcessSkipsKillWhenPidDoesNotBelongToPackage() {
        var killedPid: Int? = null
        val inspector = object : AppDataTransferProcessInspector {
            override fun processStartTicks(processId: Int): Long? = 100L
            override fun processCommand(processId: Int): String? = "com.example.other"
        }

        AppDataTransferActivity.stopMainProcess(
            processId = 222,
            packageName = "dev.sk2andy.materialbrowser",
            currentProcessId = 333,
            inspector = inspector,
            killProcess = { killedPid = it },
        )

        assertEquals(null, killedPid)
    }

    @Test
    fun stopMainProcessKillsVerifiedTargetAndReturnsWhenProcessExits() {
        var killedPid: Int? = null
        var alive = true
        val inspector = object : AppDataTransferProcessInspector {
            override fun processStartTicks(processId: Int): Long? = if (alive) 42L else null
            override fun processCommand(processId: Int): String? =
                if (alive) "dev.sk2andy.materialbrowser" else null
        }

        AppDataTransferActivity.stopMainProcess(
            processId = 222,
            packageName = "dev.sk2andy.materialbrowser",
            currentProcessId = 333,
            inspector = inspector,
            killProcess = { pid ->
                killedPid = pid
                alive = false
            },
            sleepMillis = {},
        )

        assertEquals(222, killedPid)
    }

    @Test
    fun stopMainProcessExitsWaitLoopIfPidIsReusedBySameOrOtherProcess() {
        var polls = 0
        val inspector = object : AppDataTransferProcessInspector {
            override fun processStartTicks(processId: Int): Long? = if (polls == 0) 42L else 99L
            override fun processCommand(processId: Int): String? = "dev.sk2andy.materialbrowser"
        }

        AppDataTransferActivity.stopMainProcess(
            processId = 222,
            packageName = "dev.sk2andy.materialbrowser",
            currentProcessId = 333,
            inspector = inspector,
            killProcess = { polls = 1 },
            sleepMillis = { error("should exit immediately when startTicks changes") },
        )
    }

    @Test
    fun stopMainProcessThrowsWhenVerifiedProcessRemainsAlivePastTimeout() {
        var elapsedNanos = 0L
        var sleeps = 0
        val inspector = object : AppDataTransferProcessInspector {
            override fun processStartTicks(processId: Int): Long? = 42L
            override fun processCommand(processId: Int): String? = "dev.sk2andy.materialbrowser"
        }

        val failure = runCatching {
            AppDataTransferActivity.stopMainProcess(
                processId = 222,
                packageName = "dev.sk2andy.materialbrowser",
                currentProcessId = 333,
                inspector = inspector,
                killProcess = {},
                nanoTime = { elapsedNanos },
                sleepMillis = {
                    sleeps += 1
                    elapsedNanos += 2_000_000_000L
                },
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals("Main process did not stop", failure?.message)
        assertEquals(3, sleeps)
    }

    @Test
    fun stopMainProcessIgnoresNonPositiveOrSelfPid() {
        var touched = false
        val inspector = object : AppDataTransferProcessInspector {
            override fun processStartTicks(processId: Int): Long? {
                touched = true
                return 1L
            }

            override fun processCommand(processId: Int): String? {
                touched = true
                return "dev.sk2andy.materialbrowser"
            }
        }

        AppDataTransferActivity.stopMainProcess(
            processId = 0,
            packageName = "dev.sk2andy.materialbrowser",
            currentProcessId = 333,
            inspector = inspector,
            killProcess = { touched = true },
        )
        AppDataTransferActivity.stopMainProcess(
            processId = 333,
            packageName = "dev.sk2andy.materialbrowser",
            currentProcessId = 333,
            inspector = inspector,
            killProcess = { touched = true },
        )

        assertFalse(touched)
    }
}
