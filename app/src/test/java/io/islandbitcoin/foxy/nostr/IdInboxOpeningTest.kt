package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.keychain.CashuID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        // the same wrap from two relays before either is opened: both go to be opened, one is handed on
        box.took(relayMessage(wrap, sub))
        box.took(relayMessage(wrap, sub))
        assertEquals("nothing is opened where the line was read", emptyList<String>(), got)
        assertEquals(2, waiting.size)
        waiting.toList().forEach { it.run() }
        waiting.clear()
        assertEquals(listOf("{\"day\":1}"), got)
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
