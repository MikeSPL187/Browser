/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.credentials.vault.AndroidCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * System Android [AutofillService] backed by Vola's local encrypted credential vault
 * ([AndroidCredentialVault] + [CredentialVaultSession]) with zero Google Play Services
 * dependencies.
 *
 * When the vault is locked, this service never emits plaintext credentials; it returns an
 * authenticated [FillResponse] pointing to [VolaAutofillUnlockActivity].
 */
class VolaAutofillService : AutofillService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        if (cancellationSignal.isCanceled) return

        val structure = request.fillContexts.lastOrNull()?.structure
        if (structure == null) {
            callback.onSuccess(null)
            return
        }

        val delivered = AtomicBoolean(false)
        fun deliverOnce(response: FillResponse?) {
            if (!cancellationSignal.isCanceled && delivered.compareAndSet(false, true)) {
                callback.onSuccess(response)
            }
        }

        val job = serviceScope.launch {
            try {
                val response = handleFillRequest(structure, cancellationSignal)
                if (isActive) deliverOnce(response)
            } catch (_: CancellationException) {
                // Autofill framework cancelled this request; do not invoke callback.
            } catch (_: Throwable) {
                deliverOnce(null)
            }
        }
        cancellationSignal.setOnCancelListener {
            job.cancel()
        }
    }

    private suspend fun handleFillRequest(
        structure: AssistStructure,
        cancellationSignal: CancellationSignal,
    ): FillResponse? {
        if (cancellationSignal.isCanceled) return null
        if (AppDataTransferLock.isActive(this)) return null

        val vault = AndroidCredentialVault.get(this)
        if (!vault.exists || cancellationSignal.isCanceled) return null

        val parsed = VolaAutofillParser.parse(VolaAutofillStructureAdapter.from(structure))
        if (!parsed.hasCredentialsFields || cancellationSignal.isCanceled) return null

        val callerSigning = if (
            parsed.webDomain != null &&
            !parsed.packageName.equals(packageName, ignoreCase = true)
        ) {
            VolaAutofillPackageVerifier.signingInfoFor(this, parsed.packageName)
        } else {
            CallerSigningInfo(emptySet(), hasMultipleSigners = false)
        }
        if (cancellationSignal.isCanceled) return null

        val target = AutofillMatchRules.resolveTarget(
            form = parsed,
            selfPackageName = packageName,
            callingSigningDigestsSha256 = callerSigning.digestsSha256,
            hasMultipleSigners = callerSigning.hasMultipleSigners,
        )
        // CredentialVaultSession is @MainThread (touches autoLock + Compose snapshot state).
        val isUnlocked = withContext(Dispatchers.Main.immediate) {
            CredentialVaultSession.isOpen(vault)
        }
        val hasMatchingHints = if (!isUnlocked && target != null) {
            AutofillMatchRules.matchingHints(vault.loginHints(), target).isNotEmpty()
        } else {
            false
        }
        if (cancellationSignal.isCanceled) return null

        return when (
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = isUnlocked,
                hasCredentialFields = parsed.hasCredentialsFields,
                hasValidTarget = target != null,
                hasMatchingHints = hasMatchingHints,
            )
        ) {
            AutofillGateDecision.Ignore -> null

            AutofillGateDecision.RequireUnlock -> {
                val callerPackage = parsed.packageName?.trim()?.takeIf(String::isNotEmpty) ?: return null
                VolaAutofillResponseBuilder.buildLockedResponse(
                    context = this,
                    form = parsed,
                    target = requireNotNull(target),
                    callerPackage = callerPackage,
                )
            }

            AutofillGateDecision.ReadyToFill -> {
                val logins = withContext(Dispatchers.Main.immediate) {
                    if (!CredentialVaultSession.isOpen(vault)) return@withContext emptyList()
                    CredentialVaultSession.touch(vault)
                    vault.allLogins()
                }
                if (cancellationSignal.isCanceled || logins.isEmpty()) return null
                VolaAutofillResponseBuilder.buildUnlockedResponse(
                    context = this,
                    form = parsed,
                    target = requireNotNull(target),
                    logins = logins,
                )
            }
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        // Credential saving stays governed by Vola's in-browser vault flow rather than
        // silent third-party capture requests.
        callback.onFailure(null)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}

