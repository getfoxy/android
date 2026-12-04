package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.CardOwner.Figure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The keeper's yeses as the bridge holds them, and the owner key's rule
 * ([CardOwnerGate]): ported case for case from FoxyTests/BridgeTests.swift's
 * `CardApprovalTests` at the pinned iOS commit (a yes for the next session and
 * no longer than 90 s; the card's own answers kept for the session only; a
 * withdrawal's lift signed and put back as the card said it; a limit read before
 * the grant; the lift's four ways round; what signs unasked uses up no yes; a lift
 * settled only by what the card says; nothing signed without the card's key; a
 * kept move used up when the card takes its record; a per-second limit alone; a
 * limit the keeper chose dropping a lift from before it), and then
 * tests/fixtures/card-gate-flows.json, the page's own taps, replayed as
 * FoxyTests/CardGateReplayTests.swift replays them.
 */
class CardOwnerGateTest {
    private var now = 1_000_000L
    private val kept = CardKept.Memory()
    private val gate = CardOwnerGate(kept) { now }
    private val key = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

    private fun u32(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    /** A limit's value: up to three figures; with a fourth, the rate, after the card's default rollover budget (7): Cashu Card 2.3's 17 bytes. */
    private fun limit(vararg figures: Long): CardOwner.SignRequest {
        val value = if (figures.size == 4) figures.take(3).fold(ByteArray(0)) { acc, n -> acc + u32(n) } + byteArrayOf(7) + u32(figures[3])
        else figures.fold(ByteArray(0)) { acc, n -> acc + u32(n) }
        return CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, value)
    }

    private fun approval(body: Map<String, Any?>, at: Long = now): CardOwner.Approval = CardOwner.approval(body, at) ?: error("no approval: $body")

    /** As iOS's tests put a yes straight in: split, each for the next session. */
    private fun given(body: Map<String, Any?>) {
        for (one in CardOwner.split(approval(body))) gate.approvals.add(one to null)
    }

    private val ok = byteArrayOf(0x90.toByte(), 0x00)

