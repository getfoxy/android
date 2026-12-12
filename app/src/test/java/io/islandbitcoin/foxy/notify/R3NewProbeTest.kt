package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.IdInbox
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
 * Outside audit #3 (Part B) probes, SOMETHING NEW / Ecash ID inbox: each FAILS on android-b34 4fd3538 where the finding is
 * real, and passes once fixed. Verifier ver-new, 2026-12-12. Each test names its finding.
 */
class R3NewProbeTest {
    private val center = SomethingNewTest.Center()
    private lateinit var dir: File
    private val env = FakeEnv()
    private val keys = List(48) { String.format("%064x", it + 1) }

    @Before
    fun setUp() {
        dir = TestSupport.tempDir("foxy-r3-new")
        SomethingNew.store = object : SomethingNew.Store { override var on = true }
        SomethingNew.kept = SomethingNewRules.KeptFile(File(dir, "kept.json"))
        SomethingNew.center = center
        SomethingNew.jobs = SomethingNewTest.Jobs()
        SomethingNew.worker = { it.run() }
        SomethingNew.refusedAt = null
        // (r3-new) a seed tag of the test's own, as iOS's SomethingNewTests set one: the look is sent only under a known seed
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
        SomethingNew.refusedAt = null
        IdInbox.opening = null
        SomethingNew.seedTag = { null }
        dir.deleteRecursively()
    }

    private fun look(day: Int = env.today) =
        SomethingNewRules.Look(day, listOf(SomethingNewRules.Req(1_700_000_000, keys)), listOf(SomethingNewRules.Req(1_700_086_400, keys)), "p", "n")

    // AND-H4: what is kept for the look names the seed it was kept under (iOS Kept.seed, underSeed), so another seed's look
    // is never sent. 4fd3538: no seed in the file at all.
    @Test
    fun h4_theKeptFileNamesItsSeed() {
        SomethingNew.keepLook(look())
        val text = SomethingNew.kept!!.file.readText()
        assertTrue("kept.json carries the seed tag it was made under: $text", text.contains("\"seed\""))
    }

    // AND-H4: seedChanged (seedAdopt: Replace Seed / restore) reaches SomethingNew; planHash takes the seed (iOS cashuIdPlanHash).
    @Test
    fun h4_theSeedChangeReachesWhatIsKept() {
        val root = generateSequence(File(".").absoluteFile) { it.parentFile }.first { File(it, "app/src/main").isDirectory }
        val services = File(root, "app/src/main/java/io/islandbitcoin/foxy/FoxyServices.kt").readText()
        val block = services.substringAfter("seedChanged = { seed ->").substringBefore("\n        },")
        assertTrue("FoxyServices.seedChanged tells SomethingNew of the new seed", block.contains("SomethingNew"))
        val cid = File(root, "app/src/main/java/io/islandbitcoin/foxy/bridge/CashuIdBridge.kt").readText()
        assertTrue("planHash takes the seed's tag", cid.substringAfter("fun planHash(").substringBefore("\n\n").contains("seed"))
    }

    // AND-H5: NewPeek counts only a kind 1059 wrap p-tagged to one of its REQ's keys whose id and Schnorr signature are its own.
    private fun peekFinds(line: (sub: String) -> String): List<String> {
        val relays = FakeRelays()
        val peek = NewPeek(relays.connect, { it.run() }, { _, _ -> })
        var got: List<String>? = null
        val ask = CashuIdPeek.ask(1_700_000_000, keys)!!
        peek.run(listOf(ask), "wss://relay.example", emptySet(), 10_000) { fresh, _ -> got = fresh }
        val s = relays.sockets.single()
        s.listener.opened()
        val sub = (Json.parse(s.sent.single()) as List<*>)[1] as String
        s.listener.text(line(sub))
        s.listener.text("[\"EOSE\",\"$sub\"]")
        return got!!
    }

