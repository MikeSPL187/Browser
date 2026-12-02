package dev.sk2andy.materialbrowser.browser

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

internal object WebColorPromptRules {
    private val SHORT_HEX = Regex("^#([0-9a-fA-F]{3})$")
    private val FULL_HEX = Regex("^#([0-9a-fA-F]{6})$")

    fun normalizeHexColor(raw: String?): String? {
        val candidate = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        FULL_HEX.matchEntire(candidate)?.let { match ->
            return "#${match.groupValues[1].lowercase(Locale.ROOT)}"
        }
        SHORT_HEX.matchEntire(candidate)?.let { match ->
            val digits = match.groupValues[1].lowercase(Locale.ROOT)
            return buildString(7) {
                append('#')
                digits.forEach { ch ->
                    append(ch)
                    append(ch)
                }
            }
        }
        return null
    }

    fun hexToRgb(hex: String): Triple<Int, Int, Int>? {
        val normalized = normalizeHexColor(hex) ?: return null
        val r = normalized.substring(1, 3).toInt(16)
        val g = normalized.substring(3, 5).toInt(16)
        val b = normalized.substring(5, 7).toInt(16)
        return Triple(r, g, b)
    }

    fun rgbToHex(r: Int, g: Int, b: Int): String = String.format(
        Locale.ROOT,
        "#%02x%02x%02x",
        r.coerceIn(0, 255),
        g.coerceIn(0, 255),
        b.coerceIn(0, 255),
    )
}

internal object WebDateTimePromptRules {
    private val DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val TIME_REGEX = Regex("""^\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?$""")
    private val DATE_TIME_REGEX = Regex("""^(\d{4}-\d{2}-\d{2})[Tt ](\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?)$""")
    private val MONTH_REGEX = Regex("""^(\d{4})-(\d{2})$""")
    private val WEEK_REGEX = Regex("""^(\d{4})-[Ww](\d{2})$""")
    private val SECONDS_REGEX = Regex("""\d{2}:\d{2}:\d{2}""")

    private val EPOCH_DATE: LocalDate = LocalDate.of(1970, 1, 1)
    private val EPOCH_TIME: LocalTime = LocalTime.MIDNIGHT
    private val EPOCH_DATE_TIME: LocalDateTime = LocalDateTime.of(1970, 1, 1, 0, 0)
    private val EPOCH_MONTH: YearMonth = YearMonth.of(1970, 1)
    private val EPOCH_WEEK_MONDAY: LocalDate = LocalDate.of(1969, 12, 29)
    private const val SECONDS_PER_DAY = 86_400L

    fun parseDate(raw: String?): LocalDate? {
        val candidate = raw?.trim()?.takeIf { DATE_REGEX.matches(it) } ?: return null
        return runCatching { LocalDate.parse(candidate, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()
    }

    fun formatDate(date: LocalDate): String = DateTimeFormatter.ISO_LOCAL_DATE.format(date)

    fun parseTime(raw: String?): LocalTime? {
        val candidate = raw?.trim()?.takeIf { TIME_REGEX.matches(it) } ?: return null
        return runCatching { LocalTime.parse(candidate, DateTimeFormatter.ISO_LOCAL_TIME) }.getOrNull()
    }

    fun formatTime(time: LocalTime, includeSeconds: Boolean): String = if (includeSeconds) {
        String.format(Locale.ROOT, "%02d:%02d:%02d", time.hour, time.minute, time.second)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
    }

    fun parseDateTimeLocal(raw: String?): LocalDateTime? {
        val candidate = raw?.trim() ?: return null
        val match = DATE_TIME_REGEX.matchEntire(candidate) ?: return null
        val date = parseDate(match.groupValues[1]) ?: return null
        val time = parseTime(match.groupValues[2]) ?: return null
        return LocalDateTime.of(date, time)
    }

    fun formatDateTimeLocal(dt: LocalDateTime, includeSeconds: Boolean): String =
        "${formatDate(dt.toLocalDate())}T${formatTime(dt.toLocalTime(), includeSeconds)}"

    fun parseMonth(raw: String?): YearMonth? {
        val candidate = raw?.trim() ?: return null
        val match = MONTH_REGEX.matchEntire(candidate) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        return runCatching { YearMonth.of(year, month) }.getOrNull()
    }

    fun formatMonth(ym: YearMonth): String =
        String.format(Locale.ROOT, "%04d-%02d", ym.year, ym.monthValue)

    fun parseWeek(raw: String?): LocalDate? {
        val candidate = raw?.trim() ?: return null
        val match = WEEK_REGEX.matchEntire(candidate) ?: return null
        val weekYear = match.groupValues[1].toIntOrNull() ?: return null
        val week = match.groupValues[2].toIntOrNull() ?: return null
        if (week !in 1..53) return null
        return runCatching {
            LocalDate.of(weekYear, 1, 4)
                .with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, week.toLong())
                .with(DayOfWeek.MONDAY)
        }.getOrNull()?.takeIf { resolved ->
            resolved.get(IsoFields.WEEK_BASED_YEAR) == weekYear &&
                resolved.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) == week
        }
    }

