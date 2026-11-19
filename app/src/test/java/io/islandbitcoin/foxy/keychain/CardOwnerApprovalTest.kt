package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CardOwner.Figure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keeper's yes before a card is held up (Build 26): CardOwner.approval, split,
 * matches, signsUnasked, the card's own answers, the lift and its put-back, the
 * kept move and the question's words. Ported case for case from
 * FoxyTests/NUT13Tests.swift (testANewOwnerKeyIsAPointOnTheCurve through
 * testALiftIsPutBackToWhatTheCardSaidAndNothingElse) at the pinned iOS commit,
 * plus the bridge's reading of `refundIndex`.
 */
class CardOwnerApprovalTest {
    private fun bytes(hex: String): ByteArray = Bytes.fromHex(hex) ?: error("not hex: $hex")
    private val cardHex = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val key = bytes(cardHex)
    private val other = bytes("03" + "11".repeat(32))
    private val nonce = ByteArray(16) { 7 }

    private fun approve(body: Map<String, Any?>, at: Long = 1_000): CardOwner.Approval? = CardOwner.approval(body, at)
    private fun approval(body: Map<String, Any?>, at: Long = 0): CardOwner.Approval = CardOwner.approval(body, at) ?: error("no approval for $body")

    private fun request(label: CardOwner.Label, value: ByteArray, k: ByteArray = key) = CardOwner.SignRequest(k, label, nonce, value)

