package io.islandbitcoin.foxy.bridge

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.concurrent.Executor

/**
 * iOS build 3's card claim and kept-list fixes, ported (FoxyTests/CardClaimPegTests.swift, CardSecretsTests' readList,
 * BridgeTests' CRD-H4 and B3-H7 cases, NUT13Tests' CRD-H1):
 *  - cf8ab472 (red team 2026-11-23 H3): a set-up's numbers (SET_LIMIT_PIN, 0x33) are held, and pegged only once the card
 *    takes this phone as its owner (SET_OWNER P1 = 0) and has proved its key (AUTH); "no owner" and "an owner" are never
 *    both held.
 *  - 0816f78b (B3-H7 bounds): a claim pegs only numbers the keeper can set (figures 0..999,999,999, a rate 0 or
 *    100..20,000), and a rate a card says outside 100..20,000 is never taken as agreed.
 *  - 8e70e8d6 (B3-H7 owner key): a claim is noted and pegged only when it gave the card the owner key this phone derived.
 *  - 35e29be8 (B3-H7 nonce): an AUTH proves the card's key only over sixteen bytes this phone made for the tap
 *    (`cardAuthNonce`), used once.
 *  - ecca5e0e (B3-H6), 2b37ae2b (CRD-H4), ab6c4de2 and 83395d82: a kept list the phone will not give is not known, and
 *    no write goes over it; one this build cannot read is kept aside whole as `.broken`, and the list starts afresh.
 *  - 26336c52 (CRD-H1): only a whole reset signed (an empty value) lets a RESET_CARD answered 9000 forget the card.
 *  - 22911482: a figure over 999,999,999 is never adopted at a first owner's read.
 */
class CardClaimPegTest {
    private val ok = byteArrayOf(0x90.toByte(), 0x00)

    /** The card's secret key in these tests, and its compressed public key. */
    private val secret = ByteArray(31) { 0x11 } + byteArrayOf(0x01)
    private val cardKey: ByteArray = NUT13.publicKey(secret)

