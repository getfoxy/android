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
     * "No owner" signs nothing unasked, from any key: a phone restored from the words has no list of the cards it set
     * up, so a relay of its own card saying it has no owner would otherwise be signed any limit (red team 2026-11-19). A
     * new card's first numbers go on under its PIN (SET_LIMIT_PIN) before the claim (NUT13Tests
     * testNoOwnerIsNeverTakenAtItsWord, iOS 1a7de815).
     */
    @Test
    fun noOwnerIsNeverTakenAtItsWord() {
        val request = limit(0, 0xFFFF_FFFFL, 0xFFFF_FFFFL)
        val fresh = CardOwner.Seen(unowned = true, key = key)
        assertFalse("a key this phone has no note of (a phone restored from the words), saying it has none", CardOwner.signsUnasked(request, fresh))
        val any = CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 },
            u32(0) + u32(0xFFFF_FFFFL) + u32(0xFFFF_FFFFL) + byteArrayOf(7) + u32(1))
        assertFalse("nor any limit and a rate of 1 in the form of 2.3", CardOwner.signsUnasked(any, fresh))
        val known = fresh.copy().also { it.setUpBefore = true }
        assertFalse("a key that took an owner before, saying it has none", CardOwner.signsUnasked(request, known))
        // the list: a key once, the newest last, and no longer than its most
        val a = bytes("03" + "11".repeat(32))
        val b = bytes("02" + "22".repeat(32))
        val list = CardOwner.keepSetUp(CardOwner.keepSetUp(listOf(a), b), a)
        assertEquals(2, list.size)
        assertArrayEquals(b, list[0])
        assertArrayEquals(a, list[1])
        // none is pushed out (iOS f54e2b2a): once full a new key is not kept, and the keeper's card stays however many others are set up
        var many: List<ByteArray> = listOf(a)
        for (i in 0 until CardOwner.MOST_SET_UP + 3) many = CardOwner.keepSetUp(many, byteArrayOf(0x02) + ByteArray(31) { i.toByte() } + byteArrayOf((i shr 8).toByte()))
        assertEquals(CardOwner.MOST_SET_UP, many.size)
        assertEquals(512, CardOwner.MOST_SET_UP)
        assertArrayEquals("the first card set up is still kept", a, many.first())
        val late = byteArrayOf(0x02) + ByteArray(31) { CardOwner.MOST_SET_UP.toByte() } + byteArrayOf((CardOwner.MOST_SET_UP shr 8).toByte())
        assertTrue("the 513th is not", many.none { it.contentEquals(late) })
        assertArrayEquals("one kept already moves to the end", a, CardOwner.keepSetUp(many, a).last())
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
