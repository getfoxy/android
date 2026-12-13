package io.islandbitcoin.foxy.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review of P4, M1: SOMETHING NEW's run counts as a background run only with no activity of Foxy's started. A permission
 * dialog, the share sheet or a translucent activity pauses Foxy without stopping it: Foxy is on screen, and a run then
 * would call newBackground in the visible page and park Tor under it at its deadline.
 */
class ForegroundTest {
    @Test
    fun aPausedButStartedActivityIsNotTheBackground() {
        val f = Foreground()
        assertTrue("nothing started: the background", f.background(confirming = false))
        f.activityStarted()
        // resumed, then paused under a permission dialog: still started, still on screen
        assertFalse(f.background(false))
        f.activityStopped()
        assertTrue(f.background(false))
    }

    @Test
    fun anotherOfFoxysActivitiesCountsAndTheCountNeverGoesBelowNothing() {
        val f = Foreground()
        f.activityStarted() // the page's
        f.activityStarted() // the scanner over it
        f.activityStopped() // the page's, under the scanner
        assertFalse("the scanner is still in front", f.background(false))
        f.activityStopped()
        f.activityStopped()
        assertTrue(f.background(false))
        f.activityStarted()
        assertFalse("one stop too many is not carried into the next start", f.background(false))
    }

    @Test
    fun foxysOwnScreenLockConfirmationIsNotTheBackground() {
        assertFalse(Foreground().background(confirming = true))
    }
}
