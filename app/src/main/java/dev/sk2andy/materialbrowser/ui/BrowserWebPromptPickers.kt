@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.sk2andy.materialbrowser.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DatePicker
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BrowserWebDateTimeKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPrompt
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.WebColorPromptRules
import dev.sk2andy.materialbrowser.browser.WebDateTimePromptRules
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5PromptPickerTokens
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type.tabular
import dev.sk2andy.materialbrowser.ui.theme.v5.VolaV5Theme
import dev.sk2andy.materialbrowser.ui.v5.V5Segmented
import dev.sk2andy.materialbrowser.ui.v5.V5Slider
import dev.sk2andy.materialbrowser.ui.v5.V5_DISABLED_ALPHA
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

internal object BrowserWebPromptPickerTestTags {
    const val DatePicker = "browser_web_prompt_date_picker"
    const val TimePicker = "browser_web_prompt_time_picker"
    const val ColorPicker = "browser_web_prompt_color_picker"
    const val ColorHex = "browser_web_prompt_color_hex"
    const val MonthPicker = "browser_web_prompt_month_picker"
    const val WeekPicker = "browser_web_prompt_week_picker"
    const val DateTimeTabs = "browser_web_prompt_datetime_tabs"
    const val ValidationError = "browser_web_prompt_validation_error"

    fun colorSwatch(hex: String): String =
        "browser_web_prompt_color_swatch_${hex.lowercase(Locale.ROOT)}"

    fun predefinedColorSwatch(hex: String): String =
        "browser_web_prompt_predefined_color_swatch_${hex.lowercase(Locale.ROOT)}"
}

@Composable
internal fun WebDateTimePromptPicker(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val kind = prompt.dateTimeKind ?: BrowserWebDateTimeKind.Date
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (kind) {
            BrowserWebDateTimeKind.Date -> WebDatePickerSection(prompt, value, onValueChange)
            BrowserWebDateTimeKind.Time -> WebTimePickerSection(prompt, value, onValueChange)
            BrowserWebDateTimeKind.DateTimeLocal -> WebDateTimeLocalPickerSection(prompt, value, onValueChange)
            BrowserWebDateTimeKind.Month -> WebMonthPickerSection(prompt, value, onValueChange)
            BrowserWebDateTimeKind.Week -> WebWeekPickerSection(prompt, value, onValueChange)
        }
        val valid = WebDateTimePromptRules.isValid(
            kind = kind,
            value = value,
            min = prompt.minValue,
            max = prompt.maxValue,
            step = prompt.stepValue,
        )
        if (!valid) {
            Text(
                text = stringResource(R.string.web_prompt_datetime_invalid),
                style = V5Theme.type.footnote,
                color = V5Theme.colors.danger,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = V5Spacing.marginPhone)
                    .testTag(BrowserWebPromptPickerTestTags.ValidationError),
            )
        }
    }
}

@Composable
private fun WebDatePickerSection(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val initialDate = remember(prompt.id) {
        WebDateTimePromptRules.parseDate(value) ?: LocalDate.now()
    }
    val minDate = remember(prompt.minValue) { WebDateTimePromptRules.parseDate(prompt.minValue) }
    val maxDate = remember(prompt.maxValue) { WebDateTimePromptRules.parseDate(prompt.maxValue) }
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = WebDateTimePromptRules.dateToUtcMillis(initialDate),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                WebDateTimePromptRules.isDateSelectable(
                    utcMillis = utcTimeMillis,
                    min = prompt.minValue,
                    max = prompt.maxValue,
                    step = prompt.stepValue,
                )

            override fun isSelectableYear(year: Int): Boolean =
                WebDateTimePromptRules.isYearSelectable(year, minDate?.year, maxDate?.year)
        },
    )
    LaunchedEffect(dateState.selectedDateMillis) {
        val selectedMillis = dateState.selectedDateMillis ?: return@LaunchedEffect
        val formatted = WebDateTimePromptRules.formatDate(
            WebDateTimePromptRules.utcMillisToDate(selectedMillis),
        )
        if (formatted != value) onValueChange(formatted)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = V5PromptPickerTokens.datePickerMaxHeight)
            .testTag(BrowserWebPromptPickerTestTags.DatePicker),
    ) {
        DatePicker(
            state = dateState,
            title = null,
            headline = null,
            showModeToggle = false,
        )
    }
}

