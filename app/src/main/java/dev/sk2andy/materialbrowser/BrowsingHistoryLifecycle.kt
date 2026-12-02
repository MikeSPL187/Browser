package dev.sk2andy.materialbrowser

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.CandyTrailRepository
import dev.sk2andy.materialbrowser.data.RecallRepository
import java.util.concurrent.Executors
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

internal class TransientExternalActivityLauncher<I>(
    private val delegate: ActivityResultLauncher<I>,
    private val onBeginFlow: () -> () -> Unit,
) {
    private var pendingFlowEnd: (() -> Unit)? = null

    fun launch(input: I) {
        releasePendingFlow()
        val endFlow = onBeginFlow()
        pendingFlowEnd = endFlow
        try {
            delegate.launch(input)
        } catch (error: Throwable) {
            releasePendingFlow()
            throw error
        }
    }

    internal fun releasePendingFlow() {
        val endFlow = pendingFlowEnd ?: return
        pendingFlowEnd = null
        endFlow()
    }
}

internal fun <I, O> ComponentActivity.registerTransientExternalLauncher(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): TransientExternalActivityLauncher<I> {
    var wrapper: TransientExternalActivityLauncher<I>? = null
    val launcher = registerForActivityResult(contract) { result ->
        wrapper?.releasePendingFlow()
        onResult(result)
    }
    val transientLauncher = TransientExternalActivityLauncher(
        delegate = launcher,
        onBeginFlow = BrowsingHistoryLifecycle::beginTransientExternalFlow,
    )
    wrapper = transientLauncher
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (!isChangingConfigurations) {
                    transientLauncher.releasePendingFlow()
                }
            }
        },
    )
    return transientLauncher
}

internal object BrowsingHistoryLifecycle {
    private var installed = false
    private val cleanupExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "history-exit-cleanup")
    }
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
                        if (
                            isCurrent() &&
                            BrowsingHistoryRepository.get(application).clearOnExit(
                                isSessionCurrent = isCurrent,
                                untilExclusiveMillis = stoppedAtMillis,
                            )
                        ) {
                            CandyTrailRepository.get(application)
                                .processPendingRedactions(acknowledge = false)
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
