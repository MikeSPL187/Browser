package dev.sk2andy.materialbrowser.browser.systemwebview

import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import java.io.File
import java.util.UUID

data class PrivateProfileCleanupResult(
    val deletedDirectories: List<String>,
    val remainingDirectories: List<String>,
)

sealed interface WebViewProfileAssignment {
    val storageKey: String

    data object Default : WebViewProfileAssignment {
        override val storageKey = DEFAULT_STORAGE_KEY
    }

    data class Incognito(val profileName: String) : WebViewProfileAssignment {
        override val storageKey = profileName
    }

    data class Isolated(val profileName: String) : WebViewProfileAssignment {
        override val storageKey = profileName
    }
}

object WebViewProfileRules {
    fun effectiveIsolationEnabled(requested: Boolean, multiProfileSupported: Boolean): Boolean =
        requested && multiProfileSupported

    fun assignment(
        tab: BrowserTab,
        profiles: List<BrowserProfile>,
        multiProfileSupported: Boolean,
        privateGeneration: String = "test",
    ): WebViewProfileAssignment {
        if (!multiProfileSupported) return WebViewProfileAssignment.Default
        if (tab.isIncognito) {
            return WebViewProfileAssignment.Incognito(privateProfileName(privateGeneration, tab.profileId))
        }
        val profile = profiles.firstOrNull { it.id == tab.profileId }
        return if (profile?.isolationEnabled == true) {
            WebViewProfileAssignment.Isolated(isolatedProfileName(profile.id))
        } else {
            WebViewProfileAssignment.Default
        }
    }

    fun isolatedProfileName(profileId: String): String {
        require(profileId.isNotBlank())
        return ISOLATED_PROFILE_PREFIX + hex(profileId)
    }

    fun isManagedIsolatedProfileName(profileName: String): Boolean =
        profileName.startsWith(ISOLATED_PROFILE_PREFIX)

    /**
     * A fresh generation for private WebView storage. Every clear moves to a new one, so a profile
     * WebView refused to delete is never handed to the next private session.
     */
    fun newPrivateGeneration(): String = UUID.randomUUID().toString().replace("-", "")

    /**
     * Private storage of one workspace in one generation, as Gecko keeps `private:<profileId>`:
     * private tabs of different workspaces never share cookies or site data. The workspace ID is
     * hex-encoded, so the name stays within WebView's profile-name characters and is injective.
     */
    fun privateProfileName(generation: String, profileId: String): String {
        require(generation.isNotBlank() && generation.all { it.isLetterOrDigit() })
        return "$INCOGNITO_WEBVIEW_PROFILE_PREFIX${generation}_${hex(profileId)}"
    }

    /** Every private profile, of any generation and of the legacy scheme, is left to delete. */
    fun isPrivateProfileName(profileName: String): Boolean =
        profileName.startsWith(INCOGNITO_WEBVIEW_PROFILE_PREFIX) ||
            profileName.startsWith(LEGACY_INCOGNITO_WEBVIEW_PROFILE_PREFIX)

    fun isPrivateProfileDirName(dirName: String): Boolean =
        dirName.startsWith(WEBVIEW_PROFILE_DIR_PREFIX) &&
            isPrivateProfileName(dirName.removePrefix(WEBVIEW_PROFILE_DIR_PREFIX))

    fun cleanupOrphanedPrivateProfileDirectories(
        dataDir: File?,
        activeProfileNames: Set<String> = emptySet(),
    ): PrivateProfileCleanupResult {
        if (dataDir == null || !dataDir.isDirectory) {
            return PrivateProfileCleanupResult(emptyList(), emptyList())
        }
        val deleted = mutableListOf<String>()
        val remaining = mutableListOf<String>()
        val webViewDirs = dataDir.listFiles { file ->
            file.isDirectory && (file.name == APP_WEBVIEW_DIR || file.name.startsWith(APP_WEBVIEW_DIR_PREFIX))
        }.orEmpty()
        for (webViewDir in webViewDirs) {
            val profileDirs = webViewDir.listFiles { file ->
                file.isDirectory && isPrivateProfileDirName(file.name)
            }.orEmpty()
            for (dir in profileDirs) {
                val profileName = dir.name.removePrefix(WEBVIEW_PROFILE_DIR_PREFIX)
                if (profileName in activeProfileNames) continue
                runCatching { dir.deleteRecursively() }
                if (!dir.exists()) {
                    deleted += dir.name
                } else {
                    remaining += dir.name
                }
            }
        }
        return PrivateProfileCleanupResult(
            deletedDirectories = deleted.sorted(),
            remainingDirectories = remaining.sorted(),
        )
    }