    @Test
    fun h5_newPeekIgnoresAWrapToAnotherKey() {
        val stranger = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        assertEquals("a genuine wrap, to a key the REQ never asked", emptyList<String>(),
            peekFinds { "[\"EVENT\",\"$it\",${NostrEvent.json(stranger)}]" })
    }

    @Test
    fun h5_newPeekIgnoresAForgedWrap() {
        // the shape the wake test's own wrap has: an id not its own, a signature of c's, p-tagged to the REQ's first key
        val fake = Json.writeWire(mapOf("id" to "a".repeat(64), "pubkey" to "b".repeat(64), "sig" to "c".repeat(128),
            "created_at" to 1_800_000_000L, "kind" to 1059L, "content" to "sealed", "tags" to listOf(listOf("p", keys[0]))))
        assertEquals("a made-up event is never something new", emptyList<String>(), peekFinds { "[\"EVENT\",\"$it\",$fake]" })
    }

    // AND-H5: IdInbox.wrapRead (SomethingNew.wrapRead: never news again) only after kind 1059 and BIP-340 pass.
    @Test
    fun h5_wrapReadNeedsASignatureOfItsOwn() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "probe", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val told = ArrayList<String>()
        inbox.onWrapRead = { told.add(it) }
        val genuine = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(mine))
        // the genuine wrap's id and fields, a signature of zeros: what a relay can send to mark the real one read
        val forged = genuine.copy(sig = "0".repeat(128))
        inbox.took("[\"EVENT\",\"${inbox.asks[0].subscription}\"," + NostrEvent.json(forged) + "]")
        assertEquals("a wrap whose signature is not its own is not marked read", emptyList<String>(), told)
        inbox.close()
    }

    // AND-H6: a run ended early (its deadline, or onStopJob) tells JobScheduler it is over only once Tor has parked (iOS
    // d5ef2319 / 33c8587e endNow: `end` after TorService.backgrounded, at most parkWaitMost). 4fd3538: done at once, park later.
    @Test
    fun h6_anEarlyEndWaitsForThePark() {
        val page = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        env.thePage = page
        var shown: Boolean? = null
        SomethingNewWake.wake("probe", env) { shown = it }
        env.advance(5_000)
        assertNull(shown)
        SomethingNewWake.endRun!!.invoke()  // onStopJob
        assertEquals("parked", 1, env.parked)
        assertNull("JobScheduler not told the run is over before Tor has parked (FakeEnv parks in 500 ms)", shown)
        env.advance(env.clock + 600)
        assertEquals(false, shown)
    }

    // AND-H6: Foxy brought to the front during a run: the page hears the route at once (iOS cameToFrontDuringRun, 33c8587e).
    // 4fd3538: quietPage stays true until the run's own end (up to 28 s with no route told to the page).
    @Test
    fun h6_theFrontEndsTheQuiet() {
        val page = FakePage(env).also { it.answerIn = Long.MAX_VALUE }
        env.thePage = page
        SomethingNewWake.wake("probe", env) {}
        env.advance(5_000)
        assertTrue(SomethingNewWake.quietPage)
        env.background = false
        FoxyApplicationFront.cameToFront()
        env.advance(6_000)
        assertFalse("the page is told the route within a second of Foxy coming to the front", SomethingNewWake.quietPage)
        assertTrue(page.told >= 1)
    }

    // AND-H7: a new Ecash ID shown drops the next day's REQs (iOS op "lookDrop", lookNextDropped, 33c8587e).
    @Test
    fun h7_lookDropDropsTomorrow() {
        SomethingNew.keepLook(look())
        assertEquals(1, SomethingNew.lookAsks(env.today + 1).size)
        var answer = ""
        SomethingNew.handle("lookDrop") { answer = it }
        assertEquals("ok", answer)
        assertTrue("tomorrow's REQs, made for the IDs before the new one, go", SomethingNew.lookAsks(env.today + 1).isEmpty())
        assertEquals("today's stay", 1, SomethingNew.lookAsks(env.today).size)
    }

    // MEDIUM 6: a kept wrap to a key of a REQ past the first MOST_OPEN_ASKS (not built yet) is opened by takeKept.
    @Test
    fun m6_takeKeptSeesPastTheFirstSixteenReqs() {
        val relays = FakeRelays()
        val secrets = List(20) { NostrCrypto.newKey() }
        val wanted = secrets.map { IdInbox.Wanted(listOf(it), 1_700_000_000) }
        val got = ArrayList<String>()
        val inbox = IdInbox.make(wanted, "probe", mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = { got.add(it) },
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val paid = NostrEvent.giftWrapped("{\"n\":18}", NostrCrypto.publicKey(secrets[18]))
        val kept = SomethingNewRules.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(paid) + "]")!!.json
        var taken: Set<String>? = null
        inbox.takeKept(listOf(kept)) { taken = it }
        assertEquals("the wrap to REQ 18's key is opened from the kept file", setOf(paid.id), taken)
        inbox.close()
    }

    // MEDIUM 10: a relay held while one of its wraps opens can queue lines without limit (IdInbox.relayWaiting).
    @Test
    fun m10_relayWaitingIsCapped() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val pending = ArrayList<Runnable>()
        IdInbox.opening = { pending.add(it) }  // the opening never finishes: the relay stays held
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "probe", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val sub = inbox.asks[0].subscription
        inbox.line("[\"EVENT\",\"$sub\"," + NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(mine))) + "]", 0)
        val junk = "[\"NOTICE\",\"" + "x".repeat(1000) + "\"]"
        repeat(20_000) { inbox.line(junk, 0) }
        val f = inbox.javaClass.getDeclaredField("relayWaiting").also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val waiting = (f.get(inbox) as Map<Int, ArrayDeque<String>>)[0]?.size ?: 0
        assertTrue("lines queued behind one opening wrap: $waiting (about ${waiting / 1000} MB)", waiting <= 4_096)
        inbox.close()
    }

    // LOW: SOMETHING NEW turned on after a refusal no longer sends OPEN SETTINGS to the notification settings.
    @Test
    fun low_refusedAtClearedOnceOn() {
        center.state = SomethingNew.Center.Status.DENIED
        SomethingNew.handle("on") {}
        assertTrue(SomethingNew.notificationSettingsWanted())
        center.state = SomethingNew.Center.Status.AUTHORIZED
        var a = ""
        SomethingNew.handle("on") { a = it }
        assertEquals("ok", a)
        assertFalse("on now: the refusal is over", SomethingNew.notificationSettingsWanted())
    }

    // controls: pass on 4fd3538 (the probes above fail for their finding, not their set-up)
    @Test
    fun control_takeKeptOpensAWrapOfAnEarlyReq() {
        val relays = FakeRelays()
        val secrets = List(20) { NostrCrypto.newKey() }
        val inbox = IdInbox.make(secrets.map { IdInbox.Wanted(listOf(it), 1_700_000_000) }, "probe", mostOpen = IdInbox.MOST_OPEN_ASKS,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        val paid = NostrEvent.giftWrapped("{\"n\":3}", NostrCrypto.publicKey(secrets[3]))
        var taken: Set<String>? = null
        inbox.takeKept(listOf(SomethingNewRules.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(paid) + "]")!!.json)) { taken = it }
        assertEquals(setOf(paid.id), taken)
        inbox.close()
    }
}

/** Stand-in for the hook the H6 fix adds (Foreground start → SomethingNewWake.cameToFrontDuringRun). 4fd3538 has none. */
object FoxyApplicationFront {
    fun cameToFront() {
        val m = SomethingNewWake::class.java.methods.firstOrNull { it.name.startsWith("cameToFront") } ?: return
        m.invoke(SomethingNewWake, *arrayOfNulls<Any>(m.parameterCount))
    }
}