/** Signing certificate SHA-256 digests reported by Android's [PackageManager] for a caller. */
internal data class CallerSigningInfo(
    val digestsSha256: Set<String>,
    val hasMultipleSigners: Boolean,
)

/**
 * Extracts APK signing certificate SHA-256 digests from Android's [PackageManager] so
 * [AutofillMatchRules.resolveTarget] can verify trusted browsers before honoring `webDomain`.
 */
internal object VolaAutofillPackageVerifier {
    fun signingInfoFor(context: Context, packageName: String?): CallerSigningInfo {
        val pkg = packageName?.trim()?.takeIf(String::isNotEmpty)
            ?: return CallerSigningInfo(emptySet(), hasMultipleSigners = false)
        val packageInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull() ?: return CallerSigningInfo(emptySet(), hasMultipleSigners = false)

        val signingInfo = packageInfo.signingInfo
            ?: return CallerSigningInfo(emptySet(), hasMultipleSigners = false)
        val hasMultipleSigners = signingInfo.hasMultipleSigners()
        val signatures = if (hasMultipleSigners) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        }.orEmpty()
        if (signatures.isEmpty()) return CallerSigningInfo(emptySet(), hasMultipleSigners)

        val digests = signatures.mapNotNullTo(LinkedHashSet()) { signature ->
            runCatching {
                val hash = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                hash.joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte) }
            }.getOrNull()
        }
        return CallerSigningInfo(
            digestsSha256 = digests,
            hasMultipleSigners = hasMultipleSigners,
        )
    }
}

/** Converts Android's [AssistStructure] tree into the pure JVM-testable [AutofillStructureSnapshot]. */
internal object VolaAutofillStructureAdapter {
    private const val MAX_DEPTH = 64
    private const val MAX_NODES = 2_000

    fun from(structure: AssistStructure): AutofillStructureSnapshot<AutofillId> {
        val visited = IntArray(1)
        val windows = ArrayList<AutofillNodeSnapshot<AutofillId>>(structure.windowNodeCount)
        for (index in 0 until structure.windowNodeCount) {
            if (visited[0] >= MAX_NODES) break
            val root = structure.getWindowNodeAt(index).rootViewNode ?: continue
            windows += convertNode(root, depth = 0, visited = visited)
        }
        return AutofillStructureSnapshot(
            packageName = structure.activityComponent?.packageName,
            windows = windows,
        )
    }

    private fun convertNode(
        node: AssistStructure.ViewNode,
        depth: Int,
        visited: IntArray,
    ): AutofillNodeSnapshot<AutofillId> {
        visited[0]++
        val htmlInfo = node.htmlInfo
        val htmlAttributes = buildMap {
            htmlInfo?.attributes?.forEach { pair ->
                val key = pair.first
                val value = pair.second
                if (key != null && value != null) {
                    put(key, value)
                }
            }
        }
        val children = if (depth < MAX_DEPTH && visited[0] < MAX_NODES) {
            val childCount = node.childCount
            val list = ArrayList<AutofillNodeSnapshot<AutofillId>>(childCount)
            for (i in 0 until childCount) {
                if (visited[0] >= MAX_NODES) break
                list += convertNode(node.getChildAt(i), depth + 1, visited)
            }
            list
        } else {
            emptyList()
        }

        return AutofillNodeSnapshot(
            autofillId = node.autofillId,
            autofillHints = node.autofillHints?.toList().orEmpty(),
            htmlTag = htmlInfo?.tag,
            htmlAttributes = htmlAttributes,
            inputType = node.inputType,
            hint = node.hint,
            idEntry = node.idEntry,
            contentDescription = node.contentDescription?.toString(),
            webDomain = node.webDomain,
            webScheme = node.webScheme,
            isFocused = node.isFocused,
            children = children,
        )
    }
}

