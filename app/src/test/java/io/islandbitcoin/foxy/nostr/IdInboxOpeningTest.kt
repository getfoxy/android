package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-APP-05: a relay's wraps opened off the main thread ([IdInbox.opening]) and handed on back on it, at most once,
 * never after the inbox closed; a stable filler's key worked out once ([IdInbox.stablePadKey]); a line's REQ found by
 * its subscription at once.
 */
class IdInboxOpeningTest {
    private val relays = FakeRelays()
    private val waiting = ArrayList<Runnable>()

    @After
    fun noOpeningThread() {
        IdInbox.opening = null
        IdInbox.unwrapping = { w, k -> NostrEvent.unwrap(w, k) }
    }

    private fun relayMessage(event: NostrEvent.Event, sub: String) = "[\"EVENT\",\"$sub\"," + NostrEvent.json(event) + "]"

    private fun inbox(q: ByteArray, got: (String) -> Unit): IdInbox {
        val wanted = CashuID.listenAsks(listOf(CashuID.ListenID(0, 20_400)), 20_400).map { ask ->
            IdInbox.Wanted(CashuID.dropSecrets(q, ask.pairs.map { it.day.toLong() }), ask.since)
        }
        return IdInbox.make(wanted, "test id inbox", pages = 8, onPayment = got, connect = relays.connect, main = relays.main, after = relays.after)!!
    }

    @Test
    fun aWrapIsOpenedOnTheOpeningThreadAndHandedOnOnce() {
        IdInbox.opening = { waiting.add(it) }
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val box = inbox(q) { got.add(it) }
        val sub = box.asks.last().subscription
        val wrap = NostrEvent.giftWrapped("{\"day\":1}", CashuID.dropKey(nostr, 20_400, 9))
        // the same wrap from two relays before either is opened: one opening, one hand-on (review of b4/pay, M1)
        box.took(relayMessage(wrap, sub))
        box.took(relayMessage(wrap, sub))
        assertEquals("nothing is opened where the line was read", emptyList<String>(), got)
        assertEquals("a copy is not opened beside the first", 1, waiting.size)
        waiting.toList().forEach { it.run() }
        waiting.clear()
        assertEquals(listOf("{\"day\":1}"), got)
        assertEquals("the copy is dropped once the first opened", 0, waiting.size)
        // one that does not open is handed on as nothing
        box.took(relayMessage(NostrEvent.giftWrapped("{\"bare\":1}", nostr), sub))
        waiting.toList().forEach { it.run() }
        waiting.clear()
        assertEquals(listOf("{\"day\":1}"), got)
        // opened after the inbox closed: dropped
        box.took(relayMessage(NostrEvent.giftWrapped("{\"late\":1}", CashuID.dropKey(nostr, 20_400, 3)), sub))
        box.close()
        waiting.toList().forEach { it.run() }
        assertEquals(listOf("{\"day\":1}"), got)
    }

    /** M1: four hundred copies of one wrap from a relay queue one opening, not four hundred. */
    @Test
    fun copiesOfOneWrapQueueOneOpening() {
        IdInbox.opening = { waiting.add(it) }
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val box = inbox(q) { got.add(it) }
        var answer: Boolean? = null
        box.open { answer = it }
        relays.sockets[0].listener.opened()
        val sub = box.asks.last().subscription
        val line = relayMessage(NostrEvent.giftWrapped("{\"once\":1}", CashuID.dropKey(nostr, 20_400, 4)), sub)
        repeat(400) { relays.sockets[0].listener.text(line) }
        assertEquals(1, waiting.size)
        while (waiting.isNotEmpty()) { val r = waiting.removeAt(0); r.run() }
        assertEquals(listOf("{\"once\":1}"), got)
        box.close()
    }

    /**
     * H1: an EOSE behind a wrap still being opened waits for it. The Ecash ID's REQ is said ended (`onAskEnded`) only once
     * the wrap before its EOSE has been handed on, and a one-relay open answers only then.
     */
    @Test
    fun anEoseWaitsForTheWrapBeforeIt() {
        IdInbox.opening = { waiting.add(it) }
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val events = mutableListOf<String>()
        val box = inbox(q) { events.add("paid:$it") }
        box.onAskEnded = { events.add("ended:$it") }
        var answer: Boolean? = null
        box.open { answer = it; events.add("answered") }
        val relay = relays.sockets[0]
        relay.listener.opened()
        val last = box.asks.size - 1
        for (i in 0 until last) relay.listener.text("[\"EOSE\",\"${box.asks[i].subscription}\"]")
        val sub = box.asks[last].subscription
        relay.listener.text(relayMessage(NostrEvent.giftWrapped("{\"day\":9}", CashuID.dropKey(nostr, 20_400, 9)), sub))
        relay.listener.text("[\"EOSE\",\"$sub\"]")
        assertNull("not answered while the wrap is opening", answer)
        assertTrue(events.none { it == "ended:$last" })
        waiting.toList().forEach { it.run() }
        waiting.clear()
        val paid = events.indexOf("paid:{\"day\":9}")
        assertTrue(events.toString(), paid >= 0)
        assertTrue("the REQ ends after its wrap: $events", events.indexOf("ended:$last") > paid)
        assertEquals(true, answer)
        box.close()
    }

