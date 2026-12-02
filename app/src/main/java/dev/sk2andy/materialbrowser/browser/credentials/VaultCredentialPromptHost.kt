package dev.sk2andy.materialbrowser.browser.credentials

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.credentials.vault.AndroidCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.browser.credentials.vault.LocalCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import dev.sk2andy.materialbrowser.browser.integration.PasswordsActivityContract
import dev.sk2andy.materialbrowser.shared.credentials.CredentialVaultRules
import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import dev.sk2andy.materialbrowser.shared.credentials.VaultLoginHint
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Vola host decides before it shows anything; pure, so it is tested without a device. */
internal object VaultPromptRules {
    /** What to ask after a sign-in: nothing, «Save password?» or «Update password?». */
    enum class SaveQuestion { None, Save, Update }

    /**
     * [openLogins] are the vault's logins for [origin] when it is open, null when it is locked. A
     * locked vault cannot compare passwords, so a known user name asks to update; the vault then
     * leaves an unchanged password as it is.
     */
    fun saveQuestion(
        hints: List<VaultLoginHint>,
        openLogins: List<VaultLogin>?,
        origin: String,
        login: CredentialLogin,
    ): SaveQuestion {
        if (openLogins != null) {
            val saved = openLogins.firstOrNull { it.httpRealm == null && it.username == login.username }
            return when {
                saved == null -> SaveQuestion.Save
                saved.password == login.password -> SaveQuestion.None
                else -> SaveQuestion.Update
            }
        }
        val known = CredentialVaultRules.hintsFor(hints, origin)
            .any { it.httpRealm == null && it.username == login.username }
        return if (known) SaveQuestion.Update else SaveQuestion.Save
    }

    /** Accounts to offer on exactly [origin], most recently used first, one per user name. */
    fun accounts(
        hints: List<VaultLoginHint>,
        origin: String,
        allowedUserIds: Set<String>,
    ): List<VaultLoginAccount> = CredentialVaultRules.hintsFor(hints, origin)
        .filter { hint -> hint.httpRealm == null }
        .filter { hint -> allowedUserIds.isEmpty() || hint.username in allowedUserIds }
        .distinctBy(VaultLoginHint::username)
        .map { hint -> VaultLoginAccount(hint.username, hint.lastUsedAtMillis) }

    /** The open vault's login for [username] on [origin]; null when there is none. */
    fun login(logins: List<VaultLogin>, username: String): VaultLogin? =
        logins.firstOrNull { it.httpRealm == null && it.username == username }

    /**
     * The site as the Passwords screen shows it: the ASCII host (an international name stays in
     * punycode), so a look-alike spelling cannot pass for the real site.
     */
    fun displaySite(origin: String): String = origin.removePrefix("https://")
}

/**
 * Pure lifecycle coordinator for vault unlock and close races (VOLA-023), testable without Android.
 * Ensures:
 * - [unlock] runs on [ioDispatcher] inside [NonCancellable],
 * - if [isClosed] became true while unlocking, [lockOnClosed] runs immediately so the vault never
 *   stays open after the host closes,
 * - [onOpened] / [onFailed] is delivered at most once, even under coroutine cancellation.
 */
internal object VaultUnlockCoordinator {
    suspend fun executeUnlock(
        isClosed: () -> Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        unlock: () -> VaultOpenResult,
        lockVaultOnly: () -> Unit,
        lockSessionOnMain: () -> Unit,
        touchSession: () -> Unit,
        finished: AtomicBoolean,
        onOpened: () -> Unit,
        onFailed: (VaultOpenResult?) -> Unit,
    ) {
        var outcome: VaultOpenResult? = null
        try {
            withContext(NonCancellable + ioDispatcher) {
                val result = unlock()
                outcome = result
                if (result == VaultOpenResult.Opened && isClosed()) {
                    lockVaultOnly()
                }
            }
        } finally {
            if (finished.compareAndSet(false, true)) {
                if (outcome == VaultOpenResult.Opened && !isClosed()) {
                    touchSession()
                    onOpened()
                } else {
                    if (outcome == VaultOpenResult.Opened && isClosed()) {
                        lockSessionOnMain()
                    }
                    onFailed(outcome)
                }
            }
        }
    }
}

