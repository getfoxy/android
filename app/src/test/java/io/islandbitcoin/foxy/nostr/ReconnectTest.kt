package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Build 4, connections that drop (neon audit REL-CONN-03; NostrInbox.swift `reconnects`, B4ConnNostrTests): a request's
 * inbox asks a relay that went again, on a circuit of its own, with the same REQ; a CLOSED lets the relay go; an
 * every-relay look ends though one relay never does.
 */
@Suppress("UNCHECKED_CAST")
class ReconnectTest {
    private val relays = FakeRelays()

    private fun sub(socket: FakeRelays.Relay): String = (Json.parse(socket.sent[0]) as List<Any?>)[1] as String

    @Test
    fun aRequestsInboxAsksARelayAgainAfterItGoes() {
        val inbox = NostrInbox({}, relays.connect, relays.main, relays.after, Random(7)) { 1_700_000_000 }
        var ok: Boolean? = null
        inbox.open { ok = it }
        relays.sockets.toList().forEach { it.listener.opened() }
        assertEquals(true, ok)
        val first = relays.sockets[0]
        val ask = first.sent[0]
        first.listener.ended("The network connection was lost.")
        assertEquals("asked again only after a wait", NostrInbox.RELAYS.size, relays.sockets.size)
        val wait = relays.timers.single()
        assertTrue(wait.first in 1_000L..NostrInbox.RECONNECT_BASE_MS)
        relays.runTimers()
        val again = relays.sockets.last()
        assertEquals(first.url, again.url)
        assertEquals("the same REQ", ask, again.sent[0])
        assertTrue("a circuit of its own", relays.sockets.map { it.circuit }.toSet().size == relays.sockets.size)
        assertEquals(1, inbox.reconnected)
        // a CLOSED for its REQ: let go, closed, and asked again
        again.listener.opened()
        inbox.took("[\"CLOSED\",\"${sub(again)}\",\"rate-limited: slow down\"]", NostrInbox.RELAYS.indexOf(first.url))
        assertTrue(again.closed)
        relays.runTimers()
        assertEquals(2, inbox.reconnected)
        // closed: nothing asked again
        inbox.close()
        relays.sockets.last().listener.ended("gone")
        relays.runTimers()
        assertEquals(2, inbox.reconnected)
    }

    @Test
    fun anInboxWithNoClockDoesNotAskAgain() {
        val inbox = NostrInbox({}, relays.connect, relays.main) { 1_700_000_000 }
        inbox.open {}
        val n = relays.sockets.size
        relays.sockets.forEach { it.listener.opened() }
        relays.sockets[0].listener.ended("gone")
        relays.runTimers()
        assertEquals(n, relays.sockets.size)
    }

    @Test
    fun theWaitIsAtRandomAndCapped() {
        val r = Random(1)
        for (tries in 0..4) repeat(20) {
            val ms = NostrInbox.reconnectWaitMs(tries, r)
            assertTrue(ms >= 1_000L && ms <= minOf(NostrInbox.RECONNECT_MOST_MS, NostrInbox.RECONNECT_BASE_MS shl minOf(tries, 6)).coerceAtLeast(1_000L))
        }
        assertTrue((0 until 50).map { NostrInbox.reconnectWaitMs(4, r) / 1000 }.toSet().size > 5)
        // L3: five failures in a row and it waits five to ten minutes
        repeat(20) { assertTrue(NostrInbox.reconnectWaitMs(5, r) in NostrInbox.LONG_WAIT_MS) }
    }

