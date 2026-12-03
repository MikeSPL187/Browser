package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.browser.downloads.DownloadSafetyCheck
import dev.sk2andy.materialbrowser.browser.downloads.DownloadSafetyFinding
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequestFactory
import dev.sk2andy.materialbrowser.data.SafeDownloadValues

internal data class BrowserEngineDownloadResponse(
    val url: String,
    val contentDisposition: String?,
    val mimeType: String?,
    val userAgent: String? = null,
    val cookies: String? = null,
)

/** A file that only the engine can read (a blob or data URL), as it will be saved. */
internal data class BrowserEngineLocalDownload(
    val fileName: String,
    val mimeType: String,
    val findings: List<DownloadSafetyFinding>,
)

internal object BrowserEngineDownloadRules {
    fun request(
        response: BrowserEngineDownloadResponse,
        referrer: String?,
    ): BrowserDownloadRequest? = BrowserDownloadRequestFactory.create(
        url = response.url,
        contentDisposition = response.contentDisposition,
        mimeType = response.mimeType,
        userAgent = response.userAgent,
        cookies = response.cookies,
        referrer = referrer,
    )

    /**
     * The name and type a response without an HTTP request is saved under, the same way the
     * engine's transfer names it, and what the file check finds in them. Such a file never leaves
     * the engine, but a program in it deserves the same question as one from the network.
     */
    fun localDownload(response: BrowserEngineDownloadResponse): BrowserEngineLocalDownload {
        val candidateMimeType = SafeDownloadValues.mimeType(response.mimeType, response.url)
        val fileName = SafeDownloadValues.fileName(response.url, response.contentDisposition, candidateMimeType)
        val mimeType = SafeDownloadValues.finalMimeType(fileName, candidateMimeType)
        return BrowserEngineLocalDownload(
            fileName = fileName,
            mimeType = mimeType,
            findings = DownloadSafetyCheck.findings(response.url, fileName, mimeType),
        )
    }
}

internal enum class BrowserEngineFileCapture {
    None,
    Any,
    User,
    Environment,
}

internal data class BrowserEngineFilePromptRequest(
    val mimeTypes: List<String>,
    val allowMultiple: Boolean,
    val capture: BrowserEngineFileCapture,
    val response: BrowserEngineFilePromptResponse,
)

internal fun interface BrowserEngineFilePromptResponse {
    fun complete(uris: List<String>?)
}

internal data class BrowserEngineAndroidPermissionRequest(
    val permissions: Set<String>,
    val response: BrowserEngineBooleanResponse,
)

internal data class BrowserEngineContentPermissionRequest(
    val origin: String,
    val permission: SitePermission,
    val response: BrowserEngineBooleanResponse,
    val onPromptShown: (() -> Unit)? = null,
    val cancellation: BrowserEnginePermissionCancellation = BrowserEnginePermissionCancellation(),
)

internal data class BrowserEngineMediaPermissionRequest(
    val origin: String,
    val permissions: Set<SitePermission>,
    val response: BrowserEnginePermissionSetResponse,
    val cancellation: BrowserEnginePermissionCancellation = BrowserEnginePermissionCancellation(),
)

/**
 * The engine withdrew a permission request before it was answered (System WebView reports it when
 * the requesting frame goes away). Engines without such a signal never fire it.
 */
internal class BrowserEnginePermissionCancellation {
    private var canceled = false
    private var listener: (() -> Unit)? = null

    fun onCanceled(listener: () -> Unit) {
        if (canceled) listener() else this.listener = listener
    }

    fun cancel() {
        if (canceled) return
        canceled = true
        listener?.also { listener = null }?.invoke()
    }
}

internal fun interface BrowserEngineBooleanResponse {
    fun complete(allowed: Boolean)
}

internal fun interface BrowserEnginePermissionSetResponse {
    fun complete(allowed: Set<SitePermission>)
}

