package dev.sk2andy.materialbrowser.ui.v5

import dev.sk2andy.materialbrowser.browser.AddressResolver
import dev.sk2andy.materialbrowser.browser.commands.AddressSuggestionItem
import dev.sk2andy.materialbrowser.browser.commands.CommandMatcher
import dev.sk2andy.materialbrowser.data.AddressSuggestionSource
import dev.sk2andy.materialbrowser.recall.RecallRules
import java.util.Locale

/*
 * How the v5 address editor lays out suggestions (system-v5.md, section 9): the list grows up from
 * the field, the best match sits right above it, then open tabs, favorites, history, page memory,
 * searches, commands and, farthest away, «Find on page». The suggestions themselves are the
 * current ones; only their order and grouping are new.
 */

/** Groups of the v5 list, from the field upwards. */
enum class V5SuggestionGroup {
    OpenTabs,
    Favorites,
    History,
    PageMemory,
    Search,
    Commands,
}

data class V5SuggestionSection(
    val group: V5SuggestionGroup,
    val items: List<AddressSuggestionItem>,
)

/** [best] right above the field, then [sections] from the field upwards, then [findOnPage]. */
data class V5SuggestionLayout(
    val best: AddressSuggestionItem?,
    val sections: List<V5SuggestionSection>,
    /** The text «Find on page» looks for in the open page; null hides the row. */
    val findOnPage: String? = null,
) {
    val isEmpty: Boolean get() = best == null && sections.isEmpty() && findOnPage == null

    /** Every suggestion from the field upwards: the order arrow keys walk. */
    val fromField: List<AddressSuggestionItem>
        get() = listOfNotNull(best) + sections.flatMap { it.items }

    companion object {
        val Empty = V5SuggestionLayout(best = null, sections = emptyList())
    }
}

object V5SuggestionLayoutRules {
    fun group(item: AddressSuggestionItem): V5SuggestionGroup = when (item) {
        is AddressSuggestionItem.Navigation -> when {
            item.suggestion.openTabId != null -> V5SuggestionGroup.OpenTabs
            item.suggestion.source == AddressSuggestionSource.Favorite -> V5SuggestionGroup.Favorites
            else -> V5SuggestionGroup.History
        }
        is AddressSuggestionItem.Recall -> V5SuggestionGroup.PageMemory
        is AddressSuggestionItem.Search -> V5SuggestionGroup.Search
        is AddressSuggestionItem.Command -> V5SuggestionGroup.Commands
    }

    /**
     * Match-strength score for local navigation suggestions:
     * host prefix (4) > host substring (3) > title prefix (2) > title substring (1) > fallback (0).
     */
    fun matchStrength(item: AddressSuggestionItem, query: String): Int {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty() || item !is AddressSuggestionItem.Navigation) return 0
        val display = AddressResolver.displayText(item.suggestion.url).lowercase(Locale.ROOT)
        val host = display.substringBefore('/')
        val bareHost = host.removePrefix("www.")
        val title = item.suggestion.title.trim().lowercase(Locale.ROOT)
        return when {
            host.startsWith(needle) || bareHost.startsWith(needle) -> MATCH_HOST_PREFIX
            host.contains(needle) -> MATCH_HOST_SUBSTRING
            title.startsWith(needle) -> MATCH_TITLE_PREFIX
            title.contains(needle) -> MATCH_TITLE_SUBSTRING
            else -> 0
        }
    }

    /**
     * The best match is a page, never a search or a command: an open tab first (Safari's «Switch
     * to tab»), else the strongest local page from the library, else page memory. Nothing is typed,
     * nothing is best: the list then only shows what is there.
     */
    fun best(items: List<AddressSuggestionItem>, query: String): AddressSuggestionItem? {
        if (query.isBlank()) return null
        val ranked = rankByMatchStrength(items, query)
        return ranked.firstOrNull { group(it) == V5SuggestionGroup.OpenTabs }
            ?: ranked.firstOrNull { it is AddressSuggestionItem.Navigation }
            ?: ranked.firstOrNull { it is AddressSuggestionItem.Recall }
    }

    /**
     * What «Find on page» looks for: the typed text, while a page is open ([pageUrl]) and the text
     * is neither that page's own address (the editor opens on it) nor a command.
     */
    fun findOnPage(query: String, pageUrl: String?): String? {
        val text = query.trim()
        if (text.isEmpty() || pageUrl == null) return null
        if (CommandMatcher.isExplicitCommandQuery(text) || RecallRules.isExplicitCommand(text)) return null
        if (text == pageUrl || text == AddressResolver.displayText(pageUrl)) return null
        return text
    }

    fun layout(items: List<AddressSuggestionItem>, query: String, pageUrl: String? = null): V5SuggestionLayout {
        // The list keys rows by stableId and fails on a repeat: the first of each stays (А-6).
        val unique = items.distinctBy { it.stableId }
        val ranked = if (query.isBlank()) unique else rankByMatchStrength(unique, query)
        val best = best(ranked, query)
        val rest = ranked.filterNot { it.stableId == best?.stableId }
        val sections = V5SuggestionGroup.entries.mapNotNull { group ->
            rest.filter { group(it) == group }
                .takeIf { it.isNotEmpty() }
                ?.let { V5SuggestionSection(group, it) }
        }
        return V5SuggestionLayout(best, sections, findOnPage(query, pageUrl))
    }

    private fun rankByMatchStrength(
        items: List<AddressSuggestionItem>,
        query: String,
    ): List<AddressSuggestionItem> = items.sortedByDescending { item -> matchStrength(item, query) }

    private const val MATCH_HOST_PREFIX = 4
    private const val MATCH_HOST_SUBSTRING = 3
    private const val MATCH_TITLE_PREFIX = 2
    private const val MATCH_TITLE_SUBSTRING = 1

    /**
     * The suggestion an arrow key moves to from [currentId]: [step] 1 goes up, away from the field,
     * -1 comes back down; from nothing, up is the closest one. Past either end there is none.
     */
    fun step(layout: V5SuggestionLayout, currentId: String?, step: Int): AddressSuggestionItem? {
        val order = layout.fromField
        val index = order.indexOfFirst { it.stableId == currentId }
        val next = if (index < 0) (if (step > 0) 0 else -1) else index + step
        return order.getOrNull(next)
    }

    /**
     * Where [query] sits in [text], ignoring case, for the bold part of a row; null when it is not
     * there or nothing is typed.
     */
    fun match(text: String, query: String): IntRange? {
        val needle = query.trim()
        if (needle.isEmpty()) return null
        val start = text.indexOf(needle, ignoreCase = true)
        return if (start < 0) null else start until start + needle.length
    }
}