@Composable
private fun WebTimePickerSection(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val showSeconds = remember(prompt.id, prompt.defaultValue, prompt.minValue, prompt.maxValue, prompt.stepValue) {
        WebDateTimePromptRules.shouldShowSeconds(
            defaultValue = prompt.defaultValue,
            minValue = prompt.minValue,
            maxValue = prompt.maxValue,
            stepValue = prompt.stepValue,
        )
    }
    val initialTime = remember(prompt.id) {
        WebDateTimePromptRules.parseTime(value) ?: LocalTime.NOON
    }
    val timeState = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
        is24Hour = DateFormat.is24HourFormat(LocalContext.current),
    )
    var second by remember(prompt.id) { mutableIntStateOf(initialTime.second) }
    LaunchedEffect(timeState.hour, timeState.minute, second, showSeconds) {
        val next = LocalTime.of(timeState.hour, timeState.minute, if (showSeconds) second else 0)
        val formatted = WebDateTimePromptRules.formatTime(next, showSeconds)
        if (formatted != value) onValueChange(formatted)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Spacing.marginPhone),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        TimePicker(
            state = timeState,
            modifier = Modifier.testTag(BrowserWebPromptPickerTestTags.TimePicker),
        )
        if (showSeconds) {
            SecondsStepperRow(
                second = second,
                onSecondChange = { second = it },
            )
        }
    }
}

@Composable
private fun WebDateTimeLocalPickerSection(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val showSeconds = remember(prompt.id, prompt.defaultValue, prompt.minValue, prompt.maxValue, prompt.stepValue) {
        WebDateTimePromptRules.shouldShowSeconds(
            defaultValue = prompt.defaultValue,
            minValue = prompt.minValue,
            maxValue = prompt.maxValue,
            stepValue = prompt.stepValue,
        )
    }
    val initialDateTime = remember(prompt.id) {
        WebDateTimePromptRules.parseDateTimeLocal(value) ?: LocalDateTime.now().withSecond(0).withNano(0)
    }
    val minDate = remember(prompt.minValue) {
        WebDateTimePromptRules.parseDateTimeLocal(prompt.minValue)?.toLocalDate()
    }
    val maxDate = remember(prompt.maxValue) {
        WebDateTimePromptRules.parseDateTimeLocal(prompt.maxValue)?.toLocalDate()
    }
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = WebDateTimePromptRules.dateToUtcMillis(initialDateTime.toLocalDate()),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val date = WebDateTimePromptRules.utcMillisToDate(utcTimeMillis)
                if (minDate != null && date < minDate) return false
                if (maxDate != null && date > maxDate) return false
                return true
            }

            override fun isSelectableYear(year: Int): Boolean =
                WebDateTimePromptRules.isYearSelectable(year, minDate?.year, maxDate?.year)
        },
    )
    val timeState = rememberTimePickerState(
        initialHour = initialDateTime.hour,
        initialMinute = initialDateTime.minute,
        is24Hour = DateFormat.is24HourFormat(LocalContext.current),
    )
    var second by remember(prompt.id) { mutableIntStateOf(initialDateTime.second) }
    var activeTab by remember(prompt.id) { mutableIntStateOf(0) }

    LaunchedEffect(dateState.selectedDateMillis, timeState.hour, timeState.minute, second, showSeconds) {
        val date = dateState.selectedDateMillis?.let(WebDateTimePromptRules::utcMillisToDate)
            ?: initialDateTime.toLocalDate()
        val time = LocalTime.of(timeState.hour, timeState.minute, if (showSeconds) second else 0)
        val formatted = WebDateTimePromptRules.formatDateTimeLocal(LocalDateTime.of(date, time), showSeconds)
        if (formatted != value) onValueChange(formatted)
    }

    V5Segmented(
        options = listOf(
            stringResource(R.string.web_prompt_datetime_tab_date),
            stringResource(R.string.web_prompt_datetime_tab_time),
        ),
        selectedIndex = activeTab,
        onSelect = { activeTab = it },
        modifier = Modifier
            .padding(horizontal = V5Spacing.marginPhone)
            .testTag(BrowserWebPromptPickerTestTags.DateTimeTabs),
    )
    Text(
        text = value,
        style = V5Theme.type.footnote.tabular(),
        color = V5Theme.colors.labelSecondary,
    )
    if (activeTab == 0) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = V5PromptPickerTokens.datePickerMaxHeight)
                .testTag(BrowserWebPromptPickerTestTags.DatePicker),
        ) {
            DatePicker(
                state = dateState,
                title = null,
                headline = null,
                showModeToggle = false,
            )
        }
    } else {
        TimePicker(
            state = timeState,
            modifier = Modifier.testTag(BrowserWebPromptPickerTestTags.TimePicker),
        )
        if (showSeconds) {
            SecondsStepperRow(
                second = second,
                onSecondChange = { second = it },
            )
        }
    }
}

