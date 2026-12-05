package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.Inbox
import io.islandbitcoin.foxy.network.InboxAnswer
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.nostr.Bech32
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.NostrAddress
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrDelivery
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.nostr.NostrInbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * The Nostr half of FoxyBridge+Delivery.swift (ENG-677), through the bridge's
 * own `onMessage`: the `nostr` field of `inboxOpen`, the key kept while it
 * listens and replaced when it does not, a payment over Nostr pushed as
 * `_requestPaid(body, "")` with nothing waiting in [InboxAnswers], the key ended
 * by `inboxClose` and by Foxy being put away (and none made while it is), and
 * `nostrSend`'s answers and refusals, iOS's words.
 */
class DeliveryNostrTest {
    /** An onion inbox that opens at once, as DeliveryBridgeTest's do. */
    private class OpenInbox(override var note: String, n: Int) : Inbox {
        override val url: String = "http://" + "a".repeat(54) + ('a' + n) + "d.onion/" + "%032x".format(n)
        var closed = false
        override val isOpen: Boolean get() = !closed

        override fun open(done: (String?) -> Unit) = done(url)

        override fun close() {
            closed = true
        }
    }

    /**
     * A Nostr key that listens when told, behaving as [NostrInbox] does: open
     * only once a relay listens, and a closed key's open never answered.
     */
    inner class StubNostr(val onPayment: (String) -> Unit) : NostrAddress {
        val pubkey: ByteArray = NostrCrypto.publicKey(NostrCrypto.newKey())
        var opened: ((Boolean) -> Unit)? = null
        var listening = false
        var closed = false
        override val nprofile: String? get() = if (closed) null else Bech32.nprofile(pubkey, NostrInbox.RELAYS.take(4))
        // open only once a relay listens, as NostrInbox now is (FOXY-HIGH-21)
        override val isOpen: Boolean get() = !closed && listening

        override fun open(done: (Boolean) -> Unit) {
            opened = done
            if (autoListen) listen(true)
        }

        fun listen(ok: Boolean) {
            // the real inbox never answers a closed key (NostrInbox.open's report; NostrInbox.swift too)
            if (closed) return
            val done = opened ?: error("never opened")
            opened = null
            listening = ok
            done(ok)
        }

        override fun close() {
            closed = true
            listening = false
            // the real inbox answers an open still waiting no, as it closes (audit 2026-11-23); RT-AND3 runs it at once
            if (answerOnClose) opened?.let { opened = null; it(false) }
        }
    }

    private val inboxes = mutableListOf<OpenInbox>()
    /** What the bridge asked to run later (DeliveryEnvironment.after), in order. */
    private val afters = mutableListOf<Pair<Long, () -> Unit>>()
    private val keys = mutableListOf<StubNostr>()
    private var autoListen = true
    private var answerOnClose = false
    private val sends = mutableListOf<Pair<String, String>>()
    private val relaysGiven = mutableListOf<List<String>>()
    private var sendAnswer: NostrDelivery.Result =
        NostrDelivery.Result.Sent(NostrDelivery.Outcome(listOf("wss://a.example", "wss://b.example"), mapOf("wss://c.example" to "blocked: no")))

    /** Each send's `ecashId` as the bridge read it. */
    private val ecashIds = ArrayList<Boolean>()

    /** The Tor daemon's generation: one more is a relaunch, which takes every address with the old one. */
    private var generation = 0

    private val env = DeliveryEnvironment(
        torRunning = { true },
        daemonGeneration = { generation },
        newInbox = { note, _: (String, InboxAnswer) -> Unit -> OpenInbox(note, inboxes.size).also { inboxes.add(it) } },
        post = { _, _, _, _, done -> done(OnionPost.Result.Failed(OnionPost.Failure.NoTor)) },
        after = { ms, r -> afters.add(ms to r) },
        newNostrInbox = { onPayment -> StubNostr(onPayment).also { keys.add(it) } },
        nostrSend = { payload, target, relays, ecash, done ->
            sends.add(payload to target)
            ecashIds.add(ecash)
            relaysGiven.add(relays)
            done(sendAnswer)
        },
    )

