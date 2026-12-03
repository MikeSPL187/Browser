package dev.sk2andy.materialbrowser

import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.ProfileProtectionRules
import dev.sk2andy.materialbrowser.browser.ProfileProtectionSession
import dev.sk2andy.materialbrowser.browser.credentials.VaultAuthPlanner
import dev.sk2andy.materialbrowser.browser.credentials.VaultBiometricPromptRunner
import dev.sk2andy.materialbrowser.browser.credentials.VaultReauthAction
import dev.sk2andy.materialbrowser.browser.credentials.VaultReauthDecision
import dev.sk2andy.materialbrowser.browser.credentials.VaultReauthPolicy
import dev.sk2andy.materialbrowser.browser.credentials.vault.AndroidCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreBiometricKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreVaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.LocalCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.RecoveryPhrase
import dev.sk2andy.materialbrowser.browser.credentials.vault.RecoveryPhraseKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.shared.credentials.VaultLoginDraft
import dev.sk2andy.materialbrowser.shared.credentials.VaultSaveResult
import dev.sk2andy.materialbrowser.ui.passwords.PasswordEditError
import dev.sk2andy.materialbrowser.ui.passwords.PasswordFindingV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordHealthV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsRules
import dev.sk2andy.materialbrowser.ui.passwords.SensitiveClipboard
import dev.sk2andy.materialbrowser.ui.theme.setCandyContent
import dev.sk2andy.materialbrowser.ui.theme.v5.V5ActivityRoot
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.activity.result.contract.ActivityResultContracts
import dev.sk2andy.materialbrowser.browser.credentials.PasskeySupport
import dev.sk2andy.materialbrowser.browser.credentials.PasswordImportFile
import dev.sk2andy.materialbrowser.browser.credentials.PasswordImportFiles
import dev.sk2andy.materialbrowser.browser.integration.PasswordsActivityContract
import dev.sk2andy.materialbrowser.data.FavoriteBookmarkImportRules
import dev.sk2andy.materialbrowser.data.FavoriteBookmarkParseResult
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteLibrarySignal
import dev.sk2andy.materialbrowser.shared.credentials.ImportedLogin
import dev.sk2andy.materialbrowser.shared.credentials.PasswordImportParse
import dev.sk2andy.materialbrowser.shared.credentials.PasswordImportRules
import dev.sk2andy.materialbrowser.shared.credentials.VaultImportResult
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportConflictState
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportFileState
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportProblem
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportReport
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportSource
import dev.sk2andy.materialbrowser.browser.credentials.PasswordCheck
import dev.sk2andy.materialbrowser.browser.credentials.ChangePasswordPage
import dev.sk2andy.materialbrowser.browser.credentials.LeakAnswers
import dev.sk2andy.materialbrowser.browser.credentials.PwnedPasswordCheck
import dev.sk2andy.materialbrowser.shared.credentials.CredentialVaultRules
import dev.sk2andy.materialbrowser.shared.credentials.PasswordExportRules
import dev.sk2andy.materialbrowser.shared.credentials.PasswordHealthRules
import dev.sk2andy.materialbrowser.shared.credentials.TotpRules
import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import dev.sk2andy.materialbrowser.ui.passwords.LeakCheckStatus
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsLockedV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsHealthCounts
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsListV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordDetailV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordEditV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsIntroV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportGuideV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportResultV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordImportV5
import dev.sk2andy.materialbrowser.ui.passwords.RecoveryConfirmV5
import dev.sk2andy.materialbrowser.ui.passwords.RecoveryEntryV5
import dev.sk2andy.materialbrowser.ui.passwords.RecoveryPhraseV5
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsTransition
import dev.sk2andy.materialbrowser.ui.passwords.passwordsTransform
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.v5.ProvideV5SettingsSkin
import dev.sk2andy.materialbrowser.ui.v5.V5PasswordFindingKind

/** Where the Passwords screen is. A recovery phrase lives only here, in memory, while it is shown. */
internal sealed interface PasswordsRoute {
    data object Intro : PasswordsRoute

    data class Phrase(val phrase: String) : PasswordsRoute

    data class Confirm(val phrase: String, val positions: List<Int>, val wrong: Boolean = false) : PasswordsRoute

    data object Locked : PasswordsRoute

    data class Recover(val wrong: Boolean = false) : PasswordsRoute

    data object Logins : PasswordsRoute

    data class Detail(val id: String) : PasswordsRoute

    data class Edit(val id: String?, val error: PasswordEditError? = null) : PasswordsRoute

    /** The password check (board W-PasswordHealth). */
    data object Health : PasswordsRoute

    /** Under v5: one finding of the check (canvas «у2»). */
    data class HealthFinding(val id: String, val kind: V5PasswordFindingKind) : PasswordsRoute

    /** «Move to Vola» (board W-Import): where the passwords come from. */
    data object Import : PasswordsRoute

    /** How to get the export from [source], and why the last file brought nothing in. */
    data class ImportGuide(val source: PasswordImportSource, val problem: PasswordImportProblem? = null) : PasswordsRoute

    /** What the import did, and the picked password files to delete. */
    data class ImportDone(
        val report: PasswordImportReport,
        val files: List<Uri>,
        val fileState: PasswordImportFileState = PasswordImportFileState.Present,
        val conflictState: PasswordImportConflictState = PasswordImportConflictState.Offered,
    ) : PasswordsRoute

    /** Screens that show logins: they need the vault open. Moving bookmarks in does not. */
    val needsOpenVault: Boolean get() = this is Logins || this is Detail || this is Edit || this is Health ||
        this is HealthFinding
}

/** Files picked for «Move to Vola» that hold passwords, waiting for the vault to be set up or opened. */
internal data class PendingImport(val source: PasswordImportSource, val files: List<Uri>)

/** Survives rotation, never the process: nothing here is written to a bundle or to disk. */
internal class PasswordsViewModel : ViewModel() {
    var route by mutableStateOf<PasswordsRoute?>(null)
    var busy by mutableStateOf(false)

    /** The prompt said yes and the device key is opening the vault (StrongBox can take a second). */
    var unlocking by mutableStateOf(false)
    var message by mutableStateOf<Int?>(null)
    var revision by mutableIntStateOf(0)

    /** The device key did not open the vault; after the phrase opens it, the device gets a new key. */
    var deviceKeyLost = false

