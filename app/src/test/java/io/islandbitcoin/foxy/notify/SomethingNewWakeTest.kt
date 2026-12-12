package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.nostr.FakeRelays
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The phone as the run meets it, on a clock the test moves: Tor, the door, the page and the relays are stand-ins. */
class FakeEnv : SomethingNewWake.Env {
    var clock = 0L
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    override fun now() = clock
    override fun after(ms: Long, r: () -> Unit) {
        timers.add((clock + ms) to r)
    }

    /** Moves the clock to `to`, running every timer due on the way, in order. */
    fun advance(to: Long) {
        while (true) {
            val next = timers.filter { it.first <= to }.minByOrNull { it.first } ?: break
            timers.remove(next)
            clock = maxOf(clock, next.first)
            next.second()
        }
        clock = maxOf(clock, to)
    }

    override var background = true
    override var moneyOut = false
    var torComes: Long? = 2_000
    val torAsked = ArrayList<Long>()
    override fun bringUpTor(withinMs: Long, done: (Boolean) -> Unit) {
        torAsked.add(withinMs)
        val at = torComes
        if (at != null && at <= withinMs) after(at) { done(true) } else after(withinMs) { done(false) }
    }

    var doorOpened = 0
    var parked = 0
    override fun openDoor() {
        doorOpened++
    }

    override fun park(done: () -> Unit) {
        parked++
        after(500) { done() }
    }

    var thePage: FakePage? = null
    override fun page(): SomethingNewWake.Page? = thePage
    val relays = FakeRelays()
    override fun peekRelay(): String? = "wss://relay.example"
    override fun peek(): NewPeek = NewPeek(relays.connect, { it.run() }, { ms, r -> after(ms) { r() } })
    var today = 20_000
    override fun day() = today
    val lines = ArrayList<String>()
    override fun log(line: String) {
        lines.add(line)
    }
}

class FakePage(private val env: FakeEnv) : SomethingNewWake.Page {
    var hasRun = true
    var answerIn = 3_000L
    var found = listOf<String>()
    var collected = 0
    val asked = ArrayList<Long>()
    var told = 0
    override fun ready(done: (Boolean) -> Unit) = done(hasRun)
    override fun run(ms: Long, done: (List<String>, Int, Boolean, Int, Int) -> Unit) {
        asked.add(ms)
        // a page that never answers (its JS asleep): only the run's own clocks end it
        if (answerIn == Long.MAX_VALUE) return
        if (answerIn > ms) env.after(ms + 500) { done(emptyList(), 0, true, 0, 0) } else env.after(answerIn) { done(found, 2, false, collected, 0) }
    }

    override fun routeAfterRun() {
        told++
    }
}

/**
 * SOMETHING NEW's run (notify/SomethingNewWake.kt), iOS's SomethingNewWake.swift's rules held on a stand-in phone: off,
 * nothing; with no page only the Ecash ID's inbox is looked at (D2); with a page, its own work and the look side by side;
 * one notification for one finding and none the second time; the route not told the page while it runs and told after; Tor
 * waited for 15 s at most; the deadline at 28 s parks Tor, never under money in flight or a newer putting-away (R2); a
 * putting-away still working is waited for (H9); JobScheduler's stop ends the run at once (R4).
 */
class SomethingNewWakeTest {
    private val center = SomethingNewTest.Center()
    private lateinit var dir: File
    private val env = FakeEnv()

    @Before
    fun setUp() {
        dir = TestSupport.tempDir("foxy-wake")
        SomethingNew.store = object : SomethingNew.Store { override var on = true }
        SomethingNew.kept = SomethingNewRules.KeptFile(File(dir, "kept.json"))
        SomethingNew.center = center
        SomethingNew.jobs = SomethingNewTest.Jobs()
        SomethingNewWake.putAwayWorking = false
    }

    @After
    fun tearDown() {
        // no run of one test outlives it
        SomethingNewWake.endRun?.invoke()
        SomethingNew.store = object : SomethingNew.Store { override var on = false }
        SomethingNew.kept = null
        SomethingNew.center = null
        SomethingNew.jobs = null
        SomethingNewWake.putAwayWorking = false
        dir.deleteRecursively()
    }

