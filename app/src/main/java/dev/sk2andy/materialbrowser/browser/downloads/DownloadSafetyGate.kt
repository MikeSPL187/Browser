package dev.sk2andy.materialbrowser.browser.downloads

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest

/** A download held back by [DownloadSafetyGate] until the user answers. */
class PendingDownloadSafety(
    val fileName: String,
    val sourceHost: String?,
    val findings: List<DownloadSafetyFinding>,
    internal val onSave: () -> Unit,
    internal val onCancel: () -> Unit,
)

/**
 * Holds back a download that [DownloadSafetyCheck] has something to say about, one at a time.
 * Downloads without findings pass straight through. The sheet reads [pending].
 */
class DownloadSafetyGate(
    private val isDangerousUrl: (String) -> Boolean = { false },
) {
    var pending by mutableStateOf<PendingDownloadSafety?>(null)
        private set
    private val queue = ArrayDeque<PendingDownloadSafety>()

    /** True when [request] now waits for the user: [save] runs on «Download», [cancel] otherwise. */
    fun hold(request: BrowserDownloadRequest, save: () -> Unit, cancel: () -> Unit): Boolean = hold(
        fileName = request.fileName,
        sourceHost = hostOf(request.url),
        findings = DownloadSafetyCheck.findings(
            url = request.url,
            fileName = request.fileName,
            mimeType = request.mimeType,
            isDangerousUrl = isDangerousUrl,
        ),
        save = save,
        cancel = cancel,
    )

    /**
     * As [hold] for a file already checked by its caller, such as one that stays inside the engine
     * (a blob or data URL) and is named by the page it came from.
     */
    fun hold(
        fileName: String,
        sourceHost: String?,
        findings: List<DownloadSafetyFinding>,
        save: () -> Unit,
        cancel: () -> Unit,
    ): Boolean {
        if (findings.isEmpty()) return false
        val item = PendingDownloadSafety(
            fileName = fileName,
            sourceHost = sourceHost,
            findings = findings,
            onSave = save,
            onCancel = cancel,
        )
        if (pending == null) pending = item else queue.addLast(item)
        return true
    }

    /**
     * The [final] name and type of a download [checked] before they were known (a link saved from
     * the context menu). It waits for the user only when they bring a finding [checked] did not
     * show; otherwise nothing new needs an answer and it returns false.
     */
    fun holdFinal(
        checked: BrowserDownloadRequest,
        final: BrowserDownloadRequest,
        save: () -> Unit,
        cancel: () -> Unit,
    ): Boolean {
        val seen = DownloadSafetyCheck.findings(
            url = checked.url,
            fileName = checked.fileName,
            mimeType = checked.mimeType,
            isDangerousUrl = isDangerousUrl,
        ).toSet()
        val findings = DownloadSafetyCheck.findings(
            url = final.url,
            fileName = final.fileName,
            mimeType = final.mimeType,
            isDangerousUrl = isDangerousUrl,
        )
        if (findings.all { it in seen }) return false
        return hold(final.fileName, hostOf(final.url), findings, save, cancel)
    }

    /**
     * Saves [item], the download a sheet shows. A second tap on the same sheet arrives after the
     * next download has taken its place; naming the item keeps it from answering for that one.
     */
    fun save(item: PendingDownloadSafety? = pending) {
        if (!advancePast(item)) return
        item?.onSave()
    }

    /** Cancels [item], the download a sheet shows; see [save]. */
    fun cancel(item: PendingDownloadSafety? = pending) {
        if (!advancePast(item)) return
        item?.onCancel()
    }

    private fun advancePast(item: PendingDownloadSafety?): Boolean {
        if (item == null || item !== pending) return false
        pending = queue.removeFirstOrNull()
        return true
    }

    /** Drops every held download, as when the browser closes. */
    fun cancelAll() {
        val items = listOfNotNull(pending) + queue
        pending = null
        queue.clear()
        items.forEach { it.onCancel() }
    }

    companion object {
        /** The host a sheet names for [url], without `www.`; null when it has none. */
        fun hostOf(url: String?): String? {
            val parts = BrowserUriPolicy.parseHttpParts(url, allowUserInfo = true) ?: return null
            return IdnDisplayRules.displayHost(parts.asciiHost)
                .removePrefix("www.")
                .ifEmpty { null }
        }
    }
}
