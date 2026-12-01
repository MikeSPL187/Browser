package dev.sk2andy.materialbrowser

import dev.sk2andy.materialbrowser.browser.BrowserTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetainedPrivateTabsViewModelTest {
    @Test
    fun `retain and consume round-trips only private tabs once`() {
        val viewModel = RetainedPrivateTabsViewModel()
        val normalTab = BrowserTab(id = "normal", lastAccessedAt = 1L, isIncognito = false)
        val privateTabA = BrowserTab(id = "priv-a", lastAccessedAt = 2L, isIncognito = true)
        val privateTabB = BrowserTab(id = "priv-b", lastAccessedAt = 3L, isIncognito = true)

        viewModel.retain(
            tabs = listOf(normalTab, privateTabA, privateTabB),
            selectedPrivateTabId = privateTabB.id,
        )

        val consumed = viewModel.consume()
        assertEquals(listOf(privateTabA, privateTabB), consumed?.tabs)
        assertEquals(privateTabB.id, consumed?.selectedPrivateTabId)
        assertNull(viewModel.consume())
    }

    @Test
    fun `clear drops any retained private tabs`() {
        val viewModel = RetainedPrivateTabsViewModel()
        viewModel.retain(
            tabs = listOf(BrowserTab(id = "priv", lastAccessedAt = 1L, isIncognito = true)),
            selectedPrivateTabId = "priv",
        )

        viewModel.clear()

        assertNull(viewModel.consume())
    }

    @Test
    fun `retain ignores selected id when not among private tabs`() {
        val viewModel = RetainedPrivateTabsViewModel()
        val privateTab = BrowserTab(id = "priv", lastAccessedAt = 1L, isIncognito = true)

        viewModel.retain(
            tabs = listOf(privateTab),
            selectedPrivateTabId = "normal",
        )

        val consumed = viewModel.consume()
        assertEquals(listOf(privateTab), consumed?.tabs)
        assertNull(consumed?.selectedPrivateTabId)
    }
}
