package io.islandbitcoin.foxy.keychain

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
 * The keeper's yes before a card of 2.3 is held up (iOS Build 27, ca41d6c9): a limit's yes carries the number of each
 * figure and its unit, and binds them; a rate written unasked is held near the card's own; the rate alone; a yes to
 * one figure leaves no other lifted; a figure set in dollars re-pegged at another price; every card question armed and
 * paused; the dialog's words. Ported case for case from FoxyTests/NUT13Tests.swift at ca41d6c9
 * (testAnApprovalTakesTheShapeItsLabelNames through testEveryCardQuestionIsArmedAndPaused).
 */
class CardOwnerLimitsTest {
    private fun bytes(hex: String): ByteArray = Bytes.fromHex(hex) ?: error("not hex: $hex")
    private val cardHex = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val key = bytes(cardHex)
    private val other = bytes("03" + "11".repeat(32))
    private val nonce = ByteArray(16) { 7 }
    private val g = "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"

    private fun approve(body: Map<String, Any?>, at: Long = 1_000): CardOwner.Approval? = CardOwner.approval(body, at)
    private fun approval(body: Map<String, Any?>, at: Long = 0): CardOwner.Approval = CardOwner.approval(body, at) ?: error("no approval for $body")
    private fun q(body: Map<String, Any?>) = CardOwner.question(approval(body))!!

