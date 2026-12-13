package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PERF-APP-06, instant pay: the quote sockets (network/MintPushes.kt) with
 * stand-in sockets and a queue the test runs by hand. iOS's
 * FoxyTests/MintPushesTests.swift at 439258b6, case for case: an end of any kind
 * is told to the page as CLOSED; a mint that floods frames is let go; the sockets
 * are keyed by mint and quote; at most four; each state once; the real socket is
 * the relay sockets' kind on their client.
 */
class MintPushesTest {
    /** A queue run by hand: what is posted waits for [drain], what is put off waits for [advance]. */
    class HandQueue : MintPushes.Queue {
        private val now = ArrayList<() -> Unit>()
        class Timer(val at: Long, val work: () -> Unit) {
            var off = false
        }
        val timers = ArrayList<Timer>()
        var clock = 0L

        override fun post(work: () -> Unit) {
            now.add(work)
        }

        override fun later(ms: Long, work: () -> Unit): () -> Unit {
            val t = Timer(clock + ms, work)
            timers.add(t)
            return { t.off = true; timers.remove(t) }
        }

        fun drain() {
            while (now.isNotEmpty()) now.removeAt(0)()
        }

        /** Time passes: the timers due by then run, in order. */
        fun advance(ms: Long) {
            clock += ms
            while (true) {
                val due = timers.filter { it.at <= clock }.minByOrNull { it.at } ?: break
                timers.remove(due)
                if (!due.off) due.work()
                drain()
            }
            drain()
        }

        /** The timers still armed (none once every socket has ended). */
        val armed: Int get() = timers.count { !it.off }
    }

    /** One stand-in socket: what was sent on it, and what the test makes the mint say. */
    class Wire(val url: String, val circuit: String, private val listener: RelayListener) : RelaySocket {
        val sent = ArrayList<String>()
        var ended = false
        var takes = true

        override fun send(text: String): Boolean {
            if (ended || !takes) return false
            sent.add(text)
            return true
        }

        override fun close() {
            ended = true
        }

        fun say(line: String) {
            if (!ended) listener.text(line)
        }

        fun die() {
            if (!ended) listener.ended("The network connection was lost.")
        }

        val subId: String?
            get() {
                val first = sent.firstOrNull() ?: return null
                return ((Json.parse(first) as? Map<*, *>)?.get("params") as? Map<*, *>)?.get("subId") as? String
            }

        fun note(quote: String, state: String) =
            """{"jsonrpc":"2.0","method":"subscribe","params":{"subId":"${subId ?: ""}","payload":{"quote":"$quote","state":"$state"}}}"""
    }

    private val mintA = "wss://mint-a.example/v1/ws"
    private val mintB = "wss://mint-b.example/v1/ws"
    private val q = HandQueue()
    private val wires = LinkedHashMap<String, MutableList<Wire>>()
    private var t = 0L

    /** A MintPushes with stand-in sockets, switched on for the test only, and a clock the test moves. */
    private fun pushes(longestMs: Long = 60_000): MintPushes = MintPushes(
        opener = { url, circuit, listener -> Wire(url, circuit, listener).also { wires.getOrPut(url) { ArrayList() }.add(it) } },
        allowed = { true }, queue = q, longestMs = longestMs, now = { t },
    )

    private fun opened(p: MintPushes, url: String, quote: String, said: (String) -> Unit): Boolean? {
        var ok: Boolean? = null
        p.open(url, quote, "c".repeat(32), said) { ok = it }
        q.drain()
        return ok
    }

    private fun wire(url: String = mintA): Wire = wires.getValue(url).first()

    private fun Wire.hear(line: String) {
        say(line)
        q.drain()
    }

    @After
    fun down() {
        Route.openDoor()
    }

