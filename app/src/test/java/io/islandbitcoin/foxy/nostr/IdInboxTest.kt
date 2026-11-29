package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Ecash ID's inboxes ([IdInbox]): the drop boxes asked in REQs of 48 keys at
 * one relay picked at random, several IDs sixteen REQs at a time, the ANY WALLET
 * keys at every relay, and a recovery key's copies paged back to `since`. The
 * ID parts of FoxyTests/NostrInboxTests.swift, case for case, with the relays
 * played by [FakeRelays].
 */
@Suppress("UNCHECKED_CAST")
class IdInboxTest {
    private val relays = FakeRelays()

    /** The keys of one ID for `oldest`..`today`, as the bridge hands them: the eleven REQs of the window. */
    private fun dayInbox(q: ByteArray, oldest: Int, today: Int, got: (String) -> Unit = {}): IdInbox {
        val wanted = CashuID.listenAsks(listOf(CashuID.ListenID(0, oldest)), today).map { ask ->
            IdInbox.Wanted(CashuID.dropSecrets(q, ask.pairs.map { it.day.toLong() }), ask.since)
        }
        return IdInbox.make(wanted, "test id inbox", pages = 8, onPayment = got, connect = relays.connect, main = relays.main, after = relays.after)!!
    }

    /** The `#p` keys, the subscription, the since and the rest of a REQ's filter. */
    private data class Req(val sub: String, val keys: List<String>, val since: Long, val shape: String)

    private fun parts(req: String): Req {
        val parsed = Json.parse(req) as List<Any?>
        val filter = (parsed[2] as Map<String, Any?>).toMutableMap()
        val keys = filter.remove("#p") as List<String>
        val since = (filter.remove("since") as Double).toLong()
        return Req(parsed[1] as String, keys, since, parsed[0].toString() + "|" + filter.toSortedMap().toString())
    }

    private fun eose(inbox: IdInbox, ask: Int, relay: Int) = inbox.took("[\"EOSE\",\"${inbox.asks[ask].subscription}\"]", relay)

    private fun relayMessage(event: NostrEvent.Event, sub: String) = "[\"EVENT\",\"$sub\"," + NostrEvent.json(event) + "]"

    @Test
    fun twoDaysOfTheIdsReqsShareNoKey() {
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val day = 20_400
        val reqs = mutableListOf<List<String>>()
        for (d in listOf(day, day + 1)) {
            relays.sockets.clear()
            val inbox = dayInbox(q, d, d)
            var answer: Boolean? = null
            inbox.open { answer = it }
            assertEquals("one relay a listen", 1, relays.sockets.size)
            relays.sockets[0].listener.opened()
            for (i in inbox.asks.indices) eose(inbox, i, 0)
            assertEquals(true, answer)
            reqs.add(relays.sockets[0].sent.toList())
            inbox.close()
        }
        assertEquals(11, reqs[0].size)
        assertEquals(11, reqs[1].size)
        val one = reqs[0].map { parts(it) }
        val two = reqs[1].map { parts(it) }
        assertTrue("one shape, 48 keys", (one + two).all { it.keys.size == IdInbox.ASK_KEYS && it.shape == one[0].shape })
        assertEquals("the same window, a day on", one.map { it.since + 86_400 }, two.map { it.since })
        val k1 = one.flatMap { it.keys }.toSet()
        val k2 = two.flatMap { it.keys }.toSet()
        assertTrue("no key asked on both days", k1.none { it in k2 })
        assertFalse("never the delivery key itself", NostrEvent.hex(nostr) in k1 + k2)
        for ((d, asked) in listOf(day to k1, day + 1 to k2)) {
            val real = (0 until CashuID.DROP_SLOTS).map { NostrEvent.hex(CashuID.dropKey(nostr, d.toLong(), it)) }
            assertTrue("the day's sixteen are asked", asked.containsAll(real))
        }
        // a phone away thirty-three days: the same eleven REQs of the same size, every key real, none sharing a key
        relays.sockets.clear()
        val away = dayInbox(q, day - 32, day)
        away.open {}
        relays.sockets[0].listener.opened()
        val all = relays.sockets[0].sent.map { parts(it) }
        assertEquals(11, all.size)
        assertEquals(one.map { it.since }, all.map { it.since })
        assertEquals(11 * IdInbox.ASK_KEYS, all.flatMap { it.keys }.toSet().size)
        away.close()
    }