    private fun u32(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private val seven = byteArrayOf(7)
    private fun v(vararg parts: ByteArray): ByteArray = parts.fold(ByteArray(0)) { a, b -> a + b }
    private fun request(value: ByteArray, k: ByteArray = key, label: CardOwner.Label = CardOwner.Label.SET_LIMIT) = CardOwner.SignRequest(k, label, nonce, value)

    /** A card of 2.3 as it said itself in this tap: its limits, its rate, its budget, and dollars unless said. */
    private fun said(limits: Map<Figure, Long>?, rate: Long? = 97_000, unit: Int? = 0x01): CardOwner.Seen =
        // the rate the keeper agreed to is the card's own, as for a card read at its first owner's read
        // a card that proved its key in this tap (FOXY-HIGH-16)
        CardOwner.Seen(limits = limits, unit = unit, rate = rate, budget = 7, said = rate, agreed = rate?.takeIf { it > 0 }, proved = true)

    @Test
    fun aNewOwnerKeyMayCarryTheHeaderThatAnchorsTheCardsClock() {
        val key = bytes(g)
        assertTrue(CardOwner.isOwnerKey(key))
        assertTrue("and with the header that anchors the card's clock after it", CardOwner.isOwnerKey(key + ByteArray(80) { 0x66 }))
        assertFalse("not with 79 bytes after it", CardOwner.isOwnerKey(key + ByteArray(79) { 0x66 }))
        assertFalse("nor 81", CardOwner.isOwnerKey(key + ByteArray(81) { 0x66 }))
        val offCurve = key.copyOf().also { it[64] = (it[64].toInt() xor 1).toByte() }
        assertFalse(CardOwner.isOwnerKey(offCurve + ByteArray(80) { 0x66 }))
        assertFalse(CardOwner.isOwnerKey(byteArrayOf(0x04) + ByteArray(64) { 0x55 } + ByteArray(80) { 0x66 }))
    }

    @Test
    fun anApprovalTakesTheShapeItsLabelNames() {
        assertArrayEquals("1234".toByteArray(), approve(mapOf("label" to "change-pin", "value" to "31323334"))?.value)
        assertNull("three digits", approve(mapOf("label" to "change-pin", "value" to "313233")))
        assertArrayEquals(ByteArray(0), approve(mapOf("label" to "reset", "value" to ""))?.value)
        assertArrayEquals(key, approve(mapOf("label" to "reset", "value" to "03", "card" to cardHex))?.card)
        assertNull(approve(mapOf("label" to "reset", "value" to "08")))
        assertNull("no point on the curve", approve(mapOf("label" to "set-owner", "value" to "04" + "55".repeat(64))))
        assertNull("a top-up is asked nothing", approve(mapOf("label" to "load")))
        assertNull("nor a refresh: a block header moves nothing the keeper chose", approve(mapOf("label" to "refresh", "value" to "11".repeat(80))))
        assertNull(approve(mapOf("label" to "lock")))
        val move = approve(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin", "units" to listOf("usd"), "card" to cardHex, "keep" to true))!!
        assertArrayEquals("https://mint.example.com/Bitcoin".toByteArray(), move.mint)
        assertArrayEquals(byteArrayOf(0x01), move.units)
        assertTrue(move.keep)
        assertNull("a kept move names its card", approve(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "keep" to true)))
        assertNull("a mint is printable and has no spaces", approve(mapOf("label" to "set-card", "mint" to "x.com Nothing changes")))
        assertNull(approve(mapOf("label" to "set-card", "mint" to "https://m.example", "units" to listOf("eur"))))
        assertNotNull("a mint of 77 bytes", approve(mapOf("label" to "set-card", "mint" to "https://" + "m".repeat(69))))
        assertNull("a mint of 78 bytes", approve(mapOf("label" to "set-card", "mint" to "https://" + "m".repeat(70))))
        assertEquals(145, approve(mapOf("label" to "set-owner", "value" to g + "66".repeat(80)))?.value?.size)
        assertNull("no point, with a header", approve(mapOf("label" to "set-owner", "value" to "04" + "55".repeat(64) + "66".repeat(80))))
        val both = approve(mapOf("label" to "set-limit", "figures" to listOf("day", "noPin"), "numbers" to mapOf("day" to 2000.0, "noPin" to 500.0), "unit" to "usd"))!!
        assertEquals(listOf(Figure.DAY, Figure.NO_PIN), both.figures)
        assertEquals(mapOf(Figure.DAY to 2000L, Figure.NO_PIN to 500L), both.numbers)
        assertEquals(true, both.cents)
        assertEquals(false, approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 5000.0), "unit" to "sat"))?.cents)
        assertNull(approve(mapOf("label" to "set-limit", "figures" to listOf("day", "day"), "numbers" to mapOf("day" to 1.0), "unit" to "sat")))
        assertNull(approve(mapOf("label" to "set-limit", "figures" to emptyList<String>(), "numbers" to emptyMap<String, Any>(), "unit" to "sat")))
        assertNull("the rate is the phone's price, not a figure the keeper sets",
            approve(mapOf("label" to "set-limit", "figures" to listOf("rate"), "numbers" to mapOf("rate" to 1.0), "unit" to "sat")))
        assertNull("a card's key is a compressed key", approve(mapOf("label" to "reset", "value" to "", "card" to "04" + cardHex.drop(2))))
        // Android's reading of what iOS reads as NSNull or another type: refused, never taken as absent
        assertNull("card: null is no card", approve(mapOf("label" to "reset", "value" to "", "card" to null)))
        assertNull("lift: null", approve(mapOf("label" to "set-limit", "lift" to null)))
        assertNull("figures: null with a lift", approve(mapOf("label" to "set-limit", "lift" to true, "figures" to null)))
        assertNull("no label", approve(mapOf("value" to "31323334")))
    }

    @Test
    fun aYesToALimitCarriesItsNumbers() {
        val tap = mapOf<String, Any?>("label" to "set-limit", "figures" to listOf("tap"), "unit" to "usd")
        fun with(extra: Map<String, Any?>) = approve(tap + extra)
        assertEquals(mapOf(Figure.TAP to 1000L), with(mapOf("numbers" to mapOf("tap" to 1000.0)))?.numbers)
        assertEquals("the most a card holds", mapOf(Figure.TAP to 4_294_967_295L), with(mapOf("numbers" to mapOf("tap" to 4_294_967_295.0)))?.numbers)
        assertNull("no numbers", approve(tap))
        assertNull("no number for the figure named", with(mapOf("numbers" to emptyMap<String, Any>())))
        assertNull("a number for another figure", with(mapOf("numbers" to mapOf("noPin" to 1000.0))))
        assertNull("a number for a figure not named", with(mapOf("numbers" to mapOf("tap" to 1000.0, "noPin" to 5.0))))
        assertNull("below nothing", with(mapOf("numbers" to mapOf("tap" to -1.0))))
        assertNull("more than a card holds", with(mapOf("numbers" to mapOf("tap" to 4_294_967_296.0))))
        assertNull("not whole", with(mapOf("numbers" to mapOf("tap" to 10.5))))
        assertNull("a number, not text", with(mapOf("numbers" to mapOf("tap" to "1000"))))
        assertNull("a number, not true", with(mapOf("numbers" to mapOf("tap" to true))))
        assertNull(with(mapOf("numbers" to "1000")))
        assertNull("0 is no limit, and only a figure named in off is set to none", with(mapOf("numbers" to mapOf("tap" to 0.0))))
        assertNull("and a figure named in off is set to 0", with(mapOf("numbers" to mapOf("tap" to 1000.0), "off" to listOf("tap"))))
        assertEquals(listOf(Figure.TAP), with(mapOf("numbers" to mapOf("tap" to 0.0), "off" to listOf("tap")))?.off)
        assertNull("no unit", approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 1000.0))))
        assertNull("a unit that is neither", approve(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 1000.0), "unit" to "eur")))
        assertNull("a lift alone carries none", approve(mapOf("label" to "set-limit", "lift" to true))?.numbers)
    }

    @Test
    fun aSignatureMatchesOnlyTheYesItWasGiven() {
        val none = CardOwner.Seen()
        val pin = approval(mapOf("label" to "change-pin", "value" to "31323334"))
        assertTrue(CardOwner.matches(request("1234".toByteArray(), label = CardOwner.Label.CHANGE_PIN), pin, none))
        assertFalse("another PIN", CardOwner.matches(request("9999".toByteArray(), label = CardOwner.Label.CHANGE_PIN), pin, none))
        assertFalse("another command", CardOwner.matches(request(ByteArray(0), label = CardOwner.Label.RESET), pin, none))
        val named = approval(mapOf("label" to "reset", "value" to "", "card" to cardHex))
        assertTrue(CardOwner.matches(request(ByteArray(0), label = CardOwner.Label.RESET), named, none))
        assertFalse("another card", CardOwner.matches(request(ByteArray(0), other, CardOwner.Label.RESET), named, none))
        assertFalse("a let-go is not a reset", CardOwner.matches(request(byteArrayOf(2), label = CardOwner.Label.RESET), named, none))
        // a limit: the figure chosen at its number, and every other figure the card's own, as it said in this tap
        val day = approval(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000.0), "unit" to "usd"))
        val seen = said(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val dollars = CardOwner.Seen(unit = 0x01)
        assertTrue("the day's alone needs no figure the card said", CardOwner.matches(request(u32(5000)), day, dollars))
        assertFalse("but its unit, which says what the number is in", CardOwner.matches(request(u32(5000)), day, none))
        assertTrue(CardOwner.matches(request(v(u32(5000), u32(200), u32(50), seven, u32(97_000))), day, seen))
        assertFalse("another number", CardOwner.matches(request(v(u32(5001), u32(200), u32(50), seven, u32(97_000))), day, seen))
        assertFalse("a figure not chosen, raised behind the keeper's back", CardOwner.matches(request(v(u32(5000), u32(9_999), u32(50), seven, u32(97_000))), day, seen))
        assertFalse("and with nothing said by the card, no", CardOwner.matches(request(v(u32(5000), u32(200))), day, none))
    }

    @Test
    fun whatSignsUnaskedChangesNothingTheKeeperChose() {
        assertFalse("the card said nothing", CardOwner.signsUnasked(request(v(u32(1), u32(2), u32(3), seven, u32(4))), CardOwner.Seen()))
        val seen = said(mapOf(Figure.DAY to 1L, Figure.TAP to 2L, Figure.NO_PIN to 3L), rate = 95_000)
        // (the figures kept as the keeper's: what the card says in a tap is not, AND-H10)
        val keptFigures = listOf(CardOwner.Peg(key, 1, 2, 3, 95_000))
        assertTrue("the rate, near the card's own", CardOwner.signsUnasked(request(v(u32(1), u32(2), u32(3), seven, u32(96_000))), seen, keptFigures))
        assertFalse("with no figures kept, the card's own are asked (AND-H10)", CardOwner.signsUnasked(request(v(u32(1), u32(2), u32(3), seven, u32(96_000))), seen))
        assertFalse(CardOwner.signsUnasked(request(v(u32(9), u32(2), u32(3), seven, u32(96_000))), seen, keptFigures))
        assertFalse("only a rate's own form", CardOwner.signsUnasked(request(v(u32(1), u32(2))), seen))
        assertFalse("the sixteen bytes of a card before 2.3 are no limit at all", CardOwner.Label.SET_LIMIT.accepts(ByteArray(16)))
        val setUp = CardOwner.Seen(unowned = true)
        assertFalse("a card that says it has no owner is not taken at its word: its first numbers go on under its PIN (iOS 1a7de815)",
            CardOwner.signsUnasked(request(v(u32(0), u32(500), u32(100))), setUp))
        for (label in listOf(CardOwner.Label.CHANGE_PIN, CardOwner.Label.RESET, CardOwner.Label.SET_OWNER)) {
            assertFalse(label.raw, CardOwner.signsUnasked(request(if (label == CardOwner.Label.CHANGE_PIN) "1234".toByteArray() else ByteArray(0), label = label), setUp))
        }
        // REFRESH (Build 27): for the card held, which said in this tap that it has an owner
        // its time (bytes 68 to 71) within 3 h of this phone's clock (FOXY-HIGH-17)
        val header = ByteArray(80) { 0x11 }
        val now = 0x11111111L
        val refresh = request(header, label = CardOwner.Label.REFRESH)
        assertFalse("a card that said nothing", CardOwner.signsUnasked(refresh, CardOwner.Seen()))
        assertFalse("its owner said, its key not", CardOwner.signsUnasked(refresh, CardOwner.Seen(owned = true)))
        assertTrue(CardOwner.signsUnasked(refresh, CardOwner.Seen(owned = true, key = key), nowS = now))
        assertFalse("a header 3 h and a second from the clock", CardOwner.signsUnasked(refresh, CardOwner.Seen(owned = true, key = key), nowS = now + CardOwner.REFRESH_FRESH_S + 1))
        assertFalse("another card's key", CardOwner.signsUnasked(refresh, CardOwner.Seen(owned = true, key = other)))
        assertFalse("a card with no owner", CardOwner.signsUnasked(refresh, CardOwner.Seen(unowned = true, key = key)))
        assertFalse("a refresh is never a yes's", CardOwner.matches(refresh, approval(mapOf("label" to "set-limit", "lift" to true)), CardOwner.Seen(owned = true, key = key)))
    }

    @Test
    fun theCardsOwnAnswersOfA23CardAreRead() {
        val info = ByteArray(51)
        info[16] = 1
        u32(1000).copyInto(info, 12)
        u32(200).copyInto(info, 30)
        u32(50).copyInto(info, 34)
        // a card of 2.3 asked with P1 = 4: 59 bytes; every capability, so its limit on one payment is said only after the grant
        val all = info + byteArrayOf(0, 0, 0, 0, 0xFF.toByte(), 0x03, 0x01, 0x2C)
        all[0] = 2
        all[1] = 3
        all[6] = 0xFF.toByte()
        assertEquals(mapOf(Figure.DAY to 1000L, Figure.NO_PIN to 50L, Figure.TAP to 200L), CardOwner.limitsSeen(all, granted = true))
        assertEquals(mapOf(Figure.DAY to 1000L, Figure.NO_PIN to 50L), CardOwner.limitsSeen(all, granted = false))
        assertEquals("asked with P1 = 2: 43 bytes", mapOf(Figure.DAY to 1000L, Figure.NO_PIN to 50L, Figure.TAP to 200L), CardOwner.limitsSeen(info.copyOf(43), granted = true))
        assertTrue(CardOwner.ownedSeen(all))
        assertFalse(CardOwner.unownedSeen(all))
        all[16] = 0
        assertTrue(CardOwner.unownedSeen(all))
        assertFalse(CardOwner.ownedSeen(all))
        assertFalse("60 bytes are no answer", CardOwner.unownedSeen(all + byteArrayOf(0)))
        assertNull(CardOwner.limitsSeen(all + byteArrayOf(0), granted = true))
        assertNull("nor 57", CardOwner.limitsSeen(all.copyOf(57), granted = true))
        assertFalse("another byte than 0 or 1 is neither", CardOwner.ownedSeen(all.also { it[16] = 2 }) || CardOwner.unownedSeen(all))
    }

    @Test
    fun noLimitIsSaidAndBound() {
        val seen = said(mapOf(Figure.DAY to 0L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val some = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "usd"))
        assertTrue("the limit chosen", CardOwner.matches(request(v(u32(0), u32(500), u32(50), seven, u32(97_000))), some, seen))
        assertFalse("a yes to a limit is no yes to none", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(97_000))), some, seen))
        val none = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 0.0), "unit" to "usd", "off" to listOf("tap")))
        assertEquals(listOf(Figure.TAP), none.off)
        assertTrue("no limit, as chosen", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(97_000))), none, seen))
        assertFalse("and no other figure", CardOwner.matches(request(v(u32(0), u32(500), u32(50), seven, u32(97_000))), none, seen))
        val zero = mapOf<String, Any?>("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 0.0), "unit" to "usd")
        assertNull("only a figure set is set to none", CardOwner.approval(zero + ("off" to listOf("noPin")), 0))
        assertNull(CardOwner.approval(zero + ("off" to listOf("tap", "tap")), 0))
        assertNull(CardOwner.approval(zero + ("off" to "tap"), 0))
        assertNull("a lift alone names no figure", CardOwner.approval(mapOf("label" to "set-limit", "lift" to true, "off" to listOf("day")), 0))
        val sayingSome = CardOwner.question(some)!!.message
        assertTrue(sayingSome, sayingSome.contains("Its limit on one payment changes to $5."))
        assertFalse(sayingSome, sayingSome.contains("no limit"))
        val off = CardOwner.question(none)!!.message
        assertTrue(off, off.contains("Its limit on one payment is taken off: no limit"))
        assertFalse(off, off.contains("changes to"))
        val both = CardOwner.question(approval(mapOf("label" to "set-limit", "figures" to listOf("tap", "noPin"), "numbers" to mapOf("tap" to 1250.0, "noPin" to 0.0),
            "unit" to "usd", "off" to listOf("noPin"))))!!.message
        assertTrue(both, both.contains("Its limit on one payment changes") && both.contains("Its allowance without a PIN is taken off"))
    }

    /** A yes to a limit binds the number the keeper chose, and the dialog says it (NUT13Tests testAYesToALimitBindsItsNumber). */
    @Test
    fun aYesToALimitBindsItsNumber() {
        val seen = said(mapOf(Figure.DAY to 2_000L, Figure.TAP to 1_000L, Figure.NO_PIN to 500L)).also { it.key = key }
        val yes = approval(mapOf("label" to "set-limit", "figures" to listOf("noPin"), "numbers" to mapOf("noPin" to 1_000.0), "unit" to "usd", "card" to cardHex))
        assertTrue("what the keeper typed: \$10 without a PIN", CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(1_000))), yes, seen))
        assertFalse("\$42,949,672.95 without a PIN", CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(0xFFFF_FFFFL))), yes, seen))
        assertFalse("a cent more", CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(1_001))), yes, seen))
        assertTrue("the same number in cents, with the rate", CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(1_000), seven, u32(97_000))), yes, seen))
        assertFalse("a value that leaves out the figure named", CardOwner.matches(request(v(u32(2_000), u32(1_000))), yes, seen))
        assertTrue(CardOwner.question(yes)!!.message.contains("Its allowance without a PIN changes to $10."))
        val dayYes = approval(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 3_000.0), "unit" to "usd"))
        assertFalse("the day's figure likewise", CardOwner.matches(request(v(u32(0xFFFF_FFFFL), u32(1_000), u32(500))), dayYes, seen))
        assertTrue(CardOwner.matches(request(v(u32(3_000), u32(1_000), u32(500))), dayYes, seen))
        // the unit is bound
        val satsYes = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 5_000.0), "unit" to "sat"))
        assertFalse("5,000 sats said, \$50 written", CardOwner.matches(request(v(u32(2_000), u32(5_000))), satsYes, seen))
        val bitcoin = said(mapOf(Figure.DAY to 2_000L, Figure.TAP to 1_000L, Figure.NO_PIN to 500L), unit = 0x00)
        assertTrue(CardOwner.matches(request(v(u32(2_000), u32(5_000))), satsYes, bitcoin))
        assertFalse("\$50 said, 5,000 sats written", CardOwner.matches(request(v(u32(2_000), u32(5_000))),
            approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 5_000.0), "unit" to "usd")), bitcoin))
        val unread = said(mapOf(Figure.DAY to 2_000L, Figure.TAP to 1_000L, Figure.NO_PIN to 500L), unit = null)
        assertFalse("a card whose record was not read in the tap", CardOwner.matches(request(v(u32(2_000), u32(5_000))), satsYes, unread))
        assertTrue(CardOwner.question(satsYes)!!.message.contains("changes to 5,000 sats."))
        assertEquals("$42,949,672.95", CardOwner.amount(0xFFFF_FFFFL, cents = true))
        assertEquals("$10", CardOwner.amount(1_000, cents = true))
        assertEquals("$12.05", CardOwner.amount(1_205, cents = true))
        assertEquals("$0.99", CardOwner.amount(99, cents = true))
        assertEquals("$1,234,567.89", CardOwner.amount(123_456_789, cents = true))
        assertEquals("1 sat", CardOwner.amount(1, cents = false))
        assertEquals("1,000,000 sats", CardOwner.amount(1_000_000, cents = false))
        assertEquals("999 sats", CardOwner.amount(999, cents = false))
        val two = approval(mapOf("label" to "set-limit", "figures" to listOf("tap", "noPin"), "numbers" to mapOf("tap" to 1_000.0, "noPin" to 250.0), "unit" to "usd"))
        val twoSaid = CardOwner.question(two)!!.message
        assertTrue(twoSaid, twoSaid.contains("Its limit on one payment changes to $10. Its allowance without a PIN changes to $2.50."))
        assertTrue(CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(250))), two, seen))
        assertFalse(CardOwner.matches(request(v(u32(2_000), u32(1_000), u32(251))), two, seen))
        assertFalse(CardOwner.matches(request(v(u32(2_000), u32(999), u32(250))), two, seen))
    }

    /** A rate written unasked is near the card's own; the rate alone; a figure re-pegged (NUT13Tests testARateWrittenUnaskedIsNearTheCardsOwn). */
    @Test
    fun aRateWrittenUnaskedIsNearTheCardsOwn() {
        val own = v(u32(1), u32(2), u32(3))
        val seen = CardOwner.Seen(limits = mapOf(Figure.DAY to 1L, Figure.TAP to 2L, Figure.NO_PIN to 3L), proved = true)
        assertFalse("the card said no rate in this tap", CardOwner.signsUnasked(request(v(own, seven, u32(1000))), seen))
        seen.rate = 0
        seen.said = 0
        seen.budget = 7
        seen.unit = 0x01
        assertFalse("a card with none: its first rate is asked", CardOwner.signsUnasked(request(v(own, seven, u32(1000))), seen))
        assertTrue("and none written again is no change", CardOwner.signsUnasked(request(v(own, seven, u32(0))), seen, listOf(CardOwner.Peg(key, 1, 2, 3))))
        assertFalse("but not with no figures kept (AND-H10)", CardOwner.signsUnasked(request(v(own, seven, u32(0))), seen))
        seen.rate = 1000
        seen.said = 1000
        assertFalse("a card's own rate with none agreed: the keeper is asked (10% everywhere)", CardOwner.signsUnasked(request(v(own, seven, u32(1000))), seen))
        seen.agreed = 1000
        // the card's figures kept as the keeper's (AND-H10)
        val kept1 = listOf(CardOwner.Peg(key, 1, 2, 3))
        assertTrue(CardOwner.signsUnasked(request(v(own, seven, u32(1000))), seen, kept1))
        // 10% of the price (100,000,000 / rate) either way (iOS f54e2b2a): 1,111 is a price 10% under the agreed one, 910 9.9% over
        assertTrue("a price 10% under the agreed one", CardOwner.signsUnasked(request(v(own, seven, u32(1111))), seen, kept1))
        assertTrue("a price 9.9% over it", CardOwner.signsUnasked(request(v(own, seven, u32(910))), seen, kept1))
        for (far in listOf(1112L, 909L, 900L, 2000L, 500L, 1L, 0L, 0xFFFF_FFFFL)) assertFalse("$far", CardOwner.signsUnasked(request(v(own, seven, u32(far))), seen, kept1))
        assertFalse("another rollover budget", CardOwner.signsUnasked(request(v(own, byteArrayOf(30), u32(1000))), seen, kept1))
        seen.window = 1
        assertTrue("the switch as the card has it", CardOwner.signsUnasked(request(v(own, seven, u32(1000), byteArrayOf(1))), seen, kept1))
        assertFalse("the switch turned back on", CardOwner.signsUnasked(request(v(own, seven, u32(1000), byteArrayOf(0))), seen, kept1))
        // a figure set in dollars, re-pegged at another price: within half and twice of the sats the keeper set it at
        seen.unit = 0x00
        val peg = CardOwner.Peg(key, 1, 2, 3)
        assertTrue("the one payment's, doubled", CardOwner.signsUnasked(request(v(u32(1), u32(4), u32(3), seven, u32(1000))), seen, listOf(peg)))
        assertFalse("more than twice", CardOwner.signsUnasked(request(v(u32(1), u32(5), u32(3), seven, u32(1000))), seen, listOf(peg)))
        assertFalse("no peg", CardOwner.signsUnasked(request(v(u32(1), u32(4), u32(3), seven, u32(1000))), seen))
        assertFalse("a figure past twice its peg", CardOwner.signsUnasked(request(v(u32(3), u32(2), u32(3), seven, u32(1000))), seen, listOf(peg)))
        assertFalse("a figure not kept", CardOwner.signsUnasked(request(v(u32(1), u32(4), u32(3), seven, u32(1000))), seen, listOf(CardOwner.Peg(key, null, 2, 3))))
        assertFalse("another card's peg", CardOwner.signsUnasked(request(v(u32(1), u32(4), u32(3), seven, u32(1000))), seen, listOf(CardOwner.Peg(other, null, 2, null))))
        val cents = seen.copy().also { it.unit = 0x01 }
        assertFalse("a dollar card's never move", CardOwner.signsUnasked(request(v(u32(1), u32(4), u32(3), seven, u32(1000))), cents, listOf(peg)))
        seen.window = null
        seen.unit = 0x01
        assertTrue(CardOwner.rateNear(0xFFFF_FFFFL, 0xFFFF_FFFFL))
        assertFalse("no overflow", CardOwner.rateNear(0xFFFF_FFFFL, 1))
        assertFalse("a card that says it has no owner is given no limits or rate with nobody asked (iOS 1a7de815)",
            CardOwner.signsUnasked(request(v(u32(9), u32(9), u32(9), seven, u32(0xFFFF_FFFFL))), CardOwner.Seen(unowned = true)))
        // read from the card's own answer, to its owner's grant
        val info = ByteArray(51)
        u32(1000).copyInto(info, 44)
        assertNull("zeros to anyone but its owner", CardOwner.rateSeen(info, granted = false))
        assertEquals(1000L, CardOwner.rateSeen(info, granted = true))
        assertEquals(1000L, CardOwner.rateSeen(info + ByteArray(4), granted = true))
        assertEquals("a card of 2.3's 59", 1000L, CardOwner.rateSeen(info + ByteArray(8), granted = true))
        assertNull("a card before 1.23 says none", CardOwner.rateSeen(info.copyOf(42), granted = true))
        assertEquals("none yet", 0L, CardOwner.rateSeen(ByteArray(51), granted = true))
        // a lift and a put-back: the rate near the card's own
        val lift = approval(mapOf("label" to "set-limit", "lift" to true))
        seen.limits = mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)
        assertTrue(CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(1000))), lift, seen))
        assertFalse("a lift with a rate far off", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(0xFFFF_FFFFL))), lift, seen))
        val noRate = seen.copy().also { it.rate = null }
        assertFalse("a card that said no rate", CardOwner.isLift(request(v(u32(0), u32(0), u32(50), seven, u32(1000))), noRate))
        assertTrue("a short limit carries none", CardOwner.isLift(request(v(u32(0), u32(0))), noRate))
        val kept = listOf(CardOwner.Lift(key, mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)))
        val lifted = seen.copy().also { it.limits = mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L) }
        assertEquals(0, CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(1050))), kept, lifted))
        assertNull("put back with a rate far off", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(0xFFFF_FFFFL))), kept, lifted))
        lifted.rate = null
        assertNull("nor where the card said none", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(1000))), kept, lifted))
        // a yes: the rate the keeper was shown, or one near the card's own
        val limit = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "usd"))
        assertNull(limit.rate)
        assertTrue(CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(1050))), limit, seen))
        assertFalse("a far rate the keeper was not shown", CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(3000))), limit, seen))
        assertFalse("nor any, the card having said none", CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(1000))), limit, noRate))
        val shown = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "usd", "rate" to 2000.0))
        assertEquals(2000L, shown.rate)
        assertTrue(CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(2000))), shown, seen))
        assertTrue("shown, it needs no rate said", CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(2000))), shown, noRate))
        assertTrue("or the card's own kept", CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(1000))), shown, seen))
        assertFalse(CardOwner.matches(request(v(u32(1000), u32(500), u32(50), seven, u32(3000))), shown, seen))
        assertFalse("and the number still bound", CardOwner.matches(request(v(u32(1000), u32(9), u32(50), seven, u32(2000))), shown, seen))
        // the rate alone: that rate, every figure the card's own
        val alone = approval(mapOf("label" to "set-limit", "rate" to 2000.0))
        assertNull(alone.figures)
        assertFalse(alone.lift)
        assertEquals(listOf(alone), CardOwner.split(alone))
        assertTrue(CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(2000))), alone, seen))
        assertTrue("a card's first rate", CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(2000))), alone, noRate))
        assertFalse("and no figure changed", CardOwner.matches(request(v(u32(1000), u32(9), u32(50), seven, u32(2000))), alone, seen))
        assertFalse("another rate", CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(2500))), alone, seen))
        assertFalse("not even the card's own", CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(1000))), alone, seen))
        assertFalse("a short limit takes no rate", CardOwner.matches(request(v(u32(1000), u32(200))), alone, seen))
        assertFalse("nor a card that said no figures", CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(2000))), alone, CardOwner.Seen()))
        // and only 100 to 20,000 sats a dollar, $1,000,000 to $5,000 for one bitcoin (iOS f54e2b2a): no alert names "$0" or "$1"
        for (bad in listOf<Any?>(0.0, 1.5, -3.0, 4_294_967_296.0, true, "2000", 99.0, 20_001.0, 4_294_967_295.0, 70_000_000.0)) {
            assertNull("$bad", CardOwner.approval(mapOf("label" to "set-limit", "rate" to bad), 0))
        }
        assertEquals(100L, CardOwner.approval(mapOf("label" to "set-limit", "rate" to 100.0), 0)?.rate)
        assertEquals(20_000L, CardOwner.approval(mapOf("label" to "set-limit", "rate" to 20_000.0), 0)?.rate)
        assertNull("a lift alone names no rate", CardOwner.approval(mapOf("label" to "set-limit", "lift" to true, "rate" to 2000.0), 0))
        assertNull(CardOwner.approval(mapOf("label" to "set-limit", "rate" to 2000.0, "off" to listOf("tap")), 0))
        assertNull(CardOwner.approval(mapOf("label" to "set-limit", "rate" to 2000.0, "unit" to "usd"), 0))
        assertNull(CardOwner.approval(mapOf("label" to "set-limit", "rate" to 2000.0, "numbers" to emptyMap<String, Any>()), 0))
        val recut = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "usd", "rate" to 2000.0, "lift" to true))
        assertEquals("the rate is the limit's, and the lift's yes names none", listOf(2000L, null), CardOwner.split(recut).map { it.rate })
        // the words: dollars for one bitcoin
        val words = CardOwner.question(alone)!!
        assertFalse(words.askOwner)
        assertTrue(words.message, words.message.contains("one bitcoin as $50,000"))
        assertTrue(words.message, words.message.contains("Its limits won't change."))
        assertTrue(CardOwner.question(shown)!!.message.contains("one bitcoin as $50,000"))
        assertFalse(CardOwner.question(limit)!!.message.contains("count one bitcoin as"))
        assertTrue(CardOwner.rateWords(1234), CardOwner.rateWords(1234).contains("one bitcoin as $81,037"))
        assertTrue(CardOwner.rateWords(1), CardOwner.rateWords(1).contains("one bitcoin as $100,000,000"))
        assertTrue(CardOwner.rateWords(6), CardOwner.rateWords(6).contains("one bitcoin as $16,666,667"))
        assertTrue(CardOwner.rateWords(0xFFFF_FFFFL), CardOwner.rateWords(0xFFFF_FFFFL).contains("one bitcoin as $0"))
        // what the card holds once it takes a rate, which the next write in the tap is held near, and still within 10% of
        // the rate agreed: a rate signed in the tap is never taken as agreed
        val after = CardOwner.seenAfter(request(v(u32(1000), u32(200), u32(50), seven, u32(2000))), seen.copy().also { it.agreed = 2000 })
        assertEquals(2000L, after.rate)
        assertTrue(after.rateSigned)
        // the figures kept as the keeper's (AND-H10)
        val keptThese = listOf(CardOwner.Peg(key, 1000, 200, 50))
        assertTrue(CardOwner.signsUnasked(request(v(u32(1000), u32(200), u32(50), seven, u32(2100))), after, keptThese))
        assertTrue("a price 10% under the agreed one", CardOwner.signsUnasked(request(v(u32(1000), u32(200), u32(50), seven, u32(2222))), after, keptThese))
        assertFalse(CardOwner.signsUnasked(request(v(u32(1000), u32(200), u32(50), seven, u32(2223))), after, keptThese))
        assertEquals("with no figures said too", 1080L, CardOwner.seenAfter(request(v(own, seven, u32(1080))), CardOwner.Seen()).rate)
    }

    /** A yes to one figure never leaves another lifted (NUT13Tests testAYesToOneFigureLeavesNoOtherLifted). */
    @Test
    fun aYesToOneFigureLeavesNoOtherLifted() {
        val seen = CardOwner.Seen(key = key, unit = 0x01, limits = mapOf(Figure.DAY to 2_000L, Figure.TAP to 1_000L, Figure.NO_PIN to 500L))
        val liftYes = approval(mapOf("label" to "set-limit", "lift" to true, "card" to cardHex))
        val dayYes = approval(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 3_000.0), "unit" to "usd", "card" to cardHex))
        val lift = request(v(u32(0), u32(0), u32(500)))
        assertTrue(CardOwner.matches(lift, liftYes, seen))
        val kept = listOf(CardOwner.Lift(key, seen.limits!!))
        val after = CardOwner.seenAfter(lift, seen)
        val dayOnly = request(v(u32(3_000), u32(0), u32(500)))
        assertFalse("before the lift, the day's yes cannot zero the one-payment limit", CardOwner.matches(dayOnly, dayYes, seen, emptyList()))
        assertFalse("nor after it", CardOwner.matches(dayOnly, dayYes, after, kept))
        assertTrue("the one payment's limit as it was before the lift", CardOwner.matches(request(v(u32(3_000), u32(1_000), u32(500))), dayYes, after, kept))
        assertFalse("and the allowance as it was", CardOwner.matches(request(v(u32(3_000), u32(1_000), u32(0))), dayYes, after, kept))
        assertEquals(mapOf(Figure.DAY to 2_000L, Figure.TAP to 1_000L, Figure.NO_PIN to 500L), CardOwner.held(key, after, kept))
        val lifted = seen.copy().also { it.limits = mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 500L) }
        val tapYes = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 700.0), "unit" to "usd"))
        assertFalse("the daily limit left lifted", CardOwner.matches(request(v(u32(0), u32(700), u32(500))), tapYes, lifted, kept))
        assertTrue("the daily limit as it was", CardOwner.matches(request(v(u32(2_000), u32(700), u32(500))), tapYes, lifted, kept))
        val holding = seen.copy().also { it.limits = mapOf(Figure.DAY to 2_000L, Figure.TAP to 400L, Figure.NO_PIN to 500L) }
        assertTrue(CardOwner.matches(request(v(u32(3_000), u32(400), u32(500))), dayYes, holding, kept))
        assertFalse(CardOwner.matches(request(v(u32(3_000), u32(1_000), u32(500))), dayYes, holding, kept))
        val elsewhere = listOf(CardOwner.Lift(other, mapOf(Figure.DAY to 9L, Figure.TAP to 9L, Figure.NO_PIN to 9L)))
        assertTrue(CardOwner.matches(request(v(u32(0), u32(700), u32(500))), tapYes, lifted, elsewhere))
        val dayLift = listOf(CardOwner.Lift(key, mapOf(Figure.DAY to 2_000L)))
        val dayGone = seen.copy().also { it.limits = mapOf(Figure.DAY to 0L, Figure.NO_PIN to 500L) }
        assertFalse(CardOwner.matches(request(v(u32(0), u32(700))), tapYes, dayGone, dayLift))
        assertTrue(CardOwner.matches(request(v(u32(2_000), u32(700))), tapYes, dayGone, dayLift))
    }

    /** A taking-off's yes matches a lift and nothing else (NUT13Tests testAYesToALiftMatchesALiftAndNothingElse, Build 27). */
    @Test
    fun aYesToALiftMatchesALiftAndNothingElse() {
        fun a(body: Map<String, Any?>) = CardOwner.approval(body, 5)
        val alone = a(mapOf("label" to "set-limit", "lift" to true))!!
        assertTrue(alone.lift)
        assertNull(alone.figures)
        assertTrue(a(mapOf("label" to "reset", "value" to "", "lift" to true))!!.lift)
        assertTrue(a(mapOf("label" to "set-card", "mint" to "https://m.example", "lift" to true))!!.lift)
        assertEquals(listOf(Figure.TAP), a(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 100.0), "unit" to "usd", "lift" to true))!!.figures)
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
        val seen = said(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val lift = kept[1]
        assertTrue("the day's and the one payment's", CardOwner.matches(request(v(u32(0), u32(0))), lift, seen))
        assertTrue("the allowance as the card has it", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(97_000))), lift, seen))
        assertFalse("the day's alone: the limit on one payment would stay", CardOwner.matches(request(u32(0)), lift, seen))
        val dayOnly = CardOwner.Seen(limits = mapOf(Figure.DAY to 1000L))
        assertTrue(CardOwner.matches(request(u32(0)), lift, dayOnly))
        assertFalse(CardOwner.matches(request(v(u32(0), u32(0))), lift, dayOnly))
        assertFalse("a lift to other figures is no lift", CardOwner.matches(request(v(u32(0), u32(50))), lift, seen))
        assertFalse("nor a day raised", CardOwner.matches(request(v(u32(9_999), u32(0))), lift, seen))
        assertFalse("nor an allowance changed", CardOwner.matches(request(v(u32(0), u32(0), u32(999), seven, u32(97_000))), lift, seen))
        assertFalse("nor the limits put back", CardOwner.matches(request(v(u32(1000), u32(200), u32(50), seven, u32(97_000))), lift, seen))
        assertFalse("another card", CardOwner.matches(request(v(u32(0), u32(0)), other), lift, seen))
        assertFalse("the card said nothing of its limits", CardOwner.matches(request(v(u32(0), u32(0))), lift, CardOwner.Seen()))
        assertFalse("a lift's yes, and no reset's", CardOwner.matches(request(ByteArray(0), label = CardOwner.Label.RESET), lift, seen))
        val after = CardOwner.seenAfter(request(v(u32(0), u32(0), u32(50), seven, u32(97_000))), seen)
        assertEquals(mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L), after.limits)
        assertFalse("a second lift", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(97_000))), lift, after))
        assertFalse("a card with no limit has none to lift", CardOwner.matches(request(v(u32(0), u32(0))), lift, CardOwner.Seen(limits = mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L))))
        val tap = a(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 100.0), "unit" to "sat"))!!
        val bitcoin = said(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L), unit = 0x00)
        assertFalse(CardOwner.matches(request(v(u32(0), u32(0))), tap, bitcoin))
        assertTrue(CardOwner.matches(request(v(u32(1000), u32(100))), tap, bitcoin))
    }

    /** What the card's limits were before a lift is put back (NUT13Tests testALiftIsPutBackToWhatTheCardSaidAndNothingElse, Build 27). */
    @Test
    fun aLiftIsPutBackToWhatTheCardSaidAndNothingElse() {
        val lift = CardOwner.Lift(key, mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L))
        val kept = CardOwner.keepLift(listOf(CardOwner.Lift(other, mapOf(Figure.DAY to 5L))), lift)
        val lifted = CardOwner.Seen(limits = mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L), rate = 95_000, budget = 7, proved = true,
            said = 95_000, agreed = 95_000)
        assertEquals(1, CardOwner.putsBack(request(v(u32(1000), u32(200))), kept, lifted))
        assertEquals("with a rate near the card's own", 1, CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(96_000))), kept, lifted))
        assertNull("10% everywhere: a put-back whose price is more than 10% from the agreed one", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(105_556))), kept, lifted))
        assertEquals("and one just within it (105,555 x 9 <= 950,000)", 1, CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(105_555))), kept, lifted))
        assertNull("and with none agreed", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(95_000))), kept, lifted.copy().also { it.agreed = null }))
        assertNull("the day's alone leaves the limit on one payment at 0", CardOwner.putsBack(request(u32(1000)), kept, lifted))
        assertNull("another day's limit", CardOwner.putsBack(request(v(u32(2000), u32(200))), kept, lifted))
        assertNull("the one payment's left lifted", CardOwner.putsBack(request(v(u32(1000), u32(0))), kept, lifted))
        assertNull("another allowance", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(999), seven, u32(96_000))), kept, lifted))
        assertNull("another budget", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), byteArrayOf(30), u32(96_000))), kept, lifted))
        assertNull("a card with no lift kept", CardOwner.putsBack(request(v(u32(1000), u32(200)), bytes("03" + "22".repeat(32))), kept, lifted))
        assertNull(CardOwner.putsBack(request(ByteArray(0), label = CardOwner.Label.RESET), kept, lifted))
        assertNull("a card not lifted", CardOwner.putsBack(request(v(u32(1000), u32(200))), kept, CardOwner.Seen(limits = mapOf(Figure.DAY to 700L, Figure.TAP to 100L, Figure.NO_PIN to 50L))))
        assertNull(CardOwner.putsBack(request(v(u32(1000), u32(200))), kept, CardOwner.Seen()))
        assertNull("nor one whose limit on one payment is not known", CardOwner.putsBack(request(v(u32(1000), u32(200))), kept, CardOwner.Seen(limits = mapOf(Figure.DAY to 0L, Figure.NO_PIN to 50L))))
        val newer = CardOwner.keepLift(kept, CardOwner.Lift(key, mapOf(Figure.DAY to 3000L)))
        assertEquals(2, newer.size)
        assertNull(CardOwner.putsBack(request(v(u32(1000), u32(200))), newer, lifted))
        assertEquals(1, CardOwner.putsBack(request(u32(3000)), newer, lifted))
    }

    /** Every card question's yes takes no tap for 0.6 s and every one is refused for 10 s after a no (NUT13Tests testEveryCardQuestionIsArmedAndPaused). */
    @Test
    fun everyCardQuestionIsArmedAndPaused() {
        val bodies = listOf(
            mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "usd"),
            mapOf("label" to "set-limit", "lift" to true),
            mapOf("label" to "set-limit", "rate" to 2000.0),
            mapOf("label" to "change-pin", "value" to "31323334"),
            mapOf("label" to "set-owner", "value" to g),
            mapOf("label" to "set-card", "mint" to "https://mint.example.com", "units" to listOf("sat")),
            mapOf("label" to "reset", "value" to ""),
            mapOf("label" to "reset", "value" to "03"),
            mapOf("label" to "reset", "value" to "", "lift" to true),
        )
        assertEquals(600L, CardOwner.ARM_MS)
        assertEquals(10_000L, CardOwner.PAUSE_MS)
        for (body in bodies) {
            val question = q(body)
            assertEquals("$body", 600L, CardOwner.armAfter(question))
            assertTrue("$body", CardOwner.pausedAfterNo(question))
        }
    }

    /** The dialog in the phone's own words (NUT13Tests testEachYesIsAskedInThePhonesOwnWords, Build 27). */
    @Test
    fun eachYesIsAskedInThePhonesOwnWords() {
        val limit = q(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 1000.0), "unit" to "usd"))
        assertFalse(limit.askOwner)
        assertTrue(limit.message, limit.message.contains("limit on one payment"))
        val move = q(mapOf("label" to "set-card", "mint" to "https://mint.example.com/Bitcoin", "units" to listOf("usd"), "card" to cardHex))
        assertTrue(move.message, move.message.contains("https://mint.example.com/Bitcoin") && move.message.contains("dollars"))
        assertTrue("the card is named: ${move.message}", move.message.contains("79be667e"))
        assertTrue("no card named, the next one held up", q(mapOf("label" to "change-pin", "value" to "31323334")).message.contains("next card"))
        for (body in listOf(mapOf("label" to "change-pin", "value" to "31323334"), mapOf("label" to "reset", "value" to ""), mapOf("label" to "reset", "value" to "03"),
            mapOf("label" to "set-card", "mint" to "https://m.example"))) {
            val question = q(body)
            assertTrue("$body", question.askOwner)
            assertFalse(question.reason.isEmpty() || question.title.isEmpty() || question.yes.isEmpty())
            assertFalse("the PIN is never shown", question.message.contains("31323334") || question.message.contains("1234"))
        }
        assertNotEquals(q(mapOf("label" to "reset", "value" to "")).title, q(mapOf("label" to "reset", "value" to "03")).title)
        val alone = q(mapOf("label" to "set-limit", "lift" to true, "card" to cardHex))
        assertFalse(alone.askOwner)
        assertTrue(alone.message, alone.message.contains("lifted for this withdrawal") && alone.message.contains("put back"))
        assertEquals("the lift alone is said once (iOS 1a7de815): ${alone.message}", 2, alone.message.split("lifted").size)
        assertFalse(alone.message, alone.message.contains(CardOwner.LIFT_WORDS))
        val reset = q(mapOf("label" to "reset", "value" to "", "lift" to true))
        assertTrue(reset.message, reset.askOwner && reset.message.endsWith(CardOwner.LIFT_WORDS))
        assertFalse(q(mapOf("label" to "reset", "value" to "")).message.contains(CardOwner.LIFT_WORDS))
    }

    /**
     * The keeper's rule of 2026-11-19, "10% everywhere": every limit signed that carries a rate stays within 10% of the
     * rate the keeper last agreed to for that card (`Peg.rate`, `Seen.agreed`), whatever the card holds now: what signs
     * unasked, a lift, a put-back, and a yes to limits that names no rate. Beyond it the keeper's yes, which names the rate.
     * (iOS d7a00a41 held half to twice of it, and only for what signs unasked: the red team's iOS F1.)
     */
    @Test
    fun everyRateSignedStaysWithinTenPercentOfTheRateAgreed() {
        val own = v(u32(0), u32(500), u32(200))
        val seen = CardOwner.Seen(key = key, unit = 0x01, limits = mapOf(Figure.DAY to 0L, Figure.TAP to 500L, Figure.NO_PIN to 200L), budget = 7, proved = true)
        // the agreed rate, with the card's figures kept as the keeper's (AND-H10)
        val agreed = listOf(CardOwner.Peg(key, 0, 500, 200).withRate(1000))
        seen.rate = 1000
        seen.said = 1000
        assertTrue("the agreed rate", CardOwner.signsUnasked(request(v(own, seven, u32(1000))), seen, agreed))
        assertTrue("a price 10% under", CardOwner.signsUnasked(request(v(own, seven, u32(1111))), seen, agreed))
        assertTrue("a price 9.9% over", CardOwner.signsUnasked(request(v(own, seven, u32(910))), seen, agreed))
        assertFalse("a sat past 10%", CardOwner.signsUnasked(request(v(own, seven, u32(1112))), seen, agreed))
        assertFalse(CardOwner.signsUnasked(request(v(own, seven, u32(909))), seen, agreed))
        assertFalse("10% of the rate is not 10% of the price", CardOwner.signsUnasked(request(v(own, seven, u32(900))), seen, agreed))
        // exactly, with no rounding: 1,001 agreed takes 910 (10,010 >= 10,010) and 1,112 (10,008 <= 10,010), not 909 nor 1,113
        val odd = listOf(CardOwner.Peg(key, 0, 500, 200).withRate(1001))
        assertTrue(CardOwner.signsUnasked(request(v(own, seven, u32(910))), seen, odd))
        assertFalse(CardOwner.signsUnasked(request(v(own, seven, u32(909))), seen, odd))
        assertTrue(CardOwner.signsUnasked(request(v(own, seven, u32(1112))), seen, odd))
        assertFalse(CardOwner.signsUnasked(request(v(own, seven, u32(1113))), seen, odd))
        // the card holding 1,900 (written elsewhere): even its own rate is past 10% of the agreed one
        seen.rate = 1900
        seen.said = 1900
        assertFalse("the card's own, far from the agreed rate", CardOwner.signsUnasked(request(v(own, seven, u32(1900))), seen, agreed))
        // another card's agreed rate holds nothing here; none agreed is the keeper's question
        val others = listOf(CardOwner.Peg(bytes("02" + "11".repeat(32))).withRate(1900))
        assertFalse(CardOwner.signsUnasked(request(v(own, seven, u32(1900))), seen, others))
        assertNull(CardOwner.Peg(key).withRate(0).rate)
        assertTrue("a limit that carries no rate", CardOwner.rateAgreed(request(own), seen, agreed))
        // a peg as an earlier version kept it (no rate) still reads, with none
        val old = io.islandbitcoin.foxy.bridge.CardOwnerGate.pegOf(mapOf("card" to cardHex, "tap" to 5.0))!!
        assertNull(old.rate)
        assertEquals(5L, old.tap)
        assertEquals(agreed[0], io.islandbitcoin.foxy.bridge.CardOwnerGate.pegOf(
            io.islandbitcoin.foxy.bridge.Json.parse(io.islandbitcoin.foxy.bridge.Json.write(io.islandbitcoin.foxy.bridge.CardOwnerGate.pegMap(agreed[0]))) as Map<*, *>))
        // a walk in one tap: each step 10% over the last, signed only while within 10% of the agreed rate: one step
        var rate = 1000L
        seen.rate = rate
        repeat(6) {
            val next = rate * 11 / 10
            val request = request(v(own, seven, u32(next)))
            if (CardOwner.signsUnasked(request, seen, agreed)) {
                rate = next
                val after = CardOwner.seenAfter(request, seen)
                assertTrue("a rate signed is marked so, never agreed", after.rateSigned)
                seen.rate = after.rate
            }
        }
        assertEquals("one step, then nothing further unasked", 1100L, rate)
        // 64-bit sums: no overflow at the top of the card's range
        assertTrue(CardOwner.rateWithinAgreed(0xFFFF_FFFFL, 0xFFFF_FFFFL))
        assertFalse(CardOwner.rateWithinAgreed(0xFFFF_FFFFL, 1))
        assertFalse("no agreed rate holds none", CardOwner.rateWithinAgreed(0, 0))
        assertFalse(CardOwner.rateWithinAgreed(1, 0xFFFF_FFFFL))
        assertTrue("10/11 of the largest, rounded up", CardOwner.rateWithinAgreed(3_904_515_723, 0xFFFF_FFFFL))
        assertFalse("10/11 of the largest, rounded down", CardOwner.rateWithinAgreed(3_904_515_722, 0xFFFF_FFFFL))
        assertTrue("10/9 of 3,865,470,566 is past the largest", CardOwner.rateWithinAgreed(0xFFFF_FFFFL, 3_865_470_566))
        assertFalse("10/9 of it, a little under", CardOwner.rateWithinAgreed(0xFFFF_FFFFL, 3_865_470_565))
    }

    /** A lift, a put-back and a yes to limits that names no rate are held to the agreed rate too (the red team's iOS F1). */
    @Test
    fun aLiftAPutBackAndAYesWithNoRateAreHeldToTheAgreedRate() {
        val limits = mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)
        val seen = CardOwner.Seen(key = key, unit = 0x01, limits = limits, budget = 7, rate = 1000, said = 1000, agreed = 1000, proved = true)
        val lift = approval(mapOf("label" to "set-limit", "lift" to true))
        assertTrue("a lift at the agreed rate", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(1050))), lift, seen))
        assertFalse("a lift that doubles the rate", CardOwner.matches(request(v(u32(0), u32(0), u32(50), seven, u32(2000))), lift, seen))
        val lifted = seen.copy().also { it.limits = mapOf(Figure.DAY to 0L, Figure.TAP to 0L, Figure.NO_PIN to 50L) }
        val kept = listOf(CardOwner.Lift(key, limits))
        assertEquals(0, CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(1100))), kept, lifted))
        assertNull("a put-back that doubles the rate", CardOwner.putsBack(request(v(u32(1000), u32(200), u32(50), seven, u32(2000))), kept, lifted))
        val yes = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 300.0), "unit" to "usd"))
        assertTrue(CardOwner.matches(request(v(u32(1000), u32(300), u32(50), seven, u32(950))), yes, seen))
        assertFalse("a yes to limits that names no rate moves the rate no further than 10%",
            CardOwner.matches(request(v(u32(1000), u32(300), u32(50), seven, u32(1900))), yes, seen))
        val yesRate = approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 300.0), "unit" to "usd", "rate" to 1900.0))
        assertTrue("beyond 10%: the keeper's yes that names the rate", CardOwner.matches(request(v(u32(1000), u32(300), u32(50), seven, u32(1900))), yesRate, seen))
    }

    /**
     * The gate flows' steps ATTACKS #183 to #185, as the rule sees them: a card agreed at 97,000 asked for 194,000 (twice)
     * and then 291,000 with nobody asked. iOS d7a00a41 signed the first; 10% everywhere signs neither.
     */
    @Test
    fun theRecordedWalkIsRefusedFromItsFirstStep() {
        val seen = CardOwner.Seen(key = key, unit = 0x01, limits = mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L),
            budget = 7, rate = 97_000, said = 97_000, proved = true)
        val agreed = listOf(CardOwner.Peg(key, 1000, 200, 50).withRate(97_000))
        val twice = CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, nonce, bytes("000003e8000000c800000032070002f5d0"))
        val thrice = CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, nonce, bytes("000003e8000000c80000003207000470b8"))
        assertFalse("#183: 194,000, twice the agreed rate", CardOwner.signsUnasked(twice, seen, agreed))
        assertFalse("#184: 291,000", CardOwner.signsUnasked(thrice, seen, agreed))
        assertTrue("106,700, 10% over", CardOwner.signsUnasked(CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, nonce,
            v(u32(1000), u32(200), u32(50), seven, u32(106_700))), seen, agreed))
    }
}
