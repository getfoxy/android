package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.Bytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-CARD-08: `cardSendMany` on a link that carries a batch itself (NfcCardLink.sendBatch): the whole batch handed
 * over in one call, every command checked by the gate as it goes, the answers handed to the owner key's rule in the
 * order sent and before the page hears any of them, and nothing of them kept from a card looked for again meanwhile.
 */
class CardBatchTest {
    private class BatchLink : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        val sent = ArrayList<String>()
        val carried = ArrayList<List<String>>()
        var allows: ((ByteArray) -> Boolean)? = null
        var held: ((List<ByteArray>, CardLinkError?) -> Unit)? = null
        override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            sent.add(CardGate.hex(apdu))
            done(if ((apdu[1].toInt() and 0xff) == 0xA4) byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) else byteArrayOf(0x90.toByte(), 0x00), null)
        }
        override val batches: Boolean get() = true
        override fun sendBatch(apdus: List<ByteArray>, allows: (ByteArray) -> Boolean, done: (List<ByteArray>, CardLinkError?) -> Unit) {
            carried.add(apdus.map { CardGate.hex(it) })
            this.allows = allows
            held = done
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) {}
        override fun putAway() {}
    }

    private val host = FakeHost()
    private val link = BatchLink()
    private val gate = CardOwnerGate(CardKept.Memory()) { 0L }
    private val replies = ArrayList<Triple<String, String?, String?>>()
    private val bridge = CardBridge(host, { id, t, e -> replies.add(Triple(id, t, e)) }, gate)
    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

    init {
        host.cardLinks = { link }
        bridge.handle("cardBegin", "b", mapOf("text" to "Tap"))
        bridge.handle("cardSend", "s", mapOf("apdu" to "00a404000bf04341534855434152440100"))
    }

    private fun many(id: String, vararg hex: String) = bridge.handle("cardSendMany", id, mapOf("apdus" to hex.toList()))

    @Test
    fun theWholeBatchGoesInOneCallAndTheRuleSeesEachAnswerBeforeThePage() {
        many("m", "b010000000", "b016000000", "b017000000")
        assertEquals(listOf(listOf("b010000000", "b016000000", "b017000000")), link.carried)
        assertEquals("nothing one at a time", listOf("00a404000bf04341534855434152440100"), link.sent)
        assertTrue("the gate checks each as it goes", link.allows!!(Bytes.fromHex("b017000000")!!))
        assertTrue("and refuses what it never carries", !link.allows!!(Bytes.fromHex("ffff000000")!!))
        assertEquals("not answered before the card", 0, replies.count { it.first == "m" })
        link.held!!(listOf(key + ok, ok, ok), null)
        assertTrue("the card's key, from the batch, reached the owner key's rule", gate.seen.key!!.contentEquals(key))
        assertEquals(Triple("m", CardGate.hex(key + ok) + ",9000,9000", null), replies.last())
    }

    @Test
    fun aCardLostPartWayEndsWithLostAndKeepsNothing() {
        many("m", "b010000000", "b017000000")
        link.held!!(listOf(key + ok), CardLinkError.LOST)
        assertEquals(Triple("m", CardGate.hex(key + ok) + ",lost", null), replies.last())
        assertNull("what the card said goes until the page looks again", gate.seen.key)
        many("n", "b017000000")
        assertEquals("not chosen any more", Triple("n", null, CardBridge.NOT_FOXYS), replies.last())
        // lost before the first answer: the link's words
        bridge.handle("cardAgain", "a", mapOf("text" to "Again"))
        bridge.handle("cardSend", "s2", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        many("o", "b017000000")
        link.held!!(emptyList(), CardLinkError.LOST)
        assertEquals(Triple("o", null, CardLinkError.LOST.words), replies.last())
    }

    @Test
    fun answersThatComeAfterTheCardWasLookedForAgainAreNotKept() {
        many("m", "b010000000")
        val done = link.held!!
        bridge.handle("cardAgain", "a", mapOf("text" to "Again"))
        done(listOf(key + ok), null)
        assertNull("another card may be held now: nothing of the last is its", gate.seen.key)
    }

    @Test
    fun answersThatComeAfterASelectSentMeanwhileAreNotKept() {
        many("m", "b010000000")
        val done = link.held!!
        // the page chose the applet again while the batch was on the card
        bridge.handle("cardSend", "s2", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        done(listOf(key + ok), null)
        assertNull("the rule reads nothing from before the choosing", gate.seen.key)
        assertEquals(Triple("m", CardGate.hex(key + ok), null), replies.first { it.first == "m" })
    }
}