    fun regularTabIdsForStorageChange(tabs: List<BrowserTab>, profileId: String): Set<String> =
        tabs.asSequence()
            .filter { it.profileId == profileId && !it.isIncognito }
            .mapTo(linkedSetOf(), BrowserTab::id)

    fun tabIdsForProfileDeletion(tabs: List<BrowserTab>, profileId: String): Set<String> =
        tabs.asSequence()
            .filter { it.profileId == profileId }
            .mapTo(linkedSetOf(), BrowserTab::id)

    fun moveTabs(
        tabs: List<BrowserTab>,
        sourceProfileId: String,
        targetProfileId: String,
    ): List<BrowserTab> = tabs.map { tab ->
        if (tab.profileId == sourceProfileId) tab.copy(profileId = targetProfileId) else tab
    }

    fun tabIdsRequiringWebViewRecreation(
        before: List<BrowserTab>,
        after: List<BrowserTab>,
        profiles: List<BrowserProfile>,
        multiProfileSupported: Boolean,
        privateGeneration: String,
    ): Set<String> {
        val afterById = after.associateBy(BrowserTab::id)
        return before.asSequence()
            .filter { beforeTab ->
                val afterTab = afterById[beforeTab.id] ?: return@filter false
                assignment(
                    beforeTab,
                    profiles,
                    multiProfileSupported,
                    privateGeneration,
                ) != assignment(
                    afterTab,
                    profiles,
                    multiProfileSupported,
                    privateGeneration,
                )
            }
            .mapTo(linkedSetOf(), BrowserTab::id)
    }

    fun withVisibleUrl(tab: BrowserTab, url: String?): BrowserTab {
        val visibleUrl = url?.takeIf(String::isNotBlank) ?: return tab
        return if (tab.url == visibleUrl) tab else tab.copy(url = visibleUrl)
    }

    fun storageKeysLosingLastWebView(
        assignments: Map<String, String>,
        removedTabIds: Set<String>,
    ): Set<String> {
        if (removedTabIds.isEmpty()) return emptySet()
        val remainingKeys = assignments.asSequence()
            .filter { (tabId, _) -> tabId !in removedTabIds }
            .mapTo(hashSetOf()) { (_, storageKey) -> storageKey }
        return removedTabIds.asSequence()
            .mapNotNull(assignments::get)
            .filter { it != DEFAULT_STORAGE_KEY && it !in remainingKeys }
            .toCollection(linkedSetOf())
    }

    private fun hex(value: String): String = buildString(value.length * 2) {
        value.encodeToByteArray().forEach { byte ->
            val unsigned = byte.toInt() and 0xff
            append(HEX_DIGITS[unsigned ushr 4])
            append(HEX_DIGITS[unsigned and 0x0f])
        }
    }

    private const val HEX_DIGITS = "0123456789abcdef"
    private const val APP_WEBVIEW_DIR = "app_webview"
    private const val APP_WEBVIEW_DIR_PREFIX = "app_webview_"
    private const val WEBVIEW_PROFILE_DIR_PREFIX = "WebViewProfile_"
}

internal const val DEFAULT_STORAGE_KEY = "Default"
internal const val INCOGNITO_WEBVIEW_PROFILE_PREFIX = "candy_incognito_v2_"
internal const val LEGACY_INCOGNITO_WEBVIEW_PROFILE_PREFIX = "candy_incognito_v1_"
internal const val ISOLATED_PROFILE_PREFIX = "candy_profile_v1_"