    /** Picked files with passwords, kept while the vault is set up or opened; then imported. */
    var pendingImport: PendingImport? = null
    var resumeImport by mutableStateOf<PendingImport?>(null)

    /** Opened from Settings to move passwords in: back from the sources leaves the window. */
    var launchedForImport = false

    /** The source whose steps the file picker was opened from. */
    var importSource = PasswordImportSource.File

    /** The leak check's answers by login id, kept only while the screen lives. */
    var leakStatus by mutableStateOf(LeakCheckStatus.Off)

    /** Share of hash prefixes the running leak check has answered, 0 to 1. */
    var leakProgress by mutableFloatStateOf(0f)

    /** Times seen in leaks by password hash, 0 for clean ([LeakAnswers]); never written to disk. */
    var leakAnswers by mutableStateOf<Map<String, Int>>(emptyMap())

    /** When the last leak check finished, for «Checked at» under v5. */
    var leakCheckedAt by mutableStateOf<Long?>(null)

    /**
     * The running leak check, in this model's scope so a rotation neither drops it nor leaves the
     * page saying «Checking…» for good; «Stop» cancels it and puts back [statusBeforeCheck].
     */
    var leakJob: Job? = null
    var statusBeforeCheck = LeakCheckStatus.Off
    var systemAutofillSupported by mutableStateOf(false)
    var systemAutofillEnabled by mutableStateOf(false)
    var autofillSettingsFlowEnd: (() -> Unit)? = null

    fun releaseAutofillSettingsFlow() {
        val end = autofillSettingsFlowEnd ?: return
        autofillSettingsFlowEnd = null
        end()
    }

    override fun onCleared() {
        releaseAutofillSettingsFlow()
    }
}

/**
 * Vola's own passwords (boards W-Passwords, W-PasswordDetail, W-Locked). The window is secure: no
 * screenshots, no recents preview. The vault opens with strong biometrics or the screen lock and
 * locks itself five minutes after the last use.
 */
class PasswordsActivity : FragmentActivity() {
    private val model: PasswordsViewModel by viewModels()
    private val vault: LocalCredentialVault by lazy { AndroidCredentialVault.get(this) }
    private val passwordCheck: PasswordCheck = PwnedPasswordCheck()
    private val random = SecureRandom()
    private val exportPicker = registerTransientExternalLauncher(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        extraFlow = CredentialVaultSession::beginExternalFlow,
    ) { uris ->
        importFrom(uris)
    }

    /** Where «Export passwords» writes its CSV; the system asks, Vola never picks a folder itself. */
    private val exportTarget = registerTransientExternalLauncher(
        contract = ActivityResultContracts.CreateDocument(PasswordExportRules.MIME_TYPE),
        extraFlow = CredentialVaultSession::beginExternalFlow,
    ) { uri -> uri?.let(::exportTo) }