/**
 * Logins from Vola's own vault, shown in Vola's own sheets. Until the vault is set up on this phone
 * every request goes to [fallback], the system Credential Manager, so nothing changes for people
 * who never turned Passwords on. Identity (FedCM) prompts always go to [fallback].
 *
 * - Saving asks «Save password?» or «Update password?» and opens the vault with the fingerprint or
 *   screen lock before Gecko writes the login.
 * - Signing in lists the accounts for exactly this site from the login index at once; the
 *   fingerprint is asked only when an account is picked, and only that login's password leaves the
 *   vault.
 * - Nothing here keeps a password: it is handed to the engine and forgotten.
 */
internal class VaultCredentialPromptHost(
    private val activity: FragmentActivity,
    private val vault: LocalCredentialVault,
    private val fallback: CredentialPromptHost?,
    private val offerStore: VaultOfferStore = VaultOfferStore(activity),
) : CredentialPromptHost {
    private val windowId = System.identityHashCode(activity)
    private var pendingRequestId: Long? = null
    private var activeBiometricPrompt: BiometricPrompt? = null
    private val pendingClosers = LinkedHashSet<() -> Unit>()
    @Volatile
    private var closed = false

    override fun saveLogin(prompt: CredentialLoginSavePrompt, onComplete: (Boolean) -> Unit) {
        if (!vault.exists) {
            if (CredentialPromptRules.allowsSystemCredentialManagerOrigin(prompt.identity.origin)) {
                fallback?.saveLogin(prompt, onComplete) ?: onComplete(false)
            } else {
                onComplete(false)
            }
            return
        }
        val origin = CredentialPromptRules.canonicalHttpsOrigin(prompt.identity.origin)
        if (closed || origin == null) {
            onComplete(false)
            return
        }
        // The generator opened the vault and asked already; signing in names the saved login.
        if (prompt.generated && CredentialVaultSession.isOpen(vault)) {
            CredentialVaultSession.touch(vault)
            onComplete(true)
            return
        }
        val done = registerCompletion(onComplete, false)
        activity.lifecycleScope.launch {
            var dispatched = false
            try {
                val wasOpen = CredentialVaultSession.isOpen(vault)
                val (hints, openLogins) = withContext(Dispatchers.IO) {
                    val loadedHints = vault.loginHints()
                    val loadedOpen = if (wasOpen) vault.loginsFor(origin) else null
                    loadedHints to loadedOpen
                }
                if (closed) return@launch
                val question = VaultPromptRules.saveQuestion(
                    hints = hints,
                    openLogins = openLogins?.takeIf { CredentialVaultSession.isOpen(vault) },
                    origin = origin,
                    login = prompt.login,
                )
                if (question == VaultPromptRules.SaveQuestion.None) return@launch
                val request = VaultLoginRequest.Save(
                    id = VaultLoginPrompts.nextRequestId(),
                    windowId = windowId,
                    site = VaultPromptRules.displaySite(origin),
                    username = prompt.login.username,
                    update = question == VaultPromptRules.SaveQuestion.Update,
                )
                dispatched = true
                show(request) { answer ->
                    if (answer == VaultLoginAnswer.Save) {
                        openVault(onOpened = { done(true) }, onFailed = { done(false) })
                    } else {
                        done(false)
                    }
                }
            } finally {
                if (!dispatched) done(false)
            }
        }
    }

    override fun selectLogin(prompt: CredentialLoginSelectPrompt, onComplete: (CredentialLogin?) -> Unit) {
        if (!vault.exists) {
            if (CredentialPromptRules.allowsSystemCredentialManagerOrigin(prompt.identity.origin)) {
                fallback?.selectLogin(prompt, onComplete) ?: onComplete(null)
            } else {
                onComplete(null)
            }
            return
        }
        val origin = CredentialPromptRules.canonicalHttpsOrigin(prompt.identity.origin)
        if (closed || origin == null) {
            onComplete(null)
            return
        }
        val done = registerCompletion(onComplete, null)
        activity.lifecycleScope.launch {
            var dispatched = false
            try {
                val hints = withContext(Dispatchers.IO) { vault.loginHints() }
                if (closed) return@launch
                val accounts = VaultPromptRules.accounts(hints, origin, prompt.allowedUserIds)
                if (accounts.isEmpty()) return@launch
                val request = VaultLoginRequest.Select(
                    id = VaultLoginPrompts.nextRequestId(),
                    windowId = windowId,
                    site = VaultPromptRules.displaySite(origin),
                    accounts = accounts,
                )
                dispatched = true
                show(request) { answer ->
                    if (answer is VaultLoginAnswer.Pick) {
                        openVault(
                            onOpened = { done(fill(origin, answer.username)) },
                            onFailed = { done(null) },
                        )
                    } else {
                        done(null)
                    }
                }
            } finally {
                if (!dispatched) done(null)
            }
        }
    }

    /**
     * The generator, with or without a vault: with one, «Use and save» opens it first, so Gecko can
     * save the password as it fills it; without one, «Use» only fills it and the system offers to
     * save after the sign-up.
     */
    override fun generatePassword(prompt: CredentialPasswordGenerationPrompt, onComplete: (String?) -> Unit) {
        val origin = CredentialPromptRules.canonicalHttpsOrigin(prompt.identity.origin)
        if (closed || origin == null) {
            onComplete(null)
            return
        }
        val canSave = vault.exists
        val done = registerCompletion(onComplete, null)
        val request = VaultLoginRequest.Generate(
            id = VaultLoginPrompts.nextRequestId(),
            windowId = windowId,
            site = VaultPromptRules.displaySite(origin),
            canSave = canSave,
        )
        show(request) { answer ->
            val password = (answer as? VaultLoginAnswer.Use)?.password
            when {
                password == null -> done(null)
                canSave -> openVault(onOpened = { done(password) }, onFailed = { done(null) })
                else -> done(password)
            }
        }
    }

    /**
     * «Sign in faster with Vola» on a touched sign-in field while there is no vault: «Move
     * passwords» opens the vault setup and then the import (#123, H2). See [VaultOfferRules].
     */
    override fun offerVault(prompt: CredentialVaultOfferPrompt) {
        val origin = CredentialPromptRules.canonicalHttpsOrigin(prompt.identity.origin) ?: return
        val offer = !closed && VaultOfferRules.shouldOffer(
            vaultExists = vault.exists,
            offeredBefore = offerStore.offered,
            accepted = offerStore.accepted,
            offeredThisRun = VaultOfferStore.offeredThisRun,
            sheetShowing = VaultLoginPrompts.current != null,
        )
        if (!offer) return
        offerStore.markOffered()
        val request = VaultLoginRequest.Offer(
            id = VaultLoginPrompts.nextRequestId(),
            windowId = windowId,
            site = VaultPromptRules.displaySite(origin),
        )
        show(request) { answer ->
            if (answer != VaultLoginAnswer.SetUp) return@show
            offerStore.markAccepted()
            runCatching { activity.startActivity(PasswordsActivityContract.importIntent(activity)) }
        }
    }

    override fun selectIdentityProvider(prompt: IdentityCredentialProviderPrompt, onComplete: (Int?) -> Unit) {
        fallback?.selectIdentityProvider(prompt, onComplete) ?: onComplete(null)
    }

    override fun selectIdentityAccount(prompt: IdentityCredentialAccountPrompt, onComplete: (Int?) -> Unit) {
        fallback?.selectIdentityAccount(prompt, onComplete) ?: onComplete(null)
    }

    override fun confirmIdentityPrivacyPolicy(prompt: IdentityCredentialPrivacyPrompt, onComplete: (Boolean) -> Unit) {
        fallback?.confirmIdentityPrivacyPolicy(prompt, onComplete) ?: onComplete(false)
    }

    override fun close() {
        if (closed) return
        closed = true
        activeBiometricPrompt?.let { prompt -> runCatching { prompt.cancelAuthentication() } }
        activeBiometricPrompt = null
        pendingRequestId?.let { id -> VaultLoginPrompts.answer(id, VaultLoginAnswer.Dismiss) }
        pendingRequestId = null
        val closers = synchronized(pendingClosers) {
            pendingClosers.toList().also { pendingClosers.clear() }
        }
        closers.forEach { it() }
        fallback?.close()
    }

    private fun show(request: VaultLoginRequest, onAnswer: (VaultLoginAnswer) -> Unit) {
        pendingRequestId = request.id
        VaultLoginPrompts.show(request) { answer ->
            if (pendingRequestId == request.id) pendingRequestId = null
            onAnswer(if (closed) VaultLoginAnswer.Dismiss else answer)
        }
    }

    /** The picked login, marked as used; null when it is no longer in the vault. */
    private fun fill(origin: String, username: String): CredentialLogin? {
        val login = VaultPromptRules.login(vault.loginsFor(origin), username) ?: return null
        val now = System.currentTimeMillis()
        activity.lifecycleScope.launch(Dispatchers.IO) { vault.markUsed(login.id, now) }
        return CredentialPromptRules.login(login.username, login.password)
    }

    /** Opens the vault with strong biometrics (CryptoObject) or screen lock, unless already open. */
    private fun openVault(onOpened: () -> Unit, onFailed: () -> Unit) {
        if (closed) {
            onFailed()
            return
        }
        if (CredentialVaultSession.isOpen(vault)) {
            CredentialVaultSession.touch(vault)
            onOpened()
            return
        }
        val finished = AtomicBoolean(false)
        activity.lifecycleScope.launch {
            val (slotTypes, biometricPayload) = withContext(Dispatchers.IO) {
                vault.slotTypes() to vault.slotPayload(VaultSlotType.BIOMETRIC)
            }
            if (closed) {
                if (finished.compareAndSet(false, true)) onFailed()
                return@launch
            }
            if (CredentialVaultSession.isOpen(vault)) {
                CredentialVaultSession.touch(vault)
                if (finished.compareAndSet(false, true)) onOpened()
                return@launch
            }
            VaultBiometricPromptRunner.authenticateForUnlock(
                activity = activity,
                slotTypes = slotTypes,
                biometricSlotPayload = biometricPayload,
                isClosed = { closed },
                onPromptUpdated = { prompt ->
                    if (prompt != null && activeBiometricPrompt !== prompt) {
                        activeBiometricPrompt?.let { prev -> runCatching { prev.cancelAuthentication() } }
                    }
                    activeBiometricPrompt = prompt
                },
                onWrapperReady = { wrapper ->
                    activity.lifecycleScope.launch {
                        VaultUnlockCoordinator.executeUnlock(
                            isClosed = { closed },
                            unlock = { vault.unlock(wrapper) },
                            lockVaultOnly = { vault.lock() },
                            lockSessionOnMain = {
                                CredentialVaultSession.lockNow()
                                vault.lock()
                            },
                            touchSession = { CredentialVaultSession.touch(vault) },
                            finished = finished,
                            onOpened = onOpened,
                            onFailed = { outcome ->
                                if (outcome != null && !closed) {
                                    // The Passwords screen says the same; here the sheet is gone, so a toast says it.
                                    when (outcome) {
                                        VaultOpenResult.Opened, VaultOpenResult.Superseded -> Unit
                                        VaultOpenResult.Refused, VaultOpenResult.NoSlot -> tell(R.string.passwords_device_key_lost)
                                        else -> tell(R.string.passwords_failed)
                                    }
                                }
                                onFailed()
                            },
                        )
                    }
                },
                onNoScreenLock = {
                    if (finished.compareAndSet(false, true)) {
                        tell(R.string.passwords_no_screen_lock)
                        onFailed()
                    }
                },
                onKeyLostOrRefused = { outcome ->
                    if (finished.compareAndSet(false, true)) {
                        if (!closed) {
                            when (outcome) {
                                VaultOpenResult.Refused, VaultOpenResult.NoSlot -> tell(R.string.passwords_device_key_lost)
                                else -> tell(R.string.passwords_failed)
                            }
                        }
                        onFailed()
                    }
                },
                onError = { message ->
                    if (finished.compareAndSet(false, true)) {
                        message?.let(::tell)
                        onFailed()
                    }
                },
            )
        }
    }

    /** Why picking an account or saving did nothing: without it the page would just stay empty. */
    private fun tell(@StringRes message: Int) {
        if (!closed) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    private fun <T> registerCompletion(onComplete: (T) -> Unit, fallbackValue: T): (T) -> Unit {
        val completed = AtomicBoolean(false)
        lateinit var closer: () -> Unit
        val deliver: (T) -> Unit = { value ->
            synchronized(pendingClosers) { pendingClosers.remove(closer) }
            if (completed.compareAndSet(false, true)) onComplete(value)
        }
        closer = { deliver(fallbackValue) }
        synchronized(pendingClosers) { pendingClosers.add(closer) }
        if (closed) closer()
        return deliver
    }

    companion object {
        /**
         * The host for a browser window: Vola's own over the system one. Without a window that can
         * show a fingerprint prompt, the system host alone.
         */
        fun create(context: Context): CredentialPromptHost? {
            val fallback = AndroidCredentialPromptHost.create(context)
            val activity = AndroidCredentialPromptHost.activityContext(context) as? FragmentActivity
                ?: return fallback
            return VaultCredentialPromptHost(activity, AndroidCredentialVault.get(activity), fallback)
        }
    }
}