    /** Answered only once the relay listening has ended every REQ; one that drops it half-way moves to the next relay. */
    @Test
    fun theIdsListenIsAnsweredOnlyWhenEveryReqHasEnded() {
        val q = NostrCrypto.newKey()
        val day = 20_400
        var answer: Boolean? = null
        val early = dayInbox(q, day, day)
        early.open { answer = it }
        relays.sockets[0].listener.opened()
        for (i in 0 until early.asks.size - 1) eose(early, i, 0)
        assertNull("ten of eleven ended: not yet listening", answer)
        early.close()
        eose(early, early.asks.size - 1, 0)
        // (a close while the open waits answers it no, once: iOS 9274f963, NostrInbox close)
        assertEquals("closed first: answered no, never listening (the bridge answers 0)", false, answer)
        // the relay refuses one REQ half-way: the next relay is asked all eleven, and its ends answer
        relays.sockets.clear()
        answer = null
        val cut = dayInbox(q, day, day)
        cut.open { answer = it }
        relays.sockets[0].listener.opened()
        for (i in 0 until 5) eose(cut, i, 0)
        cut.took("[\"CLOSED\",\"${cut.asks[5].subscription}\",\"error: shutting down\"]", 0)
        assertNull(answer)
        assertEquals(2, relays.sockets.size)
        assertTrue(relays.sockets[0].closed)
        relays.sockets[1].listener.opened()
        assertEquals("the next relay gets every REQ", 11, relays.sockets[1].sent.size)
        for (i in 0 until 10) eose(cut, i, 1)
        assertNull("the first relay's five ends do not count at the second", answer)
        eose(cut, 10, 1)
        assertEquals(true, answer)
        cut.close()
    }

    /** A wrap to a day's key, worked out from the delivery key alone, opens; one to a filler key or to the delivery key itself does not. */
    @Test
    fun aWrapToADaysKeyOpensAndNoOtherDoes() {
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val inbox = dayInbox(q, 20_400, 20_400) { got.add(it) }
        val sub = inbox.asks.last().subscription
        inbox.took(relayMessage(NostrEvent.giftWrapped("{\"bare\":1}", nostr), sub))
        val real = (0 until CashuID.DROP_SLOTS).map { NostrEvent.hex(CashuID.dropKey(nostr, 20_400, it)) }
        val pad = inbox.asks[0].pubkeys.first { NostrEvent.hex(it) !in real }
        inbox.took(relayMessage(NostrEvent.giftWrapped("{\"pad\":1}", pad), sub))
        assertEquals("nothing but the day's keys opens", emptyList<String>(), got)
        inbox.took(relayMessage(NostrEvent.giftWrapped("{\"day\":1}", CashuID.dropKey(nostr, 20_400, 9)), sub))
        assertEquals(listOf("{\"day\":1}"), got)
        inbox.close()
    }

    /** A gift wrap to `receiver` carrying `tags` on the wrap (another wallet's wrap may name more than one key). */
    private fun wrappedWith(payload: String, receiver: ByteArray, tags: List<List<String>>): NostrEvent.Event {
        val sealKey = NostrCrypto.newKey()
        val wrapKey = NostrCrypto.newKey()
        val sealPub = NostrEvent.hex(NostrCrypto.publicKey(sealKey))
        val now = NostrEvent.now()
        val rumor = NostrEvent.json(NostrEvent.withId(NostrEvent.Event("", sealPub, now, 14, listOf(listOf("p", NostrEvent.hex(receiver))), payload, "")))
        val seal = NostrEvent.signed(NostrEvent.Event("", sealPub, now, 13, emptyList(),
            NostrCrypto.encrypt(rumor.toByteArray(Charsets.UTF_8), NostrCrypto.conversationKey(sealKey, receiver)), ""), sealKey)
        return NostrEvent.signed(NostrEvent.Event("", NostrEvent.hex(NostrCrypto.publicKey(wrapKey)), now, 1059, tags,
            NostrCrypto.encrypt(NostrEvent.json(seal).toByteArray(Charsets.UTF_8), NostrCrypto.conversationKey(wrapKey, receiver)), ""), wrapKey)
    }

    /** FOXY-MED-89: a wrap that names another key first and one of the day's keys after it opens, with that key. */
    @Test
    fun aWrapNamingTheDaysKeyAfterAnotherOpens() {
        val q = NostrCrypto.newKey()
        val nostr = NostrCrypto.publicKey(q)
        val got = mutableListOf<String>()
        val inbox = dayInbox(q, 20_400, 20_400) { got.add(it) }
        val sub = inbox.asks.last().subscription
        val day = CashuID.dropKey(nostr, 20_400, 9)
        val stranger = NostrEvent.hex(NostrCrypto.publicKey(NostrCrypto.newKey()))
        inbox.took(relayMessage(wrappedWith("{\"second\":1}", day, listOf(listOf("p", stranger), listOf("p", NostrEvent.hex(day)))), sub))
        assertEquals(listOf("{\"second\":1}"), got)
        inbox.close()
    }