@Composable
private fun SecondsStepperRow(
    second: Int,
    onSecondChange: (Int) -> Unit,
) {
    val colors = V5Theme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Text(
            text = stringResource(R.string.web_prompt_datetime_seconds_label),
            style = V5Theme.type.callout,
            color = colors.labelSecondary,
        )
        IconButton(onClick = { onSecondChange((second + 59) % 60) }) {
            Icon(
                imageVector = VolaIcons.Remove,
                contentDescription = stringResource(R.string.web_prompt_datetime_seconds_decrease),
                tint = colors.label,
            )
        }
        Text(
            text = String.format(Locale.ROOT, "%02d", second),
            style = V5Theme.type.headline.tabular(),
            color = colors.label,
        )
        IconButton(onClick = { onSecondChange((second + 1) % 60) }) {
            Icon(
                imageVector = VolaIcons.Add,
                contentDescription = stringResource(R.string.web_prompt_datetime_seconds_increase),
                tint = colors.label,
            )
        }
    }
}

@Composable
private fun WebMonthPickerSection(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val colors = V5Theme.colors
    val selectedMonth = WebDateTimePromptRules.parseMonth(value)
    val initialMonth = remember(prompt.id) { selectedMonth ?: YearMonth.now() }
    val minMonth = remember(prompt.minValue) { WebDateTimePromptRules.parseMonth(prompt.minValue) }
    val maxMonth = remember(prompt.maxValue) { WebDateTimePromptRules.parseMonth(prompt.maxValue) }
    var displayYear by remember(prompt.id) { mutableIntStateOf(initialMonth.year) }
    val locale = LocalConfiguration.current.locales[0]

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Spacing.marginPhone)
            .testTag(BrowserWebPromptPickerTestTags.MonthPicker),
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { displayYear -= 1 },
                enabled = minMonth == null || displayYear > minMonth.year,
            ) {
                Icon(
                    imageVector = VolaIcons.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.web_prompt_datetime_year_decrease),
                    tint = colors.label,
                )
            }
            Text(
                text = displayYear.toString(),
                style = V5Theme.type.headline.tabular(),
                color = colors.label,
            )
            IconButton(
                onClick = { displayYear += 1 },
                enabled = maxMonth == null || displayYear < maxMonth.year,
            ) {
                Icon(
                    imageVector = VolaIcons.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.web_prompt_datetime_year_increase),
                    tint = colors.label,
                )
            }
        }
        val rows = (1..12).chunked(V5PromptPickerTokens.monthGridColumns)
        rows.forEach { monthNumbers ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(V5PromptPickerTokens.monthChipSpacing),
            ) {
                monthNumbers.forEach { monthNumber ->
                    val ym = YearMonth.of(displayYear, monthNumber)
                    val formatted = WebDateTimePromptRules.formatMonth(ym)
                    val enabled = WebDateTimePromptRules.isValid(
                        kind = BrowserWebDateTimeKind.Month,
                        value = formatted,
                        min = prompt.minValue,
                        max = prompt.maxValue,
                        step = prompt.stepValue,
                    )
                    val isSelected = ym == selectedMonth
                    val monthName = Month.of(monthNumber).getDisplayName(TextStyle.SHORT, locale)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = V5PromptPickerTokens.monthChipHeight)
                            .clip(V5Theme.shapes.s)
                            .background(if (isSelected) colors.accentFill else colors.fill)
                            .graphicsLayer { alpha = if (enabled) 1f else V5_DISABLED_ALPHA }
                            .clickable(enabled = enabled, role = Role.Button) {
                                onValueChange(formatted)
                            }
                            .semantics { selected = isSelected }
                            .padding(horizontal = V5Spacing.space2, vertical = V5Spacing.space2),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = monthName,
                            style = V5Theme.type.callout.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (isSelected) colors.onAccentFill else colors.label,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebWeekPickerSection(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val initialMonday = remember(prompt.id) {
        WebDateTimePromptRules.parseWeek(value) ?: LocalDate.now().with(DayOfWeek.MONDAY)
    }
    val minMonday = remember(prompt.minValue) { WebDateTimePromptRules.parseWeek(prompt.minValue) }
    val maxMonday = remember(prompt.maxValue) { WebDateTimePromptRules.parseWeek(prompt.maxValue) }
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = WebDateTimePromptRules.dateToUtcMillis(initialMonday),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val date = WebDateTimePromptRules.utcMillisToDate(utcTimeMillis)
                return WebDateTimePromptRules.isValid(
                    kind = BrowserWebDateTimeKind.Week,
                    value = WebDateTimePromptRules.formatWeek(date),
                    min = prompt.minValue,
                    max = prompt.maxValue,
                    step = prompt.stepValue,
                )
            }

            override fun isSelectableYear(year: Int): Boolean =
                WebDateTimePromptRules.isYearSelectable(
                    year = year,
                    minYear = minMonday?.year?.minus(1),
                    maxYear = maxMonday?.year?.plus(1),
                )
        },
    )
    LaunchedEffect(dateState.selectedDateMillis) {
        val selectedMillis = dateState.selectedDateMillis ?: return@LaunchedEffect
        val formatted = WebDateTimePromptRules.formatWeek(
            WebDateTimePromptRules.utcMillisToDate(selectedMillis),
        )
        if (formatted != value) onValueChange(formatted)
    }
    val selectedDate = dateState.selectedDateMillis?.let(WebDateTimePromptRules::utcMillisToDate) ?: initialMonday
    val monday = selectedDate.with(DayOfWeek.MONDAY)
    val sunday = monday.plusDays(6)
    val weekCode = WebDateTimePromptRules.formatWeek(selectedDate)
    Text(
        text = stringResource(
            R.string.web_prompt_datetime_week_summary,
            weekCode,
            WebDateTimePromptRules.formatDate(monday),
            WebDateTimePromptRules.formatDate(sunday),
        ),
        style = V5Theme.type.footnote.tabular(),
        color = V5Theme.colors.labelSecondary,
        modifier = Modifier.padding(horizontal = V5Spacing.marginPhone),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = V5PromptPickerTokens.datePickerMaxHeight)
            .testTag(BrowserWebPromptPickerTestTags.WeekPicker),
    ) {
        DatePicker(
            state = dateState,
            title = null,
            headline = null,
            showModeToggle = false,
        )
    }
}