    fun formatWeek(mondayOrAnyDate: LocalDate): String {
        val weekYear = mondayOrAnyDate.get(IsoFields.WEEK_BASED_YEAR)
        val week = mondayOrAnyDate.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
        return String.format(Locale.ROOT, "%04d-W%02d", weekYear, week)
    }

    fun dateToUtcMillis(date: LocalDate): Long =
        date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun utcMillisToDate(utcMillis: Long): LocalDate =
        Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()

    fun isDateSelectable(utcMillis: Long, min: String?, max: String?, step: String?): Boolean {
        val date = utcMillisToDate(utcMillis)
        val minDate = parseDate(min)
        val maxDate = parseDate(max)
        if (minDate != null && date < minDate) return false
        if (maxDate != null && date > maxDate) return false
        val stepDays = parsePositiveStep(step)
            ?.takeIf { it >= 1.0 && it % 1.0 == 0.0 }
            ?.toLong()
            ?: return true
        val base = minDate ?: EPOCH_DATE
        return Math.floorMod(date.toEpochDay() - base.toEpochDay(), stepDays) == 0L
    }

    fun isYearSelectable(year: Int, minYear: Int?, maxYear: Int?): Boolean =
        (minYear == null || year >= minYear) && (maxYear == null || year <= maxYear)

    fun isValid(
        kind: BrowserWebDateTimeKind,
        value: String,
        min: String?,
        max: String?,
        step: String?,
    ): Boolean = when (kind) {
        BrowserWebDateTimeKind.Date -> isDateValid(value, min, max, step)
        BrowserWebDateTimeKind.Time -> isTimeValid(value, min, max, step)
        BrowserWebDateTimeKind.DateTimeLocal -> isDateTimeLocalValid(value, min, max, step)
        BrowserWebDateTimeKind.Month -> isMonthValid(value, min, max, step)
        BrowserWebDateTimeKind.Week -> isWeekValid(value, min, max, step)
    }

    fun shouldShowSeconds(
        defaultValue: String?,
        minValue: String?,
        maxValue: String?,
        stepValue: String?,
    ): Boolean {
        val step = parsePositiveStep(stepValue)
        if (step != null && (step < 60.0 || !isMultipleOf(step, 60.0))) return true
        return listOfNotNull(defaultValue, minValue, maxValue).any { raw ->
            SECONDS_REGEX.containsMatchIn(raw)
        }
    }

