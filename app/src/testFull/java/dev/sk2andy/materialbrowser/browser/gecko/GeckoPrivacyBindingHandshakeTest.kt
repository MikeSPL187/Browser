package dev.sk2andy.materialbrowser.browser.gecko

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoPrivacyBindingHandshakeTest {
    @Test
    fun `older bound revision waits for current policy acknowledgement`() {
        var state = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())
        val firstAck = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 1)
        state = firstAck.state
        assertTrue(firstAck.startBootstrap)

        state = GeckoPrivacyBindingHandshakeRules.publish(state)
        val authenticated = GeckoPrivacyBindingHandshakeRules.authenticateSession(
            state,
            revision = 1,
        )
        state = authenticated.state
        assertTrue(authenticated.accepted)
        val staleBound = GeckoPrivacyBindingHandshakeRules.bindSession(state, revision = 1)
        state = staleBound.state
        assertTrue(staleBound.accepted)
        assertFalse(state.isReady)

        val currentAck = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 2)
        assertTrue(currentAck.state.isReady)
        assertFalse(currentAck.startBootstrap)
    }

    @Test
    fun `policy updates before first acknowledgement start exactly one bootstrap`() {
        var state = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())
        state = GeckoPrivacyBindingHandshakeRules.publish(state)

        val firstAck = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 1)
        state = firstAck.state
        assertTrue(firstAck.startBootstrap)
        assertFalse(state.isCurrentPolicyAcknowledged)

        val currentAck = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 2)
        assertTrue(currentAck.accepted)
        assertFalse(currentAck.startBootstrap)
        assertTrue(currentAck.state.isCurrentPolicyAcknowledged)
    }

    @Test
    fun `unknown revision and binding before bootstrap remain rejected`() {
        val published = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())

        assertFalse(
            GeckoPrivacyBindingHandshakeRules.authenticateSession(published, revision = 1).accepted,
        )
        assertFalse(
            GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(published, revision = 0).accepted,
        )
        assertFalse(
            GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(published, revision = 2).accepted,
        )
    }

    @Test
    fun `global binding confirmation requires prior session authentication and is single use`() {
        var state = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())
        state = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 1).state

        assertFalse(GeckoPrivacyBindingHandshakeRules.bindSession(state, revision = 1).accepted)
        state = GeckoPrivacyBindingHandshakeRules.authenticateSession(state, revision = 1).state
        val confirmed = GeckoPrivacyBindingHandshakeRules.bindSession(state, revision = 1)

        assertTrue(confirmed.accepted)
        assertTrue(confirmed.state.sessionBound)
        assertFalse(
            GeckoPrivacyBindingHandshakeRules.bindSession(
                confirmed.state,
                revision = 1,
            ).accepted,
        )
    }

    @Test
    fun `fresh binding generation does not inherit authenticated revisions`() {
        var previous = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())
        previous = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(previous, revision = 1).state
        previous = GeckoPrivacyBindingHandshakeRules.authenticateSession(previous, revision = 1).state

        val rebound = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())

        assertFalse(GeckoPrivacyBindingHandshakeRules.bindSession(rebound, revision = 1).accepted)
        assertFalse(rebound.sessionBound)
        assertTrue(previous.authenticatedBindingRevisions.contains(1))
    }

    @Test
    fun `reconnect reset preserves monotonic revisions rejects stale ones and restarts bootstrap`() {
        var state = GeckoPrivacyBindingHandshakeRules.publish(GeckoPrivacyBindingHandshake())
        state = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(state, revision = 1).state
        state = GeckoPrivacyBindingHandshakeRules.authenticateSession(state, revision = 1).state

        val reset = GeckoPrivacyBindingHandshakeRules.resetForReconnect(state)
        assertFalse(reset.bootstrapStarted)
        assertFalse(reset.sessionBound)
        assertFalse(reset.isCurrentPolicyAcknowledged)
        assertFalse(GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(reset, revision = 1).accepted)

        val republished = GeckoPrivacyBindingHandshakeRules.publish(reset)
        assertFalse(
            GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(republished, revision = 1).accepted,
        )
        val ack = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(republished, revision = 2)
        assertTrue(ack.accepted)
        assertTrue(ack.startBootstrap)
        assertFalse(
            GeckoPrivacyBindingHandshakeRules.authenticateSession(ack.state, revision = 1).accepted,
        )
        val auth = GeckoPrivacyBindingHandshakeRules.authenticateSession(ack.state, revision = 2)
        assertTrue(auth.accepted)
        val bound = GeckoPrivacyBindingHandshakeRules.bindSession(auth.state, revision = 2)
        assertTrue(bound.accepted)
        assertTrue(bound.state.isReady)
    }

    @Test
    fun `popup handshake skips bootstrap navigation and becomes ready on policy ack`() {
        val initial = GeckoPrivacyBindingHandshake(requiresSessionBootstrap = false)
        val published = GeckoPrivacyBindingHandshakeRules.publish(initial)
        assertFalse(published.isReady)

        val ack = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(published, revision = 1)
        assertTrue(ack.accepted)
        assertFalse(ack.startBootstrap)
        assertTrue(ack.state.isReady)

        val stale = GeckoPrivacyBindingHandshakeRules.acknowledgePolicy(ack.state, revision = 0)
        assertFalse(stale.accepted)
    }
}
