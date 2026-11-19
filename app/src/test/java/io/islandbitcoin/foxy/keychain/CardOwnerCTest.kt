package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The card's c from the owner's words (Cashu Card 2.3, SET_OWNER P1 = 1), held to the card program's own vector
 * (fixtures/cashucard-owner-c.json, BIP-39's test words), as FoxyTests/NUT13Tests.swift
 * testTheOwnersCIsTheCardProgramsVector holds the Swift: s from the seed and the card's key, the envelope sealed to its
 * PIN key, the check, c at n = 1, and the n a c is found at; and the three shapes the page may ask, nothing else.
 */
class CardOwnerCTest {
    @Suppress("UNCHECKED_CAST")
    private val v = TestSupport.fixture("cashucard-owner-c.json") as Map<String, Any?>
    private fun hex(k: String): ByteArray = Bytes.fromHex(v[k] as String)!!
    private val seed = NUT13.seed(v["words"] as String)
    private val card = hex("cardKey")
    private val pinKey = hex("pinKey")

    @Test
    fun theOwnersCIsTheCardProgramsVector() {
        assertEquals(v["seed"], seed.hex())
        val s = CardOwnerC.ownerS(seed, card)
        assertArrayEquals(hex("s"), s)
        assertTrue("the card key signed its PIN key", CardOwnerC.pinKeySigned(card, pinKey, hex("pinKeySig")))
        val badSig = hex("pinKeySig").also { it[5] = (it[5].toInt() xor 1).toByte() }
        assertFalse(CardOwnerC.pinKeySigned(card, pinKey, badSig))
        assertFalse("signed by another key", CardOwnerC.pinKeySigned(pinKey, pinKey, hex("pinKeySig")))
        assertArrayEquals(hex("envelope"), CardOwnerC.envelope(s, pinKey, hex("e")))
        assertArrayEquals(hex("check"), CardOwnerC.cCheck(s))
        assertArrayEquals(hex("c"), CardOwnerC.ownerC(s, 1))
        assertEquals(1L, CardOwnerC.cNumber(s, hex("c")))
        assertEquals(9L, CardOwnerC.cNumber(s, CardOwnerC.ownerC(s, 9)))
        assertEquals(256L, CardOwnerC.cNumber(s, CardOwnerC.ownerC(s, 256)))
        assertNull("past the most tried", CardOwnerC.cNumber(s, CardOwnerC.ownerC(s, 257)))
        assertNull("a c no n gives", CardOwnerC.cNumber(s, ByteArray(32) { 0x11 }))
        // a fresh envelope each time, 113 bytes
        val one = CardOwnerC.envelope(s, pinKey)
        val two = CardOwnerC.envelope(s, pinKey)
        assertEquals(113, one.size)
        assertFalse(one.contentEquals(two))
        // the stage the card program shows: SET_OWNER P1 = 1 with the envelope
        assertEquals(v["stage"], "b0430100" + "71" + Bytes.hex(hex("envelope")))
    }

    @Test
    fun theLabelAndTheKeyAreTheCardProgramsAndNoOther() {
        assertArrayEquals("CashuCard/c".toByteArray(), CardOwnerC.C_LABEL)
        assertEquals(v["label"], String(CardOwnerC.C_LABEL))
        val other = NUT13.seed("legal winner thank year wave sausage worth useful legal winner thank yellow")
        assertFalse("another seed, another s", CardOwnerC.ownerS(other, card).contentEquals(hex("s")))
        assertFalse("another card, another s", CardOwnerC.ownerS(seed, pinKey).contentEquals(hex("s")))
        // s is not the card's owner key, nor a lock key
        val d = CardOwner.scalar(seed, card)!!
        assertFalse(d.contentEquals(hex("s")))
    }

    @Test
    fun aPinKeyThatIsNoKeyOrAnSOfAnotherLengthSealsNothing() {
        val s = hex("s")
        for (bad in listOf(ByteArray(33), byteArrayOf(0x04) + ByteArray(32), pinKey.copyOf(32))) {
            try {
                CardOwnerC.envelope(s, bad)
                throw AssertionError("sealed to ${Bytes.hex(bad)}")
            } catch (e: NUT13.Failure) {
            }
        }
        try {
            CardOwnerC.envelope(s.copyOf(31), pinKey)
            throw AssertionError("an s of 31 bytes")
        } catch (e: NUT13.Failure) {
        }
    }

    @Test
    fun thePagesThreeShapesAndNothingElse() {
        val key = Bytes.hex(card)
        val sig = v["pinKeySig"] as String
        val seal = CardOwnerC.cRequest(mapOf("key" to key, "pinKey" to Bytes.hex(pinKey), "pinSig" to sig))
        assertTrue(seal is CardOwnerC.CRequest.Seal)
        assertTrue(seal!!.needsCard)
        val find = CardOwnerC.cRequest(mapOf("key" to key, "c" to v["c"]))
        assertTrue(find is CardOwnerC.CRequest.Find)
        assertTrue(find!!.needsCard)
        val derive = CardOwnerC.cRequest(mapOf("key" to key, "n" to 3.0))
        assertTrue(derive is CardOwnerC.CRequest.Derive)
        assertFalse("the c of an n needs no card", derive!!.needsCard)
        assertEquals(3L, (derive as CardOwnerC.CRequest.Derive).n)
        val badSig = sig.substring(0, 10) + (if (sig[10] == '0') "1" else "0") + sig.substring(11)
        for (bad in listOf(
            mapOf("key" to key, "pinKey" to Bytes.hex(pinKey), "pinSig" to badSig),
            mapOf("key" to key, "pinKey" to Bytes.hex(pinKey)),
            mapOf("key" to key, "pinKey" to Bytes.hex(pinKey), "pinSig" to sig, "c" to v["c"]),
            mapOf("key" to key, "c" to (v["c"] as String).take(62)),
            mapOf("key" to key, "c" to v["c"], "n" to 1.0),
            mapOf("key" to key, "n" to 0.0), mapOf("key" to key, "n" to 257.0), mapOf("key" to key, "n" to 1.5), mapOf("key" to key, "n" to true),
            mapOf("key" to key, "n" to "1"), mapOf("key" to "04" + key.drop(2), "n" to 1.0), mapOf("n" to 1.0), mapOf("key" to key),
            mapOf("key" to key, "c" to null),
        )) {
            assertNull("$bad", CardOwnerC.cRequest(bad))
        }
        assertNotNull(CardOwnerC.cRequest(mapOf("key" to key.uppercase(), "n" to 256.0)))
    }

    @Test
    fun theSeedActionAnswersTheThreeShapesAndNeverS() {
        val dir = TestSupport.tempDir("owner-c")
        val env = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Found(NUT13.seed(v["words"] as String)) },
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
        val key = Bytes.hex(card)
        val sealed = SeedActions.cardOwnerC(CardOwnerC.cRequest(mapOf("key" to key, "pinKey" to Bytes.hex(pinKey), "pinSig" to v["pinKeySig"]))!!, env)
        assertNull(sealed.error)
        assertTrue(sealed.text!!.contains("\"check\":\"${v["check"]}\""))
        assertFalse("s is never answered", sealed.text!!.contains(v["s"] as String))
        val found = SeedActions.cardOwnerC(CardOwnerC.cRequest(mapOf("key" to key, "c" to v["c"]))!!, env)
        assertEquals("{\"n\":1}", found.text)
        val none = SeedActions.cardOwnerC(CardOwnerC.cRequest(mapOf("key" to key, "c" to "11".repeat(32)))!!, env)
        assertEquals("{\"n\":0}", none.text)
        val derived = SeedActions.cardOwnerC(CardOwnerC.cRequest(mapOf("key" to key, "n" to 1.0))!!, env)
        assertEquals("{\"c\":\"${v["c"]}\"}", derived.text)
    }
}