    private val keys = List(48) { String.format("%064x", it + 1) }

    private fun keepALook() {
        SomethingNew.keepLook(SomethingNewRules.Look(env.today, listOf(SomethingNewRules.Req(1_700_000_000, keys)), emptyList(), "p", ""))
    }

    private fun wrap(id: String) = Json.writeWire(mapOf("id" to id, "pubkey" to "b".repeat(64), "sig" to "c".repeat(128),
        "created_at" to 1_800_000_000L, "kind" to 1059L, "content" to "sealed", "tags" to listOf(listOf("p", keys[0]))))

    @Test
    fun withNoPageOnlyTheEcashIdsInboxIsLookedAtAndAFindingIsToldOnce() {
        keepALook()
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        assertTrue("quiet while it runs", SomethingNewWake.quietPage && SomethingNewWake.isRunning)
        env.advance(2_000)
        assertEquals("Tor up, the door open", 1, env.doorOpened)
        assertEquals("one relay, picked for the look", 1, env.relays.sockets.size)
        val relay = env.relays.sockets[0]
        relay.listener.opened()
        val req = Json.parse(relay.sent.single()) as List<*>
        val filter = req[2] as Map<*, *>
        assertEquals("the inbox's own REQ, its keys in their order", keys, filter["#p"])
        assertEquals(1_700_000_000.0, filter["since"])
        assertEquals(500.0, filter["limit"])
        val id = "a".repeat(64)
        relay.listener.text("[\"EVENT\",\"${req[1]}\",${wrap(id)}]")
        relay.listener.text("[\"EOSE\",\"${req[1]}\"]")
        env.advance(2_600)
        assertEquals(true, shown)
        assertEquals(1, center.posted)
        assertEquals("Tor parked again", 1, env.parked)
        assertFalse(SomethingNewWake.quietPage || SomethingNewWake.isRunning)
        assertEquals("the wrap kept sealed for the open", 1, SomethingNew.heldNow().size)
        // the second time, the same wrap: nothing new
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(env.clock + 2_000)
        val again = env.relays.sockets[1]
        again.listener.opened()
        val req2 = Json.parse(again.sent.single()) as List<*>
        again.listener.text("[\"EVENT\",\"${req2[1]}\",${wrap(id)}]")
        again.listener.text("[\"EOSE\",\"${req2[1]}\"]")
        env.advance(env.clock + 600)
        assertEquals(false, shown)
        assertEquals("one notification for one finding", 1, center.posted)
    }

    @Test
    fun aWrapTheInboxHasReadIsNoNews() {
        keepALook()
        SomethingNew.wrapRead("a".repeat(64))
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(2_000)
        val relay = env.relays.sockets[0]
        relay.listener.opened()
        val sub = (Json.parse(relay.sent.single()) as List<*>)[1]
        relay.listener.text("[\"EVENT\",\"$sub\",${wrap("a".repeat(64))}]")
        relay.listener.text("[\"EOSE\",\"$sub\"]")
        env.advance(3_000)
        assertEquals(false, shown)
        assertEquals(0, center.posted)
    }

    @Test
    fun withAPageItsOwnWorkRunsAndTheRouteIsToldAfter() {
        val page = FakePage(env).also { it.found = listOf("q:quote-1") }
        env.thePage = page
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(2_000)
        assertEquals("the page's time: the work's, less the margin", listOf(((SomethingNewRules.WORK_ENDS_S - 2 - 1) * 1000).toLong()), page.asked)
        assertEquals("no Ecash ID look kept: no relay asked", 0, env.relays.sockets.size)
        assertEquals("not told the route while it runs", 0, page.told)
        env.advance(5_600)
        assertEquals(true, shown)
        assertEquals(1, page.told)
        assertEquals(1, center.posted)
    }

    @Test
    fun aPageWithoutTheRunIsNoLook() {
        env.thePage = FakePage(env).also { it.hasRun = false }
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(3_000)
        assertEquals(false, shown)
        assertEquals(0, env.thePage!!.asked.size)
    }

