/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.data

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabWebViewStateRepositoryTest {
    @Test
    fun `loadAsync restores persisted state on cold start before any save`() {
        val backing = mutableMapOf("tab-1" to "persisted-bundle")
        val repository = TabWebViewStateAsyncCoordinator(
            loadState = backing::get,
            saveState = { id, value -> backing[id] = value },
            deleteState = { id -> backing.remove(id) },
            pruneStates = { keep -> backing.keys.retainAll(keep) },
            clearStates = backing::clear,
            executor = Executor(Runnable::run),
            postToMain = { action -> action() },
        )

        var restored: String? = null
        repository.loadAsync("tab-1") { restored = it }

        assertEquals("persisted-bundle", restored)
    }

    @Test
    fun `loadAsync drops stale cold-start load if tab is deleted or cleared in flight`() {
        val backing = mutableMapOf("tab-1" to "persisted-bundle", "tab-2" to "persisted-2")
        val queued = ArrayDeque<Runnable>()
        val repository = TabWebViewStateAsyncCoordinator(
            loadState = backing::get,
            saveState = { id, value -> backing[id] = value },
            deleteState = { id -> backing.remove(id) },
            pruneStates = { keep -> backing.keys.retainAll(keep) },
            clearStates = backing::clear,
            executor = Executor { task -> queued.add(task) },
            postToMain = { action -> action() },
        )

        var deletedResult: String? = "unset"
        repository.loadAsync("tab-1") { deletedResult = it }
        repository.delete("tab-1")

        var clearedResult: String? = "unset"
        repository.loadAsync("tab-2") { clearedResult = it }
        repository.clear()

        while (queued.isNotEmpty()) queued.removeFirst().run()

        assertNull(deletedResult)
        assertNull(clearedResult)
    }

    @Test
    fun `prune defensively copies caller set before background execution`() {
        val queued = ArrayDeque<Runnable>()
        var observedKeepSet: Set<String>? = null
        val repository = TabWebViewStateAsyncCoordinator<String>(
            loadState = { null },
            saveState = { _, _ -> },
            deleteState = { },
            pruneStates = { keep -> observedKeepSet = keep },
            clearStates = { },
            executor = Executor { task -> queued.add(task) },
            postToMain = { action -> action() },
        )

        val callerIds = mutableSetOf("tab-1", "tab-2")
        repository.prune(callerIds)
        callerIds.clear()

        while (queued.isNotEmpty()) queued.removeFirst().run()

        assertEquals(setOf("tab-1", "tab-2"), observedKeepSet)
    }

    @Test
    fun `loadAsync drops stale result when prune removes tab while load is in flight`() {
        val backing = mutableMapOf("tab-keep" to "keep-state", "tab-pruned" to "stale-state")
        val queued = ArrayDeque<Runnable>()
        val repository = TabWebViewStateAsyncCoordinator(
            loadState = backing::get,
            saveState = { id, value -> backing[id] = value },
            deleteState = { id -> backing.remove(id) },
            pruneStates = { keep -> backing.keys.retainAll(keep) },
            clearStates = backing::clear,
            executor = Executor { task -> queued.add(task) },
            postToMain = { action -> action() },
        )

        var keepResult: String? = null
        var prunedResult: String? = "unset"
        repository.loadAsync("tab-keep") { keepResult = it }
        repository.loadAsync("tab-pruned") { prunedResult = it }
        repository.prune(setOf("tab-keep"))

        while (queued.isNotEmpty()) queued.removeFirst().run()

        assertEquals("keep-state", keepResult)
        assertNull(prunedResult)
    }
}
