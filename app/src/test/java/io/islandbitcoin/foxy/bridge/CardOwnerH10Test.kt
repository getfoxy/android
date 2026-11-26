package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Red team 2026-11-23, AND-H10 (the validation's ValCardTapProofTest, turned round): a relay that rewrote the card's
 * GET_INFO figures during the keeper's own tap had the routine rate update sign SET_LIMIT with every limit off, or each
 * at 0x7FFFFFFF, with nobody asked, on bitcoin and dollar cards alike: `repegged` took any figure equal to what the card
 * said in the tap. Now the figures the keeper set, or the ones the card held at its first owner's read here, are kept
 * for both units, and a limit with nobody asked must equal them (a bitcoin card's set figures within a re-peg). Also the
 * GET_KEY changed mid-tap, which carried the first card's figures and rate to the second, and SET_OWNER only at P1 = 0.
 */
class CardOwnerH10Test {
    private var now = 1_000_000L
    private val kept = CardKept.Memory()
    private val gate = CardOwnerGate(kept) { now }
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!
    private val keyB = Bytes.fromHex("03" + "22".repeat(32))!!
    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private fun u32(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun limit(day: Long, tap: Long, np: Long, rate: Long, k: ByteArray = key) =
        CardOwner.SignRequest(k, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, u32(day) + u32(tap) + u32(np) + byteArrayOf(7) + u32(rate))
    private fun sawKey(k: ByteArray = key) = gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), k + ok).also { gate.proveKey() }
    private fun sawGrant() = gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00, 0x03, 0x30, 0x01, 0x00), ok)
    private fun sawRecord(unit: Int) {
        val mint = "https://mint.example.com".toByteArray()
        val r = ByteArray(106); r[2] = unit.toByte(); r[105] = mint.size.toByte()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), r + mint + ok)
    }
    /** GET_INFO P1=3 (51 bytes), owned, as the card says it after the grant, or as a relay rewrites it. */
    private fun sawInfo(day: Long, tap: Long, np: Long, rate: Long) {
        val a = ByteArray(51); a[0] = 1; a[1] = 23; a[6] = 15; a[16] = 1
        u32(day).copyInto(a, 12); u32(tap).copyInto(a, 30); u32(np).copyInto(a, 34); u32(rate).copyInto(a, 44)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), a + ok)
        if (gate.seen.budget == null) { gate.seen.budget = 7; gate.seen.window = 0 }
    }
    private fun tap(unit: Int, day: Long, tap: Long, np: Long, rate: Long) {
        gate.sessionBegan(); sawKey(); sawRecord(unit); sawGrant(); sawInfo(day, tap, np, rate)
    }

    @Test
    fun aRelayCanNoLongerTurnTheLimitsOffWithNobodyAsked() {
        for (unit in listOf(0, 1)) {
            kept.files.clear()
            // an honest owner visit: the rate and the card's figures adopted as the keeper's
            tap(unit, 100_000, 5_000, 2_000, 9_700)
            assertEquals(9_700L, gate.rateAgreed(key))
            assertTrue("unit $unit: the honest routine update still signs", gate.allows(limit(100_000, 5_000, 2_000, 9_797)))
            gate.sessionEnded()
            // a relay rewrites GET_INFO's figures to 0
            tap(unit, 0, 0, 0, 9_700)
            assertTrue(gate.approvals.isEmpty())
            assertFalse("unit $unit: limits off with nobody asked", gate.allows(limit(0, 0, 0, 9_797)))
            gate.sessionEnded()
            tap(unit, 0x7FFFFFFF, 0x7FFFFFFF, 0x7FFFFFFF, 9_700)
            assertFalse("unit $unit: past-any-limit figures", gate.allows(limit(0x7FFFFFFF, 0x7FFFFFFF, 0x7FFFFFFF, 9_797)))
            // the keeper's figures are what it may write back, even to a card that says otherwise
            assertTrue("unit $unit: the kept figures", gate.allows(limit(100_000, 5_000, 2_000, 9_797)))
            gate.sessionEnded()
        }
    }

    @Test
    fun aPegForTheKeepersFiguresHolds() {
        val seen = CardOwner.Seen(key = key.copyOf(), unit = 0, owned = true, granted = true, rate = 1_000, said = 1_000, budget = 7, window = 0, proved = true)
        seen.limits = mapOf(CardOwner.Figure.DAY to 0L, CardOwner.Figure.TAP to 0L, CardOwner.Figure.NO_PIN to 0L)
        val pegs = listOf(CardOwner.Peg(key.copyOf(), day = 100_000, tap = 5_000, noPin = 2_000, rate = 1_000))
        assertFalse("the card 'says' 0: off is asked", CardOwner.signsUnasked(limit(0, 0, 0, 1_000), seen, pegs))
        assertTrue(CardOwner.signsUnasked(limit(100_000, 5_000, 2_000, 1_000), seen, pegs))
        // held figures: exactly, never re-pegged; a 0 kept only to a card that says 0
        val held = listOf(CardOwner.Peg(key.copyOf(), rate = 1_000).holding(mapOf(CardOwner.Figure.DAY to 0L, CardOwner.Figure.TAP to 5_000L, CardOwner.Figure.NO_PIN to 2_000L)))
        assertFalse("a held figure is not re-pegged", CardOwner.signsUnasked(limit(0, 10_000, 2_000, 1_000), seen, held))
        assertTrue(CardOwner.signsUnasked(limit(0, 5_000, 2_000, 1_000), seen, held))
        seen.limits = mapOf(CardOwner.Figure.DAY to 7L, CardOwner.Figure.TAP to 5_000L, CardOwner.Figure.NO_PIN to 2_000L)
        assertFalse("a 0 kept, to a card that says it holds another", CardOwner.signsUnasked(limit(0, 5_000, 2_000, 1_000), seen, held))
    }

    @Test
    fun theFiguresAreKeptAtTheFirstOwnersReadAndReadBack() {
        tap(1, 100_000, 5_000, 2_000, 9_700)
        val peg = gate.keptPegs().single()
        assertEquals(mapOf(CardOwner.Figure.DAY to 100_000L, CardOwner.Figure.TAP to 5_000L, CardOwner.Figure.NO_PIN to 2_000L), peg.held)
        gate.sessionEnded()
        // a later read never moves them
        tap(1, 1, 1, 1, 9_700)
        assertEquals(peg, gate.keptPegs().single())
        // a peg kept before `held` reads with none
        kept.files[CardKept.PEGS] = "[{\"card\":\"${Bytes.hex(key)}\",\"rate\":9700}]"
        assertNull(gate.keptPegs().single().held)
        kept.files[CardKept.PEGS] = "[{\"card\":\"${Bytes.hex(key)}\",\"held\":{\"week\":1}}]"
        assertTrue("a figure it does not know is not a peg", gate.keptPegs().isEmpty())
    }

    @Test
    fun aKeeperYesToADollarCardsFiguresIsKeptAsTheirs() {
        gate.approved(CardOwner.approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 700.0), "unit" to "usd", "card" to Bytes.hex(key)), now)!!)
        tap(1, 100_000, 5_000, 2_000, 9_700)
        assertTrue(gate.allows(limit(100_000, 700, 2_000, 9_700)))
        assertEquals(700L, gate.keptPegs().single().tap)
        gate.sessionEnded()
        tap(1, 100_000, 0, 2_000, 9_700)
        assertFalse("not back to what a relay says", gate.allows(limit(100_000, 0, 2_000, 9_700)))
        assertTrue("the keeper's 700, exactly", gate.allows(limit(100_000, 700, 2_000, 9_700)))
    }

    @Test
    fun anotherKeyInTheSameTapIsAnotherCard() {
        gate.sessionBegan(); sawKey(keyB); sawRecord(0); sawGrant(); sawInfo(0, 0, 0, 9_700)
        sawKey(key)
        assertEquals("nothing of B's is A's", 0L, gate.rateAgreed(key))
        assertNull(gate.seen.limits)
        assertFalse(gate.seen.granted)
        assertFalse("B's figures sign nothing for A", gate.allows(limit(0, 0, 0, 9_700)))
    }

    @Test
    fun onlyTheClaimNotesACardAsSetUp() {
        gate.sessionBegan(); sawKey()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x43, 0x01, 0x00, 0x00), ok)
        assertFalse("SET_OWNER with another P1 takes no owner", gate.setUpBefore(key))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x43, 0x00, 0x00, 0x00), ok)
        assertFalse("a claim with no owner key in it is not this phone's (iOS 8e70e8d6, B3-H7)", gate.setUpBefore(key))
        val pub = byteArrayOf(0x04) + ByteArray(64) { 0x55 }
        gate.noteOwnerKey(key, pub)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x43, 0x00, 0x00, 0x41) + pub, ok)
        assertTrue(gate.setUpBefore(key))
    }

    /** Audit 2026-11-23: a lift's yes that named no card does not carry to another card looked for, and nothing survives a put-away. */
    @Test
    fun anUnnamedLiftGoesWithALookAgainAndEveryYesWithAPutAway() {
        gate.approved(CardOwner.approval(mapOf("label" to "set-limit", "lift" to true), now)!!)
        gate.approved(CardOwner.approval(mapOf("label" to "set-limit", "lift" to true, "card" to Bytes.hex(key)), now)!!)
        assertEquals(2, gate.approvals.size)
        gate.sessionBegan()
        gate.again()
        assertEquals("the named one stays", 1, gate.approvals.size)
        assertTrue(gate.approvals.single().first.card!!.contentEquals(key))
        gate.putAway()
        assertTrue(gate.approvals.isEmpty())
        val src = java.io.File("src/main/java/io/islandbitcoin/foxy/bridge/FoxyBridge.kt").readText()
        assertTrue("PutAway's letGo lets them go", "cards.letGo()" in src.substringAfter("fun letGo()").substringBefore("\n    }"))
    }

    /** Review of 2026-11-23: a relay at the first owner's read cannot make 0 or 0x7FFFFFFF the kept figures; they stay unkept and are asked. */
    @Test
    fun aFirstReadOfOffOrNoLimitKeepsNothing() {
        for (bad in listOf(0L, 0x7FFFFFFFL, 0xFFFFFFFFL)) {
            kept.files.clear()
            tap(1, bad, bad, bad, 9_700)
            assertTrue("$bad: nothing held", gate.keptPegs().all { it.held.isNullOrEmpty() })
            assertFalse("$bad: not written back unasked", gate.allows(limit(bad, bad, bad, 9_700)))
            gate.sessionEnded()
            // the honest figures at the next read are then adopted, and nothing else
            tap(1, 100_000, 5_000, 2_000, 9_700)
            assertEquals(mapOf(CardOwner.Figure.DAY to 100_000L, CardOwner.Figure.TAP to 5_000L, CardOwner.Figure.NO_PIN to 2_000L), gate.keptPegs().single().held)
            gate.sessionEnded()
        }
        // one figure off: the others are kept, that one is asked
        kept.files.clear()
        tap(1, 100_000, 5_000, 0, 9_700)
        assertEquals(mapOf(CardOwner.Figure.DAY to 100_000L, CardOwner.Figure.TAP to 5_000L), gate.keptPegs().single().held)
        assertFalse(gate.allows(limit(100_000, 5_000, 0, 9_700)))
    }
}
