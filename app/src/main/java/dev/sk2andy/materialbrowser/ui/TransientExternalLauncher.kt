package dev.sk2andy.materialbrowser.ui

import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import dev.sk2andy.materialbrowser.BrowsingHistoryLifecycle
import dev.sk2andy.materialbrowser.findComponentActivity
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private val transientComposeLauncherOrdinals = AtomicLong(0L)

internal class TransientComposeExternalLauncher<I>(
    private val launchWithInput: (I) -> Unit,
) {
    fun launch(input: I) = launchWithInput(input)
}

/**
 * Compose wrapper around [rememberLauncherForActivityResult] that keeps ClearOnExit and the
 * credential vault session deferred while an external system flow (e.g. runtime permission prompt)
 * covers the Activity, surviving configuration changes via [BrowsingHistoryLifecycle].
 */
@Composable
internal fun <I, O> rememberTransientExternalLauncher(
    contract: ActivityResultContract<I, O>,
    includeVaultFlow: Boolean = false,
    onResult: (O) -> Unit,
): TransientComposeExternalLauncher<I> {
    val context = LocalContext.current
    val activity = remember(context) { context.findComponentActivity() }
    val flowKey = rememberSaveable {
        "compose_transient_launcher_${transientComposeLauncherOrdinals.incrementAndGet()}"
    }
    val fallbackRelease = remember { AtomicReference<(() -> Unit)?>(null) }
    val currentOnResult by rememberUpdatedState(onResult)

    DisposableEffect(activity, flowKey) {
        onDispose {
            fallbackRelease.getAndSet(null)?.invoke()
            if (activity != null && !activity.isChangingConfigurations) {
                BrowsingHistoryLifecycle.releaseTransientExternalActivityFlow(activity, flowKey)
            }
        }
    }

    val releaseFlow = remember(activity, flowKey) {
        {
            fallbackRelease.getAndSet(null)?.invoke()
            if (activity != null) {
                BrowsingHistoryLifecycle.releaseTransientExternalActivityFlow(activity, flowKey)
            }
        }
    }

    val delegate: ManagedActivityResultLauncher<I, O> = rememberLauncherForActivityResult(contract) { result ->
        releaseFlow()
        currentOnResult(result)
    }

    return remember(delegate, activity, flowKey, includeVaultFlow, releaseFlow) {
        TransientComposeExternalLauncher { input ->
            if (activity != null) {
                BrowsingHistoryLifecycle.beginTransientExternalActivityFlow(
                    activity = activity,
                    includeVaultFlow = includeVaultFlow,
                    key = flowKey,
                    releaseOnResumeAfterPause = false,
                )
            } else {
                fallbackRelease.getAndSet(null)?.invoke()
                fallbackRelease.set(BrowsingHistoryLifecycle.beginTransientExternalFlow(includeVaultFlow))
            }
            try {
                delegate.launch(input)
            } catch (error: Throwable) {
                releaseFlow()
                throw error
            }
        }
    }
}
