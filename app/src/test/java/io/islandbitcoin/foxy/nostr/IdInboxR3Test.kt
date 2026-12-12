package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.notify.SomethingNewRules
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outside audit #3 (Part B) on the Ecash ID's inbox (nostr/IdInbox.kt): today's REQs sent first and kept open (M6, iOS
 * 2fa3039a `stayOpen`), a wrap kept by SOMETHING NEW's look opened from a REQ not built yet (M6), a wrap marked read only
 * once its signature is its own (AND-H5), `NostrEvent.wrapFor` (iOS 33c8587e), and a relay that floods while a wrap opens
 * let go (M10). Each fails on android-b34 492662d; the timings say what the receive path costs.
 */
class IdInboxR3Test {
    @After
    fun tearDown() {
        IdInbox.opening = null
    }

    private fun eose(inbox: IdInbox, ask: Int, relay: Int) = inbox.took("[\"EOSE\",\"${inbox.asks[ask].subscription}\"]", relay)

    private fun sub(text: String) = (Json.parse(text) as List<*>)[1] as String

    /** M6 (iOS 2fa3039a): the first `stayOpen` REQs, at most half of mostOpen, stay open when they end; the rest go in turn. */
    @Test
    fun todaysReqsSentFirstStayOpen() {
        val relays = FakeRelays()
        val wanted = List(20) { IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000) }
        val inbox = IdInbox.make(wanted, "test ids", mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.stayOpen = 12 // held to half of sixteen: eight
        inbox.open {}
        val sent = relays.sockets[0].sent
        relays.sockets[0].listener.opened()
        assertEquals(16, sent.size)
        for (i in 0 until 8) eose(inbox, i, 0)
        assertEquals("the first eight end and stay open: nothing closed, nothing more sent", 16, sent.size)
        eose(inbox, 8, 0)
        assertEquals("the ninth is closed for the next", 18, sent.size)
        assertEquals("[\"CLOSE\",\"${inbox.asks[8].subscription}\"]", sent[16])
        assertEquals(inbox.asks[16].subscription, sub(sent[17]))
        inbox.close()
    }

    /** The Ecash ID's listen keeps open the REQs at the head of its plan that are today's. */
    @Test
    fun todayFirstCountsTheHeadOfThePlan() {
        val today = 20_770
        val plan = CashuID.listenAsks((0 until 50).map { CashuID.ListenID((49 - it).toLong(), today) }, today)
        assertEquals(CashuID.TODAY_KEPT_OPEN, CashuID.todayFirst(plan))
        assertEquals(0, CashuID.todayFirst(plan.drop(CashuID.TODAY_KEPT_OPEN)))
    }

