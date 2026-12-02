package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserWebDateTimeKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ColorPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PopupPrompt

class GeckoWebPromptMapperTest {
    @Test
    fun `flattenChoices handles optgroups disabled propagation depth and total limits`() {
        val disabledLeaf = geckoChoice(id = "d1", label = "Disabled child", selected = true, disabled = false)
        val disabledGroup = geckoChoice(
            id = "",
            label = "Disabled Group",
            disabled = true,
            items = arrayOf(disabledLeaf),
        )
        val activeLeaf = geckoChoice(id = "a1", label = "Active", selected = true)
        val nestedGroup = geckoChoice(
            id = "outer",
            label = "Outer",
            items = arrayOf(
                geckoChoice(
                    id = "",
                    label = "Inner",
                    items = arrayOf(activeLeaf),
                ),
            ),
        )

        val flattened = GeckoWebPromptMapper.flattenChoices(arrayOf(disabledGroup, nestedGroup))

        assertEquals(5, flattened.size)
        assertEquals("__group_0", flattened[0].id)
        assertTrue(flattened[0].isGroupHeader)
        assertTrue(flattened[0].disabled)
        assertEquals(0, flattened[0].groupDepth)

        assertEquals("d1", flattened[1].id)
        assertFalse(flattened[1].isGroupHeader)
        assertTrue(flattened[1].disabled)
        assertFalse(flattened[1].selected)
        assertEquals(1, flattened[1].groupDepth)

        assertEquals("outer", flattened[2].id)
        assertTrue(flattened[2].isGroupHeader)
        assertEquals(0, flattened[2].groupDepth)

        assertEquals("__group_1_0", flattened[3].id)
        assertTrue(flattened[3].isGroupHeader)
        assertEquals(1, flattened[3].groupDepth)

        assertEquals("a1", flattened[4].id)
        assertTrue(flattened[4].selected)
        assertEquals(2, flattened[4].groupDepth)

        assertNull(GeckoWebPromptMapper.findChoiceById(arrayOf(disabledGroup, nestedGroup), "outer"))
        assertNull(GeckoWebPromptMapper.findChoiceById(arrayOf(disabledGroup, nestedGroup), "__group_0"))
        assertSame(activeLeaf, GeckoWebPromptMapper.findChoiceById(arrayOf(disabledGroup, nestedGroup), "a1"))
        assertSame(disabledLeaf, GeckoWebPromptMapper.findChoiceById(arrayOf(disabledGroup, nestedGroup), "d1"))
    }

    @Test
    fun `flattenChoices enforces MAX_CHOICE_DEPTH and MAX_TOTAL_CHOICES`() {
        val tooDeepLeaf = geckoChoice(id = "deep", label = "Too deep")
        val depth4Group = geckoChoice(id = "g4", label = "G4", items = arrayOf(tooDeepLeaf))
        val depth3Group = geckoChoice(id = "g3", label = "G3", items = arrayOf(depth4Group))
        val depth2Group = geckoChoice(id = "g2", label = "G2", items = arrayOf(depth3Group))
        val depth1Group = geckoChoice(id = "g1", label = "G1", items = arrayOf(depth2Group))
        val depth0Group = geckoChoice(id = "g0", label = "G0", items = arrayOf(depth1Group))

        val depthFlattened = GeckoWebPromptMapper.flattenChoices(arrayOf(depth0Group))
        // Depths 0, 1, 2, 3 headers are emitted; depth 4 container is skipped because depth == MAX_CHOICE_DEPTH (4)
        assertEquals(listOf("g0", "g1", "g2", "g3"), depthFlattened.map { it.id })

        val manyChoices = Array(250) { index -> geckoChoice(id = "c-$index", label = "Choice $index") }
        val capped = GeckoWebPromptMapper.flattenChoices(manyChoices)
        assertEquals(GeckoWebPromptMapper.MAX_TOTAL_CHOICES, capped.size)
        assertEquals("c-199", capped.last().id)
    }

