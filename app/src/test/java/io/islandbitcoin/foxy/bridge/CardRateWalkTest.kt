package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android red team's N1 (2026-11-19, at b1bde18, its proof RedTeamRateWalkTest.kt made to assert): a page that had
 * been got at wrote a card's rate with nobody asked, doubling it again and again in ONE tap (22 set-limits, 1,000 to
 * 4,194,304,000 sats a dollar), because each write was held only near the rate the card held after the last. iOS
 * d7a00a41's rule (CardOwner.rateAgreed, CardPegs.keep(card:rate:)) holds every unasked rate near the rate the keeper
 * last agreed to as well: the rate a card says at the first owner's read that finds none kept is that rate.
 */
class CardRateWalkTest {
    private var now = 1_000_000L
    private val gate = CardOwnerGate(CardKept.Memory()) { now }
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!
    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private fun u32(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    private fun limit(day: Long, tap: Long, noPin: Long, rate: Long) = CardOwner.SignRequest(
        key, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, u32(day) + u32(tap) + u32(noPin) + byteArrayOf(7) + u32(rate),
    )

    /** A tap of a card of 2.3: its key, the owner's grant, its info (saying `rate`) and its record (`unit`). */
    private fun tap(rate: Long, unit: Int) {
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), key + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0, 0), byteArrayOf(0x62, 0x00))
        val info = ByteArray(59)
        info[0] = 2; info[1] = 3; info[6] = 15; info[16] = 1
        u32(5_000).copyInto(info, 12); u32(2_000).copyInto(info, 30); u32(500).copyInto(info, 34); u32(rate).copyInto(info, 44)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), info + ok)
        val mint = "https://mint.example.com".toByteArray()
        val record = ByteArray(106); record[2] = unit.toByte(); record[77] = 7; record[105] = mint.size.toByte()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), record + mint + ok)
    }

    @Test
    fun oneTapNoLongerWalksTheRate() {
        for ((unit, name) in listOf(1 to "dollar card", 0 to "bitcoin card")) {
            val start = 1_000L
            tap(start, unit)
            assertEquals("$name: the rate said at the first owner's read is the one agreed", start, gate.rateAgreed(key))
            var rate = start
            var signed = 0
            while (rate * 2 <= 0xFFFF_FFFFL) {
                rate *= 2
                if (!gate.allows(limit(5_000, 2_000, 500, rate))) break
                signed++
            }
            assertEquals("$name: one doubling (twice the agreed rate), then nothing further unasked", 1, signed)
            assertEquals(2_000L, gate.seen.rate)
            gate.sessionEnded()
        }
    }

    @Test
    fun noTapAfterTapWalkEither() {
        tap(1_000, 1)
        assertTrue(gate.allows(limit(5_000, 2_000, 500, 2_000)))
        gate.sessionEnded()
        tap(2_000, 1)
        assertEquals("the card's new rate does not replace the one agreed", 1_000L, gate.rateAgreed(key))
        assertFalse("tap 2: 4,000 is near the card's 2,000 but four times the 1,000 agreed", gate.allows(limit(5_000, 2_000, 500, 4_000)))
        assertTrue("the card's own rate written again moves nothing", gate.allows(limit(5_000, 2_000, 500, 2_000)))
        assertTrue("and back toward the agreed rate", gate.allows(limit(5_000, 2_000, 500, 1_500)))
        gate.sessionEnded()
    }
}