@Composable
internal fun WebColorPromptPicker(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
) {
    val colors = V5Theme.colors
    val selectedHex = WebColorPromptRules.normalizeHexColor(value)
        ?: WebColorPromptRules.normalizeHexColor(prompt.defaultValue)
        ?: V5PromptPickerTokens.curatedSwatches.first()
    var hsv by remember(prompt.id) { mutableStateOf(hexToHsv(selectedHex)) }
    val previewDescription = stringResource(
        R.string.web_prompt_color_preview_cd,
        selectedHex.uppercase(Locale.ROOT),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Spacing.marginPhone)
            .testTag(BrowserWebPromptPickerTestTags.ColorPicker),
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(V5PromptPickerTokens.colorPreviewHeight)
                    .clip(V5Theme.shapes.s)
                    .background(V5PromptPickerTokens.colorFromHex(selectedHex))
                    .border(V5Spacing.hairline, colors.separator, V5Theme.shapes.s)
                    .semantics { contentDescription = previewDescription },
            )
            Text(
                text = selectedHex.uppercase(Locale.ROOT),
                style = V5Theme.type.headline.tabular(),
                color = colors.label,
                modifier = Modifier.testTag(BrowserWebPromptPickerTestTags.ColorHex),
            )
        }

        if (prompt.predefinedColors.isNotEmpty()) {
            ColorSwatchGrid(
                title = stringResource(R.string.web_prompt_color_page_swatches),
                swatches = prompt.predefinedColors,
                selectedHex = selectedHex,
                swatchTag = BrowserWebPromptPickerTestTags::predefinedColorSwatch,
                onSelect = { hex ->
                    hsv = hexToHsv(hex)
                    onValueChange(hex)
                },
            )
        }

        ColorSwatchGrid(
            title = stringResource(R.string.web_prompt_color_palette),
            swatches = V5PromptPickerTokens.curatedSwatches,
            selectedHex = selectedHex,
            swatchTag = BrowserWebPromptPickerTestTags::colorSwatch,
            onSelect = { hex ->
                hsv = hexToHsv(hex)
                onValueChange(hex)
            },
        )

        HsvSliderRow(
            label = stringResource(R.string.web_prompt_color_hue),
            value = hsv[0],
            valueRange = 0f..360f,
            onValueChange = { hue ->
                val next = floatArrayOf(hue, hsv[1], hsv[2])
                hsv = next
                onValueChange(hsvToHex(next))
            },
        )
        HsvSliderRow(
            label = stringResource(R.string.web_prompt_color_saturation),
            value = hsv[1],
            valueRange = 0f..1f,
            onValueChange = { sat ->
                val next = floatArrayOf(hsv[0], sat, hsv[2])
                hsv = next
                onValueChange(hsvToHex(next))
            },
        )
        HsvSliderRow(
            label = stringResource(R.string.web_prompt_color_brightness),
            value = hsv[2],
            valueRange = 0f..1f,
            onValueChange = { brightness ->
                val next = floatArrayOf(hsv[0], hsv[1], brightness)
                hsv = next
                onValueChange(hsvToHex(next))
            },
        )
    }
}

