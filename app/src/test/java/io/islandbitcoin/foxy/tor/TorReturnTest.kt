package io.islandbitcoin.foxy.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The return rules of TorReturn.swift (Build 26) as tor/TorReturn.kt has them,
 * the cases of iOS's TorReturnTests: a route up and brought back moments ago is
 * left alone; a set-up begun moments ago and still moving is left alone; the
 * page's unanswered askings lead to new circuits (SIGNAL NEWNYM) once per return
 * and a minute apart, and only after those to Tor's network off and on, once
 * per return, five minutes apart, never with money out or a host answering; an
 * .onion refused only for want of Tor waits for Tor on its way.
 */
class TorReturnTest {
    @Test
    fun aRouteUpAndOnTheNetworkMomentsAgoIsLeftAlone() {
        assertTrue(TorReturn.returnFindsRouteUp(ready = true, wasParked = false, awayMs = 29_999, sinceBroughtBackMs = null))
        assertFalse("half a minute away: set up again", TorReturn.returnFindsRouteUp(true, false, 30_000, null))
        assertTrue("away long, but brought back on the network moments ago", TorReturn.returnFindsRouteUp(true, false, 120_000, 5_000))
        assertFalse("brought back long ago and away long", TorReturn.returnFindsRouteUp(true, false, 120_000, 60_000))
        assertFalse("parked: the return is what sets it up", TorReturn.returnFindsRouteUp(true, true, 0, 0))
        assertFalse("not up", TorReturn.returnFindsRouteUp(false, false, 0, null))
    }

    @Test
    fun aSetUpBegunMomentsAgoAndStillMovingIsLeftAlone() {
        fun alone(wasParked: Boolean = false, awayMs: Long = 5_000, failed: Boolean = false, stuck: Boolean = false,
                  running: Boolean = true, age: Long? = 4_000, quiet: Long = 500) =
            TorReturn.returnLeavesSetUpAlone(wasParked, awayMs, failed, stuck, running, age, quiet)
        assertTrue("young and moving", alone())
        assertTrue("the focus taken and given back, under a second away", alone(awayMs = 999, age = 60_000, quiet = 60_000))
        assertFalse("parked: never", alone(wasParked = true))
        assertFalse("after a failure: never", alone(failed = true))
        assertFalse("no set-up running", alone(running = false))
        assertFalse("stuck", alone(stuck = true))
        assertFalse("fifteen seconds old", alone(age = TorReturn.YOUNG_SET_UP_MS))
        assertFalse("nothing from Tor for three seconds", alone(quiet = TorReturn.MOVING_WITHIN_MS))
        assertFalse("no age known", alone(age = null))
    }

    @Test
    fun newCircuitsAreAskedForFromLaunchAfterThreeUnansweredAndAMinuteApart() {
        val signals = mutableListOf<Boolean>()
        var link = true
        var took = true
        val r = TorReturn.Rebuild { done ->
            if (!link) return@Rebuild false
            signals.add(true)
            done(took)
            true
        }
        val told = mutableListOf<Boolean>()
        r.told = { told.add(it) }
        // no return needed (REL-CONN-23)
        assertEquals("counted", r.silent(2, now = 0).words)
        assertTrue("nothing asked under three", signals.isEmpty())
        link = false
        assertEquals("no control link", r.silent(3, now = 0).words)
        assertTrue("nothing used up", signals.isEmpty())
        link = true
        assertEquals("rebuilding", r.silent(3, now = 0).words)
        assertEquals(listOf(true), told)
        assertEquals("inside the minute: the second stage's", "asked a moment ago", r.silent(9, now = 1_000).words)
        // a return inside the minute: still cooling down, across returns too
        r.returned()
        assertEquals("asked a moment ago", r.silent(3, now = TorReturn.REBUILD_COOL_DOWN_MS - 1).words)
        took = false
        assertEquals("a minute on: asked again", "rebuilding", r.silent(3, now = TorReturn.REBUILD_COOL_DOWN_MS).words)
        assertEquals("Tor's NO is said in the log, and the asking is used up all the same", listOf(true, false), told)
        assertEquals(2, signals.size)
        // the same stall still going ten minutes in: asked again, where it was once a return
        assertEquals("rebuilding", r.silent(40, now = 10 * TorReturn.REBUILD_COOL_DOWN_MS).words)
        assertEquals(3, signals.size)
    }

