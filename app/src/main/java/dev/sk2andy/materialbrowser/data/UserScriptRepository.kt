package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.util.Log
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyResolution
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyResolver
import java.util.concurrent.Executor

internal class UserScriptRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = UserScriptStore(context.applicationContext)
    private val dependencyResolver = UserScriptDependencyResolver(UserScriptDependencyClient())

    fun load(): List<UserScript> = runCatching {
        executor.executeBlocking(store::load)
    }.getOrElse { error ->
        Log.e(TAG, "Userscript snapshot could not be loaded", error)
        emptyList()
    }

    /** Loads userscripts off the main thread; [onComplete] runs on this repository's background lane. */
    fun loadAsync(onComplete: (List<UserScript>) -> Unit) {
        executor.execute {
            val loaded = runCatching { store.load() }.getOrElse { error ->
                Log.e(TAG, "Userscript snapshot could not be loaded", error)
                emptyList()
            }
            onComplete(loaded)
        }
    }

    /** Persists [scripts] off the main thread; [onComplete] runs on this repository's background lane. */
    fun save(scripts: List<UserScript>, onComplete: (Boolean) -> Unit) {
        val snapshot = scripts.toList()
        executor.execute {
            val saved = store.save(snapshot)
            if (!saved) Log.e(TAG, "Userscript snapshot could not be persisted")
            onComplete(saved)
        }
    }

    /** Resolves script dependencies off the main thread; [onComplete] runs on this repository's background lane. */
    fun resolveDependencies(
        script: UserScript,
        onComplete: (UserScriptDependencyResolution) -> Unit,
    ) {
        executor.execute { onComplete(dependencyResolver.resolve(script)) }
    }

    fun clear() {
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    companion object {
        private const val TAG = "UserScriptRepository"

        @Volatile
        private var instance: UserScriptRepository? = null

        fun get(context: Context): UserScriptRepository = instance ?: synchronized(this) {
            instance ?: UserScriptRepository(context.applicationContext).also { instance = it }
        }
    }
}