    private fun u32(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun limit(vararg figures: Long, k: ByteArray = key): CardOwner.SignRequest =
        request(CardOwner.Label.SET_LIMIT, figures.fold(ByteArray(0)) { acc, n -> acc + u32(n) }, k)

    private fun seen(limits: Map<Figure, Long>? = null): CardOwner.Seen = CardOwner.Seen(limits = limits)

    /** A record: unit, refund key, time key, the mint's length and the mint. */
    private fun record(unit: Int, mint: ByteArray, timeKey: Boolean = true): ByteArray =
        byteArrayOf(unit.toByte()) + byteArrayOf(0x02) + ByteArray(32) { 0x44 } +
            (if (timeKey) byteArrayOf(0x04) + ByteArray(64) { 0x33 } else ByteArray(65)) +
            byteArrayOf(mint.size.toByte()) + mint

    private val g = bytes(
        "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5",
    )

    /** A new owner key is a point on P-256, and not only 65 bytes that begin 04 (NUT13Tests testANewOwnerKeyIsAPointOnTheCurve). */
    @Test
    fun aNewOwnerKeyIsAPointOnTheCurve() {
        assertTrue("P-256's generator", CardOwner.isOwnerKey(g))
        @Suppress("UNCHECKED_CAST")
        val cases = (TestSupport.fixture("card-owner-vectors.json") as Map<String, Any?>)["cases"] as List<Map<String, Any?>>
        for (c in cases) assertTrue("an owner key the seed makes", CardOwner.isOwnerKey(bytes(c["pub"] as String)))
        val offCurve = g.copyOf().also { it[64] = (it[64].toInt() xor 1).toByte() }
        for (notAKey in listOf(offCurve, byteArrayOf(0x04) + ByteArray(64) { 0x55 }, byteArrayOf(0x04) + ByteArray(64),
            byteArrayOf(0x02) + g.copyOfRange(1, 65), g.copyOfRange(0, 64), ByteArray(0))) {
            assertFalse(Bytes.hex(notAKey), CardOwner.isOwnerKey(notAKey))
        }
    }

    /** The keeper's yes before the tap, by label (NUT13Tests testAnApprovalTakesTheShapeItsLabelNames). */
    @Test
    fun anApprovalTakesTheShapeItsLabelNames() {
        assertArrayEquals("1234".toByteArray(), approve(mapOf("label" to "change-pin", "value" to "31323334"))?.value)
        assertNull("three digits", approve(mapOf("label" to "change-pin", "value" to "313233")))
        assertArrayEquals(ByteArray(0), approve(mapOf("label" to "reset", "value" to ""))?.value)
        assertArrayEquals(key, approve(mapOf("label" to "reset", "value" to "03", "card" to cardHex))?.card)
        assertNull(approve(mapOf("label" to "reset", "value" to "08")))
        assertNull("no point on the curve", approve(mapOf("label" to "set-owner", "value" to "04" + "55".repeat(64))))
        assertNotNull("a point on it", approve(mapOf("label" to "set-owner", "value" to Bytes.hex(g))))
        assertNull("a top-up is asked nothing", approve(mapOf("label" to "load")))
        assertNull(approve(mapOf("label" to "lock")))
        val move = approve(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin", "units" to listOf("usd"), "card" to cardHex, "keep" to true))!!
        assertArrayEquals("https://mint.example.com/Bitcoin".toByteArray(), move.mint)
        assertArrayEquals(byteArrayOf(0x01), move.units)
        assertTrue(move.keep)
        assertNull("a kept move names its card", approve(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "keep" to true)))
        assertNull("a mint is printable and has no spaces", approve(mapOf("label" to "set-card", "mint" to "x.com Nothing changes")))
        assertNull(approve(mapOf("label" to "set-card", "mint" to "https://m.example", "units" to listOf("eur"))))
        assertEquals(listOf(Figure.DAY, Figure.NO_PIN), approve(mapOf("label" to "set-limit", "figures" to listOf("day", "noPin")))?.figures)
        assertNull(approve(mapOf("label" to "set-limit", "figures" to listOf("day", "day"))))
        assertNull(approve(mapOf("label" to "set-limit", "figures" to emptyList<String>())))
        assertNull("the rate is the phone's price, not a figure the keeper sets", approve(mapOf("label" to "set-limit", "figures" to listOf("rate"))))
        assertNull("a card's key is a compressed key", approve(mapOf("label" to "reset", "value" to "", "card" to "04" + cardHex.drop(2))))
        // Android's reading of what iOS reads as NSNull or another type: refused, never taken as absent
        assertNull("card: null is no card", approve(mapOf("label" to "reset", "value" to "", "card" to null)))
        assertNull("lift: null", approve(mapOf("label" to "set-limit", "lift" to null)))
        assertNull("units: null", approve(mapOf("label" to "set-card", "mint" to "https://m.example", "units" to null)))
        assertNull("figures: null with a lift", approve(mapOf("label" to "set-limit", "lift" to true, "figures" to null)))
        assertNull("a mint longer than 80", approve(mapOf("label" to "set-card", "mint" to "h".repeat(81))))
        assertNull("three units", approve(mapOf("label" to "set-card", "mint" to "https://m.example", "units" to listOf("sat", "usd", "sat"))))
        assertNull("four figures", approve(mapOf("label" to "set-limit", "figures" to listOf("day", "tap", "noPin", "day"))))
        assertNull("a value longer than any label takes", approve(mapOf("label" to "change-pin", "value" to "31".repeat(181))))
        assertNull("no label", approve(mapOf("value" to "31323334")))
        assertEquals(1_000L, approve(mapOf("label" to "set-limit", "figures" to listOf("tap")))?.at)
        // keep is true or nothing: as iOS's `as? Bool ?? false`
        assertFalse(approve(mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to "yes"))!!.keep)
    }

