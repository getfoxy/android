package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The printed code's mailbox and notes (iOS FoxyTests/QrBoxTests.swift at ab276d8b): the ask's shape, one circuit for a
 * box at the four relays together, each relay's share and patience, the grace after two have ended, and a note stamped
 * with the shared vectors' work, posted everywhere and answered at two.
 */
class QrBoxTest {
    private val now = 1_800_000_000L
    private val box = "ab".repeat(32)

    @After
    fun down() {
        QrBox.cutLast.clear()
        QrBox.deadLast.clear()
    }

    private fun body(vararg pairs: Pair<String, Any?>): Map<String, Any?> = mapOf(*pairs)

    @Test
    fun anAskNamesOneBoxInTheWindow() {
        val ask = QrBox.check(body("box" to box, "since" to (now - 86_400).toDouble(), "untils" to listOf(null, (now - 3_600).toDouble()),
            "limit" to 500.0, "most" to 524_288.0), now)!!
        assertEquals(box, ask.box)
        assertEquals("one until a relay, null where the page named none", QrBox.RELAYS.size, ask.untils.size)
        assertEquals(now - 3_600, ask.untils[1])
        assertNull(ask.untils[0])
        val n = now.toDouble()
        for (bad in listOf(
            body("box" to box + box, "since" to n, "limit" to 1.0, "most" to 1.0),
            body("box" to box.uppercase(), "since" to n, "limit" to 1.0, "most" to 1.0),
            body("box" to listOf(box, box), "since" to n, "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n - 40 * 86_400, "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n + 2 * 86_400, "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n, "untils" to listOf(n - 1), "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n, "limit" to 501.0, "most" to 1.0),
            body("box" to box, "since" to n, "limit" to 0.0, "most" to 1.0),
            body("box" to box, "since" to n, "limit" to 1.0, "most" to 3.0 * 1024 * 1024),
            body("box" to box, "since" to true, "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n + 0.5, "limit" to 1.0, "most" to 1.0),
            body("box" to box, "since" to n, "untils" to List(QrBox.RELAYS.size + 1) { null }, "limit" to 1.0, "most" to 1.0),
        )) assertNull(bad.toString(), QrBox.check(bad, now))
    }

    @Test
    fun theReqAndWhatARelaySays() {
        val ask = QrBox.check(body("box" to box, "since" to (now - 100).toDouble(), "limit" to 500.0, "most" to 10.0), now)!!
        assertEquals("[\"REQ\",\"s1\",{\"kinds\":[1059],\"#p\":[\"$box\"],\"since\":${now - 100},\"until\":$now,\"limit\":500}]", QrBox.req("s1", ask, now))
        assertFalse(QrBox.req("s1", ask, null).contains("until"))
        assertEquals(QrBox.Heard.End, QrBox.heard("[\"EOSE\",\"s1\"]", "s1"))
        assertEquals(QrBox.Heard.End, QrBox.heard("[\"CLOSED\",\"s1\",\"x\"]", "s1"))
        assertEquals("another subscription's end is not this one's", QrBox.Heard.Other, QrBox.heard("[\"EOSE\",\"s2\"]", "s1"))
        assertEquals("only kind 1059", QrBox.Heard.Other, QrBox.heard(event("s1", kind = 1), "s1"))
        assertTrue((QrBox.heard(event("s1"), "s1") as QrBox.Heard.Event).json.contains("1059"))
        assertEquals("{\"relays\":[{\"ok\":true,\"full\":false,\"events\":[{\"a\":1}]},{\"ok\":false,\"full\":false,\"events\":[]}]}",
            QrBox.answer(listOf(QrBox.Result(true, listOf("{\"a\":1}"), false), QrBox.Result(false, emptyList(), false))))
        assertEquals(listOf("wss://relay.minibits.cash", "wss://nostr.bitcoiner.social", "wss://relay.primal.net", "wss://purplerelay.com"), QrBox.RELAYS)
        assertTrue(QrBox.RELAYS.none { it.contains("damus") || it.contains("nos.lol") || it.contains("wirednet") })
        assertTrue("the page's 30 s wait covers every relay's", QrBox.PATIENCE_MS < 30_000)
    }

    private fun event(sub: String, kind: Int = 1059, content: String = "x"): String =
        "[\"EVENT\",\"$sub\",{\"id\":\"${"00".repeat(32)}\",\"pubkey\":\"${"11".repeat(32)}\",\"created_at\":$now,\"kind\":$kind,\"tags\":[],\"content\":\"$content\",\"sig\":\"\"}]"

    /** Stand-in relays: each socket remembers its circuit and the REQ, and a test speaks for it. */
    private inner class Wire(val url: String, val circuit: String, val listener: RelayListener) : RelaySocket {
        val sent = ArrayList<String>()
        var closed = false
        override fun send(text: String): Boolean { sent.add(text); return true }
        override fun close() { closed = true }
        val sub: String get() = Regex("\\[\"REQ\",\"([^\"]+)\"").find(sent[0])!!.groupValues[1]
    }

    private val wires = ArrayList<Wire>()
    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private var clock = 0L
    private var results: List<QrBox.Result>? = null

    private fun run(ask: QrBox.Ask) = QrBox.run(ask, QrBox.RELAYS, "c1", { u, c, l -> Wire(u, c, l).also { wires.add(it) } },
        { it.run() }, { ms, r -> timers.add(ms to r) }, { clock }) { r ->
        assertNull("answered once", results)
        results = r
    }

    private fun ask(most: Int = 1_000_000, limit: Int = 500) =
        QrBox.check(body("box" to box, "since" to (now - 100).toDouble(), "limit" to limit.toDouble(), "most" to most.toDouble()), now)!!

    @Test
    fun theRelaysOfABoxAreAskedTogetherOnItsOneCircuit() {
        run(ask())
        assertEquals(QrBox.RELAYS, wires.map { it.url })
        assertEquals("one circuit for the box", setOf("c1"), wires.map { it.circuit }.toSet())
        assertTrue(wires.all { it.sent.single().contains(box) })
        for (w in wires) {
            w.listener.text(event(w.sub))
            w.listener.text("[\"EOSE\",\"${w.sub}\"]")
        }
        val r = results!!
        assertEquals(4, r.size)
        assertTrue(r.all { it.ok && it.events.size == 1 && !it.full })
        assertTrue("every socket let go", wires.all { it.closed })
    }

    @Test
    fun eachRelayHasItsShareOfTheBytes() {
        val one = (QrBox.heard(event("x"), "x") as QrBox.Heard.Event).json.toByteArray().size
        run(ask(most = 4 * (one * 2 + 1)))
        val w = wires[0]
        repeat(3) { w.listener.text(event(w.sub)) }
        for (o in wires.drop(1)) o.listener.text("[\"EOSE\",\"${o.sub}\"]")
        val r = results!!
        assertEquals("stopped at its share", 2, r[0].events.size)
        assertTrue("a share cut is said full, so the page asks on", r[0].full && r[0].ok)
    }

    @Test
    fun aSilentRelayIsCutThreeSecondsAfterTwoHaveEndedAndSparedNextLook() {
        run(ask())
        wires[0].listener.text("[\"EOSE\",\"${wires[0].sub}\"]")
        wires[1].listener.text("[\"EOSE\",\"${wires[1].sub}\"]")
        assertNull(results)
        val grace = timers.single { it.first == QrBox.GRACE_MS }
        grace.second()
        val r = results!!
        assertEquals(listOf(true, true, false, false), r.map { it.ok })
        assertEquals(setOf(QrBox.RELAYS[2], QrBox.RELAYS[3]), QrBox.cutLast.keys)
        // a later look, a minute on: the two cut last time are given their full patience
        results = null; wires.clear(); timers.clear()
        clock += QrBox.SPARE_AFTER_MS + 1
        run(ask())
        wires[0].listener.text("[\"EOSE\",\"${wires[0].sub}\"]")
        wires[1].listener.text("[\"EOSE\",\"${wires[1].sub}\"]")
        timers.single { it.first == QrBox.GRACE_MS }.second()
        assertNull("spared: still waiting on them", results)
        wires[2].listener.text("[\"EOSE\",\"${wires[2].sub}\"]")
        // the fourth runs out of its patience: dead, cut at the grace from now on
        for (t in timers.filter { it.first == QrBox.PATIENCE_MS }) t.second()
        assertEquals(listOf(true, true, true, false), results!!.map { it.ok })
        assertTrue(QrBox.RELAYS[3] in QrBox.deadLast)
        assertFalse("one that answered is cut no more", QrBox.cutLast.containsKey(QrBox.RELAYS[2]))
    }

    @Test
    fun aRelayThatCannotBeOpenedIsNotOk() {
        QrBox.run(ask(), QrBox.RELAYS, "c1", { _, _, _ -> null }, { it.run() }, { ms, r -> timers.add(ms to r) }, { clock }) { results = it }
        assertEquals(List(4) { false }, results!!.map { it.ok })
    }

    // MARK: the note

    @Suppress("UNCHECKED_CAST")
    private fun vector(): Map<String, Any?> = TestSupport.fixture("qr-claim-note.json") as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun inner(): String = (vector()["P"] as Map<String, Any?>)["inner"] as String

    @Test
    fun aNoteIsOnlyTheInnerLayerToOneBox() {
        val boxDay = vector()["box_day"] as String
        val inner = inner()
        assertNotNull(QrNote.check(mapOf("box" to boxDay, "inner" to inner)))
        assertNull("a box is 32 lowercase hex bytes", QrNote.check(mapOf("box" to boxDay.uppercase(), "inner" to inner)))
        assertNull(QrNote.check(mapOf("box" to boxDay, "inner" to "{\"v\":1,\"E\":\"02\",\"n\":\"00\",\"c\":\"x\"}")))
        assertNull("nothing but the inner layer is posted", QrNote.check(mapOf("box" to boxDay, "inner" to "hello")))
        assertNull(QrNote.check(mapOf("box" to boxDay, "inner" to inner.replace("{\"v\":1,", "{\"v\":1,\"x\":2,"))))
        assertNull(QrNote.check(mapOf("box" to boxDay, "inner" to "a".repeat(QrNote.MOST_INNER + 1))))
    }

    @Test
    fun theStampShowsTwentyBitsAndTheBoxOpensIt() {
        val v = vector()
        val inner = inner()
        val boxBytes = NostrEvent.bytes(v["box_day"] as String)
        val b = NostrEvent.bytes(v["b_day"] as String)
        val ev = QrNote.stamp(boxBytes, inner, now)
        assertEquals(1059, ev.kind)
        assertEquals(now, ev.createdAt)
        assertEquals(2, ev.tags.size)
        assertEquals(listOf("p", NostrEvent.hex(boxBytes)), ev.tags[0])
        assertEquals("work", ev.tags[1][0])
        val nHex = ev.tags[1][1]
        assertTrue(Regex("^[0-9a-f]{16}$").matches(nHex))
        val c = QrNote.workCommit(NostrEvent.bytes(ev.pubkey), boxBytes, ev.createdAt, ev.content)
        assertTrue("20 leading zero bits", QrNote.zeroBits(QrNote.workHash(c, java.lang.Long.parseUnsignedLong(nHex, 16))) >= 20)
        assertEquals("the id is the event's own", NostrEvent.withId(ev).id, ev.id)
        assertTrue(NostrCrypto.verify(NostrEvent.bytes(ev.sig), NostrEvent.bytes(ev.id), NostrEvent.bytes(ev.pubkey)))
        val opened = NostrCrypto.decrypt(ev.content, NostrCrypto.conversationKey(b, NostrEvent.bytes(ev.pubkey)))
        assertEquals("the card's viewer opens it with the day's b", inner, opened?.toString(Charsets.UTF_8))
        assertNotEquals("another throwaway key each note", ev.pubkey, QrNote.stamp(boxBytes, inner, now, bits = 8).pubkey)
    }

    @Test
    fun theGrindFindsTheSameNAsThePlainLoop() {
        for (seed in 0 until 12) {
            val c = NostrCrypto.sha256("grind $seed".toByteArray())
            var plain = 0L
            while (QrNote.zeroBits(QrNote.workHash(c, plain)) < 10) plain++
            assertEquals("seed $seed", plain, QrNote.grind(c, 10))
        }
        assertEquals(8, QrNote.zeroBits(byteArrayOf(0, 0xff.toByte())))
        assertEquals(15, QrNote.zeroBits(byteArrayOf(0, 1)))
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun theWorkIsTheVectorsWork() {
        val q = vector()["Q"] as Map<String, Any?>
        val ev = q["event"] as Map<String, Any?>
        val tags = ev["tags"] as List<List<String>>
        val c = QrNote.workCommit(NostrEvent.bytes(ev["pubkey"] as String), NostrEvent.bytes(tags[0][1]), (ev["created_at"] as Double).toLong(), ev["content"] as String)
        assertEquals(q["work_commit"], NostrEvent.hex(c))
        val n = java.lang.Long.parseUnsignedLong(tags[1][1], 16)
        assertEquals(q["work_hash"], NostrEvent.hex(QrNote.workHash(c, n)))
        assertEquals((q["work_bits"] as Double).toInt(), QrNote.zeroBits(QrNote.workHash(c, n)))
    }

    @Test
    fun aNoteGoesToEveryRelayAndIsAnsweredAtTwoAndFewerOnceAllHaveAnswered() {
        val ev = QrNote.stamp(NostrEvent.bytes(box), inner(), now, bits = 4)
        val asked = ArrayList<Pair<String, (String?) -> Unit>>()
        var told: Int? = null
        var held = 0
        QrNote.post(ev, QrBox.RELAYS, { it.run() }, { m, id, relay, done -> assertTrue(m.contains(id)); asked.add(relay to done) },
            { held++; { held-- } }) { assertNull("told once", told); told = it }
        assertEquals(QrBox.RELAYS, asked.map { it.first })
        asked[0].second(null)
        assertNull(told)
        asked[1].second("blocked")
        asked[2].second(null)
        assertEquals("answered at two", 2, told)
        assertEquals("the rest still counted out", 1, held)
        asked[3].second(null)
        assertEquals(0, held)
        // fewer than two: said once every relay has answered
        told = null; asked.clear()
        QrNote.post(ev, QrBox.RELAYS, { it.run() }, { _, _, relay, done -> asked.add(relay to done) }, { {} }) { told = it }
        asked[0].second(null)
        for (a in asked.drop(1)) a.second("no")
        assertEquals(1, told)
    }
}
