package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Outside audit #3 (Part B), SOMETHING NEW: iOS AuditR2WakeTests' rules (what is kept goes with the seed, a new ID drops the
 * next day's REQs, an early end waits for the park), the kept file written safely, NewPeek's line budget, the page's run
 * answer let go of, and Foxy coming to the front ending the look. Each fails on android-b34 492662d.
 */
class AuditR3NewTest {

    private val req = SomethingNewRules.Req(1, List(48) { "ab".repeat(32) })

    private fun kept(seed: String?) = SomethingNewRules.Kept(
        salt = "5a".repeat(32), told = listOf("1".repeat(64)), wraps = listOf("e".repeat(64)),
        look = SomethingNewRules.Look(100, listOf(req), listOf(req), "p", "n"), held = listOf("{}"), heldTries = mapOf("x" to 1), seed = seed,
    )

    private lateinit var dir: File
    private val env = FakeEnv()

    @Before
    fun setUp() {
        dir = TestSupport.tempDir("foxy-r3-new-rules")
        SomethingNew.store = object : SomethingNew.Store { override var on = true }
        SomethingNew.kept = SomethingNewRules.KeptFile(File(dir, "kept.json"))
        SomethingNew.center = SomethingNewTest.Center()
        SomethingNew.jobs = SomethingNewTest.Jobs()
        SomethingNew.worker = { it.run() }
        SomethingNew.seedTag = { "test-seed" }
        SomethingNewWake.putAwayWorking = false
    }

    @After
    fun tearDown() {
        SomethingNewWake.endRun?.invoke()
        env.advance(env.clock + 60_000)
        SomethingNew.store = object : SomethingNew.Store { override var on = false }
        SomethingNew.kept = null
        SomethingNew.center = null
        SomethingNew.jobs = null
        SomethingNew.seedTag = { null }
        dir.deleteRecursively()
    }

    /** iOS AuditR2WakeTests.testWhatIsKeptGoesWithTheSeed (OPEN-H5, review R2). */
    @Test
    fun whatIsKeptGoesWithTheSeed() {
        val old = kept("aaaa")
        assertEquals("the same seed: kept", old, SomethingNewRules.underSeed(old, "aaaa"))
        assertEquals("the seed not known now: kept as it is", old, SomethingNewRules.underSeed(old, null))
        val moved = SomethingNewRules.underSeed(old, "bbbb")
        assertEquals("the salt stays", old.salt, moved.salt)
        assertNull(moved.look)
        assertTrue(moved.told.isEmpty() && moved.wraps.isEmpty() && moved.held == null && moved.heldTries == null)
        assertEquals("bbbb", moved.seed)
        assertTrue("the old seed's REQs are never sent", SomethingNewRules.lookReqs(moved.look, 100).isEmpty())
        // (review R2) a file from before this knew its seed: it takes the seed known now and drops only its look
        val upgraded = SomethingNewRules.underSeed(kept(null), "bbbb")
        assertNull(upgraded.look)
        assertEquals("bbbb", upgraded.seed)
        assertEquals(kept(null).wraps, upgraded.wraps)
        assertEquals(kept(null).told, upgraded.told)
        assertEquals(kept(null).held, upgraded.held)
        assertEquals(kept(null).salt, upgraded.salt)
        // nothing kept: unchanged, so nothing is written
        assertEquals(SomethingNewRules.Kept(salt = "s"), SomethingNewRules.underSeed(SomethingNewRules.Kept(salt = "s"), "bbbb"))
        // the IOS-H1 form: the look's REQs only under the seed they were kept under, and never with none known
        assertEquals(listOf(req), SomethingNewRules.lookReqs(old, 100, "aaaa"))
        assertTrue(SomethingNewRules.lookReqs(old, 100, "bbbb").isEmpty())
        assertTrue(SomethingNewRules.lookReqs(old, 100, null).isEmpty())
    }

    /** iOS AuditR2WakeTests.testANewIDDropsTheNextDaysREQs (H10). */
    @Test
    fun aNewIdDropsTheNextDaysReqs() {
        val k = SomethingNewRules.lookNextDropped(kept("aaaa"))
        assertEquals(listOf(req), k.look?.today)
        assertEquals(emptyList<SomethingNewRules.Req>(), k.look?.tomorrow)
        assertNull(k.look?.next)
        assertTrue(SomethingNewRules.lookReqs(k.look, 101).isEmpty())
        assertEquals("nothing kept: nothing changes", SomethingNewRules.Kept(salt = "s"), SomethingNewRules.lookNextDropped(SomethingNewRules.Kept(salt = "s")))
        // (beyond iOS) a listen whose next plan is another drops it too; the same next plan, or another day, does not
        val look = kept("aaaa").look!!
        assertTrue(SomethingNewRules.nextStale(look, 100, "other"))
        assertFalse(SomethingNewRules.nextStale(look, 100, "n"))
        assertFalse(SomethingNewRules.nextStale(look, 99, "other"))
    }

    /** The seed is in the file, and read back. */
    @Test
    fun theSeedIsKeptInTheFile() {
        val k = kept("cafe")
        assertEquals(k, SomethingNewRules.decode(SomethingNewRules.encode(k)))
        assertFalse("none noted: none written", SomethingNewRules.encode(kept(null)).contains("\"seed\""))
        assertNull(SomethingNewRules.decode(SomethingNewRules.encode(k).replace("\"cafe\"", "7")))
    }

    /** iOS SomethingNewRulesTests.testAnEarlyEndWaitsForThePark (OPEN-H9 d). */
    @Test
    fun anEarlyEndWaitsForTheParkAtMostItsTime() {
        assertEquals(0.25, SomethingNewRules.parkWait(27.75), 0.001)
        assertEquals(SomethingNewRules.DEADLINE_S - 10, SomethingNewRules.parkWait(10.0), 0.0)
        assertEquals(0.0, SomethingNewRules.parkWait(40.0), 0.0)
        assertEquals(1.5, SomethingNewRules.PARK_WAIT_MOST_S, 0.0)
    }