    private val host = FakeHost()
    private val dir = TestSupport.tempDir("delivery-nostr")
    private val seeds = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val bridge = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = env)

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    private fun reply(id: String) = replies().last { it.first == id }

    @Suppress("UNCHECKED_CAST")
    private fun opened(id: String): Map<String, String> = Json.parse(reply(id).second!!) as Map<String, String>

    private fun paid(): List<List<String>> = host.evaluated.filter { it.contains("._requestPaid(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        Json.parse("[" + js.substringAfterLast("._requestPaid(").removeSuffix(")") + "]") as List<String>
    }

    // MARK: inboxOpen's nostr

    @Test
    fun inboxOpenAnswersTheOnionAndANostrKeyMadeForTheRequest() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        val got = opened("o1")
        assertEquals(setOf("onion", "nostr"), got.keys)
        assertEquals(inboxes[0].url, got["onion"])
        assertEquals(keys[0].nprofile, got["nostr"])
        val read = Bech32.nprofile(got["nostr"]!!)!!
        assertTrue(read.pubkey.contentEquals(keys[0].pubkey))
        assertEquals(NostrDelivery.FALLBACK_RELAYS.take(4), read.relays)
        // the exact JSON: onion first, then nostr, as iOS joins them
        assertEquals("{\"onion\":\"${inboxes[0].url}\",\"nostr\":\"${keys[0].nprofile}\"}", reply("o1").second)
    }

    @Test
    fun theKeyIsKeptWhileItListensAndReplacedWhenItDoesNot() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        send("""{"action":"inboxOpen","id":"o2"}""")
        assertEquals("the same key while it listens", opened("o1")["nostr"], opened("o2")["nostr"])
        assertEquals(1, keys.size)
        // its relays stopped listening, and it does not ask them again (a stub: waitsForARelay is false): a fresh key, the old one closed
        keys[0].listening = false
        send("""{"action":"inboxOpen","id":"o3"}""")
        assertEquals(2, keys.size)
        assertTrue(keys[0].closed)
        assertNotEquals(opened("o1")["nostr"], opened("o3")["nostr"])
        assertEquals(keys[1].nprofile, opened("o3")["nostr"])
    }

    @Test
    fun noRelayWouldListenAndTheRequestGoesWithTheOnionAlone() {
        autoListen = false
        send("""{"action":"inboxOpen","id":"o1"}""")
        assertTrue("not answered until the relays have", replies().none { it.first == "o1" })
        keys[0].listen(false)
        assertEquals(mapOf("onion" to inboxes[0].url), opened("o1"))
        assertTrue("a key nobody listens on is thrown away", keys[0].closed)
        // and the next ask makes another rather than naming it
        autoListen = true
        send("""{"action":"inboxOpen","id":"o2"}""")
        assertEquals(2, keys.size)
        assertEquals(keys[1].nprofile, opened("o2")["nostr"])
    }

    /**
     * FOXY-HIGH-21, REL-CONN-26: a second ask while the key waits on its relays waits for that open's answer. It never
     * names a key no relay has taken yet (one every relay then refused is zeroed while its QR is up), and never makes a
     * second key.
     */
    @Test
    fun aSecondAskWhileTheKeyWaitsOnItsRelaysWaitsForThatOpensAnswer() {
        autoListen = false
        send("""{"action":"inboxOpen","id":"o1"}""")
        // the page's 25 s ran out before the relays answered, and it asks again
        send("""{"action":"inboxOpen","id":"o2"}""")
        assertEquals("no second key", 1, keys.size)
        assertFalse(keys[0].closed)
        assertTrue("neither is answered before a relay listens", replies().none { it.first == "o1" || it.first == "o2" })
        keys[0].listen(true)
        assertEquals("both answered with the one key", keys[0].nprofile, opened("o1")["nostr"])
        assertEquals(keys[0].nprofile, opened("o2")["nostr"])
    }

    @Test
    fun aKeyEveryRelayRefusedIsNamedToNoAskWaitingOnIt() {
        autoListen = false
        send("""{"action":"inboxOpen","id":"o1"}""")
        send("""{"action":"inboxOpen","id":"o2"}""")
        keys[0].listen(false)
        assertTrue(keys[0].closed)
        for (id in listOf("o1", "o2")) {
            assertNull("$id: no dead key named", opened(id)["nostr"])
            assertNotEquals(null, opened(id)["onion"])
        }
    }

    /**
     * The onion an answer names is still the one the request is paid to: one replaced while the Nostr key waited on its
     * relays (here a Tor relaunch and a second ask) is answered as no onion, never handed to the page (iOS 9274f963, red team
     * 2026-11-23).
     */
    @Test
    fun anOnionReplacedWhileNostrOpenedIsNeverHandedToThePage() {
        autoListen = false
        send("""{"action":"inboxOpen","id":"o1"}""")
        assertTrue(replies().none { it.first == "o1" })
        generation += 1
        send("""{"action":"inboxOpen","id":"o2"}""")
        assertEquals("a new onion for the new daemon", 2, inboxes.size)
        assertTrue(inboxes[0].closed)
        keys[0].listen(true)
        // the second ask waited for the key's open (FOXY-HIGH-21), and names its own onion
        assertEquals(inboxes[1].url, opened("o2")["onion"])
        assertEquals("the first ask, its onion gone, is told there is none", Triple("o1", null, DeliveryBridge.NO_ONION), reply("o1"))
        assertTrue("the dead onion named nowhere", host.evaluated.none { it.contains(inboxes[0].url) })
    }

    /**
     * RT-AND3: Foxy put away while the Nostr key waits on its relays. Closing the key answers its open at once, while the
     * onion was still open and still the one on screen; the answer named that onion, which the put-away closed a moment
     * later. Put away is now answered as no onion, and the onion is closed before the key.
     */
    @Test
    fun anOnionClosedByAPutAwayWhileNostrOpenedIsNeverHandedToThePage() {
        autoListen = false
        answerOnClose = true
        send("""{"action":"inboxOpen","id":"o1"}""")
        assertTrue(replies().none { it.first == "o1" })
        bridge.letGo()
        assertTrue(inboxes[0].closed)
        assertEquals("put away: told there is none", Triple("o1", null, DeliveryBridge.NO_ONION), reply("o1"))
        assertTrue("the dead onion named nowhere", host.evaluated.none { it.contains(inboxes[0].url) })
    }

    @Test
    fun aKeyThatCannotBeMadeLeavesTheOnionAlone() {
        val failing = DeliveryEnvironment(
            torRunning = { true },
            newInbox = { note, _ -> OpenInbox(note, 0) },
            post = { _, _, _, _, _ -> },
            after = { _, _ -> },
            newNostrInbox = { throw NostrCrypto.Failure(NostrCrypto.Failure.Kind.PLATFORM) },
        )
        val b = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = failing)
        b.onMessage("""{"action":"inboxOpen","id":"f1"}""", true, FoxyBridge.ORIGIN)
        assertEquals(setOf("onion"), opened("f1").keys)
    }

    // MARK: a payment over Nostr

    @Test
    fun aNostrPaymentIsPushedWithAnEmptyAnswerIdAndNothingWaitsOnIt() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        val payment = """{"id":"74134073","mint":"https://mint.test/Bitcoin","unit":"sat","proofs":[]}"""
        keys[0].onPayment(payment)
        assertEquals(listOf(listOf(payment, "")), paid())
        assertTrue("the exact push", host.evaluated.any {
            it == "window.FoxyWallet && window.FoxyWallet._requestPaid && window.FoxyWallet._requestPaid(" + Json.quote(payment) + ", \"\")"
        })
        // the page answers it as it answers every payment; nobody is waiting, as on iOS
        send("""{"action":"inboxAnswer","id":"a1","answer":"","status":200,"text":""}""")
        assertEquals(Triple("a1", null, InboxAnswers.NO_PAYMENT_WAITING), reply("a1"))
    }

    /** The whole receiving path with the real inbox: a wrap from a relay reaches the page. */
    @Test
    fun aRealInboxCarriesAWrapFromARelayToThePage() {
        val relays = FakeRelays()
        var inbox: NostrInbox? = null
        val real = DeliveryEnvironment(
            torRunning = { true },
            newInbox = { note, _ -> OpenInbox(note, 0) },
            post = { _, _, _, _, _ -> },
            after = { _, _ -> },
            newNostrInbox = { onPayment -> NostrInbox(onPayment, relays.connect, relays.main).also { inbox = it } },
        )
        val b = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = real)
        b.onMessage("""{"action":"inboxOpen","id":"r1"}""", true, FoxyBridge.ORIGIN)
        assertTrue("waiting on the relays", replies().none { it.first == "r1" })
        relays.sockets[0].listener.opened()
        val nprofile = opened("r1")["nostr"]!!
        val pubkey = Bech32.nprofile(nprofile)!!.pubkey
        // a payer wraps a payment for the key the request named, and a relay hands it over
        val payment = """{"id":"8c0e1f22","mint":"https://mint.test","unit":"sat","proofs":[]}"""
        val line = "[\"EVENT\",\"${inbox!!.subscription}\"," + NostrEvent.json(NostrEvent.giftWrapped(payment, pubkey)) + "]"
        relays.sockets[0].listener.text(line)
        relays.sockets[2].listener.text(line)
        assertEquals("once, though two relays sent it", listOf(listOf(payment, "")), paid())
        // the request ends: the key and every socket with it
        b.onMessage("""{"action":"inboxClose","id":"r2","hold":0}""", true, FoxyBridge.ORIGIN)
        assertTrue(relays.sockets.all { it.closed })
        assertNull(inbox!!.nprofile)
    }

    /**
     * A slow link, through the real inbox: the page asks again (and again)
     * before any relay is up. Every ask is answered, all with the one key, and
     * only the first key's three sockets (one per relay) are ever opened.
     */
    @Test
    fun retriesBeforeAnyRelayListensAreAllAnsweredWithTheOneRealKey() {
        val relays = FakeRelays()
        val made = mutableListOf<NostrInbox>()
        val real = DeliveryEnvironment(
            torRunning = { true },
            newInbox = { note, _ -> OpenInbox(note, 0) },
            post = { _, _, _, _, _ -> },
            after = { _, _ -> },
            newNostrInbox = { onPayment -> NostrInbox(onPayment, relays.connect, relays.main).also { made.add(it) } },
        )
        val b = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = real)
        b.onMessage("""{"action":"inboxOpen","id":"r1"}""", true, FoxyBridge.ORIGIN)
        assertTrue("waiting on the relays", replies().none { it.first == "r1" })
        b.onMessage("""{"action":"inboxOpen","id":"r2"}""", true, FoxyBridge.ORIGIN)
        b.onMessage("""{"action":"inboxOpen","id":"r3"}""", true, FoxyBridge.ORIGIN)
        assertEquals("one key", 1, made.size)
        assertEquals("three sockets, one per relay, never torn down and remade", 3, relays.sockets.size)
        assertTrue(relays.sockets.none { it.closed })
        assertTrue("none answered before a relay listens (FOXY-HIGH-21)", replies().none { it.first in setOf("r1", "r2", "r3") })
        relays.sockets[1].listener.opened()
        // (one relay named since iOS Build 30: the one listening, NostrInbox.hintRelay)
        val nprofile = made[0].nprofile!!
        for (id in listOf("r1", "r2", "r3")) assertEquals("$id answered with the one key", nprofile, opened(id)["nostr"])
        assertEquals(3, relays.sockets.size)
    }

    /** The real inbox, asking its relays again ([NostrInbox]'s `after`), behind the bridge: what the phone wires. */
    private inner class Reconnecting {
        val relays = FakeRelays()
        val made = mutableListOf<NostrInbox>()
        val holds = mutableListOf<Pair<Long, () -> Unit>>()
        val bridge = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = DeliveryEnvironment(
            torRunning = { true },
            newInbox = { note, _ -> OpenInbox(note, 0) },
            post = { _, _, _, _, _ -> },
            after = { ms, r -> holds.add(ms to r) },
            newNostrInbox = { onPayment -> NostrInbox(onPayment, relays.connect, relays.main, relays.after).also { made.add(it) } },
        ))

        fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

        /** A request whose key every relay listened on, then every relay went (the network lost, a handoff): each in its wait. */
        fun everyRelayGoneAfterListening(): String {
            send("""{"action":"inboxOpen","id":"r1"}""")
            relays.sockets.toList().forEach { it.listener.opened() }
            val named = opened("r1")["nostr"]!!
            relays.sockets.toList().forEach { it.listener.ended("The network connection was lost.") }
            assertFalse("no relay listens", made.single().isOpen)
            assertTrue("each relay waits to be asked again", relays.timers.size == relays.sockets.size)
            return named
        }

        /** A payer of another wallet paid [nprofile] over Nostr: a relay back hands the wrap over on `socket`. */
        fun wrapArrives(nprofile: String, socket: FakeRelays.Relay, payment: String) {
            val pubkey = Bech32.nprofile(nprofile)!!.pubkey
            socket.listener.opened()
            socket.listener.text("[\"EVENT\",\"${made[0].subscription}\"," + NostrEvent.json(NostrEvent.giftWrapped(payment, pubkey)) + "]")
        }
    }

    /**
     * iOS 3da10900, B4-H04: a key whose relays are all in their wait to be asked again is the request's key still. A new
     * request in those seconds (a new amount, SAT/USD, a split share, a tap offer) named a fresh key and wiped this one,
     * though the earlier code names it, and a payment sent to it was stranded at the relays. Now it is named again, its
     * relays asked again at once, and the payment sent to it reaches the page.
     */
    @Test
    fun aKeyWhoseRelaysAreAllInTheirWaitIsNamedAgainAndNeverWiped() {
        val r = Reconnecting()
        val named = r.everyRelayGoneAfterListening()
        val n = r.relays.sockets.size
        r.send("""{"action":"inboxOpen","id":"r2"}""")
        assertEquals("a second key made, the first wiped", 1, r.made.size)
        assertTrue("the first key wiped", r.made[0].nprofile != null)
        assertEquals("the same key named again", named, opened("r2")["nostr"])
        assertEquals("each relay asked again at once, not after its wait", 2 * n, r.relays.sockets.size)
        val payment = """{"id":"4b1d9a07","mint":"https://mint.test","unit":"sat","proofs":[]}"""
        r.wrapArrives(named, r.relays.sockets.last(), payment)
        assertEquals("the payment sent to the first code is received", listOf(listOf(payment, "")), paid())
    }

    /** B4-H04 at the close: a key in its wait when the request closes listens through the hold (REL-CONN-27) as a live one does. */
    @Test
    fun aKeyInItsWaitWhenTheRequestClosesListensThroughTheHold() {
        val r = Reconnecting()
        val named = r.everyRelayGoneAfterListening()
        r.send("""{"action":"inboxClose","id":"c1","hold":60}""")
        assertTrue("wiped at the close, its code still out", r.made[0].nprofile != null)
        // a relay back in the hold hands over what was sent to the key
        r.relays.runTimers()
        val payment = """{"id":"7e22c0f1","mint":"https://mint.test","unit":"sat","proofs":[]}"""
        r.wrapArrives(named, r.relays.sockets.last(), payment)
        assertEquals(listOf(listOf(payment, "")), paid())
        r.holds.filter { it.first == 60_000L }.forEach { it.second() }
        assertNull("the key dies once the hold is over", r.made[0].nprofile)
    }

    // MARK: the key's end

    /** REL-CONN-27: the key listens through the hold (a payer of another wallet publishes and walks away), then ends. */
    @Test
    fun inboxCloseKeepsTheKeyListeningForTheHoldThenEndsIt() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        send("""{"action":"inboxClose","id":"c1","hold":30}""")
        assertEquals(Triple("c1", "ok", null), reply("c1"))
        assertFalse("still listening through the hold", keys[0].closed)
        // a payment in the hold still reaches the page
        keys[0].onPayment("{\"id\":\"late\"}")
        assertEquals(listOf(listOf("{\"id\":\"late\"}", "")), paid())
        // the hold's end: every later run the close asked for (the onion's too)
        val hold = afters.filter { it.first == 30_000L }
        assertTrue(hold.isNotEmpty())
        hold.forEach { it.second() }
        assertTrue("the key dies once the hold is over", keys[0].closed)
    }

    @Test
    fun inboxCloseWithNoHoldEndsTheKeyAtOnce() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        send("""{"action":"inboxClose","id":"c1"}""")
        assertTrue(keys[0].closed)
    }

    @Test
    fun theKeysKeptForTheirHoldAreBoundedAndEndWhenFoxyIsPutAway() {
        repeat(DeliveryBridge.MOST_NOSTR_RETIRING + 2) { n ->
            send("""{"action":"inboxOpen","id":"o$n"}""")
            send("""{"action":"inboxClose","id":"c$n","hold":60}""")
        }
        val open = keys.filter { !it.closed }
        assertEquals("at most MOST_NOSTR_RETIRING kept, the oldest ended first", DeliveryBridge.MOST_NOSTR_RETIRING, open.size)
        assertEquals(keys.takeLast(DeliveryBridge.MOST_NOSTR_RETIRING), open)
        bridge.letGo()
        assertTrue("put away, every key ends", keys.all { it.closed })
    }

    @Test
    fun putAwayTheKeyEndsAndNoneIsMadeUntilFoxyIsBack() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        bridge.letGo()
        assertTrue(keys[0].closed)
        send("""{"action":"inboxOpen","id":"o2"}""")
        assertEquals(Triple("o2", null, DeliveryBridge.NO_ONION), reply("o2"))
        assertEquals("nothing made while put away", 1, keys.size)
        bridge.cameBack()
        send("""{"action":"inboxOpen","id":"o3"}""")
        assertEquals(2, keys.size)
        assertEquals(keys[1].nprofile, opened("o3")["nostr"])
    }

    @Test
    fun aKeyClosedByFoxyBeingPutAwayIsNeverNamed() {
        autoListen = false
        send("""{"action":"inboxOpen","id":"o1"}""")
        bridge.letGo()
        assertTrue(keys[0].closed)
        // its relays answering now reach nothing: a closed key's open is never answered, here or on iOS
        keys[0].listen(true)
        assertTrue(keys[0].closed)
        assertTrue("o1 is left to the page's own timeout", replies().none { it.first == "o1" })
        assertTrue("no Nostr key named anywhere", host.evaluated.none { it.contains("nprofile1") })
    }

    @Test
    fun aPageGoneEndsTheKey() {
        send("""{"action":"inboxOpen","id":"o1"}""")
        bridge.pageGone()
        assertTrue(keys[0].closed)
    }

    // MARK: nostrSend

    /** Keeper 2026-11-26: every relay the request names is sent to, nothing asked; one naming only relays Foxy refuses sends nothing. */
    @Test
    fun nostrSendsRelaysAreTheRequestsWithNothingAsked() {
        val named = listOf("wss://relay.one.example", "wss://relay.two.example")
        val target = io.islandbitcoin.foxy.nostr.Bech32.nprofile(ByteArray(32) { 7 }, named)!!
        send("""{"action":"nostrSend","id":"r1","target":"$target","body":${Json.quote(MESSAGE)}}""")
        assertEquals(listOf(named), relaysGiven)
        val lan = io.islandbitcoin.foxy.nostr.Bech32.nprofile(ByteArray(32) { 7 }, listOf("ws://relay.example.com", "wss://192.168.1.1"))!!
        send("""{"action":"nostrSend","id":"r3","target":"$lan","body":${Json.quote(MESSAGE)}}""")
        assertEquals("nothing handed on", 1, relaysGiven.size)
        assertEquals(DeliveryBridge.NO_RELAY_ALLOWED, reply("r3").third)
        // an address that does not read names none; NostrDelivery refuses it as before
        send("""{"action":"nostrSend","id":"r2","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        assertEquals(emptyList<String>(), relaysGiven.last())
    }

    @Test
    fun nostrSendAnswersHowManyRelaysTookIt() {
        send("""{"action":"nostrSend","id":"s1","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        // the page's text as it wrote it (not rewritten: a drop-off batch is signed over its key order)
        assertEquals(listOf(MESSAGE to "nprofile1abc"), sends)
        assertEquals(Triple("s1", "2", null), reply("s1"))
    }

    /**
     * iOS Build 30 (review 2 of b30/return-speed, M1, M2): `ecashId` true is handed on as a payment to an Ecash ID, anything
     * else as any other; and an answer that names relays which took it but is not taken (none the Ecash ID's inbox reads) is
     * the refusal, so the payer keeps the money.
     */
    @Test
    fun nostrSendHandsOnEcashIdAndRefusesWhatOnlyAnUnreadRelayTook() {
        send("""{"action":"nostrSend","id":"e1","target":"nprofile1abc","body":${Json.quote(MESSAGE)},"ecashId":true}""")
        send("""{"action":"nostrSend","id":"e2","target":"nprofile1abc","body":${Json.quote(MESSAGE)},"ecashId":"yes"}""")
        send("""{"action":"nostrSend","id":"e3","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        assertEquals(listOf(true, false, false), ecashIds)
        sendAnswer = NostrDelivery.Result.Sent(
            NostrDelivery.Outcome(listOf("wss://relay.damus.io"), mapOf("wss://relay.primal.net" to "blocked: no"), NostrDelivery.Companion.Verdict.REFUSED),
        )
        send("""{"action":"nostrSend","id":"e4","target":"nprofile1abc","body":${Json.quote(MESSAGE)},"ecashId":true}""")
        assertEquals(Triple("e4", null, DeliveryBridge.NO_RELAY_TOOK_IT + "blocked: no"), reply("e4"))
    }

    /**
     * RT-X1: a key named twice is refused (the check kept one copy, the raw text carried both); a body that reads once goes
     * exactly as the page wrote it, spacing and all (iOS review of rt2: never rewritten).
     */
    @Test
    fun nostrSendRefusesAKeyTwiceAndSendsThePagesTextUnchanged() {
        val twice = """{"v":2,"type":"foxy-cashu-id","token":"cashuBo2F0gaJhaUgA","pad":"abandon ability","pad":""}"""
        send("""{"action":"nostrSend","id":"d1","target":"nprofile1abc","body":${Json.quote(twice)}}""")
        assertEquals(Triple("d1", null, DeliveryRules.NOT_A_NOSTR_MESSAGE), reply("d1"))
        assertTrue("nothing sent", sends.isEmpty())
        // whitespace between tokens is refused (JSON.stringify writes none: note 3, REVIEW-rt2); an escape inside a string goes as written
        val spaced = "{ \"v\": 2,  \"type\" : \"foxy-cashu-id\",\n \"token\": \"cashuBo2F0gaJhaUgA\" ,\"pad\":\"\\u0030\"}"
        send("""{"action":"nostrSend","id":"d2","target":"nprofile1abc","body":${Json.quote(spaced)}}""")
        assertEquals(Triple("d2", null, DeliveryRules.NOT_A_NOSTR_MESSAGE), reply("d2"))
        assertTrue("nothing sent", sends.isEmpty())
        val escaped = "{\"v\":2,\"type\":\"foxy-cashu-id\",\"token\":\"cashuBo2F0gaJhaUgA\",\"pad\":\"\\u0030\"}"
        send("""{"action":"nostrSend","id":"d2b","target":"nprofile1abc","body":${Json.quote(escaped)}}""")
        assertEquals(listOf(escaped), sends.map { it.first })
        // a drop-off batch, signed over the page's key order (08k doBatchDigest), reaches the relays byte for byte
        val key = "02" + "c".repeat(64)
        val batch = "{\"v\":\"1\",\"type\":\"foxy-dropoff-batch\",\"tag\":\"t1\",\"seq\":3,\"issued\":1790000000,\"state\":\"live\",\"j\":2," +
            "\"mint\":\"https://mint.example\",\"unit\":\"sat\",\"maxPiece\":1000,\"dates\":[[20400,\"$key\",\"$key\"]]," +
            "\"weeks\":[[2914,\"$key\",\"${"d".repeat(64)}\"]],\"sig\":\"${"e".repeat(128)}\"}"
        send("""{"action":"nostrSend","id":"d3","target":"nprofile1abc","body":${Json.quote(batch)}}""")
        assertEquals(batch, sends.last().first)
    }

    @Test
    fun nostrSendWhenNoRelayTookItSaysWhy() {
        sendAnswer = NostrDelivery.Result.Sent(NostrDelivery.Outcome(emptyList(), linkedMapOf("wss://a.example" to "blocked: no", "wss://b.example" to "no answer in time")))
        send("""{"action":"nostrSend","id":"s1","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        assertEquals(Triple("s1", null, "No relay took the payment: blocked: no"), reply("s1"))
        sendAnswer = NostrDelivery.Result.Sent(NostrDelivery.Outcome(emptyList(), emptyMap()))
        send("""{"action":"nostrSend","id":"s2","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        assertEquals(Triple("s2", null, "No relay took the payment: no relay took it"), reply("s2"))
    }

    @Test
    fun nostrSendThatCouldNotWrapIsIosWords() {
        sendAnswer = NostrDelivery.Result.Failed(NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_PEER))
        send("""{"action":"nostrSend","id":"s1","target":"nprofile1abc","body":${Json.quote(MESSAGE)}}""")
        assertEquals(Triple("s1", null, "The payment could not be sent over Nostr."), reply("s1"))
    }

    @Test
    fun nostrSendRefusesNoTargetAndAnEmptyOrTooLargeBody() {
        send("""{"action":"nostrSend","id":"s1","body":"x"}""")
        send("""{"action":"nostrSend","id":"s2","target":"","body":"x"}""")
        send("""{"action":"nostrSend","id":"s3","target":5,"body":"x"}""")
        send("""{"action":"nostrSend","id":"s4","target":"nprofile1abc"}""")
        send("""{"action":"nostrSend","id":"s5","target":"nprofile1abc","body":""}""")
        // half of NIP-44's largest message, in UTF-8 bytes: 32767 goes, 32768 does not, and a two-byte character counts twice
        send("""{"action":"nostrSend","id":"s6","target":"nprofile1abc","body":"${"a".repeat(32768)}"}""")
        send("""{"action":"nostrSend","id":"s7","target":"nprofile1abc","body":"${"é".repeat(16384)}"}""")
        send("""{"action":"nostrSend","id":"s8","target":"nprofile1abc","body":${Json.quote(padded(32767))}}""")
        // since B3-H11 (AND-H12) a body is one of the page's own messages, each key held to its shape
        send("""{"action":"nostrSend","id":"s9","target":"nprofile1abc","body":"${"a".repeat(32767)}"}""")
        send("""{"action":"nostrSend","id":"s10","target":"nprofile1abc","body":"{\"seed\":\"abandon about\"}"}""")
        assertEquals(DeliveryBridge.NO_NOSTR_ADDRESS, reply("s1").third)
        assertEquals(DeliveryBridge.NO_NOSTR_ADDRESS, reply("s2").third)
        assertEquals(DeliveryBridge.NO_NOSTR_ADDRESS, reply("s3").third)
        assertEquals(DeliveryBridge.TOO_LARGE_FOR_NOSTR, reply("s4").third)
        assertEquals(DeliveryBridge.TOO_LARGE_FOR_NOSTR, reply("s5").third)
        assertEquals(DeliveryBridge.TOO_LARGE_FOR_NOSTR, reply("s6").third)
        assertEquals(DeliveryBridge.TOO_LARGE_FOR_NOSTR, reply("s7").third)
        assertEquals(Triple("s8", "2", null), reply("s8"))
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, reply("s9").third)
        assertEquals(DeliveryRules.NOT_A_NOSTR_MESSAGE, reply("s10").third)
        assertEquals("only the page's own message at its very largest was sent", 1, sends.size)
        assertEquals(32767, sends.single().first.toByteArray().size)
    }

    @Test
    fun withNothingWiredNostrSendReachesNoRelayAndInboxOpenHasNoKey() {
        val plain = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false)
        host.evaluated.clear()
        val target = Bech32.nprofile(NostrCrypto.publicKey(NostrCrypto.newKey()), listOf("wss://relay.example"))!!
        plain.onMessage("""{"action":"nostrSend","id":"n1","target":"$target","body":${Json.quote(MESSAGE)}}""", true, FoxyBridge.ORIGIN)
        plain.onMessage("""{"action":"nostrSend","id":"n2","target":"nprofile1bent","body":${Json.quote(MESSAGE)}}""", true, FoxyBridge.ORIGIN)
        assertEquals(Triple("n1", null, "No relay took the payment: " + Route.REFUSAL), reply("n1"))
        assertEquals(Triple("n2", null, DeliveryBridge.NOSTR_FAILED), reply("n2"))
    }

    private companion object {
        /** One of the page's own Nostr messages (an Ecash ID payment), as 08e-cashu-id.js makes it. */
        const val MESSAGE = """{"v":2,"type":"foxy-cashu-id","token":"cashuBo2F0gaJhaUgA","pad":""}"""

        /** [MESSAGE] filled with its filler to `size` bytes. */
        fun padded(size: Int): String = MESSAGE.replace("\"pad\":\"\"", "\"pad\":\"" + "0".repeat(size - MESSAGE.length) + "\"")
    }
}
