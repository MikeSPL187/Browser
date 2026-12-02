package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.browser.BrowserWebPromptChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserWebPromptChoicePartitionTest {
    private fun option(id: String, label: String, depth: Int = 0, separator: Boolean = false) =
        BrowserWebPromptChoice(
            id = id,
            label = label,
            selected = false,
            disabled = false,
            separator = separator,
            isGroupHeader = false,
            groupDepth = depth,
        )

    private fun group(label: String, depth: Int = 0) = BrowserWebPromptChoice(
        id = "__group_$label",
        label = label,
        selected = false,
        disabled = true,
        separator = false,
        isGroupHeader = true,
        groupDepth = depth,
    )

    @Test
    fun `trailing top-level option after optgroup unwinds header stack`() {
        val sections = partitionChoiceSections(
            listOf(
                group("Fruits", depth = 0),
                option("apple", "Apple", depth = 1),
                option("pear", "Pear", depth = 1),
                option("other", "Other", depth = 0),
            ),
        )

        assertEquals(2, sections.size)
        assertEquals("Fruits", sections[0].header)
        assertEquals(listOf("apple", "pear"), sections[0].items.map(BrowserWebPromptChoice::id))
        assertEquals(null, sections[1].header)
        assertEquals(listOf("other"), sections[1].items.map(BrowserWebPromptChoice::id))
    }

    @Test
    fun `nested optgroups unwind cleanly across depth transitions and drop empty groups`() {
        val sections = partitionChoiceSections(
            listOf(
                option("top-1", "Top 1", depth = 0),
                group("Empty Group", depth = 0),
                group("Europe", depth = 0),
                option("de", "Germany", depth = 1),
                group("Nordics", depth = 1),
                option("se", "Sweden", depth = 2),
                option("sep", "---", depth = 2, separator = true),
                option("no", "Norway", depth = 2),
                option("fr", "France", depth = 1),
                group("Asia", depth = 0),
                option("jp", "Japan", depth = 1),
                option("none", "None", depth = 0),
            ),
        )

        assertEquals(
            listOf(
                null to listOf("top-1"),
                "Europe" to listOf("de"),
                "Europe · Nordics" to listOf("se", "no"),
                "Europe" to listOf("fr"),
                "Asia" to listOf("jp"),
                null to listOf("none"),
            ),
            sections.map { section -> section.header to section.items.map(BrowserWebPromptChoice::id) },
        )
    }
}
