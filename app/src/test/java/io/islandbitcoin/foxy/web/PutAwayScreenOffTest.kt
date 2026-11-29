package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.tor.FakeScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screen going off with Foxy in front (FOXY-HIGH-27): put away at once, not after ProcessLifecycleOwner's 700 ms, and
 * that stop, when it comes, is the same put-away; a screen back on inside the 700 ms (no stop, no start from
 * ProcessLifecycleOwner) is a return when the activity is shown again; under Foxy's own screen-lock confirmation the
 * confirmation's rules decide, as for any stop (PutAwayLeavingTest).
 */
class PutAwayScreenOffTest {
    private val sched = FakeScheduler()
    private val dir = TestSupport.tempDir("screen-off")
    private val vault = SeedVault(dir, FakeKeys()) { sched.now }
    private var parks = 0
    private val backs = mutableListOf<Long>()

    private class FakePage : PutAway.Page {
        override var moneyInFlight = 0
        val evaluated = mutableListOf<String>()
        var letGo = 0
        override fun letGo() { letGo++ }
        override fun keepAwake(on: Boolean) {}
        override fun evaluate(js: String) { evaluated.add(js) }
        override fun read(js: String, answer: (String?) -> Unit) = answer("false")
        override fun pushUptime() {}
        fun count(what: String) = evaluated.count { it.contains(what) }
    }

    private val page = FakePage()
    private var confirming = false
    private val away = PutAway({ page }, vault, parkTor = { parks++ }, torBack = { backs.add(it) }, sched = sched, ownPrompt = { confirming })

    @After
    fun clean() {
        Route.openDoor()
        dir.deleteRecursively()
    }

    @Test
    fun theScreenOffPutsFoxyAwayAtOnceAndTheLaterStopIsTheSame() {
        away.processStarted() // the first start
        val epoch = vault.epochNow
        away.screenOff()
        assertEquals("put away at once: the page is told", 1, page.count("_putAway(true)"))
        assertEquals("the seed kept for the visit goes at once", epoch + 1, vault.epochNow)
        assertEquals(1, page.letGo)
        // ProcessLifecycleOwner's stop, 700 ms later: the same put-away, not a second one
        sched.advance(700)
        away.processStopped()
        assertEquals(1, page.count("_putAway(true)"))
        assertEquals(epoch + 1, vault.epochNow)
        sched.advance(PutAway.FIRST_LOOK_MS + 1_000)
        assertEquals("Tor parked once", 1, parks)
        // the person comes back: ProcessLifecycleOwner's start is the return, and the page locks
        sched.advance(5_000)
        away.processStarted()
        away.shownAgain()
        assertEquals(1, page.count("_resumed("))
        assertEquals(1, backs.size)
    }

    @Test
    fun aScreenBackOnInsideTheWaitIsAReturnWhenTheActivityIsShownAgain() {
        away.processStarted()
        away.screenOff()
        sched.advance(300)
        // ProcessLifecycleOwner sends neither a stop nor a start: the activity's resume is the return
        away.shownAgain()
        assertEquals("the page hears a return, and locks for a second at least", listOf("window.FoxyWallet && window.FoxyWallet._resumed(1)"),
            page.evaluated.filter { it.contains("_resumed(") })
        assertTrue("the door is open again", !Route.shut())
        away.shownAgain()
        assertEquals("one return only", 1, page.count("_resumed("))
    }

    @Test
    fun theScreenOffWithFoxyAwayAlreadyDoesNothing() {
        away.processStarted()
        away.processStopped()
        val epoch = vault.epochNow
        away.screenOff()
        assertEquals(1, page.count("_putAway(true)"))
        assertEquals(epoch, vault.epochNow)
        away.shownAgain()
        assertEquals("no return made up for it", 0, page.count("_resumed("))
    }

    @Test
    fun aResumeWithNoScreenOffIsNoReturn() {
        away.processStarted()
        away.shownAgain()
        assertEquals(0, page.count("_resumed("))
        assertEquals(0, page.count("_putAway"))
    }

    /** The screen going off under Foxy's own confirmation follows the confirmation's rules: nothing put away until it answers. */
    @Test
    fun underFoxysOwnConfirmationTheConfirmationsRulesDecide() {
        away.processStarted()
        val epoch = vault.epochNow
        confirming = true
        away.screenOff()
        assertEquals("nothing put away for the confirmation", epoch, vault.epochNow)
        assertEquals(0, page.count("_putAway"))
        sched.advance(700)
        away.processStopped()
        assertEquals(epoch, vault.epochNow)
        confirming = false
        away.processStarted()
        away.promptAnswered(true)
        assertEquals("a yes: nothing comes back", 0, page.count("_resumed("))
        assertEquals(epoch, vault.epochNow)
        // and a no is a return, which locks
        confirming = true
        away.screenOff()
        sched.advance(700)
        away.processStopped()
        sched.advance(3_000)
        confirming = false
        away.processStarted()
        away.promptAnswered(false)
        assertEquals(epoch + 1, vault.epochNow)
        assertEquals(1, page.count("_resumed("))
    }