    /** Every relay's inbox: relay 1 a fake copy of the real wrap's id (its signature zeroed), relay 0 the real one and its EOSE. */
    private fun everyRelayBox(q: ByteArray, got: (String) -> Unit): IdInbox {
        val wanted = listOf(IdInbox.Wanted(CashuID.dropSecrets(q, listOf(20_400L)), 1000))
        val box = IdInbox.make(wanted, "test every", pages = 8, everyRelay = true, onPayment = got,
            connect = relays.connect, main = relays.main, after = relays.after)!!
        box.open { }
        relays.sockets.forEach { it.listener.opened() }
        return box
    }

    /**
     * Review of b4/pay, R2-1: a relay streaming fakes with the real wrap's id does not hold the real copy, parked from
     * another relay, nor that relay's EOSE: the real one is handed on at the second opening, not after the fakes.
     */
    @Test
    fun aStreamOfFakesWithTheIdDoesNotHoldTheRealCopy() {
        IdInbox.opening = { waiting.add(it) }
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val box = everyRelayBox(q) { got.add(it) }
        val sub = box.asks[0].subscription
        val real = NostrEvent.giftWrapped("{\"real\":1}", CashuID.dropKey(nostr, 20_400, 0))
        val fake = real.copy(sig = "00".repeat(64))
        val honest = relays.sockets[0].listener
        val attacker = relays.sockets[1].listener
        attacker.text(relayMessage(fake, sub))
        honest.text(relayMessage(real, sub))
        honest.text("[\"EOSE\",\"$sub\"]")
        repeat(50) { attacker.text(relayMessage(fake, sub)) }
        var openings = 0
        while (waiting.isNotEmpty() && got.isEmpty() && openings < 60) { openings++; waiting.removeAt(0).run() }
        assertEquals(listOf("{\"real\":1}"), got)
        assertEquals("the real copy is opened second", 2, openings)
        // and the fakes after it are copies of an id that has opened: nothing more is opened for them
        while (waiting.isNotEmpty() && openings < 60) { openings++; waiting.removeAt(0).run() }
        assertEquals(2, openings)
        box.close()
    }

    /** Review of b4/pay, R2-2: an opening that throws releases its relay, whose next lines are read, and its id's copies. */
    @Test
    fun anOpeningThatThrowsReleasesItsRelay() {
        IdInbox.opening = { waiting.add(it) }
        var throwing = true
        IdInbox.unwrapping = { w, k -> if (throwing) throw IllegalStateException("boom") else NostrEvent.unwrap(w, k) }
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val box = everyRelayBox(q) { got.add(it) }
        val sub = box.asks[0].subscription
        val first = NostrEvent.giftWrapped("{\"first\":1}", CashuID.dropKey(nostr, 20_400, 1))
        val second = NostrEvent.giftWrapped("{\"second\":1}", CashuID.dropKey(nostr, 20_400, 2))
        val relay = relays.sockets[0].listener
        relay.text(relayMessage(first, sub))
        relay.text(relayMessage(second, sub))
        assertEquals("the second waits for the first", 1, waiting.size)
        waiting.removeAt(0).run()
        throwing = false
        assertEquals("the relay was released: its next wrap is being opened", 1, waiting.size)
        waiting.removeAt(0).run()
        assertEquals(listOf("{\"second\":1}"), got)
        // the first's id is free again: a copy of it from another relay opens
        relays.sockets[1].listener.text(relayMessage(first, sub))
        while (waiting.isNotEmpty()) waiting.removeAt(0).run()
        assertEquals(listOf("{\"second\":1}", "{\"first\":1}"), got)
        box.close()
    }

    @Test
    fun withoutAnOpeningThreadAWrapOpensBeforeTookReturns() {
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val box = inbox(q) { got.add(it) }
        box.took(relayMessage(NostrEvent.giftWrapped("{\"day\":2}", CashuID.dropKey(nostr, 20_400, 1)), box.asks[0].subscription))
        assertEquals(listOf("{\"day\":2}"), got)
        // a line naming no REQ of this inbox opens nothing
        box.took(relayMessage(NostrEvent.giftWrapped("{\"day\":3}", CashuID.dropKey(nostr, 20_400, 2)), "nosuchsub"))
        assertEquals(listOf("{\"day\":2}"), got)
        box.close()
    }

    @Test
    fun aStableFillersKeyIsTheKeyOfItsSecret() {
        val material = ByteArray(64) { it.toByte() }
        for (n in 0 until 48) {
            val secret = IdInbox.stablePad(material, n)
            val key = IdInbox.stablePadKey(material, n)
            if (secret == null) {
                assertNull(key)
            } else {
                assertArrayEquals("filler $n", NostrCrypto.publicKey(secret), key)
            }
        }
    }
}
