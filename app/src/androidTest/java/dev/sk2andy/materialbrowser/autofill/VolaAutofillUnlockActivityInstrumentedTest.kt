/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VolaAutofillUnlockActivityInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() {
        VolaAutofillUnlockNonces.store.clear()
    }

    @Test
    fun rejectsUnlockIntentMissingAssistStructureAndBurnsNonce() {
        val nonce = VolaAutofillUnlockNonces.store.issue(
            callerPackage = context.packageName,
            targetKey = "https://bank.example.com",
        )
        val launch = Intent(context, VolaAutofillUnlockActivity::class.java)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE, nonce)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER, context.packageName)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET, "https://bank.example.com")

        ActivityScenario.launchActivityForResult<VolaAutofillUnlockActivity>(launch).use { scenario ->
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
        assertFalse(
            "Failed launch must invalidate its nonce so it cannot be replayed",
            VolaAutofillUnlockNonces.store.consume(
                nonce = nonce,
                callerPackage = context.packageName,
                targetKey = "https://bank.example.com",
            ),
        )
    }

    @Test
    fun rejectsForgedCallerExtrasWithoutNonce() {
        val launch = Intent(context, VolaAutofillUnlockActivity::class.java)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER, "com.android.chrome")
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET, "https://bank.example.com")

        ActivityScenario.launchActivityForResult<VolaAutofillUnlockActivity>(launch).use { scenario ->
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
    }

    @Test
    fun basePendingIntentExtrasCannotBeOverwrittenByFillInIntent() {
        val baseIntent = Intent(context, VolaAutofillUnlockActivity::class.java)
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER, "com.bound.caller")
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET, "https://bound.example.com")
            .putExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE, "a".repeat(64))

        val forgedFillIn = Intent()
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER, "com.android.chrome")
            .putExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET, "https://bank.example.com")
            .putExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE, "b".repeat(64))

        baseIntent.fillIn(forgedFillIn, 0)

        assertEquals(
            "com.bound.caller",
            baseIntent.getStringExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER),
        )
        assertEquals(
            "https://bound.example.com",
            baseIntent.getStringExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET),
        )
        assertEquals(
            "a".repeat(64),
            baseIntent.getStringExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE),
        )

        val oneShot = PendingIntent.getActivity(
            context,
            90_001,
            baseIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT,
        )
        oneShot.cancel()
    }
}
