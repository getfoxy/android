package io.islandbitcoin.foxy.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The captive-Wi-Fi hint: only Android's own flag shows it, and validated, changed or lost clears it. */
class CaptiveHintTest {
    private val told = mutableListOf<Boolean>()

    @Before fun setUp() {
        CaptiveHint.gone()
        told.clear()
        CaptiveHint.onChange = { told.add(it) }
    }

    @After fun tearDown() {
        CaptiveHint.onChange = null
        CaptiveHint.gone()
    }

    @Test fun onlyWifiFlaggedCaptiveAndNotValidatedIsCaptive() {
        assertTrue(CaptiveHint.of(wifi = true, captivePortal = true, validated = false))
        assertFalse("validated", CaptiveHint.of(wifi = true, captivePortal = true, validated = true))
        assertFalse("not flagged", CaptiveHint.of(wifi = true, captivePortal = false, validated = false))
        assertFalse("cellular is not Wi-Fi", CaptiveHint.of(wifi = false, captivePortal = true, validated = false))
        assertFalse("no capabilities", CaptiveHint.of(null))
    }

    @Test fun captiveThenValidatedClearsTheHint() {
        CaptiveHint.seen(1, true)
        assertTrue(CaptiveHint.captive)
        CaptiveHint.seen(1, true)
        CaptiveHint.seen(1, false)
        assertFalse(CaptiveHint.captive)
        assertEquals("told once each way", listOf(true, false), told)
    }

    @Test fun aChangedNetworkClearsItBeforeItsOwnAnswer() {
        CaptiveHint.seen(1, true)
        CaptiveHint.seen(2, false)
        assertFalse(CaptiveHint.captive)
        assertEquals(listOf(true, false), told)
        // and a new network that is itself captive shows it again
        CaptiveHint.seen(3, true)
        assertEquals(listOf(true, false, true), told)
    }

    @Test fun lostNetworkClearsItAndNothingIsToldWhenNothingChanged() {
        CaptiveHint.gone()
        assertTrue("no hint, nothing told", told.isEmpty())
        CaptiveHint.seen(1, true)
        CaptiveHint.gone()
        assertFalse(CaptiveHint.captive)
        assertEquals(listOf(true, false), told)
    }

    @Test fun tryingAgainFollowsASignInOnly() {
        assertTrue("flag cleared, network still there: signed in", CaptiveHint.retryAfter(on = false, hasNetwork = true))
        assertFalse("flag set", CaptiveHint.retryAfter(on = true, hasNetwork = true))
        assertFalse("cleared because the network went", CaptiveHint.retryAfter(on = false, hasNetwork = false))
    }
}
