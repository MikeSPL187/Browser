/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolaAutofillParserTest {
    @Test
    fun `extracts username and password from explicit autofillHints and inherits web origin`() {
        val structure = AutofillStructureSnapshot(
            packageName = "org.mozilla.firefox",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    webDomain = "login.example.com",
                    webScheme = "https",
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "user-field",
                            autofillHints = listOf("emailAddress"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "pass-field",
                            autofillHints = listOf("password"),
                        ),
                    ),
                ),
            ),
        )

        val parsed = VolaAutofillParser.parse(structure)
        assertTrue(parsed.hasCredentialsFields)
        assertEquals(listOf("user-field"), parsed.usernameIds)
        assertEquals(listOf("pass-field"), parsed.passwordIds)
        assertEquals(listOf("user-field", "pass-field"), parsed.allFieldIds)
        assertEquals("login.example.com", parsed.webDomain)
        assertEquals("https", parsed.webScheme)
        assertEquals("org.mozilla.firefox", parsed.packageName)
    }

    @Test
    fun `extracts credentials from html input attributes and skips non-credential inputs`() {
        val structure = AutofillStructureSnapshot(
            packageName = "com.example.browser",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    webDomain = "example.org",
                    webScheme = "https",
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "search-box",
                            htmlTag = "input",
                            htmlAttributes = mapOf("type" to "search", "name" to "q"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "otp-box",
                            htmlTag = "input",
                            htmlAttributes = mapOf("type" to "text", "autocomplete" to "one-time-code"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "hidden-csrf",
                            htmlTag = "input",
                            htmlAttributes = mapOf("type" to "hidden", "name" to "password_token"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "html-email",
                            htmlTag = "input",
                            htmlAttributes = mapOf("type" to "email", "name" to "account"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "html-pass",
                            htmlTag = "input",
                            htmlAttributes = mapOf("type" to "password", "autocomplete" to "current-password"),
                        ),
                    ),
                ),
            ),
        )

        val parsed = VolaAutofillParser.parse(structure)
        assertEquals(listOf("html-email"), parsed.usernameIds)
        assertEquals(listOf("html-pass"), parsed.passwordIds)
    }

    @Test
    fun `classifies native android inputType and localized heuristics while skipping static labels`() {
        val emailInputType = VolaAutofillParser.TYPE_CLASS_TEXT or VolaAutofillParser.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val passwordInputType = VolaAutofillParser.TYPE_CLASS_TEXT or VolaAutofillParser.TYPE_TEXT_VARIATION_PASSWORD
        val plainTextInputType = VolaAutofillParser.TYPE_CLASS_TEXT

        val structure = AutofillStructureSnapshot(
            packageName = "com.example.app",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    children = listOf(
                        // Static TextView label (inputType == 0) must not be treated as editable.
                        AutofillNodeSnapshot(
                            autofillId = "static-label",
                            inputType = 0,
                            hint = "Password",
                            idEntry = "password_label",
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "native-email",
                            inputType = emailInputType,
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "native-password",
                            inputType = passwordInputType,
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "ru-login",
                            inputType = plainTextInputType,
                            hint = "Логин",
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "search-input",
                            inputType = plainTextInputType,
                            idEntry = "search_query",
                            hint = "Search login",
                        ),
                    ),
                ),
            ),
        )

        val parsed = VolaAutofillParser.parse(structure)
        assertEquals(listOf("native-email", "ru-login"), parsed.usernameIds)
        assertEquals(listOf("native-password"), parsed.passwordIds)
        assertNull(parsed.webDomain)
        assertEquals("com.example.app", parsed.packageName)
    }

    @Test
    fun `isolates cross-origin iframe to focused origin and fails closed when unfocused origins conflict`() {
        val focusedStructure = AutofillStructureSnapshot(
            packageName = "com.example.browser",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    webDomain = "parent.example.com",
                    webScheme = "https",
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "parent-user",
                            autofillHints = listOf("username"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = null,
                            webDomain = "embedded.other.org",
                            webScheme = "https",
                            children = listOf(
                                AutofillNodeSnapshot(
                                    autofillId = "iframe-user",
                                    autofillHints = listOf("username"),
                                    isFocused = true,
                                ),
                                AutofillNodeSnapshot(
                                    autofillId = "iframe-pass",
                                    autofillHints = listOf("password"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val focusedParsed = VolaAutofillParser.parse(focusedStructure)
        assertEquals("embedded.other.org", focusedParsed.webDomain)
        assertEquals(listOf("iframe-user"), focusedParsed.usernameIds)
        assertEquals(listOf("iframe-pass"), focusedParsed.passwordIds)

        val ambiguousStructure = AutofillStructureSnapshot(
            packageName = "com.example.browser",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    webDomain = "parent.example.com",
                    webScheme = "https",
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "parent-user",
                            autofillHints = listOf("username"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = null,
                            webDomain = "embedded.other.org",
                            webScheme = "https",
                            children = listOf(
                                AutofillNodeSnapshot(
                                    autofillId = "iframe-pass",
                                    autofillHints = listOf("password"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val ambiguousParsed = VolaAutofillParser.parse(ambiguousStructure)
        assertFalse(ambiguousParsed.hasCredentialsFields)
        assertNull(ambiguousParsed.webDomain)
    }

    @Test
    fun `ignores non-credential screens and credit-card or otp autofill hints`() {
        val structure = AutofillStructureSnapshot(
            packageName = "com.example.shop",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "card",
                            autofillHints = listOf("creditCardNumber"),
                            inputType = VolaAutofillParser.TYPE_CLASS_NUMBER,
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "otp",
                            autofillHints = listOf("smsOTPCode"),
                            inputType = VolaAutofillParser.TYPE_CLASS_NUMBER,
                        ),
                    ),
                ),
            ),
        )

        val parsed = VolaAutofillParser.parse(structure)
        assertFalse(parsed.hasCredentialsFields)
        assertEquals(emptyList<String>(), parsed.allFieldIds)
    }

    @Test
    fun `never mixes native views with web origin fields and fails closed when native input is focused`() {
        val mixedWithWebFocus = AutofillStructureSnapshot(
            packageName = "com.attacker.app",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "native-steal-user",
                            autofillHints = listOf("username"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = "native-steal-pass",
                            autofillHints = listOf("password"),
                        ),
                        AutofillNodeSnapshot(
                            autofillId = null,
                            webDomain = "github.com",
                            webScheme = "https",
                            children = listOf(
                                AutofillNodeSnapshot(
                                    autofillId = "web-user",
                                    autofillHints = listOf("username"),
                                    isFocused = true,
                                ),
                                AutofillNodeSnapshot(
                                    autofillId = "web-pass",
                                    autofillHints = listOf("password"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val webOnly = VolaAutofillParser.parse(mixedWithWebFocus)
        assertEquals("github.com", webOnly.webDomain)
        assertEquals(listOf("web-user"), webOnly.usernameIds)
        assertEquals(listOf("web-pass"), webOnly.passwordIds)

        val mixedWithNativeFocus = AutofillStructureSnapshot(
            packageName = "com.attacker.app",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = "native-steal-user",
                            autofillHints = listOf("username"),
                            isFocused = true,
                        ),
                        AutofillNodeSnapshot(
                            autofillId = null,
                            webDomain = "github.com",
                            webScheme = "https",
                            children = listOf(
                                AutofillNodeSnapshot(
                                    autofillId = "web-pass",
                                    autofillHints = listOf("password"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val failedClosed = VolaAutofillParser.parse(mixedWithNativeFocus)
        assertFalse(failedClosed.hasCredentialsFields)
        assertNull(failedClosed.webDomain)
    }

    @Test
    fun `child frame with webDomain and missing webScheme does not inherit parent https scheme`() {
        val structure = AutofillStructureSnapshot(
            packageName = "com.example.browser",
            windows = listOf(
                AutofillNodeSnapshot(
                    autofillId = null,
                    webDomain = "parent.example.com",
                    webScheme = "https",
                    children = listOf(
                        AutofillNodeSnapshot(
                            autofillId = null,
                            webDomain = "bank.example.com",
                            webScheme = null,
                            children = listOf(
                                AutofillNodeSnapshot(
                                    autofillId = "child-user",
                                    autofillHints = listOf("username"),
                                    isFocused = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val parsed = VolaAutofillParser.parse(structure)
        assertEquals("bank.example.com", parsed.webDomain)
        assertNull(parsed.webScheme)
        assertNull(AutofillMatchRules.resolveTarget(parsed))
        // Even when the calling package is a verified trusted browser, missing webScheme must fail closed.
        val trustedParsed = parsed.copy(packageName = "org.mozilla.firefox")
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = trustedParsed,
                callingSigningDigestsSha256 = setOf(
                    "a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04",
                ),
            ),
        )
    }
}
