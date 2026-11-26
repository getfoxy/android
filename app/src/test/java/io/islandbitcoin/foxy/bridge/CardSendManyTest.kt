package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `cardSendMany` (Build 26, FoxyBridge+Flashcard.swift `handleCardSendMany`,
 * CardGate.swift `batch`, `batchAnswer`): a card's LOADs sent back to back with no
 * trip to the page between them. The same gate on every command, the whole batch
 * refused with nothing sent where any one is not a LOAD to the chosen applet, the
 * answers in order joined by commas, stopping after the first that is not 9000,
 * `lost` last where the card left part way, and the link's words where it left
 * before the first. Every answer reaches the owner key's rule only from the
 * session in hand.
 */
class CardSendManyTest {
    private class Card : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        val carried = ArrayList<String>()
        var found: ((CardLinkError?) -> Unit)? = null
        /** A card of 2.3: its choosing answered 02 03 9000, every other command 9000. */
        var answer: (ByteArray) -> ByteArray? = { a ->
            if ((a[1].toInt() and 0xff) == 0xA4) byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) else byteArrayOf(0x90.toByte(), 0x00)
        }
        override fun begin(text: String, found: (CardLinkError?) -> Unit) {
            this.found = found
        }
        override fun again(text: String, found: (CardLinkError?) -> Unit) {
            this.found = found
        }
        /** Answers held back until the test gives them. */
        var hold = false
        val held = ArrayList<() -> Unit>()
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            carried.add(CardGate.hex(apdu))
            val a = answer(apdu)
            val give = { if (a == null) done(null, CardLinkError.LOST) else done(a, null) }
            if (hold) held.add(give) else give()
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) {
            onGone?.let { onGone = null; it() }
        }
        override fun putAway() = end(null, null)
        fun connect() = found!!.also { found = null }(null)
    }

    private val host = FakeHost()
    private val dir = TestSupport.tempDir("card-many")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent },
        seedPresent = { false },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
    private val cards = ArrayList<Card>()

    init {
        host.cardLinks = { Card().also { cards.add(it) } }
    }

    private var ids = 0
    private fun ask(action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "m" + ids++
        bridge.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    private fun reply(id: String): Pair<String?, String?>? = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        list[0]!! to (list[1] to list[2])
    }.lastOrNull { it.first == id }?.second

    private val select = "00a404000bf04341534855434152440100"

    /** A LOAD of `n` (one piece's place and its bytes, as the page writes it). */
    private fun load(n: Int) = "b0300000" + "05" + "%02x".format(n) + "00000000"

    private fun open(choose: Boolean = true): Card {
        ask("cardBegin", mapOf("text" to "Hold the card"))
        val card = cards.last()
        card.connect()
        if (choose) ask("cardSend", mapOf("apdu" to select))
        card.carried.clear()
        return card
    }

    @Test
    fun theBatchIsServedInP3() {
        assertTrue("cardSendMany" in CardBridge.ACTIONS)
        assertTrue("cardSendMany" in FoxyBridge.P3_ACTIONS)
        assertEquals(16, CardGate.BATCH_MOST)
        assertEquals(32, CardGate.BATCH_MOST_READS)
    }

    @Test
    fun loadsGoBackToBackAndTheirAnswersComeBackInOrder() {
        val card = open()
        var n = 0
        card.answer = { byteArrayOf((n++).toByte(), 0x90.toByte(), 0x00) }
        val id = ask("cardSendMany", mapOf("apdus" to (1..16).map { load(it) }))
        assertEquals((0 until 16).joinToString(",") { "%02x9000".format(it) } to null, reply(id))
        assertEquals((1..16).map { load(it) }, card.carried)
    }

    @Test
    fun itStopsAfterTheFirstAnswerThatIsNot9000() {
        val card = open()
        var n = 0
        card.answer = { if (n++ == 2) byteArrayOf(0x6A, 0x80.toByte()) else byteArrayOf(0x90.toByte(), 0x00) }
        val id = ask("cardSendMany", mapOf("apdus" to (1..5).map { load(it) }))
        assertEquals("9000,9000,6a80" to null, reply(id))
        assertEquals("nothing after the refusal reached the card", 3, card.carried.size)
    }

    @Test
    fun aCardThatLeavesPartWayEndsTheListWithLostAndBeforeTheFirstWithTheLinksWords() {
        var card = open()
        var n = 0
        card.answer = { if (n++ == 2) null else byteArrayOf(0x90.toByte(), 0x00) }
        assertEquals("9000,9000,lost" to null, reply(ask("cardSendMany", mapOf("apdus" to (1..5).map { load(it) }))))
        ask("cardEnd", mapOf("text" to "x"))
        card = open()
        card.answer = { null }
        assertEquals(null to CardLinkError.LOST.words, reply(ask("cardSendMany", mapOf("apdus" to listOf(load(1), load(2))))))
    }

    @Test
    fun anythingButLoadsToTheChosenAppletIsRefusedWholeWithNothingSent() {
        val unchosen = open(choose = false)
        assertEquals("before the applet is chosen", null to CardBridge.NOT_FOXYS, reply(ask("cardSendMany", mapOf("apdus" to listOf(load(1))))))
        assertTrue(unchosen.carried.isEmpty())
        ask("cardEnd", mapOf("text" to "x"))
        val card = open()
        val refused = listOf(
            emptyList<Any?>(),
            (1..17).map { load(it) },
            listOf(load(1), select),
            listOf(load(1), "b04000000431323334"),
            listOf(load(1), "b035000000"),
            // a signature, the owner's claim, a reset, the clock: each goes alone (PERF-CARD-08)
            listOf(load(1), "b022000000"),
            listOf(load(1), "b043000000"),
            listOf(load(1), "b051000000"),
            listOf(load(1), "b036000000"),
            // KEYSET_KEYS goes in a batch only as P1 = 1 or 3 (Build 27, PERF-CARD-08)
            listOf(load(1), "b0380000020102"),
            listOf(load(1), "b0380200020102"),
            listOf(load(1), 5),
            listOf(load(1), null),
            listOf(load(1), "zz"),
            listOf(load(1), "80300000"),
        )
        for (list in refused) {
            assertEquals("$list", null to CardBridge.NOT_FOXYS, reply(ask("cardSendMany", mapOf("apdus" to list))))
        }
        assertEquals(null to CardBridge.NOT_FOXYS, reply(ask("cardSendMany", mapOf("apdus" to load(1)))))
        assertEquals(null to CardBridge.NOT_FOXYS, reply(ask("cardSendMany")))
        assertTrue("nothing refused reached the card", card.carried.isEmpty())
    }

    @Test
    fun withNoSessionTheCardIsLost() {
        assertEquals(null to CardLinkError.LOST.words, reply(ask("cardSendMany", mapOf("apdus" to listOf(load(1))))))
    }

    @Test
    fun theBatchAndItsAnswerAreCardGatesAsOnIOS() {
        assertNull("not chosen", CardGate.batch(listOf(load(1)), selected = false))
        assertEquals(1, CardGate.batch(listOf(load(1)), selected = true)?.size)
        assertNull(CardGate.batch(emptyList(), selected = true))
        assertEquals("a LOAD with no data is still a LOAD", 2, CardGate.batch(listOf(load(1), "b0300000"), selected = true)?.size)
        // Build 27: a keyset's keys taught, six to a command (KEYSET_KEYS P1 = 1), go in a batch too, and since PERF-CARD-08
        // the key an opening of the change is bound to (P1 = 3); no other P1 does
        assertEquals(2, CardGate.batch(listOf("b0380100020102", "b038010003010203"), selected = true)?.size)
        assertEquals(1, CardGate.batch(listOf("b0380300020102"), selected = true)?.size)
        for (p1 in listOf("00", "02", "04", "ff")) assertNull(p1, CardGate.batch(listOf("b038${p1}00020102"), selected = true))
        assertEquals("9000,6a80,lost", CardGate.batchAnswer(listOf(byteArrayOf(0x90.toByte(), 0), byteArrayOf(0x6A, 0x80.toByte())), lost = true))
        assertEquals("", CardGate.batchAnswer(emptyList(), lost = false))
    }

    @Test
    fun aBatchSendsNothingMoreOnceTheCardIsLookedForAgainOrTheSessionEnds() {
        val card = open()
        card.hold = true
        val id = ask("cardSendMany", mapOf("apdus" to listOf(load(1), load(2), load(3))))
        assertEquals(1, card.carried.size)
        ask("cardAgain", mapOf("text" to "Again"))
        card.connect()
        card.held.removeAt(0)()
        assertEquals("nothing sent after the look moved on", 1, card.carried.size)
        assertEquals("9000,lost" to null, reply(id))
        // and a session ended part way the same
        ask("cardEnd", mapOf("text" to "Done"))
        val next = open()
        next.hold = true
        val second = ask("cardSendMany", mapOf("apdus" to listOf(load(1), load(2))))
        ask("cardEnd", mapOf("text" to "Done"))
        next.held.removeAt(0)()
        assertEquals(1, next.carried.size)
        assertEquals("9000,lost" to null, reply(second))
    }
}