    @Test
    fun noTorIn15SecondsAndNothingIsAsked() {
        keepALook()
        env.torComes = null
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        assertEquals(listOf(15_000L), env.torAsked)
        env.advance(15_000)
        assertEquals(0, env.doorOpened)
        assertEquals(0, env.relays.sockets.size)
        env.advance(16_000)
        assertEquals(false, shown)
    }

    @Test
    fun theDeadlineParksTorButNeverUnderMoneyInFlight() {
        val page = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        env.thePage = page
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.moneyOut = true
        env.advance(27_800)
        assertEquals("ended at its deadline", false, shown)
        assertEquals("never parked under money in flight", 0, env.parked)
        assertFalse(SomethingNewWake.isRunning)
        assertEquals("the page is told the route once the run is over", 1, page.told)
        assertTrue(env.lines.any { it.contains("deadline") })
    }

    @Test
    fun theDeadlineParksTorInTheBackground() {
        env.thePage = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(27_800)
        assertEquals(false, shown)
        assertEquals(1, env.parked)
    }

    @Test
    fun aNewerPuttingAwayParksTorItself() {
        env.thePage = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        SomethingNewWake.wake("test", env) {}
        SomethingNewWake.putAways += 1
        env.advance(27_800)
        assertEquals("a newer putting-away parks it when its work is over (R2)", 0, env.parked)
    }

    @Test
    fun aRunWaitsForThePuttingAwayAndSkipsPastIt() {
        SomethingNewWake.putAwayWorking = true
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(5_000)
        assertTrue("waiting: Tor not asked yet", env.torAsked.isEmpty())
        SomethingNewWake.putAwayWorking = false
        env.advance(5_250)
        assertEquals("the moment it is over, the run goes", 1, env.torAsked.size)
        env.advance(30_000)
        assertEquals(false, shown)
        // past the wait: nothing looked at this time
        SomethingNewWake.putAwayWorking = true
        shown = null
        val began = env.clock
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(began + (SomethingNewRules.putAwayWaitMost * 1000).toLong() + 250)
        assertEquals(false, shown)
        assertEquals(1, env.torAsked.size)
    }

    @Test
    fun jobSchedulersStopEndsTheRunAtOnce() {
        env.thePage = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(3_000)
        SomethingNewWake.endRun!!.invoke()
        assertEquals(false, shown)
        assertEquals("Tor parked as at the deadline (R4)", 1, env.parked)
        assertFalse(SomethingNewWake.isRunning)
        assertEquals(null, SomethingNewWake.endRun)
    }

    @Test
    fun inFrontAtTheEndTorIsLeftAsItIs() {
        env.thePage = FakePage(env).also { it.found = listOf("q:x") }
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.background = false
        env.advance(6_000)
        assertEquals(true, shown)
        assertEquals(0, env.parked)
    }

    /** Review of P4, M2: the page up at the end is told the route, not the one the run began with (iOS: the current host). */
    @Test
    fun thePageUpAtTheEndIsToldTheRoute() {
        // a cold process: no page, the peek only; Foxy opened meanwhile, its page loaded before the run's end
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(2_100)
        assertEquals("Tor up, no page: nothing to look at, Tor being parked", 1, env.parked)
        val opened = FakePage(env)
        env.thePage = opened
        env.advance(3_000)
        assertEquals(false, shown)
        assertEquals("the page that came up during a peek-only run is told", 1, opened.told)
        // a page replaced during the run (the activity made again): the new one is told, the old one is gone
        val old = FakePage(env).also { it.answerIn = 3_000 }
        env.thePage = old
        val began = env.clock
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(began + 3_000)
        val fresh = FakePage(env)
        env.thePage = fresh
        env.advance(began + 10_000)
        assertEquals(1, fresh.told)
        assertEquals(0, old.told)
    }

    @Test
    fun oneRunAtATime() {
        env.thePage = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        SomethingNewWake.wake("test", env) {}
        var second: Boolean? = null
        SomethingNewWake.wake("test", env) { second = it }
        assertEquals(false, second)
        env.advance(30_000)
    }
}
