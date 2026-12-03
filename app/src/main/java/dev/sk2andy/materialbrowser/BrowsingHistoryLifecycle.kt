package dev.sk2andy.materialbrowser

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.RecallRepository
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    private data class PendingFlow(
        val id: Long,
        val release: () -> Unit,
        val releaseOnResumeAfterPause: Boolean,
        var pausedSinceBegin: Boolean = false,
    )

    private val pendingFlows = mutableMapOf<String, PendingFlow>()
    private var nextId = 0L
    private var nextResumeOrdinal = 0

    fun begin(
        key: String,
        onBeginFlow: () -> () -> Unit,
        releaseOnResumeAfterPause: Boolean = false,
    ): Long {
        release(key)
        val id = ++nextId
        pendingFlows[key] = PendingFlow(
            id = id,
            release = onBeginFlow(),
            releaseOnResumeAfterPause = releaseOnResumeAfterPause,
            pausedSinceBegin = false,
        )
        return id
    }

    fun beginUntilResume(onBeginFlow: () -> () -> Unit): Pair<String, Long> {
        val key = "resume_flow_${nextResumeOrdinal++}"
        val id = begin(
            key = key,
            onBeginFlow = onBeginFlow,
            releaseOnResumeAfterPause = true,
        )
        return key to id
    }

    fun onHostPaused() {
        pendingFlows.values.forEach { flow ->
            if (flow.releaseOnResumeAfterPause) {
                flow.pausedSinceBegin = true
            }
        }
    }

    fun onHostResumed() {
        val iterator = pendingFlows.entries.iterator()
        val toRelease = mutableListOf<() -> Unit>()
        while (iterator.hasNext()) {
            val flow = iterator.next().value
            if (flow.releaseOnResumeAfterPause && flow.pausedSinceBegin) {
                toRelease += flow.release
                iterator.remove()
            }
        }
        toRelease.forEach { it() }
    }

    fun release(key: String) {
        pendingFlows.remove(key)?.release?.invoke()
    }

    fun releaseIfId(key: String, expectedId: Long) {
        val current = pendingFlows[key] ?: return
        if (current.id == expectedId) {
            pendingFlows.remove(key)?.release?.invoke()
        }
    }

    fun releaseAll() {
        val flows = pendingFlows.values.map(PendingFlow::release)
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

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

internal object BrowsingHistoryLifecycle {
    private data class FallbackResumeFlow(
        val hostActivityIdentity: Int?,
        val release: () -> Unit,
        var pausedSinceBegin: Boolean = false,
    )

    private var installed = false
    private val cleanupExecutor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
    private val exitGate = BrowsingHistoryExitGate()
    private val activeResumeFlowHosts = AtomicInteger(0)
    private val fallbackResumeLock = Any()
    private val fallbackResumeFlows = mutableListOf<FallbackResumeFlow>()

    fun beginTransientExternalFlow(): () -> Unit = exitGate.beginTransientExternalFlow()

    fun beginTransientExternalFlow(includeVaultFlow: Boolean): () -> Unit {
        val endHistoryFlow = exitGate.beginTransientExternalFlow()
        if (!includeVaultFlow) return endHistoryFlow
        val endVaultFlow = CredentialVaultSession.beginExternalFlow()
        val ended = AtomicBoolean(false)
        return {
            if (ended.compareAndSet(false, true)) {
                endVaultFlow()
                endHistoryFlow()
            }
        }
    }

    internal fun beginTransientExternalActivityFlow(
        activity: Activity,
        includeVaultFlow: Boolean = false,
        key: String? = null,
        releaseOnResumeAfterPause: Boolean = true,
    ): () -> Unit {
        val componentActivity = activity as? ComponentActivity
        if (componentActivity != null) {
            val store = ViewModelProvider(componentActivity)[TransientExternalFlowViewModel::class.java].store
            val trackedFlow: () -> () -> Unit = {
                val endFlow = beginTransientExternalFlow(includeVaultFlow = includeVaultFlow)
                if (releaseOnResumeAfterPause) {
                    activeResumeFlowHosts.incrementAndGet()
                }
                val tokenEnded = AtomicBoolean(false)
                val release: () -> Unit = {
                    if (tokenEnded.compareAndSet(false, true)) {
                        if (releaseOnResumeAfterPause) {
                            activeResumeFlowHosts.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
                        }
                        endFlow()
                    }
                }
                release
            }
            val (assignedKey, flowId) = if (key != null) {
                key to store.begin(
                    key = key,
                    onBeginFlow = trackedFlow,
                    releaseOnResumeAfterPause = releaseOnResumeAfterPause,
                )
            } else {
                store.beginUntilResume(onBeginFlow = trackedFlow)
            }
            val ended = AtomicBoolean(false)
            return {
                if (ended.compareAndSet(false, true)) {
                    store.releaseIfId(assignedKey, flowId)
                }
            }
        }
        val endFlow = beginTransientExternalFlow(includeVaultFlow = includeVaultFlow)
        val entry = FallbackResumeFlow(
            hostActivityIdentity = System.identityHashCode(activity),
            release = endFlow,
        )
        if (releaseOnResumeAfterPause) {
            synchronized(fallbackResumeLock) {
                fallbackResumeFlows += entry
            }
        }
        val ended = AtomicBoolean(false)
        return {
            if (ended.compareAndSet(false, true)) {
                synchronized(fallbackResumeLock) {
                    fallbackResumeFlows.remove(entry)
                }
                endFlow()
            }
        }
    }

    internal fun releaseTransientExternalActivityFlow(
        activity: ComponentActivity,
        key: String,
    ) {
        ViewModelProvider(activity)[TransientExternalFlowViewModel::class.java].store.release(key)
    }

    private fun beginFallbackResumeFlow(includeVaultFlow: Boolean): () -> Unit {
        val endFlow = beginTransientExternalFlow(includeVaultFlow = includeVaultFlow)
        val entry = FallbackResumeFlow(
            hostActivityIdentity = null,
            release = endFlow,
        )
        synchronized(fallbackResumeLock) {
            fallbackResumeFlows += entry
        }
        val ended = AtomicBoolean(false)
        return {
            if (ended.compareAndSet(false, true)) {
                synchronized(fallbackResumeLock) {
                    fallbackResumeFlows.remove(entry)
                }
                endFlow()
            }
        }
    }

    internal fun launchTransientExternalActivityOrThrow(
        context: Context,
        includeVaultFlow: Boolean = false,
        launch: () -> Unit,
    ) {
        val activity = context.findActivity()
        val releaseFlow = if (activity != null) {
            beginTransientExternalActivityFlow(
                activity = activity,
                includeVaultFlow = includeVaultFlow,
                releaseOnResumeAfterPause = true,
            )
        } else {
            beginFallbackResumeFlow(includeVaultFlow = includeVaultFlow)
        }
        try {
            launch()
        } catch (error: Throwable) {
            releaseFlow()
            throw error
        }
    }

    internal fun launchTransientExternalActivity(
        context: Context,
        includeVaultFlow: Boolean = false,
        launch: () -> Unit,
    ): Result<Unit> = runCatching {
        launchTransientExternalActivityOrThrow(
            context = context,
            includeVaultFlow = includeVaultFlow,
            launch = launch,
        )
    }

    internal fun openAppSettingsTransiently(context: Context): Boolean {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            if (context.findActivity() == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchTransientExternalActivity(context) {
            context.startActivity(intent)
        }.isSuccess
    }

    @Synchronized
    fun install(application: Application) {
        if (installed) return
        installed = true
        if (!BrowserSessionStore.getInstance(application).loadRecallEnabled()) {
            RecallRepository.get(application).clearAsync()
        }
        val startedAtMillis = System.currentTimeMillis()
        cleanupExecutor.execute {
            BrowsingHistoryRepository.get(application).beginSession(
                untilExclusiveMillis = startedAtMillis,
            )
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

                override fun onActivityPaused(activity: Activity) {
                    synchronized(fallbackResumeLock) {
                        val identity = System.identityHashCode(activity)
                        fallbackResumeFlows.forEach { flow ->
                            if (flow.hostActivityIdentity == null || flow.hostActivityIdentity == identity) {
                                flow.pausedSinceBegin = true
                            }
                        }
                    }
                    if (activeResumeFlowHosts.get() > 0 && activity is ComponentActivity && !activity.isDestroyed) {
                        ViewModelProvider(activity)[TransientExternalFlowViewModel::class.java].store.onHostPaused()
                    }
                }

                override fun onActivityResumed(activity: Activity) {
                    val toRelease = synchronized(fallbackResumeLock) {
                        val identity = System.identityHashCode(activity)
                        val ready = mutableListOf<() -> Unit>()
                        val iterator = fallbackResumeFlows.iterator()
                        while (iterator.hasNext()) {
                            val flow = iterator.next()
                            if (
                                flow.pausedSinceBegin &&
                                (flow.hostActivityIdentity == null || flow.hostActivityIdentity == identity)
                            ) {
                                ready += flow.release
                                iterator.remove()
                            }
                        }
                        ready
                    }
                    toRelease.forEach { it() }
                    if (activeResumeFlowHosts.get() > 0 && activity is ComponentActivity && !activity.isDestroyed) {
                        ViewModelProvider(activity)[TransientExternalFlowViewModel::class.java].store.onHostResumed()
                    }
                }

                override fun onActivityDestroyed(activity: Activity) {
                    if (activity.isChangingConfigurations) return
                    val toRelease = synchronized(fallbackResumeLock) {
                        val identity = System.identityHashCode(activity)
                        val ready = mutableListOf<() -> Unit>()
                        val iterator = fallbackResumeFlows.iterator()
                        while (iterator.hasNext()) {
                            val flow = iterator.next()
                            if (flow.hostActivityIdentity == identity) {
                                ready += flow.release
                                iterator.remove()
                            }
                        }
                        ready
                    }
                    toRelease.forEach { it() }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            },
        )
    }
}
