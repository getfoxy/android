package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.network.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Publishing a payment (NostrDelivery.swift `send` and `publish`) against
 * stand-in relays: the wrap goes to each relay the request names on a circuit
 * of its own, a relay's OK is read, a refusal or a silence is reported, every
 * relay finishes once whatever races, and a relay Route will not open is
 * refused without anything sent.
 */
@Suppress("UNCHECKED_CAST")
class NostrDeliveryTest {
    private val relays = FakeRelays()
    /** What the delivery counts as out, here rather than in Route's own count: a relay a test leaves unanswered never ends. */
    private var out = 0
    private val hold: () -> () -> Unit = {
        out++
        var once = false
        val release: () -> Unit = { if (!once) { once = true; out-- } }
        release
    }
    private val delivery = NostrDelivery(relays.connect, relays.main, relays.after, hold = hold)
    private val receiverSecret = NostrCrypto.newKey()
    private val receiver = NostrCrypto.publicKey(receiverSecret)
    private val payment = "{\"id\":\"74134073\",\"mint\":\"https://mint.test\",\"unit\":\"sat\",\"proofs\":[]}"

    private fun profile(vararg urls: String) = Bech32.nprofile(receiver, urls.toList())!!

    private var result: NostrDelivery.Result? = null

    private fun send(target: String) = delivery.send(payment, target, null) {
        assertNull("answered once", result)
        result = it
    }

    /** The wrap a relay was sent, opened as the receiver opens it. */
    private fun opened(socket: FakeRelays.Relay): NostrEvent.Event {
        assertEquals(1, socket.sent.size)
        val parts = Json.parse(socket.sent[0]) as List<Any?>
        assertEquals("EVENT", parts[0])
        val wrap = NostrEvent.fromJson(parts[1])!!
        return NostrEvent.unwrap(wrap, receiverSecret) ?: error("the wrap did not open")
    }

    private fun wrapId(socket: FakeRelays.Relay): String = ((Json.parse(socket.sent[0]) as List<Any?>)[1] as Map<String, Any?>)["id"] as String

    @Test
    fun theWrapGoesToEveryRelayEachOnACircuitOfItsOwn() {
        send(profile("wss://one.example", "wss://two.example"))
        assertEquals(listOf("wss://one.example", "wss://two.example"), relays.sockets.map { it.url })
        val circuits = relays.sockets.map { it.circuit }
        assertTrue(circuits.all { Regex("^[0-9a-f]{32}$").matches(it) })
        assertEquals("one circuit per relay", 2, circuits.toSet().size)
        // the same wrap to both, and it holds the payment for the receiver
        assertEquals(relays.sockets[0].sent, relays.sockets[1].sent)
        assertEquals(payment, opened(relays.sockets[0]).content)
        assertNull("nothing answered yet", result)
        assertEquals(listOf(NostrDelivery.PATIENCE_MS, NostrDelivery.PATIENCE_MS), relays.timers.map { it.first })
    }