    /** The switch, on and off: off, nothing is dialled at all; on, the shared one opens only over Tor (none here). */
    @Test
    fun offNothingOpensAndOnWithNoTorNothingOpens() {
        assertTrue("instant pay is on", MintPush.ENABLED)
        var dialled = 0
        val off = MintPushes(opener = { u, c, l -> dialled++; Wire(u, c, l) }, allowed = { false }, queue = q)
        var ok: Boolean? = null
        off.open(mintA, "q1", "c", {}) { ok = it }
        q.drain()
        assertEquals("off: refused", false, ok)
        assertEquals("off: nothing dialled", 0, dialled)
        assertEquals(0, off.count)
        // on, with Tor not running (the JVM's NoTor): nothing opens, never the open connection
        val before = Route.tor
        val beforeUnprotected = Route.unprotected
        try {
            Route.tor = object : TorRoute {
                override val isRunning = false
                override val socksPort = 0
            }
            Route.unprotected = true
            val answers = java.util.concurrent.LinkedBlockingQueue<Boolean>()
            MintPushes.shared.open(mintA, "q1", "c".repeat(32), {}) { answers.add(it) }
            assertEquals("on, with Tor not running: nothing opens (never clearnet)", false, answers.poll(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, MintPushes.shared.count)
        } finally {
            Route.tor = before
            Route.unprotected = beforeUnprotected
        }
    }

    /** Fix 1: any end of the socket is told to the page, so it polls at its own pace again. */
    @Test
    fun everyEndIsToldAsClosed() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear(w.note("q1", "UNPAID"))
        w.die()
        q.drain()
        assertEquals("an error is an end", listOf("UNPAID", "CLOSED"), said)
        assertTrue(w.ended)
        assertEquals(0, p.count)
    }

    @Test
    fun theFifteenMinutesEndIsToldAsClosed() {
        val p = pushes(longestMs = 100)
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        q.advance(99)
        assertEquals(emptyList<String>(), said)
        q.advance(1)
        assertEquals(listOf("CLOSED"), said)
        assertEquals(0, p.count)
        assertTrue(wire().ended)
        assertEquals(MintPush.LONGEST_MS, 15 * 60 * 1000L)
    }