    private fun sha(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    private fun u32(n: Long): ByteArray = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

    /** The sixteen bytes this phone handed the page for the tap's AUTH (cardAuthNonce) in these tests. */
    private val nonce = ByteArray(16) { 0xA5.toByte() }

    /** An AUTH as the page sends it (b0 15 00 00 10 <16 bytes> 50) and the card's answer (status off), signed by `signer`, over `mine`. */
    private fun auth(signer: ByteArray, key: ByteArray, mine: ByteArray = nonce): Pair<ByteArray, ByteArray> {
        val theirs = ByteArray(16) { 0x5A }
        val tag = sha(CardOwner.AUTH_LABEL)
        val digest = sha(tag + tag + mine + theirs + key)
        val sig = Secp256k1.signSchnorr(digest, signer, ByteArray(32) { 3 })
        return (byteArrayOf(0xB0.toByte(), 0x15, 0, 0, 16) + mine + byteArrayOf(0x50)) to (theirs + sig)
    }

    /** The phone's own SET_LIMIT_PIN value at a set-up: day 0, 20,000 a tap, 5,000 no-PIN, budget 7, `rate`, window on. */
    private fun setUpValue(day: Long = 0, tap: Long = 20_000, noPin: Long = 5_000, rate: Long = 1_000): ByteArray =
        u32(day) + u32(tap) + u32(noPin) + byteArrayOf(7) + u32(rate) + byteArrayOf(1)

    /** A set-up tap as the gate keeps it: the key given, "no owner", the numbers held at the SET_LIMIT_PIN. */
    private fun setUpSeen(key: ByteArray, held: ByteArray = setUpValue()): CardOwner.Seen {
        var seen = CardOwner.Seen(key = key)
        val info = ByteArray(59)
        seen = CardOwner.seenAfterInfo(seen, info)
        assertTrue(CardOwner.pegsAtSetUp(seen, emptyList()))
        seen.heldPegs = held
        return seen
    }

    // MARK: CardOwner, the pure rules

    @Test
    fun theCardsOwnAuthProvesItsKeyOverThisTapsNonceOnly() {
        val good = auth(secret, cardKey)
        assertTrue(CardOwner.authProved(good.first, good.second, cardKey, nonce))
        // a device that gives the card's key cannot sign for it
        val fake = auth(ByteArray(31) { 0x22 } + byteArrayOf(0x02), cardKey)
        assertFalse(CardOwner.authProved(fake.first, fake.second, cardKey, nonce))
        val other = good.first.copyOf().also { it[6] = (it[6].toInt() xor 1).toByte() }
        assertFalse("the signature for other bytes than the phone's", CardOwner.authProved(other, good.second, cardKey, nonce))
        assertFalse(CardOwner.authProved(good.first, good.second.copyOf(79), cardKey, nonce))
        assertFalse("not an AUTH", CardOwner.authProved(byteArrayOf(0xB0.toByte(), 0x10, 0, 0), good.second, cardKey, nonce))
        // B3-H7: the card's own genuine proof over bytes the page chose, replayed, proves nothing
        val chosen = auth(secret, cardKey, ByteArray(16) { 0x3C })
        assertFalse("a page's own nonce", CardOwner.authProved(chosen.first, chosen.second, cardKey, nonce))
        assertFalse("no nonce handed out in the tap", CardOwner.authProved(good.first, good.second, cardKey, null))
        assertFalse(CardOwner.authProved(good.first, good.second, cardKey, nonce.copyOf(15)))
    }

    @Test
    fun aFakeThatNeverProvedTheKeyPegsNothingAtItsClaimAndAProvedCardIs() {
        val seen = setUpSeen(cardKey)
        assertNull(CardOwner.pegsAtClaim(seen, emptyList(), proved = false))
        assertArrayEquals(setUpValue(), CardOwner.pegsAtClaim(seen, emptyList(), proved = true))
        // never over a peg kept for its key since, and nothing held is nothing pegged
        assertNull(CardOwner.pegsAtClaim(seen, listOf(CardOwner.Peg(cardKey).withRate(900)), proved = true))
        assertNull(CardOwner.pegsAtClaim(seen.copy().also { it.heldPegs = null }, emptyList(), proved = true))
        // after the claim, the card is no longer one being set up, and nothing stays held
        val after = CardOwner.seenAfterClaim(seen)
        assertFalse(after.unowned)
        assertNull(after.heldPegs)
        assertNull(CardOwner.pegsAtClaim(after, emptyList(), proved = true))
    }

    @Test
    fun aClaimPegsOnlyNumbersTheKeeperCouldHaveSet() {
        for ((value, want, why) in listOf(
            Triple(setUpValue(0, 20_000, 5_000, 1_000), true, "the keeper's own numbers"),
            Triple(setUpValue(CardOwner.MOST_FIGURE, 1, 0, CardOwner.RATE_LOWEST), true, "the largest figure and the lowest rate"),
            Triple(setUpValue(0, 0, 0, CardOwner.RATE_HIGHEST), true, "every figure off, the highest rate"),
            Triple(setUpValue(0, 20_000, 5_000, 0), true, "no rate"),
            Triple(setUpValue(0, CardOwner.MOST_FIGURE + 1, 5_000, 1_000), false, "a figure past the largest the keypad sets"),
            Triple(setUpValue(0x7FFF_FFFFL, 20_000, 5_000, 1_000), false, "no limit in all but name"),
            Triple(setUpValue(0, 20_000, 0xFFFF_FFFFL, 1_000), false, "0xFFFFFFFF without a PIN"),
            Triple(setUpValue(0, 20_000, 5_000, CardOwner.RATE_LOWEST - 1), false, "a rate under the lowest"),
            Triple(setUpValue(0, 20_000, 5_000, CardOwner.RATE_HIGHEST + 1), false, "a rate over the highest"),
            Triple(setUpValue(0, 20_000, 5_000, 1), false, "a rate of 1"),
        )) {
            assertEquals(why, want, CardOwner.pegsAtClaim(setUpSeen(cardKey, value), emptyList(), proved = true) != null)
        }
        // figures alone (12 bytes, no rate): bounded the same
        assertNull(CardOwner.pegsAtClaim(setUpSeen(cardKey, u32(0) + u32(CardOwner.MOST_FIGURE + 1) + u32(0)), emptyList(), true))
        assertNotNull(CardOwner.pegsAtClaim(setUpSeen(cardKey, u32(0) + u32(CardOwner.MOST_FIGURE) + u32(0)), emptyList(), true))
    }

    @Test
    fun aRateSaidOutOfBoundsIsNotAdopted() {
        val key = byteArrayOf(0x02) + ByteArray(32) { 0x5C }
        val s = CardOwner.Seen(key = key, owned = true, granted = true, proved = true)
        for ((rate, want) in listOf(
            1_000L to true, CardOwner.RATE_LOWEST to true, CardOwner.RATE_HIGHEST to true,
            CardOwner.RATE_LOWEST - 1 to false, CardOwner.RATE_HIGHEST + 1 to false, 1L to false, 0xFFFF_FFFFL to false,
        )) {
            s.said = rate
            assertEquals("rate $rate", want, CardOwner.seedsAgreed(key, s, emptyList()))
        }
    }

    @Test
    fun aFigureAboveTheLargestTheKeeperCanSetIsNotAdopted() {
        val s = CardOwner.Seen(key = cardKey, owned = true, granted = true, proved = true)
        s.limits = mapOf(CardOwner.Figure.DAY to CardOwner.MOST_FIGURE, CardOwner.Figure.TAP to CardOwner.MOST_FIGURE + 1, CardOwner.Figure.NO_PIN to 0x7FFF_FFFEL)
        assertEquals(mapOf(CardOwner.Figure.DAY to CardOwner.MOST_FIGURE), CardOwner.figuresAdopted(cardKey, s, emptyList(), lifted = false))
    }

    @Test
    fun noOwnerAndAnOwnerAreNeverBothHeld() {
        val unowned = ByteArray(59)
        val owned = ByteArray(59).also { it[16] = 1 }
        var seen = CardOwner.seenAfterInfo(CardOwner.Seen(), unowned)
        assertTrue(seen.unowned); assertFalse(seen.owned)
        seen = CardOwner.seenAfterInfo(seen, owned)
        assertTrue(seen.owned); assertFalse("a card that says it has an owner is no longer one being set up", seen.unowned)
        seen = CardOwner.seenAfterInfo(seen, byteArrayOf(1, 2, 3))
        assertTrue("an answer of no known length changes nothing", seen.owned)
    }

    /** A claim (SET_OWNER P1 = 0) as the page sends it: the owner key (65 bytes), an anchor (80 bytes) where given, the check (16). */
    private fun claim(owner: ByteArray, anchor: Boolean = false, p1: Int = 0): ByteArray {
        val data = owner + (if (anchor) ByteArray(80) { 0x0A } else ByteArray(0)) + ByteArray(16) { 0xC0.toByte() }
        return byteArrayOf(0xB0.toByte(), 0x43, p1.toByte(), 0x00, data.size.toByte()) + data
    }

    @Test
    fun aClaimIsThisPhonesOnlyForItsOwnOwnerKey() {
        val ours = CardOwner.publicKey(NUT13.seed(TestSupport.ABANDON_ABOUT), cardKey)
        val other = CardOwner.publicKey(NUT13.seed("legal winner thank year wave sausage worth useful legal winner thank yellow"), cardKey)
        assertArrayEquals(ours, CardOwner.claimOwner(claim(ours)))
        assertTrue(CardOwner.claimIsOurs(claim(ours), ours))
        assertTrue("with the clock's anchor", CardOwner.claimIsOurs(claim(ours, anchor = true), ours))
        assertTrue("the key alone, 65 bytes", CardOwner.claimIsOurs(byteArrayOf(0xB0.toByte(), 0x43, 0, 0, 65) + ours, ours))
        assertFalse("another phone's owner key", CardOwner.claimIsOurs(claim(other), ours))
        assertFalse("a key the page made up", CardOwner.claimIsOurs(claim(byteArrayOf(0x04) + ByteArray(64) { 0x55 }), ours))
        assertFalse("no owner key derived for that card on this phone", CardOwner.claimIsOurs(claim(ours), null))
        assertFalse("SET_OWNER P1 = 1 is the c's seal, not the claim", CardOwner.claimIsOurs(claim(ours, p1 = 1), ours))
        assertFalse("cut short", CardOwner.claimIsOurs(claim(ours).copyOf(60), ours))
        assertFalse("the claim with no data", CardOwner.claimIsOurs(byteArrayOf(0xB0.toByte(), 0x43, 0, 0), ours))
        assertArrayEquals(ours, CardOwner.ownerKeyAnswered("{\"pub\":\"${Bytes.hex(ours)}\"}"))
        assertNull(CardOwner.ownerKeyAnswered(null))
        assertNull(CardOwner.ownerKeyAnswered("{\"pub\":\"04\"}"))
        assertNull("a compressed key is no owner key", CardOwner.ownerKeyAnswered("{\"pub\":\"${Bytes.hex(cardKey)}\"}"))
        assertNull(CardOwner.ownerKeyAnswered("not json"))
    }

    @Test
    fun onlyAWholeResetLetsTheCardBeForgotten() {
        assertTrue(CardOwner.signsWholeReset(CardOwner.SignRequest(cardKey, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
        assertFalse("a 1-byte give-up", CardOwner.signsWholeReset(CardOwner.SignRequest(cardKey, CardOwner.Label.RESET, ByteArray(16), byteArrayOf(1))))
        assertFalse(CardOwner.signsWholeReset(CardOwner.SignRequest(cardKey, CardOwner.Label.SET_LIMIT, ByteArray(16), ByteArray(0))))
    }

    // MARK: The gate

    private val kept = CardKept.Memory()
    private val gate = CardOwnerGate(kept) { 1_000_000L }
    private val pub = byteArrayOf(0x04) + ByteArray(64) { 0x55 }

    private fun CardOwnerGate.sawKey(k: ByteArray = cardKey) = saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), k + ok)
    private fun CardOwnerGate.sawUnowned() = saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), ByteArray(51).also { it[0] = 1; it[1] = 23 } + ok)
    private fun CardOwnerGate.sawSetLimitPin(value: ByteArray = setUpValue()) =
        saw(byteArrayOf(0xB0.toByte(), 0x33, 0, 0, value.size.toByte()) + value, ok)
    private fun CardOwnerGate.sawClaim(owner: ByteArray = pub) = saw(byteArrayOf(0xB0.toByte(), 0x43, 0, 0, 0x41) + owner, ok)

