package dev.sk2andy.materialbrowser.shared.browser

interface BrowserEngineSessionPort {
    val tabId: String

    fun execute(command: BrowserEngineCommand)
}

enum class BrowserEngineCommandType {
    Load,
    ReplaceHistory,
    RetryFailedPage,
    Back,
    Forward,
    Reload,
    Stop,
    Close,
}

data class BrowserEngineCommand(
    val type: BrowserEngineCommandType,
    val address: String?,
) {
    init {
        val requiresAddress = type == BrowserEngineCommandType.Load ||
            type == BrowserEngineCommandType.ReplaceHistory ||
            type == BrowserEngineCommandType.RetryFailedPage
        require(requiresAddress == (address != null))
    }
}

object BrowserEngineCommands {
    fun load(address: String): BrowserEngineCommand = BrowserEngineCommand(
        type = BrowserEngineCommandType.Load,
        address = address,
    )

    fun replaceHistory(address: String): BrowserEngineCommand = BrowserEngineCommand(
        type = BrowserEngineCommandType.ReplaceHistory,
        address = address,
    )

    fun retryFailedPage(address: String): BrowserEngineCommand = BrowserEngineCommand(
        type = BrowserEngineCommandType.RetryFailedPage,
        address = address,
    )

    fun back(): BrowserEngineCommand = withoutAddress(BrowserEngineCommandType.Back)

    fun forward(): BrowserEngineCommand = withoutAddress(BrowserEngineCommandType.Forward)

    fun reload(): BrowserEngineCommand = withoutAddress(BrowserEngineCommandType.Reload)

    fun stop(): BrowserEngineCommand = withoutAddress(BrowserEngineCommandType.Stop)

    fun close(): BrowserEngineCommand = withoutAddress(BrowserEngineCommandType.Close)

    private fun withoutAddress(type: BrowserEngineCommandType): BrowserEngineCommand =
        BrowserEngineCommand(type = type, address = null)
}

enum class BrowserEngineEventType {
    NavigationStarted,
    NavigationCommitted,
    NavigationFailed,
    StateChanged,
    Crashed,
    Closed,
}

enum class BrowserEngineFailureKind {
    Offline,
    UnknownHost,

    /** The site's certificate or encryption failed, so the connection can't be trusted. */
    InsecureConnection,
    Other,

    /**
     * HTTPS-only mode found no working HTTPS, and the engine shows its own warning page in place
     * of the site, with the choice to continue over HTTP. The browser must not cover that page.
     */
    HttpsOnly,

    /**
     * The site's certificate failed and the engine shows its own warning page in place of the
     * site: why, the way back and the choice to open the site anyway for this session. The
     * browser must not cover that page.
     */
    CertificateWarning,

    /**
     * The engine's own reputation check (Safe Browsing) stopped the load as phishing or malware.
     * The failure description holds the stopped address; the browser shows its dangerous-site page.
     */
    DangerousSite,
}

data class BrowserEngineEvent(
    val tabId: String,
    val type: BrowserEngineEventType,
    val address: String?,
    val title: String?,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val failureDescription: String?,
    val isLoading: Boolean? = null,
    val httpStatusCode: Int? = null,
    val failureKind: BrowserEngineFailureKind? = null,
)
