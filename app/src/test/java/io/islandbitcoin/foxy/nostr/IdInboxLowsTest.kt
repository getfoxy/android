package io.islandbitcoin.foxy.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Ecash ID's inbox against the red team's lows of 2026-11-22 and the B3 audit, as iOS build 3 answers them
 * (FoxyTests/LowsaNostrTests.swift at b377babd, case for case where Android has the piece; the till's are not, the till
 * being LATER on Android): a relay's page ceiling that hid a cut answer (M9.1, EID-S4), one relay taken for all (EID-S3),
 * fillers made fresh on every listen (EID-P3), and a flood of wraps (the per-second cap). The relays are [FakeRelays].
 */
@Suppress("UNCHECKED_CAST")
class IdInboxLowsTest {
    private val relays = FakeRelays()

    /** A wrap that parses and opens for nobody, made at `at`. */
    private fun fake(n: Int, at: Long): String =
        "{\"id\":\"${"%064x".format(n)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":$at," +
            "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"

    /** `count` wraps for REQ `sub` at `relay`, one a second back from `top` (all in `top` where `oneSecond`), then its EOSE. */
    private fun page(inbox: IdInbox, sub: String, relay: Int, top: Long, count: Int, oneSecond: Boolean = false, salt: Int = 0) {
        for (k in 0 until count) inbox.took("[\"EVENT\",\"$sub\",${fake(salt * 100_000 + k + 1, if (oneSecond) top else top - k)}]", relay)
        inbox.took("[\"EOSE\",\"$sub\"]", relay)
    }

    /** A real-shaped wrap (kind 1059, its own id) to `keyHex` at `at`: what a relay can make for nothing. */
    private fun shaped(keyHex: String, at: Long): String = NostrEvent.json(NostrEvent.withId(
        NostrEvent.Event("", "a".repeat(64), at, 1059, listOf(listOf("p", keyHex)), "x", "b".repeat(128))))