    @Test
    fun theSecondStageIsTheNetworkOffAndOnOnlyAfterNewCircuitsAndThreeMoreWithinTwentySeconds() {
        var nudges = 0
        var link = true
        val s = TorReturn.Restart {
            if (!link) return@Restart false
            nudges++
            true
        }
        s.returned()
        assertEquals("no new circuits asked for on this return", s.silent(now = 0, lastNudge = null, moneyOut = false).words)
        s.rebuilt(now = 1_000)
        assertEquals("counted after new circuits", s.silent(1_000, null, false).words)
        assertEquals("counted after new circuits", s.silent(2_000, null, false).words)
        // the third, more than twenty seconds after the first: the first falls out of the window
        assertEquals("counted after new circuits", s.silent(21_001, null, false).words)
        assertEquals(0, nudges)
        assertEquals("Tor's connections started again a moment ago", s.silent(22_000, lastNudge = 22_000 - TorReturn.RESTART_COOL_DOWN_MS + 1, moneyOut = false).words)
        assertEquals("money in flight", s.silent(23_000, null, moneyOut = true).words)
        link = false
        assertEquals("no control link", s.silent(24_000, null, false).words)
        link = true
        assertEquals(0, nudges)
        assertEquals("restarting", s.silent(25_000, lastNudge = 25_000 - TorReturn.RESTART_COOL_DOWN_MS, moneyOut = false).words)
        assertEquals(1, nudges)
        assertEquals("already restarted on this return", s.silent(26_000, null, false).words)
        // a new return starts over; a host answering stops the second stage for that return
        s.returned()
        s.rebuilt(now = 30_000)
        s.answered()
        assertTrue(s.hostAnswered)
        assertEquals("a host answered since the return", s.silent(30_000, null, false).words)
        assertEquals("a host answered since the return", s.silent(31_000, null, false).words)
        assertEquals("a host answered since the return", s.silent(32_000, null, false).words)
        assertEquals(1, nudges)
        s.returned()
        assertFalse(s.hostAnswered)
    }

    @Test
    fun everyAnswerIsOneTheContractLists() {
        val words = TorReturn.Rebuild.Answer.values().map { it.words } + TorReturn.Restart.Answer.values().map { it.words }
        assertEquals(
            setOf(
                "rebuilding", "counted", "asked a moment ago", "no control link",
                "restarting", "counted after new circuits", "no new circuits asked for on this return", "a host answered since the return",
                "already restarted on this return", "Tor's connections started again a moment ago", "money in flight",
            ),
            words.toSet(),
        )
    }

    @Test
    fun anOnionRefusedOnlyForWantOfTorWaitsForTorOnItsWay() {
        val needs = "An .onion address needs Tor, and Foxy is not connected to Tor."
        var problem: String? = needs
        var coming = true
        var waited: (() -> Unit)? = null
        val answers = mutableListOf<String?>()
        fun ask() = TorReturn.onionWhenTorIsBack({ problem }, needs, { coming }, { then -> waited = then }) { answers.add(it) }
        ask()
        assertTrue("not answered while it waits", answers.isEmpty())
        problem = null
        waited!!()
        assertEquals("checked once more when Tor is up", listOf<String?>(null), answers)
        // Tor not on its way: refused at once
        answers.clear()
        waited = null
        problem = needs
        coming = false
        ask()
        assertEquals(listOf<String?>(needs), answers)
        assertEquals(null, waited)
        // any other refusal: at once, Tor or not
        answers.clear()
        coming = true
        problem = "That is not a mint address Foxy will use."
        ask()
        assertEquals(listOf<String?>(problem), answers)
        assertEquals(null, waited)
    }
}