    fun defaultInitialValue(
        kind: BrowserWebDateTimeKind,
        defaultValue: String?,
        minValue: String?,
        maxValue: String?,
        now: LocalDateTime = LocalDateTime.now(),
        stepValue: String? = null,
    ): String {
        val includeSeconds = shouldShowSeconds(defaultValue, minValue, maxValue, stepValue)
        return when (kind) {
            BrowserWebDateTimeKind.Date -> {
                val parsed = parseDate(defaultValue)
                if (parsed != null) {
                    formatDate(parsed)
                } else {
                    val minDate = parseDate(minValue)
                    val maxDate = parseDate(maxValue)
                    var candidate = now.toLocalDate()
                    if (minDate != null && candidate < minDate) candidate = minDate
                    if (maxDate != null && candidate > maxDate) candidate = maxDate
                    formatDate(candidate)
                }
            }

            BrowserWebDateTimeKind.Time -> {
                val parsed = parseTime(defaultValue)
                if (parsed != null) {
                    formatTime(parsed, includeSeconds)
                } else {
                    val minTime = parseTime(minValue)
                    val maxTime = parseTime(maxValue)
                    var candidate = now.toLocalTime().withNano(0)
                    if (!includeSeconds) candidate = candidate.withSecond(0)
                    if (minTime != null && maxTime != null && minTime > maxTime) {
                        if (candidate < minTime && candidate > maxTime) candidate = minTime
                    } else {
                        if (minTime != null && candidate < minTime) candidate = minTime
                        if (maxTime != null && candidate > maxTime) candidate = maxTime
                    }
                    formatTime(candidate, includeSeconds)
                }
            }

            BrowserWebDateTimeKind.DateTimeLocal -> {
                val parsed = parseDateTimeLocal(defaultValue)
                if (parsed != null) {
                    formatDateTimeLocal(parsed, includeSeconds)
                } else {
                    val minDt = parseDateTimeLocal(minValue)
                    val maxDt = parseDateTimeLocal(maxValue)
                    var candidate = now.withNano(0)
                    if (!includeSeconds) candidate = candidate.withSecond(0)
                    if (minDt != null && candidate < minDt) candidate = minDt
                    if (maxDt != null && candidate > maxDt) candidate = maxDt
                    formatDateTimeLocal(candidate, includeSeconds)
                }
            }

            BrowserWebDateTimeKind.Month -> {
                val parsed = parseMonth(defaultValue)
                if (parsed != null) {
                    formatMonth(parsed)
                } else {
                    val minMonth = parseMonth(minValue)
                    val maxMonth = parseMonth(maxValue)
                    var candidate = YearMonth.from(now)
                    if (minMonth != null && candidate < minMonth) candidate = minMonth
                    if (maxMonth != null && candidate > maxMonth) candidate = maxMonth
                    formatMonth(candidate)
                }
            }

            BrowserWebDateTimeKind.Week -> {
                val parsed = parseWeek(defaultValue)
                if (parsed != null) {
                    formatWeek(parsed)
                } else {
                    val minWeek = parseWeek(minValue)
                    val maxWeek = parseWeek(maxValue)
                    var candidate = now.toLocalDate().with(DayOfWeek.MONDAY)
                    if (minWeek != null && candidate < minWeek) candidate = minWeek
                    if (maxWeek != null && candidate > maxWeek) candidate = maxWeek
                    formatWeek(candidate)
                }
            }
        }
    }

    private fun isDateValid(value: String, min: String?, max: String?, step: String?): Boolean {
        val date = parseDate(value) ?: return false
        val minDate = parseDate(min)
        val maxDate = parseDate(max)
        if (minDate != null && date < minDate) return false
        if (maxDate != null && date > maxDate) return false
        val stepDays = parsePositiveStep(step) ?: return true
        val base = minDate ?: EPOCH_DATE
        return isStepAligned(date.toEpochDay() - base.toEpochDay(), stepDays)
    }

