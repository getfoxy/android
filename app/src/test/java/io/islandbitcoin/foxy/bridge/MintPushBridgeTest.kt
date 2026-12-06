package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.MintPush
import io.islandbitcoin.foxy.network.MintPushes
import io.islandbitcoin.foxy.network.MintPushesTest
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.network.RouteRequest
import io.islandbitcoin.foxy.network.TorRoute
import io.islandbitcoin.foxy.tor.Snapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Instant pay at the bridge (FoxyBridge+MintPush.swift at iOS 439258b6):
 * `mintQuoteSubscribe` and `mintQuoteUnsubscribe` in iOS's order of checks, the
 * page told only `_quotePushed(quote, state, mint)`, and the sockets ended with
 * the page and when Foxy is put away.
 *
 * And the keeper's rule: receiving never breaks, and a payment is never seen
 * later than with no socket. The socket only ever adds an earlier sighting:
 * every poll of the quote (`mintRequest`) is sent exactly as with no socket (the
 * same request, on the same circuit, sent the moment the page asks, answered with
 * the mint's own answer) whether the socket opens, never opens, opens and dies,
 * sends garbage or oversized frames, names another quote, floods, or the mint
 * has no NUT-17; and a PAID from the socket is only a word to the page, never an
 * answer to anything it asked and never a request of the phone's own.
 */
class MintPushBridgeTest {
    private val host = FakeHost()
    private var asked = 0
    private val approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), PromptQueue { _, _ -> asked++; null })
    private val dir = TestSupport.tempDir("mint-push-bridge")
    private val seeds = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { null }, generate = { "" },
        migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private var available = true

    /** A mint request the page sent, and the moment (the page's step) it left. */
    class Sent(val request: RouteRequest, val circuit: String, val step: Int, val done: (RouteAnswer) -> Unit)

    private val sent = ArrayList<Sent>()
    private var step = 0
    private val q = MintPushesTest.HandQueue()
    private val wires = ArrayList<MintPushesTest.Wire>()
    /** How the stand-in mint's socket behaves when dialled: null is a socket that cannot be opened. */
    private var dial: ((String, String, RelayListener) -> MintPushesTest.Wire?) = { u, c, l -> MintPushesTest.Wire(u, c, l) }
    private val dialled = ArrayList<Pair<String, String>>()

    private fun pushes() = MintPushes(
        opener = { u, c, l -> dialled.add(u to c); dial(u, c, l)?.also { wires.add(it) } },
        allowed = { true }, queue = ImmediateQueue(q),
    )

    /** Posts run at once (the page's messages and the socket's frames in the order they happen); timers wait for the hand queue. */
    private class ImmediateQueue(private val timers: MintPushesTest.HandQueue) : MintPushes.Queue {
        override fun post(work: () -> Unit) = work()
        override fun later(ms: Long, work: () -> Unit): () -> Unit = timers.later(ms, work)
    }

    private fun env(pushes: MintPushes) = NetEnvironment(
        torRunning = { available },
        bridged = { false },
        snapshot = { Snapshot.noTor() },
        restartTor = {},
        unprotected = { false },
        setUnprotected = {},
        available = { available },
        approvals = approvals,
        prompts = PromptQueue { _, _ -> null },
        send = { r, c, d ->
            if (!available) null else {
                sent.add(Sent(r, c, step, d))
                val cancel: () -> Unit = {}
                cancel
            }
        },
        after = { _, r -> r() },
        mintPushes = pushes,
    )

    private fun bridge(pushes: MintPushes = pushes()) =
        FoxyBridge(host, { seeds }, { it.run() }, false, netEnvironment = env(pushes))

    private var bridge = bridge()

    private val mint = "https://mint.minibits.cash/Bitcoin"
    private val socket = "wss://mint.minibits.cash/Bitcoin/v1/ws"
    private val label = "0123456789abcdef0123456789abcdef"

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    private fun subscribe(id: String, quote: String = "q1", url: String = mint, circuit: String = label) =
        send("""{"action":"mintQuoteSubscribe","id":"$id","url":${Json.quote(url)},"quote":${Json.quote(quote)},"circuit":"$circuit"}""")

    private fun poll(id: String, quote: String = "q1") =
        send("""{"action":"mintRequest","id":"$id","url":"$mint/v1/mint/quote/bolt11/$quote","method":"GET","circuit":"$label"}""")

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val args = Json.parse("[" + js.substringAfter("._scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(args[0], args[1], args[2])
    }

    private fun reply(id: String) = replies().single { it.first == id }

    private fun pushed(): List<String> = host.evaluated.filter { it.contains("._quotePushed(") }

    @After
    fun down() {
        Route.openDoor()
        dir.deleteRecursively()
    }

    @Test
    fun aSubscribeOpensTheMintsOwnSocketOnTheQuotesCircuitAndThePageHearsOnlyItsQuote() {
        subscribe("s")
        assertEquals("answered at once, before the socket says anything", Triple("s", "ok", null), reply("s"))
        assertEquals(listOf(socket to label), dialled)
        val w = wires.single()
        w.say(w.note("q1", "UNPAID"))
        w.say(w.note("q2", "PAID"))
        w.say(w.note("q1", "PAID"))
        assertEquals(
            listOf(
                """window.FoxyWallet && window.FoxyWallet._quotePushed("q1", "UNPAID", "$mint")""",
                """window.FoxyWallet && window.FoxyWallet._quotePushed("q1", "PAID", "$mint")""",
                """window.FoxyWallet && window.FoxyWallet._quotePushed("q1", "CLOSED", "$mint")""",
            ),
            pushed(),
        )
        assertTrue(w.ended)
        assertTrue("the phone asked the mint nothing of its own", sent.isEmpty())
    }

    /** iOS's order: the switch, the route, then the mint, the quote and an approved host; nothing dialled before all pass. */
    @Test
    fun theChecksInIOSOrderAndNothingDialledOrAskedBeforeThey() {
        available = false
        subscribe("route")
        available = true
        subscribe("http", url = "http://mint.minibits.cash/Bitcoin")
        subscribe("onion", url = "http://mintmintmintmintmintmintmintmintmintmintmintmintmintmint.onion")
        subscribe("query", url = "$mint?x=1")
        subscribe("user", url = "https://me@mint.minibits.cash/Bitcoin")
        subscribe("quote", quote = "q\"],\"x")
        subscribe("empty", quote = "")
        subscribe("unknown", url = "https://mint.unknown.example")
        send("""{"action":"mintQuoteSubscribe","id":"nourl","quote":"q1"}""")
        send("""{"action":"mintQuoteSubscribe","id":"noquote","url":"$mint"}""")
        send("""{"action":"mintQuoteSubscribe","id":"numbers","url":5,"quote":7}""")
        assertEquals(Triple("route", null, Route.REFUSAL), reply("route"))
        for (id in listOf("http", "onion", "query", "user", "quote", "empty", "unknown", "nourl", "noquote", "numbers")) {
            assertEquals(id, Triple(id, null, MintPushBridge.NOT_A_QUOTE), reply(id))
        }
        assertTrue("nothing dialled", dialled.isEmpty())
        assertEquals("an unknown host is never asked about here", 0, asked)
        assertTrue(sent.isEmpty())
    }

    /** The quote's own circuit, kept as the page named it; one the page did not name well is a fresh one each time (MintCircuit). */
    @Test
    fun theCircuitIsTheQuotesOrAFreshOne() {
        subscribe("a")
        subscribe("b", quote = "q2", circuit = "NOT-A-LABEL")
        subscribe("c", quote = "q3", circuit = "")
        assertEquals(label, dialled[0].second)
        assertNotEquals(label, dialled[1].second)
        assertEquals(32, dialled[1].second.length)
        assertNotEquals(dialled[1].second, dialled[2].second)
    }

    @Test
    fun aSocketThatCannotBeOpenedIsSaidSo() {
        dial = { _, _, _ -> null }
        subscribe("s")
        assertEquals(Triple("s", null, MintPushBridge.NOT_OPENED), reply("s"))
        assertTrue(pushed().isEmpty())
    }

    /** Continue without Tor on, Tor off: the route is there for a poll, but the real socket is Tor or nothing. */
    @Test
    fun withoutTorThereIsNoSocketEvenWhenThePersonChoseTheOpenConnection() {
        val before = Route.tor
        try {
            Route.tor = object : TorRoute {
                override val isRunning = false
                override val socksPort = 0
            }
            bridge = bridge(MintPushes(allowed = { true }, queue = ImmediateQueue(q)))
            subscribe("s")
            assertEquals(Triple("s", null, MintPushBridge.NOT_OPENED), reply("s"))
        } finally {
            Route.tor = before
        }
    }

    /**
     * Build 30 (iOS 294e1bab): a melt the mint answered PENDING is followed by its NUT-17 socket, told to `_meltPushed`. Keyed
     * apart from a mint quote of the same id, waiting through PENDING, one at a time, let go only by its mint; any other kind refused.
     */
    @Test
    fun aMeltQuoteHasASocketOfItsOwnToldToMeltPushed() {
        subscribe("m")
        send("""{"action":"mintQuoteSubscribe","id":"melt","url":${Json.quote(mint)},"quote":"q1","kind":"melt","circuit":"$label"}""")
        assertEquals(Triple("melt", "ok", null), reply("melt"))
        val (m, melt) = wires
        assertTrue("the melt subscribes to the melt kind", melt.sent.single().contains("\"kind\":\"bolt11_melt_quote\""))
        assertTrue("the mint quote's own socket stays", !m.ended)
        melt.say(melt.note("q1", "PENDING"))
        assertFalse("a melt waits through PENDING", melt.ended)
        melt.say(melt.note("q1", "PAID"))
        assertTrue("its last word told, it goes", melt.ended)
        assertEquals(
            listOf(
                """window.FoxyWallet && window.FoxyWallet._meltPushed("q1", "PENDING", "$mint")""",
                """window.FoxyWallet && window.FoxyWallet._meltPushed("q1", "PAID", "$mint")""",
                """window.FoxyWallet && window.FoxyWallet._meltPushed("q1", "CLOSED", "$mint")""",
            ),
            host.evaluated.filter { it.contains("._meltPushed(") },
        )
        assertTrue("the mint quote heard nothing", pushed().isEmpty())
        // one melt socket at once
        send("""{"action":"mintQuoteSubscribe","id":"m2","url":${Json.quote(mint)},"quote":"q2","kind":"melt","circuit":"$label"}""")
        send("""{"action":"mintQuoteSubscribe","id":"m3","url":${Json.quote(mint)},"quote":"q3","kind":"melt","circuit":"$label"}""")
        assertEquals(Triple("m2", "ok", null), reply("m2"))
        assertEquals(Triple("m3", null, MintPushBridge.NOT_OPENED), reply("m3"))
        // unsubscribe by quote alone lets a melt be; by its mint and kind it goes
        send("""{"action":"mintQuoteUnsubscribe","id":"u1","quote":"q2"}""")
        assertFalse(wires.last().ended)
        send("""{"action":"mintQuoteUnsubscribe","id":"u2","url":${Json.quote(mint)},"quote":"q2","kind":"melt"}""")
        assertTrue(wires.last().ended)
        // a kind that is neither
        send("""{"action":"mintQuoteSubscribe","id":"k","url":${Json.quote(mint)},"quote":"q4","kind":"swap","circuit":"$label"}""")
        assertEquals(Triple("k", null, MintPushBridge.NOT_A_QUOTE), reply("k"))
        // a kind there as JSON null is refused, as iOS refuses NSNull (review of android-b31, L5); no kind at all is a mint quote
        val before = dialled.size
        send("""{"action":"mintQuoteSubscribe","id":"n","url":${Json.quote(mint)},"quote":"q5","kind":null,"circuit":"$label"}""")
        assertEquals(Triple("n", null, MintPushBridge.NOT_A_QUOTE), reply("n"))
        assertEquals("nothing dialled for a null kind", before, dialled.size)
    }

    /** iOS TorService (the instant-pay review, note 7): Tor's new circuits end every quote socket, told CLOSED, so the page opens it again on a new one. */
    @Test
    fun newCircuitsEndTheQuoteSockets() {
        val tor = java.io.File("src/main/java/io/islandbitcoin/foxy/tor/Tor.kt").readText()
        assertTrue(Regex("""onNewCircuits = \{[^}]*MintPushes\.shared\.endAll\(\)""").containsMatchIn(tor))
        subscribe("s")
        pushes().endAll()
        val p = pushes()
        bridge = bridge(p)
        subscribe("t")
        p.endAll()
        assertTrue(host.evaluated.any { it.contains("._quotePushed(\"q1\", \"CLOSED\"") })
    }

    /** The instant-pay review, note 8 (iOS HostApprovals.mayHoldMintSocket): never Foxy's own site or a block explorer. */
    @Test
    fun noSocketToFoxysOwnSiteOrAnExplorer() {
        for ((id, url) in listOf("own" to "https://getfoxy.io", "explorer" to "https://mempool.space", "under" to "https://api.mempool.space")) {
            subscribe(id, url = url)
            assertEquals(Triple(id, null, MintPushBridge.NOT_A_QUOTE), reply(id))
        }
        assertTrue(dialled.isEmpty())
        assertFalse(HostApprovals.mintSocketAllowed("mempool.space", setOf("mempool.space"), emptySet()))
        assertTrue(HostApprovals.mintSocketAllowed("mint.example", setOf("example"), emptySet()))
    }

    @Test
    fun unsubscribeClosesThatMintsSocketOrEveryOneForTheQuoteAndAlwaysAnswersOk() {
        subscribe("a")
        subscribe("b", url = "https://mint.macadamia.cash")
        val (a, b) = wires
        send("""{"action":"mintQuoteUnsubscribe","id":"u1","url":"https://mint.macadamia.cash","quote":"q1"}""")
        assertTrue(b.ended)
        assertFalse("another mint's socket for the same quote id stays", a.ended)
        subscribe("c", url = "https://mint.macadamia.cash")
        send("""{"action":"mintQuoteUnsubscribe","id":"u2","quote":"q1"}""")
        assertTrue("a page that names no mint lets every socket for the quote go", wires.all { it.ended })
        subscribe("d")
        send("""{"action":"mintQuoteUnsubscribe","id":"u3","url":"not a mint","quote":"q1"}""")
        assertTrue("a mint it cannot read is no mint named", wires.all { it.ended })
        send("""{"action":"mintQuoteUnsubscribe","id":"u4"}""")
        for (id in listOf("u1", "u2", "u3", "u4")) assertEquals(Triple(id, "ok", null), reply(id))
        assertTrue("the page's own letting go tells it nothing", pushed().isEmpty())
    }

    /** iOS FoxyBridge.pageGone, and a page loaded again (pageStarted, a reload that keeps the bridge): every socket, told nothing. */
    @Test
    fun thePageGoneOrLoadedAgainEndsEverySocketSilently() {
        subscribe("a")
        subscribe("b", quote = "q2")
        assertEquals("two sockets open", 2, wires.count { !it.ended })
        bridge.pageGone()
        assertTrue(wires.all { it.ended })
        subscribe("c", quote = "q3")
        assertEquals(3, wires.size)
        bridge.pageStarted()
        assertTrue(wires.all { it.ended })
        assertTrue("told nothing", pushed().isEmpty())
        assertEquals("and nothing left armed", 0, q.armed)
    }

    /** Foxy put away (PutAway's letGo, iOS appEnteredBackground): every socket, each told CLOSED. */
    @Test
    fun putAwayEndsEverySocketToldAsClosed() {
        subscribe("a")
        subscribe("b", quote = "q2")
        bridge.letGo()
        assertTrue(wires.all { it.ended })
        assertEquals(
            setOf(
                """window.FoxyWallet && window.FoxyWallet._quotePushed("q1", "CLOSED", "$mint")""",
                """window.FoxyWallet && window.FoxyWallet._quotePushed("q2", "CLOSED", "$mint")""",
            ),
            pushed().toSet(),
        )
        assertEquals(0, q.armed)
    }

    /** iOS delta review, finding 3: once the store's session is stopped with its page up, a subscribe is refused, nothing dialled. */
    @Test
    fun aPageWhoseStoreWasStoppedOpensNoSocket() {
        bridge.storeShut = true
        subscribe("s")
        assertEquals(Triple("s", null, io.islandbitcoin.foxy.webstore.StoreGate.REFUSAL), reply("s"))
        assertTrue(dialled.isEmpty())
    }

    // MARK: the keeper's rule

    /**
     * The page's watch as build 4 runs it (tests/instant-paid.js): each poll's
     * pass tries the socket first (`pushStart`, fire and forget) and then asks
     * the mint; the mint says UNPAID twice and PAID at the third poll. `event`
     * is what the socket does after each poll left. What comes back: every poll,
     * when it left, on which circuit, and what it was answered.
     */
    private fun watch(scenario: String, event: (MintPushesTest.Wire?, Int) -> Unit): List<String> {
        host.evaluated.clear()
        sent.clear()
        wires.clear()
        val answers = listOf("UNPAID", "UNPAID", "PAID")
        for ((i, state) in answers.withIndex()) {
            step = i
            if (scenario != "no socket" && i == 0) subscribe("sub$i")
            val before = sent.size
            poll("poll$i")
            assertEquals("$scenario: poll $i left the moment the page asked", before + 1, sent.size)
            event(wires.lastOrNull(), i)
            sent.last().let { s -> s.done(RouteAnswer.Done(200, """{"quote":"q1","state":"$state"}""".toByteArray(), s.request.url)) }
        }
        return sent.map { "${it.step} ${it.request.method} ${it.request.url} ${it.circuit} -> ${reply("poll${it.step}").second}" }
    }

    @Test
    fun everyPollRunsAsWithNoSocketWhateverTheSocketDoes() {
        val baseline = watch("no socket") { _, _ -> }
        assertEquals(3, baseline.size)
        val big = "x".repeat(MintPush.LARGEST_FRAME + 1)
        val scenarios: Map<String, (MintPushesTest.Wire?, Int) -> Unit> = mapOf(
            "opens and stays quiet" to { _, _ -> },
            "never opens" to { _, _ -> },
            "opens and dies" to { w, i -> if (i == 0) w?.die() },
            "garbage" to { w, _ -> w?.say("not json {{{"); w?.say("""{"jsonrpc":"2.0","method":"subscribe","params":5}""") },
            "an oversized frame" to { w, _ -> w?.say(big) },
            "another quote's notice" to { w, _ -> w?.let { it.say(it.note("q2", "PAID")) } },
            "the mint has no NUT-17 (it refuses the subscribe)" to { w, _ -> w?.say("""{"jsonrpc":"2.0","error":{"code":-32601,"message":"unknown kind"},"id":0}""") },
            "the mint has no NUT-17 (no socket there)" to { w, i -> if (i == 0) w?.die() },
            "a flood" to { w, _ -> w?.let { s -> repeat(10) { s.say(s.note("q1", "UNPAID")) } } },
            "a PAID before the mint says it" to { w, i -> if (i == 0) w?.let { it.say(it.note("q1", "PAID")) } },
            "a forged ISSUED" to { w, i -> if (i == 1) w?.let { it.say(it.note("q1", "ISSUED")) } },
            "put away and back" to { _, i -> if (i == 0) bridge.letGo() },
        )
        for ((name, event) in scenarios) {
            dial = if (name == "never opens") { _, _, _ -> null } else { u, c, l -> MintPushesTest.Wire(u, c, l) }
            val got = watch(name, event)
            if (name != "never opens") assertEquals("$name: a socket was opened beside the polls", 1, wires.size)
            assertEquals("$name: the polls are the polls with no socket", baseline, got)
            assertEquals("$name: the phone asked the mint nothing of its own", 3, sent.size)
            // what reached the page beyond the polls' answers: the subscribe's answer and the quote's own words, nothing else
            // (the put-away's own lines aside)
            val others = host.evaluated.filter { !it.contains("._quotePushed(") && !it.contains("._scanResult(\"poll") && !it.contains("._scanResult(\"sub") }
            if (name != "put away and back") assertEquals("$name: nothing else reached the page", emptyList<String>(), others)
            for (js in pushed()) assertTrue("$name: $js", js.startsWith("window.FoxyWallet && window.FoxyWallet._quotePushed(\"q1\", "))
        }
    }

    /** A PAID from the socket is the page's reason to ask now, never an answer: the poll that follows is the one that settles. */
    @Test
    fun aPaidFromTheSocketIsOnlyAWordToThePage() {
        subscribe("s")
        val w = wires.single()
        w.say(w.note("q1", "PAID"))
        assertEquals(1, pushed().count { it.contains("\"PAID\"") })
        assertTrue("no request of the phone's own", sent.isEmpty())
        assertEquals("only the subscribe was answered", listOf("s"), replies().map { it.first })
        // the page asks the mint now, and the mint's own word is what it is answered
        poll("p")
        sent.single().let { it.done(RouteAnswer.Done(200, """{"quote":"q1","state":"UNPAID"}""".toByteArray(), it.request.url)) }
        assertEquals(Triple("p", "200\n{\"quote\":\"q1\",\"state\":\"UNPAID\"}", null), reply("p"))
    }

    /** A socket being opened never holds up a poll: the opening runs on the sockets' own thread, not the page's. */
    @Test
    fun aSlowOpeningNeverHoldsUpAPoll() {
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        bridge = bridge(
            MintPushes(
                opener = { u, c, l ->
                    opening.countDown()
                    release.await(20, TimeUnit.SECONDS)
                    MintPushesTest.Wire(u, c, l)
                },
                allowed = { true },
            ),
        )
        subscribe("s")
        assertTrue(opening.await(20, TimeUnit.SECONDS))
        poll("p")
        assertEquals("the poll left while the socket was still being opened", 1, sent.size)
        sent.single().let { it.done(RouteAnswer.Done(200, """{"state":"UNPAID"}""".toByteArray(), it.request.url)) }
        assertEquals("200\n{\"state\":\"UNPAID\"}", reply("p").second)
        release.countDown()
        // and the subscribe is answered once it is open
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (replies().none { it.first == "s" } && System.nanoTime() < until) Thread.sleep(10)
        assertEquals(Triple("s", "ok", null), reply("s"))
    }
}