    @Test
    fun aRelaysOkAndARefusalAreBothCounted() {
        send(profile("wss://one.example", "wss://two.example", "wss://three.example"))
        val id = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"NOTICE\",\"hello\"]")
        assertNull("chatter is not an answer", result)
        relays.sockets[0].listener.text("[\"OK\",\"$id\",true,\"\"]")
        relays.sockets[1].listener.text("[\"OK\",\"$id\",false,\"blocked: no\"]")
        relays.sockets[2].listener.text("[\"OK\",\"$id\",false,\"duplicate: already have it\"]")
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(listOf("wss://one.example", "wss://three.example"), sent.outcome.accepted)
        assertEquals(mapOf("wss://two.example" to "blocked: no"), sent.outcome.refused)
        assertTrue("each socket closed once it answered", relays.sockets.all { it.closed })
    }

    /** REL-CONN-28: two relays taking it is the answer; a dead third is not waited for, but stays counted out. */
    @Test
    fun twoRelaysTakingItAnswerWithoutTheDeadOne() {
        send(profile("wss://one.example", "wss://two.example", "wss://three.example"))
        val id = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"OK\",\"$id\",true,\"\"]")
        assertNull("one of three is not yet the answer", result)
        relays.sockets[1].listener.text("[\"OK\",\"$id\",true,\"\"]")
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(listOf("wss://one.example", "wss://two.example"), sent.outcome.accepted)
        assertEquals("the third relay is still being asked, and counted out", 1, out)
        relays.runTimers()
        assertEquals("answered once", sent, result)
        assertEquals(0, out)
    }

    /** One relay taking it, the others silent: answered at the grace after it, not at their patience. */
    @Test
    fun oneRelayTakingItIsTheAnswerAfterTheGrace() {
        send(profile("wss://one.example", "wss://two.example", "wss://three.example"))
        val id = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"OK\",\"$id\",true,\"\"]")
        assertNull(result)
        val grace = relays.timers.single { it.first == NostrDelivery.GRACE_AFTER_FIRST_MS }
        grace.second()
        assertEquals(listOf("wss://one.example"), (result as NostrDelivery.Result.Sent).outcome.accepted)
    }

    /**
     * iOS Build 30 (review 2 of b30/return-speed, M1, M2): to an Ecash ID, only the relays its day inbox listens on settle a
     * payment. relay.damus.io alone taking it is a refusal (the payer keeps the money); damus and another is not yet the
     * quorum; and the grace starts only at a counted relay.
     */
    @Test
    fun toAnEcashIdOnlyTheRelaysItsInboxReadsSettleIt() {
        fun sendEcash(target: String) = delivery.send(payment, target, null, true) {
            assertNull("answered once", result)
            result = it
        }
        sendEcash(profile("wss://relay.damus.io", "wss://relay.primal.net", "wss://relay.minibits.cash"))
        val id = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"OK\",\"$id\",true,\"\"]")
        assertTrue("damus taking it arms no grace", relays.timers.none { it.first == NostrDelivery.GRACE_AFTER_FIRST_MS })
        relays.sockets[1].listener.text("[\"OK\",\"$id\",false,\"blocked: no\"]")
        assertNull("damus and a refusal: still waiting on the third", result)
        relays.sockets[2].listener.text("[\"OK\",\"$id\",false,\"blocked: no\"]")
        val refused = result as NostrDelivery.Result.Sent
        assertEquals("taken by damus alone, which the inbox never reads", NostrDelivery.Companion.Verdict.REFUSED, refused.outcome.verdict)
        assertEquals(listOf("wss://relay.damus.io"), refused.outcome.accepted)

        // damus and one listened relay: one counted, so the grace, then taken
        result = null
        relays.sockets.clear(); relays.timers.clear()
        sendEcash(profile("wss://relay.damus.io", "wss://relay.primal.net", "wss://relay.minibits.cash"))
        val id2 = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"OK\",\"$id2\",true,\"\"]")
        relays.sockets[1].listener.text("[\"OK\",\"$id2\",true,\"\"]")
        assertNull("two took it, but only one the inbox reads: not the quorum", result)
        relays.timers.single { it.first == NostrDelivery.GRACE_AFTER_FIRST_MS }.second()
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, (result as NostrDelivery.Result.Sent).outcome.verdict)

        // the same payment to anyone else: every relay counts, as before
        result = null
        relays.sockets.clear(); relays.timers.clear()
        send(profile("wss://relay.damus.io", "wss://relay.primal.net"))
        val id3 = wrapId(relays.sockets[0])
        relays.sockets[0].listener.text("[\"OK\",\"$id3\",true,\"\"]")
        relays.sockets[1].listener.text("[\"OK\",\"$id3\",false,\"blocked: no\"]")
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, (result as NostrDelivery.Result.Sent).outcome.verdict)
    }

    @Test
    fun theVerdictCountsOnlyTheListenedRelaysForAnEcashId() {
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, NostrDelivery.verdict(1, 1, 3, true))
        assertNull(NostrDelivery.verdict(1, 1, 3, false, counted = 0, countable = 2))
        assertEquals(NostrDelivery.Companion.Verdict.REFUSED, NostrDelivery.verdict(1, 3, 3, false, counted = 0, countable = 2))
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, NostrDelivery.verdict(2, 2, 3, false, counted = 2, countable = 2))
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, NostrDelivery.verdict(1, 1, 1, false, counted = 1, countable = 1))
        // none of the relays asked listened on: every relay counts, as before
        assertEquals(NostrDelivery.Companion.Verdict.TAKEN, NostrDelivery.verdict(1, 1, 1, false, counted = 0, countable = 0))
        assertFalse(NostrInbox.listened("wss://RELAY.DAMUS.IO./"))
        assertTrue(NostrInbox.listened("wss://relay.primal.net"))
        assertEquals(listOf("wss://relay.primal.net", "wss://relay.minibits.cash"), NostrInbox.LISTEN_RELAYS)
    }

    /** A NOTICE that says no is the relay's refusal at once; one that says something else is not. */
    @Test
    fun aNoticeThatRefusesIsARefusal() {
        assertEquals("the relay said: rate-limited: slow down", NostrDelivery.reading("[\"NOTICE\",\"rate-limited: slow down\"]", "x"))
        assertNull(NostrDelivery.reading("[\"NOTICE\",\"welcome\"]", "x"))
        send(profile("wss://one.example"))
        relays.sockets[0].listener.text("[\"NOTICE\",\"blocked: not on this relay\"]")
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(mapOf("wss://one.example" to "the relay said: blocked: not on this relay"), sent.outcome.refused)
    }

    @Test
    fun aRelayFinishesOnceWhateverRaces() {
        send(profile("wss://one.example", "wss://two.example"))
        val id = wrapId(relays.sockets[0])
        val one = relays.sockets[0]
        one.listener.text("[\"OK\",\"$id\",true,\"\"]")
        // then it fails, says OK again, and its timer fires: none of it counts twice
        one.listener.ended("The network connection was lost.")
        one.listener.text("[\"OK\",\"$id\",true,\"\"]")
        relays.runTimers()
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(listOf("wss://one.example"), sent.outcome.accepted)
        assertEquals(mapOf("wss://two.example" to "no answer in time"), sent.outcome.refused)
    }

    @Test
    fun aSilentRelayTimesOutAndAFailedOneSaysWhy() {
        send(profile("wss://one.example", "wss://two.example"))
        relays.sockets[1].listener.ended("the relay answered 503")
        assertNull(result)
        relays.runTimers()
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(emptyList<String>(), sent.outcome.accepted)
        assertEquals(mapOf("wss://two.example" to "the relay answered 503", "wss://one.example" to "no answer in time"), sent.outcome.refused)
    }

    @Test
    fun noRelayOpensWithoutTorAndNothingIsSent() {
        relays.refuse = true
        send(profile("wss://one.example"))
        val sent = result as NostrDelivery.Result.Sent
        assertEquals(mapOf("wss://one.example" to Route.REFUSAL), sent.outcome.refused)
        assertTrue(relays.timers.isEmpty())
    }

    @Test
    fun aRequestNamingNoRelayGoesToTheFallbacks() {
        send(profile())
        assertEquals(NostrDelivery.FALLBACK_RELAYS, relays.sockets.map { it.url })
    }

    @Test
    fun anAddressThatDoesNotReadIsAFailureWithNothingSent() {
        send("nprofile1qqqqqq")
        assertEquals(NostrCrypto.Failure.Kind.BAD_PEER, (result as NostrDelivery.Result.Failed).failure.kind)
        result = null
        // a profile whose relays are none Foxy will use
        send(profile("ws://plain.example", "https://web.example"))
        assertEquals(NostrCrypto.Failure.Kind.BAD_PEER, (result as NostrDelivery.Result.Failed).failure.kind)
        assertTrue(relays.sockets.isEmpty())
    }

    @Test
    fun aSocketThatWillNotTakeTheEventIsRefusedAtOnce() {
        relays.refuse = false
        val d = NostrDelivery({ url, circuit, listener -> relays.connect(url, circuit, listener)?.also { (it as FakeRelays.Relay).takes = false } },
            relays.main, relays.after)
        var got: NostrDelivery.Result? = null
        d.send(payment, profile("wss://one.example"), null) { got = it }
        assertEquals(mapOf("wss://one.example" to "the relay connection closed"), (got as NostrDelivery.Result.Sent).outcome.refused)
    }

    @Test
    fun theWrapsTimesAreBackdatedButNeverInTheFuture() {
        val before = NostrEvent.now()
        send(profile("wss://one.example"))
        val wrap = NostrEvent.fromJson((Json.parse(relays.sockets[0].sent[0]) as List<Any?>)[1])
        assertNotNull(wrap)
        assertTrue(wrap!!.createdAt <= NostrEvent.now())
        assertTrue(wrap.createdAt >= before - NostrEvent.BACKDATING_S)
        assertTrue("the rumor keeps the real time", opened(relays.sockets[0]).createdAt >= before)
    }
}