    @Test
    fun thePagesOwnUnsubscribeTellsNothing() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        p.close(mintA, "q1")
        q.drain()
        assertEquals(emptyList<String>(), said)
        assertTrue(wire().ended)
        assertEquals(0, q.armed)
    }

    @Test
    fun paidIsToldThenTheSocketsEnd() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear(w.note("q1", "PAID"))
        assertEquals(listOf("PAID", "CLOSED"), said)
        assertTrue(w.ended)
    }

    /** ISSUED, too, ends it (the quote is done with); UNPAID keeps it. */
    @Test
    fun issuedIsToldThenTheSocketsEnd() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear(w.note("q1", "UNPAID"))
        assertFalse(w.ended)
        w.hear(w.note("q1", "ISSUED"))
        assertEquals(listOf("UNPAID", "ISSUED", "CLOSED"), said)
        assertTrue(w.ended)
    }

    /** Fix 3: more than four frames in a second and the socket goes; each state reaches the page once. */
    @Test
    fun aFloodOfFramesLetsTheSocketGo() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        repeat(MintPush.MOST_FRAMES_A_SECOND) { w.hear(w.note("q1", "UNPAID")); t += 10 }
        assertEquals("the same state is told once", listOf("UNPAID"), said)
        assertFalse("four in a second is allowed", w.ended)
        w.hear(w.note("q1", "UNPAID"))
        assertTrue("the fifth in the same second ends it", w.ended)
        assertEquals(listOf("UNPAID", "CLOSED"), said)
    }

    @Test
    fun framesSpreadOverSecondsAreKept() {
        val p = pushes()
        assertEquals(true, opened(p, mintA, "q1") {})
        val w = wire()
        repeat(20) {
            t += 350
            w.hear("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}""")
        }
        assertFalse("about three a second never reaches the cap", w.ended)
    }

    @Test
    fun aFrameOver16KBEndsTheSocket() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear("x".repeat(MintPush.LARGEST_FRAME + 1))
        assertTrue(w.ended)
        assertEquals(listOf("CLOSED"), said)
    }

    /** A frame of exactly 16 KB is read; and the size is the frame's bytes, not its characters. */
    @Test
    fun sixteenKBIsTheLastFrameReadInBytes() {
        val p = pushes()
        assertEquals(true, opened(p, mintA, "q1") {})
        val w = wire()
        w.hear("x".repeat(MintPush.LARGEST_FRAME))
        assertFalse(w.ended)
        t += 2_000
        // 8193 two-byte characters: under 16 K characters, over 16 KB
        w.hear("é".repeat(MintPush.LARGEST_FRAME / 2 + 1))
        assertTrue(w.ended)
    }

    /** Review of instant pay, fix 4: more than MOST_FRAMES frames in a socket's life, however slowly, and it is let go. */
    @Test
    fun moreThanTheFramesInAllEndsTheSocket() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        repeat(MintPush.MOST_FRAMES) {
            t += 2_000
            w.hear("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}""")
        }
        assertFalse("32 in all, one each two seconds, is allowed", w.ended)
        t += 2_000
        w.hear("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}""")
        assertTrue("the 33rd ends it", w.ended)
        assertEquals(listOf("CLOSED"), said)
        assertEquals(0, p.count)
        assertEquals(0, p.clocks)
        assertEquals(0, q.armed)
        assertEquals(32, MintPush.MOST_FRAMES)
        assertEquals(64 * 1024, MintPush.MOST_BYTES)
    }

    /** Review of instant pay, fix 4: and more than MOST_BYTES in all, in frames each under 16 KB. */
    @Test
    fun moreThanTheBytesInAllEndsTheSocket() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        val big = "x".repeat(15 * 1024)
        repeat(4) {
            t += 2_000
            w.hear(big)
        }
        assertFalse("60 KB in all is allowed", w.ended)
        t += 2_000
        w.hear(big)
        assertTrue("75 KB in all ends it", w.ended)
        assertEquals(listOf("CLOSED"), said)
    }

    /**
     * Review of instant pay, fix 2: the page gone (its process ended, or it is
     * loaded again) ends every socket, told nothing, with every clock; and every
     * way the page goes reaches it (FoxyBridge.pageGone and pageStarted, the
     * WebHost's destroy and the store's page gone).
     */
    @Test
    fun thePageGoneEndsEverySocketSilently() {
        val p = pushes()
        val said = ArrayList<String>()
        for (i in 0 until MintPush.MOST_OPEN) assertEquals(true, opened(p, mintA, "q$i") { said.add(it) })
        assertEquals(MintPush.MOST_OPEN, p.count)
        p.endAllSilently()
        q.drain()
        assertEquals("the four places are free for the new page", 0, p.count)
        assertEquals(0, p.clocks)
        assertEquals(0, q.armed)
        assertEquals("told nothing: the page that opened them is gone", emptyList<String>(), said)
        assertTrue(wires.values.flatten().all { it.ended })
        assertEquals("the new page's invoice gets a socket", true, opened(p, mintA, "new") {})
        val bridge = File("src/main/java/io/islandbitcoin/foxy/bridge/FoxyBridge.kt").readText()
        assertTrue("pageGone ends the sockets", body(bridge, "    fun pageGone() {").contains("mintPush.pageGone()"))
        assertTrue("a page loaded again ends them too", body(bridge, "    fun pageStarted() {").contains("mintPush.pageGone()"))
        val host = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("the page's process ending, or Back, reaches pageGone", body(host, "    fun destroy() {").contains("bridge?.pageGone()"))
        assertTrue("the store's page gone reaches it", host.contains("override fun pageGone() { bridge?.pageGone() }"))
        val mine = File("src/main/java/io/islandbitcoin/foxy/bridge/MintPushBridge.kt").readText()
        assertTrue(body(mine, "    fun pageGone()", "\n").contains("pushes.endAllSilently()"))
    }

    /** The text from `start` to the end of its function (four spaces and a brace), or to `end`. */
    private fun body(src: String, start: String, end: String = "\n    }\n"): String {
        val at = src.indexOf(start)
        assertTrue("$start is there", at >= 0)
        val rest = src.substring(at + start.length)
        return rest.substring(0, rest.indexOf(end).let { if (it < 0) rest.length else it })
    }

    /** Fix 4: the same quote id at two mints is two sockets; one's end, or the page letting one go, leaves the other. */
    @Test
    fun socketsAreKeyedByMintAndQuote() {
        val p = pushes()
        val saidA = ArrayList<String>()
        val saidB = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "same") { saidA.add(it) })
        assertEquals(true, opened(p, mintB, "same") { saidB.add(it) })
        assertEquals("the second mint's socket did not replace the first's", 2, p.count)
        val a = wire(mintA)
        val b = wire(mintB)
        assertFalse(a.ended)
        b.hear(b.note("same", "PAID"))
        assertEquals("mint B's word reaches only mint B's watch", emptyList<String>(), saidA)
        assertEquals(listOf("PAID", "CLOSED"), saidB)
        assertFalse(a.ended)
        assertEquals(true, opened(p, mintB, "same") {})
        p.close(mintB, "same")
        q.drain()
        assertFalse("letting mint B's go leaves mint A's", a.ended)
        assertEquals(MintPushes.key("wss://MINT-A.example/v1/ws", "q"), MintPushes.key(mintA, "q"))
        assertNotEquals(MintPushes.key(mintA, "q"), MintPushes.key(mintB, "q"))
        assertNotEquals("another port is another mint", MintPushes.key("wss://mint-a.example:3338/v1/ws", "q"), MintPushes.key(mintA, "q"))
        assertNotEquals("another path is another mint", MintPushes.key("wss://mint-a.example/b/v1/ws", "q"), MintPushes.key(mintA, "q"))
    }

    @Test
    fun aNewSocketForTheSameMintAndQuoteReplacesTheOldSilently() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        assertEquals(1, p.count)
        assertTrue(wires.getValue(mintA)[0].ended)
        assertFalse(wires.getValue(mintA)[1].ended)
        assertEquals("the old one's end is not the new one's", emptyList<String>(), said)
        assertEquals("one clock, the new socket's", 1, q.armed)
        // and the old socket's late words reach nobody
        wires.getValue(mintA)[0].let { old -> old.ended = false; old.hear(old.note("q1", "PAID")) }
        assertEquals(emptyList<String>(), said)
    }

    @Test
    fun atMostFourOpen() {
        val p = pushes()
        for (i in 0 until MintPush.MOST_OPEN) assertEquals(true, opened(p, mintA, "q$i") {})
        assertEquals(false, opened(p, mintA, "q9") {})
        assertEquals(MintPush.MOST_OPEN, p.count)
        assertEquals("the fifth dialled nothing", MintPush.MOST_OPEN, wires.getValue(mintA).size)
        assertEquals(4, MintPush.MOST_OPEN)
    }

    @Test
    fun anotherQuotesStateIsNotTold() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear(w.note("q2", "PAID"))
        assertEquals(emptyList<String>(), said)
        assertFalse(w.ended)
        // nor the right quote on a subscription this socket never made
        w.hear("""{"jsonrpc":"2.0","method":"subscribe","params":{"subId":"another","payload":{"quote":"q1","state":"PAID"}}}""")
        assertEquals(emptyList<String>(), said)
        assertFalse(w.ended)
    }

    /** Instant pay: the mint refusing the subscribe (a JSON-RPC error) ends the socket, told as CLOSED. */
    @Test
    fun aRefusedSubscribeEndsTheSocket() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear("""{"jsonrpc":"2.0","error":{"code":-32601,"message":"unknown kind"},"id":0}""")
        assertTrue(w.ended)
        assertEquals(listOf("CLOSED"), said)
        assertEquals(0, p.count)
        assertFalse(MintPush.refused("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}"""))
        assertFalse(MintPush.refused("not json"))
    }

    /**
     * iOS outside review of Build 31, L10 (MintPushesTests at 9c904b80): the subscribe's answer with `"error": null` (a
     * JSON-RPC answer with no error) keeps the socket, and the quote's PAID after it is told. Fails at 3bb1869: the socket
     * was let go as refused, told CLOSED.
     */
    @Test
    fun anAnswerWithErrorNullKeepsTheSocket() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear("""{"jsonrpc":"2.0","result":{"status":"OK","subId":"x"},"error":null,"id":0}""")
        assertFalse(w.ended)
        assertEquals(emptyList<String>(), said)
        w.hear(w.note("q1", "PAID"))
        assertEquals("the quote's PAID heard on the socket kept", listOf("PAID", "CLOSED"), said)
    }

    /** Instant pay: a socket that stays quiet is kept (its watch polls beside it at its own pace), with its one clock. */
    @Test
    fun aQuietSocketIsKeptWithOneClock() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add(it) })
        val w = wire()
        w.hear("""{"jsonrpc":"2.0","result":{"status":"OK"},"id":0}""")
        q.advance(200)
        assertFalse(w.ended)
        assertEquals(emptyList<String>(), said)
        assertEquals(1, p.clocks)
        assertEquals(1, q.armed)
    }

    /** Instant pay (nothing left running): Foxy put away ends every socket, each told as CLOSED, and every clock. */
    @Test
    fun putAwayEndsEverySocketAndClock() {
        val p = pushes()
        val said = ArrayList<String>()
        assertEquals(true, opened(p, mintA, "q1") { said.add("a:$it") })
        assertEquals(true, opened(p, mintB, "q2") { said.add("b:$it") })
        assertEquals(2, p.count)
        assertEquals(2, p.clocks)
        p.endAll()
        q.drain()
        assertEquals(0, p.count)
        assertEquals(0, p.clocks)
        assertEquals(0, q.armed)
        assertEquals(setOf("a:CLOSED", "b:CLOSED"), said.toSet())
        assertTrue(wires.values.flatten().all { it.ended })
        val bridge = File("src/main/java/io/islandbitcoin/foxy/bridge/FoxyBridge.kt").readText()
        assertTrue("the put-away (PutAway's letGo) ends them", body(bridge, "    fun letGo() {").contains("mintPush.putAway()"))
        val mine = File("src/main/java/io/islandbitcoin/foxy/bridge/MintPushBridge.kt").readText()
        assertTrue(body(mine, "    fun putAway()", "\n").contains("pushes.endAll()"))
        val putAway = File("src/main/java/io/islandbitcoin/foxy/web/PutAway.kt").readText()
        assertTrue("Foxy put away reaches letGo", body(putAway, "    private fun awayNow(").contains("host()?.letGo()"))
    }

    /** Instant pay (nothing left running): every way a socket ends calls off its clock and ends the socket (its keepalive with it). */
    @Test
    fun everyEndLeavesNothingArmed() {
        for (how in listOf("paid", "issued", "error", "page", "replaced", "flood", "refused", "big", "clock", "away", "gone")) {
            wires.clear()
            val p = pushes(longestMs = 1_000)
            assertEquals(how, true, opened(p, mintA, "q1") {})
            val w = wire()
            when (how) {
                "paid" -> w.say(w.note("q1", "PAID"))
                "issued" -> w.say(w.note("q1", "ISSUED"))
                "error" -> w.die()
                "page" -> p.close(mintA, "q1")
                "replaced" -> {
                    assertEquals(true, opened(p, mintA, "q1") {})
                    p.close("q1")
                }
                "flood" -> repeat(MintPush.MOST_FRAMES_A_SECOND + 1) { w.hear(w.note("q1", "UNPAID")) }
                "refused" -> w.say("""{"jsonrpc":"2.0","error":{"code":-1},"id":0}""")
                "big" -> w.say("x".repeat(MintPush.LARGEST_FRAME + 1))
                "clock" -> q.advance(1_000)
                "away" -> p.endAll()
                else -> p.endAllSilently()
            }
            q.drain()
            assertEquals(how, 0, p.count)
            assertEquals(how, 0, p.clocks)
            assertEquals(how, 0, q.armed)
            assertTrue(how, wires.getValue(mintA).all { it.ended })
        }
    }

    /** No Tor, the door shut, a socket that will not take the subscribe: `done(false)` with nothing kept, and no clock. */
    @Test
    fun aSocketThatCannotOpenIsRefusedAndKeepsNothing() {
        val none = MintPushes(opener = { _, _, _ -> null }, allowed = { true }, queue = q)
        var ok: Boolean? = null
        none.open(mintA, "q1", "c", {}) { ok = it }
        q.drain()
        assertEquals(false, ok)
        assertEquals(0, none.count)
        assertEquals(0, q.armed)
        // an opener that throws is the same refusal, never an answer owed for good
        val throws = MintPushes(opener = { _, _, _ -> throw IllegalStateException("no trust manager") }, allowed = { true }, queue = q)
        ok = null
        throws.open(mintA, "q1", "c", {}) { ok = it }
        q.drain()
        assertEquals(false, ok)
        // a socket already gone that takes nothing: let go unsaid
        val said = ArrayList<String>()
        val gone = MintPushes(opener = { u, c, l -> Wire(u, c, l).also { it.takes = false; wires.getOrPut(u) { ArrayList() }.add(it) } }, allowed = { true }, queue = q)
        ok = null
        gone.open(mintA, "q1", "c", { said.add(it) }) { ok = it }
        q.drain()
        assertEquals(false, ok)
        assertEquals(0, gone.count)
        assertEquals(0, q.armed)
        assertTrue(wire().ended)
        assertEquals(emptyList<String>(), said)
        // and a quote id no mint makes dials nothing
        val p = pushes()
        assertEquals(false, opened(p, mintB, "q\"],\"x") {})
        assertFalse(mintB in wires)
    }

    /** The subscribe goes on the socket, on the circuit the page named; `done` before anything the socket says. */
    @Test
    fun theSubscribeIsTheFirstThingSentOnTheNamedCircuit() {
        val p = pushes()
        val order = ArrayList<String>()
        p.open(mintA, "q1", "ab".repeat(16), { order.add("said $it") }) { order.add("done $it") }
        q.drain()
        val w = wire()
        assertEquals("ab".repeat(16), w.circuit)
        assertEquals(1, w.sent.size)
        val params = (Json.parse(w.sent.single()) as Map<*, *>)["params"] as Map<*, *>
        assertEquals(listOf("q1"), params["filters"])
        assertEquals(36, (params["subId"] as String).length)
        w.hear(w.note("q1", "PAID"))
        assertEquals(listOf("done true", "said PAID", "said CLOSED"), order)
        // a second socket's subscription is its own
        assertEquals(true, opened(p, mintA, "q2") {})
        assertNotEquals(w.subId, wires.getValue(mintA)[1].subId)
    }

    /** Fix 5: the real socket is Tor's or nothing, the relay sockets' own pinged client, and no frame over 16 KB. */
    @Test
    fun theRealSocketIsTheRelaySocketsKind() {
        val src = File("src/main/java/io/islandbitcoin/foxy/network/MintPushes.kt").readText()
        assertTrue(src.contains("RouteSocket.start(url, circuit, listener, MintPush.LARGEST_FRAME)"))
        val route = File("src/main/java/io/islandbitcoin/foxy/network/RouteSocket.kt").readText()
        assertTrue("RouteSocket.start takes the pinged client (REL-CONN-02)", route.contains("open(RouteHttp.socketClient(circuit), url, listener, largest)"))
        assertTrue("and refuses without Tor", body(route, "    fun start(").contains("if (!Route.tor.isRunning) return null"))
        assertTrue("and while the door is shut", body(route, "    fun start(").contains("if (Route.shut())"))
        val bridge = File("src/main/java/io/islandbitcoin/foxy/bridge/MintPushBridge.kt").readText()
        assertFalse("the bridge opens nothing itself", bridge.contains("RouteSocket"))
        assertTrue(bridge.contains("if (!MintPush.ENABLED) return resolve(id, null, OFF)"))
    }
}