    private fun isTimeValid(value: String, min: String?, max: String?, step: String?): Boolean {
        val time = parseTime(value) ?: return false
        val minTime = parseTime(min)
        val maxTime = parseTime(max)
        if (minTime != null && maxTime != null && minTime > maxTime) {
            if (time < minTime && time > maxTime) return false
        } else {
            if (minTime != null && time < minTime) return false
            if (maxTime != null && time > maxTime) return false
        }
        val stepSeconds = parsePositiveStep(step) ?: return true
        val base = minTime ?: EPOCH_TIME
        val deltaMillis = if (minTime != null && maxTime != null && minTime > maxTime && time < minTime) {
            (SECONDS_PER_DAY * 1_000L - Duration.between(LocalTime.MIDNIGHT, base).toMillis()) +
                Duration.between(LocalTime.MIDNIGHT, time).toMillis()
        } else {
            Duration.between(base, time).toMillis()
        }
        return isMillisStepAligned(deltaMillis, stepSeconds)
    }

    private fun isDateTimeLocalValid(value: String, min: String?, max: String?, step: String?): Boolean {
        val dt = parseDateTimeLocal(value) ?: return false
        val minDt = parseDateTimeLocal(min)
        val maxDt = parseDateTimeLocal(max)
        if (minDt != null && dt < minDt) return false
        if (maxDt != null && dt > maxDt) return false
        val stepSeconds = parsePositiveStep(step) ?: return true
        val base = minDt ?: EPOCH_DATE_TIME
        val deltaMillis = Duration.between(base, dt).toMillis()
        return isMillisStepAligned(deltaMillis, stepSeconds)
    }

    private fun isMonthValid(value: String, min: String?, max: String?, step: String?): Boolean {
        val ym = parseMonth(value) ?: return false
        val minMonth = parseMonth(min)
        val maxMonth = parseMonth(max)
        if (minMonth != null && ym < minMonth) return false
        if (maxMonth != null && ym > maxMonth) return false
        val stepMonths = parsePositiveStep(step) ?: return true
        val base = minMonth ?: EPOCH_MONTH
        val deltaMonths = (ym.year - base.year) * 12L + (ym.monthValue - base.monthValue)
        return isStepAligned(deltaMonths, stepMonths)
    }

    private fun isWeekValid(value: String, min: String?, max: String?, step: String?): Boolean {
        val weekMonday = parseWeek(value) ?: return false
        val minMonday = parseWeek(min)
        val maxMonday = parseWeek(max)
        if (minMonday != null && weekMonday < minMonday) return false
        if (maxMonday != null && weekMonday > maxMonday) return false
        val stepWeeks = parsePositiveStep(step) ?: return true
        val base = minMonday ?: EPOCH_WEEK_MONDAY
        val deltaWeeks = ChronoUnit.WEEKS.between(base, weekMonday)
        return isStepAligned(deltaWeeks, stepWeeks)
    }

    private fun parsePositiveStep(raw: String?): Double? {
        val candidate = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (candidate.equals("any", ignoreCase = true)) return null
        val parsed = candidate.toDoubleOrNull() ?: return null
        return parsed.takeIf { it.isFinite() && it > 0.0 }
    }

    private fun isStepAligned(delta: Long, step: Double): Boolean {
        val whole = step.toLong()
        if (whole > 0L && step == whole.toDouble()) {
            return Math.floorMod(delta, whole) == 0L
        }
        val quotient = delta.toDouble() / step
        val nearest = quotient.roundToLong()
        return abs(delta.toDouble() - nearest * step) < 1e-6
    }

    private fun isMillisStepAligned(deltaMillis: Long, stepSeconds: Double): Boolean {
        val stepMillisDouble = stepSeconds * 1_000.0
        val wholeMillis = stepMillisDouble.roundToLong()
        if (wholeMillis > 0L && abs(stepMillisDouble - wholeMillis.toDouble()) < 1e-6) {
            return Math.floorMod(deltaMillis, wholeMillis) == 0L
        }
        val deltaSeconds = deltaMillis.toDouble() / 1_000.0
        val nearest = (deltaSeconds / stepSeconds).roundToLong()
        return abs(deltaSeconds - nearest * stepSeconds) < 1e-4
    }

    private fun isMultipleOf(value: Double, divisor: Double): Boolean {
        val nearest = (value / divisor).roundToLong()
        return abs(value - nearest * divisor) < 1e-6
    }
}