@Composable
private fun ColorSwatchGrid(
    title: String,
    swatches: List<String>,
    selectedHex: String,
    swatchTag: (String) -> String,
    onSelect: (String) -> Unit,
) {
    val colors = V5Theme.colors
    Column(verticalArrangement = Arrangement.spacedBy(V5Spacing.space2)) {
        Text(
            text = title,
            style = V5Theme.type.footnote,
            color = colors.labelSecondary,
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(V5PromptPickerTokens.colorSwatchSpacing),
            verticalArrangement = Arrangement.spacedBy(V5PromptPickerTokens.colorSwatchSpacing),
        ) {
            swatches.forEach { hex ->
                val isSelected = hex.equals(selectedHex, ignoreCase = true)
                val description = stringResource(
                    R.string.web_prompt_color_swatch_cd,
                    hex.uppercase(Locale.ROOT),
                )
                Box(
                    modifier = Modifier
                        .size(V5Sizes.touchTarget)
                        .clip(V5Theme.shapes.full)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelect(hex) },
                        )
                        .semantics { contentDescription = description }
                        .testTag(swatchTag(hex)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(V5PromptPickerTokens.colorSwatchSize)
                            .border(
                                width = if (isSelected) V5PromptPickerTokens.colorSwatchSelectedBorder else V5Spacing.hairline,
                                color = if (isSelected) colors.label else colors.separator,
                                shape = V5Theme.shapes.full,
                            )
                            .padding(V5PromptPickerTokens.colorSwatchSelectedBorder)
                            .clip(V5Theme.shapes.full)
                            .background(V5PromptPickerTokens.colorFromHex(hex)),
                    )
                }
            }
        }
    }
}

@Composable
private fun HsvSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(V5Spacing.space1)) {
        Text(
            text = label,
            style = V5Theme.type.footnote,
            color = V5Theme.colors.labelSecondary,
        )
        V5Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun hexToHsv(hex: String): FloatArray {
    val rgb = WebColorPromptRules.hexToRgb(hex) ?: Triple(0, 0, 0)
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(rgb.first, rgb.second, rgb.third, hsv)
    return hsv
}

private fun hsvToHex(hsv: FloatArray): String {
    val argb = android.graphics.Color.HSVToColor(hsv)
    return WebColorPromptRules.rgbToHex(
        android.graphics.Color.red(argb),
        android.graphics.Color.green(argb),
        android.graphics.Color.blue(argb),
    )
}

@Preview(name = "Web color picker · light")
@Composable
private fun WebColorPromptPickerLightPreview() {
    VolaV5Theme(dark = false) {
        Box(Modifier.background(V5Theme.colors.background).padding(V5Spacing.marginPhone)) {
            WebColorPromptPicker(
                prompt = BrowserWebPrompt(
                    id = 1L,
                    tabId = "tab",
                    kind = BrowserWebPromptKind.Color,
                    title = null,
                    message = null,
                    defaultValue = "#3b82f6",
                    predefinedColors = listOf("#ef4444", "#22c55e", "#3b82f6"),
                ),
                value = "#3b82f6",
                onValueChange = {},
            )
        }
    }
}

@Preview(name = "Web month picker · dark")
@Composable
private fun WebMonthPromptPickerDarkPreview() {
    VolaV5Theme(dark = true) {
        Box(Modifier.background(V5Theme.colors.background).padding(V5Spacing.marginPhone)) {
            WebDateTimePromptPicker(
                prompt = BrowserWebPrompt(
                    id = 2L,
                    tabId = "tab",
                    kind = BrowserWebPromptKind.DateTime,
                    title = null,
                    message = null,
                    defaultValue = "2026-05",
                    dateTimeKind = BrowserWebDateTimeKind.Month,
                ),
                value = "2026-05",
                onValueChange = {},
            )
        }
    }
}
