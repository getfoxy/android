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
 * 4,194,304,000 sats a dollar), because each write was held only near the rate the card held after the last. And the
 * iOS red team's F1: a lift, a put-back and a yes to limits held only to the card's own rate walked an agreed 1,000 to
 * 64,000 in three withdrawals. The keeper's rule of 2026-11-19, "10% everywhere": every limit signed that carries a
 * rate stays within 10% of the rate the keeper last agreed to; a rate signed in a tap never counts as agreed.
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

    /** A tap of a card of 2.3: its key, the owner's grant, its info (saying `rate` and its limits) and its record (`unit`). */
    private fun tap(rate: Long, unit: Int, day: Long = 5_000, perTap: Long = 2_000) {
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), key + ok).also { gate.proveKey() }
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0, 0), byteArrayOf(0x62, 0x00))
        val info = ByteArray(59)
        info[0] = 2; info[1] = 3; info[6] = 15; info[16] = 1
        u32(day).copyInto(info, 12); u32(perTap).copyInto(info, 30); u32(500).copyInto(info, 34); u32(rate).copyInto(info, 44)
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
            // the red team's walk: doubling at each step
            var rate = start
            var signed = 0
            while (rate * 2 <= 0xFFFF_FFFFL) {
                rate *= 2
                if (!gate.allows(limit(5_000, 2_000, 500, rate))) break
                signed++
            }
            assertEquals("$name: not one doubling", 0, signed)
            // and in steps of 10% each: one, then nothing
            rate = start
            signed = 0
            repeat(10) {
                val next = rate * 11 / 10
                if (gate.allows(limit(5_000, 2_000, 500, next))) { rate = next; signed++ }
            }
            assertEquals("$name: one step of 10%, then nothing further unasked", 1, signed)
            assertEquals(1_100L, gate.seen.rate)
            assertEquals("a rate signed in the tap is not agreed", start, gate.rateAgreed(key))
            gate.sessionEnded()
        }
    }

    @Test
    fun noTapAfterTapWalkEither() {
        tap(1_000, 1)
        assertTrue(gate.allows(limit(5_000, 2_000, 500, 1_100)))
        gate.sessionEnded()
        tap(1_100, 1)
        assertEquals("the card's new rate does not replace the one agreed", 1_000L, gate.rateAgreed(key))
        assertFalse("tap 2: 1,210 is 10% over the card's 1,100 but 21% over the 1,000 agreed", gate.allows(limit(5_000, 2_000, 500, 1_210)))
        assertTrue("the card's own rate written again, within 10% of the agreed", gate.allows(limit(5_000, 2_000, 500, 1_100)))
        assertTrue("and back toward the agreed rate", gate.allows(limit(5_000, 2_000, 500, 1_000)))
        gate.sessionEnded()
    }

    /**
     * The iOS red team's F1 (p1-rate-walk-by-lift.js), on Android's gate: three withdrawals, each a yes to a lift and the
     * lift's put-back, each carrying a rate four times the one before. iOS d7a00a41 held a lift and a put-back only near
     * the card's own rate; now neither moves past 10% of the agreed rate.
     */
    @Test
    fun withdrawalsNoLongerWalkTheRateByLiftAndPutBack() {
        var rate = 1_000L
        var walked = 1_000L
        repeat(3) {
            gate.approved(CardOwner.approval(mapOf("label" to "set-limit", "lift" to true), now)!!)
            tap(walked, 1)
            val lift = limit(0, 0, 500, rate * 2)
            if (gate.allows(lift)) walked = rate * 2
            assertFalse("a lift at twice the rate", walked == rate * 2)
            assertTrue("the lift at the agreed rate", gate.allows(limit(0, 0, 500, 1_000)))
            gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), ByteArray(59).also { info ->
                info[0] = 2; info[1] = 3; info[6] = 15; info[16] = 1; u32(500).copyInto(info, 34); u32(1_000).copyInto(info, 44)
            } + ok)
            assertFalse("a put-back at twice the rate", gate.allows(limit(5_000, 2_000, 500, rate * 2)))
            assertTrue("the put-back at the agreed rate", gate.allows(limit(5_000, 2_000, 500, 1_050)))
            gate.sessionEnded()
            rate *= 4
        }
        assertEquals("the agreed rate never moved", 1_000L, gate.rateAgreed(key))
    }
}