internal data class BrowserEngineAuthPromptRequest(
    val uri: String?,
    val realm: String?,
    val onlyPassword: Boolean,
    val isProxy: Boolean,
    val isCrossOriginSubresource: Boolean,
    val response: BrowserEngineAuthPromptResponse,
)

internal interface BrowserEngineAuthPromptResponse {
    fun confirm(username: String, password: String)

    fun dismiss()
}

enum class BrowserWebPromptKind {
    Alert,
    Confirm,
    Text,
    BeforeUnload,
    Repost,
    Choice,
    Color,
    DateTime,
    FolderUpload,
    Popup,
    Share,
}

enum class BrowserWebDateTimeKind {
    Date,
    Time,
    DateTimeLocal,
    Month,
    Week,
}

data class BrowserWebPromptChoice(
    val id: String,
    val label: String,
    val selected: Boolean,
    val disabled: Boolean,
    val separator: Boolean,
    val isGroupHeader: Boolean = false,
    val groupDepth: Int = 0,
)

data class BrowserWebPrompt(
    val id: Long,
    val tabId: String,
    val kind: BrowserWebPromptKind,
    val title: String?,
    val message: String?,
    val defaultValue: String?,
    val choices: List<BrowserWebPromptChoice> = emptyList(),
    val allowMultiple: Boolean = false,
    val shareUri: String? = null,
    val dateTimeKind: BrowserWebDateTimeKind? = null,
    val minValue: String? = null,
    val maxValue: String? = null,
    val stepValue: String? = null,
    val predefinedColors: List<String> = emptyList(),
)

internal data class BrowserEngineWebPromptRequest(
    val kind: BrowserWebPromptKind,
    val title: String?,
    val message: String?,
    val defaultValue: String?,
    val choices: List<BrowserWebPromptChoice> = emptyList(),
    val allowMultiple: Boolean = false,
    val shareUri: String? = null,
    val dateTimeKind: BrowserWebDateTimeKind? = null,
    val minValue: String? = null,
    val maxValue: String? = null,
    val stepValue: String? = null,
    val predefinedColors: List<String> = emptyList(),
    val response: BrowserEngineWebPromptResponse,
)

internal interface BrowserEngineWebPromptResponse {
    fun confirm(value: String? = null)

    fun dismiss()
}

internal object BrowserWebPromptRules {
    fun sanitized(
        id: Long,
        tabId: String,
        request: BrowserEngineWebPromptRequest,
    ): BrowserWebPrompt? = sanitized(
        id = id,
        tabId = tabId,
        kind = request.kind,
        title = request.title,
        message = request.message,
        defaultValue = request.defaultValue,
        choices = request.choices,
        allowMultiple = request.allowMultiple,
        shareUri = request.shareUri,
        dateTimeKind = request.dateTimeKind,
        minValue = request.minValue,
        maxValue = request.maxValue,
        stepValue = request.stepValue,
        predefinedColors = request.predefinedColors,
    )

