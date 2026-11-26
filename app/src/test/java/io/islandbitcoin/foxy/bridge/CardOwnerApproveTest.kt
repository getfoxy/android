package io.islandbitcoin.foxy.bridge

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P256
import io.islandbitcoin.foxy.keychain.P2PK
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `cardOwnerApprove` and the owner key's rule through the bridge as the page posts
 * them (Build 26, NativeSeedBridge.swift `handleCardOwnerApprove`,
 * `handleCardOwnerSign`): the question in the phone's own dialog with iOS's words,
 * the screen lock after it for the four labels that ask it, one question at a
 * time, 50 s with no answer a no, a no answered "Nothing was changed on the card.";
 * then a yes that lets exactly its command sign, once, in the next card session,
 * for the card that gave its key there, and nothing else. The card's answers
 * reach the rule only from the session in hand.
 */
class CardOwnerApproveTest {
    /** A card that answers as the test says. */
    private class Card : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        var found: ((CardLinkError?) -> Unit)? = null
        var answer: (ByteArray) -> ByteArray? = { byteArrayOf(0x90.toByte(), 0x00) }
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
    private val dir = TestSupport.tempDir("card-approve")
    private val words = TestSupport.ABANDON_ABOUT
    private var reads = 0
    private val env = SeedEnvironment(
        savedSeed = {
            reads++
            SeedVault.SecretsSeed.Found(NUT13.seed(words))
        },
        seedPresent = { true },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    private var now = 5_000_000L
    private val kept = CardKept.Memory()
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, clock = { now }, cardKept = kept, cardOwnerExecutor = Executor { it.run() })
    private val cards = ArrayList<Card>()

    init {
        host.cardLinks = { Card().also { cards.add(it) } }
    }

    private val cardKey = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val nonce = "000102030405060708090a0b0c0d0e0f"
    private val pub: ByteArray by lazy { CardOwner.publicKey(NUT13.seed(words), Bytes.fromHex(cardKey)!!) }
    private var ids = 0

