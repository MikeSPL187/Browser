package dev.sk2andy.materialbrowser.browser.gecko

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoWebNotificationPresenterTest {
    @Test
    fun `click token validation requires an exact non-empty match`() {
        val expected = "f47ac10b-58cc-4372-a567-0e02b2c3d479"

        assertTrue(
            GeckoWebNotificationPresenter.isAuthorizedClickToken(
                providedToken = expected,
                expectedToken = expected,
            ),
        )
        assertFalse(
            GeckoWebNotificationPresenter.isAuthorizedClickToken(
                providedToken = null,
                expectedToken = expected,
            ),
        )
        assertFalse(
            GeckoWebNotificationPresenter.isAuthorizedClickToken(
                providedToken = "",
                expectedToken = expected,
            ),
        )
        assertFalse(
            GeckoWebNotificationPresenter.isAuthorizedClickToken(
                providedToken = "f47ac10b-58cc-4372-a567-0e02b2c3d470",
                expectedToken = expected,
            ),
        )
        assertFalse(
            GeckoWebNotificationPresenter.isAuthorizedClickToken(
                providedToken = expected,
                expectedToken = "",
            ),
        )
    }
}