    @Test
    fun theReceiverHearsTheScreenOffAndNothingElse() {
        var heard = 0
        val off = ScreenOff { heard++ }
        off.take("android.intent.action.SCREEN_ON")
        off.take(null)
        assertEquals(0, heard)
        off.take("android.intent.action.SCREEN_OFF")
        assertEquals(1, heard)
    }

    /** The screen's state as PowerManager.isInteractive says it, for the cases that read it. */
    private var screenOn = false
    private val read = PutAway({ page }, vault, parkTor = { parks++ }, torBack = { backs.add(it) }, sched = sched, ownPrompt = { confirming },
        interactive = { screenOn })

    /**
     * Review of ab4/highs, L1: SCREEN_OFF is an ordered broadcast. After a power-button off and on inside 0.7 s, the activity
     * stopped, started and resumed before Foxy heard it, and the late broadcast put the wallet in front away: the page told
     * `_putAway(true)`, the door shut, Tor parked, and no return. Heard with the screen on again, it puts nothing away.
     */
    @Test
    fun aScreenOffHeardWithTheScreenOnAgainPutsNothingAway() {
        read.processStarted()
        val epoch = vault.epochNow
        // the quick trip: the activity stopped (screen still on as far as its stop could tell), started and resumed
        screenOn = true
        read.activityStopped()
        read.shownAgain()
        // and now the broadcast
        read.screenOff()
        sched.advance(60_000)
        assertEquals("nothing put away in front", 0, page.count("_putAway"))
        assertEquals(epoch, vault.epochNow)
        assertTrue("the door is open", !Route.shut())
        assertEquals("Tor not parked", 0, parks)
        // a real trip afterwards is one
        read.processStopped()
        assertEquals(1, page.count("_putAway(true)"))
    }

    /** MainActivity's stop with the screen off is the screen going off: put away at once, and the later stop is the same. */
    @Test
    fun anActivityStopWithTheScreenOffPutsAwayAtOnce() {
        read.processStarted()
        screenOn = false
        read.activityStopped()
        assertEquals(1, page.count("_putAway(true)"))
        // the screen on again inside the wait: no process stop or start, the resume is the return, and the page locks
        sched.advance(300)
        screenOn = true
        read.shownAgain()
        assertEquals(1, page.count("_resumed("))
        // off again, for longer: ProcessLifecycleOwner's stop is the same put-away, and its start the return
        screenOn = false
        read.activityStopped()
        assertEquals(2, page.count("_putAway(true)"))
        sched.advance(700)
        read.processStopped()
        assertEquals("one put-away for the trip", 2, page.count("_putAway(true)"))
        sched.advance(5_000)
        screenOn = true
        read.processStarted()
        read.shownAgain()
        assertEquals(2, page.count("_resumed("))
    }

    /** A stop with the screen on (Home, another app) is ProcessLifecycleOwner's to decide, 700 ms later, as before. */
    @Test
    fun anActivityStopWithTheScreenOnWaitsForTheProcessStop() {
        read.processStarted()
        screenOn = true
        read.activityStopped()
        assertEquals(0, page.count("_putAway"))
        read.processStopped()
        assertEquals(1, page.count("_putAway(true)"))
    }

    /**
     * Review of ab4/mediums, L1: the scanner or a seed screen in front, MainActivity stopped earlier with the screen on. That
     * activity's stop with the screen off reaches the PutAway up now ([PutAway.anActivityStopped]) and puts Foxy away; the
     * late broadcast is ignored; the return locks.
     */
    @Test
    fun anotherActivitysStopWithTheScreenOffPutsAwayThePageUpNow() {
        read.processStarted()
        PutAway.attach(read)
        try {
            screenOn = true
            read.activityStopped() // MainActivity, covered by the scanner
            screenOn = false
            PutAway.anActivityStopped() // the scanner's stop, the screen going off
            assertEquals(1, page.count("_putAway(true)"))
            sched.advance(200)
            screenOn = true
            read.screenOff() // the broadcast, late
            read.shownAgain() // MainActivity back as the scanner goes
            assertEquals("one put-away", 1, page.count("_putAway(true)"))
            assertEquals("the trip locks", 1, page.count("_resumed("))
        } finally {
            PutAway.detach(read)
        }
        PutAway.anActivityStopped()
        assertEquals("with none attached, nothing", 1, page.count("_putAway(true)"))
    }
}