    private fun ask(action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "a" + ids++
        bridge.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    private fun replies(): Map<String, Pair<String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.associate { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        list[0]!! to (list[1] to list[2])
    }

    private fun reply(id: String) = replies()[id]
    private val approved = """{"approved":true}""" to null
    private val declined = null to CardOwner.DECLINED

    /** A card session with the applet chosen and the card's key given, as the page opens every owner's tap. */
    private fun session(day: Long? = null): Card {
        ask("cardBegin", mapOf("text" to "Hold the card"))
        val card = cards.last()
        card.connect()
        card.answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        card.answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        proveKey(card)
        if (day != null) {
            val info = ByteArray(51)
            info[0] = 1
            info[1] = 23
            info[6] = 15
            info[16] = 1
            byteArrayOf((day shr 24).toByte(), (day shr 16).toByte(), (day shr 8).toByte(), day.toByte()).copyInto(info, 12)
            card.answer = { info + byteArrayOf(0x90.toByte(), 0x00) }
            ask("cardSend", mapOf("apdu" to "b001030000"))
        }
        return card
    }

    /**
     * The card proves its key in this tap (AUTH over the phone's own nonce, cardAuthNonce), as the page does in every owner's
     * tap: only then are its figures, rate and record taken as the card's (FOXY-HIGH-16). cardKey is G: its secret is 1.
     */
    private fun proveKey(card: Card) {
        val mine = Bytes.fromHex(reply(ask("cardAuthNonce"))!!.first!!)!!
        val theirs = ByteArray(16) { 0x5A }
        val key = Bytes.fromHex(cardKey)!!
        fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b)
        val tag = sha(CardOwner.AUTH_LABEL)
        val sig = Secp256k1.signSchnorr(sha(tag + tag + mine + theirs + key), ByteArray(31) + byteArrayOf(1), ByteArray(32) { 3 })
        card.answer = { theirs + sig + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b015000010" + Bytes.hex(mine) + "50"))
    }

    private fun sign(label: String, value: String, extra: Map<String, Any?> = emptyMap()): Pair<String?, String?> =
        reply(ask("cardOwnerSign", mapOf("key" to cardKey, "label" to label, "nonce" to nonce, "value" to value) + extra))!!

    private fun verifies(answer: Pair<String?, String?>, label: String, value: String): Boolean {
        val text = answer.first ?: return false
        @Suppress("UNCHECKED_CAST")
        val sig = (Json.parse(text) as Map<String, Any?>)["sig"] as String
        return P256.verify(pub, "CashuCard/$label".toByteArray() + Bytes.fromHex(nonce)!! + Bytes.fromHex(value)!!, Bytes.fromHex(sig)!!)
    }

    /** iOS 64b732e3 (red team 2026-11-22 M5): a load is signed only for the card held, as it gave its key, in a session open now. */
    @Test
    fun aLoadSignsOnlyForTheCardHeldInAnOpenSession() {
        assertEquals("no card in the field", declined, sign("load", ""))
        session()
        val signed = sign("load", "")
        assertTrue("the card held, in an open session: signed by the owner key", verifies(signed, "load", ""))
        val another = "03" + "22".repeat(32)
        assertEquals("another card's key", declined, reply(ask("cardOwnerSign", mapOf("key" to another, "label" to "load", "nonce" to nonce, "value" to "")))!!)
        ask("cardEnd")
        assertEquals("the session ended", declined, sign("load", ""))
    }

    /**
     * iOS 64b732e3 (M5): a page that is gone leaves no card session open, no card's answers and no yes for the next
     * page; its sheet is closed.
     */
    @Test
    fun aPageGoneEndsTheCardSessionAndItsYeses() {
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "31323334"))))
        val card = session()
        var ended = false
        card.onGone = { ended = true }
        bridge.pageGone()
        assertTrue("the sheet is closed", ended)
        assertEquals("no session: a load is not signed", declined, sign("load", ""))
        session()
        assertEquals("no yes outlives its page", declined, sign("change-pin", "31323334"))
    }

    /**
     * iOS 51ad6121 (NFC-H1): a card chosen again in one tap has dropped its owner's grant; what this phone keeps of it
     * drops the grant and the limits it showed, and keeps the card's key.
     */
    @Test
    fun aCardChosenAgainKeepsItsKeyAndDropsWhatTheGrantShowed() {
        val card = session(day = 100_000)
        card.answer = { byteArrayOf(0x03, 0x01, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        assertTrue("the key stays: a load for the card held still signs", verifies(sign("load", ""), "load", ""))
        // a SELECT the card refused leaves nothing of it
        card.answer = { byteArrayOf(0x6a, 0x82.toByte()) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        assertEquals("nothing of the card is kept", declined, sign("load", ""))
    }

    @Test
    fun theDoorIsServedInP3AndAnswersAsTheContractSays() {
        assertTrue("cardOwnerApprove" in FoxyBridge.P3_ACTIONS)
        assertTrue("cardOwnerApprove" in bridge.handlers)
        val id = ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000), "unit" to "sat"))
        assertEquals(approved, reply(id))
    }

    @Test
    fun theQuestionIsThePhonesOwnInIOSsWordsAndTheScreenLockFollowsForTheFourThatAskIt() {
        ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500), "unit" to "usd", "card" to cardKey))
        val limit = host.prompts.single()
        assertEquals("Change this card's limits?", limit.title)
        // Build 27: each figure with the number it is set to
        assertEquals(
            "The card whose key begins 79be667e. Its limit on one payment changes to $5. The card pays that much without this phone.",
            limit.message,
        )
        assertEquals("Change", limit.yes)
        assertEquals("Cancel", limit.no)
        assertTrue("the yes is the dangerous choice, as iOS's", limit.destructive)
        assertTrue("a limit asks the dialog alone", host.ownerReasons.isEmpty())
        now += SeedBridge.CARD_OWNER_PAUSE_MS
        val reasons = mapOf(
            mapOf("label" to "change-pin", "value" to "31323334") to "Change a card's PIN",
            mapOf("label" to "reset", "value" to "") to "Reset a card",
            mapOf("label" to "reset", "value" to "02") to "Give up a card's change",
            mapOf("label" to "set-card", "mint" to "https://mint.example.com") to "Move a card to another mint",
        )
        for ((body, reason) in reasons) {
            host.ownerReasons.clear()
            val id = ask("cardOwnerApprove", body)
            assertEquals("$body", listOf(reason), host.ownerReasons.toList())
            assertEquals(approved, reply(id))
        }
        // the PIN is never in the dialog
        assertTrue(host.prompts.none { it.message.contains("1234") || it.message.contains("31323334") })
    }

    @Test
    fun aNoToTheDialogOrToTheScreenLockIsNothingChangedAndKeepsNothing() {
        host.promptAnswer = false
        val no = ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "31323334"))
        assertEquals(declined, reply(no))
        assertTrue("the screen lock is not asked after a no", host.ownerReasons.isEmpty())
        host.promptAnswer = true
        host.ownerApproves = false
        // every card question waits out the pause after a no (Build 27)
        assertEquals(null to SeedBridge.CARD_OWNER_PAUSED, reply(ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "31323334"))))
        now += SeedBridge.CARD_OWNER_PAUSE_MS
        val lock = ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "31323334"))
        assertEquals(declined, reply(lock))
        session()
        assertEquals("no yes was kept", declined, sign("change-pin", "31323334"))
    }

    @Test
    fun aShapeIOSRefusesIsABadRequestAndAsksNothing() {
        for (body in listOf(
            mapOf("label" to "load"), mapOf("label" to "lock"), mapOf("label" to "change-pin", "value" to "313233"),
            mapOf("label" to "set-owner", "value" to "04" + "55".repeat(64)), mapOf("label" to "set-limit", "lift" to 1),
            mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to true), mapOf("label" to "set-limit"),
        )) {
            assertEquals("$body", null to "bad request", reply(ask("cardOwnerApprove", body)))
        }
        assertTrue(host.prompts.isEmpty())
    }

    @Test
    fun oneQuestionAtATimeAndFiftySecondsWithNoAnswerIsANo() {
        host.promptAnswer = null
        val first = ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        assertNull("still up", reply(first))
        val second = ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000), "unit" to "sat"))
        assertEquals(null to SeedBridge.CARD_OWNER_BUSY, reply(second))
        assertEquals(1, host.prompts.size)
        // the 50 seconds run out
        val (ms, timer) = host.later.single()
        assertEquals(SeedBridge.CARD_OWNER_ANSWER_WAIT_MS, ms)
        timer.run()
        assertEquals(declined, reply(first))
        assertTrue("the screen lock was never asked", host.ownerReasons.isEmpty())
        // and the next question may be asked, once the pause after a no is over
        host.promptAnswer = true
        now += SeedBridge.CARD_OWNER_PAUSE_MS
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000), "unit" to "sat"))))
    }

    @Test
    fun aYesSignsItsCommandOnceInTheNextSessionForTheCardThatGaveItsKey() {
        // with no yes: declined, the seed never read
        session()
        assertEquals(declined, sign("change-pin", "31323334"))
        assertEquals(0, reads)
        ask("cardEnd", mapOf("text" to "Done"))
        // the yes, before the tap
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "31323334", "card" to cardKey))))
        // a yes given before the card is held is not good for a signature asked with no session
        assertEquals(declined, sign("change-pin", "31323334"))
        session()
        assertEquals("another PIN", declined, sign("change-pin", "39393939"))
        val good = sign("change-pin", "31323334")
        assertTrue("signed, and the signature is the owner key's", verifies(good, "change-pin", "31323334"))
        assertEquals("once", declined, sign("change-pin", "31323334"))
        // the load is not this rule's: it signs as it always has
        assertTrue(verifies(sign("load", ""), "load", ""))
        ask("cardEnd", mapOf("text" to "Done"))
    }

    @Test
    fun aYesEndsWithItsSessionOrNinetySeconds() {
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        session()
        ask("cardEnd", mapOf("error" to "The card left"))
        session()
        assertEquals("the session it was for has ended", declined, sign("reset", ""))
        ask("cardEnd", mapOf("text" to "Done"))
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        now += 91_000
        session()
        assertEquals("past its ninety seconds", declined, sign("reset", ""))
        ask("cardEnd", mapOf("text" to "Done"))
        // the sheet gone by itself takes the yes too
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        val card = session()
        card.end(null, null)
        session()
        assertEquals(declined, sign("reset", ""))
    }

    @Test
    fun anotherCardsKeyOrNoKeyInTheSessionSignsNothing() {
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        ask("cardBegin", mapOf("text" to "Hold the card"))
        cards.last().connect()
        cards.last().answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        assertEquals("no key said in this session", declined, sign("reset", ""))
        cards.last().answer = { byteArrayOf(0x03) + ByteArray(32) { 0x22 } + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        assertEquals("another card's key", declined, sign("reset", ""))
        // a card that came back (cardAgain) is perhaps another: what the last said is forgotten
        cards.last().answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        ask("cardAgain", mapOf("text" to "Again"))
        cards.last().connect()
        assertEquals(declined, sign("reset", ""))
        cards.last().answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        cards.last().answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        assertTrue(verifies(sign("reset", ""), "reset", ""))
    }

    @Test
    fun aRecordAtAnotherMintNeedsAYesAndThisPhonesRefundKey() {
        val mint = "https://mint.example.com"
        val refund = Bytes.hex(P2PK.publicKeys(NUT13.seed(words), 4, 1).single())
        val record = "00" + refund + "00".repeat(65) + "%02x".format(mint.length) + Bytes.hex(mint.toByteArray())
        session()
        assertEquals("no yes", declined, sign("set-card", record, mapOf("refundIndex" to 4)))
        ask("cardEnd", mapOf("text" to "Done"))
        ask("cardOwnerApprove", mapOf("label" to "set-card", "mint" to mint, "units" to listOf("sat")))
        session()
        assertEquals("the refund key is not this phone's at that index", declined, sign("set-card", record, mapOf("refundIndex" to 5)))
        ask("cardEnd", mapOf("text" to "Done"))
        ask("cardOwnerApprove", mapOf("label" to "set-card", "mint" to mint, "units" to listOf("sat")))
        session()
        assertTrue(verifies(sign("set-card", record, mapOf("refundIndex" to 4)), "set-card", record))
    }

    @Test
    fun aMoveKeptForALaterTapIsSignedThenAndUsedUpWhenTheCardTakesIt() {
        val mint = "https://mint.example.com"
        val refund = Bytes.hex(P2PK.publicKeys(NUT13.seed(words), 0, 1).single())
        val record = "00" + refund + "00".repeat(65) + "%02x".format(mint.length) + Bytes.hex(mint.toByteArray())
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "set-card", "mint" to mint, "card" to cardKey, "keep" to true))))
        assertTrue("kept on the phone", kept.files.containsKey(CardKept.MOVES))
        // a later tap, after other sessions
        session()
        ask("cardEnd", mapOf("text" to "Done"))
        now += 600_000
        val card = session()
        assertTrue(verifies(sign("set-card", record, mapOf("refundIndex" to 0)), "set-card", record))
        card.answer = { byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b032000001" + "00"))
        assertFalse("the card took it: done with", kept.files.containsKey(CardKept.MOVES))
        // the record it took is the one kept for the card now (FOXY-HIGH-16): the same mint and unit is its own record, and
        // only another mint needs a yes again
        val elsewhere = "https://other.example"
        val other = "00" + refund + "00".repeat(65) + "%02x".format(elsewhere.length) + Bytes.hex(elsewhere.toByteArray())
        assertEquals("the move is used up: another mint is asked", declined, sign("set-card", other, mapOf("refundIndex" to 0)))
        assertTrue("its own record, as kept", verifies(sign("set-card", record, mapOf("refundIndex" to 0)), "set-card", record))
    }

    @Test
    fun aNewOwnerThatIsNoPointIsABadRequestBeforeAnythingElse() {
        session()
        assertEquals(null to "bad request", sign("set-owner", "04" + "ab".repeat(64)))
        assertEquals(0, reads)
    }

    @Test
    fun aYesTappedAfterTheFiftySecondsCountsForNothing() {
        host.promptAnswer = null
        val id = ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        host.later.single().second.run()
        assertEquals(declined, reply(id))
        // the dialog's yes arrives late, after the timer took it as no
        host.promptDone.single()(true)
        assertTrue("no screen lock asked for it", host.ownerReasons.isEmpty())
        assertEquals(declined, reply(id))
        session()
        assertEquals("no yes was kept", declined, sign("reset", ""))
    }

    @Test
    fun aScreenLockThatCannotBeAskedIsANo() {
        host.ownerThrows = true
        val id = ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        assertEquals(listOf("Reset a card"), host.ownerReasons.toList())
        assertEquals(declined, reply(id))
        session()
        assertEquals(declined, sign("reset", ""))
    }

    @Test
    fun withNothingToAskOnTheAnswerIsNo() {
        val answers = ArrayList<Triple<String, String?, String?>>()
        val seeds = SeedBridge({ env }, Executor { it.run() }, { i, t, e -> answers.add(Triple(i, t, e)) }, host = null)
        seeds.handle("cardOwnerApprove", "x", mapOf("label" to "reset", "value" to ""))
        assertEquals(listOf(Triple("x", null, CardOwner.DECLINED)), answers)
    }

    @Test
    fun aNewCardBeginOverAnOpenSessionEndsItsYeses() {
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        session()
        // the page begins again without ending: the yes went with the session it was bound to
        session()
        assertEquals(declined, sign("reset", ""))
    }

    @Test
    fun aCardQuestionsYesTakesNoTapAtOnce() {
        ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000), "unit" to "sat"))
        assertEquals(CardOwner.ARM_MS, host.prompts.single().armAfterMs)
        assertEquals(Prompt.ARM_AFTER_MS, CardOwner.ARM_MS)
        assertEquals(600L, Prompt.ARM_AFTER_MS)
        // the dialog's own words are unchanged by it
        assertEquals("Change this card's limits?", host.prompts.single().title)
    }

    @Test
    fun aPageThatLoadsAgainHasNoYesFromBefore() {
        // given, then the page reloads (the bridge stays): gone
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        bridge.pageStarted()
        session()
        assertEquals(declined, sign("reset", ""))
        ask("cardEnd", mapOf("text" to "Done"))
        // asked by the page before, answered after it reloaded: no yes, and the page is told no
        host.promptAnswer = null
        val id = ask("cardOwnerApprove", mapOf("label" to "reset", "value" to ""))
        bridge.pageStarted()
        host.promptDone.last()(true)
        assertEquals(declined, reply(id))
        session()
        assertEquals(declined, sign("reset", ""))
    }

    @Test
    fun answersFromBeforeACardAgainAreNotRead() {
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to "", "card" to cardKey))
        ask("cardBegin", mapOf("text" to "Hold the card"))
        val card = cards.last()
        card.connect()
        card.answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        // the card's key is asked for, and its answer comes only after the page looked for a card again
        card.answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        card.hold = true
        ask("cardSend", mapOf("apdu" to "b010000000"))
        ask("cardAgain", mapOf("text" to "Again"))
        card.connect()
        card.hold = false
        card.held.single()()
        card.answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        assertEquals("the key came after the look moved on: not this card's", declined, sign("reset", ""))
        card.answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        assertTrue("said again in this look, it is", verifies(sign("reset", ""), "reset", ""))
    }

    /**
     * Every card question, a limit, a lift, a PIN, a new owner, a record, a reset and a let-go of change alike, is refused for ten
     * seconds after any card question was answered no, or not at all (BridgeTests testEveryCardQuestionWaitsAndIsNotRepeatedAfterANo,
     * iOS Build 27).
     */
    @Test
    fun everyCardQuestionIsNotRepeatedForAMomentAfterANo() {
        assertEquals(10_000L, SeedBridge.CARD_OWNER_PAUSE_MS)
        assertEquals("A change to a card was just turned down. Try again in a moment. Nothing was changed.", SeedBridge.CARD_OWNER_PAUSED)
        val asked = listOf(
            mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500), "unit" to "usd"),
            mapOf("label" to "set-limit", "lift" to true),
            mapOf("label" to "set-limit", "rate" to 2000),
            mapOf("label" to "change-pin", "value" to "31323334"),
            mapOf("label" to "set-owner", "value" to "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"),
            mapOf("label" to "set-card", "mint" to "https://mint.example.com"),
            mapOf("label" to "reset", "value" to ""),
            mapOf("label" to "reset", "value" to "03"),
        )
        for (body in asked) assertEquals("$body", approved, reply(ask("cardOwnerApprove", body)))
        host.promptAnswer = false
        assertEquals(declined, reply(ask("cardOwnerApprove", asked[0])))
        host.promptAnswer = true
        val before = host.prompts.size
        for (body in asked) assertEquals("$body", null to SeedBridge.CARD_OWNER_PAUSED, reply(ask("cardOwnerApprove", body)))
        assertEquals("nothing was put up", before, host.prompts.size)
        now += SeedBridge.CARD_OWNER_PAUSE_MS - 1
        assertEquals(null to SeedBridge.CARD_OWNER_PAUSED, reply(ask("cardOwnerApprove", asked[3])))
        now += 1
        for (body in asked) assertEquals("$body", approved, reply(ask("cardOwnerApprove", body)))
        // a no to the screen lock is a no too, and one never answered as well
        host.ownerApproves = false
        assertEquals(declined, reply(ask("cardOwnerApprove", asked[3])))
        host.ownerApproves = true
        assertEquals(null to SeedBridge.CARD_OWNER_PAUSED, reply(ask("cardOwnerApprove", asked[0])))
        now += SeedBridge.CARD_OWNER_PAUSE_MS
        host.promptAnswer = null
        val late = ask("cardOwnerApprove", asked[0])
        host.later.last().second.run()
        assertEquals(declined, reply(late))
        host.promptAnswer = true
        assertEquals(null to SeedBridge.CARD_OWNER_PAUSED, reply(ask("cardOwnerApprove", asked[6])))
    }

    /** What a card of 2.3 says to its owner in a tap, as the page reads it: the grant (6200), its limits and rate, its record (dollars). */
    private fun ownerSaid(card: Card, day: Long, tap: Long, noPin: Long, rate: Long = 9_700, unit: Int = 1) {
        card.answer = { byteArrayOf(0x62, 0x00) }
        ask("cardSend", mapOf("apdu" to "b045000003300100"))
        val info = ByteArray(59)
        info[0] = 2
        info[1] = 3
        info[6] = 0xFF.toByte()
        info[16] = 1
        for ((at, n) in listOf(12 to day, 30 to tap, 34 to noPin, 44 to rate)) {
            byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte()).copyInto(info, at)
        }
        card.answer = { info + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b001040000"))
        val mint = "https://mint.example.com".toByteArray()
        val record = ByteArray(106).also { it[2] = unit.toByte(); it[105] = mint.size.toByte() }
        card.answer = { record + mint + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b016000000"))
    }

    /** A set-limit that takes a figure off (`off`) is asked in words that say "no limit", and signs only a 0 there (Build 27: and only the number shown). */
    @Test
    fun aLimitTakenOffIsSaidAsNoLimitAndSignsOnlyAZeroThere() {
        val id = ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 0), "unit" to "usd", "off" to listOf("tap"), "card" to cardKey))
        assertEquals(approved, reply(id))
        assertEquals(
            "The card whose key begins 79be667e. Its limit on one payment is taken off: no limit, so the card pays any amount there without this phone.",
            host.prompts.last().message,
        )
        ownerSaid(session(), 1000, 200, 50)
        val some = "000003e8" + "000001f4" + "00000032" + "07" + "000025e7"
        val none = "000003e8" + "00000000" + "00000032" + "07" + "000025e7"
        assertEquals("a limit where none was chosen", declined, sign("set-limit", some))
        assertTrue("no limit, as chosen", verifies(sign("set-limit", none), "set-limit", none))
        // and a yes to a limit is no yes to none, nor to another number
        ask("cardEnd")
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500), "unit" to "usd", "card" to cardKey))))
        ownerSaid(session(), 1000, 200, 50)
        assertEquals(declined, sign("set-limit", none))
        assertEquals("another number than the one shown", declined, sign("set-limit", "000003e8" + "000001f5" + "00000032" + "07" + "000025e7"))
        assertTrue(verifies(sign("set-limit", some), "set-limit", some))
    }

    /** A withdrawal's lift, signed and put back as the card said it, through the bridge (a card that said no rate: the short form). */
    @Test
    fun aWithdrawalsLiftIsSignedAndPutBackThroughTheBridge() {
        assertEquals(approved, reply(ask("cardOwnerApprove", mapOf("label" to "set-limit", "lift" to true, "card" to cardKey))))
        assertEquals("Lift this card's limit?", host.prompts.single().title)
        session(day = 1000)
        val lift = "00000000" + "00000000" + "00000000"
        assertTrue(verifies(sign("set-limit", lift), "set-limit", lift))
        assertTrue("what it was is kept on the phone", kept.files.containsKey(CardKept.LIFTS))
        val back = "000003e8" + "00000000" + "00000000"
        assertEquals("not other figures", declined, sign("set-limit", "000007d0" + "00000000" + "00000000"))
        assertEquals("nor with a rate the card never said", declined, sign("set-limit", back + "07" + "000025e7"))
        assertTrue(verifies(sign("set-limit", back), "set-limit", back))
    }

    /**
     * Build 27: a card is chosen only when it answers 02 03 or later; one that answers anything else is carried nothing more, so
     * nothing it would say reaches the owner key's rule. A card of 2.3 is read, its owner's grant included (6200).
     */
    @Test
    fun aCardThatIsNotOf23IsCarriedNothingAndSignsNothing() {
        ask("cardOwnerApprove", mapOf("label" to "reset", "value" to "", "card" to cardKey))
        ask("cardBegin", mapOf("text" to "Hold the card"))
        val card = cards.last()
        card.connect()
        card.answer = { byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000b" + CardGate.hex(CardGate.CASHU_APPLET) + "00"))
        card.answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        assertEquals(null to CardBridge.NOT_FOXYS, reply(ask("cardSend", mapOf("apdu" to "b010000000"))))
        assertEquals("no key read: nothing signed", declined, sign("reset", ""))
        // and a load is signed only for a card that gave its key in this tap (iOS 64b732e3, M5)
        assertEquals("no key read: no load signed", declined, sign("load", ""))
        card.answer = { byteArrayOf(0x02, 0x03, 0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "00a404000bf04341534855434152440100"))
        card.answer = { Bytes.fromHex(cardKey)!! + byteArrayOf(0x90.toByte(), 0x00) }
        ask("cardSend", mapOf("apdu" to "b010000000"))
        assertTrue(verifies(sign("reset", ""), "reset", ""))
        assertTrue("the card held, its key given: a load signs", verifies(sign("load", ""), "load", ""))
    }

    /** Build 27: REFRESH signs unasked for the card held that said it has an owner, and for no other. */
    @Test
    fun aRefreshSignsForTheCardHeldThatHasAnOwner() {
        // a header whose time (bytes 68 to 71, little-endian) is this phone's clock: within 3 h (FOXY-HIGH-17)
        val t = System.currentTimeMillis() / 1000
        val header = "11".repeat(68) + Bytes.hex(byteArrayOf(t.toByte(), (t shr 8).toByte(), (t shr 16).toByte(), (t shr 24).toByte())) + "11".repeat(8)
        session()
        assertEquals("the card said nothing of its owner", declined, sign("refresh", header))
        ownerSaid(cards.last(), 1000, 200, 50)
        assertTrue(verifies(sign("refresh", header), "refresh", header))
        assertTrue(verifies(sign("refresh", header + "01"), "refresh", header + "01"))
        val stale = "11".repeat(80)
        assertEquals("a header from 1979: the keeper is asked", declined, sign("refresh", stale))
        assertEquals(null to "bad request", sign("refresh", "11".repeat(79)))
        assertEquals(null to "bad request", reply(ask("cardOwnerApprove", mapOf("label" to "refresh", "value" to header))))
    }

    /**
     * Build 27, cardOwnerC: the envelope and the check of a c only for the card held, as it gave its key in this tap
     * (NativeSeedBridge.swift `handleCardOwnerC`), refused "bad request" before the seed is read; the c of an n with no card.
     */
    @Test
    fun aCardsCIsWorkedOutOnlyForTheCardHeldButTheCOfAnNNeedsNone() {
        val c1 = Bytes.hex(io.islandbitcoin.foxy.keychain.CardOwnerC.ownerC(io.islandbitcoin.foxy.keychain.CardOwnerC.ownerS(NUT13.seed(words), Bytes.fromHex(cardKey)!!), 1))
        assertEquals("no card held", null to "bad request", reply(ask("cardOwnerC", mapOf("key" to cardKey, "c" to c1))))
        assertEquals(0, reads)
        assertEquals("""{"c":"$c1"}""" to null, reply(ask("cardOwnerC", mapOf("key" to cardKey, "n" to 1))))
        session()
        assertEquals("""{"n":1}""" to null, reply(ask("cardOwnerC", mapOf("key" to cardKey, "c" to c1))))
        val other = "03" + "11".repeat(32)
        val readsBefore = reads
        assertEquals("another card than the one held", null to "bad request", reply(ask("cardOwnerC", mapOf("key" to other, "c" to c1))))
        assertEquals(readsBefore, reads)
        assertEquals("a PIN key the card did not sign", null to "bad request",
            reply(ask("cardOwnerC", mapOf("key" to cardKey, "pinKey" to other, "pinSig" to "00".repeat(64)))))
    }
}
