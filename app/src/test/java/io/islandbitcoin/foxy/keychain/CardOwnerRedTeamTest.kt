package io.islandbitcoin.foxy.keychain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The owner key's rules the red team of 2026-11-22 moved (iOS build 2.1, 69108290): NFC-H1 (51ad6121, a card chosen
 * again drops what this phone kept of its grant; iOS CardReselectTests), H3 (a peg of 0 never lets a limit turned off
 * through unasked, and a SET_LIMIT_PIN answered 9000 never replaces a peg kept for the key), H4 (no yes to an 80-byte
 * reset, and a dialog names an opening only for a value of one byte) and M5 (a load is signed only for the card held, in
 * a session open now): 64b732e3, iOS NUT13Tests.
 */
class CardOwnerRedTeamTest {
    private fun be(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    /** A quick card's GET_INFO (P1 = 1, 42 bytes): owned, day 100,000, one payment `tap`, no-PIN 2,000. */
    private fun info(tap: Long): ByteArray {
        val a = ByteArray(42)
        a[6] = 16
        a[16] = 1
        be(100_000).copyInto(a, 12)
        be(tap).copyInto(a, 30)
        be(2_000).copyInto(a, 34)
        return a
    }

    private val key = byteArrayOf(0x02) + ByteArray(32) { 7 }
    private val other = byteArrayOf(0x03) + ByteArray(32) { 0x22 }

    /** The seen of a tap that had the grant and read the card's figures, tap limit 5,000. */
    private fun grantedSeen(): CardOwner.Seen {
        val seen = CardOwner.Seen(key = key.copyOf(), unit = 0, owned = true, granted = true, rate = 1_000, said = 1_000, budget = 7, window = 0, proved = true)
        seen.limits = CardOwner.limitsSeen(info(5_000), granted = true)
        return seen
    }

    private fun setLimit(day: Long, tap: Long, noPin: Long, rate: Long = 1_000): CardOwner.SignRequest =
        CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, ByteArray(CardOwner.NONCE_LENGTH) { 1 },
            be(day) + be(tap) + be(noPin) + byteArrayOf(7) + be(rate) + byteArrayOf(0))

    private val pegs = listOf(CardOwner.Peg(key.copyOf(), day = 100_000, tap = 5_000, noPin = 2_000, rate = 1_000))

    // MARK: NFC-H1, a card chosen again

    @Test
    fun aReselectDropsTheGrantAndTheLimitsAndKeepsTheKey() {
        val after = CardOwner.seenAfterSelect(grantedSeen(), chosen = true)
        assertFalse(after.granted)
        assertNull(after.limits)
        assertArrayEquals("the card's key stays: it is not asked again", key, after.key)
        assertTrue(after.owned)
        assertEquals(1_000L, after.rate)
    }

    @Test
    fun theMaskedTapLimitAfterAReselectSignsNothingUnasked() {
        val tapOff = setLimit(100_000, 0, 2_000)
        assertTrue(tapOff.isWellFormed)
        // the card chosen again, then its GET_INFO with the one-payment limit masked to 0, read as the gate reads it
        val seen = CardOwner.seenAfterSelect(grantedSeen(), chosen = true)
        CardOwner.limitsSeen(info(0), seen.granted)?.let { seen.limits = it }
        assertNotEquals("a masked 0 is not the card's own figure", 0L, seen.limits?.get(CardOwner.Figure.TAP))
        assertFalse("the limit on one payment turned off with nobody asked", CardOwner.signsUnasked(tapOff, seen, pegs))
        assertNotEquals(CardOwner.Way.Unasked, CardOwner.way(tapOff, seen, emptyList(), emptyList(), pegs))
    }

    @Test
    fun aRefusedSelectLeavesNothingOfTheCard() {
        assertTrue(CardOwner.seenAfterSelect(grantedSeen(), chosen = false).isEmpty)
    }

    // MARK: H3, a peg of 0 and a peg kept

    @Test
    fun aPegOfZeroNeverTurnsALimitOffUnasked() {
        val seen = grantedSeen()
        val off = listOf(CardOwner.Peg(key.copyOf(), day = 0, tap = 0, noPin = 0, rate = 1_000))
        assertFalse("every limit turned off, unasked, on a peg of 0 the card does not hold", CardOwner.signsUnasked(setLimit(0, 0, 0), seen, off))
        assertFalse("one figure turned off", CardOwner.signsUnasked(setLimit(100_000, 0, 2_000), seen, off))
        val offCard = grantedSeen()
        offCard.limits = mapOf(CardOwner.Figure.DAY to 0L, CardOwner.Figure.TAP to 0L, CardOwner.Figure.NO_PIN to 0L)
        assertTrue("a card whose limits are off is written off again: its own figures", CardOwner.signsUnasked(setLimit(0, 0, 0), offCard, off))
    }

    @Test
    fun aSetUpNeverReplacesAPegKeptForTheKey() {
        val setUp = CardOwner.Seen(key = key.copyOf(), unowned = true)
        assertTrue(CardOwner.pegsAtSetUp(setUp, emptyList()))
        assertTrue("another card's peg", CardOwner.pegsAtSetUp(setUp, listOf(CardOwner.Peg(other.copyOf()))))
        assertFalse("a peg kept for this card", CardOwner.pegsAtSetUp(setUp, pegs))
    }

    // MARK: H4, a yes to a reset

    @Test
    fun noYesToAnEightyByteResetAndOnlyOneByteNamesAnOpening() {
        assertNull("no yes to an 80-byte reset", CardOwner.approval(mapOf("label" to "reset", "value" to "04".repeat(80)), 0))
        assertNotNull(CardOwner.approval(mapOf("label" to "reset", "value" to ""), 0))
        assertNotNull(CardOwner.approval(mapOf("label" to "reset", "value" to "03"), 0))
        val anchored = CardOwner.Approval("reset", ByteArray(80) { 4 }, null, null, null, null, false, 0)
        assertEquals("80 bytes are a whole reset, never one opening's change", "Reset this card?", CardOwner.question(anchored)?.title)
        val letGo = CardOwner.Approval("reset", byteArrayOf(3), null, null, null, null, false, 0)
        assertEquals("Give up this card's change?", CardOwner.question(letGo)?.title)
    }

    // MARK: M5, a load

    @Test
    fun aLoadIsSignedOnlyForTheCardHeldInAnOpenSession() {
        val load = CardOwner.SignRequest(key, CardOwner.Label.LOAD, ByteArray(CardOwner.NONCE_LENGTH) { 9 }, ByteArray(0))
        val inField = CardOwner.Seen(key = key.copyOf())
        assertTrue("the card held, in an open session", CardOwner.loadSigns(load, inField, sessionOpen = true))
        assertFalse("no session open", CardOwner.loadSigns(load, inField, sessionOpen = false))
        assertFalse("no card gave its key in this tap", CardOwner.loadSigns(load, CardOwner.Seen(), sessionOpen = true))
        assertFalse("another card held", CardOwner.loadSigns(load, CardOwner.Seen(key = other.copyOf()), sessionOpen = true))
        val notALoad = CardOwner.SignRequest(key, CardOwner.Label.RESET, ByteArray(CardOwner.NONCE_LENGTH) { 9 }, ByteArray(0))
        assertFalse("only a load", CardOwner.loadSigns(notALoad, inField, sessionOpen = true))
    }
}