    /** System WebView fills sites through Android's autofill service; the screen says so. */
    private val systemFillOnly: Boolean by lazy {
        BrowserSessionStore.getInstance(this).loadAndroidBrowserEngineKind() == AndroidBrowserEngineKind.SystemWebView
    }
    private var isFullImmersiveModeEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AppDataTransferLock.isActive(this)) {
            finish()
            return
        }
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val store = BrowserSessionStore.getInstance(this)
        isFullImmersiveModeEnabled = store.loadFullImmersiveModeEnabled()
        applyFullImmersiveMode(isFullImmersiveModeEnabled)
        val appearanceSettings = store.loadAppearanceSettings()
        val workspaceAccent = store.loadActiveWorkspaceAccent()
        if (model.route == null) {
            CredentialVaultSession.lockIfExpired(vault)
            model.launchedForImport = intent.getBooleanExtra(PasswordsActivityContract.EXTRA_IMPORT, false)
            model.route = if (model.launchedForImport) PasswordsRoute.Import else startRoute()
        }
        setCandyContent(animationsEnabled = appearanceSettings.animationsEnabled) {
            val appearanceDark = appearanceSettings.usesDarkColors(isSystemInDarkTheme())
            SideEffect { applyAppearanceSystemBars(appearanceDark) }
            V5ActivityRoot(settings = appearanceSettings, workspaceAccent = workspaceAccent) {
                // V28 B3: the screens take the v5 palette, type and shapes through Material.
                ProvideV5SettingsSkin() {
                    Content()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.releaseAutofillSettingsFlow()
        CredentialVaultSession.onAppForegrounded()
        CredentialVaultSession.lockIfExpired(vault)
        SensitiveClipboard.clearIfExpired(this)
        refreshSystemAutofillState()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullImmersiveMode(isFullImmersiveModeEnabled)
            CredentialVaultSession.lockIfExpired(vault)
            SensitiveClipboard.clearIfExpired(this)
        }
    }

    private fun startRoute(): PasswordsRoute = when {
        !vault.exists -> PasswordsRoute.Intro
        CredentialVaultSession.isOpen(vault) -> PasswordsRoute.Logins
        else -> PasswordsRoute.Locked
    }

    @Composable
    private fun Content() {
        val route = model.route ?: return
        val lockGeneration = CredentialVaultSession.lockGeneration
        LaunchedEffect(lockGeneration, route) {
            if (!CredentialVaultSession.isOpen(vault) && model.route?.needsOpenVault == true) model.route = PasswordsRoute.Locked
        }
        // Files that waited for the vault come in as soon as it is open and nothing else runs.
        LaunchedEffect(model.resumeImport, model.busy) {
            val pending = model.resumeImport ?: return@LaunchedEffect
            if (model.busy) return@LaunchedEffect
            model.resumeImport = null
            model.importSource = pending.source
            importFrom(pending.files)
        }
        val logins = remember(model.revision, lockGeneration, route) { vault.allLogins() }
        val breaches = remember(logins, model.leakAnswers) { LeakAnswers.breaches(logins, model.leakAnswers) }
        val message = model.message?.let { stringResource(it) }
        // Canvas «ц4»–«ц7»: the vault's pages are v5.
        BackHandler { back(route) }
        val animated = V5Motion.animationsEnabled
        // One page at a time; a new page of the same kind (an error on the form) does not animate.
        AnimatedContent(
            targetState = route,
            transitionSpec = { passwordsTransform(transitionBetween(initialState, targetState), animated) },
            contentKey = { it::class },
            label = "passwords page",
        ) { route ->
            when (route) {
                PasswordsRoute.Intro -> {
                    PasswordsIntroV5(model.busy, message, ::startSetup, ::finish)
                }
                is PasswordsRoute.Phrase -> {
                    val onDone = { model.route = PasswordsRoute.Confirm(route.phrase, PasswordsRules.confirmationPositions(random)) }
                    RecoveryPhraseV5(route.phrase.split(' '), onDone) { back(route) }
                }
                is PasswordsRoute.Confirm -> {
                    RecoveryConfirmV5(route.positions, route.wrong, model.busy, { answers -> confirm(route, answers) }) { back(route) }
                }
                PasswordsRoute.Locked -> {
                    PasswordsLockedV5(
                        busy = model.busy,
                        message = message,
                        onUnlock = ::unlock,
                        onRecover = { model.message = null; model.route = PasswordsRoute.Recover() },
                        onBack = ::finish,
                        onErase = ::eraseVault,
                        unlocking = model.unlocking,
                    )
                }
                is PasswordsRoute.Recover -> {
                    RecoveryEntryV5(route.wrong, model.busy, ::recover) { back(route) }
                }
                PasswordsRoute.Logins -> {
                    PasswordsListV5(
                        logins = logins,
                        onOpen = { login -> use { model.route = PasswordsRoute.Detail(login.id) } },
                        onAdd = { use { model.route = PasswordsRoute.Edit(null) } },
                        onLock = ::lockNow,
                        onBack = ::finish,
                        systemFillNote = systemFillOnly,
                        passkeyNote = if (systemFillOnly) null else remember { PasskeySupport.current(this@PasswordsActivity) },
                        health = remember(logins, breaches, model.leakCheckedAt) {
                            val report = PasswordHealthRules.report(logins, breaches)
                            PasswordsHealthCounts(
                                weak = report.weak.size,
                                reused = report.reused.size,
                                // Unknown until the leak check ran: a dash, not a reassuring zero.
                                breached = report.breached.size.takeIf { model.leakCheckedAt != null },
                                issues = report.attentionWithInsecure,
                            )
                        },
                        onHealth = { use { model.route = PasswordsRoute.Health } },
                        onImport = {
                            use {
                                model.launchedForImport = false
                                model.route = PasswordsRoute.Import
                            }
                        },
                        busy = model.busy,
                        onTurnOff = ::eraseVault,
                        onExport = ::startExport,
                        systemAutofillEnabled = model.systemAutofillEnabled,
                        onSystemAutofill = if (model.systemAutofillSupported) ::openSystemAutofillSettings else null,
                    )
                }
                PasswordsRoute.Import -> {
                    val onSource = { source: PasswordImportSource -> model.route = PasswordsRoute.ImportGuide(source) }
                    val onPickFile = { pickExport(PasswordImportSource.File) }
                    PasswordImportV5(onSource, onPickFile) { back(route) }
                }
                is PasswordsRoute.ImportGuide -> {
                    PasswordImportGuideV5(route.source, route.problem, model.busy, { pickExport(route.source) }) { back(route) }
                }
                is PasswordsRoute.ImportDone -> {
                    val healthIssues = remember(logins, breaches, route.report) {
                        val added = route.report.addedIds.toSet()
                        val report = PasswordHealthRules.report(logins, breaches)
                        // The v5 check counts plain-HTTP logins too; the count here matches the page it opens.
                        report.attentionIds(withInsecure = true).count { it in added }
                    }
                    val onCheck = { use { model.route = PasswordsRoute.Health } }
                    PasswordImportResultV5(
                        report = route.report,
                        fileState = route.fileState,
                        healthIssues = healthIssues,
                        onDeleteFile = { deleteExport(route) },
                        onCheck = onCheck,
                        onDone = { back(route) },
                        conflictState = route.conflictState,
                        onUseFilePasswords = { useFilePasswords(route) },
                    )
                }
                // V24: the v5 check runs the leak check only when asked, never on opening.
                PasswordsRoute.Health -> {
                    PasswordHealthV5(
                        logins = logins,
                        breaches = breaches,
                        unchecked = remember(logins, model.leakAnswers) { LeakAnswers.unchecked(logins, model.leakAnswers) },
                        leakCheck = model.leakStatus,
                        leakProgress = model.leakProgress,
                        checkedAt = model.leakCheckedAt,
                        onCheckLeaks = { checkLeaks(logins) },
                        onStopLeakCheck = ::stopLeakCheck,
                        onFinding = { finding -> use { model.route = PasswordsRoute.HealthFinding(finding.loginId, finding.kind) } },
                        onBack = { back(route) },
                    )
                }
                is PasswordsRoute.HealthFinding -> PasswordFindingV5(
                    logins = logins,
                    breaches = breaches,
                    loginId = route.id,
                    kind = route.kind,
                    onChange = { login -> use { openChangePassword(login.origin) } },
                    onOpenLogin = { login -> use { model.route = PasswordsRoute.Detail(login.id) } },
                    onBack = { back(route) },
                    // A page on its way out (the vault just locked) has no logins: it must not steer.
                    onGone = { if (model.route == route) model.route = PasswordsRoute.Health },
                )
                is PasswordsRoute.Detail -> {
                    val login = logins.firstOrNull { it.id == route.id }
                    if (login == null) {
                        LaunchedEffect(route) { if (model.route == route) model.route = PasswordsRoute.Logins }
                    } else {
                        PasswordDetailV5(
                            login = login,
                            onCopyUsername = { use { copy(login.username) } },
                            onCopyPassword = { use { copy(login.password) } },
                            onEdit = { use { model.route = PasswordsRoute.Edit(login.id) } },
                            onDelete = { delete(login.id) },
                            onBack = { back(route) },
                            onCopyCode = { code -> use { copy(code) } },
                            onSetTotp = { input -> setTotp(login.id, input) },
                            onRemoveTotp = { writeTotp(login.id, null) },
                            onOpenSite = { use { openSite(login.origin) } },
                        )
                    }
                }
                is PasswordsRoute.Edit -> {
                    PasswordEditV5(
                        initial = route.id?.let { id -> logins.firstOrNull { it.id == id } },
                        error = route.error,
                        busy = model.busy,
                        onSave = { site, username, password, note -> save(route, site, username, password, note) },
                        onBack = { back(route) },
                    )
                }
            }
        }
    }

    /** The vault opening or closing gets its own moment; every other step cross-fades. */
    private fun transitionBetween(from: PasswordsRoute, to: PasswordsRoute): PasswordsTransition = when {
        !from.needsOpenVault && to.needsOpenVault -> PasswordsTransition.Unlock
        from.needsOpenVault && to == PasswordsRoute.Locked -> PasswordsTransition.Lock
        else -> PasswordsTransition.Step
    }

    private fun back(route: PasswordsRoute) {
        if (model.busy) return
        model.message = null
        model.route = when (route) {
            is PasswordsRoute.Phrase, is PasswordsRoute.Confirm -> PasswordsRoute.Intro
            is PasswordsRoute.Recover -> PasswordsRoute.Locked
            is PasswordsRoute.Detail -> PasswordsRoute.Logins
            PasswordsRoute.Health -> PasswordsRoute.Logins
            is PasswordsRoute.HealthFinding -> PasswordsRoute.Health
            PasswordsRoute.Import -> if (model.launchedForImport) {
                finish()
                return
            } else if (CredentialVaultSession.isOpen(vault)) {
                PasswordsRoute.Logins
            } else {
                PasswordsRoute.Locked
            }
            is PasswordsRoute.ImportGuide -> PasswordsRoute.Import
            // Bookmarks alone, or no open vault: nothing to show here, back to where the user came from.
            is PasswordsRoute.ImportDone -> if (CredentialVaultSession.isOpen(vault) && (route.report.hadPasswords || !model.launchedForImport)) {
                PasswordsRoute.Logins
            } else {
                finish()
                return
            }
            is PasswordsRoute.Edit -> route.id?.let(PasswordsRoute::Detail) ?: PasswordsRoute.Logins
            PasswordsRoute.Intro, PasswordsRoute.Locked -> model.pendingImport?.let { pending ->
                // Passwords waited for the vault; going back drops them and returns to their steps.
                model.pendingImport = null
                PasswordsRoute.ImportGuide(pending.source)
            } ?: run {
                finish()
                return
            }
            PasswordsRoute.Logins -> {
                finish()
                return
            }
        }
    }

    /** Asks Pwned Passwords which passwords leaked, sending only a hash prefix for each (V24 port). */
    private fun checkLeaks(logins: List<VaultLogin>) {
        if (model.leakStatus == LeakCheckStatus.Checking) return
        // Only the model and the check go into the coroutine: it may outlive this activity.
        val state = model
        val check = passwordCheck
        state.statusBeforeCheck = state.leakStatus
        state.leakStatus = LeakCheckStatus.Checking
        state.leakProgress = 0f
        state.leakJob = state.viewModelScope.launch {
            val result = check.checkLeaks(logins) { progress -> state.leakProgress = progress.fraction }
            state.leakJob = null
            if (state.leakStatus != LeakCheckStatus.Checking) return@launch
            // Merged, not replaced: a prefix without an answer this time keeps the answer it had.
            state.leakAnswers = LeakAnswers.record(state.leakAnswers, logins, result)
            state.leakStatus = if (result.complete) LeakCheckStatus.Done else LeakCheckStatus.Failed
            if (result.complete) state.leakCheckedAt = System.currentTimeMillis()
        }
    }

    /** «Stop»: nothing of the stopped check is kept; the page is as it was before it. */
    private fun stopLeakCheck() {
        model.leakJob?.cancel()
        model.leakJob = null
        if (model.leakStatus == LeakCheckStatus.Checking) model.leakStatus = model.statusBeforeCheck
    }

    /** The site's own change-password page in Vola, or the site's start page when it has none. */
    private fun openChangePassword(origin: String) {
        if (model.busy) return
        model.busy = true
        lifecycleScope.launch {
            val target = try {
                withContext(Dispatchers.IO) { ChangePasswordPage.resolve(origin) }
            } finally {
                model.busy = false
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).setPackage(packageName)
            runCatching { startActivity(intent) }
        }
    }

    /** The login's site in a Vola tab; the passwords stay where they are behind it. */
    private fun openSite(origin: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(origin)).setPackage(packageName)
        runCatching { startActivity(intent) }
    }

    private fun refreshSystemAutofillState() {
        val manager = getSystemService(AutofillManager::class.java)
        model.systemAutofillSupported = manager?.isAutofillSupported == true
        model.systemAutofillEnabled = manager?.hasEnabledAutofillServices() == true
    }

    private fun openSystemAutofillSettings() = use {
        val manager = getSystemService(AutofillManager::class.java)
        if (manager == null || !manager.isAutofillSupported) return@use
        val intent = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).apply {
            data = Uri.parse("package:$packageName")
        }
        model.releaseAutofillSettingsFlow()
        val endHistory = BrowsingHistoryLifecycle.beginTransientExternalFlow()
        val endVault = CredentialVaultSession.beginExternalFlow()
        model.autofillSettingsFlowEnd = {
            endVault()
            endHistory()
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            model.releaseAutofillSettingsFlow()
            Toast.makeText(this, R.string.passwords_system_autofill_unavailable, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            model.releaseAutofillSettingsFlow()
            Toast.makeText(this, R.string.passwords_system_autofill_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /** Runs a screen action on the open vault and keeps it open for another five minutes. */
    private inline fun use(action: () -> Unit) {
        if (!CredentialVaultSession.isOpen(vault)) {
            model.route = PasswordsRoute.Locked
            return
        }
        CredentialVaultSession.touch(vault)
        action()
    }

    private fun startSetup() {
        if (!VaultBiometricPromptRunner.canAuthenticate(this)) {
            model.message = R.string.passwords_no_screen_lock
            return
        }
        val wordlist = AndroidCredentialVault.wordlist(this) ?: run {
            model.message = R.string.passwords_failed
            return
        }
        model.message = null
        model.route = PasswordsRoute.Phrase(RecoveryPhrase.generate(wordlist, random))
    }

    private fun confirm(route: PasswordsRoute.Confirm, answers: List<String>) {
        if (!PasswordsRules.confirms(route.phrase, route.positions, answers)) {
            model.route = route.copy(wrong = true)
            return
        }
        VaultBiometricPromptRunner.authenticateForCreate(
            activity = this,
            isClosed = { isDestroyed || isFinishing },
            onWrapperReady = { deviceWrapper ->
                runBusy {
                    val recovery = RecoveryPhraseKeyWrapper(route.phrase, random)
                    // The device/biometric slot comes first: CryptoObject / short auth window.
                    val result = withContext(Dispatchers.Default) {
                        vault.create(listOf(deviceWrapper, recovery)).also { recovery.forget() }
                    }
                    when (result) {
                        VaultOpenResult.Opened -> opened()
                        VaultOpenResult.AlreadyExists -> model.route = PasswordsRoute.Locked
                        else -> {
                            model.message = R.string.passwords_failed
                            model.route = PasswordsRoute.Intro
                        }
                    }
                }
            },
            onNoScreenLock = { model.message = R.string.passwords_no_screen_lock },
            onError = { text -> text?.let { model.message = it } },
        )
    }

    private fun unlock() {
        if (model.busy) return
        lifecycleScope.launch {
            val (slotTypes, biometricPayload, deviceKeyAllowsBiometric) = withContext(Dispatchers.IO) {
                val slots = vault.slotTypes()
                val bio = vault.slotPayload(VaultSlotType.BIOMETRIC)
                val allowsBio = if (
                    VaultSlotType.DEVICE in slots && VaultSlotType.BIOMETRIC !in slots
                ) {
                    KeystoreVaultKeyWrapper().allowsStrongBiometricAuth()
                } else {
                    false
                }
                Triple(slots, bio, allowsBio)
            }
            if (!vault.exists) {
                model.route = PasswordsRoute.Intro
                return@launch
            }
            VaultBiometricPromptRunner.authenticateForUnlock(
                activity = this@PasswordsActivity,
                slotTypes = slotTypes,
                biometricSlotPayload = biometricPayload,
                deviceKeyAllowsBiometric = deviceKeyAllowsBiometric,
                isClosed = { isDestroyed || isFinishing },
                onWrapperReady = { wrapper -> runUnlockAttempt(wrapper, retriedDeviceCredential = false) },
                onNoScreenLock = { model.message = R.string.passwords_no_screen_lock },
                onKeyLostOrRefused = { outcome ->
                    if (outcome == VaultOpenResult.Refused || outcome == VaultOpenResult.NoSlot) {
                        model.deviceKeyLost = true
                        model.message = R.string.passwords_device_key_lost
                    } else {
                        model.message = R.string.passwords_failed
                    }
                },
                onError = { text -> text?.let { model.message = it } },
            )
        }
    }

    private fun runUnlockAttempt(wrapper: VaultKeyWrapper, retriedDeviceCredential: Boolean) {
        runBusy {
            model.unlocking = true
            val result = try {
                withContext(Dispatchers.IO) { vault.unlock(wrapper) }
            } finally {
                model.unlocking = false
            }
            val (_, deviceAvailable) = VaultBiometricPromptRunner.availability(this@PasswordsActivity)
            if (
                !isDestroyed &&
                !isFinishing &&
                VaultAuthPlanner.shouldRetryWithDeviceCredential(
                    outcome = result,
                    usedWrapperSlotType = wrapper.slotType,
                    alreadyRetried = retriedDeviceCredential,
                    deviceCredentialAvailable = deviceAvailable,
                )
            ) {
                VaultBiometricPromptRunner.authenticateForDeviceCredentialRetry(
                    activity = this@PasswordsActivity,
                    isClosed = { isDestroyed || isFinishing },
                    onWrapperReady = { retryWrapper ->
                        runUnlockAttempt(retryWrapper, retriedDeviceCredential = true)
                    },
                    onNoScreenLock = { model.message = R.string.passwords_no_screen_lock },
                    onError = { text -> text?.let { model.message = it } },
                )
                return@runBusy
            }
            when (result) {
                VaultOpenResult.Opened -> opened()
                VaultOpenResult.Refused, VaultOpenResult.NoSlot -> {
                    model.deviceKeyLost = true
                    model.message = R.string.passwords_device_key_lost
                }
                VaultOpenResult.Missing -> model.route = PasswordsRoute.Intro
                // Locked or erased while it opened: the screen already shows that.
                VaultOpenResult.Superseded -> Unit
                else -> model.message = R.string.passwords_failed
            }
        }
    }

    private fun recover(input: String) {
        val wordlist = AndroidCredentialVault.wordlist(this)
        val phrase = wordlist?.let { RecoveryPhrase.normalize(input, it) } ?: run {
            model.route = PasswordsRoute.Recover(wrong = true)
            return
        }
        runBusy {
            val recovery = RecoveryPhraseKeyWrapper(phrase, random)
            val result = withContext(Dispatchers.Default) { vault.unlock(recovery).also { recovery.forget() } }
            when (result) {
                VaultOpenResult.Opened -> {
                    opened()
                    if (model.deviceKeyLost) rebindDevice()
                }
                VaultOpenResult.Refused -> model.route = PasswordsRoute.Recover(wrong = true)
                VaultOpenResult.Superseded -> Unit
                else -> model.message = R.string.passwords_failed
            }
        }
    }

    /** After the phrase opened the vault, a fresh device/biometric key replaces the lost one. */
    private fun rebindDevice() {
        if (!VaultBiometricPromptRunner.canAuthenticate(this)) return
        val state = model
        val vaultRef = vault
        VaultBiometricPromptRunner.authenticateForCreate(
            activity = this,
            isClosed = { isDestroyed || isFinishing },
            onWrapperReady = { wrapper ->
                state.viewModelScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        if (wrapper.slotType == VaultSlotType.BIOMETRIC) {
                            vaultRef.replaceSlot(wrapper, removeSlotTypes = setOf(VaultSlotType.DEVICE)).also {
                                if (it == VaultOpenResult.Opened) KeystoreVaultKeyWrapper().deleteKey()
                            }
                        } else {
                            KeystoreVaultKeyWrapper().deleteKey()
                            vaultRef.replaceSlot(wrapper, removeSlotTypes = setOf(VaultSlotType.BIOMETRIC)).also {
                                if (it == VaultOpenResult.Opened) KeystoreBiometricKeyWrapper().deleteKey()
                            }
                        }
                    }
                    if (result == VaultOpenResult.Opened) state.deviceKeyLost = false
                }
            },
            onNoScreenLock = {},
            onError = { text ->
                text?.let { Toast.makeText(this@PasswordsActivity, it, Toast.LENGTH_LONG).show() }
            },
        )
    }

    private fun opened() {
        CredentialVaultSession.touch(vault)
        if (!isDestroyed) runCatching { window.decorView.performV5Haptic(V5Haptic.Confirm) }
        model.message = null
        model.revision++
        val pending = model.pendingImport
        model.pendingImport = null
        model.route = pending?.let { PasswordsRoute.ImportGuide(it.source) } ?: PasswordsRoute.Logins
        model.resumeImport = pending
    }

    /** Opens the system file picker for exports; what it may show is kept to text, HTML and JSON. */
    private fun pickExport(source: PasswordImportSource) {
        if (model.busy) return
        model.importSource = source
        runCatching { exportPicker.launch(EXPORT_TYPES) }
    }

    private fun importFrom(files: List<Uri>) {
        if (files.isEmpty() || model.busy) return
        val source = model.importSource
        if (CredentialVaultSession.isOpen(vault)) CredentialVaultSession.touch(vault)
        runBusy {
            when (val outcome = withContext(Dispatchers.IO) { importFiles(files, source) }) {
                is ImportOutcome.Done -> model.route = outcome.route
                is ImportOutcome.NeedsVault -> {
                    model.pendingImport = PendingImport(source, outcome.passwordFiles)
                    // Bookmarks came in already; the line says only the passwords wait (FR-06).
                    if (outcome.bookmarksImported) model.message = R.string.passwords_import_bookmarks_moved
                    model.route = if (vault.exists) PasswordsRoute.Locked else PasswordsRoute.Intro
                }
            }
            model.revision++
        }
    }

    private sealed interface ImportOutcome {
        data class Done(val route: PasswordsRoute) : ImportOutcome

        /** Passwords are among the files and the vault is not open yet. */
        /** Passwords wait for the vault; bookmarks need none and were moved already. */
        data class NeedsVault(val passwordFiles: List<Uri>, val bookmarksImported: Boolean) : ImportOutcome
    }

    /**
     * Reads [files], tells bookmark exports (HTML) from password exports, and brings both in:
     * bookmarks into favorites, passwords into the vault in one write.
     */
    private fun importFiles(files: List<Uri>, source: PasswordImportSource): ImportOutcome {
        val now = System.currentTimeMillis()
        var problem: PasswordImportProblem? = null
        val loaded = files.mapNotNull { uri ->
            when (val file = PasswordImportFiles.read(contentResolver, uri)) {
                is PasswordImportFile.Loaded -> uri to file
                PasswordImportFile.TooLarge -> null.also { problem = problem ?: PasswordImportProblem.TooLarge }
                PasswordImportFile.NotText -> null.also { problem = problem ?: PasswordImportProblem.NotText }
                PasswordImportFile.Unreadable -> null.also { problem = problem ?: PasswordImportProblem.Unreadable }
            }
        }
        val favorites = ArrayList<FavoriteEntry>()
        var bookmarkFiles = 0
        val passwordFiles = ArrayList<Uri>()
        val logins = ArrayList<ImportedLogin>()
        var passwordsSkipped = 0
        for ((uri, file) in loaded) {
            val bookmarks = FavoriteBookmarkImportRules.parse(file.text, now)
            if (bookmarks is FavoriteBookmarkParseResult.Parsed) {
                bookmarkFiles++
                favorites += bookmarks.favorites
                continue
            }
            when (val parsed = PasswordImportRules.parse(file.text, PasswordsRules::manualOrigin)) {
                is PasswordImportParse.Read -> {
                    passwordFiles += uri
                    logins += parsed.logins
                    passwordsSkipped += parsed.skipped
                }
                PasswordImportParse.Encrypted -> problem = problem ?: PasswordImportProblem.Encrypted
                PasswordImportParse.NotAnExport -> problem = problem ?: PasswordImportProblem.NotAnExport
                PasswordImportParse.TooLarge -> problem = problem ?: PasswordImportProblem.TooLarge
            }
        }
        val sessionStore = if (favorites.isNotEmpty()) BrowserSessionStore.getInstance(this) else null
        val writableFavoritesProfileId = sessionStore?.let(::resolveWritableFavoritesProfileId)
        if (logins.isNotEmpty() && !vault.isUnlocked) {
            // Without a screen lock there is no vault at all: bookmarks must not wait for one too,
            // but never bypass a locked or synced remote profile.
            val moved = favorites.isNotEmpty() &&
                sessionStore != null &&
                writableFavoritesProfileId != null &&
                (sessionStore.mergeImportedFavoritesCommitted(favorites, profileId = writableFavoritesProfileId)?.importedCount ?: 0) > 0
            if (moved) FavoriteLibrarySignal.markChanged()
            return ImportOutcome.NeedsVault(passwordFiles, bookmarksImported = moved)
        }
        fun problem(fallback: PasswordImportProblem) =
            ImportOutcome.Done(PasswordsRoute.ImportGuide(source, problem ?: fallback))
        if (logins.isEmpty() && favorites.isEmpty()) return problem(PasswordImportProblem.NoLogins)

        val bookmarksBlockedByProfile = favorites.isNotEmpty() && writableFavoritesProfileId == null
        val merged = if (favorites.isEmpty() || writableFavoritesProfileId == null || sessionStore == null) {
            null
        } else {
            sessionStore.mergeImportedFavoritesCommitted(favorites, profileId = writableFavoritesProfileId)
        }
        if (merged != null && merged.importedCount > 0) FavoriteLibrarySignal.markChanged()
        val summary = if (logins.isEmpty()) {
            null
        } else {
            (vault.importLogins(logins, now) as? VaultImportResult.Imported)?.summary
        }
        val passwordsFailed = logins.isNotEmpty() && summary == null
        val bookmarksFailed = favorites.isNotEmpty() && merged == null
        if ((passwordsFailed || logins.isEmpty()) && (bookmarksFailed || favorites.isEmpty())) {
            val fallback = if (logins.isEmpty() && bookmarksBlockedByProfile) {
                PasswordImportProblem.ProfileUnavailable
            } else {
                PasswordImportProblem.Failed
            }
            return problem(fallback)
        }
        val shown = loaded.filter { (uri, _) -> uri in passwordFiles }.ifEmpty { loaded }.map { it.second }
        val report = PasswordImportReport(
            fileName = shown.mapNotNull(PasswordImportFile.Loaded::name).joinToString(", ").ifEmpty { null },
            fileSizeBytes = shown.sumOf(PasswordImportFile.Loaded::sizeBytes),
            added = summary?.added ?: 0,
            duplicates = summary?.duplicates ?: 0,
            skipped = passwordsSkipped + (summary?.rejected ?: 0),
            withTotp = summary?.withTotp ?: 0,
            addedIds = summary?.addedIds.orEmpty(),
            hadPasswords = summary != null,
            bookmarks = merged?.importedCount ?: 0,
            bookmarksSkipped = merged?.skippedCount ?: if (bookmarksBlockedByProfile) favorites.size else 0,
            bookmarksLimitReached = merged?.limitReached == true,
            conflicts = summary?.conflicts.orEmpty(),
            full = summary?.full ?: 0,
        )
        return ImportOutcome.Done(PasswordsRoute.ImportDone(report, passwordFiles))
    }

    private fun resolveWritableFavoritesProfileId(store: BrowserSessionStore): String? {
        val (profiles, activeProfileId) = store.loadProfiles()
        return ProfileProtectionRules.writableFavoritesProfileId(
            profiles = profiles,
            profilesEnabled = store.loadProfilesEnabled(),
            activeProfileId = activeProfileId,
            isUnlocked = ProfileProtectionSession::isUnlocked,
        )
    }

    /** The user takes the file's passwords for the logins Vola kept its own for (E18-04). */
    private fun useFilePasswords(route: PasswordsRoute.ImportDone) = use {
        if (route.conflictState == PasswordImportConflictState.Replacing) return@use
        val state = model
        val vaultRef = vault
        val conflicts = route.report.conflicts
        state.route = route.copy(conflictState = PasswordImportConflictState.Replacing)
        state.viewModelScope.launch {
            var replaced = false
            try {
                val now = System.currentTimeMillis()
                replaced = withContext(Dispatchers.IO) { vaultRef.replacePasswords(conflicts, now) }
                if (replaced) state.revision++
            } finally {
                val current = state.route as? PasswordsRoute.ImportDone
                if (current != null && current.conflictState == PasswordImportConflictState.Replacing) {
                    state.route = current.copy(
                        conflictState = if (replaced) {
                            PasswordImportConflictState.Replaced
                        } else {
                            PasswordImportConflictState.Failed
                        },
                    )
                }
            }
        }
    }

    private fun deleteExport(route: PasswordsRoute.ImportDone) {
        if (route.fileState != PasswordImportFileState.Present) return
        val state = model
        val resolver = applicationContext.contentResolver
        val files = route.files
        state.route = route.copy(fileState = PasswordImportFileState.Deleting)
        state.viewModelScope.launch {
            var deleted = false
            try {
                deleted = withContext(Dispatchers.IO) {
                    files.map { file -> PasswordImportFiles.delete(resolver, file) }.all { it }
                }
            } finally {
                val current = state.route as? PasswordsRoute.ImportDone
                if (current != null && current.fileState == PasswordImportFileState.Deleting) {
                    state.route = current.copy(
                        fileState = if (deleted) {
                            PasswordImportFileState.Deleted
                        } else {
                            PasswordImportFileState.DeleteFailed
                        },
                    )
                }
            }
        }
    }

    /**
     * Deletes the vault, its login index and the device key: the way out when the key and the phrase
     * are both lost, or when the user goes back to the system password manager. Requires screen-lock
     * confirmation whenever the device is secured (`KeyguardManager.isDeviceSecure`); fails closed
     * if authentication is unavailable on a secured device.
     */
    private fun eraseVault() {
        if (model.busy) return
        when (val decision = reauthDecision(VaultReauthAction.Erase)) {
            is VaultReauthDecision.RequireAuth -> authenticate(decision.authenticators, ::erase)
            VaultReauthDecision.AllowWithoutAuth -> erase()
            is VaultReauthDecision.Deny -> showAuthMessage(decision.messageResId)
        }
    }

    private fun erase() = runBusy {
        val erased = withContext(Dispatchers.IO) {
            vault.destroy().also { done ->
                if (done) {
                    KeystoreVaultKeyWrapper().deleteKey()
                    KeystoreBiometricKeyWrapper().deleteKey()
                }
            }
        }
        if (erased) {
            CredentialVaultSession.lockNow()
            model.deviceKeyLost = false
            model.pendingImport = null
            model.leakStatus = LeakCheckStatus.Off
            model.leakAnswers = emptyMap()
            model.message = null
            model.revision++
            model.route = PasswordsRoute.Intro
        } else {
            model.message = R.string.passwords_failed
        }
    }

    /**
     * «Export passwords»: always requires interactive authentication (strong biometrics or device
     * credential, falling back to device credential during biometric lockout) and fails closed if
     * authentication is unavailable.
     */
    private fun startExport() = use {
        if (model.busy) return@use
        val pick = {
            if (!isDestroyed && !isFinishing && CredentialVaultSession.isOpen(vault)) {
                CredentialVaultSession.touch(vault)
                runCatching { exportTarget.launch(PasswordExportRules.FILE_NAME) }
            }
        }
        when (val decision = reauthDecision(VaultReauthAction.Export)) {
            is VaultReauthDecision.RequireAuth -> authenticate(decision.authenticators) { pick() }
            VaultReauthDecision.AllowWithoutAuth,
            is VaultReauthDecision.Deny -> {
                val messageRes = (decision as? VaultReauthDecision.Deny)?.messageResId
                    ?: R.string.passwords_no_screen_lock
                showAuthMessage(messageRes)
            }
        }
    }

    private fun exportTo(target: Uri) {
        // The picker may outlast the five minutes: a vault that locked meanwhile writes nothing.
        if (!CredentialVaultSession.isOpen(vault)) {
            deleteExportTargetQuietly(target)
            model.route = PasswordsRoute.Locked
            return
        }
        if (model.busy) {
            deleteExportTargetQuietly(target)
            return
        }
        CredentialVaultSession.touch(vault)
        val logins = vault.allLogins()
        val appContext = applicationContext
        val resolver = appContext.contentResolver
        runBusy {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    val csv = PasswordExportRules.csv(logins) { login -> PasswordsRules.displaySite(login.origin) }
                    resolver.openOutputStream(target, "wt")?.use { output ->
                        output.write(csv.toByteArray(Charsets.UTF_8))
                        output.flush()
                        true
                    } ?: false
                }.getOrDefault(false)
            }
            if (!written) withContext(Dispatchers.IO) { deleteExportTargetQuietly(target) }
            val text = if (written) {
                appContext.resources.getQuantityString(R.plurals.passwords_exported, logins.size, logins.size)
            } else {
                appContext.getString(R.string.passwords_export_failed)
            }
            Toast.makeText(appContext, text, Toast.LENGTH_LONG).show()
        }
    }

    private fun deleteExportTargetQuietly(target: Uri) {
        val resolver = applicationContext.contentResolver
        runCatching { DocumentsContract.deleteDocument(resolver, target) }
            .onFailure { runCatching { resolver.delete(target, null, null) } }
    }

    private fun lockNow() {
        model.leakJob?.cancel()
        model.leakJob = null
        model.leakStatus = LeakCheckStatus.Off
        model.leakAnswers = emptyMap()
        model.pendingImport = null
        model.resumeImport = null
        CredentialVaultSession.lockNow()
        SensitiveClipboard.clearIfExpired(this)
        model.route = PasswordsRoute.Locked
    }

    private fun copy(text: String) {
        SensitiveClipboard.copy(this, text)
        // Android 13 and later show their own «Copied» confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.passwords_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun delete(id: String) = use {
        val appContext = applicationContext
        runBusy {
            if (withContext(Dispatchers.IO) { vault.delete(id) }) {
                model.revision++
                model.route = PasswordsRoute.Logins
            } else {
                Toast.makeText(appContext, R.string.passwords_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Keeps the 2FA key in [input] for the login; false when it is not one, so the dialog stays. */
    private fun setTotp(id: String, input: String): Boolean {
        val config = TotpRules.parse(input) ?: return false
        writeTotp(id, TotpRules.canonical(config))
        return true
    }

    private fun writeTotp(id: String, totp: String?) = use {
        val appContext = applicationContext
        runBusy {
            val now = System.currentTimeMillis()
            if (!withContext(Dispatchers.IO) { vault.setTotp(id, totp, now) }) {
                Toast.makeText(appContext, R.string.passwords_failed, Toast.LENGTH_SHORT).show()
            }
            model.revision++
        }
    }

    private fun save(route: PasswordsRoute.Edit, site: String, username: String, password: String, note: String) = use {
        val origin = PasswordsRules.manualOrigin(site)
        when {
            origin == null -> model.route = route.copy(error = PasswordEditError.SiteInvalid)
            password.isEmpty() -> model.route = route.copy(error = PasswordEditError.PasswordRequired)
            else -> {
                val existing = route.id?.let { id -> vault.allLogins().firstOrNull { it.id == id } }
                val draft = VaultLoginDraft(origin, null, existing?.httpRealm, username.trim(), password)
                // Adding by hand never overwrites a saved login: the user edits that one instead.
                val clash = route.id == null && vault.loginsFor(origin).any { it.username == draft.username && it.httpRealm == null }
                if (clash) {
                    model.route = route.copy(error = PasswordEditError.Duplicate)
                    return@use
                }
                runBusy {
                    val now = System.currentTimeMillis()
                    val cleanNote = CredentialVaultRules.cleanNote(note)
                    val result = withContext(Dispatchers.IO) {
                        val saved = if (route.id == null) vault.save(draft, now) else vault.update(route.id, draft, now)
                        // The note is the user's, not the page's: it is kept apart from what a site may save.
                        val id = when (saved) {
                            is VaultSaveResult.Added -> saved.login.id
                            is VaultSaveResult.Updated -> saved.login.id
                            is VaultSaveResult.Unchanged -> saved.login.id
                            else -> null
                        }
                        if (id != null && !vault.setNote(id, cleanNote, now)) VaultSaveResult.Failed else saved
                    }
                    model.route = when (result) {
                        is VaultSaveResult.Added -> PasswordsRoute.Detail(result.login.id)
                        is VaultSaveResult.Updated -> PasswordsRoute.Detail(result.login.id)
                        is VaultSaveResult.Unchanged -> PasswordsRoute.Detail(result.login.id)
                        VaultSaveResult.Locked -> PasswordsRoute.Locked
                        VaultSaveResult.Rejected -> route.copy(
                            error = if (route.id != null) PasswordEditError.Duplicate else PasswordEditError.Failed,
                        )
                        VaultSaveResult.Failed -> route.copy(error = PasswordEditError.Failed)
                    }
                    model.revision++
                }
            }
        }
    }

    private fun runBusy(block: suspend () -> Unit) {
        val state = model
        if (state.busy) return
        state.busy = true
        state.viewModelScope.launch {
            try {
                block()
            } finally {
                state.busy = false
            }
        }
    }

    private fun reauthDecision(action: VaultReauthAction): VaultReauthDecision {
        val manager = BiometricManager.from(this)
        val isDeviceSecure = getSystemService(KeyguardManager::class.java)?.isDeviceSecure ?: true
        return VaultReauthPolicy.decide(
            action = action,
            isDeviceSecure = isDeviceSecure,
            combinedAuthStatus = manager.canAuthenticate(VaultReauthPolicy.COMBINED_AUTHENTICATORS),
            deviceCredentialStatus = manager.canAuthenticate(VaultReauthPolicy.DEVICE_CREDENTIAL_ONLY),
        )
    }

    private fun showAuthMessage(messageResId: Int) {
        when (model.route) {
            PasswordsRoute.Locked, PasswordsRoute.Intro -> model.message = messageResId
            else -> Toast.makeText(this, messageResId, Toast.LENGTH_LONG).show()
        }
    }

    private fun authenticate(authenticators: Int, onSuccess: () -> Unit) {
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) return
        val endHistory = BrowsingHistoryLifecycle.beginTransientExternalFlow()
        val endVault = CredentialVaultSession.beginExternalFlow()
        var released = false
        var observer: DefaultLifecycleObserver? = null
        val release = {
            if (!released) {
                released = true
                observer?.let(lifecycle::removeObserver)
                endVault()
                endHistory()
            }
        }
        observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                release()
            }
        }
        lifecycle.addObserver(observer)
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    release()
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    release()
                    val text = PasswordsRules.authenticationError(errorCode) ?: return
                    // The lock and intro pages show the line; on the others (export, say) a toast does.
                    showAuthMessage(text)
                }
            },
        )
        runCatching {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(getString(R.string.passwords_prompt_title))
                    .setSubtitle(getString(R.string.passwords_prompt_subtitle))
                    .setAllowedAuthenticators(authenticators)
                    .build(),
            )
        }.onFailure {
            release()
            showAuthMessage(R.string.passwords_failed)
        }
    }

    private companion object {
        /** CSV and HTML come as text of one kind or another, Bitwarden's export as JSON; some providers know neither. */
        val EXPORT_TYPES = arrayOf(
            "text/*",
            "application/json",
            "application/xhtml+xml",
            "application/octet-stream",
            "application/vnd.ms-excel",
        )
    }
}