    /**
     * M6: a kept wrap to a key of a REQ not built yet is opened at once (its REQ built then, and only that far); with
     * `keptPlaces` set, only those REQs are looked through. Measured: the kept wrap's open, before and after.
     */
    @Test
    fun aKeptWrapPastTheBuiltReqsOpensAndIsTimed() {
        val relays = FakeRelays()
        val secrets = List(40) { NostrCrypto.newKey() }
        val wanted = secrets.map { IdInbox.Wanted(listOf(it), 1_700_000_000) }
        val got = ArrayList<String>()
        val inbox = IdInbox.make(wanted, "test ids", mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = { got.add(it) },
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val built = { inbox.asks.count { it.pubkeys.isNotEmpty() } }
        assertEquals(16, built())
        // one to an early REQ (built at once): the time a kept wrap took before this change
        val early = NostrEvent.giftWrapped("{\"n\":3}", NostrCrypto.publicKey(secrets[3]))
        var t0 = System.nanoTime()
        var taken: Set<String>? = null
        inbox.takeKept(listOf(NostrEvent.json(early))) { taken = it }
        val earlyMs = (System.nanoTime() - t0) / 1e6
        assertEquals(setOf(early.id), taken)
        // the last REQ's (39): built now, last first, so nothing between is built
        val late = NostrEvent.giftWrapped("{\"n\":39}", NostrCrypto.publicKey(secrets[39]))
        t0 = System.nanoTime()
        inbox.takeKept(listOf(NostrEvent.json(late))) { taken = it }
        val lateMs = (System.nanoTime() - t0) / 1e6
        println("[timing] a kept wrap opened: to a built REQ $earlyMs ms; to REQ 39, not built (before: never opened) $lateMs ms")
        assertEquals(setOf(late.id), taken)
        assertEquals(listOf("{\"n\":3}", "{\"n\":39}"), got)
        assertEquals("only the REQ it is to built", 17, built())
        // a wrap to a key none of the kept places holds builds nothing past them
        inbox.keptPlaces = setOf(30)
        val stranger = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        inbox.takeKept(listOf(NostrEvent.json(stranger))) { taken = it }
        assertEquals(emptySet<String>(), taken)
        assertEquals("only the kept place looked through", 18, built())
        assertTrue("well under a frame per kept wrap", lateMs < 250)
        inbox.close()
    }

    /** AND-H5: wrapFor takes only a kind 1059 p-tagged to one of the keys whose id and signature are its own. */
    @Test
    fun wrapForTakesOnlyAGenuineWrapToTheKeys() {
        val mine = NostrCrypto.newKey()
        val key = Bytes.hex(NostrCrypto.publicKey(mine))
        val genuine = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(mine))
        fun obj(e: NostrEvent.Event) = Json.parse(NostrEvent.json(e))
        assertNotNull(NostrEvent.wrapFor(obj(genuine), setOf(key)))
        assertNull("to other keys", NostrEvent.wrapFor(obj(genuine), setOf("ab".repeat(32))))
        assertNull("a signature not its own", NostrEvent.wrapFor(obj(genuine.copy(sig = "0".repeat(128))), setOf(key)))
        assertNull("an id not its own", NostrEvent.wrapFor(obj(genuine.copy(id = "a".repeat(64))), setOf(key)))
        val rumor = NostrEvent.signed(genuine.copy(kind = 1), NostrCrypto.newKey())
        assertNull("not a wrap", NostrEvent.wrapFor(obj(rumor.copy(tags = listOf(listOf("p", key)))), setOf(key)))
    }