    /** A set-up tap: key, "no owner", a nonce handed out and an AUTH over it, the numbers, the claim. */
    private fun setUpTap(g: CardOwnerGate = gate, signer: ByteArray = secret, ownerKey: ByteArray = pub, value: ByteArray = setUpValue()) {
        g.sessionBegan()
        g.sawKey()
        g.sawUnowned()
        val n = g.authNonce { it.fill(0xA5.toByte()) }!!
        val a = auth(signer, cardKey, n)
        g.saw(a.first, a.second + ok)
        g.sawSetLimitPin(value)
        assertTrue("held, not pegged, at the SET_LIMIT_PIN", g.keptPegs().isEmpty())
        g.sawClaim(ownerKey)
        g.sessionEnded()
    }

    @Test
    fun aProvedCardClaimedForThisPhonesKeyIsNotedAndPegged() {
        gate.noteOwnerKey(cardKey, pub)
        setUpTap()
        assertTrue(gate.setUpBefore(cardKey))
        // with the set-up's budget (7) and switch (1), as iOS keeps them at the claim (27a2b536, FOXY-HIGH-16)
        assertEquals(listOf(CardOwner.Peg(cardKey, 0, 20_000, 5_000, 1_000, null, null, null, 7, 1)), gate.keptPegs())
    }