    /** An Ecash ID's inbox of two REQs at one relay, read back `pages` pages, opened on stand-ins. */
    private fun idInbox(pages: Int, since: Long, wanted: Int = 1, heard: (Int) -> Unit, answer: (Boolean) -> Unit): IdInbox {
        val asks = (0 until 2).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), since) }
        val inbox = IdInbox.make(asks, "test id inbox", pages, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.relaysWanted = wanted
        inbox.onAskEnded = heard
        inbox.open(answer)
        relays.sockets.last().listener.opened()
        return inbox
    }

    // MARK: M9.1, EID-S4: a cut REQ is not heard

    /** A REQ whose last page was full, with older wraps before it, was cut short by the relay's ceiling: its IDs are not heard. */
    @Test
    fun aReqCutAtTheCeilingIsNotHeard() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        var answer: Boolean? = null
        val inbox = idInbox(2, since, heard = { heard.add(it) }, answer = { answer = it })
        page(inbox, inbox.asks[0].subscription, 0, since + 9000, 500)
        page(inbox, inbox.asks[0].subscription, 0, since + 8000, 500, salt = 1)
        page(inbox, inbox.asks[1].subscription, 0, since + 9000, 3, salt = 2)
        assertEquals("a REQ the relay's ceiling cut short was heard", listOf(1), heard)
        assertEquals("the relay ended every REQ: the inbox listens", true, answer)
        assertTrue(inbox.cutShort)
        assertEquals(listOf(0), inbox.cutAsks)
        inbox.close()
    }

    /** A full page whose wraps all sit in one second is read past that second, and what else sat in it is not: cut. */
    @Test
    fun aFullPageInOneSecondIsACut() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        val inbox = idInbox(4, since, heard = { heard.add(it) }, answer = {})
        page(inbox, inbox.asks[0].subscription, 0, since + 5000, 500, oneSecond = true)
        assertTrue("still read past that second", relays.sockets[0].sent.last().contains("\"until\":${since + 4999},"))
        page(inbox, inbox.asks[0].subscription, 0, since + 4000, 7, salt = 1)
        page(inbox, inbox.asks[1].subscription, 0, since + 4000, 0)
        assertEquals("a REQ with a second it could not read was heard", listOf(1), heard)
        assertEquals("the look is told the second to ask again until", since + 5000, inbox.cutOldest[0])
        inbox.close()
    }

    /** A full page that reaches the REQ's `since` itself is a cut too: more may sit in that second. */
    @Test
    fun aFullPageAtSinceIsACut() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        val inbox = idInbox(4, since, heard = { heard.add(it) }, answer = {})
        page(inbox, inbox.asks[0].subscription, 0, since + 499, 500)
        page(inbox, inbox.asks[1].subscription, 0, since + 10, 0)
        assertEquals(listOf(1), heard)
        assertEquals(listOf(0), inbox.cutAsks)
        inbox.close()
    }

    /** One wrap too large to read and the ceiling less one of small ones: the page is still full, and the next is asked. */
    @Test
    fun aWrapTooLargeToReadStillFillsItsPage() {
        val since = 1_700_000_000L
        val inbox = IdInbox.single(NostrCrypto.newKey(), since, "test", pages = 3, onPayment = {}, connect = relays.connect,
            main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = inbox.asks[0].subscription
        val huge = "[\"EVENT\",\"$sub\",{\"content\":\"" + "x".repeat(NostrInbox.LARGEST_PAYMENT) + "\"}]"
        inbox.took(huge, 2)
        // one too large for somebody else's REQ counts for nobody's
        inbox.took("[\"EVENT\",\"0123456789abcdef\",{\"content\":\"" + "x".repeat(NostrInbox.LARGEST_PAYMENT) + "\"}]", 2)
        page(inbox, sub, 2, since + 5000, 499)
        val asked = relays.sockets[2].sent.drop(1)
        assertEquals("a page of the relay's limit, one too large to read, asked for no next page", 1, asked.size)
        assertTrue(asked.first(), asked.first().contains("\"until\":${since + 4502},"))
        assertEquals(sub, EventCap.eventSubscription(huge))
        assertNull(EventCap.eventSubscription("[\"EOSE\",\"$sub\"]"))
        inbox.close()
    }

    /** A page every wrap of which was too large to read says no second to read back from: it is a cut, at `since`. */
    @Test
    fun aPageOfWrapsTooLargeToReadIsACut() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        val inbox = idInbox(2, since, heard = { heard.add(it) }, answer = {})
        val sub = inbox.asks[0].subscription
        val huge = "[\"EVENT\",\"$sub\",{\"content\":\"" + "x".repeat(NostrInbox.LARGEST_PAYMENT) + "\"}]"
        repeat(500) { inbox.took(huge, 0) }
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        page(inbox, inbox.asks[1].subscription, 0, since + 10, 0)
        assertEquals(listOf(1), heard)
        assertEquals(since, inbox.cutOldest[0])
        inbox.close()
    }

    // MARK: B3 audit: a flood of wraps

    /** A relay streaming wraps faster than the cap gets the excess dropped, and the next second a fresh allowance. */
    @Test
    fun aFloodOfWrapsIsHandledOnlyToTheCapEachSecond() {
        val since = 1_700_000_000L
        val inbox = idInbox(1, since, heard = {}, answer = {})
        inbox.eventCap.most = 50
        var clock = 1_800_000_000.2
        inbox.eventCap.secondsNow = { clock }
        val sub = inbox.asks[0].subscription
        for (k in 0 until 200) inbox.took("[\"EVENT\",\"$sub\",${fake(k + 1, since + 10)}]", 0)
        assertEquals("only the cap was handled in the second", 50, inbox.eventsBy[0])
        // whitespace before the first element does not get past the cap
        for (k in 0 until 20) inbox.took("[ \n\"EVENT\", \"$sub\",${fake(500 + k, since + 10)}]", 0)
        assertEquals(50, inbox.eventsBy[0])
        clock += 1
        for (k in 0 until 30) inbox.took("[\"EVENT\",\"$sub\",${fake(1_000 + k, since + 10)}]", 0)
        assertEquals("the next second starts afresh", 80, inbox.eventsBy[0])
        inbox.took("[\"EOSE\",\"$sub\"]", 0) // other lines are never dropped
        assertTrue(EventCap.isEventLine(" \t[ \r\n\"EVENT\",\"x\"]"))
        assertFalse(EventCap.isEventLine("[\"EOSE\",\"x\"]"))
        assertFalse(EventCap.isEventLine("x[\"EVENT\"]"))
        inbox.close()
    }

    /**
     * The allowance is each relay's own, and a REQ a relay's lines were dropped from is never heard: with two relays wanted
     * and one flooding, the honest relay's wraps are all read and the cut REQ is asked again (cut from `since`).
     */
    @Test
    fun aDroppedLineCutsItsReqAndTheHonestRelayIsStillRead() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        val inbox = idInbox(2, since, wanted = 2, heard = { heard.add(it) }, answer = {})
        inbox.eventCap.most = 20
        inbox.eventCap.secondsNow = { 1_800_000_000.5 }
        val sub0 = inbox.asks[0].subscription
        val sub1 = inbox.asks[1].subscription
        for (k in 0 until 60) inbox.took("[\"EVENT\",\"$sub0\",${fake(k + 1, since + 100 - k)}]", 0)
        for (k in 0 until 15) inbox.took("[\"EVENT\",\"$sub0\",${fake(10_000 + k, since + 100 - k)}]", 1)
        assertEquals(20, inbox.eventsBy[0])
        assertEquals("the honest relay is not starved by the flooding one", 15, inbox.eventsBy[1])
        for (relay in 0..1) for (sub in listOf(sub0, sub1)) inbox.took("[\"EOSE\",\"$sub\"]", relay)
        assertFalse("a REQ a relay's lines were dropped from is not heard", 0 in heard)
        assertEquals("it is asked again from its start", since, inbox.cutOldest[0])
        inbox.close()
    }

    /**
     * RT-X2: an EVENT whose name is written escaped is not counted by the cap, which reads the raw text, and the parse then
     * read it as an EVENT: a relay could send past the cap. Now it is dropped, never opened or counted for its page, and
     * every REQ at that relay is taken as not read whole.
     */
    @Test
    fun anEscapedEventIsDroppedAndCutsEveryReqAtItsRelay() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        val inbox = idInbox(2, since, heard = { heard.add(it) }, answer = {})
        inbox.eventCap.most = 5
        inbox.eventCap.secondsNow = { 1_800_000_000.5 }
        val sub0 = inbox.asks[0].subscription
        val sub1 = inbox.asks[1].subscription
        for (k in 0 until 30) inbox.took("[\"\\u0045VENT\",\"$sub0\",${fake(k + 1, since + 100 - k)}]", 0)
        assertNull("none handled as an event", inbox.eventsBy[0])
        for (sub in listOf(sub0, sub1)) inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertTrue("neither REQ heard at that relay", heard.isEmpty())
        inbox.close()
        // and one too large to parse, not a plain ["EVENT", cuts them too
        val heard2 = mutableListOf<Int>()
        val big = idInbox(2, since, heard = { heard2.add(it) }, answer = {})
        val huge = "[\"\\u0045VENT\",\"${big.asks[0].subscription}\",\"" + "x".repeat(NostrInbox.LARGEST_PAYMENT) + "\"]"
        big.took(huge, 0)
        for (a in big.asks) big.took("[\"EOSE\",\"${a.subscription}\"]", 0)
        assertTrue(heard2.isEmpty())
        big.close()
    }

    /** An every-relay inbox's dropped REQ is told (`cutAsks`) for the ANY WALLET asks, and a drop's mark is its own set. */
    @Test
    fun anEveryRelayInboxTellsADroppedReqAndKeepsItsOwnMark() {
        val since = 1_700_000_000L
        val asks = (0 until 2).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), since) }
        val inbox = IdInbox.make(asks, "test any inbox", pages = 2, everyRelay = true, onPayment = {}, connect = relays.connect,
            main = relays.main, after = relays.after)!!
        val ended = mutableListOf<List<Int>>()
        inbox.onEnded = { ended.add(inbox.cutAsks) }
        inbox.open {}
        relays.sockets.forEach { it.listener.opened() }
        inbox.eventCap.most = 20
        inbox.eventCap.secondsNow = { 1_800_000_000.5 }
        val sub0 = inbox.asks[0].subscription
        val sub1 = inbox.asks[1].subscription
        for (k in 0 until 30) inbox.took("[\"EVENT\",\"$sub0\",${fake(k + 1, since + 100 - k)}]", 0)
        for (relay in NostrInbox.RELAYS.indices) for (sub in listOf(sub0, sub1)) inbox.took("[\"EOSE\",\"$sub\"]", relay)
        assertEquals("the REQ a relay's lines were dropped from is told as cut", listOf(0), inbox.cutAsks)
        assertEquals("a drop asks the REQ again from its start", since, inbox.cutOldest[0])
        assertEquals(listOf(listOf(0)), ended)
        inbox.close()
    }

    // MARK: EID-S3: two relays, each to the end

    /** With two relays wanted, a REQ is heard once both have ended it whole: the first relay's ends are not enough. */
    @Test
    fun withTwoRelaysWantedAReqIsHeardOnlyAtTheSecond() {
        val since = 1_700_000_000L
        val heard = mutableListOf<Int>()
        var answer: Boolean? = null
        val inbox = idInbox(2, since, wanted = 2, heard = { heard.add(it) }, answer = { answer = it })
        for (ask in inbox.asks) inbox.took("[\"EOSE\",\"${ask.subscription}\"]", 0)
        assertEquals("heard at one relay of the two wanted", emptyList<Int>(), heard)
        assertNull(answer)
        assertEquals("the second relay is asked", 2, relays.sockets.size)
        for (ask in inbox.asks) inbox.took("[\"EOSE\",\"${ask.subscription}\"]", 1)
        assertEquals(listOf(0, 1), heard.sorted())
        assertEquals(true, answer)
        assertEquals(2, inbox.relaysEnded)
        inbox.close()
    }

    // MARK: EID-P3: the same fillers all day, from a secret

    private fun keys(wanted: List<IdInbox.Wanted>, salt: ByteArray?, stable: Boolean = true, everyRelay: Boolean = false): List<List<String>> {
        val inbox = IdInbox.make(wanted, "test", stablePads = stable, padSalt = salt, everyRelay = everyRelay, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val out = inbox.asks.map { a -> a.pubkeys.map { NostrEvent.hex(it) } }
        inbox.close()
        return out
    }

    /**
     * With a salt, a listen asked twice is the same REQs, fillers and all, a REQ with no real key among them; with another
     * salt (another seed) they are others; and two REQs with no real key are not one another.
     */
    @Test
    fun saltedStableFillersAreTheSameEachListenAndNobodyElses() {
        val real = List(3) { NostrCrypto.newKey() }
        val wanted = listOf(IdInbox.Wanted(real, 100), IdInbox.Wanted(emptyList(), 200), IdInbox.Wanted(emptyList(), 300))
        val salt = ByteArray(32) { 7 }
        val one = keys(wanted, salt)
        val two = keys(wanted, salt)
        assertEquals("the same listen asked again was another REQ: laid side by side, only the real keys are in both", one, two)
        assertTrue(one.all { it.size == IdInbox.ASK_KEYS })
        assertNotEquals("two REQs with no real key were the same REQ", one[1], one[2])
        val other = keys(wanted, ByteArray(32) { 8 })
        assertTrue("another salt, the same fillers", other[1].toSet().intersect(one[1].toSet()).isEmpty())
        assertEquals("only the real keys in both", 3, other[0].toSet().intersect(one[0].toSet()).size)
        // without a salt, a REQ with no real key is made fresh: from nothing secret, its fillers would be everybody's
        val bare1 = keys(wanted, null)
        val bare2 = keys(wanted, null)
        assertEquals("REQs with real keys and no salt are worked out from their secrets", bare1[0], bare2[0])
        assertTrue("fillers worked out from nothing secret", bare1[1].toSet().intersect(bare2[1].toSet()).isEmpty())
        // and without stable fillers, as before: fresh and shuffled
        assertNotEquals(keys(wanted, salt, stable = false)[0].toSet(), keys(wanted, salt, stable = false)[0].toSet())
    }

    /** A salted REQ's fillers are worked out with its own day (its `since`), not the day it is asked on. */
    @Test
    fun aSaltedReqsFillersFollowItsOwnDay() {
        val real = List(3) { NostrCrypto.newKey() }
        val salt = ByteArray(32) { 7 }
        val dayD = 20_000L * 86_400
        fun at(wanted: List<IdInbox.Wanted>, index: Int) = keys(wanted, salt)[index].toSet()
        val other = List(2) { NostrCrypto.newKey() }
        // day D's REQ asked on day D, and again on day D + 1 beside that day's own REQ: the same keys
        val onD = at(listOf(IdInbox.Wanted(real, dayD)), 0)
        val onNext = at(listOf(IdInbox.Wanted(other, dayD + 86_400), IdInbox.Wanted(real, dayD)), 1)
        assertEquals("the same REQ asked the next day took other fillers", onD, onNext)
        // another second of the same day: the same; another day: other fillers
        assertEquals(onD, at(listOf(IdInbox.Wanted(real, dayD + 3_600)), 0))
        val nextDay = at(listOf(IdInbox.Wanted(real, dayD + 86_400)), 0)
        assertEquals("only the real keys in both", 3, nextDay.intersect(onD).size)
    }

    /** With no salt, stable fillers are worked out from the REQ's own secrets in their keys' order, as iOS's till's are. */
    @Test
    fun stableFillersWithNoSaltAreTheReqsOwn() {
        val real = List(2) { NostrCrypto.newKey() }
        val got = keys(listOf(IdInbox.Wanted(real, 1)), null, everyRelay = true)[0].toSet()
        val pubs = real.map { NostrCrypto.publicKey(it) }
        val material = java.io.ByteArrayOutputStream()
        for (i in pubs.indices.sortedBy { NostrEvent.hex(pubs[it]) }) material.write(real[i])
        val expected = pubs.toMutableList()
        var n = 0
        while (expected.size < IdInbox.ASK_KEYS) {
            IdInbox.stablePad(material.toByteArray(), n)?.let { expected.add(NostrCrypto.publicKey(it)) }
            n++
        }
        assertEquals(expected.map { NostrEvent.hex(it) }.toSet(), got)
    }

    // MARK: iOS 9274f963: a close answers an open still waiting

    @Test
    fun aCloseAnswersAnOpenStillWaitingNoOnce() {
        val since = 1_700_000_000L
        val answers = mutableListOf<Boolean>()
        val one = idInbox(2, since, heard = {}, answer = { answers.add(it) })
        one.close()
        one.took("[\"EOSE\",\"${one.asks[0].subscription}\"]", 0)
        assertEquals("closed first: answered no, once", listOf(false), answers)
        // an every-relay inbox's open too
        val any = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since)), "test any", everyRelay = true, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val anyAnswers = mutableListOf<Boolean>()
        any.open { anyAnswers.add(it) }
        any.close()
        assertEquals(listOf(false), anyAnswers)
        // one already answered hears nothing more
        val done = mutableListOf<Boolean>()
        val opened = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since)), "test any", everyRelay = true, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        opened.open { done.add(it) }
        relays.sockets.last().listener.opened()
        opened.close()
        assertEquals(listOf(true), done)
    }

    // MARK: RT-AND5: a relay cannot hold the listen open

    /**
     * A relay that sends something every 29 s and never ends its REQs: an EVENT that is no wrap gives it no more time, and
     * real wraps give it time only up to [IdInbox.RELAY_OVERALL_MS] from its first REQ, then the next relay is asked.
     */
    @Test
    fun aRelayStreamingEvery29sIsLetGoAtTheOverallDeadline() {
        var clock = 0L
        val asks = (0 until 2).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000L) }
        val inbox = IdInbox.make(asks, "test id inbox", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        var answer: Boolean? = null
        inbox.open { answer = it }
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        // nothing that is a wrap: no deadline more
        val armed = relays.timers.size
        clock += 29_000
        inbox.took("[\"EVENT\",\"$sub\"]", 0)
        inbox.took("[\"EVENT\",\"$sub\",{}]", 0)
        assertEquals("an EVENT of nothing gives no more time", armed, relays.timers.size)
        // real wraps, every 29 s: each deadline no later than 120 s after the first REQ
        repeat(3) {
            clock += 29_000
            val wrap = NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey())))
            inbox.took("[\"EVENT\",\"$sub\",$wrap]", 0)
        }
        assertEquals("116 s in: 4 s left", IdInbox.RELAY_OVERALL_MS - clock, relays.timers.last().first)
        relays.timers.last().second()
        assertTrue("let go", relays.sockets[0].closed)
        assertEquals("and the next relay asked", 2, relays.sockets.size)
        assertNull(answer)
        inbox.close()
    }

    /**
     * The overall clock starts once the relay's socket is up (L1, REVIEW-rt2): the connect and the handshake through Tor
     * are not counted, as on iOS (NostrInbox.swift:570). A minute spent connecting leaves the relay its whole 120 s.
     */
    @Test
    fun theConnectTakesNothingFromTheOverallClock() {
        var clock = 0L
        val asks = (0 until 2).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000L) }
        val inbox = IdInbox.make(asks, "test id inbox", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        inbox.open {}
        clock += 60_000 // the circuit and the handshake
        relays.sockets[0].listener.opened()
        assertEquals("the first deadline is whole", IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
        val sub = inbox.asks[0].subscription
        repeat(3) {
            clock += 29_000
            val wrap = NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey())))
            inbox.took("[\"EVENT\",\"$sub\",$wrap]", 0)
        }
        assertEquals("87 s after the socket came up: still a whole deadline", IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
        clock += 29_000
        val wrap = NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey())))
        inbox.took("[\"EVENT\",\"$sub\",$wrap]", 0)
        assertEquals("116 s after it came up: 4 s left", 4_000L, relays.timers.last().first)
        inbox.close()
    }

    /**
     * An honest relay paging through a large catch-up ends a page every 29 s, past 120 s in all: each page it ends starts
     * the overall clock again, so it is not let go (L1, REVIEW-rt2). One that streams and ends nothing is still let go
     * 120 s after its last end.
     */
    @Test
    fun aRelayEndingAPageEvery29sIsNotCutAtTheOverallDeadline() {
        var clock = 0L
        val since = 1_700_000_000L
        var answer: Boolean? = null
        val secret = NostrCrypto.newKey()
        val key = NostrEvent.hex(NostrCrypto.publicKey(secret))
        val asks = listOf(IdInbox.Wanted(listOf(secret), since), IdInbox.Wanted(listOf(NostrCrypto.newKey()), since))
        val inbox = IdInbox.make(asks, "test id inbox", 8, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        inbox.eventCap.secondsNow = { clock / 1000.0 }
        inbox.open { answer = it }
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        // each page of wraps to the REQ's own key, none read before (review r2: only such a page starts the clock again)
        for (n in 0 until 6) {
            clock += 29_000
            for (k in 0 until IdInbox.LIMIT) inbox.took("[\"EVENT\",\"$sub\",${shaped(key, since + 100_000 - n * 1_000L - k)}]", 0)
            inbox.took("[\"EOSE\",\"$sub\"]", 0)
            assertEquals("page ${n + 1}, ${(n + 1) * 29} s in: a whole deadline", IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
        }
        assertFalse("never let go", relays.sockets[0].closed)
        assertEquals(1, relays.sockets.size)
        // a short page of new wraps ends the REQ: progress too
        clock += 29_000
        inbox.took("[\"EVENT\",\"$sub\",${shaped(key, since + 10)}]", 0)
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertEquals(IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
        // the same end again, every 29 s, is no progress: at most 120 s from the last real end
        repeat(4) {
            clock += 29_000
            inbox.took("[\"EOSE\",\"$sub\"]", 0)
        }
        assertEquals("116 s after its last end: 4 s left", 4_000L, relays.timers.last().first)
        relays.timers.last().second()
        assertTrue("let go", relays.sockets[0].closed)
        assertNull(answer)
        inbox.close()
    }

    // MARK: the flood regression of the 120 s clock (iOS review)

    /** A real-shaped wrap of about `size` characters to `key` (kind 1059, its own id), at exactly `at`, as a relay line for `sub`. */
    private fun bigWrap(sub: String, key: ByteArray, at: Long, size: Int = 30_000): String {
        val wrap = NostrEvent.giftWrapped("{\"pad\":\"" + "x".repeat(size) + "\"}", key)
        return "[\"EVENT\",\"$sub\"," + NostrEvent.json(NostrEvent.withId(wrap.copy(createdAt = at))) + "]"
    }

    /**
     * A stranger posts many large real wraps to an ID's day key, newer than an old payment, and the relays page them
     * slowly (iOS 1d2fc802): a relay let go at the overall clock with the flood part read resumes there at the next listen,
     * `until` the oldest second it sent, so the old payment is fetched within a few listens. The next relay gets no
     * `until` (a hostile relay's old-dated wrap must not make honest relays skip what is newer), a resumed REQ is never
     * taken as heard whole, and the resume point goes once that relay ends the REQ.
     */
    @Test
    fun aFloodOfLargeWrapsOnSlowRelaysStillLetsAnOldPaymentThrough() {
        var clock = 0L
        val since = 1_700_000_000L
        val secret = NostrCrypto.newKey()
        val key = NostrCrypto.publicKey(secret)
        val salt = NostrCrypto.newKey()
        val other = NostrCrypto.newKey()
        val got = mutableListOf<String>()
        // the same REQs each listen, fillers and all (an Ecash ID's are worked out from its seed)
        fun listen(): IdInbox {
            val asks = listOf(IdInbox.Wanted(listOf(secret), since), IdInbox.Wanted(listOf(other), since))
            return IdInbox.make(asks, "test id inbox", 8, stablePads = true, padSalt = salt, onPayment = { got.add(it) },
                connect = relays.connect, main = relays.main, after = relays.after)!!.also { it.now = { clock } }
        }
        val first = listen()
        first.open {}
        relays.sockets[0].listener.opened()
        val slow = relays.sockets[0].url
        val sub = first.asks[0].subscription
        // the flood, newest first, one large wrap every 29 s
        val top = since + 100_000
        for (k in 0 until 4) {
            clock += 29_000
            first.took(bigWrap(sub, key, top - k * 10L), 0)
        }
        val left = relays.timers.last().first
        assertTrue("the bytes read gave a little more than the 4 s left ($left)", left in 4_001L until IdInbox.RELAY_DEADLINE_MS)
        relays.timers.last().second()
        assertTrue("let go at the overall clock", relays.sockets[0].closed)
        relays.sockets[1].listener.opened()
        assertFalse("the next relay is asked whole: ${relays.sockets[1].sent[0]}", relays.sockets[1].sent.any { it.contains("until") })
        first.close()

        // the next listen, at the slow relay again (the others refuse the socket): it resumes below the flood
        val second = listen()
        var answer: Boolean? = null
        val before = relays.sockets.size
        second.open { answer = it }
        while (relays.sockets.last().url != slow) relays.sockets.last().listener.ended("refused")
        // the relay's place in this listen's order
        val at = relays.sockets.size - 1 - before
        relays.sockets.last().listener.opened()
        val sent = relays.sockets.last().sent
        assertTrue(sent[0], sent[0].contains("\"since\":$since,\"until\":${top - 30},"))
        assertFalse("a REQ nothing was read of is asked whole", sent[1].contains("until"))
        val sub2 = second.asks[0].subscription
        second.took("[\"EVENT\",\"$sub2\"," + NostrEvent.json(NostrEvent.giftWrapped("{\"old\":1}", key, since + 50)) + "]", at)
        for (i in second.asks.indices) second.took("[\"EOSE\",\"${second.asks[i].subscription}\"]", at)
        assertEquals("the old payment arrived", listOf("{\"old\":1}"), got)
        assertEquals(true, answer)
        assertEquals("a resumed REQ is asked again, not taken as heard", listOf(0), second.cutAsks)
        second.close()

        // that relay ended the REQ: the listen after asks it whole again
        val third = listen()
        third.open {}
        while (relays.sockets.last().url != slow) relays.sockets.last().listener.ended("refused")
        relays.sockets.last().listener.opened()
        assertFalse(relays.sockets.last().sent.any { it.contains("until") })
        third.close()
    }

    /** The overall clock grows with the bytes of real wraps for the REQ (60 s per 2 MB); wraps naming no key of it give nothing. */
    @Test
    fun realWrapBytesGrowTheOverallClockAndJunkDoesNot() {
        var clock = 0L
        val since = 1_700_000_000L
        val secret = NostrCrypto.newKey()
        val key = NostrCrypto.publicKey(secret)
        val asks = listOf(IdInbox.Wanted(listOf(secret), since), IdInbox.Wanted(listOf(NostrCrypto.newKey()), since))
        val inbox = IdInbox.make(asks, "test id inbox", 8, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        inbox.open {}
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        clock += 116_000
        // 2.5 MB of real-shaped wraps naming a key the REQ did not ask for: no time
        val stranger = NostrCrypto.publicKey(NostrCrypto.newKey())
        repeat(60) { inbox.took(bigWrap(sub, stranger, since + 10_000 - it), 0) }
        assertEquals("junk gives no time", 4_000L, relays.timers.last().first)
        // 2.5 MB of real wraps to the REQ's own key: about 75 s more, so a whole deadline
        repeat(60) { inbox.took(bigWrap(sub, key, since + 9_000 - it), 0) }
        assertEquals(IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
        inbox.close()
    }

    /** iOS round 4: a relay whose page reaches the limit and one more without ending it is let go, and the REQ not read whole. */
    @Test
    fun aRelayOverfillingAPageIsLetGo() {
        val since = 1_700_000_000L
        val asks = (0 until 2).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), since) }
        val inbox = IdInbox.make(asks, "test id inbox", 8, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        // a whole page and its end, then the next page: each counted from nothing
        page(inbox, sub, 0, since + 50_000, IdInbox.LIMIT, salt = 1)
        for (k in 0 until IdInbox.LIMIT) inbox.took("[\"EVENT\",\"$sub\",${fake(200_000 + k, since + 40_000 - k)}]", 0)
        assertFalse("the limit is still a page", relays.sockets[0].closed)
        inbox.took("[\"EVENT\",\"$sub\",${fake(300_000, since + 30_000)}]", 0)
        assertTrue("one more without an end: let go", relays.sockets[0].closed)
        assertEquals("and the next relay asked", 2, relays.sockets.size)
        inbox.close()
    }

    /** iOS round 4: however many bytes of real wraps a page brings, it has at most ten minutes. */
    @Test
    fun aPageHasTenMinutesWhateverItsBytes() {
        var clock = 0L
        val since = 1_700_000_000L
        val secret = NostrCrypto.newKey()
        val key = NostrCrypto.publicKey(secret)
        val asks = listOf(IdInbox.Wanted(listOf(secret), since), IdInbox.Wanted(listOf(NostrCrypto.newKey()), since))
        val inbox = IdInbox.make(asks, "test id inbox", 8, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        inbox.open {}
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        clock = IdInbox.PAGE_CEILING_MS - 10_000
        // about 18 MB of real wraps, worth some nine minutes of grace on their own: still no more than the ceiling
        repeat(450) { inbox.took(bigWrap(sub, key, since + 90_000 - it), 0) }
        assertEquals(10_000L, relays.timers.last().first)
        inbox.close()
    }

    /** iOS round 4: a REQ dropped at a relay (a line over the cap, an overfilled page) is not resumed there: asked whole again. */
    @Test
    fun aDroppedReqIsNotResumed() {
        var clock = 0L
        val since = 1_700_000_000L
        val secret = NostrCrypto.newKey()
        val key = NostrCrypto.publicKey(secret)
        val salt = NostrCrypto.newKey()
        val other = NostrCrypto.newKey()
        fun listen() = IdInbox.make(listOf(IdInbox.Wanted(listOf(secret), since), IdInbox.Wanted(listOf(other), since)), "test id inbox", 8,
            stablePads = true, padSalt = salt, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
            .also { it.now = { clock } }
        val held = IdInbox.resumesHeld
        val first = listen()
        first.open {}
        relays.sockets[0].listener.opened()
        val slow = relays.sockets[0].url
        val sub = first.asks[0].subscription
        first.eventCap.most = 3
        first.eventCap.secondsNow = { 1_800_000_000.0 }
        for (k in 0 until 4) first.took(bigWrap(sub, key, since + 90_000 - k), 0)
        // the fourth was over the second's cap: the REQ is dropped here; then the relay is let go at the clock
        clock += 200_000
        relays.timers.last().second()
        assertTrue(relays.sockets[0].closed)
        assertEquals("no resume point saved", held, IdInbox.resumesHeld)
        first.close()
        val second = listen()
        second.open {}
        while (relays.sockets.last().url != slow) relays.sockets.last().listener.ended("refused")
        relays.sockets.last().listener.opened()
        assertFalse("asked whole again", relays.sockets.last().sent.any { it.contains("until") })
        second.close()
    }

    /**
     * Review r2, MEDIUM 1: a card box's inbox has fresh fillers every listen (no stable pads), and still resumes: the resume
     * point is keyed on its real keys alone. A flood on that relay, then the next listen there sends `until` and fetches the
     * old payment.
     */
    @Test
    fun aCardBoxWithFreshFillersResumesAfterAFlood() {
        var clock = 0L
        val since = 1_700_000_000L
        val secret = NostrCrypto.newKey()
        val key = NostrCrypto.publicKey(secret)
        val got = mutableListOf<String>()
        fun listen() = IdInbox.make(listOf(IdInbox.Wanted(listOf(secret), since)), "card box", 2, onPayment = { got.add(it) },
            connect = relays.connect, main = relays.main, after = relays.after)!!.also { it.now = { clock } }
        val first = listen()
        first.open {}
        relays.sockets[0].listener.opened()
        val slow = relays.sockets[0].url
        val sub = first.asks[0].subscription
        val top = since + 100_000
        for (k in 0 until 4) {
            clock += 29_000
            first.took(bigWrap(sub, key, top - k * 10L), 0)
        }
        relays.timers.last().second()
        assertTrue("let go mid-flood", relays.sockets[0].closed)
        first.close()
        val second = listen()
        val before = relays.sockets.size
        var answer: Boolean? = null
        second.open { answer = it }
        assertNotEquals("fresh fillers: another REQ on the wire", first.asks[0].pubkeys.map { NostrEvent.hex(it) }.toSet(),
            second.asks[0].pubkeys.map { NostrEvent.hex(it) }.toSet())
        while (relays.sockets.last().url != slow) relays.sockets.last().listener.ended("refused")
        val at = relays.sockets.size - 1 - before
        relays.sockets.last().listener.opened()
        val req = relays.sockets.last().sent[0]
        assertTrue(req, req.contains("\"since\":$since,\"until\":${top - 30},"))
        val sub2 = second.asks[0].subscription
        second.took("[\"EVENT\",\"$sub2\"," + NostrEvent.json(NostrEvent.giftWrapped("{\"old\":1}", key, since + 50)) + "]", at)
        second.took("[\"EOSE\",\"$sub2\"]", at)
        assertEquals("the old payment arrived", listOf("{\"old\":1}"), got)
        assertEquals(true, answer)
        second.close()
    }

    /**
     * Review r2, LOW 1, the reviewer's case: 2 REQs of 8 pages, each page 4 small real-shaped wraps 29 s apart and then 496
     * junk events and its end. Before, the relay held the listen 31 minutes; now it is let go by the 10 minute ceiling. And
     * pages of junk alone never start the clock again: let go at 120 s.
     */
    @Test
    fun junkPagesCannotHoldAListen() {
        for (junkOnly in listOf(false, true)) {
            relays.sockets.clear()
            relays.timers.clear()
            var clock = 0L
            val since = 1_700_000_000L
            val secrets = (0 until 2).map { NostrCrypto.newKey() }
            val inbox = IdInbox.make(secrets.map { IdInbox.Wanted(listOf(it), since) }, "test id inbox", 8, onPayment = {},
                connect = relays.connect, main = relays.main, after = relays.after)!!
            inbox.now = { clock }
            inbox.eventCap.secondsNow = { clock / 1000.0 }
            inbox.open {}
            var seen = relays.timers.size
            var armedAt = 0L
            fun did(action: () -> Unit) {
                action()
                if (relays.timers.size != seen) {
                    seen = relays.timers.size
                    armedAt = clock
                }
            }
            did { relays.sockets[0].listener.opened() }
            // the clock moves on `ms`, firing the live deadline where it falls due first; true once the relay is let go
            fun advance(ms: Long): Boolean {
                val due = armedAt + relays.timers.last().first
                if (due <= clock + ms) {
                    clock = due
                    relays.timers.last().second()
                    return relays.sockets[0].closed
                }
                clock += ms
                return false
            }
            var n = 0
            var letGo = false
            run {
                for (req in 0 until 2) {
                    val sub = inbox.asks[req].subscription
                    val key = NostrEvent.hex(NostrCrypto.publicKey(secrets[req]))
                    for (page in 0 until 8) {
                        val real = if (junkOnly) 0 else 4
                        repeat(real) {
                            if (advance(29_000)) { letGo = true; return@run }
                            did { inbox.took("[\"EVENT\",\"$sub\",${shaped(key, since + 900_000 - n++)}]", 0) }
                        }
                        if (junkOnly && advance(29_000)) { letGo = true; return@run }
                        did { for (k in 0 until IdInbox.LIMIT - real) inbox.took("[\"EVENT\",\"$sub\",${fake(1_000_000 + n++, since + 900_000 - n)}]", 0) }
                        did { inbox.took("[\"EOSE\",\"$sub\"]", 0) }
                    }
                }
            }
            if (!letGo) letGo = advance(IdInbox.RELAY_LISTEN_CEILING_MS)
            assertTrue("let go ($junkOnly)", letGo)
            if (junkOnly) {
                assertTrue("junk pages give no time: let go at $clock ms", clock <= IdInbox.RELAY_OVERALL_MS)
            } else {
                assertTrue("let go at $clock ms, by the ceiling", clock <= IdInbox.RELAY_LISTEN_CEILING_MS)
                assertTrue("after pages that held new wraps ($clock ms)", clock > IdInbox.RELAY_OVERALL_MS)
            }
            inbox.close()
        }
    }

    /**
     * Review r3, R3-1: most REQs end empty. Each REQ's first end starts the relay's clock again, so 40 empty REQs ending 5 s
     * apart (200 s in all) are all heard and the relay is never let go; an end again for a REQ already ended still is no
     * progress.
     */
    @Test
    fun manyEmptyReqsEndingSlowlyAreAllHeard() {
        var clock = 0L
        val since = 1_700_000_000L
        val wanted = (0 until 40).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), since) }
        val inbox = IdInbox.make(wanted, "test id inbox", 8, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.now = { clock }
        val heard = mutableListOf<Int>()
        inbox.onAskEnded = { heard.add(it) }
        var answer: Boolean? = null
        inbox.open { answer = it }
        relays.sockets[0].listener.opened()
        for (i in inbox.asks.indices) {
            clock += 5_000
            inbox.took("[\"EOSE\",\"${inbox.asks[i].subscription}\"]", 0)
            if (i < inbox.asks.size - 1) {
                assertEquals("REQ ${i + 1} ended at ${clock / 1000} s: a whole deadline", IdInbox.RELAY_DEADLINE_MS, relays.timers.last().first)
            }
        }
        assertFalse("never let go", relays.sockets[0].closed)
        assertEquals("every REQ heard", inbox.asks.indices.toList(), heard.sorted())
        assertEquals(true, answer)
        inbox.close()
    }
}