    /** AND-H5: a genuine wrap is still marked read, once, at every relay that sends it; a forged copy first does not stop it. */
    @Test
    fun aGenuineWrapIsMarkedReadOnceAfterAForgery() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "test", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val told = ArrayList<String>()
        inbox.onWrapRead = { told.add(it) }
        val genuine = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(mine))
        val line = { e: NostrEvent.Event -> "[\"EVENT\",\"${inbox.asks[0].subscription}\"," + NostrEvent.json(e) + "]" }
        inbox.took(line(genuine.copy(sig = "1".repeat(128))))
        assertEquals(emptyList<String>(), told)
        inbox.took(line(genuine))
        inbox.took(line(genuine))
        assertEquals(listOf(genuine.id), told)
        // what the check costs on the receive path: a page of wraps to this key, each read once, signature checked
        val page = List(200) { NostrEvent.giftWrapped("{\"n\":$it}", NostrCrypto.publicKey(mine)) }
        val t0 = System.nanoTime()
        for (w in page) inbox.took(line(w))
        val ms = (System.nanoTime() - t0) / 1e6
        val t1 = System.nanoTime()
        for (w in page) NostrEvent.verified(w)
        val checkMs = (System.nanoTime() - t1) / 1e6
        println("[timing] 200 wraps read and opened: $ms ms; of which the added signature checks alone: $checkMs ms")
        assertEquals(201, told.size)
        inbox.close()
    }

    /** M10: a relay that floods while a wrap opens is let go for this listen, its queue with it. */
    @Test
    fun aRelayThatFloodsWhileAWrapOpensIsLetGo() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val pending = ArrayList<Runnable>()
        IdInbox.opening = { pending.add(it) }
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "test", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets[0].listener.opened()
        val s = inbox.asks[0].subscription
        relays.sockets[0].listener.text("[\"EVENT\",\"$s\"," + NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(mine))) + "]")
        val junk = "[\"NOTICE\",\"" + "x".repeat(100) + "\"]"
        repeat(IdInbox.MOST_WAITING_LINES) { relays.sockets[0].listener.text(junk) }
        assertTrue("held to the cap, still listening", !relays.sockets[0].closed)
        relays.sockets[0].listener.text(junk)
        assertTrue("past it: the relay let go", relays.sockets[0].closed)
        pending.forEach { it.run() }
        inbox.close()
    }

    /** Kept wraps are what the look found: a held one is exactly the relay's event, for takeKept (SomethingNewRules.heldEvent). */
    @Test
    fun aHeldWrapReadsBackAsTheEvent() {
        val w = NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        val held = SomethingNewRules.heldEvent(Json.parse(NostrEvent.json(w)) as Map<*, *>)!!
        assertEquals(w, NostrEvent.parse(held.json))
    }

    /** The order listenAsks sent before (android-b34 492662d): the oldest group first and today's last, each in its own order. */
    private fun oldOrder(plan: List<CashuID.ListenAsk>): List<CashuID.ListenAsk> {
        val todays = plan.filter { it.group == 0 }
        val kept = todays.take(CashuID.todayFirst(plan))
        val rest = todays.drop(kept.size)
        return (CashuID.GROUPS - 1 downTo 1).flatMap { g -> plan.filter { it.group == g } } + rest + kept
    }

    /**
     * M6, measured on the receive path: a payment made while Foxy was away, on today's keys, read at the open. A stand-in
     * relay answers every REQ open at each turn (one turn: a round trip over Tor, a few hundred ms) with its end, and today's
     * with the payment. Before: today's group went last, after every older REQ, sixteen at a time; now first.
     */
    @Test
    fun aPaymentOnTodaysKeysLandsInTheFirstTurn() {
        val today = 20_770
        val ids = (0 until 20).map { CashuID.ListenID((19 - it).toLong(), today - 6) }
        val qs = List(20) { NostrCrypto.newKey() }
        fun turns(plan: List<CashuID.ListenAsk>, stayOpen: Int): Pair<Int, Double> {
            val relays = FakeRelays()
            val wanted = io.islandbitcoin.foxy.bridge.CashuIdBridge.wanted(plan, qs, (0 until 20).associate { it.toLong() to it })
            var paidAt = -1
            var turn = 0
            val inbox = IdInbox.make(wanted, "test ids", mostOpen = IdInbox.MOST_OPEN_ASKS, stablePads = true, padSalt = ByteArray(32) { 7 },
                onPayment = { paidAt = turn }, connect = relays.connect, main = relays.main, after = relays.after)!!
            inbox.stayOpen = stayOpen
            // the payment to ID 0, today: in the REQ that holds (0, today)
            val at = plan.indexOfFirst { a -> a.pairs.any { it.index == 0L && it.day == today } }
            val pay = NostrEvent.giftWrapped("{\"paid\":1}", CashuID.dropKey(NostrCrypto.publicKey(qs[0]), today.toLong(), 5))
            val t0 = System.nanoTime()
            inbox.open {}
            val sock = relays.sockets[0]
            sock.listener.opened()
            val answered = HashSet<String>()
            while (paidAt < 0 && turn < 500) {
                turn++
                val open = sock.sent.filter { it.startsWith("[\"REQ\"") }.map { sub(it) }.filter { it !in answered }
                if (open.isEmpty()) break
                for (s in open) {
                    answered.add(s)
                    if (s == inbox.asks[at].subscription) sock.listener.text("[\"EVENT\",\"$s\"," + NostrEvent.json(pay) + "]")
                    sock.listener.text("[\"EOSE\",\"$s\"]")
                }
            }
            val ms = (System.nanoTime() - t0) / 1e6
            inbox.close()
            return paidAt to ms
        }
        val plan = CashuID.listenAsks(ids, today)
        val (before, beforeMs) = turns(oldOrder(plan), 0)
        val (after, afterMs) = turns(plan, CashuID.todayFirst(plan))
        println("[timing] an Ecash ID payment made while away, ${plan.size} REQs: before ${before} relay turn(s) ($beforeMs ms here), " +
            "after ${after} ($afterMs ms here)")
        assertEquals("now in the first turn", 1, after)
        assertTrue("before: only after the older days ($before turns)", before > after)
    }
}
