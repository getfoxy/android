package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.keychain.Bytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Cashu Card's boxes on the bridge (FoxyBridge+CardMail.swift, iOS b18/delivery): what a look may ask, the answer it
 * gives with the REQs a counted relay cut short, and a second look or Foxy put away ending the first.
 */
class CardMailBridgeTest {
    private val now = 1_800_000_000L
    private val host = FakeHost()
    private val relays = FakeRelays()
    private val answers = ArrayList<Triple<String, String?, String?>>()
    private val mail = CardMailBridge(host, { id, text, error -> answers.add(Triple(id, text, error)) }, relays.connect, relays.after) { now }
    private val key = "11".repeat(32)

    private fun ask(vararg reqs: Map<String, Any?>) = listOf(*reqs)
    private fun req(since: Double = (now - 3600).toDouble(), keys: List<Any?> = listOf(key), until: Any? = null, withUntil: Boolean = false): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>("secrets" to keys, "since" to since)
        if (withUntil || until != null) m["until"] = until
        return m
    }

    @Test
    fun whatALookMayAsk() {
        assertNotNull(CardMailBridge.asks(ask(req()), now))
        assertNotNull("four REQs", CardMailBridge.asks(List(4) { req() }, now))
        assertNotNull("48 keys", CardMailBridge.asks(ask(req(keys = List(48) { key })), now))
        assertNotNull("since at the window's edge", CardMailBridge.asks(ask(req(since = (now - 24 * 86_400L).toDouble())), now))
        assertEquals((now + 60), CardMailBridge.asks(ask(req(until = (now + 60).toDouble())), now)!![0].until)
        for ((why, bad) in listOf(
            "none" to emptyList<Any?>(),
            "five" to List(5) { req() },
            "49 keys" to ask(req(keys = List(49) { key })),
            "no key" to ask(req(keys = emptyList())),
            "upper case" to ask(req(keys = listOf("AB".repeat(32)))),
            "short" to ask(req(keys = listOf("11".repeat(31)))),
            "not text" to ask(req(keys = listOf(5.0))),
            "since too old" to ask(req(since = (now - 24 * 86_400L - 1).toDouble())),
            "since ahead" to ask(req(since = (now + 1).toDouble())),
            "until not after since" to ask(req(until = (now - 3600).toDouble())),
            "until too far ahead" to ask(req(until = (now + 3 * 86_400L + 1).toDouble())),
            "until null" to ask(req(withUntil = true)),
            "until a string" to ask(req(until = "9")),
        )) assertNull(why, CardMailBridge.asks(bad, now))
        assertNull("not a list", CardMailBridge.asks("x", now))
        assertNull("since a boolean", CardMailBridge.asks(listOf(mapOf("secrets" to listOf(key), "since" to true)), now))
        assertEquals("0", CardMailBridge.answer(0, mapOf(0 to 5L)))
        assertEquals("1 cut:0@1795000000,2@1795003600", CardMailBridge.answer(1, mapOf(2 to 1_795_003_600L, 0 to 1_795_000_000L)))
    }

    /**
     * Review of b4/pay, H1: with wraps opened off the main thread (the app's [io.islandbitcoin.foxy.nostr.IdInbox.opening]),
     * the look's EOSE waits for the wrap before it, so the wrap is handed on before the look answers and closes.
     */
    @Test
    fun aLookWithAnOpeningThreadHandsOnTheWrapBeforeItAnswers() {
        val queued = ArrayList<Runnable>()
        io.islandbitcoin.foxy.nostr.IdInbox.opening = { queued.add(it) }
        try {
            val secret = Bytes.fromHex(key)!!
            mail.handle("cardMailLook", "a", mapOf("asks" to ask(req())))
            val relay = relays.sockets.single()
            relay.listener.opened()
            val sub = (Json.parse(relay.sent.single()) as List<*>)[1] as String
            val wrap = NostrEvent.giftWrapped("{\"box\":2}", NostrCrypto.publicKey(secret))
            relay.listener.text("[\"EVENT\",\"$sub\"," + NostrEvent.json(wrap) + "]")
            relay.listener.text("[\"EOSE\",\"$sub\"]")
            assertTrue("no answer while the wrap is opening", answers.isEmpty())
            assertTrue(host.evaluated.isEmpty())
            queued.toList().forEach { it.run() }
            assertTrue(host.evaluated.toString(), host.evaluated.single().contains("_cardMail(") && host.evaluated.single().contains("box"))
            assertEquals(listOf(Triple("a", "1", null)), answers)
            assertTrue("closed once answered", relay.closed)
        } finally {
            io.islandbitcoin.foxy.nostr.IdInbox.opening = null
        }
    }

    @Test
    fun aLookAnswersHowManyRelaysEndedAndHandsOnWhatCame() {
        val secret = Bytes.fromHex(key)!!
        mail.handle("cardMailLook", "a", mapOf("asks" to ask(req())))
        assertTrue(answers.isEmpty())
        val relay = relays.sockets.single()
        relay.listener.opened()
        val req = Json.parse(relay.sent.single()) as List<*>
        val sub = req[1] as String
        @Suppress("UNCHECKED_CAST")
        val filter = req[2] as Map<String, Any?>
        assertEquals("padded to 48 keys", 48, (filter["#p"] as List<*>).size)
        assertTrue((filter["#p"] as List<*>).contains(Bytes.hex(NostrCrypto.publicKey(secret))))
        val wrap = NostrEvent.giftWrapped("{\"box\":1}", NostrCrypto.publicKey(secret))
        relay.listener.text("[\"EVENT\",\"$sub\"," + NostrEvent.json(wrap) + "]")
        assertTrue(host.evaluated.single(), host.evaluated.single().contains("_cardMail(") && host.evaluated.single().contains("box"))
        relay.listener.text("[\"EOSE\",\"$sub\"]")
        assertEquals(listOf(Triple("a", "1", null)), answers)
        assertTrue("closed once answered", relay.closed)
    }

    @Test
    fun aSecondLookOrFoxyPutAwayEndsTheFirst() {
        mail.handle("cardMailLook", "a", mapOf("asks" to ask(req())))
        mail.handle("cardMailLook", "b", mapOf("asks" to ask(req()), "relays" to 2.0))
        assertEquals(listOf(Triple("a", "0", null)), answers)
        assertTrue(relays.sockets[0].closed)
        mail.close()
        assertEquals(Triple("b", "0", null), answers.last())
        mail.handle("cardMailLook", "c", mapOf("asks" to emptyList<Any?>()))
        assertEquals(Triple("c", null, CardMailBridge.NOT_A_BOX), answers.last())
        mail.handle("cardMailLook", "d", mapOf("asks" to ask(req(keys = listOf("00".repeat(32))))))
        assertEquals("a secret that is no key", Triple("d", null, CardMailBridge.CANNOT_OPEN), answers.last())
    }
}
