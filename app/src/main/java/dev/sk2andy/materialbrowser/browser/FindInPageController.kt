package dev.sk2andy.materialbrowser.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineFindPort

/** One find-in-page run: the page it searches and the navigation it started on. */
internal data class FindInPageSession(
    val id: Long,
    val tabId: String,
    val engineSession: BrowserEngineFindPort,
    val navigationGeneration: Int,
)

/**
 * Find in page for the selected tab or the link preview. [BrowserController] owns one, opens it on
 * the page to search and answers through [Host] whether that page is still the one on screen.
 *
 * When the engine finds the query but has not counted the matches, it asks again a little later
 * (see [FindInPageRules.withResult]) instead of showing "0/0". Only the answer to the latest
 * request to the engine is applied.
 */
class FindInPageController internal constructor(
    private val host: Host,
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
) {
    internal fun interface Host {
        /** Whether [session] still searches the page the user sees. */
        fun isCurrent(session: FindInPageSession): Boolean
    }

    internal var state by mutableStateOf<FindInPageState?>(null)
        private set

    private var session: FindInPageSession? = null
    private var rememberCurrentQuery = true

    /**
     * The last query of each tab, in memory only (private tabs write nothing): opening find there
     * again searches it at once, as Safari and Chrome do (FP-04). The oldest tabs drop out first.
     */
    private val lastQueries = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_REMEMBERED_TABS
    }
    private var nextSessionId = 0L
    private var pendingRecount: Runnable? = null

    /**
     * The latest request to the engine. Engines may answer out of order, so only the answer to this
     * request counts: an older one carries a previous query, options or step.
     */
    private var requestSeq = 0L

    /** The engine session being searched, if any. */
    internal val engineSession: BrowserEngineFindPort?
        get() = session?.engineSession

    /** Whether the find bar can offer match case and whole word for the page being searched. */
    internal val supportsOptions: Boolean
        get() = session?.engineSession?.supportsFindInPageOptions == true

    internal fun open(
        tabId: String,
        engineSession: BrowserEngineFindPort,
        navigationGeneration: Int,
        resetOptions: Boolean,
        rememberQuery: Boolean = true,
    ) {
        close()
        rememberCurrentQuery = rememberQuery
        session = FindInPageSession(
            id = ++nextSessionId,
            tabId = tabId,
            engineSession = engineSession,
            navigationGeneration = navigationGeneration,
        )
        if (resetOptions) engineSession.setFindInPageOptions(FindInPageOptions())
        state = FindInPageState(tabId = tabId)
        if (rememberQuery) lastQueries[tabId]?.let(::updateQuery)
    }

    internal fun forgetTab(tabId: String) {
        if (session?.tabId == tabId) close()
        lastQueries.remove(tabId)
    }

    internal fun clearHistory() {
        lastQueries.clear()
    }

    fun updateQuery(query: String) {
        // Without the page it searched (closed, or another tab in front) the bar has nothing to
        // search: it closes rather than swallow the typing (ПП-4).
        val session = session ?: return close()
        val current = state?.takeIf { it.tabId == session.tabId } ?: return close()
        val updated = FindInPageRules.withQuery(current, query)
        if (updated === current) return
        dropRequests()
        state = updated
        if (query.isBlank()) {
            session.engineSession.clearFindInPage()
        } else {
            search(session, query, forward = true, recountsLeft = FindInPageRules.MAX_RECOUNTS)
        }
    }

    /**
     * Steps to the next or previous match. With nothing to step to, the current query is searched
     * again: the keyboard's Search action is the way to retry after the engine gave no answer.
     */
    fun findNext(forward: Boolean): Boolean {
        val session = session ?: return false
        val current = state ?: return false
        if (!FindInPageRules.canNavigate(current)) return searchAgain(session, current)
        dropRequests()
        search(session, current.query, forward, recountsLeft = FindInPageRules.MAX_RECOUNTS)
        return true
    }

    /** Changes how the page is searched and repeats the current search with it. */
    internal fun updateOptions(options: FindInPageOptions) {
        val session = session ?: return
        val current = state?.takeIf { it.tabId == session.tabId } ?: return
        if (current.options == options) return
        dropRequests()
        session.engineSession.setFindInPageOptions(options)
        val query = current.query
        state = FindInPageRules.withQuery(current.copy(options = options), query = "")
        if (query.isNotEmpty()) updateQuery(query)
    }

    /**
     * Follows a navigation of [engineSession], now at [navigationGeneration]. A new document closes
     * find: its matches belong to the page that is going away. A URL change within the same document
     * (pushState, replaceState, a fragment) keeps find open on the new generation; sites change the
     * URL while scrolling, and searching again would move the user to another match each time.
     */
    internal fun onNavigation(
        engineSession: BrowserEngineFindPort,
        navigationGeneration: Int,
        sameDocument: Boolean,
    ) {
        val session = session?.takeIf { it.engineSession === engineSession } ?: return
        if (sameDocument) {
            this.session = session.copy(navigationGeneration = navigationGeneration)
        } else {
            close()
        }
    }

    private fun searchAgain(session: FindInPageSession, current: FindInPageState): Boolean {
        val query = current.query
        if (query.isBlank()) return false
        dropRequests()
        state = FindInPageRules.withQuery(FindInPageRules.withQuery(current, query = ""), query)
        search(session, query, forward = true, recountsLeft = FindInPageRules.MAX_RECOUNTS)
        return true
    }

    fun close() {
        dropRequests()
        state?.let { closed ->
            if (!rememberCurrentQuery || closed.query.isBlank()) {
                lastQueries.remove(closed.tabId)
            } else {
                lastQueries[closed.tabId] = closed.query
            }
        }
        val closing = session
        session = null
        state = null
        rememberCurrentQuery = true
        nextSessionId++
        closing?.engineSession?.clearFindInPage()
    }

    private fun search(
        session: FindInPageSession,
        query: String,
        forward: Boolean,
        recountsLeft: Int,
    ) {
        val request = ++requestSeq
        session.engineSession.findInPage(query = query, forward = forward) { result ->
            val current = state
            if (current == null || request != requestSeq || !isSearching(session, query)) {
                return@findInPage
            }
            cancelRecount()
            if (result == null) {
                state = FindInPageRules.withoutResult(current)
                return@findInPage
            }
            val updated = FindInPageRules.withResult(
                state = current,
                activeMatchOrdinal = result.activeMatchOrdinal,
                matchCount = result.matchCount,
                isDoneCounting = result.isDoneCounting,
                found = result.found,
            )
            state = when {
                !FindInPageRules.needsRecount(updated) -> updated
                recountsLeft > 0 -> updated.also { scheduleRecount(session, query, recountsLeft - 1) }
                else -> FindInPageRules.withoutCount(updated)
            }
        }
    }

    /**
     * Asks for the count again without moving: one match back and forward again, so the result
     * that carries the count lands on the match the user already sees.
     */
    private fun scheduleRecount(session: FindInPageSession, query: String, recountsLeft: Int) {
        cancelRecount()
        val recount = Runnable {
            pendingRecount = null
            if (!isSearching(session, query)) return@Runnable
            val request = ++requestSeq
            session.engineSession.findInPage(query = query, forward = false) { back ->
                if (request != requestSeq || !isSearching(session, query)) return@findInPage
                if (back == null) {
                    state = state?.let(FindInPageRules::withoutCount)
                    return@findInPage
                }
                search(session, query, forward = true, recountsLeft = recountsLeft)
            }
        }
        pendingRecount = recount
        postDelayed(recount, FindInPageRules.RECOUNT_DELAY_MILLIS)
    }

    /** Forgets the pending recount and every request still waiting for the engine. */
    private fun dropRequests() {
        cancelRecount()
        requestSeq++
    }

    private fun cancelRecount() {
        pendingRecount?.let(removeCallbacks)
        pendingRecount = null
    }

    /**
     * Whether a request made in [session] for [query] still belongs to the open find. The page is
     * checked against the session as it is now, so a request in flight survives [onNavigation]
     * rebinding it to a new URL of the same document.
     */
    private fun isSearching(session: FindInPageSession, query: String): Boolean {
        val current = state ?: return false
        val active = this.session ?: return false
        return active.id == session.id &&
            current.tabId == active.tabId &&
            current.query == query &&
            host.isCurrent(active)
    }
}

/** How many tabs' last queries find keeps. */
private const val MAX_REMEMBERED_TABS = 32