    /** A signature needs a yes for that command (NUT13Tests testASignatureMatchesOnlyTheYesItWasGiven). */
    @Test
    fun aSignatureMatchesOnlyTheYesItWasGiven() {
        val none = seen()
        val pin = approval(mapOf("label" to "change-pin", "value" to "31323334"))
        assertTrue(CardOwner.matches(request(CardOwner.Label.CHANGE_PIN, "1234".toByteArray()), pin, none))
        assertFalse("another PIN", CardOwner.matches(request(CardOwner.Label.CHANGE_PIN, "9999".toByteArray()), pin, none))
        assertFalse("another command", CardOwner.matches(request(CardOwner.Label.RESET, ByteArray(0)), pin, none))
        val named = approval(mapOf("label" to "reset", "value" to "", "card" to cardHex))
        assertTrue(CardOwner.matches(request(CardOwner.Label.RESET, ByteArray(0)), named, none))
        assertFalse("another card", CardOwner.matches(request(CardOwner.Label.RESET, ByteArray(0), other), named, none))
        assertFalse("a let-go is not a reset", CardOwner.matches(request(CardOwner.Label.RESET, byteArrayOf(2)), named, none))
        val mint = "https://mint.example.com/Bitcoin".toByteArray()
        val move = approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin", "units" to listOf("sat")))
        assertTrue(CardOwner.matches(request(CardOwner.Label.SET_CARD, record(0x00, mint)), move, none))
        assertFalse("another unit", CardOwner.matches(request(CardOwner.Label.SET_CARD, record(0x01, mint)), move, none))
        assertFalse("another mint", CardOwner.matches(request(CardOwner.Label.SET_CARD, record(0x00, "https://evil.example".toByteArray())), move, none))
        val either = approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin"))
        assertTrue("no unit named is either", CardOwner.matches(request(CardOwner.Label.SET_CARD, record(0x01, mint)), either, none))
        val day = approval(mapOf("label" to "set-limit", "figures" to listOf("day")))
        val said = seen(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        assertTrue("the day's alone needs nothing the card said", CardOwner.matches(limit(5000), day, none))
        assertTrue(CardOwner.matches(limit(5000, 200, 50, 97_000), day, said))
        assertFalse("a figure not chosen, raised behind the keeper's back", CardOwner.matches(limit(5000, 9_999, 50, 97_000), day, said))
        assertFalse("and with nothing said by the card, no", CardOwner.matches(limit(5000, 200), day, none))
    }

    /** What signs with nobody asked (NUT13Tests testWhatSignsUnaskedChangesNothingTheKeeperChose). */
    @Test
    fun whatSignsUnaskedChangesNothingTheKeeperChose() {
        var s = seen()
        assertFalse("the card said nothing", CardOwner.signsUnasked(limit(1, 2, 3, 4), s))
        s = seen(mapOf(Figure.DAY to 1L, Figure.TAP to 2L, Figure.NO_PIN to 3L))
        assertTrue("the rate, first", CardOwner.signsUnasked(limit(1, 2, 3, 96_000), s))
        assertFalse(CardOwner.signsUnasked(limit(9, 2, 3, 96_000), s))
        assertFalse("only a rate's own form", CardOwner.signsUnasked(limit(1, 2), s))
        val setUp = CardOwner.Seen(unowned = true)
        assertTrue("a card being set up", CardOwner.signsUnasked(limit(0, 500, 100), setUp))
        val mint = "https://mint.example.com".toByteArray()
        val rec = record(0x00, mint, timeKey = false)
        val at = CardOwner.Seen()
        assertFalse(CardOwner.signsUnasked(request(CardOwner.Label.SET_CARD, rec), at))
        at.unit = 0x00
        at.mint = mint
        assertTrue("its own mint and unit", CardOwner.signsUnasked(request(CardOwner.Label.SET_CARD, rec), at))
        at.mint = "https://other.example".toByteArray()
        assertFalse("another mint needs a yes", CardOwner.signsUnasked(request(CardOwner.Label.SET_CARD, rec), at))
        for (label in listOf(CardOwner.Label.CHANGE_PIN, CardOwner.Label.RESET, CardOwner.Label.SET_OWNER)) {
            assertFalse(label.raw, CardOwner.signsUnasked(request(label, if (label == CardOwner.Label.CHANGE_PIN) "1234".toByteArray() else ByteArray(0)), setUp))
        }
    }

    /** A move kept for a later tap is for its card, its mint and its unit, and is used once (NUT13Tests testAKeptMoveIsForItsCardAndIsUsedOnce). */
    @Test
    fun aKeptMoveIsForItsCardAndIsUsedOnce() {
        val mint = "https://mint.example.com".toByteArray()
        val write = CardOwner.SignRequest(key, CardOwner.Label.SET_CARD, ByteArray(16) { 1 }, record(0x00, mint, timeKey = false))
        val move = approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "units" to listOf("sat"), "card" to cardHex, "keep" to true))
        val elsewhere = approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "card" to "03" + "11".repeat(32), "keep" to true))
        val kept = CardOwner.keepMove(CardOwner.keepMove(emptyList(), elsewhere), move)
        assertEquals(2, kept.size)
        val left = CardOwner.useMove(kept, write, CardOwner.Seen())!!
        assertEquals("used, and only it", listOf(elsewhere), left)
        assertNull("and not twice", CardOwner.useMove(left, write, CardOwner.Seen()))
        assertEquals("a newer move for a card replaces the one before", 2, CardOwner.keepMove(kept, move).size)
        // kept and read back as the phone keeps it (CardOwnerGate's file form)
        val back = kept.map { io.islandbitcoin.foxy.bridge.CardOwnerGate.moveOf(io.islandbitcoin.foxy.bridge.CardOwnerGate.moveMap(it))!! }
        assertEquals(kept, back)
    }

    /** What the card said, as the phone carried it (NUT13Tests testTheCardsOwnAnswersAreReadAsThePageReadsThem). */
    @Test
    fun theCardsOwnAnswersAreReadAsThePageReadsThem() {
        val info = ByteArray(51)
        info[16] = 1
        u32(1000).copyInto(info, 12)
        u32(200).copyInto(info, 30)
        u32(50).copyInto(info, 34)
        val all = mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)
        assertEquals("a card that is not quick says its limit on one payment to anybody", all, CardOwner.limitsSeen(info, false))
        assertEquals(all, CardOwner.limitsSeen(info.copyOf(42), false))
        assertEquals("a card of 1.25 asked with P1 = 4", all, CardOwner.limitsSeen(info + ByteArray(4), true))
        assertNull(CardOwner.limitsSeen(info + ByteArray(1), true))
        val quick = info.copyOf()
        quick[6] = 31
        u32(0).copyInto(quick, 30)
        assertEquals("read before the grant: no figure for one payment", mapOf(Figure.DAY to 1000L, Figure.NO_PIN to 50L), CardOwner.limitsSeen(quick + ByteArray(4), false))
        u32(200).copyInto(quick, 30)
        assertEquals("after it", all, CardOwner.limitsSeen(quick + ByteArray(4), true))
        val old = info.copyOf()
        old[0] = 1
        old[1] = 2
        assertEquals("a card of 1.2", mapOf(Figure.DAY to 1000L), CardOwner.limitsSeen(old.copyOf(30), false))
        assertEquals(mapOf(Figure.DAY to 1000L), CardOwner.limitsSeen(old.copyOf(29), false))
        val later = info.copyOf()
        later[0] = 1
        later[1] = 25
        assertNull("a card of 1.25 asked with P1 = 0", CardOwner.limitsSeen(later.copyOf(30), true))
        assertFalse(CardOwner.unownedSeen(info + byteArrayOf(0, 0, 0, 1)))
        assertTrue(CardOwner.unownedSeen((info + ByteArray(4)).also { it[16] = 0 }))
        assertFalse(CardOwner.unownedSeen(info))
        info[16] = 0
        assertTrue(CardOwner.unownedSeen(info))
        assertTrue(CardOwner.unownedSeen(info.copyOf(30)))
        assertFalse(CardOwner.unownedSeen(info.copyOf(20)))
        val mint = "https://mint.example.com".toByteArray()
        val answer = ByteArray(106).also {
            it[2] = 0x01
            it[105] = mint.size.toByte()
        } + mint
        assertEquals(0x01, CardOwner.recordSeen(answer)?.first)
        assertArrayEquals(mint, CardOwner.recordSeen(answer)?.second)
        assertArrayEquals("with its design after the mint", mint, CardOwner.recordSeen(answer + "FX1".toByteArray())?.second)
        assertNull("a length that does not add up", CardOwner.recordSeen(answer + ByteArray(1)))
    }

    /** The question in the phone's own words (NUT13Tests testEachYesIsAskedInThePhonesOwnWords). */
    @Test
    fun eachYesIsAskedInThePhonesOwnWords() {
        fun q(body: Map<String, Any?>) = CardOwner.question(approval(body))!!
        val lim = q(mapOf("label" to "set-limit", "figures" to listOf("tap")))
        assertFalse(lim.askOwner)
        assertTrue(lim.message, lim.message.contains("limit on one payment"))
        val move = q(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin", "units" to listOf("usd"), "card" to cardHex))
        assertTrue(move.message, move.message.contains("https://mint.example.com/Bitcoin") && move.message.contains("dollars"))
        assertTrue("the card is named: ${move.message}", move.message.contains("79be667e"))
        assertTrue("no card named, the next one held up", q(mapOf("label" to "change-pin", "value" to "31323334")).message.contains("next card"))
        for (body in listOf(
            mapOf("label" to "change-pin", "value" to "31323334"), mapOf("label" to "reset", "value" to ""),
            mapOf("label" to "reset", "value" to "03"), mapOf("label" to "set-card", "mint" to "https://m.example"),
            mapOf("label" to "set-owner", "value" to Bytes.hex(g)),
        )) {
            val question = q(body)
            assertTrue("$body", question.askOwner)
            assertFalse(question.reason.isEmpty() || question.title.isEmpty() || question.yes.isEmpty())
            assertFalse("the PIN is never shown", question.message.contains("31323334") || question.message.contains("1234"))
        }
        assertNotEquals(q(mapOf("label" to "reset", "value" to "")).title, q(mapOf("label" to "reset", "value" to "03")).title)
        val alone = q(mapOf("label" to "set-limit", "lift" to true, "card" to cardHex))
        assertFalse(alone.askOwner)
        assertTrue(alone.message, alone.message.contains("lifted for this withdrawal") && alone.message.contains("put back"))
        val reset = q(mapOf("label" to "reset", "value" to "", "lift" to true))
        assertTrue(reset.message, reset.askOwner && reset.message.endsWith(CardOwner.LIFT_WORDS))
        assertFalse(q(mapOf("label" to "reset", "value" to "")).message.contains(CardOwner.LIFT_WORDS))
        // word for word, as iOS writes them
        assertEquals(
            CardOwner.Question(
                "Change this card's limits?",
                "The next card held to this phone. Its daily limit and its allowance without a PIN change to what was just set. The card pays that much without this phone.",
                "Change", false, "",
            ),
            q(mapOf("label" to "set-limit", "figures" to listOf("day", "noPin"))),
        )
        assertEquals(
            CardOwner.Question(
                "Give up this card's change?",
                "The card whose key begins 79be667e. The change it is owed under opening 3 is given up for good.",
                "Give Up", true, "Give up a card's change",
            ),
            q(mapOf("label" to "reset", "value" to "03", "card" to cardHex)),
        )
        assertEquals(
            "The card whose key begins 79be667e. From then on it takes orders only from the wallet whose key begins " +
                "6b17 d1f2 e12c 4247 f8bc e6e5, and no longer from this phone.",
            q(mapOf("label" to "set-owner", "value" to Bytes.hex(g), "card" to cardHex)).message,
        )
    }

    /**
     * A limit of 0 is no limit. The yes to a limit names which figures were set to none (`off`), the dialog says so in
     * words, and a figure set is bound to that: 0 only where the keeper chose no limit, a limit where they chose one
     * (NUT13Tests testNoLimitIsSaidAndBound, iOS a935dcbb).
     */
    @Test
    fun noLimitIsSaidAndBound() {
        val seen = seen(mapOf(Figure.DAY to 0L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val some = approval(mapOf("label" to "set-limit", "figures" to listOf("tap")))
        assertTrue("the limit chosen", CardOwner.matches(limit(0, 500, 50, 97_000), some, seen))
        assertFalse("a yes to a limit is no yes to none", CardOwner.matches(limit(0, 0, 50, 97_000), some, seen))
        val none = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to listOf("tap")))
        assertEquals(listOf(Figure.TAP), none.off)
        assertTrue("no limit, as chosen", CardOwner.matches(limit(0, 0, 50, 97_000), none, seen))
        assertFalse("and no other figure", CardOwner.matches(limit(0, 500, 50, 97_000), none, seen))
        assertNull("only a figure set is set to none", approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to listOf("noPin"))))
        assertNull(approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to listOf("tap", "tap"))))
        assertNull(approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to "tap")))
        assertNull("JSON null is refused, as iOS refuses NSNull", approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to null)))
        assertNull("a lift alone names no figure", approve(mapOf("label" to "set-limit", "lift" to true, "off" to listOf("day"))))
        assertNull("an empty off is read as none", approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "off" to emptyList<String>())).off)
        // the words
        val said = CardOwner.question(some)!!.message
        assertTrue(said, said.contains("Its limit on one payment changes to what was just set"))
        assertFalse(said, said.contains("no limit"))
        val off = CardOwner.question(none)!!.message
        assertTrue(off, off.contains("Its limit on one payment is taken off: no limit"))
        assertFalse(off, off.contains("changes to what was just set"))
        val both = CardOwner.question(approval(mapOf("label" to "set-limit", "figures" to listOf("tap", "noPin"), "off" to listOf("noPin"))))!!.message
        assertTrue(both, both.contains("Its limit on one payment changes") && both.contains("Its allowance without a PIN is taken off"))
        assertEquals(
            "The next card held to this phone. Its daily limit and its limit on one payment are taken off: no limit, so the card pays any amount there without this phone.",
            CardOwner.question(approval(mapOf("label" to "set-limit", "figures" to listOf("day", "tap"), "off" to listOf("day", "tap"))))!!.message,
        )
        // its kept form keeps it: a yes is equal only to a yes with the same figures set to none
        assertNotEquals("a yes to a limit is not the yes to none", some, none)
        assertEquals("a copy keeps it (split, a lift's yes)", listOf(Figure.TAP), none.copy(lift = true).off)
    }

    /**
     * What the dialog can say of a PIN it must not show: that it changes, and how many digits the new one has. And a new
     * owner key by 24 hex characters in groups of four, not 8 (NUT13Tests testThePinAndANewOwnerAreSaidAsFarAsTheAlertCan).
     */
    @Test
    fun thePinAndANewOwnerAreSaidAsFarAsTheDialogCan() {
        fun q(body: Map<String, Any?>) = CardOwner.question(approval(body))!!
        val four = q(mapOf("label" to "change-pin", "value" to "31323334")).message
        assertTrue(four, four.contains("4-digit PIN just typed"))
        assertFalse(four, four.contains("1234"))
        val six = q(mapOf("label" to "change-pin", "value" to "393837363534")).message
        assertTrue(six, six.contains("6-digit PIN"))
        assertFalse(six, six.contains("987654"))
        assertEquals(
            "The next card held to this phone. Its PIN becomes the 4-digit PIN just typed on this phone, and the PIN it has now stops working.",
            four,
        )
        val owner = q(mapOf("label" to "set-owner", "value" to Bytes.hex(g))).message
        assertTrue(owner, owner.contains("begins 6b17 d1f2 e12c 4247 f8bc e6e5, and"))
        assertEquals(24, CardOwner.OWNER_KEY_SHOWN)
    }

    /**
     * "No owner" is taken only from a card whose key this phone has never seen take an owner: a key it has, saying it has
     * none, signs nothing unasked. A card that really is new still sets up with its first limits
     * (NUT13Tests testNoOwnerIsTakenOnlyFromAKeyNeverSetUp).
     */
    @Test
    fun noOwnerIsTakenOnlyFromAKeyNeverSetUp() {
        val request = limit(0, 0xFFFF_FFFFL, 0xFFFF_FFFFL)
        val fresh = CardOwner.Seen(unowned = true, key = key)
        assertTrue("a card never set up, being set up", CardOwner.signsUnasked(request, fresh))
        val known = fresh.copy().also { it.setUpBefore = true }
        assertFalse("a key that took an owner before, saying it has none", CardOwner.signsUnasked(request, known))
        // the list: a key once, the newest last, and no longer than its most
        val a = bytes("03" + "11".repeat(32))
        val b = bytes("02" + "22".repeat(32))
        val list = CardOwner.keepSetUp(CardOwner.keepSetUp(listOf(a), b), a)
        assertEquals(2, list.size)
        assertArrayEquals(b, list[0])
        assertArrayEquals(a, list[1])
        var many: List<ByteArray> = emptyList()
        for (i in 0 until CardOwner.MOST_SET_UP + 3) many = CardOwner.keepSetUp(many, byteArrayOf(0x02) + ByteArray(31) { i.toByte() } + byteArrayOf((i shr 8).toByte()))
        assertEquals(CardOwner.MOST_SET_UP, many.size)
        assertEquals(512, CardOwner.MOST_SET_UP)
    }

    /** A yes to a lift matches a lift and nothing else (NUT13Tests testAYesToALiftMatchesALiftAndNothingElse). */
    @Test
    fun aYesToALiftMatchesALiftAndNothingElse() {
        fun a(body: Map<String, Any?>) = CardOwner.approval(body, 5)
        val alone = a(mapOf("label" to "set-limit", "lift" to true))!!
        assertTrue(alone.lift)
        assertNull(alone.figures)
        assertTrue(a(mapOf("label" to "reset", "value" to "", "lift" to true))!!.lift)
        assertTrue(a(mapOf("label" to "set-card", "mint" to "https://m.example", "lift" to true))!!.lift)
        assertEquals(listOf(Figure.TAP), a(mapOf("label" to "set-limit", "figures" to listOf("tap"), "lift" to true))!!.figures)
        assertNull(a(mapOf("label" to "change-pin", "value" to "31323334", "lift" to true)))
        assertNull("a lift said no to is no shape", a(mapOf("label" to "set-limit", "lift" to false)))
        assertNull(a(mapOf("label" to "set-limit", "lift" to "yes")))
        assertNull("true, not a number", a(mapOf("label" to "set-limit", "lift" to 1.0)))
        assertNull("no figures and no lift is nothing", a(mapOf("label" to "set-limit")))
        val named = a(mapOf("label" to "reset", "value" to "", "lift" to true, "card" to cardHex))!!
        val kept = CardOwner.split(named)
        assertEquals(2, kept.size)
        assertEquals("reset", kept[0].label)
        assertFalse(kept[0].lift)
        assertEquals("set-limit", kept[1].label)
        assertTrue(kept[1].lift)
        assertArrayEquals(key, kept[1].card)
        assertNull(kept[1].figures)
        assertEquals(listOf(alone), CardOwner.split(alone))
        assertEquals(1, CardOwner.split(a(mapOf("label" to "reset", "value" to ""))!!).size)
        val said = seen(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val lift = kept[1]
        assertTrue("a card before 1.23: the day's and the one payment's", CardOwner.matches(limit(0, 0), lift, said))
        assertTrue("1.23: the allowance as the card has it", CardOwner.matches(limit(0, 0, 50, 97_000), lift, said))
        assertFalse("the day's alone, on a card that said a limit on one payment", CardOwner.matches(limit(0), lift, said))
        val dayOnly = seen(mapOf(Figure.DAY to 1000L))
        assertTrue(CardOwner.matches(limit(0), lift, dayOnly))
        assertFalse("and nothing it did not say", CardOwner.matches(limit(0, 0), lift, dayOnly))
        assertFalse("a lift to other figures is no lift", CardOwner.matches(limit(0, 50), lift, said))
        assertFalse("nor a day raised", CardOwner.matches(limit(9_999, 0), lift, said))
        assertFalse("nor an allowance changed", CardOwner.matches(limit(0, 0, 999, 97_000), lift, said))
        assertFalse("nor the limits put back", CardOwner.matches(limit(1000, 200, 50, 97_000), lift, said))
        assertFalse("another card", CardOwner.matches(limit(0, 0, k = other), lift, said))
        assertFalse("the card said nothing of its limits", CardOwner.matches(limit(0, 0), lift, CardOwner.Seen()))
        assertFalse("it is a lift's yes, and no reset's", CardOwner.matches(request(CardOwner.Label.RESET, ByteArray(0)), lift, said))
        val after = CardOwner.seenAfter(limit(0, 0, 50, 97_000), said)
        assertEquals(mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L), after.limits)
        assertFalse("a second lift", CardOwner.matches(limit(0, 0, 50, 97_000), lift, after))
        assertFalse("a card with no limit has none to lift", CardOwner.matches(limit(0, 0), lift, seen(mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L))))
        val tap = a(mapOf("label" to "set-limit", "figures" to listOf("tap")))!!
        assertFalse(CardOwner.matches(limit(0, 0), tap, said))
    }

    /** What the limits were before a lift is what puts them back (NUT13Tests testALiftIsPutBackToWhatTheCardSaidAndNothingElse). */
    @Test
    fun aLiftIsPutBackToWhatTheCardSaidAndNothingElse() {
        val lift = CardOwner.Lift(key, mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val kept = CardOwner.keepLift(listOf(CardOwner.Lift(other, mapOf(Figure.DAY to 5L))), lift)
        val lifted = seen(mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L))
        assertEquals(1, CardOwner.putsBack(limit(1000, 200), kept, lifted))
        assertEquals("with a rate, which is the phone's price", 1, CardOwner.putsBack(limit(1000, 200, 50, 96_000), kept, lifted))
        assertNull("the day's alone leaves the limit on one payment at 0", CardOwner.putsBack(limit(1000), kept, lifted))
        assertNull("another day's limit", CardOwner.putsBack(limit(2000, 200), kept, lifted))
        assertNull("the one payment's left lifted", CardOwner.putsBack(limit(1000, 0), kept, lifted))
        assertNull("another allowance", CardOwner.putsBack(limit(1000, 200, 999, 96_000), kept, lifted))
        assertNull("a card with no lift kept", CardOwner.putsBack(limit(1000, 200, k = bytes("03" + "22".repeat(32))), kept, lifted))
        assertNull(CardOwner.putsBack(request(CardOwner.Label.RESET, ByteArray(0)), kept, lifted))
        val holding = seen(mapOf(Figure.DAY to 700L, Figure.TAP to 100L, Figure.NO_PIN to 50L))
        assertNull("a card not lifted", CardOwner.putsBack(limit(1000, 200), kept, holding))
        assertNull(CardOwner.putsBack(limit(1000, 200), kept, CardOwner.Seen()))
        assertNull("nor one whose limit on one payment is not known", CardOwner.putsBack(limit(1000, 200), kept, seen(mapOf(Figure.DAY to 0L, Figure.NO_PIN to 50L))))
        assertTrue(CardOwner.holds(lift, mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)))
        assertFalse(CardOwner.holds(lift, mapOf(Figure.DAY to 1000L, Figure.TAP to 0L, Figure.NO_PIN to 50L)))
        val newer = CardOwner.keepLift(kept, CardOwner.Lift(key, mapOf(Figure.DAY to 3000L)))
        assertEquals(2, newer.size)
        assertNull(CardOwner.putsBack(limit(1000, 200), newer, lifted))
        assertEquals(1, CardOwner.putsBack(limit(3000), newer, lifted))
        assertFalse(CardOwner.mayLift(key, lifted, kept))
        assertTrue(CardOwner.mayLift(key, seen(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)), kept))
        assertTrue(CardOwner.mayLift(bytes("03" + "22".repeat(32)), lifted, kept))
        assertEquals("a card that said its day's alone", mapOf(Figure.DAY to 7L), CardOwner.Lift(key, mapOf(Figure.DAY to 7L)).figures)
        // kept and read back as the phone keeps it
        val back = kept.map { io.islandbitcoin.foxy.bridge.CardOwnerGate.liftOf(io.islandbitcoin.foxy.bridge.CardOwnerGate.liftMap(it).mapValues { (_, v) -> if (v is Long) v.toDouble() else v })!! }
        assertEquals(kept, back)
        assertEquals("sixteen at the most", 16, (1..20).fold(emptyList<CardOwner.Lift>()) { acc, i -> CardOwner.keepLift(acc, CardOwner.Lift(bytes("02" + "%064x".format(i)), mapOf(Figure.DAY to 1L))) }.size)
    }

    /** cardOwnerSign's `refundIndex`, read as iOS reads it (NUT13.swift `signRequest`): set-card only, a whole number 0 to 2^31 - 1. */
    @Test
    fun aRefundIndexIsAWholeNumberForARecordOnly() {
        val mint = "https://mint.example.com".toByteArray()
        val base = mapOf("key" to cardHex, "label" to "set-card", "nonce" to "00".repeat(16), "value" to Bytes.hex(record(0x00, mint)))
        assertNull("none given", CardOwner.signRequest(base)!!.refundIndex)
        assertEquals(7L, CardOwner.signRequest(base + ("refundIndex" to 7.0))!!.refundIndex)
        // an index the wallet walks to find its own lock keys (P2PK.LAST_SCANNED), so money a card sends back lands where it looks
        assertEquals(0L, CardOwner.signRequest(base + ("refundIndex" to 0.0))!!.refundIndex)
        assertEquals(P2PK.LAST_SCANNED - 1, CardOwner.signRequest(base + ("refundIndex" to (P2PK.LAST_SCANNED - 1).toDouble()))!!.refundIndex)
        assertEquals(20_000L, P2PK.LAST_SCANNED)
        for (bad in listOf(-1.0, P2PK.LAST_SCANNED.toDouble(), 2_000_000_000.0, 2147483647.0, 2147483648.0, 1.5, Double.NaN, "7", true, null)) {
            assertNull("$bad", CardOwner.signRequest(base + ("refundIndex" to bad)))
        }
        val reset = mapOf("key" to cardHex, "label" to "reset", "nonce" to "00".repeat(16), "value" to "")
        assertNull("a reset takes none", CardOwner.signRequest(reset + ("refundIndex" to 1.0)))
    }
}
