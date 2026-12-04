package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import dev.sk2andy.materialbrowser.ui.composeViewportGestureTransform
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V5BottomBarTest {
    @Test
    fun `the bar shows the host without scheme, www and path`() {
        assertEquals("polar-notes.ru", v5BarDomain("https://www.polar-notes.ru/recipes?id=3#top"))
        assertEquals("news.example.com", v5BarDomain("http://user:pass@News.Example.com:8080/a"))
    }

    @Test
    fun `an IPv6 host keeps its brackets`() {
        assertEquals("[::1]", v5BarDomain("http://[::1]:8080/"))
    }

    @Test
    fun `addresses without a host show nothing`() {
        assertNull(v5BarDomain("about:blank"))
        assertNull(v5BarDomain("file:///sdcard/page.html"))
    }

    @Test
    fun `the host after the at sign is the one shown, never the name before it`() {
        assertEquals("evil.com", v5BarDomain("https://good.com@evil.com/"))
    }

    @Test
    fun `a query or a fragment right after the host ends it`() {
        assertEquals("example.com", v5BarDomain("https://example.com?x=1"))
        assertEquals("example.com", v5BarDomain("https://example.com#top"))
        assertEquals("example.com", v5BarDomain("https://WWW.EXAMPLE.COM"))
    }

    @Test
    fun `an empty or bare host shows nothing`() {
        assertNull(v5BarDomain("https://"))
        assertNull(v5BarDomain("https:///x"))
        assertNull(v5BarDomain("http://[]/"))
        assertNull(v5BarDomain("https://www./"))
    }

    @Test
    fun `a backslash ends the host as a browser reads it, so the name after it is never shown`() {
        assertEquals("evil.com", v5BarDomain("https://evil.com\\@good.com/"))
        assertEquals("evil.com", v5BarDomain("http://evil.com\\path"))
    }

    @Test
    fun `an address inside another scheme is not the page`() {
        assertNull(v5BarDomain("view-source:https://example.com"))
        assertNull(v5BarDomain("javascript:alert('https://example.com')"))
    }

    @Test
    fun `the closing dot of a host is dropped`() {
        assertEquals("example.com", v5BarDomain("https://example.com./"))
    }

    @Test
    fun `a look-alike international name shows in punycode, a genuine one in its letters`() {
        assertEquals("xn--80ak6aa92e.com", v5BarDomain("https://xn--80ak6aa92e.com/"))
        assertEquals("xn--80ak6aa92e.com", v5BarDomain("https://аррӏе.com/"))
        assertEquals("пример.рф", v5BarDomain("https://xn--e1afmkfd.xn--p1ai/"))
    }

    @Test
    fun `bar color state blends adjacent tab tints in OKLab with swipe fraction`() {
        val scheme = V5Colors.light()
        val fromTint = V5SiteTints.of(0x1F4E5F, scheme.chrome, scheme.label)
        val toTint = V5SiteTints.of(0xFFCC00, scheme.chrome, scheme.label)
        val swipe = mutableFloatStateOf(0f)
        val state = V5BarColorState(
            animatedContainer = mutableStateOf(fromTint.container),
            tintState = mutableStateOf(fromTint),
            adjacentTintState = mutableStateOf(toTint),
            swipeFractionState = mutableStateOf({ swipe.floatValue }),
            themeColorsState = mutableStateOf(scheme),
        )

        assertEquals(fromTint.container, state.container)
        assertEquals(fromTint.onTint, state.onTint)

        swipe.floatValue = 0.5f
        val midContainer = state.container
        assertNotEquals(fromTint.container, midContainer)
        assertNotEquals(toTint.container, midContainer)
        val contrast = V5SiteTints.contrast(
            midContainer.toArgb() and 0xFFFFFF,
            state.onTint.toArgb() and 0xFFFFFF,
        )
        assertTrue("Expected >= 4.5 contrast during swipe midpoint, got $contrast", contrast >= 4.5)

        swipe.floatValue = 1f
        assertEquals(toTint.container, state.container)
        assertEquals(toTint.onTint, state.onTint)
    }

    @Test
    fun `viewport gesture transform composes horizontal swipe and vertical overview progress`() {
        val rest = composeViewportGestureTransform(
            dragOffsetPx = 0f,
            travelDistancePx = 1000f,
            hasAdjacentTab = true,
            overviewProgress = 0f,
            viewportHeightPx = 2000f,
        )
        assertEquals(1f, rest.scale, 0.0001f)
        assertEquals(0f, rest.translationX, 0.0001f)
        assertEquals(0f, rest.translationY, 0.0001f)
        assertEquals(0f, rest.cornerFraction, 0.0001f)

        val verticalOnly = composeViewportGestureTransform(
            dragOffsetPx = 0f,
            travelDistancePx = 1000f,
            hasAdjacentTab = false,
            overviewProgress = 1f,
            viewportHeightPx = 1000f,
        )
        assertEquals(V5Motion.OVERVIEW_CARD_START_SCALE, verticalOnly.scale, 0.0001f)
        assertEquals(-40f, verticalOnly.translationY, 0.0001f)
        assertEquals(1f, verticalOnly.cornerFraction, 0.0001f)

        val combined = composeViewportGestureTransform(
            dragOffsetPx = -500f,
            travelDistancePx = 1000f,
            hasAdjacentTab = true,
            overviewProgress = 1f,
            viewportHeightPx = 1000f,
        )
        assertEquals(0.97f * V5Motion.OVERVIEW_CARD_START_SCALE, combined.scale, 0.0001f)
        assertEquals(-500f, combined.translationX, 0.0001f)
        assertEquals(-40f, combined.translationY, 0.0001f)
        assertEquals(1f, combined.cornerFraction, 0.0001f)

        val topDocked = composeViewportGestureTransform(
            dragOffsetPx = 0f,
            travelDistancePx = 1000f,
            hasAdjacentTab = false,
            overviewProgress = 1f,
            viewportHeightPx = 1000f,
            dockAtTop = true,
        )
        assertEquals(40f, topDocked.translationY, 0.0001f)
    }

    @Test
    fun `capsule accessory layout drops secondary icons when narrow or shield widens`() {
        val phone360 = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = 224f,
            readerAvailable = true,
            hidesItems = true,
            roomy = true,
        )
        assertEquals(true, phone360.showRead)
        assertEquals(false, phone360.showHidden)

        val phone360Private = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = 224f,
            readerAvailable = true,
            hidesItems = true,
            roomy = true,
            leadingDp = V5CapsuleLayoutRules.leadingShieldDp(siteAvailable = true, isPrivate = true, blockedCount = 0),
        )
        assertEquals(false, phone360Private.showRead)
        assertEquals(false, phone360Private.showHidden)

        val phone412 = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = 276f,
            readerAvailable = true,
            hidesItems = true,
            roomy = true,
        )
        assertEquals(true, phone412.showRead)
        assertEquals(true, phone412.showHidden)

        // Medium 600dp tablet leaves ~240dp for the capsule: keeps Read only, drops Hidden.
        val mediumTablet = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = 240f,
            readerAvailable = true,
            hidesItems = true,
            roomy = true,
        )
        assertEquals(true, mediumTablet.showRead)
        assertEquals(false, mediumTablet.showHidden)

        // At 200% font scale (roomy = false), both secondary icons drop so domain never collapses.
        val largeFont = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = 240f,
            readerAvailable = true,
            hidesItems = true,
            roomy = false,
        )
        assertEquals(false, largeFont.showRead)
        assertEquals(false, largeFont.showHidden)
    }

    @Test
    fun `domain placement centers short domains and slides continuously without jumping when trailing grows`() {
        // 300px capsule, 60px leading, 100px trailing, 4px gap, 80px short domain -> stays centered at 110px.
        val centeredX = V5CapsuleLayoutRules.resolveDomainX(
            capsuleWidthPx = 300,
            leadingWidthPx = 60,
            trailingWidthPx = 100,
            measuredDomainWidthPx = 80,
            gapPx = 4,
            edgePadPx = 16,
        )
        assertEquals(110, centeredX)

        // Longer 120px domain clamps smoothly against trailing rightBound (196 - 120 = 76) rather than jumping.
        val filledX = V5CapsuleLayoutRules.resolveDomainX(
            capsuleWidthPx = 300,
            leadingWidthPx = 60,
            trailingWidthPx = 100,
            measuredDomainWidthPx = 120,
            gapPx = 4,
            edgePadPx = 16,
        )
        assertEquals(76, filledX)

        // Continuous monotonic clamp: each 1px growth of trailingWidthPx moves domain X by at most 1px.
        var prevX = V5CapsuleLayoutRules.resolveDomainX(
            capsuleWidthPx = 300,
            leadingWidthPx = 60,
            trailingWidthPx = 48,
            measuredDomainWidthPx = 120,
            gapPx = 4,
            edgePadPx = 16,
        )
        for (trailing in 49..148) {
            val nextX = V5CapsuleLayoutRules.resolveDomainX(
                capsuleWidthPx = 300,
                leadingWidthPx = 60,
                trailingWidthPx = trailing,
                measuredDomainWidthPx = 120,
                gapPx = 4,
                edgePadPx = 16,
            )
            assertTrue(
                "Discontinuous jump at trailing=$trailing: $prevX -> $nextX",
                kotlin.math.abs(nextX - prevX) <= 1,
            )
            assertTrue("Left collision at trailing=$trailing: $nextX < 64", nextX >= 64)
            val available = (300 - trailing - 4 - 64).coerceAtLeast(0)
            val placed = 120.coerceAtMost(available)
            assertTrue(
                "Right collision at trailing=$trailing: ${nextX + placed} > ${300 - trailing - 4}",
                nextX + placed <= 300 - trailing - 4,
            )
            prevX = nextX
        }
    }

    @Test
    fun `bar collapse crossfade keeps a dead band so collapsed and expanded labels never overlap`() {
        assertEquals(1f, V5CapsuleLayoutRules.collapsedBarAlpha(0f), 0.0001f)
        assertEquals(0f, V5CapsuleLayoutRules.expandedBarAlpha(0f), 0.0001f)

        assertEquals(0f, V5CapsuleLayoutRules.collapsedBarAlpha(0.5f), 0.0001f)
        assertEquals(0f, V5CapsuleLayoutRules.expandedBarAlpha(0.5f), 0.0001f)

        assertEquals(0f, V5CapsuleLayoutRules.collapsedBarAlpha(1f), 0.0001f)
        assertEquals(1f, V5CapsuleLayoutRules.expandedBarAlpha(1f), 0.0001f)

        // Across the full travel [0..1], at most one layer is ever opaque (> 0f).
        for (step in 0..20) {
            val t = step / 20f
            val c = V5CapsuleLayoutRules.collapsedBarAlpha(t)
            val e = V5CapsuleLayoutRules.expandedBarAlpha(t)
            assertEquals(false, c > 0f && e > 0f)
        }
    }
}