    /** An every-relay look that reports its end: a relay that never ends its REQ is let go at its deadline, one that CLOSEs
     *  it at once, and the end comes from the other. */
    @Test
    fun anEveryRelayLookEndsThoughOneRelayNeverDoes() {
        val look = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000)), "test any", everyRelay = true,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        var ended = false
        look.onEnded = { ended = true }
        look.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = look.asks[0].subscription
        look.took("[\"EOSE\",\"$sub\"]", 0)
        look.took("[\"CLOSED\",\"$sub\",\"error: shutting down\"]", 1)
        assertTrue(relays.sockets[1].closed)
        assertEquals(false, ended)
        // the third says nothing: its deadline
        relays.runTimers()
        assertTrue("the look never ended: one relay held it", ended)
        assertTrue(relays.sockets[2].closed)
        // M2: but not whole: two relays were let go before their end, and what they hold was not read
        assertTrue("a look with relays let go read as whole", look.endedShort)
        assertEquals(1, io.islandbitcoin.foxy.bridge.CashuIdBridge.copiesCut(0, look.endedShort, look.asks.size))
    }

    /** M2: a look every relay ended is whole. */
    @Test
    fun aLookEveryRelayEndedIsWhole() {
        val look = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000)), "test any", everyRelay = true,
            onPayment = {}, connect = relays.connect, main = relays.main, after = relays.after)!!
        var ended = false
        look.onEnded = { ended = true }
        look.open {}
        relays.sockets.forEach { it.listener.opened() }
        val sub = look.asks[0].subscription
        for (place in relays.sockets.indices) look.took("[\"EOSE\",\"$sub\"]", place)
        assertTrue(ended)
        assertEquals(false, look.endedShort)
    }

    /** M3: a relay that answers EOSE and then CLOSED, over and over, waits longer each time, and minutes once it has done
     *  it five times; L3: so does one that always fails. */
    @Test
    fun aRelayThatEndsAndClosesOverAndOverWaitsLongerEachTime() {
        val inbox = NostrInbox({}, relays.connect, relays.main, relays.after, Random(3)) { 1_700_000_000 }
        inbox.open {}
        relays.sockets.toList().forEach { it.listener.opened() }
        val place = 0
        val url = relays.sockets[0].url
        val waits = mutableListOf<Long>()
        repeat(7) {
            val s = relays.sockets.last { it.url == url }
            s.listener.opened()
            inbox.took("[\"EOSE\",\"${sub(s)}\"]", place)
            inbox.took("[\"CLOSED\",\"${sub(s)}\",\"rate-limited\"]", place)
            val t = relays.timers.single()
            waits.add(t.first)
            relays.runTimers()
        }
        assertTrue("still asked again within seconds: $waits", waits.drop(5).all { it >= 300_000L })
        inbox.close()
    }

    /**
     * iOS 3da10900, B4-H04 (B4ConnNostrTests.testAnInboxWhoseRelaysAllWentStillWaitsWithItsKey): an inbox whose every relay
     * went is in its wait, not closed. It says so ([NostrInbox.waitsForARelay], what the bridge reuses rather than closing
     * it), its nprofile is the same and its key unwiped, and the route coming back asks each relay again at once.
     */
    @Test
    fun anInboxWhoseRelaysAllWentStillWaitsWithItsKey() {
        val inbox = NostrInbox({}, relays.connect, relays.main, relays.after, Random(11)) { 1_700_000_000 }
        assertFalse("not before its open answered", inbox.waitsForARelay)
        var ok: Boolean? = null
        inbox.open { ok = it }
        assertFalse("not while its open waits on its relays", inbox.waitsForARelay)
        relays.sockets.toList().forEach { it.listener.opened() }
        assertEquals(true, ok)
        val handed = inbox.nprofile!!
        val first = relays.sockets.size
        relays.sockets.toList().forEach { it.listener.ended("The network connection was lost.") }
        assertFalse("no relay listens", inbox.isOpen)
        assertTrue("but it waits to ask again, its code out", inbox.waitsForARelay)
        assertEquals("the same key", handed, inbox.nprofile)
        inbox.routeCameBack()
        assertEquals("each relay asked again at once", first * 2, relays.sockets.size)
        // the waits from before ask nothing more when they run
        relays.runTimers()
        assertEquals(first * 2, relays.sockets.size)
        inbox.close()
        assertFalse(inbox.waitsForARelay)
    }

    /** An inbox that does not ask again (no clock) never waits for a relay: its key is replaced, as on iOS. */
    @Test
    fun anInboxThatDoesNotAskAgainNeverWaitsForARelay() {
        val inbox = NostrInbox({}, relays.connect, relays.main) { 1_700_000_000 }
        inbox.open {}
        relays.sockets.toList().forEach { it.listener.opened() }
        relays.sockets.toList().forEach { it.listener.ended("gone") }
        assertFalse(inbox.isOpen)
        assertFalse(inbox.waitsForARelay)
        inbox.close()
    }

    /** An open no relay took (every one refused) never waits for a relay: nothing was named, so the key may go. */
    @Test
    fun anOpenEveryRelayRefusedNeverWaitsForARelay() {
        val inbox = NostrInbox({}, relays.connect, relays.main, relays.after, Random(13)) { 1_700_000_000 }
        var ok: Boolean? = null
        inbox.open { ok = it }
        relays.sockets.toList().forEach { it.listener.ended("refused") }
        assertEquals(false, ok)
        assertFalse(inbox.waitsForARelay)
        inbox.close()
    }

    /** R2-L1: a relay in its long wait is asked at once when the route opens, its tries from the first. */
    @Test
    fun theRouteOpeningAsksAWaitingRelayAtOnce() {
        val inbox = NostrInbox({}, relays.connect, relays.main, relays.after, Random(5)) { 1_700_000_000 }
        inbox.open {}
        relays.sockets.toList().forEach { it.listener.opened() }
        val url = relays.sockets[0].url
        // the route goes: every dial is refused, and the tries climb into the long wait
        relays.refuse = true
        relays.sockets[0].listener.ended("gone")
        var guard = 0
        while (relays.timers.single().first < 300_000L && guard++ < 20) relays.runTimers()
        assertTrue("never reached the long wait", relays.timers.single().first >= 300_000L)
        val before = relays.sockets.count { it.url == url }
        // the route opens: asked at once
        relays.refuse = false
        NostrInbox.routeOpened()
        assertEquals("not asked when the route opened", before + 1, relays.sockets.count { it.url == url })
        // and the old long wait asks nothing more when it runs
        relays.runTimers()
        assertEquals(before + 1, relays.sockets.count { it.url == url })
        inbox.close()
        NostrInbox.routeOpened()
        assertEquals(before + 1, relays.sockets.count { it.url == url })
    }
}