/** Builds locked authentication prompts and unlocked credential [FillResponse]s. */
internal object VolaAutofillResponseBuilder {
    private const val MAX_DATASETS = 25
    private val nextRequestCode = AtomicInteger(1)

    fun buildLockedResponse(
        context: Context,
        form: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
        callerPackage: String,
        nonceStore: AutofillUnlockNonceStore = VolaAutofillUnlockNonces.store,
    ): FillResponse? {
        val fieldIds = form.allFieldIds
        if (fieldIds.isEmpty()) return null
        val normalizedCaller = callerPackage.trim().lowercase(Locale.ROOT)
        if (normalizedCaller.isEmpty()) return null

        val nonce = nonceStore.issue(
            callerPackage = normalizedCaller,
            targetKey = target.canonicalKey,
        )
        val requestCode = nextRequestCode.incrementAndGet() and Int.MAX_VALUE

        // Explicit ComponentName + FLAG_MUTABLE is required on targetSdk = 36 so Android can
        // attach EXTRA_ASSIST_STRUCTURE to the authentication IntentSender. Base extras win over
        // client fillInIntent, and FLAG_ONE_SHOT + FLAG_CANCEL_CURRENT prevents replay.
        val authIntent = Intent(context, VolaAutofillUnlockActivity::class.java)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE, nonce)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET, target.canonicalKey)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER, normalizedCaller)
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            authIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT,
        )
        val presentation = itemPresentation(
            context = context,
            title = context.getString(R.string.autofill_unlock_title),
            subtitle = context.getString(R.string.autofill_unlock_subtitle),
        )
        @Suppress("DEPRECATION")
        return FillResponse.Builder()
            .setAuthentication(fieldIds.toTypedArray(), pendingIntent.intentSender, presentation)
            .build()
    }

    fun buildUnlockedResponse(
        context: Context,
        form: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
        logins: List<VaultLogin>,
    ): FillResponse? {
        val matched = AutofillMatchRules.matchingLogins(logins, target)
        if (matched.isEmpty()) return null

        val responseBuilder = FillResponse.Builder()
        var added = 0
        for (login in matched) {
            if (added >= MAX_DATASETS) break
            val dataset = buildDataset(context, form, target, login) ?: continue
            responseBuilder.addDataset(dataset)
            added++
        }
        return if (added > 0) responseBuilder.build() else null
    }

    @Suppress("DEPRECATION")
    private fun buildDataset(
        context: Context,
        form: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
        login: VaultLogin,
    ): Dataset? {
        val title = login.username.ifBlank { context.getString(R.string.autofill_no_username) }
        val rawOrigin = login.origin.trim()
        val subtitle = when {
            rawOrigin.startsWith("https://", ignoreCase = true) -> rawOrigin.substring("https://".length)
            rawOrigin.startsWith("androidapp://", ignoreCase = true) -> rawOrigin.substring("androidapp://".length)
            else -> rawOrigin
        }.ifBlank { target.displaySite }
        val presentation = itemPresentation(context, title, subtitle)
        val builder = Dataset.Builder(presentation)
        var hasAnyValue = false
        if (login.username.isNotEmpty()) {
            for (usernameId in form.usernameIds) {
                builder.setValue(usernameId, AutofillValue.forText(login.username))
                hasAnyValue = true
            }
        }
        if (login.password.isNotEmpty()) {
            for (passwordId in form.passwordIds) {
                builder.setValue(passwordId, AutofillValue.forText(login.password))
                hasAnyValue = true
            }
        }
        if (!hasAnyValue) return null
        return builder.build()
    }

    private fun itemPresentation(
        context: Context,
        title: String,
        subtitle: String,
    ): RemoteViews = RemoteViews(context.packageName, R.layout.vola_autofill_item).apply {
        setTextViewText(R.id.vola_autofill_title, title)
        setTextViewText(R.id.vola_autofill_subtitle, subtitle)
    }
}