    /** Several IDs: sixteen REQs at once on the one socket, each that ends closed for the next, and a payment named by its ID. */
    @Test
    fun severalIdsAskSixteenAtATimeAndNameTheIdAPaymentCameTo() {
        val today = 20_400
        val qs = (0 until 50).map { NostrCrypto.newKey() }
        val plan = CashuID.listenAsks((0 until 50).map { CashuID.ListenID((49 - it).toLong(), today) }, today)
        assertEquals(42, plan.size)
        val wanted = plan.map { ask ->
            val secrets = mutableListOf<ByteArray>()
            val whose = mutableListOf<Int>()
            for (pair in ask.pairs) {
                val made = CashuID.dropSecrets(qs[pair.index.toInt()], listOf(pair.day.toLong()))
                secrets += made
                whose += List(made.size) { pair.index.toInt() }
            }
            IdInbox.Wanted(secrets, ask.since, whose)
        }
        val inbox = IdInbox.make(wanted, "test ids", pages = 8, mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val from = mutableListOf<Int>()
        inbox.onPaymentFrom = { _, index -> from.add(index) }
        val ended = mutableListOf<Int>()
        inbox.onAskEnded = { ended.add(it) }
        var answer: Boolean? = null
        inbox.open { answer = it }
        assertEquals("one relay, one socket", 1, relays.sockets.size)
        val sent = relays.sockets[0].sent
        relays.sockets[0].listener.opened()
        assertEquals("sixteen at once", 16, sent.size)
        assertTrue(sent.all { parts(it).keys.size == IdInbox.ASK_KEYS })
        // an end for a REQ not sent yet is no end
        eose(inbox, 20, 0)
        assertEquals(emptyList<Int>(), ended)
        assertEquals(16, sent.size)
        // the first ends: it is closed, and the seventeenth goes
        eose(inbox, 0, 0)
        assertEquals(listOf(0), ended)
        assertEquals(18, sent.size)
        assertEquals("[\"CLOSE\",\"${inbox.asks[0].subscription}\"]", sent[16])
        assertEquals(inbox.asks[16].subscription, parts(sent[17]).sub)
        for (i in 1 until inbox.asks.size) {
            assertNull("not answered before every REQ ended", answer)
            eose(inbox, i, 0)
        }
        assertEquals(true, answer)
        assertEquals((0 until inbox.asks.size).toList(), ended)
        val closes = sent.filter { it.startsWith("[\"CLOSE\"") }
        assertEquals("each REQ that ended while others waited, and no more", inbox.asks.size - 16, closes.size)
        for (ask in inbox.asks.takeLast(16)) assertTrue("the last sixteen stay open", closes.none { it.contains(ask.subscription) })
        // a payment to ID 0's day key names ID 0; one to ID 37's names 37
        for (index in listOf(0, 37)) {
            val to = CashuID.dropKey(NostrCrypto.publicKey(qs[index]), today.toLong(), 3)
            inbox.took(relayMessage(NostrEvent.giftWrapped("{\"to\":$index}", to), inbox.asks.last().subscription), 0)
        }
        assertEquals(listOf(0, 37), from)
        inbox.close()
    }

    /**
     * The week after a restore, a phone's first listen of a day is 2,816 REQs ([CashuID.listenAsks], a thousand IDs whole
     * windows at a seventh each): made on the main thread, every REQ's 48 keys at once froze Foxy for seconds (iOS review
     * of 2026-11-20, 10.4 s on a Mac). Only the sixteen that go at once are built when the inbox is made; each other one
     * when it goes, and a wrap to a key of one that went is opened as before (iOS testAListenOfThousandsOfREQsBuildsOnlyTheOnesThatGo).
     */
    @Test
    fun aListenOfThousandsOfReqsBuildsOnlyTheOnesThatGo() {
        val today = 20_400
        val qs = (0 until 143).map { NostrCrypto.newKey() }
        val plan = CashuID.listenAsks((0 until 143).map { CashuID.ListenID(it.toLong(), today - 32) }, today)
        assertTrue(plan.size > 1_000)
        val wanted = plan.map { ask ->
            val secrets = mutableListOf<ByteArray>()
            val whose = mutableListOf<Int>()
            for (pair in ask.pairs) {
                val made = CashuID.dropSecrets(qs[pair.index.toInt()], listOf(pair.day.toLong()))
                secrets += made
                whose += List(made.size) { pair.index.toInt() }
            }
            IdInbox.Wanted(secrets, ask.since, whose)
        }
        val t0 = System.nanoTime()
        val inbox = IdInbox.make(wanted, "test ids", pages = 8, mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val took = (System.nanoTime() - t0) / 1e9
        println("[timing] IdInbox.make of ${plan.size} REQs: $took s")
        assertTrue("making the inbox took $took s on the main thread", took < 0.5)
        assertEquals(plan.size, inbox.asks.size)
        assertEquals("only the sixteen that go at once", IdInbox.MOST_OPEN_ASKS, inbox.asks.count { it.pubkeys.isNotEmpty() })
        val from = mutableListOf<Int>()
        inbox.onPaymentFrom = { _, index -> from.add(index) }
        inbox.open {}
        val sent = relays.sockets[0].sent
        relays.sockets[0].listener.opened()
        assertEquals(16, sent.size)
        eose(inbox, 0, 0)
        assertEquals(18, sent.size)
        val next = parts(sent[17])
        assertEquals(inbox.asks[16].subscription, next.sub)
        assertEquals("built as it went: 48 keys", IdInbox.ASK_KEYS, next.keys.size)
        assertEquals(17, inbox.asks.count { it.pubkeys.isNotEmpty() })
        // the first REQ with real keys (the oldest groups' filler goes first), reached by ends: each end sends one more,
        // built as it goes, and a wrap to one of its keys opens, naming its ID
        val j = plan.indexOfFirst { it.pairs.isNotEmpty() }
        assertTrue(j >= 0)
        if (j > 16) for (i in 1..(j - 16)) eose(inbox, i, 0)
        assertEquals("built only as far as sent", maxOf(17, j + 1), inbox.asks.count { it.pubkeys.isNotEmpty() })
        val pair = plan[j].pairs.first()
        val to = CashuID.dropKey(NostrCrypto.publicKey(qs[pair.index.toInt()]), pair.day.toLong(), 0)
        inbox.took(relayMessage(NostrEvent.giftWrapped("{\"n\":1}", to), inbox.asks[j].subscription), 0)
        assertEquals(listOf(pair.index.toInt()), from)
        inbox.close()
    }

    /**
     * A relay may answer this inbox's own CLOSE with CLOSED, or with a NOTICE (NIP-01): that is not a refusal, and the
     * relay is kept (iOS review of 2026-11-20: every phone with two IDs or more sends CLOSE, and the answer dropped the
     * relay). A CLOSED for a REQ that is open is still a refusal, and the next relay is asked; so is a NOTICE that names
     * none of ours and comes more than [IdInbox.CLOSE_ANSWER_MS] after the last CLOSE (iOS testTheRelaysAnswerToOurOwnCloseKeepsTheRelay).
     */
    @Test
    fun theRelaysAnswerToOurOwnCloseKeepsTheRelay() {
        val today = 20_400
        val qs = (0 until 50).map { NostrCrypto.newKey() }
        val plan = CashuID.listenAsks((0 until 50).map { CashuID.ListenID((49 - it).toLong(), today) }, today)
        val wanted = plan.map { ask ->
            IdInbox.Wanted(ask.pairs.flatMap { CashuID.dropSecrets(qs[it.index.toInt()], listOf(it.day.toLong())) }, ask.since)
        }
        val inbox = IdInbox.make(wanted, "test ids", pages = 8, mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        var now = 1_000_000L
        inbox.clock = { now }
        var answer: Boolean? = null
        inbox.open { answer = it }
        relays.sockets[0].listener.opened()
        for (i in 0 until 2) eose(inbox, i, 0)
        assertEquals(2, relays.sockets[0].sent.count { it.startsWith("[\"CLOSE\"") })
        inbox.took("[\"CLOSED\",\"${inbox.asks[0].subscription}\",\"\"]", 0)
        inbox.took("[\"NOTICE\",\"subscription ${inbox.asks[1].subscription} closed\"]", 0)
        inbox.took("[\"NOTICE\",\"closed\"]", 0)
        assertEquals("the relay's answer to our CLOSE moved the listen to another relay", 1, relays.sockets.size)
        assertFalse(relays.sockets[0].closed)
        // a NOTICE naming a REQ we closed is the CLOSE's answer however late it comes
        now += IdInbox.CLOSE_ANSWER_MS + 1
        inbox.took("[\"NOTICE\",\"CLOSE: no such subscription ${inbox.asks[0].subscription}\"]", 0)
        assertEquals(1, relays.sockets.size)
        // the relay closing a REQ that is still open: a refusal
        inbox.took("[\"CLOSED\",\"${inbox.asks[5].subscription}\",\"error: too many\"]", 0)
        assertTrue("a CLOSED for an open REQ is a refusal", relays.sockets[0].closed)
        assertEquals(2, relays.sockets.size)
        // at the next relay: a NOTICE long after its last CLOSE, naming none of ours, is a refusal again
        relays.sockets[1].listener.opened()
        eose(inbox, 0, 1)
        now += IdInbox.CLOSE_ANSWER_MS + 1
        inbox.took("[\"NOTICE\",\"ERROR: too many concurrent REQs\"]", 1)
        assertTrue(relays.sockets[1].closed)
        assertEquals(3, relays.sockets.size)
        assertNull(answer)
        inbox.close()
    }

    /**
     * A REQ whose keys cannot be made when it goes (a secret that is not a key: never one of the seed's) goes as filler
     * alone, and its end hears nobody: no `onAskEnded` for it, and the listen does not say every REQ was asked
     * (iOS testAREQWhoseKeysCannotBeMadeHearsNobody).
     */
    @Test
    fun aReqWhoseKeysCannotBeMadeHearsNobody() {
        val wanted = (0 until 20).map { IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000, listOf(3)) }.toMutableList()
        wanted[18] = IdInbox.Wanted(listOf(ByteArray(32)), 1_700_000_000, listOf(7))
        val inbox = IdInbox.make(wanted, "test ids", mostOpen = IdInbox.MOST_OPEN_ASKS, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val ended = mutableListOf<Int>()
        inbox.onAskEnded = { ended.add(it) }
        var answer: Boolean? = null
        inbox.open { answer = it }
        relays.sockets[0].listener.opened()
        for (i in 0 until 20) eose(inbox, i, 0)
        val req = relays.sockets[0].sent.last { it.startsWith("[\"REQ\"") && it.contains(inbox.asks[18].subscription) }
        assertEquals("sent all the same, as filler", IdInbox.ASK_KEYS, parts(req).keys.size)
        assertFalse("its end was taken for its ID heard", 18 in ended)
        assertEquals(19, ended.size)
        assertFalse(inbox.everyAskAsked)
        assertEquals("the relay ended every REQ: listening", true, answer)
        inbox.close()
    }

    /** One relay picked at random; one that fails is let go and the next asked, on a circuit of its own; a CLOSED moves it on again. */
    @Test
    fun theIdsInboxAsksOneRelayAtRandomAndMovesOnWhenItFails() {
        val q = NostrCrypto.newKey()
        val firsts = HashSet<String>()
        repeat(24) {
            relays.sockets.clear()
            val inbox = dayInbox(q, 20_400, 20_400)
            var answer: Boolean? = null
            inbox.open { answer = it }
            assertEquals(1, relays.sockets.size)
            // the first relay's socket never opens
            relays.sockets[0].listener.ended("refused")
            assertEquals("the first failed, the second was asked", 2, relays.sockets.size)
            assertTrue(relays.sockets[0].closed && !relays.sockets[1].closed)
            assertTrue(relays.sockets[0].url != relays.sockets[1].url)
            assertTrue("each on a circuit of its own", relays.sockets[0].circuit != relays.sockets[1].circuit)
            relays.sockets[1].listener.opened()
            assertEquals(1, inbox.relaysListening)
            assertNull(answer)
            firsts.add(relays.sockets[0].url)
            inbox.took("[\"CLOSED\",\"${inbox.asks[0].subscription}\",\"error: too many keys\"]", 1)
            assertEquals(3, relays.sockets.size)
            assertTrue(relays.sockets[1].closed)
            assertEquals("three different relays", 3, relays.sockets.map { it.url }.toSet().size)
            // and when every relay has failed, none is listening
            relays.sockets[2].listener.ended("refused")
            assertEquals(false, answer)
            inbox.close()
        }
        assertEquals("every relay is sometimes the one picked first", NostrInbox.RELAYS.size, firsts.size)
    }

    /** A NOTICE before every REQ has ended moves the listen on; a relay that hangs is let go at the deadline, which each EOSE and wrap moves on. */
    @Test
    fun theIdsInboxMovesOnFromARelayThatSendsANoticeOrHangs() {
        val q = NostrCrypto.newKey()
        var answer: Boolean? = null
        val inbox = dayInbox(q, 20_400, 20_400)
        inbox.open { answer = it }
        assertEquals("the deadline starts once the REQs have gone, not before", 0, relays.timers.size)
        relays.sockets[0].listener.opened()
        inbox.took("[\"NOTICE\",\"ERROR: too many concurrent REQs\"]", 0)
        assertEquals("a notice moves the listen to the next relay", 2, relays.sockets.size)
        assertTrue(relays.sockets[0].closed)
        relays.runTimers()
        assertEquals("the first relay's deadline is gone with it", 2, relays.sockets.size)
        relays.sockets[1].listener.opened()
        for (i in 0 until 3) {
            eose(inbox, i, 1)
            // every deadline armed before this EOSE is stale
            val due = relays.timers.toList()
            relays.timers.clear()
            due.dropLast(1).forEach { it.second() }
            assertEquals("each EOSE gives the relay the deadline again", 2, relays.sockets.size)
            relays.timers.add(due.last())
        }
        // an EVENT that is no wrap does not (RT-AND5)
        val before = relays.timers.size
        inbox.took("[\"EVENT\",\"${inbox.asks[3].subscription}\",{}]", 1)
        assertEquals("an EVENT of nothing gives no more time", before, relays.timers.size)
        val wrap = NostrEvent.json(NostrEvent.giftWrapped("{}", NostrCrypto.publicKey(NostrCrypto.newKey())))
        inbox.took("[\"EVENT\",\"${inbox.asks[3].subscription}\",$wrap]", 1)
        val due = relays.timers.toList()
        relays.timers.clear()
        due.dropLast(1).forEach { it.second() }
        assertEquals("a wrap streaming in starts it again too", 2, relays.sockets.size)
        assertEquals(IdInbox.RELAY_DEADLINE_MS, due.last().first)
        due.last().second()
        assertEquals("a relay that hangs is let go at the deadline and the third asked", 3, relays.sockets.size)
        assertTrue(relays.sockets[1].closed)
        assertNull(answer)
        relays.sockets[2].listener.opened()
        assertEquals("the third is asked every REQ", 11, relays.sockets[2].sent.size)
        for (i in inbox.asks.indices) eose(inbox, i, 2)
        assertEquals(true, answer)
        // listening now: a later NOTICE, or a deadline passing, lets nothing go
        inbox.took("[\"NOTICE\",\"slow down\"]", 2)
        relays.runTimers()
        assertFalse(relays.sockets[2].closed)
        inbox.close()
    }

    /** The ANY WALLET keys' inbox listens at every relay and says once, when every relay opened has ended its REQs or failed. */
    @Test
    fun theAnyWalletInboxListensAtEveryRelayAndSaysWhenItsReqsEnded() {
        val q = NostrCrypto.newKey()
        val secrets = CashuID.anySecrets(q, (0 until 50).map { byteArrayOf(0, 0, 0, it.toByte()) })
        val wanted = secrets.chunked(IdInbox.ASK_KEYS).map { IdInbox.Wanted(it, 1000) }
        fun make() = IdInbox.make(wanted, "test any", pages = 8, everyRelay = true, onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val inbox = make()
        var ended = 0
        inbox.onEnded = { ended++ }
        var answer: Boolean? = null
        inbox.open { answer = it }
        assertEquals("every relay", NostrInbox.RELAYS.size, relays.sockets.size)
        relays.sockets.forEach { it.listener.opened() }
        assertEquals(true, answer)
        assertTrue("two REQs of 48 for 50 codes", relays.sockets.all { it.sent.size == 2 })
        eose(inbox, 0, 0)
        eose(inbox, 1, 1)
        assertEquals(0, ended)
        eose(inbox, 1, 0)
        assertEquals("one relay has ended both, the other two not yet", 0, ended)
        eose(inbox, 0, 1)
        assertEquals("two have, the third not yet", 0, ended)
        eose(inbox, 0, 2)
        assertEquals(0, ended)
        inbox.close()
        assertEquals("closed first: never said", 0, ended)
        // again, the third relay's socket dying after it opened: said once the other two have ended
        relays.sockets.clear()
        val again = make()
        var said = 0
        again.onEnded = { said++ }
        again.open {}
        relays.sockets.forEach { it.listener.opened() }
        for (place in 0 until 2) for (i in again.asks.indices) eose(again, i, place)
        assertEquals("the third has neither ended nor failed", 0, said)
        relays.sockets[2].listener.ended("gone")
        assertEquals("said once every relay opened has ended or failed", 1, said)
        again.close()
    }

    // MARK: the recovery key's copies (one key, every relay, paged back)

    @Test
    fun aFullPageAsksForTheNextBackToSince() {
        val since = 1_700_000_000L
        val inbox = IdInbox.single(NostrCrypto.newKey(), since, "test", pages = 3, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = inbox.asks[0].subscription
        assertEquals(1, inbox.asks[0].pubkeys.size)
        val at2 = relays.sockets[2].sent
        assertEquals(1, at2.size)
        fun page(top: Long) {
            for (k in 0 until 500) {
                val fake = "{\"id\":\"${"%064x".format(top - k)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":${top - k}," +
                    "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
                inbox.took("[\"EVENT\",\"$sub\",$fake]", 2)
            }
        }
        page(since + 5499)
        inbox.took("[\"EOSE\",\"$sub\"]", 2)
        assertEquals("a full page asks for the next, of the same relay", 2, at2.size)
        assertTrue(at2.last(), at2.last().contains("\"since\":$since,\"until\":${since + 5000},\"limit\":500"))
        page(since + 4999)
        inbox.took("[\"EOSE\",\"$sub\"]", 2)
        assertEquals(3, at2.size)
        assertTrue(at2.last().contains("\"until\":${since + 4500}"))
        page(since + 4499)
        inbox.took("[\"EOSE\",\"$sub\"]", 2)
        assertEquals("no more than `pages` pages", 3, at2.size)
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertEquals("an empty page asks for nothing", 1, relays.sockets[0].sent.size)
        assertEquals(
            "[\"REQ\",\"s\",{\"kinds\":[1059],\"#p\":[\"${"01".repeat(32)}\"],\"since\":5,\"until\":9,\"limit\":3}]",
            IdInbox.ask("s", listOf(ByteArray(32) { 1 }), 5, 9, 3),
        )
        inbox.close()
    }

    @Test
    fun aPageInOneSecondMovesOn() {
        val inbox = IdInbox.single(NostrCrypto.newKey(), 1000, "test", pages = 4, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = inbox.asks[0].subscription
        fun sameSecond(at: Long, salt: Int) {
            for (k in 0 until 500) {
                val fake = "{\"id\":\"${"%064x".format(salt * 1000 + k)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":$at," +
                    "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
                inbox.took("[\"EVENT\",\"$sub\",$fake]", 1)
            }
            inbox.took("[\"EOSE\",\"$sub\"]", 1)
        }
        /* (iOS b18/delivery 85017621: the first page's one second is stepped over too, or a second page asked `until` it
         * would bring the same page back. iOS's own testAPageInOneSecondMovesOn still expects "until":5000 here at
         * 4c4be9c7 (READ: NostrInboxTests runs only in Xcode); the code it tests says 4999, as this does.) */
        sameSecond(5000, 1)
        assertTrue(relays.sockets[1].sent.last(), relays.sockets[1].sent.last().contains("\"until\":4999,"))
        sameSecond(5000, 2)
        assertTrue(relays.sockets[1].sent.last().contains("\"until\":4999,"))
        inbox.close()
    }

    /** A page over several seconds is asked again from its oldest second, which may hold more; one second alone is stepped over. */
    @Test
    fun aPageOverSeveralSecondsAsksAgainFromItsOldest() {
        val inbox = IdInbox.single(NostrCrypto.newKey(), 1000, "test", pages = 4, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = inbox.asks[0].subscription
        fun page(seconds: List<Long>, salt: Int) {
            for ((k, at) in seconds.withIndex()) {
                val fake = "{\"id\":\"${"%064x".format(salt * 1000 + k)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":$at," +
                    "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
                inbox.took("[\"EVENT\",\"$sub\",$fake]", 1)
            }
            inbox.took("[\"EOSE\",\"$sub\"]", 1)
        }
        page(List(250) { 5000L } + List(250) { 4990L }, 1)
        assertTrue(relays.sockets[1].sent.last(), relays.sockets[1].sent.last().contains("\"until\":4990,"))
        page(List(500) { 4990L }, 2)
        assertTrue(relays.sockets[1].sent.last(), relays.sockets[1].sent.last().contains("\"until\":4989,"))
        inbox.close()
    }

    /**
     * A full last page with more before it is an answer cut short, counted only from a relay that answered every REQ to
     * its end, with the oldest second it reached (NostrInboxTests testAFullLastPageSaysTheAnswerWasCutShort; the card
     * box's look, iOS b18/delivery).
     */
    @Test
    fun aFullLastPageSaysTheAnswerWasCutShort() {
        val since = 1_700_000_000L
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since)), "test", pages = 2,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        var answered: Boolean? = null
        inbox.open { answered = it }
        relays.sockets[0].listener.opened()
        val sub = inbox.asks[0].subscription
        fun page(top: Long, count: Int) {
            for (k in 0 until count) {
                val fake = "{\"id\":\"${"%064x".format(top - k)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":${top - k}," +
                    "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
                inbox.took("[\"EVENT\",\"$sub\",$fake]", 0)
            }
        }
        page(since + 5499, 500)
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertFalse("a full first page asks for the next: nothing is cut yet", inbox.cutShort)
        assertEquals(null, answered)
        page(since + 4999, 500)
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertEquals(true, answered)
        assertEquals("the relay ended every REQ, its last page full and older wraps before it", listOf(0), inbox.cutAsks)
        assertEquals(mapOf(0 to since + 4500), inbox.cutOldest)
        assertEquals(1, inbox.relaysEnded)
        inbox.close()
        // a page that is not full is the whole answer
        relays.sockets.clear()
        val two = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since)), "two", pages = 2,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        two.open {}
        relays.sockets[0].listener.opened()
        val sub2 = two.asks[0].subscription
        for (k in 0 until 10) {
            val fake = "{\"id\":\"${"%064x".format(k + 1)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":${since + 10 + k}," +
                "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
            two.took("[\"EVENT\",\"$sub2\",$fake]", 0)
        }
        two.took("[\"EOSE\",\"$sub2\"]", 0)
        assertFalse(two.cutShort)
        two.close()
    }

    /** A REQ's own `until` goes out with its first page; a look that wants two relays asks the next once the first has ended. */
    @Test
    fun aReqTakesItsOwnUntilAndALookMayWantTwoRelays() {
        val since = 1_700_000_000L
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since, until = since + 600)), "look", pages = 2,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.relaysWanted = 2
        var answered: Boolean? = null
        inbox.open { answered = it }
        relays.sockets[0].listener.opened()
        assertTrue(relays.sockets[0].sent.single(), relays.sockets[0].sent.single().contains("\"since\":$since,\"until\":${since + 600},"))
        val sub = inbox.asks[0].subscription
        inbox.took("[\"EOSE\",\"$sub\"]", 0)
        assertEquals("one relay of two: not answered yet", null, answered)
        assertTrue("the first let go", relays.sockets[0].closed)
        assertEquals(2, relays.sockets.size)
        relays.sockets[1].listener.opened()
        inbox.took("[\"EOSE\",\"$sub\"]", 1)
        assertEquals(true, answered)
        assertEquals(2, inbox.relaysEnded)
        inbox.close()
        // more wanted than would answer: true where one did
        relays.sockets.clear()
        val lone = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), since)), "lone", pages = 2,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        lone.relaysWanted = 3
        answered = null
        lone.open { answered = it }
        relays.sockets[0].listener.opened()
        lone.took("[\"EOSE\",\"${lone.asks[0].subscription}\"]", 0)
        while (answered == null && relays.sockets.size < 10) relays.sockets.last().listener.ended("refused")
        assertEquals(true, answered)
        assertEquals(1, lone.relaysEnded)
        lone.close()
    }

    /** A wrap that only claims the genuine wrap's id does not shadow it; the same wrap from another relay is one payment. */
    @Test
    fun aWrapThatOnlyClaimsTheGenuineIdDoesNotShadowIt() {
        val got = mutableListOf<String>()
        val secret = NostrCrypto.newKey()
        val inbox = IdInbox.single(secret, 1000, "test", onPayment = { got.add(it) }, connect = relays.connect, main = relays.main, after = relays.after)!!
        val payment = """{"id":"8c0e1f22","mint":"https://mint.test","unit":"sat","proofs":[]}"""
        val wrap = NostrEvent.giftWrapped(payment, NostrCrypto.publicKey(secret))
        val forged = wrap.copy(content = "not what the id says")
        val sub = inbox.asks[0].subscription
        inbox.took(relayMessage(forged, sub))
        assertEquals(emptyList<String>(), got)
        inbox.took(relayMessage(wrap, sub))
        assertEquals(listOf(payment), got)
        inbox.took(relayMessage(wrap, sub))
        assertEquals(1, got.size)
        // a closed inbox hears nothing and holds no key
        inbox.close()
        inbox.took(relayMessage(NostrEvent.giftWrapped("{\"late\":1}", NostrCrypto.publicKey(secret)), sub))
        assertEquals(1, got.size)
        assertTrue(secret.any { it.toInt() != 0 })
    }

    /** What the inbox refuses to be made of. */
    @Test
    fun anInboxOfNothingIsNotMade() {
        assertNull(IdInbox.make(emptyList(), "x", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after))
        assertNull(IdInbox.make(listOf(IdInbox.Wanted(emptyList(), 0)), "x", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after))
        assertNull(IdInbox.make(listOf(IdInbox.Wanted(List(49) { NostrCrypto.newKey() }, 0)), "x", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after))
        assertNull(IdInbox.single(ByteArray(31), 0, "x", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after))
        relays.refuse = true
        val inbox = IdInbox.single(NostrCrypto.newKey(), 0, "x", onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)
        assertNotNull(inbox)
        var answer: Boolean? = null
        inbox!!.open { answer = it }
        assertEquals("no relay would", false, answer)
    }
}
