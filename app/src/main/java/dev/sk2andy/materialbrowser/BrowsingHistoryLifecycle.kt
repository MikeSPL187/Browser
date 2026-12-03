package dev.sk2andy.materialbrowser

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.RecallRepository
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class BrowsingHistoryExitGate {
    private var startedActivityCount = 0
    private var transientExternalFlowCount = 0
    private var foregroundGeneration = 0L

    @Synchronized
    fun onActivityStarted(): Boolean {
        val enteredForeground = startedActivityCount == 0
        if (enteredForeground) {
            foregroundGeneration += 1L
        }
        startedActivityCount += 1
        return enteredForeground
    }

    @Synchronized
    fun onActivityStopped(
        isChangingConfigurations: Boolean,
        transferActive: Boolean,
    ): Long? {
        startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
        if (
            startedActivityCount == 0 &&
            !isChangingConfigurations &&
            !transferActive &&
            transientExternalFlowCount == 0
        ) {
            return foregroundGeneration
        }
        return null
    }

    fun beginTransientExternalFlow(): () -> Unit {
        synchronized(this) {
            transientExternalFlowCount += 1
        }
        val ended = AtomicBoolean(false)
        return {
            if (ended.compareAndSet(false, true)) {
                synchronized(this) {
                    transientExternalFlowCount = (transientExternalFlowCount - 1).coerceAtLeast(0)
                }
            }
        }
    }

    @Synchronized
    fun isGenerationCurrent(generation: Long): Boolean = foregroundGeneration == generation
}

internal class TransientExternalFlowStore {
    private val pendingFlows = mutableMapOf<String, () -> Unit>()

    fun begin(key: String, onBeginFlow: () -> () -> Unit) {
        release(key)
        pendingFlows[key] = onBeginFlow()
    }

    fun release(key: String) {
        pendingFlows.remove(key)?.invoke()
    }

    fun releaseAll() {
        val flows = pendingFlows.values.toList()
        pendingFlows.clear()
        flows.forEach { it() }
    }
}

internal class TransientExternalFlowViewModel : ViewModel() {
    val store = TransientExternalFlowStore()

    override fun onCleared() {
        store.releaseAll()
    }
}

internal class TransientExternalActivityLauncher<I>(
    private val delegate: ActivityResultLauncher<I>,
    private val launcherKey: String,
    private val flowStore: () -> TransientExternalFlowStore,
    private val onBeginFlow: () -> () -> Unit,
) {
    fun launch(input: I) {
        val store = flowStore()
        store.begin(launcherKey, onBeginFlow)
        try {
            delegate.launch(input)
        } catch (error: Throwable) {
            store.release(launcherKey)
            throw error
        }
    }

    internal fun releasePendingFlow() {
        flowStore().release(launcherKey)
    }
}

private val transientLauncherOrdinals = WeakHashMap<ComponentActivity, Int>()

private fun nextTransientLauncherKey(activity: ComponentActivity): String {
    val ordinal = transientLauncherOrdinals[activity] ?: 0
    transientLauncherOrdinals[activity] = ordinal + 1
    return "transient_external_launcher_$ordinal"
}

internal fun <I, O> ComponentActivity.registerTransientExternalLauncher(
    contract: ActivityResultContract<I, O>,
    extraFlow: (() -> () -> Unit)? = null,
    onResult: (O) -> Unit,
): TransientExternalActivityLauncher<I> {
    val launcherKey = nextTransientLauncherKey(this)
    val flowStore = {
        ViewModelProvider(this)[TransientExternalFlowViewModel::class.java].store
    }
    val beginCombinedFlow: () -> () -> Unit = {
        val endHistoryFlow = BrowsingHistoryLifecycle.beginTransientExternalFlow()
        val endExtraFlow = extraFlow?.invoke()
        val ended = AtomicBoolean(false)
        val endOnce: () -> Unit = {
            if (ended.compareAndSet(false, true)) {
                endExtraFlow?.invoke()
                endHistoryFlow()
            }
        }
        endOnce
    }
    val launcher = registerForActivityResult(contract) { result ->
        flowStore().release(launcherKey)
        onResult(result)
    }
    return TransientExternalActivityLauncher(
        delegate = launcher,
        launcherKey = launcherKey,
        flowStore = flowStore,
        onBeginFlow = beginCombinedFlow,
    )
}

internal object BrowsingHistoryLifecycle {
    private var installed = false
    private val cleanupExecutor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
    private val exitGate = BrowsingHistoryExitGate()

    fun beginTransientExternalFlow(): () -> Unit = exitGate.beginTransientExternalFlow()

    @Synchronized
    fun install(application: Application) {
        if (installed) return
        installed = true
        if (!BrowserSessionStore.getInstance(application).loadRecallEnabled()) {
            RecallRepository.get(application).clearAsync()
        }
        cleanupExecutor.execute {
            BrowsingHistoryRepository.get(application).beginSession()
        }
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    if (exitGate.onActivityStarted()) {
                        cleanupExecutor.execute {
                            BrowsingHistoryRepository.get(application).markForegroundSessionActive()
                        }
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    val stoppedGeneration = exitGate.onActivityStopped(
                        isChangingConfigurations = activity.isChangingConfigurations,
                        transferActive = AppDataTransferLock.isActive(application),
                    ) ?: return
                    val stoppedAtMillis = System.currentTimeMillis()
                    cleanupExecutor.execute {
                        val isCurrent = {
                            exitGate.isGenerationCurrent(stoppedGeneration) &&
                                !AppDataTransferLock.isActive(application)
                        }
                        if (isCurrent()) {
                            BrowsingHistoryRepository.get(application).clearOnExit(
                                isSessionCurrent = isCurrent,
                                untilExclusiveMillis = stoppedAtMillis,
                            )
                        }
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
