package io.islandbitcoin.foxy.flashcard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which card software the phone chooses to talk to (flashcard/CardGate.kt, `chosen`), and that a card of 3.0 is
 * carried the same instructions as one of 2.3 and nothing more: FoxyTests/CardGateVersionTests.swift at getfoxy/iOS
 * 34c5ee64, ported test for test.
 */
class CardGateVersionTest {
    private fun bytes(hex: String): ByteArray = CardGate.bytes(hex)!!

    @Test
    fun a23AndA30CardAreChosenAndNothingElse() {
        // 2.3 and later minors of major 02; every minor of major 03 (the card program's D205)
        for (answer in listOf("02039000", "02049000", "02ff9000", "03009000", "03019000", "03ff9000")) {
            assertTrue("$answer is a card this phone speaks to", CardGate.chosen(bytes(answer)))
        }
        // the cards before 2.3, any other major, the opener (9000 with no version), refusals, and anything not four bytes
        for (answer in listOf("02009000", "02029000", "01179000", "04009000", "ff009000", "00009000", "9000", "0300", "03006a82",
            "030090", "0300900000", "6a82", "6d00")) {
            assertFalse("$answer is not", CardGate.chosen(bytes(answer)))
        }
        assertEquals(0x03, CardGate.MAJOR_THREE)
    }

    @Test
    fun theOpenerOfA30CardIsNeverChosen() {
        // a part of the package's name reaches the card's opener, which answers 9000 with no version: the gate carries
        // neither that SELECT nor anything after it
        assertNull("a part of the name is no choosing this phone sends", CardGate.read(bytes("00a4040005f043415348")))
        assertNull("nor the opener's own name", CardGate.read(bytes("00a404000bf04341534855434152444d00")))
        assertFalse(CardGate.chosen(bytes("9000")))
        assertFalse(CardGate.allows(bytes("b001040000"), selected = CardGate.chosen(bytes("9000"))))
    }

    @Test
    fun a30CardIsCarriedTheSameInstructionsAsA23Card() {
        val chosen30 = CardGate.chosen(bytes("03009000"))
        val chosen23 = CardGate.chosen(bytes("02039000"))
        assertTrue(chosen30 && chosen23)
        for (ins in 0..255) {
            val apdu = byteArrayOf(0xB0.toByte(), ins.toByte(), 0x00, 0x00)
            assertEquals("instruction %02x".format(ins), CardGate.allows(apdu, selected = chosen23), CardGate.allows(apdu, selected = chosen30))
            assertEquals("instruction %02x".format(ins), ins in CardGate.INSTRUCTIONS, CardGate.allows(apdu, selected = chosen30))
        }
        // 3.0 has no command the page sends that 2.3 lacks: REFRESH stays 53, LOAD_CHANGE 27, KEYSET_KEYS 38; the
        // settlement record (1B), locking (50), the tag's switch (52) and the certificate's seal (54) stay out
        for (ins in listOf(0x53, 0x27, 0x38)) assertTrue("%02x is carried".format(ins), ins in CardGate.INSTRUCTIONS)
        for (ins in listOf(0x1B, 0x50, 0x52, 0x54, 0x20, 0x12)) assertFalse("%02x stays out".format(ins), ins in CardGate.INSTRUCTIONS)
        // (and 3.3's printed-QR claim, 1F and 28 to 2C, carried to every card chosen: the page sends them to a 3.3 card alone)
        assertEquals(42, CardGate.INSTRUCTIONS.size)
    }
}
