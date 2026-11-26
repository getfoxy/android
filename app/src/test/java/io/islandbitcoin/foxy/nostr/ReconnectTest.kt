package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.Assert.assertEquals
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
        for (tries in 0..9) repeat(20) {
            val ms = NostrInbox.reconnectWaitMs(tries, r)
            assertTrue(ms >= 1_000L && ms <= minOf(NostrInbox.RECONNECT_MOST_MS, NostrInbox.RECONNECT_BASE_MS shl minOf(tries, 6)).coerceAtLeast(1_000L))
        }
        assertTrue((0 until 50).map { NostrInbox.reconnectWaitMs(6, r) / 1000 }.toSet().size > 5)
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
    }
}