    /**
     * The budget and switch this phone wrote at a card's set-up (SET_LIMIT_PIN) are the peg's from its claim (iOS 27a2b536,
     * FOXY-HIGH-16): a later read, however well proved, does not set them, so a GET_CARD rewritten between the card and the
     * phone cannot have a limit with another rollover budget or switch signed with nobody asked. Android kept none at the
     * claim, and took them from the first proved read after it.
     */
    @Test
    fun theSetUpsBudgetAndSwitchAreKeptAtTheClaimAndNoLaterReadSetsThem() {
        gate.noteOwnerKey(cardKey, pub)
        setUpTap()
        assertEquals(7, gate.keptPegs().single().budget)
        assertEquals(1, gate.keptPegs().single().window)
        // a later tap: the key proved, a record that says a budget of 30 and the switch off, then "an owner"
        gate.sessionBegan()
        gate.sawKey()
        val a = auth(secret, cardKey, gate.authNonce { it.fill(0x42) }!!)
        gate.saw(a.first, a.second + ok)
        val mint = "https://m.test".toByteArray()
        val record = ByteArray(106 + mint.size).also { it[2] = 0; it[77] = 30; it[87] = 0; it[105] = mint.size.toByte(); mint.copyInto(it, 106) }
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), record + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), ByteArray(51).also { it[0] = 1; it[1] = 23; it[16] = 1 } + ok)
        val peg = gate.keptPegs().single()
        assertEquals("the record is kept where none was", 0, peg.unit)
        assertEquals("the set-up's budget stands", 7, peg.budget)
        assertEquals("and its switch", 1, peg.window)
        fun limit(budget: Int, window: Int) = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 },
            u32(0) + u32(20_000) + u32(5_000) + byteArrayOf(budget.toByte()) + u32(1_000) + byteArrayOf(window.toByte()))
        assertFalse("the read's budget and switch, with nobody asked", CardOwner.settingsKept(limit(30, 0), gate.seen, gate.keptPegs()))
        assertTrue("the set-up's", CardOwner.settingsKept(limit(7, 1), gate.seen, gate.keptPegs()))
        gate.sessionEnded()
    }

    /**
     * Outside red team 2: the owner keys noted for a card were never let go, so after the seed changed (or another page came)
     * a claim with the old seed's key still counted as this phone's. They go with the page and with the seed.
     */
    @Test
    fun anOwnerKeyNotedBeforeTheSeedChangedOrThePageWentIsNotThisPhonesAnyMore() {
        gate.noteOwnerKey(cardKey, pub)
        gate.seedChanged()
        setUpTap()
        assertFalse("the old seed's key: not noted as set up here", gate.setUpBefore(cardKey))
        assertTrue(gate.keptPegs().isEmpty())
        val g = CardOwnerGate(CardKept.Memory()) { 0L }
        g.noteOwnerKey(cardKey, pub)
        g.pageGone()
        setUpTap(g)
        assertFalse("the last page's key: the same", g.setUpBefore(cardKey))
    }

    @Test
    fun aCardThatSignedWithAnotherKeyIsNotedButPegsNothing() {
        gate.noteOwnerKey(cardKey, pub)
        setUpTap(signer = ByteArray(31) { 0x22 } + byteArrayOf(0x02))
        assertTrue("the claim gave this phone's key: noted", gate.setUpBefore(cardKey))
        assertTrue("never proved: nothing pegged", gate.keptPegs().isEmpty())
    }

    @Test
    fun aClaimForAnotherOwnerKeyIsNotNotedOrPegged() {
        gate.noteOwnerKey(cardKey, byteArrayOf(0x04) + ByteArray(64) { 0x66 })
        setUpTap()
        assertFalse("a card claimed for another key is not noted as set up here", gate.setUpBefore(cardKey))
        assertTrue("and nothing is pegged for it", gate.keptPegs().isEmpty())
        // a claim with no owner key derived for the card at all: the same
        val none = CardOwnerGate(CardKept.Memory()) { 0L }
        setUpTap(none)
        assertFalse(none.setUpBefore(cardKey))
        assertTrue(none.keptPegs().isEmpty())
    }

    @Test
    fun theClaimLeavesTheCardOwnedWhoeverItsKey() {
        gate.sessionBegan()
        gate.sawKey()
        gate.sawUnowned()
        gate.sawSetLimitPin()
        assertTrue(gate.seen.unowned)
        assertArrayEquals(setUpValue(), gate.seen.heldPegs)
        gate.sawClaim()
        assertFalse("the card has an owner now, whoever it is", gate.seen.unowned)
        assertNull(gate.seen.heldPegs)
    }

    @Test
    fun theNonceIsForAnOpenSessionWithACardsKeyAndIsUsedOnce() {
        assertNull("no session", gate.authNonce { it.fill(1) })
        gate.sessionBegan()
        assertNull("no key given in this tap", gate.authNonce { it.fill(1) })
        gate.sawKey()
        val n = gate.authNonce { it.fill(0xA5.toByte()) }!!
        assertArrayEquals(n, gate.seen.authNonce)
        // an AUTH over the page's own bytes proves nothing, and uses the nonce up
        val chosen = auth(secret, cardKey, ByteArray(16) { 0x3C })
        gate.saw(chosen.first, chosen.second + ok)
        assertFalse(gate.seen.proved)
        assertNull(gate.seen.authNonce)
        // and the genuine AUTH over the nonce once handed out, replayed after it was used, proves nothing either
        val good = auth(secret, cardKey, n)
        gate.saw(good.first, good.second + ok)
        assertFalse("a nonce is used once", gate.seen.proved)
        // a fresh nonce: proved
        val m = gate.authNonce { it.fill(0x77) }!!
        val fresh = auth(secret, cardKey, m)
        gate.saw(fresh.first, fresh.second + ok)
        assertTrue(gate.seen.proved)
        // gone with the tap
        gate.again()
        assertFalse(gate.seen.proved)
        assertNull(gate.seen.authNonce)
        gate.sessionEnded()
        assertNull(gate.authNonce { it.fill(1) })
    }

    @Test
    fun aProofFromAnEarlierTapPegsNothing() {
        gate.noteOwnerKey(cardKey, pub)
        gate.sessionBegan()
        gate.sawKey()
        val n = gate.authNonce { it.fill(0x42) }!!
        val a = auth(secret, cardKey, n)
        gate.saw(a.first, a.second + ok)
        assertTrue(gate.seen.proved)
        gate.sessionEnded()
        // the set-up in the next tap, with no AUTH of its own
        gate.sessionBegan()
        gate.sawKey()
        gate.sawUnowned()
        gate.sawSetLimitPin()
        gate.sawClaim()
        gate.sessionEnded()
        assertTrue(gate.setUpBefore(cardKey))
        assertTrue("no proof stands for a later tap", gate.keptPegs().isEmpty())
    }

    @Test
    fun theOwnerKeysNotedAreTheNewestSixteen() {
        val cards = (0 until 17).map { byteArrayOf(0x02) + ByteArray(32) { _ -> it.toByte() } }
        for (c in cards) gate.noteOwnerKey(c, pub)
        for ((i, c) in cards.withIndex()) {
            val g = gate
            g.sessionBegan()
            g.sawKey(c)
            g.sawUnowned()
            g.sawClaim()
            g.sessionEnded()
            assertEquals("card $i", i > 0, g.setUpBefore(c))
        }
    }

    @Test
    fun aGiveUpResetLeavesTheCardSetUp() {
        gate.noteOwnerKey(cardKey, pub)
        setUpTap()
        for ((value, gone) in listOf(byteArrayOf(1) to false, ByteArray(0) to true)) {
            gate.approved(CardOwner.approval(mapOf("label" to "reset", "value" to Bytes.hex(value)), 1_000_000L)!!)
            gate.sessionBegan()
            gate.sawKey()
            assertTrue(gate.allows(CardOwner.SignRequest(cardKey, CardOwner.Label.RESET, ByteArray(16), value)))
            gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x00, 0x00), ok)
            gate.sessionEnded()
            assertEquals("reset ${Bytes.hex(value)}", !gone, gate.setUpBefore(cardKey))
            assertEquals(!gone, gate.keptPegs().isNotEmpty())
        }
    }

    // MARK: The kept lists

    @Test
    fun aCardListThePhoneWillNotGiveIsWrittenOverByNothing() {
        val a = cardKeyOf(5)
        val b = byteArrayOf(0x02) + ByteArray(32) { 0x22 }
        gate.noteOwnerKey(a, pub)
        gate.noteOwnerKey(b, pub)
        gate.sessionBegan(); gate.sawKey(a); gate.sawUnowned(); gate.sawClaim(); gate.sessionEnded()
        // a's rate agreed at its first owner's read, in a tap it proved its key in (FOXY-HIGH-16)
        gate.sessionBegan(); gate.sawKey(a); gate.proveKey()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0, 0, 0), byteArrayOf(0x62, 0x00))
        val info = ByteArray(51).also { it[0] = 1; it[1] = 23; it[16] = 1 }
        u32(1_000).copyInto(info, 44)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), info + ok)
        gate.sessionEnded()
        assertEquals(1_000L, gate.rateAgreed(a))
        val pegs = kept.files[CardKept.PEGS]
        val setUp = kept.files[CardKept.SETUP]
        kept.unreadable += setOf(CardKept.PEGS, CardKept.SETUP, CardKept.LIFTS, CardKept.MOVES)
        // b's set-up, its first owner's read, a lift and a move: nothing is written over a's
        gate.sessionBegan(); gate.sawKey(b); gate.sawUnowned(); gate.sawClaim()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0, 0, 0), byteArrayOf(0x62, 0x00))
        val infoB = info.copyOf().also { u32(2_000).copyInto(it, 44); u32(5_000).copyInto(it, 12) }
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), infoB + ok)
        gate.sessionEnded()
        assertFalse("a move that cannot be kept keeps nothing of its yes", gate.approved(
            CardOwner.approval(mapOf("label" to "set-card", "mint" to "https://m.example", "keep" to true, "card" to Bytes.hex(b)), 1_000_000L)!!,
        ))
        assertEquals(pegs, kept.files[CardKept.PEGS])
        assertEquals(setUp, kept.files[CardKept.SETUP])
        assertFalse(kept.files.containsKey(CardKept.MOVES))
        // a reset of a signed while the lists will not read: nothing is dropped, and nothing is lost
        gate.approved(CardOwner.approval(mapOf("label" to "reset", "value" to ""), 1_000_000L)!!)
        gate.sessionBegan(); gate.sawKey(a)
        assertTrue(gate.allows(CardOwner.SignRequest(a, CardOwner.Label.RESET, ByteArray(16), ByteArray(0))))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x51, 0x00, 0x00), ok)
        gate.sessionEnded()
        assertEquals(pegs, kept.files[CardKept.PEGS])
        kept.unreadable.clear()
        assertEquals(1_000L, gate.rateAgreed(a))
        assertTrue(gate.setUpBefore(a))
        assertFalse(gate.setUpBefore(b))
    }

    @Test
    fun aListThisBuildCannotReadIsKeptAsideAndStartsAfresh() {
        val a = byteArrayOf(0x02) + ByteArray(32) { 0x11 }
        kept.files[CardKept.SETUP] = "not a list"
        assertFalse(gate.setUpBefore(a))
        assertFalse("the unreadable file is no longer under its own name", kept.files.containsKey(CardKept.SETUP))
        assertEquals("it is kept, whole, beside it", "not a list", kept.files[CardKept.SETUP + CardKept.BROKEN])
        // and a write to the list works again
        gate.noteOwnerKey(a, pub)
        gate.sessionBegan(); gate.sawKey(a); gate.sawUnowned(); gate.sawClaim(); gate.sessionEnded()
        assertTrue(gate.setUpBefore(a))
        // a second unreadable file does not write over the first one kept aside, and is kept too (review 2026-11-24, L2)
        kept.files[CardKept.SETUP] = "[1,2]"
        assertFalse(gate.setUpBefore(a))
        assertEquals("not a list", kept.files[CardKept.SETUP + CardKept.BROKEN])
        assertEquals("the second copy is kept beside the first", "[1,2]", kept.files[CardKept.SETUP + CardKept.BROKEN + "2"])
        assertFalse(kept.files.containsKey(CardKept.SETUP))
        // bounded: past the last place, the newest copy takes the last place, and the first ones stay
        for (n in 3..CardKept.MOST_BROKEN + 2) {
            kept.files[CardKept.SETUP] = "[$n]"
            assertFalse(gate.setUpBefore(a))
            assertFalse("copy $n is never left under the list's own name", kept.files.containsKey(CardKept.SETUP))
        }
        assertEquals("not a list", kept.files[CardKept.SETUP + CardKept.BROKEN])
        assertEquals("[${CardKept.MOST_BROKEN + 2}]", kept.files[CardKept.SETUP + CardKept.BROKEN + CardKept.MOST_BROKEN])
        assertFalse(kept.files.containsKey(CardKept.SETUP + CardKept.BROKEN + (CardKept.MOST_BROKEN + 1)))
        // a list with an item of another shape (a peg whose card is no key) is set aside too, not saved over
        kept.files[CardKept.PEGS] = "[{\"card\":\"${Bytes.hex(a)}\",\"rate\":1000},{\"card\":5}]"
        assertTrue(gate.keptPegs().isEmpty())
        assertTrue(kept.files[CardKept.PEGS + CardKept.BROKEN]!!.contains("\"rate\":1000"))
        // one that cannot be set aside (the phone will not write) stays where it is, and is not known: writes refuse
        kept.files[CardKept.LIFTS] = "still not a list"
        kept.unwritable += CardKept.LIFTS + CardKept.BROKEN
        assertTrue(gate.keptLifts().isEmpty())
        assertEquals("left as it was", "still not a list", kept.files[CardKept.LIFTS])
        // a text in the set-up list that is no card key is left out, as iOS's compactMap does, and the list is read
        kept.files[CardKept.SETUP] = "[\"zz\",\"${Bytes.hex(a)}\"]"
        assertTrue(gate.setUpBefore(a))
    }

    @Test
    fun theFilesSayWhenTheyCannotBeRead() {
        val dir = TestSupport.tempDir("card-kept-load")
        val files = CardKept.Files(dir)
        assertTrue(files.load(CardKept.PEGS) is CardKept.Loaded.Absent)
        assertTrue(files.write(CardKept.PEGS, "[]"))
        assertEquals("[]", (files.load(CardKept.PEGS) as CardKept.Loaded.Found).text)
        // something there that is no file: not known, never none
        java.io.File(dir, CardKept.SETUP + ".json").mkdirs()
        assertTrue(files.load(CardKept.SETUP) is CardKept.Loaded.Failed)
        assertNull(files.read(CardKept.SETUP))
        // the list's file kept aside is a card file too, and nothing else is
        assertTrue(files.write(CardKept.PEGS + CardKept.BROKEN, "x"))
        assertTrue(java.io.File(dir, CardKept.PEGS + CardKept.BROKEN + ".json").isFile)
        assertTrue(files.write(CardKept.PEGS + CardKept.BROKEN + "2", "y"))
        assertTrue(java.io.File(dir, CardKept.PEGS + CardKept.BROKEN + "2.json").isFile)
        assertTrue(runCatching { files.read("foxy.seed") }.isFailure)
        // through the gate: a set-up list it cannot read refuses to note a card, and writes nothing over it
        val g = CardOwnerGate(files) { 0L }
        val a = byteArrayOf(0x02) + ByteArray(32) { 0x11 }
        g.noteOwnerKey(a, pub)
        g.sessionBegan(); g.sawKey(a); g.sawUnowned(); g.sawClaim(); g.sessionEnded()
        assertFalse(g.setUpBefore(a))
        assertTrue(java.io.File(dir, CardKept.SETUP + ".json").isDirectory)
    }

    // MARK: Through the bridge: cardAuthNonce and cardOwnerKey

    /** A card that answers as the test says. */
    private class Card(val answer: (ByteArray) -> ByteArray?) : CardLink {
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            val a = answer(apdu)
            if (a == null) done(null, CardLinkError.LOST) else done(a, null)
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) {
            onGone?.let { onGone = null; it() }
        }
        override fun putAway() = end(null, null)
    }

    private val host = FakeHost()
    private val dir = TestSupport.tempDir("card-claim")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Found(NUT13.seed(TestSupport.ABANDON_ABOUT)) },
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
    private val bridgeKept = CardKept.Memory()
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, clock = { 0L }, cardKept = bridgeKept, cardOwnerExecutor = Executor { it.run() })
    private var ids = 0

    private fun ask(action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "c" + ids++
        bridge.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    private fun reply(id: String): Pair<String?, String?>? = host.evaluated.filter { it.contains("._scanResult(") }.associate { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        list[0]!! to (list[1] to list[2])
    }[id]

    /** What the card answers, by instruction: chosen, its key, "no owner", its AUTH over whatever bytes it is sent, and 9000. */
    private fun answers(signer: ByteArray = secret): (ByteArray) -> ByteArray? = { apdu ->
        when (apdu[1].toInt() and 0xff) {
            0xA4 -> byteArrayOf(0x02, 0x03) + ok
            0x10 -> cardKey + ok
            0x01 -> ByteArray(51).also { it[0] = 1; it[1] = 23 } + ok
            0x15 -> auth(signer, cardKey, apdu.copyOfRange(5, 21)).second + ok
            else -> ok
        }
    }

    private fun send(hex: String): Pair<String?, String?>? = reply(ask("cardSend", mapOf("apdu" to hex)))

    /** A set-up tap through the bridge, as the page sends it: `phoneNonce` false where the page makes its own sixteen bytes. */
    private fun bridgeSetUp(phoneNonce: Boolean, ownerKey: Boolean = true, signer: ByteArray = secret) {
        host.cardLinks = { Card(answers(signer)) }
        if (ownerKey) {
            val k = reply(ask("cardOwnerKey", mapOf("key" to Bytes.hex(cardKey))))!!
            assertNotNull(k.first)
        }
        assertEquals("ok" to null, reply(ask("cardBegin", mapOf("text" to "Hold the card"))))
        assertEquals("0203" + "9000", send("00a404000bf04341534855434152440100")!!.first)
        send("b010000000")
        send("b001030000")
        val n = if (phoneNonce) {
            val r = reply(ask("cardAuthNonce"))!!
            assertNull(r.second)
            assertTrue(Regex("^[0-9a-f]{32}$").matches(r.first!!))
            r.first!!
        } else {
            "3c".repeat(16)
        }
        assertEquals("9000", send("b0150000" + "10" + n + "50")!!.first!!.takeLast(4))
        val v = Bytes.hex(setUpValue())
        send("b0330000" + "12" + v)
        val ours = CardOwner.publicKey(NUT13.seed(TestSupport.ABANDON_ABOUT), cardKey)
        send("b0430000" + "41" + Bytes.hex(ours))
        reply(ask("cardEnd", mapOf("text" to "Done")))
    }

    private val bridgeGate get() = CardOwnerGate(bridgeKept) { 0L }

    @Test
    fun theBridgeHandsOutANonceAndPegsTheSetUpOfACardProvedOverIt() {
        bridgeSetUp(phoneNonce = true)
        assertTrue(bridgeGate.setUpBefore(cardKey))
        assertEquals(listOf(CardOwner.Peg(cardKey, 0, 20_000, 5_000, 1_000, null, null, null, 7, 1)), bridgeGate.keptPegs())
    }

    @Test
    fun anAuthOverThePagesOwnBytesProvesNothingToThePhone() {
        bridgeSetUp(phoneNonce = false)
        assertTrue("noted: the claim gave this phone's key", bridgeGate.setUpBefore(cardKey))
        assertTrue("nothing pegged at the claim", bridgeGate.keptPegs().isEmpty())
    }

    @Test
    fun aClaimBeforeThisPhoneDerivedTheCardsOwnerKeyIsNotNoted() {
        bridgeSetUp(phoneNonce = true, ownerKey = false)
        assertFalse(bridgeGate.setUpBefore(cardKey))
        assertTrue(bridgeGate.keptPegs().isEmpty())
    }

    @Test
    fun theNonceIsRefusedWithNoCardHeld() {
        assertEquals(null to CardLinkError.LOST.words, reply(ask("cardAuthNonce")))
        host.cardLinks = { Card(answers()) }
        reply(ask("cardBegin", mapOf("text" to "Hold the card")))
        assertEquals("no key given yet", null to CardLinkError.LOST.words, reply(ask("cardAuthNonce")))
        send("00a404000bf04341534855434152440100")
        send("b010000000")
        val one = reply(ask("cardAuthNonce"))!!.first
        val two = reply(ask("cardAuthNonce"))!!.first
        assertNotNull(one)
        assertFalse("fresh each time", one == two)
        reply(ask("cardEnd", mapOf("text" to "Done")))
        assertEquals("the session ended", null to CardLinkError.LOST.words, reply(ask("cardAuthNonce")))
        assertTrue("cardAuthNonce" in CardBridge.ACTIONS && "cardAuthNonce" in FoxyBridge.P3_ACTIONS)
    }
}
