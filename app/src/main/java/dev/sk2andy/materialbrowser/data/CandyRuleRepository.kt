package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.util.Log
import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.Executor

class CandyRuleRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = CandyRuleStore(context.applicationContext)

    fun load(): List<CandyRule> = store.load()

    fun save(rules: List<CandyRule>) {
        val snapshot = rules.toList()
        executor.execute {
            if (!store.save(snapshot)) Log.e(TAG, "Candy rule snapshot could not be persisted")
        }
    }

    fun clear() {
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    companion object {
        private const val TAG = "CandyRuleRepository"
        @Volatile
        private var instance: CandyRuleRepository? = null

        fun get(context: Context): CandyRuleRepository = instance ?: synchronized(this) {
            instance ?: CandyRuleRepository(context).also { instance = it }
        }
    }
}