    /** An early end whose park never answers is over 1.5 s on, never later. */
    @Test
    fun aParkThatNeverAnswersEndsTheRunAtOneAndAHalfSeconds() {
        val stuck = object : SomethingNewWake.Env by env {
            var parks = 0
            override fun park(done: () -> Unit) {
                parks++
            }
        }
        env.thePage = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        var shown: Boolean? = null
        SomethingNewWake.wake("test", stuck) { shown = it }
        env.advance(5_000)
        SomethingNewWake.endRun!!.invoke()
        assertEquals(1, stuck.parks)
        env.advance(6_499)
        assertNull(shown)
        env.advance(6_500)
        assertEquals(false, shown)
    }

    /** LOW: the kept file is written beside, synced, and moved over it in one step; the old one is never deleted first. */
    @Test
    fun theKeptFileIsSyncedAndMovedOverIt() {
        val f = SomethingNewRules.KeptFile(File(File(dir, "SomethingNew"), "kept.json"))
        f.save(kept("aaaa"))
        f.save(kept("bbbb"))
        assertEquals(kept("bbbb"), f.load())
        assertFalse("no file left beside it", File(f.file.parentFile, "kept.json.new").exists())
        val root = generateSequence(File(".").absoluteFile) { it.parentFile }.first { File(it, "app/src/main").isDirectory }
        val src = File(root, "app/src/main/java/io/islandbitcoin/foxy/notify/SomethingNewRules.kt").readText()
        val save = src.substringAfter("fun save(k: Kept) {").substringBefore("\n        fun remove()")
        assertTrue("fsync before the move", save.contains("fd.sync()"))
        assertTrue("one atomic move over the old file", save.contains("ATOMIC_MOVE") && save.contains("REPLACE_EXISTING"))
        assertFalse("never delete first", save.contains("file.delete()") || save.contains("renameTo"))
    }

    /** M10: a relay that streams without end is let go once the look has read its most lines; what came is kept. */
    @Test
    fun theLookReadsAtMostItsLines() {
        val relays = FakeRelays()
        val secret = NostrCrypto.newKey()
        val keys = List(48) { if (it == 0) Bytes.hex(NostrCrypto.publicKey(secret)) else String.format("%064x", it + 1) }
        val peek = NewPeek(relays.connect, { it.run() }, { _, _ -> })
        var got: Pair<List<String>, Boolean>? = null
        peek.run(listOf(CashuIdPeek.ask(1_700_000_000, keys)!!), "wss://relay.example", emptySet(), 10_000) { f, e -> got = f to e }
        val s = relays.sockets.single()
        s.listener.opened()
        val sub = (Json.parse(s.sent.single()) as List<*>)[1] as String
        val w = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(secret))
        s.listener.text("[\"EVENT\",\"$sub\"," + NostrEvent.json(w) + "]")
        repeat(NewPeek.MOST_LINES - 1) { s.listener.text("[\"OK\",\"x\"]") }
        assertNull("not yet", got)
        s.listener.text("[\"OK\",\"x\"]")
        assertEquals(listOf(w.id) to false, got)
        assertTrue(s.closed)
    }

    /** M10: the page's run answer, which can hold quote ids, is let go of in the page under its own ticket. */
    @Test
    fun thePagesRunAnswerIsClearedByTicket() {
        val js = NewRun.clear("0123456789abcdef")
        assertTrue(js.contains("window.__foxyNewRun.t==='0123456789abcdef'"))
        assertTrue(js.contains("delete window.__foxyNewRun"))
        val root = generateSequence(File(".").absoluteFile) { it.parentFile }.first { File(it, "app/src/main").isDirectory }
        val host = File(root, "app/src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        val run = host.substringAfter("override fun run(ms: Long").substringBefore("override fun routeAfterRun()")
        assertTrue("cleared once read", run.contains("NewRun.clear(ticket)"))
        assertTrue("no polling past the page's end", run.contains("if (destroyed || webView == null) return once("))
    }

    /** AND-H6: Foxy in front during a peek-only run: the look is let go of and the run ends at once, Tor left up. */
    @Test
    fun theFrontEndsALookUnderWay() {
        SomethingNew.keepLook(SomethingNewRules.Look(env.today, listOf(SomethingNewRules.Req(1_700_000_000, List(48) { String.format("%064x", it + 1) })), emptyList(), "p", ""))
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(2_000)
        val relay = env.relays.sockets.single()
        relay.listener.opened()
        val page = FakePage(env)
        env.thePage = page
        env.background = false
        SomethingNewWake.cameToFrontDuringRun()
        assertEquals("the run is over at once, cut short", false, shown)
        assertTrue("the look's socket closed", relay.closed)
        assertEquals("Tor is left up in front", 0, env.parked)
        assertTrue("the page told the route at the front and at the end", page.told >= 1)
        assertFalse(SomethingNewWake.isRunning)
    }

    /** AND-H6 (and the outside audit's IOS-M2): in front before the page's work began, the page's run is not started. */
    @Test
    fun inFrontBeforeThePagesWorkItIsNotStarted() {
        val page = FakePage(env)
        env.thePage = page
        var shown: Boolean? = null
        SomethingNewWake.wake("test", env) { shown = it }
        env.advance(1_000)
        env.background = false
        SomethingNewWake.cameToFrontDuringRun()
        env.advance(3_000)
        assertEquals("the page's own work never asked", 0, page.asked.size)
        assertEquals(false, shown)
    }
}
