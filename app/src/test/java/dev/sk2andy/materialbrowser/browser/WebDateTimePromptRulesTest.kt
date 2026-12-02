package dev.sk2andy.materialbrowser.browser

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDateTimePromptRulesTest {
    @Test
    fun `date parsing, formatting, selectability and validation honor min max and step`() {
        val date = LocalDate.of(2026, 5, 15)
        assertEquals(date, WebDateTimePromptRules.parseDate(" 2026-05-15 "))
        assertNull(WebDateTimePromptRules.parseDate("2026-02-30"))
        assertNull(WebDateTimePromptRules.parseDate("not-a-date"))
        assertEquals("2026-05-15", WebDateTimePromptRules.formatDate(date))

        val min = "2026-05-10"
        val max = "2026-05-20"
        val step = "2"

        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-10", min, max, step))
        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-14", min, max, step))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-13", min, max, step))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-08", min, max, step))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-22", min, max, step))
        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-13", min, max, "any"))

        assertTrue(
            WebDateTimePromptRules.isDateSelectable(
                utcMillis = WebDateTimePromptRules.dateToUtcMillis(LocalDate.of(2026, 5, 12)),
                min = min,
                max = max,
                step = step,
            ),
        )
        assertFalse(
            WebDateTimePromptRules.isDateSelectable(
                utcMillis = WebDateTimePromptRules.dateToUtcMillis(LocalDate.of(2026, 5, 11)),
                min = min,
                max = max,
                step = step,
            ),
        )
        assertTrue(WebDateTimePromptRules.isYearSelectable(2026, minYear = 2025, maxYear = 2027))
        assertFalse(WebDateTimePromptRules.isYearSelectable(2024, minYear = 2025, maxYear = 2027))

        // Regression: decimal whole-number steps such as "2.0" must align identically across isDateSelectable and isValid.
        val evenDay = LocalDate.of(2026, 5, 12)
        val oddDay = LocalDate.of(2026, 5, 11)
        assertEquals(
            WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-12", min, max, "2.0"),
            WebDateTimePromptRules.isDateSelectable(WebDateTimePromptRules.dateToUtcMillis(evenDay), min, max, "2.0"),
        )
        assertTrue(WebDateTimePromptRules.isDateSelectable(WebDateTimePromptRules.dateToUtcMillis(evenDay), min, max, "2.0"))
        assertEquals(
            WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Date, "2026-05-11", min, max, "2.0"),
            WebDateTimePromptRules.isDateSelectable(WebDateTimePromptRules.dateToUtcMillis(oddDay), min, max, "2.0"),
        )
        assertFalse(WebDateTimePromptRules.isDateSelectable(WebDateTimePromptRules.dateToUtcMillis(oddDay), min, max, "2.0"))
    }

    @Test
    fun `time validation handles normal ranges and overnight wrap-around`() {
        assertEquals(LocalTime.of(9, 30, 15), WebDateTimePromptRules.parseTime("09:30:15"))
        assertEquals("09:30", WebDateTimePromptRules.formatTime(LocalTime.of(9, 30, 15), includeSeconds = false))
        assertEquals("09:30:15", WebDateTimePromptRules.formatTime(LocalTime.of(9, 30, 15), includeSeconds = true))

        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "09:30", "09:00", "17:00", "900"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "09:10", "09:00", "17:00", "900"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "18:00", "09:00", "17:00", "900"))

        // Overnight range: 22:00 through 06:00 next day, 1-hour step
        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "22:00", "22:00", "06:00", "3600"))
        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "02:00", "22:00", "06:00", "3600"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "02:30", "22:00", "06:00", "3600"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Time, "12:00", "22:00", "06:00", "3600"))
    }

    @Test
    fun `datetime-local validation and formatting honor constraints`() {
        val dt = LocalDateTime.of(2026, 6, 1, 14, 30, 45)
        assertEquals(dt, WebDateTimePromptRules.parseDateTimeLocal("2026-06-01T14:30:45"))
        assertEquals(dt, WebDateTimePromptRules.parseDateTimeLocal("2026-06-01 14:30:45"))
        assertEquals("2026-06-01T14:30", WebDateTimePromptRules.formatDateTimeLocal(dt, includeSeconds = false))
        assertEquals("2026-06-01T14:30:45", WebDateTimePromptRules.formatDateTimeLocal(dt, includeSeconds = true))

        assertTrue(
            WebDateTimePromptRules.isValid(
                BrowserWebDateTimeKind.DateTimeLocal,
                "2026-06-01T14:30",
                min = "2026-06-01T14:00",
                max = "2026-06-01T16:00",
                step = "1800",
            ),
        )
        assertFalse(
            WebDateTimePromptRules.isValid(
                BrowserWebDateTimeKind.DateTimeLocal,
                "2026-06-01T14:15",
                min = "2026-06-01T14:00",
                max = "2026-06-01T16:00",
                step = "1800",
            ),
        )
    }

    @Test
    fun `month parsing and validation honor min max and step`() {
        assertEquals(YearMonth.of(2026, 4), WebDateTimePromptRules.parseMonth("2026-04"))
        assertNull(WebDateTimePromptRules.parseMonth("2026-13"))
        assertEquals("2026-04", WebDateTimePromptRules.formatMonth(YearMonth.of(2026, 4)))

        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Month, "2026-07", "2026-01", "2026-12", "3"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Month, "2026-05", "2026-01", "2026-12", "3"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Month, "2025-12", "2026-01", "2026-12", "1"))
    }

    @Test
    fun `week parsing and validation handle ISO week-year boundaries`() {
        // 2020 is an ISO leap-week year (53 weeks); 2021 only has 52 weeks.
        assertEquals(LocalDate.of(2020, 12, 28), WebDateTimePromptRules.parseWeek("2020-W53"))
        assertNull(WebDateTimePromptRules.parseWeek("2021-W53"))
        assertEquals("2020-W53", WebDateTimePromptRules.formatWeek(LocalDate.of(2021, 1, 3)))
        assertEquals("2025-W01", WebDateTimePromptRules.formatWeek(LocalDate.of(2024, 12, 30)))

        assertTrue(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Week, "2026-W05", "2026-W01", "2026-W10", "2"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Week, "2026-W04", "2026-W01", "2026-W10", "2"))
        assertFalse(WebDateTimePromptRules.isValid(BrowserWebDateTimeKind.Week, "2026-W11", "2026-W01", "2026-W10", "2"))
    }

    @Test
    fun `shouldShowSeconds detects sub-minute steps and explicit seconds`() {
        assertFalse(WebDateTimePromptRules.shouldShowSeconds("12:00", "08:00", "18:00", "60"))
        assertFalse(WebDateTimePromptRules.shouldShowSeconds("12:00", null, null, "any"))
        assertTrue(WebDateTimePromptRules.shouldShowSeconds("12:00", null, null, "1"))
        assertTrue(WebDateTimePromptRules.shouldShowSeconds("12:00", null, null, "90"))
        assertTrue(WebDateTimePromptRules.shouldShowSeconds("12:00:30", null, null, null))
        assertTrue(WebDateTimePromptRules.shouldShowSeconds(null, "08:00:05", null, null))
        assertTrue(WebDateTimePromptRules.shouldShowSeconds(null, null, "2026-05-01T18:00:10", null))
    }

    @Test
    fun `defaultInitialValue clamps to min and max across all kinds`() {
        val now = LocalDateTime.of(2026, 5, 15, 12, 0, 0)

        assertEquals(
            "2026-06-01",
            WebDateTimePromptRules.defaultInitialValue(BrowserWebDateTimeKind.Date, null, "2026-06-01", "2026-06-30", now),
        )
        assertEquals(
            "2026-04-30",
            WebDateTimePromptRules.defaultInitialValue(BrowserWebDateTimeKind.Date, null, "2026-04-01", "2026-04-30", now),
        )
        assertEquals(
            "22:00",
            WebDateTimePromptRules.defaultInitialValue(BrowserWebDateTimeKind.Time, null, "22:00", "06:00", now),
        )
        assertEquals(
            "2026-06-01T09:00",
            WebDateTimePromptRules.defaultInitialValue(
                BrowserWebDateTimeKind.DateTimeLocal,
                null,
                "2026-06-01T09:00",
                "2026-06-02T17:00",
                now,
            ),
        )
        assertEquals(
            "2026-07",
            WebDateTimePromptRules.defaultInitialValue(BrowserWebDateTimeKind.Month, null, "2026-07", "2026-09", now),
        )
        assertEquals(
            "2026-W25",
            WebDateTimePromptRules.defaultInitialValue(BrowserWebDateTimeKind.Week, null, "2026-W25", "2026-W30", now),
        )

        // Regression: defaultInitialValue forwards stepValue so sub-minute steps preserve :ss.
        val nowWithSeconds = LocalDateTime.of(2026, 5, 15, 12, 34, 56)
        assertEquals(
            "12:34:56",
            WebDateTimePromptRules.defaultInitialValue(
                kind = BrowserWebDateTimeKind.Time,
                defaultValue = null,
                minValue = null,
                maxValue = null,
                now = nowWithSeconds,
                stepValue = "0.5",
            ),
        )
    }

    @Test
    fun `WebColorPromptRules normalizes hex colors and converts RGB cleanly`() {
        assertEquals("#aabbcc", WebColorPromptRules.normalizeHexColor(" #AbC "))
        assertEquals("#1a2b3c", WebColorPromptRules.normalizeHexColor("#1A2B3C"))
        assertNull(WebColorPromptRules.normalizeHexColor(null))
        assertNull(WebColorPromptRules.normalizeHexColor(""))
        assertNull(WebColorPromptRules.normalizeHexColor("#1234"))
        assertNull(WebColorPromptRules.normalizeHexColor("123456"))
        assertNull(WebColorPromptRules.normalizeHexColor("#gggggg"))

        assertEquals(Triple(59, 130, 246), WebColorPromptRules.hexToRgb("#3B82F6"))
        assertNull(WebColorPromptRules.hexToRgb("invalid"))
        assertEquals("#ff007f", WebColorPromptRules.rgbToHex(300, -5, 127))
    }
}
