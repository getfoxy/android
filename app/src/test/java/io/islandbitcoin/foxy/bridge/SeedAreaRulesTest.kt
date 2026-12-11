package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.seed.SeedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two small rules of iOS build 3, ported: typed words read in NFKD form (9b291834) and the biometric reasons (2d4b0d57). */
class SeedAreaRulesTest {
    /** FSV-L2: fullwidth letters are read in NFKD form, as BIP-39 reads them: the words they are. */
    @Test
    fun typedWordsAreReadInNfkdFormFirst() {
        assertEquals(listOf("abandon", "zoo"), SeedEntry.parts("ａｂａｎｄｏｎ ＺＯＯ"))
        // a letter with a mark on it is not a to z, in NFKD form too (one character on iOS, a letter and a mark here)
        assertEquals("only a to z are letters of a seed word", listOf("ber", "caf"), SeedEntry.parts("über café"))
        // and a phrase written in fullwidth letters on the clipboard is a phrase
        val fullwidth = TestSupport.SAVED.map { c -> if (c in 'a'..'z') (c.code - 'a'.code + 0xFF41).toChar() else c }.joinToString("")
        assertTrue(ClipboardFilter.holdsSeedPhrase(fullwidth, TestSupport.wordlist))
    }

    /** POS-M7: each step the page puts its lock in front of says which; anything else is "Unlock Foxy". */
    @Test
    fun theTillsStepsSayWhich() {
        assertEquals("To close the till", PlatformRules.biometricReason("To close the till"))
        assertEquals("To see your Ecash IDs", PlatformRules.biometricReason("To see your Ecash IDs"))
        assertEquals("Unlock Foxy", PlatformRules.biometricReason("To close the till and send 1 BTC"))
        assertEquals("Unlock Foxy", PlatformRules.biometricReason("To close the till."))
        assertEquals("Unlock Foxy", PlatformRules.biometricReason("Approve sending 1 BTC"))
        // iOS Build 34: SEND ALL asks before it sends
        assertEquals("Send everything", PlatformRules.biometricReason("Send everything"))
        assertEquals(14, PlatformRules.BIOMETRIC_REASONS.size)
    }
}