    @Test
    fun `toDateTimeKind and mapDateTimePrompt preserve type and constraints`() {
        assertEquals(BrowserWebDateTimeKind.Date, GeckoWebPromptMapper.toDateTimeKind(DateTimePrompt.Type.DATE))
        assertEquals(BrowserWebDateTimeKind.Time, GeckoWebPromptMapper.toDateTimeKind(DateTimePrompt.Type.TIME))
        assertEquals(
            BrowserWebDateTimeKind.DateTimeLocal,
            GeckoWebPromptMapper.toDateTimeKind(DateTimePrompt.Type.DATETIME_LOCAL),
        )
        assertEquals(BrowserWebDateTimeKind.Month, GeckoWebPromptMapper.toDateTimeKind(DateTimePrompt.Type.MONTH))
        assertEquals(BrowserWebDateTimeKind.Week, GeckoWebPromptMapper.toDateTimeKind(DateTimePrompt.Type.WEEK))
        assertEquals(BrowserWebDateTimeKind.Date, GeckoWebPromptMapper.toDateTimeKind(-99))

        val prompt = allocate<DateTimePrompt>().apply {
            setField("title", "Start")
            setField("type", DateTimePrompt.Type.TIME)
            setField("defaultValue", "09:30")
            setField("minValue", "08:00")
            setField("maxValue", "18:00")
            setField("stepValue", "900")
        }
        val response = RecordingResponse()
        val mapped = GeckoWebPromptMapper.mapDateTimePrompt(prompt, response)

        assertEquals(BrowserWebPromptKind.DateTime, mapped.kind)
        assertEquals("Start", mapped.title)
        assertEquals(BrowserWebDateTimeKind.Time, mapped.dateTimeKind)
        assertEquals("09:30", mapped.defaultValue)
        assertEquals("08:00", mapped.minValue)
        assertEquals("18:00", mapped.maxValue)
        assertEquals("900", mapped.stepValue)
        assertSame(response, mapped.response)
    }

    @Test
    fun `mapColorPrompt preserves defaultValue and predefinedValues`() {
        val prompt = allocate<ColorPrompt>().apply {
            setField("title", "Accent")
            setField("defaultValue", "#3b82f6")
            setField("predefinedValues", arrayOf("#ef4444", "#22c55e"))
        }
        val mapped = GeckoWebPromptMapper.mapColorPrompt(prompt, RecordingResponse())

        assertEquals(BrowserWebPromptKind.Color, mapped.kind)
        assertEquals("Accent", mapped.title)
        assertEquals("#3b82f6", mapped.defaultValue)
        assertEquals(listOf("#ef4444", "#22c55e"), mapped.predefinedColors)

        val emptyPredefined = allocate<ColorPrompt>().apply {
            setField("title", null)
            setField("defaultValue", null)
            setField("predefinedValues", null)
        }
        assertEquals(emptyList<String>(), GeckoWebPromptMapper.mapColorPrompt(emptyPredefined, RecordingResponse()).predefinedColors)
    }

    @Test
    fun `mapPopupPrompt extracts host and preserves allow and deny response wiring`() {
        val prompt = allocate<PopupPrompt>().apply {
            setField("targetUri", "https://accounts.example.com/oauth")
        }
        val response = RecordingResponse()
        val mapped = GeckoWebPromptMapper.mapPopupPrompt(prompt, response)

        assertEquals(BrowserWebPromptKind.Popup, mapped.kind)
        assertEquals("accounts.example.com", mapped.title)
        assertEquals("https://accounts.example.com/oauth", mapped.shareUri)

        mapped.response.confirm(null)
        assertTrue(response.confirmed)
        mapped.response.dismiss()
        assertTrue(response.dismissed)

        val blankPrompt = allocate<PopupPrompt>().apply {
            setField("targetUri", "about:blank")
        }
        val mappedBlank = GeckoWebPromptMapper.mapPopupPrompt(blankPrompt, RecordingResponse())
        assertNull(mappedBlank.title)
        assertEquals("about:blank", mappedBlank.shareUri)
    }

    private fun geckoChoice(
        id: String,
        label: String,
        selected: Boolean = false,
        disabled: Boolean = false,
        separator: Boolean = false,
        items: Array<ChoicePrompt.Choice>? = null,
    ): ChoicePrompt.Choice = allocate<ChoicePrompt.Choice>().apply {
        setField("id", id)
        setField("label", label)
        setField("selected", selected)
        setField("disabled", disabled)
        setField("separator", separator)
        setField("items", items)
    }

    private inline fun <reified T> allocate(): T {
        val zeroArg = T::class.java.declaredConstructors.firstOrNull { it.parameterCount == 0 }
        if (zeroArg != null) {
            zeroArg.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            return zeroArg.newInstance() as T
        }
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return allocateInstance.invoke(theUnsafe, T::class.java) as T
    }

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val field = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                field.set(this, value)
                return
            }
            cls = cls.superclass
        }
        error("Field $name not found on ${javaClass.name}")
    }

    private class RecordingResponse : BrowserEngineWebPromptResponse {
        var confirmed = false
        var dismissed = false

        override fun confirm(value: String?) {
            confirmed = true
        }

        override fun dismiss() {
            dismissed = true
        }
    }
}
