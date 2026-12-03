package dev.sk2andy.materialbrowser.baselineprofile

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/** The benchmark build of the GeckoView app (app build type "benchmark", flavor "full"). */
internal const val TARGET_PACKAGE = "io.github.mikespl187.vola.benchmark"

private const val UI_TIMEOUT_MILLIS = 5_000L
private const val PAGE_SETTLE_MILLIS = 6_000L
private const val PAGE_LOAD_TIMEOUT_MILLIS = 15_000L
private const val PAGE_POLL_INTERVAL_MILLIS = 250L

private val FIRST_RUN_BUTTON_PATTERN: Pattern = Pattern.compile(
    "^(Get started|Next|Skip|Not now|Got it|Explore Vola|" +
        "Начать|Далее|Пропустить|Не сейчас|Понятно|К браузеру)$",
)

/** A fresh install first shows the welcome and setup screens (v4 or v5); step past them like a person. */
internal fun MacrobenchmarkScope.passFirstRun() {
    repeat(6) {
        // v4: welcome, setup, lesson; v5 (ui.v5): welcome, «make Vola the default», gesture lesson.
        val button = device.wait(
            Until.findObject(By.text(FIRST_RUN_BUTTON_PATTERN)),
            UI_TIMEOUT_MILLIS / 4,
        ) ?: return
        // The screen can move on between finding the button and tapping it; look again.
        try {
            button.click()
        } catch (_: StaleObjectException) {
            return@repeat
        }
        device.waitForIdle()
    }
}

/** Opens [url] in Vola the way a link from another app does, and waits for the page. */
internal fun MacrobenchmarkScope.openPage(url: String, expectedText: String? = null) {
    startActivityAndWait(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(TARGET_PACKAGE),
    )
    if (expectedText != null) {
        val deadline = SystemClock.uptimeMillis() + PAGE_LOAD_TIMEOUT_MILLIS
        var loaded = false
        while (SystemClock.uptimeMillis() < deadline) {
            if (device.findObject(By.textContains(expectedText)) != null ||
                device.findObject(By.descContains(expectedText)) != null
            ) {
                loaded = true
                break
            }
            SystemClock.sleep(PAGE_POLL_INTERVAL_MILLIS)
        }
        check(loaded) { "Timed out waiting for '$expectedText' while loading $url" }
        device.waitForIdle()
    } else {
        Thread.sleep(PAGE_SETTLE_MILLIS)
    }
}

/** Scrolls the page down and back, the first gestures people make. */
internal fun MacrobenchmarkScope.scrollPage() {
    val width = device.displayWidth
    val height = device.displayHeight
    repeat(2) {
        device.swipe(width / 2, height * 3 / 4, width / 2, height / 3, 20)
        device.waitForIdle()
    }
    device.swipe(width / 2, height / 3, width / 2, height * 3 / 4, 20)
    device.waitForIdle()
}
