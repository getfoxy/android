package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.Bytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 2026-11-23, AND-H11: CardBridge kept `selected` and the gate's grant across a SELECT whose answer never came,
 * and across a command the card left in the middle of (LOST). A GET_INFO sent behind a lost SELECT then ran as on a
 * granted card, and the owner key's rule read the last card's grant and limits with no card in the field. Now a
 * SELECT on its way chooses nothing and drops the grant at once, and an answer that never comes drops what the card
 * said until the page looks again.
 */
class CardBridgeLostTest {
    private class HeldLink : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        val held = ArrayList<Pair<ByteArray, (ByteArray?, CardLinkError?) -> Unit>>()
        override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            held.add(apdu to done)
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) {}
        override fun putAway() {}
        fun answer(i: Int, a: ByteArray?) = held[i].second(a, if (a == null) CardLinkError.LOST else null)
    }

    private val host = FakeHost()
    private val link = HeldLink()
    private val gate = CardOwnerGate(CardKept.Memory()) { 0L }
    private val replies = ArrayList<Triple<String, String?, String?>>()
    private val bridge = CardBridge(host, { id, t, e -> replies.add(Triple(id, t, e)) }, gate)
    private val select = "00a404000bf04341534855434152440100"
    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private val chosen = byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00)
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

    init {
        host.cardLinks = { link }
    }

    private fun send(id: String, hex: String) = bridge.handle("cardSend", id, mapOf("apdu" to hex))

    /** A session, the applet chosen, the card's key and the owner's grant seen. */
    private fun granted() {
        bridge.handle("cardBegin", "b", mapOf("text" to "Tap"))
        send("s", select)
        link.answer(0, chosen)
        send("k", "b010000000")
        link.answer(1, key + ok)
        send("g", "b045000003300100")
        link.answer(2, ok)
        assertTrue(gate.seen.granted)
    }

    @Test
    fun aSelectOnItsWayChoosesNothingAndDropsTheGrant() {
        granted()
        send("s2", select)
        assertFalse("the grant goes as the SELECT leaves", gate.seen.granted)
        // the page timed out and sends GET_INFO behind it: refused, the applet is not chosen
        send("i", "b001030000")
        assertEquals(Triple("i", null, CardBridge.NOT_FOXYS), replies.last())
        assertEquals("nothing reached the card", 4, link.held.size)
        // the key stays: chosen again is the same card
        assertTrue(gate.seen.key!!.contentEquals(key))
    }

    @Test
    fun aCommandTheCardLeftInTheMiddleOfKeepsNothing() {
        granted()
        send("i", "b001030000")
        link.answer(3, null)
        assertEquals(Triple("i", null, CardLinkError.LOST.words), replies.last())
        assertFalse(gate.seen.granted)
        assertNull("what the card said goes until the page looks again", gate.seen.key)
        send("i2", "b001030000")
        assertEquals("not chosen any more", Triple("i2", null, CardBridge.NOT_FOXYS), replies.last())
    }

    @Test
    fun aLostSelectLeavesNothingChosen() {
        granted()
        send("s2", select)
        link.answer(3, null)
        assertNull(gate.seen.key)
        send("i", "b001030000")
        assertEquals(Triple("i", null, CardBridge.NOT_FOXYS), replies.last())
        // the page looks again and chooses afresh
        bridge.handle("cardAgain", "a", mapOf("text" to "Again"))
        send("s3", select)
        link.answer(link.held.size - 1, chosen)
        send("i3", "b001030000")
        assertEquals("the GET_INFO reached the card chosen afresh", 6, link.held.size)
    }

    /**
     * FOXY-MED-79: a command sent behind one the card left in the middle of (pipelined, before LOST came back) is not read
     * by the owner key's rule when its answer comes: what the card said goes with the LOST, until the page looks again.
     */
    @Test
    fun anAnswerBehindALostCommandIsNotRead() {
        granted()
        send("k2", "b010000000")
        send("k3", "b010000000")
        link.answer(3, null)
        assertNull(gate.seen.key)
        link.answer(4, key + ok)
        assertNull("the answer behind the LOST brought the card's key back", gate.seen.key)
        assertFalse(gate.seen.granted)
    }
}
