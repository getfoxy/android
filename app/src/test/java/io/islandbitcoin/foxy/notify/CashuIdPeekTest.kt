package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.CashuIdBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SOMETHING NEW's look at the Ecash ID's inbox with no seed (notify/NewPeek.kt's CashuIdPeek; iOS CashuIDPeekTests at
 * fe25a351): it resends only the REQs the inbox itself sends, fillers and all. The next day's REQs, made at a full listen
 * with the seed in hand (IdInbox.stableReqs), are the very REQs a real inbox (IdInbox.make as CashuIdBridge makes it) sends
 * that day, for the IDs and days the page really asks then (the page's own code wrote something-new-next.json). Then NewPeek
 * itself on a stand-in relay: the REQs as the inbox sends them, at most sixteen open, each ended one closed for the next,
 * the new wraps found and kept whole, a relay's refusal a cut look.
 */
class CashuIdPeekTest {
    private val phone = TestSupport.ABANDON_ABOUT
    private val today = 20_432
    private val salt = ByteArray(32) { 7 }

    private fun fixture(): Pair<List<CashuID.ListenID>, List<CashuID.ListenID>> {
        val o = TestSupport.fixture("something-new-next.json") as Map<*, *>
        fun read(l: Any?) = (l as List<*>).map { p -> (p as List<*>).let { CashuID.ListenID((it[0] as Double).toLong(), today + (it[1] as Double).toInt()) } }
        return read(o["ids"]) to read(o["next"])
    }

    private fun secrets(indexes: Collection<Long>): Pair<List<ByteArray>, Map<Long, Int>> {
        val seed = NUT13.seed(phone)
        val list = indexes.sorted()
        return list.map { CashuID.secret(seed, CashuID.deliveryPath(it)) } to list.withIndex().associate { it.value to it.index }
    }

    /** A real inbox for `plan` (stable fillers, the ID inbox's salt, every REQ built): its REQs of today's group, as sent. */
    private fun inboxToday(plan: List<CashuID.ListenAsk>, keys: Pair<List<ByteArray>, Map<Long, Int>>): List<CashuIdPeek.Ask> {
        val relays = FakeRelays()
        val inbox = IdInbox.make(CashuIdBridge.wanted(plan, keys.first, keys.second), "test", stablePads = true, padSalt = salt,
            mostOpen = Int.MAX_VALUE, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        val out = plan.indices.filter { plan[it].group == 0 }.map { CashuIdPeek.Ask(inbox.asks[it].pubkeys, inbox.asks[it].since) }
        inbox.close()
        return out
    }

    /** What the phone keeps at today's listen for tomorrow (CashuIdBridge.lookReqs), read back as the look reads it. */
    private fun keptTomorrow(plan: List<CashuID.ListenAsk>, keys: Pair<List<ByteArray>, Map<Long, Int>>): List<CashuIdPeek.Ask> =
        CashuIdBridge.lookReqs(plan, keys.first, keys.second, salt).map { CashuIdPeek.ask(it.since, it.keys)!! }

    @Test
    fun theNextDaysREQsAreTheInboxsOwnFillersAndAll() {
        val (ids, next) = fixture()
        assertFalse(next.isEmpty())
        assertTrue("the page asks each ID heard today from the next day on", next.all { it.oldest == today + 1 })
        val qs = secrets((ids + next).map { it.index }.toSet())
        val plan = CashuID.listenAsks(next, today + 1)
        val kept = keptTomorrow(plan, qs)
        val sent = inboxToday(plan, qs)
        assertFalse(kept.isEmpty())
        assertEquals("the next day's REQs kept today are the very REQs the inbox sends that day", sent, kept)
        assertTrue(kept.all { it.keys.size == IdInbox.ASK_KEYS })
        assertEquals("three IDs of one day each: one REQ of 48 real keys", 1, kept.size)
    }

    @Test
    fun oneIDHeardTodayHasFillersAndTheyAreTheInboxs() {
        val qs = secrets(listOf(0L))
        val plan = CashuID.listenAsks(listOf(CashuID.ListenID(0, today + 1)), today + 1)
        val kept = keptTomorrow(plan, qs)
        assertEquals(inboxToday(plan, qs), kept)
        val nostr = NostrCrypto.publicKey(qs.first[0])
        val real = (0 until CashuID.DROP_SLOTS).map { Bytes.hex(CashuID.dropKey(nostr, (today + 1).toLong(), it)) }.toSet()
        assertEquals(1, kept.size)
        assertEquals(16, kept[0].keys.count { Bytes.hex(it) in real })
        assertEquals(48, kept[0].keys.size)
        // the review's case: a 3-day REQ of the same ID is not what the inbox sends that day
        val threeDays = CashuID.listenAsks(listOf(CashuID.ListenID(0, today - 1)), today + 1)
        assertNotEquals(inboxToday(threeDays, qs), kept)
    }

    @Test
    fun todaysAreWhatTheListenSentFillerREQsIncluded() {
        val (ids, _) = fixture()
        val qs = secrets(ids.map { it.index }.toSet())
        val plan = CashuID.listenAsks(ids, today)
        val sent = inboxToday(plan, qs)
        assertEquals("seven (ID, day) pairs: three real REQs and one all filler, to four", 4, sent.size)
        val look = SomethingNewRules.Look(today, sent.map { a -> SomethingNewRules.Req(a.since, a.keys.map { Bytes.hex(it) }) }, emptyList())
        val back = SomethingNewRules.lookReqs(look, today).mapNotNull { CashuIdPeek.ask(it.since, it.keys) }
        assertEquals(sent, back)
        assertTrue(SomethingNewRules.lookReqs(look, today + 1).isEmpty())
        assertTrue(SomethingNewRules.lookReqs(look, today - 1).isEmpty())
    }

    @Test
    fun theBridgesSentTodayIsTheInboxsOwnAndThePlanHashIsIosOwn() {
        val (ids, _) = fixture()
        val qs = secrets(ids.map { it.index }.toSet())
        val plan = CashuID.listenAsks(ids, today)
        val relays = FakeRelays()
        val inbox = IdInbox.make(CashuIdBridge.wanted(plan, qs.first, qs.second), "test", stablePads = true, padSalt = salt,
            mostOpen = Int.MAX_VALUE, onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        val reqs = CashuIdBridge.sentToday(plan, inbox.asks)
        assertEquals(inboxToday(plan, qs), reqs.map { CashuIdPeek.ask(it.since, it.keys)!! })
        // the plan's text as iOS writes it: "since:index.day,…" per REQ of today's group, one per line
        val text = plan.filter { it.group == 0 }.joinToString("\n") { a -> "${a.since}:" + a.pairs.joinToString(",") { "${it.index}.${it.day}" } }
        // (outside audit #3 AND-H4; iOS 33c8587e) after "seed:<the seed's tag>", so another seed's IDs at the same indexes are another plan
        assertEquals(SomethingNewRules.planHash("seed:test-seed\n" + text), CashuIdBridge.planHash(plan, "test-seed"))
        assertNotEquals(CashuIdBridge.planHash(plan, "test-seed"), CashuIdBridge.planHash(plan, "another-seed"))
        assertEquals("no seed known: an empty tag", SomethingNewRules.planHash("seed:\n" + text), CashuIdBridge.planHash(plan, null))
        assertTrue("today's group: index 2 at today-2", text.contains("2.${today - 2}"))
        inbox.close()
    }

    @Test
    fun theNextPlanIsReadOnlyWhileOnAndWholly() {
        val next = listOf(listOf(0.0, (today + 1).toDouble()), listOf(3.0, (today + 1).toDouble()))
        assertEquals(CashuID.listenAsks(listOf(CashuID.ListenID(0, today + 1), CashuID.ListenID(3, today + 1)), today + 1),
            CashuIdBridge.nextPlan(next, today, on = true))
        assertTrue("off: none", CashuIdBridge.nextPlan(next, today, on = false).isEmpty())
        assertTrue("missing: none", CashuIdBridge.nextPlan(null, today, on = true).isEmpty())
        assertTrue("empty: none (not ID 0 by default)", CashuIdBridge.nextPlan(emptyList<Any>(), today, on = true).isEmpty())
        assertTrue("one it should not name: none", CashuIdBridge.nextPlan(next + listOf(listOf(-1.0, 0.0)), today, on = true).isEmpty())
    }

    @Test
    fun aKeptREQReadBackIsExactlyOne() {
        val key = "ab".repeat(32)
        assertNotNull(CashuIdPeek.ask(100, List(48) { key }))
        assertNull("not 48 keys", CashuIdPeek.ask(100, List(47) { key }))
        assertNull(CashuIdPeek.ask(100, List(48) { "zz" + key.drop(2) }))
        assertNull(CashuIdPeek.ask(-1, List(48) { key }))
    }

    // MARK: NewPeek

    /** The first REQ's keys are real (outside audit #3 AND-H5: the look counts only a genuine wrap to one of its REQ's keys). */
    private val peekSecrets = List(48) { NostrCrypto.newKey() }
    private fun asks(n: Int) = (0 until n).map { i ->
        CashuIdPeek.Ask(if (i == 0) peekSecrets.map { NostrCrypto.publicKey(it) } else List(48) { k -> Bytes.fromHex(String.format("%064x", i * 100 + k + 1))!! },
            1_700_000_000L + i)
    }

    /** Real gift wraps to the first REQ's keys: a new one, one read already, and one to a REQ that is not open. */
    private val wrapA = NostrEvent.giftWrapped("{\"a\":1}", NostrCrypto.publicKey(peekSecrets[0]))
    private val wrapE = NostrEvent.giftWrapped("{\"e\":1}", NostrCrypto.publicKey(peekSecrets[1]))
    private val wrapF = NostrEvent.giftWrapped("{\"f\":1}", NostrCrypto.publicKey(peekSecrets[2]))

    private fun event(sub: String, w: NostrEvent.Event) = "[\"EVENT\",\"$sub\"," + NostrEvent.json(w) + "]"

    @Test
    fun thePeekSendsTheInboxsREQsSixteenAtATimeAndFindsWhatIsNew() {
        val relays = FakeRelays()
        val peek = NewPeek(relays.connect, relays.main, relays.after)
        var got: Pair<List<String>, Boolean>? = null
        peek.run(asks(18), "wss://relay.example", setOf(wrapE.id), 20_000) { f, e -> got = f to e }
        val relay = relays.sockets.single()
        assertTrue("nothing before the socket is up", relay.sent.isEmpty())
        relay.listener.opened()
        assertEquals(IdInbox.MOST_OPEN_ASKS, relay.sent.size)
        val first = Json.parse(relay.sent[0]) as List<*>
        assertEquals(IdInbox.ask(first[1] as String, asks(1)[0].keys, 1_700_000_000, null, IdInbox.LIMIT), relay.sent[0])
        relay.listener.text(event(first[1] as String, wrapA))
        relay.listener.text(event(first[1] as String, wrapE))
        relay.listener.text(event("someone-else", wrapF))
        relay.listener.text("[\"EOSE\",\"${first[1]}\"]")
        assertEquals("closed for the next, and the next sent", "[\"CLOSE\",\"${first[1]}\"]", relay.sent[16])
        assertEquals(18, relay.sent.size)
        // the relay's answer to that CLOSE is no refusal
        relay.listener.text("[\"CLOSED\",\"${first[1]}\",\"\"]")
        relay.listener.text("[\"NOTICE\",\"closed\"]")
        assertNull(got)
        var i = 0
        while (i < relay.sent.size) {
            val p = Json.parse(relay.sent[i++]) as List<*>
            if (p[0] == "REQ") relay.listener.text("[\"EOSE\",\"${p[1]}\"]")
        }
        assertEquals(listOf(wrapA.id) to true, got)
        assertEquals("the new wrap kept whole", listOf(wrapA.id), peek.held.map { it.id })
        assertTrue(relay.closed)
    }

    @Test
    fun aRelaysRefusalOrNoAnswerIsACutLook() {
        val relays = FakeRelays()
        var got: Pair<List<String>, Boolean>? = null
        NewPeek(relays.connect, relays.main, relays.after).run(asks(1), "wss://r", emptySet(), 5_000) { f, e -> got = f to e }
        relays.sockets[0].listener.opened()
        val sub = (Json.parse(relays.sockets[0].sent[0]) as List<*>)[1]
        relays.sockets[0].listener.text("[\"CLOSED\",\"$sub\",\"rate-limited\"]")
        assertEquals(emptyList<String>() to false, got)
        // no answer within its time
        got = null
        NewPeek(relays.connect, relays.main, relays.after).run(asks(1), "wss://r", emptySet(), 5_000) { f, e -> got = f to e }
        relays.runTimers()
        assertEquals(emptyList<String>() to false, got)
        assertTrue(relays.sockets[1].closed)
        // no socket (no Tor, or the door shut)
        relays.refuse = true
        got = null
        NewPeek(relays.connect, relays.main, relays.after).run(asks(1), "wss://r", emptySet(), 5_000) { f, e -> got = f to e }
        assertEquals(emptyList<String>() to false, got)
        // nothing to ask: at once, whole
        NewPeek(relays.connect, relays.main, relays.after).run(emptyList(), "wss://r", emptySet(), 5_000) { f, e -> got = f to e }
        assertEquals(emptyList<String>() to true, got)
    }
}