    fun sanitized(
        id: Long,
        tabId: String,
        kind: BrowserWebPromptKind,
        title: String?,
        message: String?,
        defaultValue: String?,
        choices: List<BrowserWebPromptChoice> = emptyList(),
        allowMultiple: Boolean = false,
        shareUri: String? = null,
        dateTimeKind: BrowserWebDateTimeKind? = null,
        minValue: String? = null,
        maxValue: String? = null,
        stepValue: String? = null,
        predefinedColors: List<String> = emptyList(),
    ): BrowserWebPrompt? {
        if (id <= 0 || tabId.isBlank()) return null
        return BrowserWebPrompt(
            id = id,
            tabId = tabId,
            kind = kind,
            title = displayValue(title, MAX_TITLE_LENGTH),
            message = displayValue(message, MAX_MESSAGE_LENGTH),
            defaultValue = defaultValue
                ?.takeIf { value -> value.length <= MAX_INPUT_LENGTH }
                ?.takeIf { value -> value.none(::isUnsafeDisplayCharacter) },
            choices = choices.take(MAX_CHOICES).mapNotNull { choice ->
                val label = displayValue(choice.label, MAX_TITLE_LENGTH) ?: return@mapNotNull null
                if (choice.isGroupHeader) {
                    choice.copy(
                        id = choice.id.trim().take(MAX_INPUT_LENGTH),
                        label = label,
                        selected = false,
                        disabled = true,
                        groupDepth = choice.groupDepth.coerceIn(0, MAX_CHOICE_GROUP_DEPTH),
                    )
                } else {
                    val choiceId = choice.id.trim().takeIf { value ->
                        value.isNotEmpty() && value.length <= MAX_INPUT_LENGTH
                    } ?: return@mapNotNull null
                    choice.copy(
                        id = choiceId,
                        label = label,
                        groupDepth = choice.groupDepth.coerceIn(0, MAX_CHOICE_GROUP_DEPTH),
                    )
                }
            },
            allowMultiple = allowMultiple,
            shareUri = displayValue(shareUri, MAX_MESSAGE_LENGTH),
            dateTimeKind = dateTimeKind,
            minValue = inputValue(minValue),
            maxValue = inputValue(maxValue),
            stepValue = inputValue(stepValue),
            predefinedColors = predefinedColors
                .asSequence()
                .mapNotNull(WebColorPromptRules::normalizeHexColor)
                .distinct()
                .take(MAX_PREDEFINED_COLORS)
                .toList(),
        )
    }

    private fun displayValue(value: String?, maximumLength: Int): String? = value
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.takeIf { candidate -> candidate.length <= maximumLength }
        ?.takeIf { candidate -> candidate.none(::isUnsafeDisplayCharacter) }

    private fun inputValue(value: String?): String? = value
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.takeIf { candidate -> candidate.length <= MAX_INPUT_LENGTH }
        ?.takeIf { candidate -> candidate.none(::isUnsafeDisplayCharacter) }

    private fun isUnsafeDisplayCharacter(character: Char): Boolean =
        character == '\u0000' || when (character.code) {
            in 0x202A..0x202E,
            in 0x2066..0x2069,
            -> true
            else -> false
        }

    private const val MAX_TITLE_LENGTH = 200
    private const val MAX_MESSAGE_LENGTH = 4_096
    const val MAX_INPUT_LENGTH = 4_096
    private const val MAX_CHOICES = 200
    private const val MAX_CHOICE_GROUP_DEPTH = 4
    private const val MAX_PREDEFINED_COLORS = 32
}

internal enum class BrowserEngineNavigationTarget {
    Current,
    New,
    None,
}

internal object BrowserEnginePermissionRules {
    fun runtimePermissions(values: Array<out String>?): Set<String>? {
        val candidates = values?.takeIf { it.isNotEmpty() && it.size <= MAX_ANDROID_PERMISSIONS }
            ?: return null
        val normalized = candidates.asSequence()
            .map(String::trim)
            .distinct()
            .toSet()
        return normalized.takeIf { permissions ->
            permissions.isNotEmpty() && permissions.all { value ->
                value.length <= MAX_ANDROID_PERMISSION_LENGTH &&
                    value in ALLOWED_ANDROID_PERMISSIONS &&
                    value.none { character -> character.isWhitespace() || character.isISOControl() }
            }
        }
    }

    fun requestedMediaPermissions(
        hasCamera: Boolean,
        hasMicrophone: Boolean,
        hasUnsupportedVideoSource: Boolean,
        hasUnsupportedAudioSource: Boolean,
    ): Set<SitePermission>? {
        if (hasUnsupportedVideoSource || hasUnsupportedAudioSource) return null
        return buildSet {
            if (hasCamera) add(SitePermission.Camera)
            if (hasMicrophone) add(SitePermission.Microphone)
        }.takeIf(Set<SitePermission>::isNotEmpty)
    }

    private val ALLOWED_ANDROID_PERMISSIONS = setOf(
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
    )
    private const val MAX_ANDROID_PERMISSION_LENGTH = 160
    private const val MAX_ANDROID_PERMISSIONS = 8
}