    /**
     * A card's GET_INFO answer with these limits; `quick`, one that says its limit on one payment only after the grant. `rate`,
     * the rate it says to its owner's grant; `owner`, read after that grant in this tap, which is given first (by default for a
     * card that is not quick). And its record's budget and switch, as a card of 2.3 says them (iOS BridgeTests, Build 27).
     */
    private fun sawInfo(day: Long, tap: Long, noPin: Long, quick: Boolean = false, length: Int = 51, rate: Long = 9_700, owner: Boolean? = null) {
        if (owner ?: !quick) sawGrant()
        val info = ByteArray(length)
        info[0] = 1
        info[1] = 23
        info[6] = if (quick) 31 else 15
        info[16] = 1
        u32(day).copyInto(info, 12)
        if (length >= 42) {
            u32(tap).copyInto(info, 30)
            u32(noPin).copyInto(info, 34)
        }
        if (length >= 51) u32(rate).copyInto(info, 44)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, if (length == 30) 0x00 else 0x03, 0x00, 0x00), info + ok)
        if (gate.seen.budget == null) {
            gate.seen.budget = 7
            gate.seen.window = 0
        }
    }

    /** The card's record (GET_CARD) as the phone carries it: `unit` 0 bitcoin, 1 dollars. */
    private fun sawRecord(unit: Int) {
        val mint = "https://mint.example.com".toByteArray()
        val record = ByteArray(106)
        record[2] = unit.toByte()
        record[105] = mint.size.toByte()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0x00, 0x00, 0x00), record + mint + ok)
    }

    private fun sawKey(k: ByteArray = key) = gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0x00, 0x00, 0x00), k + ok).also { gate.proveKey() }
    private fun sawGrant() = gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00, 0x03, 0x30, 0x01, 0x00), ok)

    /** A GET_INFO answer saying the card has no owner (byte 16): the tap that sets it up. */
    private fun sawNoOwner() {
        val info = ByteArray(29)
        info[0] = 1
        info[1] = 23
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x00, 0x00, 0x00), info + ok)
    }
    private fun lifts() = gate.keptLifts()

    @Test
    fun aYesIsForTheNextSessionAndEndsWithIt() {
        gate.approvals.add(approval(mapOf("label" to "reset", "value" to "")) to null)
        gate.sessionBegan()
        assertEquals("bound to the session that began after it", gate.session, gate.approvals.first().second)
        gate.sessionEnded()
        assertTrue("a session that ended takes its yes with it", gate.approvals.isEmpty())
        // one given while a session is open is for the next one, not that one
        gate.sessionBegan()
        gate.approvals.add(approval(mapOf("label" to "reset", "value" to "")) to null)
        gate.sessionBegan()
        assertEquals(1, gate.approvals.size)
        assertEquals(gate.session, gate.approvals.first().second)
        // and none lasts past ninety seconds
        gate.approvals.clear()
        gate.approvals.add(approval(mapOf("label" to "reset", "value" to ""), at = now - 91_000) to null)
        gate.sessionBegan()
        assertTrue(gate.approvals.isEmpty())
        // at ninety it still stands, and at ninety and a bit it does not, inside a session too
        gate.approved(approval(mapOf("label" to "reset", "value" to "")))
        gate.sessionBegan()
        now += 90_000
        gate.dropSpent()
        assertEquals(1, gate.approvals.size)
        now += 1
        gate.dropSpent()
        assertTrue(gate.approvals.isEmpty())
    }

    @Test
    fun atMostFourYesesAreKeptTheOldestGoingFirst() {
        for (pin in listOf("1111", "2222", "3333", "4444", "5555")) {
            gate.approved(approval(mapOf("label" to "change-pin", "value" to Bytes.hex(pin.toByteArray()))))
        }
        assertEquals(CardOwnerGate.MOST_APPROVALS, gate.approvals.size)
        assertArrayEquals("2222".toByteArray(), gate.approvals.first().first.value)
        // a yes that names a lift is kept as two
        gate.approvals.clear()
        gate.approved(approval(mapOf("label" to "reset", "value" to "", "lift" to true)))
        assertEquals(listOf("reset", "set-limit"), gate.approvals.map { it.first.label })
        // a kept move goes to the phone's list, not the session's
        gate.approved(approval(mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to true, "card" to Bytes.hex(key))))
        assertEquals(2, gate.approvals.size)
        assertEquals(1, gate.keptMoves().size)
        assertTrue("on the phone, in its own file", kept.files.containsKey(CardKept.MOVES))
    }

    @Test
    fun theCardsOwnAnswersAreKeptForTheSessionOnly() {
        gate.sessionBegan()
        val info = ByteArray(51)
        info[16] = 1
        u32(1000).copyInto(info, 12)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0x00, 0x00), info + ok)
        assertEquals(1000L, gate.seen.limits?.get(Figure.DAY))
        assertFalse(gate.seen.unowned)
        // a refusal says nothing of the card
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0x00, 0x00), ByteArray(51) + byteArrayOf(0x69, 0x85.toByte()))
        assertEquals(1000L, gate.seen.limits?.get(Figure.DAY))
        val mint = "https://mint.example.com".toByteArray()
        val record = ByteArray(106).also {
            it[2] = 0x01
            it[105] = mint.size.toByte()
        } + mint
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0x00, 0x00, 0x00), record + ok)
        assertArrayEquals(mint, gate.seen.mint)
        assertEquals(0x01, gate.seen.unit)
        gate.sessionEnded()
        assertTrue("forgotten when the session ends", gate.seen.isEmpty)
        // and when the sheet looks for a card again
        gate.sessionBegan()
        sawKey()
        gate.again()
        assertTrue(gate.seen.isEmpty)
    }

    /** A withdrawal's lift is signed and put back as the card said it (BridgeTests testAWithdrawalsLiftIsSignedAndPutBackAsTheCardSaidIt). */
    @Test
    fun aWithdrawalsLiftIsSignedAndPutBackAsTheCardSaidIt() {
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50)
        assertFalse("a lift nobody said yes to", gate.allows(limit(0, 0, 50, 9_700)))
        gate.sessionEnded()
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50)
        assertFalse("a limit raised is no lift", gate.allows(limit(5000, 200, 50, 9_700)))
        assertFalse("nor one with another allowance", gate.allows(limit(0, 0, 999, 9_700)))
        assertTrue("the lift", gate.allows(limit(0, 0, 50, 9_700)))
        assertFalse("a second lift before the first is put back", gate.allows(limit(0, 0)))
        assertFalse("nor one that takes the allowance with it", gate.allows(limit(0, 0, 0, 9_700)))
        assertFalse("limits put back that are not the card's", gate.allows(limit(2000, 200, 50, 9_700)))
        assertTrue("the card's own put back", gate.allows(limit(1000, 200, 50, 9_700)))
        assertFalse("and nothing after that", gate.allows(limit(9000, 200, 50, 9_700)))
        // a card of two currencies: lifted for the second, and put back again, in the same tap
        assertTrue(gate.allows(limit(0, 0, 50, 9_700)))
        assertTrue(gate.allows(limit(1000, 200, 50, 9_700)))
        // the yes lasts the session it was for, past its ninety seconds
        now += 120_000
        assertTrue("lifted again, the card having come back to the sheet", gate.allows(limit(0, 0, 50, 9_700)))
        // the card leaves lifted; the next tap finds it so and puts it back, with no yes
        gate.sessionEnded()
        assertTrue("the lift's yes went with its session", gate.approvals.isEmpty())
        gate.sessionBegan()
        sawKey()
        sawInfo(0, 0, 50)
        assertFalse("not to other figures", gate.allows(limit(3000, 200, 50, 9_700)))
        assertFalse("nor with the limit on one payment left lifted", gate.allows(limit(1000, 0, 50, 9_700)))
        assertTrue("put back as it was before it was lifted", gate.allows(limit(1000, 200, 50, 9_700)))
        gate.sessionEnded()
        // that put-back never reached the card: the next tap that finds it lifted is let put it back again
        gate.sessionBegan()
        sawKey()
        sawInfo(0, 0, 50)
        assertTrue("a put-back that did not land is asked again", gate.allows(limit(1000, 200, 50, 9_700)))
        sawKey()
        sawInfo(1000, 200, 50)
        assertTrue("seen put back", lifts().isEmpty())
        assertFalse("its file gone with it", kept.files.containsKey(CardKept.LIFTS))
        gate.sessionEnded()
        gate.sessionBegan()
        sawKey()
        sawInfo(0, 0, 50)
        /* (AND-H10, iOS build 3's flashcard-gate.js: the figures this card said to its owner's grant at its first read here are held
         * as the keeper's; a card found lifted with no lift kept is written back to them with nobody asked, and to nothing else) */
        assertTrue("after that, only the keeper's figures, held at its first owner's read", gate.allows(limit(1000, 200, 50, 9_700)))
        assertFalse("and nothing else", gate.allows(limit(0, 0, 50, 9_700)))
        gate.sessionEnded()
    }

    /** BridgeTests testALimitReadBeforeTheGrantIsNotTheCards. */
    @Test
    fun aLimitReadBeforeTheGrantIsNotTheCards() {
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 0, 50, quick = true, length = 55)
        assertFalse("the limit on one payment written to 0 with nobody asked", gate.allows(limit(1000, 0, 50, 9_700)))
        gate.sessionEnded()
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 0, 50, quick = true, length = 55)
        assertFalse("a lift from a figure the card has not said", gate.allows(limit(0, 0, 50, 9_700)))
        assertTrue(lifts().isEmpty())
        sawGrant()
        sawInfo(1000, 200, 50, quick = true, length = 55)
        assertTrue(gate.allows(limit(0, 0, 50, 9_700)))
        assertFalse("put back without the limit on one payment", gate.allows(limit(1000, 0, 50, 9_700)))
        assertTrue(gate.allows(limit(1000, 200, 50, 9_700)))
        // the grant is the tap's: the sheet that looks for the card again starts without it
        gate.again()
        sawInfo(1000, 0, 50, quick = true, length = 55)
        assertNull(gate.seen.limits?.get(Figure.TAP))
        gate.sessionEnded()
    }

    /** BridgeTests testALiftKeptIsNotWrittenOverOrPutBackShort. */
    @Test
    fun aLiftKeptIsNotWrittenOverOrPutBackShort() {
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50)
        assertFalse("A: a part lift", gate.allows(limit(0)))
        assertTrue(gate.allows(limit(0, 0)))
        assertFalse("A: a second lift, which would keep 0 as the card's", gate.allows(limit(0, 0)))
        assertEquals(mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L), lifts().first().figures)
        assertFalse("B: the day alone", gate.allows(limit(1000)))
        assertFalse("nor the limit on one payment alone", gate.allows(limit(0, 200)))
        assertTrue(gate.allows(limit(1000, 200)))
        gate.sessionEnded()
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 0, 0, length = 30)
        assertNull(gate.seen.limits)
        assertFalse("C: no lift from them", gate.allows(limit(0, 0)))
        sawKey(cardKeyOf(8))
        sawInfo(1000, 200, 50)
        assertFalse("a request for another card than the one held", gate.allows(limit(1000, 200, 50, 9_700)))
        gate.sessionEnded()
    }

    /** BridgeTests testWhatSignsUnaskedUsesUpNoYes. */
    @Test
    fun whatSignsUnaskedUsesUpNoYes() {
        given(mapOf("label" to "set-limit", "figures" to listOf("noPin"), "numbers" to mapOf("noPin" to 800.0), "unit" to "usd"))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50)
        // the card says 9,700 to its owner; with none agreed on file, that is taken as the rate agreed at this first owner's read,
        // so 9,800 is within half and twice of both (iOS d7a00a41)
        assertEquals(9_700L, gate.seen.rate)
        assertEquals("the rate agreed, taken at the first owner's read", 9_700L, gate.rateAgreed(key))
        // a dollar card: the yes's numbers are in the card's own unit, which its record says in this tap
        sawRecord(1)
        assertTrue("the rate, unasked", gate.allows(limit(1000, 200, 50, 9_800)))
        assertEquals("and the keeper's yes is still there", 1, gate.approvals.size)
        assertTrue("for the allowance the keeper set", gate.allows(limit(1000, 200, 800, 9_800)))
        assertTrue(gate.approvals.isEmpty())
        assertFalse("once", gate.allows(limit(1000, 200, 900, 9_800)))
        gate.sessionEnded()
    }

    /** BridgeTests testALiftIsSettledOnlyByWhatTheCardSays. */
    @Test
    fun aLiftIsSettledOnlyByWhatTheCardSays() {
        for (answer in listOf("key", "thirty")) {
            val g = CardOwnerGate(CardKept.Memory()) { now }
            for (one in CardOwner.split(approval(mapOf("label" to "set-limit", "lift" to true)))) g.approvals.add(one to null)
            fun info(day: Long, tap: Long, noPin: Long, length: Int = 51) {
                val b = ByteArray(length)
                b[0] = 1
                b[1] = 23
                b[6] = 15
                b[16] = 1
                u32(day).copyInto(b, 12)
                if (length >= 42) {
                    u32(tap).copyInto(b, 30)
                    u32(noPin).copyInto(b, 34)
                }
                // a card of 2.3 says its rate to its owner's grant, given first, and its record's budget (Build 27)
                if (!g.seen.granted) g.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00), byteArrayOf(0x62, 0x00))
                if (length >= 51) u32(9_700).copyInto(b, 44)
                g.saw(byteArrayOf(0xB0.toByte(), 0x01, if (length == 30) 0x00 else 0x03, 0x00, 0x00), b + ok)
                if (g.seen.budget == null) g.seen.budget = 7
            }
            fun k() = g.saw(byteArrayOf(0xB0.toByte(), 0x10, 0x00, 0x00, 0x00), key + ok).also { g.proveKey() }
            g.sessionBegan()
            k()
            info(1000, 200, 50)
            assertTrue(g.allows(limit(0, 0, 50, 9_700)))
            assertTrue("the put-back, signed and never sent", g.allows(limit(1000, 200, 50, 9_700)))
            if (answer == "key") k() else info(1000, 200, 50, length = 30)
            assertEquals("F/G ($answer): the lift is still kept", 1, g.keptLifts().size)
            g.sessionEnded()
            g.sessionBegan()
            k()
            info(0, 0, 50)
            assertTrue("F/G ($answer): the next tap that finds it lifted puts it back", g.allows(limit(1000, 200, 50, 9_700)))
            g.sessionEnded()
        }
    }

    /** BridgeTests testNothingIsSignedWithoutTheCardsKey. */
    @Test
    fun nothingIsSignedWithoutTheCardsKey() {
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawInfo(1000, 200, 50)
        assertFalse("no key said in this tap", gate.allows(limit(0, 0, 50, 9_700)))
        assertFalse("not even a rate", gate.allows(limit(1000, 200, 50, 9_800)))
        sawKey()
        assertTrue(gate.allows(limit(0, 0, 50, 9_700)))
        gate.sessionEnded()
        // and with no session open at all, nothing: a yes is for a session, the card's answers too
        given(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000.0), "unit" to "sat"))
        assertFalse(gate.allows(limit(5000)))
        // a load is never this rule's to sign
        assertFalse(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.LOAD, ByteArray(16), ByteArray(0))))
    }

    /** BridgeTests testAKeptMoveIsUsedUpWhenTheCardTakesItsRecord. */
    @Test
    fun aKeptMoveIsUsedUpWhenTheCardTakesItsRecord() {
        val mint = "https://mint.example.com".toByteArray()
        gate.approved(approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "keep" to true, "card" to Bytes.hex(key))))
        val record = byteArrayOf(0x00, 0x02) + ByteArray(32) { 0x44 } + ByteArray(65) + byteArrayOf(mint.size.toByte()) + mint
        val write = CardOwner.SignRequest(key, CardOwner.Label.SET_CARD, ByteArray(16) { 7 }, record)
        gate.sessionBegan()
        sawKey()
        assertTrue("the record, against the move kept for this card", gate.allows(write))
        gate.sessionEnded()
        assertEquals("the move is still kept", 1, gate.keptMoves().size)
        gate.sessionBegan()
        sawKey()
        assertTrue("TAP CARD: the record signed again", gate.allows(write))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x32, 0x00, 0x00, 0x01, 0x00), byteArrayOf(0x6A, 0x80.toByte()))
        assertEquals("a refusal is not the card taking it", 1, gate.keptMoves().size)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x32, 0x00, 0x00, 0x01, 0x00), ok)
        assertTrue("the card took it: done with", gate.keptMoves().isEmpty())
        // the record it took is the one kept for the card now (FOXY-HIGH-16): only another mint needs a yes again
        val elsewhere = "https://other.example".toByteArray()
        val other = byteArrayOf(0x00, 0x02) + ByteArray(32) { 0x44 } + ByteArray(65) + byteArrayOf(elsewhere.size.toByte()) + elsewhere
        assertFalse("and no move after that", gate.allows(CardOwner.SignRequest(key, CardOwner.Label.SET_CARD, ByteArray(16) { 7 }, other)))
        assertTrue("its own record, as kept", gate.allows(write))
        gate.sessionEnded()
        // a move kept on the phone is read back by a bridge made later (Foxy started again)
        gate.approved(approval(mapOf("label" to "set-card", "mint" to "https://mint.example.com", "keep" to true, "card" to Bytes.hex(key))))
        val later = CardOwnerGate(kept) { now }
        later.sessionBegan()
        later.saw(byteArrayOf(0xB0.toByte(), 0x10, 0x00, 0x00, 0x00), key + ok).also { later.proveKey() }
        assertTrue(later.allows(write))
    }

    /** BridgeTests testAWithdrawalFromACardWithAPerSecondLimitAlone. */
    @Test
    fun aWithdrawalFromACardWithAPerSecondLimitAlone() {
        fun read(tap: Long, noPin: Long) {
            sawKey()
            sawInfo(0, 0, noPin, quick = true, length = 55, rate = 1000)
            sawGrant()
            sawInfo(0, tap, noPin, quick = true, length = 55, rate = 1000)
        }
        gate.sessionBegan()
        read(3000, 0)
        assertFalse("a lift nobody said yes to", gate.allows(limit(0, 0, 0, 1000)))
        gate.sessionEnded()
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        read(3000, 0)
        assertTrue("the per-second limit lifted under the yes", gate.allows(limit(0, 0, 0, 1000)))
        assertTrue("and put back", gate.allows(limit(0, 3000, 0, 1000)))
        gate.sessionEnded()
        for ((name, noPin) in listOf("the no-PIN allowance alone" to 500L, "no limit at all" to 0L)) {
            given(mapOf("label" to "set-limit", "lift" to true))
            gate.sessionBegan()
            read(0, noPin)
            assertFalse("$name: no lift, even with a yes", gate.allows(limit(0, 0)))
            gate.sessionEnded()
        }
    }

    /** BridgeTests testALimitTheKeeperChoseDropsALiftFromBeforeIt. */
    @Test
    fun aLimitTheKeeperChoseDropsALiftFromBeforeIt() {
        given(mapOf("label" to "set-limit", "lift" to true))
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 0)
        assertTrue(gate.allows(limit(0, 0)))
        gate.sessionEnded()
        given(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 500.0), "unit" to "sat"))
        gate.sessionBegan()
        sawKey()
        sawRecord(0)
        sawInfo(0, 0, 0)
        // the card left lifted, its lift kept: the figure the keeper did not name is held to what it was before the lift (Build 27)
        assertFalse("the daily limit left lifted under a yes that named only the one payment's", gate.allows(limit(0, 500)))
        assertTrue("the daily limit as it was, and 500 on one payment, as the keeper set", gate.allows(limit(1000, 500)))
        assertTrue("the lift let go: nothing of it is left lifted", lifts().isEmpty())
        assertFalse("and the old limits are not put back over it", gate.allows(limit(1000, 200)))
        gate.sessionEnded()
    }

    /** A kept list that is not one (a file cut short, or edited) is read as none, never as a yes. */
    @Test
    fun aKeptListThatCannotBeReadIsNone() {
        kept.write(CardKept.MOVES, "[{\"label\":\"set-card\"")
        kept.write(CardKept.LIFTS, "{\"card\":5}")
        assertTrue(gate.keptMoves().isEmpty())
        assertTrue(gate.keptLifts().isEmpty())
        kept.write(CardKept.MOVES, "[{\"label\":\"reset\",\"card\":\"${Bytes.hex(key)}\",\"keep\":true}]")
        assertTrue("only a record's move is kept", gate.keptMoves().isEmpty())
        kept.write(CardKept.LIFTS, "[{\"card\":\"${Bytes.hex(key)}\",\"day\":-1}]")
        assertTrue(gate.keptLifts().isEmpty())
    }

    /**
     * The page's own taps (tests/fixtures/card-gate-flows.json, written by iOS's node suites with the rule's model,
     * every step of every flow that takes money off the keeper's own card, and the attacks), replayed through this
     * rule: every signature must be allowed or refused as on iOS (FoxyTests/CardGateReplayTests.swift).
     */
    @Test
    fun thePagesOwnTapsPassTheRuleAsOnIOS() {
        @Suppress("UNCHECKED_CAST")
        val flows = TestSupport.fixture("card-gate-flows.json") as List<Map<String, Any?>>
        assertTrue("a flow for each that takes money off the keeper's own card", flows.size >= 7)
        var signed = 0
        var refused = 0
        var differ = 0
        for (flow in flows) {
            val name = flow["flow"] as? String ?: "?"
            @Suppress("UNCHECKED_CAST")
            val steps = flow["steps"] as List<Map<String, Any?>>
            val g = CardOwnerGate(CardKept.Memory()) { now }
            var lifted = false
            for ((n, step) in steps.withIndex()) {
                @Suppress("UNCHECKED_CAST")
                val body = step["body"] as? Map<String, Any?>
                when (step["step"]) {
                    "approve" -> {
                        val a = CardOwner.approval(body!!, now)
                        assertTrue("$name #$n: a yes the phone would refuse to ask", a != null && CardOwner.question(a) != null)
                        g.approved(a!!)
                    }
                    // this phone's owner key for a card, as cardOwnerKey answered it (iOS 8e70e8d6, B3-H7: a claim is noted and pegged only for it)
                    "ownerKey" -> g.noteOwnerKey(Bytes.fromHex(step["card"] as String)!!, Bytes.fromHex(step["pub"] as String)!!)
                    // the sixteen bytes the phone handed the page for the tap's AUTH (cardAuthNonce): the card's recorded proof is over them
                    "nonce" -> g.seen.authNonce = Bytes.fromHex(step["nonce"] as String)!!
                    "begin" -> g.sessionBegan()
                    "again" -> g.again()
                    "end" -> g.sessionEnded()
                    "saw" -> {
                        val apdu = Bytes.fromHex(step["apdu"] as String)!!
                        g.saw(apdu, Bytes.fromHex(step["answer"] as String)!!)
                        // (iOS's recording since build 3 carries the card's own proof over the phone's nonce: the `nonce` step, then the AUTH)
                    }
                    "sign" -> {
                        val request = CardOwner.signRequest(body!!)
                        assertTrue("$name #$n", request != null)
                        val recorded = step["allowed"] as? Boolean ?: false
                        // where the record this phone keeps at a GET_INFO refuses what iOS d0deb8bb recorded as signed (each named,
                        // and each still recorded as signed: once iOS records it refused, the name goes)
                        if ((name to n) in RECORD_KEPT_AT_INFO) {
                            assertTrue("$name #$n is named as a difference from iOS, so iOS recorded it signed", recorded)
                            differ++
                        }
                        // where the keeper's 10% rule (2026-11-19) refuses what iOS d7a00a41 recorded as signed
                        val want = if ((name to n) in TEN_PERCENT_REFUSES || (name to n) in RECORD_KEPT_AT_INFO) false else recorded
                        assertEquals("$name #$n: ${request!!.label.raw} ${Bytes.hex(request.value)}", want, g.allows(request))
                        if (want) signed++ else refused++
                        if (want && request.label == CardOwner.Label.SET_LIMIT && Bytes.hex(request.value.copyOf(4)) == "00000000") lifted = true
                    }
                    else -> throw AssertionError("$name #$n: no such step")
                }
            }
            if (flow["lifts"] == true) assertTrue("$name: the flow lifted the card's limit under the keeper's yes", lifted)
            g.sessionEnded()
        }
        assertTrue(signed > 0)
        assertTrue("the attacks are refused", refused > 0)
        assertEquals("every difference named is in the recording", RECORD_KEPT_AT_INFO.size, differ)
    }

    /** The steps of iOS's recorded flows the phone refuses where iOS signed them: none, since the recording at f54e2b2a (b19/rate10). */
    private val TEN_PERCENT_REFUSES = emptySet<Pair<String, Int>>()

    /**
     * Where this phone refuses what iOS d0deb8bb recorded as signed, on purpose: the record of a card that proved its key is
     * kept (FOXY-HIGH-16) at the GET_INFO that first says the card has an owner, as well as at the AUTH and the GET_CARD.
     * iOS adopts it only at those two, so in a tap read in the order GET_KEY, AUTH, grant, GET_CARD, GET_INFO it keeps none.
     * In ATTACKS a reset this phone signed (#182) lets go of the card's peg; the next tap's record says bitcoin (#191) and a
     * yes in sats is signed (#193); here that record is kept, at #192. The next taps' records say dollars (#202, #214, #224)
     * with no record this phone signed in between, so the yes in dollars at #206 and at #227 is held to the bitcoin kept and
     * not signed. iOS's own section K of tests/flashcard-gate.js asks exactly this ("its record is kept as the dollar card's it
     * proved itself in above ... whatever a later read says"): iOS met it there only because an earlier tap read GET_CARD a
     * second time after its GET_INFO (#17). [aProvedCardsRecordIsKeptAtItsGetInfoWhateverTheOrderOfTheReads]
     *
     * None since iOS 54796586 (Build 30, backlog 551, M04): iOS keeps the record at GET_INFO too, as this phone does, and its
     * recording at ab276d8b refuses #206 and #227 itself.
     */
    private val RECORD_KEPT_AT_INFO = emptySet<Pair<String, Int>>()

    /**
     * FOXY-HIGH-16 in the order the attacks read a card (its key and proof, GET_CARD, then the grant and GET_INFO): the record
     * of a card that proved its key is kept at the GET_INFO that says it has an owner, so a later tap's record in the other
     * unit moves nothing. Without that, a yes to 5,000 sats on one payment, read from a record that now says bitcoin, would write
     * 5,000 to a card that proved itself a dollar card: $50 on one payment where the keeper meant about 52 cents.
     */
    @Test
    fun aProvedCardsRecordIsKeptAtItsGetInfoWhateverTheOrderOfTheReads() {
        gate.sessionBegan()
        sawKey()
        sawRecord(1)
        assertTrue("not yet: nothing in the tap has said the card has an owner", gate.keptPegs().none { it.unit != null })
        sawInfo(2000, 1000, 500)
        assertEquals("kept at the GET_INFO that says it has one", 1, gate.keptPegs().single().unit)
        gate.sessionEnded()
        // a later tap, its key proved again, whose record says bitcoin; the keeper's yes to 5,000 sats on one payment
        given(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 5000.0), "unit" to "sat"))
        gate.sessionBegan()
        sawKey()
        sawRecord(0)
        sawInfo(2000, 1000, 500)
        assertEquals("the record kept stands", 1, gate.keptPegs().single().unit)
        assertFalse("5,000 sats said yes to, on a card kept as a dollar card", gate.allows(limit(2000, 5000, 500, 9_700)))
        assertEquals("and the yes is not used up", 1, gate.approvals.size)
        gate.sessionEnded()
        // the same number said yes to in dollars: the card's own unit, as kept
        given(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 5000.0), "unit" to "usd"))
        gate.sessionBegan()
        sawKey()
        sawRecord(0)
        sawInfo(2000, 1000, 500)
        assertTrue(gate.allows(limit(2000, 5000, 500, 9_700)))
        gate.sessionEnded()
    }

    /**
     * A card kept as a dollar card (FOXY-HIGH-16, [CardOwner.Peg.unit]) is never re-pegged with nobody asked, whatever a later
     * tap's record says: its figures are cents and never move (iOS d0deb8bb `repegged`, `peg?.unit ?? seen.unit`). Android read
     * only the tap's own record, so a record rewritten to bitcoin in a proved tap had the keeper's $10.00 a day written as up to
     * twice it with nobody asked.
     */
    @Test
    fun aCardKeptAsADollarCardIsNeverRepeggedWhateverALaterRecordSays() {
        // (GET_INFO before GET_CARD, the honest page's order, so the record is kept at the GET_CARD on both phones)
        given(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 1000.0), "unit" to "usd"))
        gate.sessionBegan()
        sawKey()
        sawInfo(500, 200, 50)
        sawRecord(1)
        assertTrue("the keeper's $10.00 a day", gate.allows(limit(1000, 200, 50, 9_700)))
        assertEquals(1, gate.keptPegs().single().unit)
        assertEquals(1000L, gate.keptPegs().single().day)
        gate.sessionEnded()
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50)
        sawRecord(0)
        assertFalse("a dollar card's day re-pegged as if it were bitcoin", gate.allows(limit(1900, 200, 50, 9_700)))
        assertTrue("its own figures, with nobody asked, still", gate.allows(limit(1000, 200, 50, 9_700)))
        gate.sessionEnded()
        // the pure rule: a bitcoin card kept as one re-pegs within half and twice; kept as a dollar card, never, whatever the tap says
        val limits = mapOf(Figure.DAY to 1000L, Figure.TAP to 200L, Figure.NO_PIN to 50L)
        val bitcoin = CardOwner.Seen(key = key, unit = 0x00, limits = limits, proved = true)
        val peg = CardOwner.Peg(key, 1000, null, null)
        assertTrue(CardOwner.repegged(limit(1900), bitcoin, listOf(peg)))
        assertTrue("nothing kept of its record: the tap's", CardOwner.repegged(limit(1900), bitcoin, listOf(peg.settled(null, 7, 0))))
        assertFalse(CardOwner.repegged(limit(1900), bitcoin, listOf(peg.settled(1 to "https://m".toByteArray(), null, null))))
        assertTrue(CardOwner.repegged(limit(1900), bitcoin, listOf(peg.settled(0 to "https://m".toByteArray(), null, null))))
    }

    /** A kept list that is never kept: writes report failure and nothing reads back. */
    private class Broken : CardKept {
        override fun read(name: String): String? = null
        override fun write(name: String, text: String?): Boolean = false
    }

    private fun CardOwnerGate.tap(day: Long, tap: Long, noPin: Long) {
        sessionBegan()
        saw(byteArrayOf(0xB0.toByte(), 0x10, 0x00, 0x00, 0x00), key + ok).also { proveKey() }
        val info = ByteArray(51)
        info[0] = 1
        info[1] = 23
        info[6] = 15
        info[16] = 1
        u32(day).copyInto(info, 12)
        u32(tap).copyInto(info, 30)
        u32(noPin).copyInto(info, 34)
        // the owner's grant first, as a card of 2.3 answers it (6200), so the rate is said; then the record: dollars, budget 7
        saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00), byteArrayOf(0x62, 0x00))
        u32(9_700).copyInto(info, 44)
        saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0x00, 0x00), info + ok)
        val mint = "https://mint.example.com".toByteArray()
        val record = ByteArray(106)
        record[2] = 1
        record[105] = mint.size.toByte()
        saw(byteArrayOf(0xB0.toByte(), 0x16, 0x00, 0x00, 0x00), record + mint + ok)
    }

    /** A lift whose put-back the phone could not keep is not signed: the card would be left with no limit and nothing to put it back from. */
    @Test
    fun aLiftThatCannotBeKeptIsNotSigned() {
        val lift = mapOf("label" to "set-limit", "lift" to true, "card" to Bytes.hex(key))
        // the same lift with a list that keeps is signed: the refusal below is the kept list's alone
        val working = CardOwnerGate(CardKept.Memory()) { now }
        assertTrue(working.approved(approval(lift)))
        working.tap(1000, 200, 50)
        assertTrue(working.allows(limit(0, 0, 50, 9_700)))

        val gate = CardOwnerGate(Broken()) { now }
        assertTrue("a lift's yes keeps nothing on the phone until it is used", gate.approved(approval(lift)))
        gate.tap(1000, 200, 50)
        assertFalse("nothing kept to put it back from: not lifted", gate.allows(limit(0, 0, 50, 9_700)))
        assertFalse("nor on a second try in the same session", gate.allows(limit(0, 0, 50, 9_700)))
    }

    /** The file the lifts and moves are kept in says when it could not be written, and a failed write is no list kept. */
    @Test
    fun aKeptFileThatCannotBeWrittenSaysSo() {
        val dir = TestSupport.tempDir("card-kept")
        val files = CardKept.Files(dir)
        assertTrue(files.write(CardKept.LIFTS, "[]"))
        assertEquals("[]", files.read(CardKept.LIFTS))
        assertTrue(files.write(CardKept.LIFTS, null))
        assertNull(files.read(CardKept.LIFTS))
        // a folder that cannot be made (a file is in its way): written, it says no
        val inTheWay = java.io.File(dir, "in-the-way").also { it.writeText("x") }
        val gone = CardKept.Files(java.io.File(inTheWay, "kept"))
        assertFalse(gone.write(CardKept.LIFTS, "[]"))
        val gate = CardOwnerGate(gone) { now }
        gate.approved(approval(mapOf("label" to "set-limit", "lift" to true, "card" to Bytes.hex(key))))
        gate.tap(1000, 200, 50)
        assertFalse(gate.allows(limit(0, 0, 50, 9_700)))
    }

    /** A move the phone could not keep is no yes: nothing of it is kept, and the page is told no. */
    @Test
    fun aMoveThatCannotBeKeptKeepsNothingOfItsYes() {
        val gate = CardOwnerGate(Broken()) { now }
        assertFalse(gate.approved(approval(mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to true, "card" to Bytes.hex(key), "lift" to true))))
        assertTrue("not its lift either", gate.approvals.isEmpty())
        assertTrue(gate.keptMoves().isEmpty())
    }

    /** A limit the keeper chose is not signed while a lift from before it cannot be dropped from the phone; the yes stays for a retry. */
    @Test
    fun aLimitIsNotSignedOverALiftThatCannotBeDropped() {
        val lifted = """[{"card":"${Bytes.hex(key)}","day":1000,"tap":200,"noPin":50}]"""
        val stuck = object : CardKept {
            override fun read(name: String): String? = if (name == CardKept.LIFTS) lifted else null
            override fun write(name: String, text: String?): Boolean = false
        }
        val gate = CardOwnerGate(stuck) { now }
        gate.approved(approval(mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 5000.0), "unit" to "usd")))
        gate.tap(0, 0, 50)
        assertFalse(gate.allows(limit(5000, 200, 50, 9_700)))
        assertEquals("the yes is not used up", 1, gate.approvals.size)
    }

    /** A yes's ninety seconds are the gate's clock's: a phone asleep for an hour (a clock that counts sleep) finds it gone. */
    @Test
    fun aYesGivenBeforeASleepIsGoneAfterIt() {
        var clock = 1_000L
        val gate = CardOwnerGate(CardKept.Memory()) { clock }
        gate.approved(CardOwner.approval(mapOf("label" to "reset", "value" to ""), gate.now())!!)
        assertEquals("given at the gate's own time", 1_000L, gate.approvals.single().first.at)
        clock += 3_600_000
        gate.tap(1000, 200, 50)
        assertTrue(gate.approvals.isEmpty())
        assertFalse(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
        // on a phone the clock is one that counts sleep (System.nanoTime does not): WebHost hands the bridge elapsedRealtime
        val webHost = java.io.File(System.getProperty("foxy.mainSrc")!!, "io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue(webHost.contains("cardClock = { SystemClock.elapsedRealtime() }"))
    }

    /** The page started loading again: the yeses given to it before go, bound or not; the kept moves stay. */
    @Test
    fun aPageThatStartsAgainHasNoYes() {
        gate.approved(approval(mapOf("label" to "reset", "value" to "")))
        gate.approved(approval(mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to true, "card" to Bytes.hex(key))))
        gate.sessionBegan()
        gate.approved(approval(mapOf("label" to "change-pin", "value" to "31323334")))
        val before = gate.page
        gate.pageStarted()
        assertEquals(before + 1, gate.page)
        assertTrue(gate.approvals.isEmpty())
        assertEquals("a move is the card's, not the page's", 1, gate.keptMoves().size)
        sawKey()
        assertFalse(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
    }

    /**
     * Build 27: the Cashu Card's applet is the only one chosen, and its answers are the ones the rule reads: the owner's grant
     * answered 6200 (the grant given, nothing written) counts as the grant, so the card's limit on one payment is read after it.
     */
    @Test
    fun theGrantOfACardOf23Is6200() {
        gate.sessionBegan()
        sawKey()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00), byteArrayOf(0x62, 0x00))
        assertTrue("6200 is the grant on a card of 2.3", gate.seen.granted)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00), byteArrayOf(0x62, 0x01))
        // any other 62xx, or a 6200 to another command, is nothing the rule reads
        gate.again()
        sawKey()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0x00, 0x00), byteArrayOf(0x62, 0x01))
        assertFalse(gate.seen.granted)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0x00, 0x00), byteArrayOf(0x62, 0x00))
        assertFalse(gate.seen.granted)
    }

    /** A GET_INFO answer of a card with no owner (byte 16 zero), with a day's limit of 1000. */
    private fun CardOwnerGate.sawUnowned() {
        val info = ByteArray(51)
        info[0] = 1
        info[1] = 23
        info[6] = 15
        u32(1000).copyInto(info, 12)
        saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0x00, 0x00), info + ok)
    }

    private fun CardOwnerGate.sawKeyOf(k: ByteArray) = saw(byteArrayOf(0xB0.toByte(), 0x10, 0x00, 0x00, 0x00), k + ok).also { proveKey() }

    /** This phone's owner key for a card in these tests (cardOwnerKey's answer, as the gate notes it). */
    private val ownerPub = byteArrayOf(0x04) + ByteArray(64) { 0x55 }

    /**
     * SET_OWNER answered 9000: the card took an owner. The key it took is the one this phone derived for the card held
     * (noted as cardOwnerKey notes it), unless `ours` is false (iOS 8e70e8d6, B3-H7).
     */
    private fun CardOwnerGate.sawOwnerTaken(ours: Boolean = true) {
        if (ours) seen.key?.let { noteOwnerKey(it, ownerPub) }
        saw(byteArrayOf(0xB0.toByte(), 0x43, 0x00, 0x00, 0x41) + ownerPub, ok)
    }

    /**
     * "No owner" signs nothing unasked, from any key (iOS b19/cardapp 1a7de815; red team 2026-11-19): a phone restored
     * from the words has no list of the cards it set up, so a relay of its own card saying it has no owner would
     * otherwise be signed any limit. A new card's first numbers go on under its PIN (SET_LIMIT_PIN) before the claim.
     * The list of cards that took an owner here is still kept from SET_OWNER answered 9000 (it decides pegsAtSetUp).
     * Replaces noOwnerIsTakenOnlyFromACardNeverSetUpHere (iOS a935dcbb): iOS's BridgeTests of that name still asserts
     * the old rule at 4c4be9c7 (READ; BridgeTests runs only in Xcode).
     */
    @Test
    fun noOwnerIsNeverTakenAtItsWord() {
        val wide = limit(0, 0xFFFF_FFFFL, 0xFFFF_FFFFL)
        // an older card's set-up: no owner, then SET_OWNER, then limits with the owner key, in one tap
        gate.sessionBegan()
        gate.sawKeyOf(key)
        gate.sawUnowned()
        assertFalse("no owner said: nothing signed unasked, however small", gate.allows(limit(0, 500, 100)))
        assertFalse("nor any limit with a rate in the form of 2.3", gate.allows(limit(0, 0xFFFF_FFFFL, 0xFFFF_FFFFL, 1)))
        gate.sawOwnerTaken()
        gate.sawKeyOf(key)
        gate.sessionEnded()
        assertTrue("the card that took its owner here is kept as one that has", gate.setUpBefore(key))
        // later, something gives that card's key and says it has no owner
        gate.sessionBegan()
        gate.sawKeyOf(key)
        gate.sawUnowned()
        assertFalse(gate.allows(wide))
        gate.sessionEnded()
        // a card never seen here, saying it has none: nothing either (a phone restored from the words cannot tell)
        val other = cardKeyOf(2)
        val first = CardOwner.SignRequest(other, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, byteArrayOf(0, 0, 1, 0))
        gate.sessionBegan()
        gate.sawKeyOf(other)
        gate.sawUnowned()
        assertFalse("a key this phone has no note of, saying it has none", gate.allows(first))
        assertFalse(gate.allows(wide.let { CardOwner.SignRequest(other, it.label, it.nonce, it.value) }))
        gate.sessionEnded()
        assertFalse("nothing signed, nothing noted", gate.setUpBefore(other))
        // a card takes its owner (SET_OWNER answered 9000): kept from that answer alone
        val fourth = cardKeyOf(4)
        gate.sessionBegan()
        gate.sawKeyOf(fourth)
        gate.sawUnowned()
        gate.sawOwnerTaken()
        gate.sessionEnded()
        assertTrue(gate.setUpBefore(fourth))
        // kept on the phone: a gate made again over the same files knows them
        val again = CardOwnerGate(kept) { now }
        assertTrue(again.setUpBefore(key) && again.setUpBefore(fourth))
    }

    /** A set-up whose card cannot be noted on the phone signs nothing unasked: the next "no owner" from it could not be told apart. */
    @Test
    fun aSetUpThatCannotBeNotedSignsNothing() {
        val third = cardKeyOf(3)
        val stuck = object : CardKept {
            val files = HashMap<String, String>()
            override fun read(name: String): String? = files[name]
            override fun write(name: String, text: String?): Boolean {
                if (name == CardKept.SETUP) return false
                if (text == null) files.remove(name) else files[name] = text
                return true
            }
        }
        val g = CardOwnerGate(stuck) { now }
        g.sessionBegan()
        g.sawKeyOf(third)
        g.sawUnowned()
        assertFalse(g.allows(CardOwner.SignRequest(third, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, byteArrayOf(0, 0, 1, 0))))
        // the real files: the list is a file of its own beside the moves and lifts, read back as written
        val dir = TestSupport.tempDir("card-setup")
        val files = CardKept.Files(dir)
        val g2 = CardOwnerGate(files) { now }
        g2.sessionBegan()
        g2.sawKeyOf(third)
        g2.sawUnowned()
        g2.sawOwnerTaken()
        g2.sessionEnded()
        assertTrue(java.io.File(dir, CardKept.SETUP + ".json").isFile)
        assertTrue(CardOwnerGate(CardKept.Files(dir)) { now }.setUpBefore(third))
    }

    /**
     * Build 27, the pegs (NativeSeedBridge.swift `CardPegs`): the holder's numbers written at a card's first set-up
     * (SET_LIMIT_PIN, 33) are pegged at those sats for the card; a later write of the same dollars at another price signs
     * unasked within half and twice of them, on a bitcoin card only. A yes's own numbers on a bitcoin card are pegged as it
     * signs. A reset this phone signed (RESET_CARD P1 = 0) lets go of the card's set-up and its peg.
     */
    @Test
    fun aBitcoinCardsDollarFiguresArePeggedAndARePeggedLimitSignsUnasked() {
        gate.sessionBegan()
        sawKey()
        // the holder's numbers at a first set-up: the day's 1000, the one payment's 200, the allowance 50 (sats); only in the
        // set-up tap, the card having said it has no owner (iOS f54e2b2a, CardOwner.pegsAtSetUp)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x33, 0x00, 0x00, 0x0C) + u32(1000) + u32(200) + u32(50), ok)
        assertTrue("not before the card said it has no owner", gate.keptPegs().isEmpty())
        sawNoOwner()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x33, 0x00, 0x00, 0x0C) + u32(1000) + u32(200) + u32(50), ok)
        // held until the card takes this phone as its owner, having proved its key in this tap (iOS cf8ab472, H3)
        assertTrue("held, not pegged, at the SET_LIMIT_PIN", gate.keptPegs().isEmpty())
        gate.seen.proved = true
        gate.sawOwnerTaken()
        assertEquals(listOf(CardOwner.Peg(key, 1000, 200, 50)), gate.keptPegs())
        assertTrue("on the phone, in its own file", kept.files.containsKey(CardKept.PEGS))
        gate.sessionEnded()
        // a later visit: the price has moved, the same dollars are 1900 sats a day now
        gate.sessionBegan()
        sawKey()
        sawRecord(0)
        sawInfo(1000, 200, 50)
        assertTrue("re-pegged within twice", gate.allows(limit(1900, 200, 50, 9_700)))
        assertFalse("past twice the sats it was set at", gate.allows(limit(4100, 200, 50, 9_700)))
        gate.sessionEnded()
        // a dollar card's figures never move
        gate.sessionBegan()
        sawKey()
        sawRecord(1)
        sawInfo(1000, 200, 50)
        assertFalse(gate.allows(limit(1900, 200, 50, 9_700)))
        gate.sessionEnded()
        // a yes's numbers on a bitcoin card are pegged as it signs
        given(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 700.0), "unit" to "sat"))
        gate.sessionBegan()
        sawKey()
        sawRecord(0)
        sawInfo(1000, 200, 50)
        assertTrue(gate.allows(limit(1000, 700, 50, 9_700)))
        // with the rate the card said at the first owner's read that found none kept (iOS d7a00a41)
        // and the card's record and settings, kept from this proved tap (FOXY-HIGH-16)
        assertEquals(listOf(CardOwner.Peg(key, 1000, 700, 50, 9_700, null, 0, "https://mint.example.com".toByteArray(), 7, 0)), gate.keptPegs())
        gate.sawOwnerTaken()
        assertTrue(gate.setUpBefore(key))
        // a reset answered 9000 that this phone did not sign moves nothing (iOS f54e2b2a, CardOwner.dropsAtReset)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x00, 0x00), ok)
        assertTrue(gate.setUpBefore(key))
        assertEquals(1, gate.keptPegs().size)
        gate.sessionEnded()
        // a reset this phone signed: the card's set-up and peg go (a let-go of change, P1 = 1, keeps them)
        given(mapOf("label" to "reset", "value" to ""))
        gate.sessionBegan()
        sawKey()
        assertTrue(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x01, 0x00), ok)
        assertTrue(gate.setUpBefore(key))
        assertEquals(1, gate.keptPegs().size)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x00, 0x00), ok)
        assertFalse("set up again under its key after a reset", gate.setUpBefore(key))
        assertTrue(gate.keptPegs().isEmpty())
        gate.sessionEnded()
    }

    /** Build 27: the card's rate, said to its owner's grant, and its owner, read from its own answers in the tap. */
    @Test
    fun theRateAndTheOwnerAreReadFromTheCardsOwnAnswers() {
        gate.sessionBegan()
        sawKey()
        sawInfo(1000, 200, 50, owner = false)
        assertNull("read before the grant", gate.seen.rate)
        assertTrue(gate.seen.owned)
        assertFalse("no rate said to its owner: nothing unasked", gate.allows(limit(1000, 200, 50, 9_700)))
        sawInfo(1000, 200, 50)
        assertEquals(9_700L, gate.seen.rate)
        assertFalse("past twice the card's", gate.allows(limit(1000, 200, 50, 19_500)))
        assertTrue("the price moved 7%", gate.allows(limit(1000, 200, 50, 10_400)))
        assertEquals("and the card holds that from here", 10_400L, gate.seen.rate)
        assertFalse("another rollover budget", gate.allows(CardOwner.SignRequest(key, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 },
            u32(1000) + u32(200) + u32(50) + byteArrayOf(30) + u32(10_400))))
        // a refresh, for the card held that has an owner
        // (its header's time this phone's clock, FOXY-HIGH-17)
        val t = System.currentTimeMillis() / 1000
        val header = ByteArray(80) { 0x11 }.also { for (i in 0..3) it[68 + i] = (t shr (8 * i)).toByte() }
        assertTrue(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.REFRESH, ByteArray(16) { 7 }, header)))
        assertFalse("a header from 1979: the keeper is asked", gate.allows(CardOwner.SignRequest(key, CardOwner.Label.REFRESH, ByteArray(16) { 7 }, ByteArray(80) { 0x11 })))
        gate.sessionEnded()
    }

    /**
     * iOS d7a00a41, the rate agreed (CardPegs.keep(card:rate:)): the rate written at a card's set-up (SET_LIMIT_PIN with a
     * rate), the rate a keeper's yes named once it is signed, and, for a card kept with none, the rate it says at the first
     * owner's read. A rate written with nobody asked is then held within half and twice of it as well as of the card's own,
     * so a walk of honest-looking steps stops at twice the agreed rate; a reset this phone signed drops it.
     */
    @Test
    fun aRateWrittenUnaskedIsHeldNearTheRateAgreed() {
        gate.sessionBegan()
        sawKey()
        sawNoOwner()
        // the holder's numbers and rate at a first set-up: 17 bytes, the rate 1,000 ($100,000 for one bitcoin)
        val setUp = u32(1000) + u32(200) + u32(50) + byteArrayOf(7) + u32(1_000)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x33, 0x00, 0x00, setUp.size.toByte()) + setUp, ok)
        gate.seen.proved = true
        gate.sawOwnerTaken()
        assertEquals("the rate written at its set-up, kept as the one agreed", 1_000L, gate.rateAgreed(key))
        gate.sessionEnded()
        // a later visit: the card holds 2,000 (twice), and a rate of 3,000 is near that but three times the agreed
        gate.sessionBegan()
        sawKey()
        sawRecord(1)
        sawInfo(1000, 200, 50, rate = 2_000)
        assertEquals("a rate already agreed is not replaced at a read", 1_000L, gate.rateAgreed(key))
        assertFalse("three times the agreed rate", gate.allows(limit(1000, 200, 50, 3_000)))
        assertFalse("10% everywhere: the card's own, twice the agreed rate", gate.allows(limit(1000, 200, 50, 2_000)))
        assertFalse("back toward the agreed rate, a price still past 10% of it", gate.allows(limit(1000, 200, 50, 1_112)))
        assertTrue("a price within 10% of the agreed one (and within half of the card's own)", gate.allows(limit(1000, 200, 50, 1_111)))
        gate.sessionEnded()
        // a SET_LIMIT_PIN answered 9000 outside a set-up tap moves nothing (iOS f54e2b2a)
        gate.sessionBegan()
        sawKey()
        val other = u32(1000) + u32(200) + u32(50) + byteArrayOf(7) + u32(5_000)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x33, 0x00, 0x00, other.size.toByte()) + other, ok)
        assertEquals(1_000L, gate.rateAgreed(key))
        gate.sessionEnded()
        // the keeper's yes to a rate: once signed, that rate is the one agreed
        given(mapOf("label" to "set-limit", "rate" to 3_000.0))
        gate.sessionBegan()
        sawKey()
        sawRecord(1)
        sawInfo(1000, 200, 50, rate = 2_000)
        assertTrue("the rate the keeper said yes to", gate.allows(limit(1000, 200, 50, 3_000)))
        assertEquals(3_000L, gate.rateAgreed(key))
        gate.sessionEnded()
        // a reset this phone signed lets the agreed rate go with the peg
        given(mapOf("label" to "reset", "value" to ""))
        gate.sessionBegan()
        sawKey()
        assertTrue(gate.allows(CardOwner.SignRequest(key, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x00, 0x00), ok)
        assertEquals(0L, gate.rateAgreed(key))
        assertNull(gate.seen.agreed)
        gate.sessionEnded()
    }

    /**
     * The rate agreed is taken from the card's own answer however the tap orders it: GET_INFO before GET_KEY too (iOS
     * d7a00a41 took it only when the key came first, so a page that asked the other way round had no agreed rate to be
     * held to). Not once a rate was signed in the tap.
     */
    @Test
    fun theAgreedRateIsTakenWhicheverWayTheTapAsks() {
        gate.sessionBegan()
        sawGrant()
        sawInfo(1000, 200, 50, rate = 9_700, owner = false)
        assertEquals("no key yet: nothing kept", 0L, gate.rateAgreed(key))
        sawKey()
        assertEquals("the card's own rate, said before its key", 9_700L, gate.rateAgreed(key))
        assertEquals(9_700L, gate.seen.agreed)
        sawRecord(1)
        assertFalse("twice it, unasked", gate.allows(limit(1000, 200, 50, 19_400)))
        assertTrue(gate.allows(limit(1000, 200, 50, 10_000)))
        assertTrue("signed, so never agreed", gate.seen.rateSigned)
        assertEquals(9_700L, gate.rateAgreed(key))
        gate.sessionEnded()
    }
}
