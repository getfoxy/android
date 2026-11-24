package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * iOS 411bafb0 (STR-H2): a replace written outside the screen lock whose copy behind the lock will not go leaves the old
 * words in force (read believes the copy behind the lock). The new words, written outside, had already noted their tag as
 * the seed's (StoreSeedTag), and the next launch found the store "different" and stopped the wallet. The words in force
 * are now put back, which notes their tag again.
 */
class SeedVaultPutBackTest {
    private val dir = TestSupport.tempDir("putback")
    private val deviceKeys = FakeKeys()
    private var passcode = true
    private val vault = SeedVault(dir, FakeKeys(), deviceKeys = deviceKeys, gate = SeedVaultProtectionTest.FakeGate(), passcodeSet = { passcode })
    private val written = ArrayList<String>()
    private val tags = ArrayList<String>()
    private val words = TestSupport.SAVED
    private val other = TestSupport.TYPED_OTHER

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun tagOf(w: String): String {
        val seed = NUT13.seed(w)
        try {
            return SeedTag.of(seed)!!
        } finally {
            seed.wipe()
        }
    }

    /**
     * The seed behind the screen lock; then no screen lock, so a replace is written outside it, and the copy behind will
     * not go: the folder is made read-only once the new words are written, which also refuses putting the old ones back,
     * so the tag of the words in force is noted alone.
     */
    private fun replaceStuckBehindTheLock(keep: Boolean = false): String? {
        assertNull(vault.write(words))
        assertNull(vault.setProtection(SeedVault.DEVICE))
        passcode = false
        vault.seedItemWritten = { written.add(it) }
        vault.seedTagInForce = { tags.add(it) }
        vault.afterWriteBeforeDelete = { dir.setWritable(false) }
        // the visit's seed kept, so the write's rules read nothing
        if (keep) vault.keep(NUT13.seed(words), vault.epochNow)
        return try {
            vault.write(other, replace = true) { true }
        } finally {
            dir.setWritable(true)
            vault.afterWriteBeforeDelete = null
        }
    }

    @Test
    fun aRefusedReplaceNotesTheWordsInForceLast() {
        assertNotNull(replaceStuckBehindTheLock())
        assertEquals("the words in force are still the seed", SeedVault.Answer.Found(words), vault.read())
        assertEquals("the last words noted are the ones in force, never the refused ones", words, written.last())
    }

    @Test
    fun withOnlyTheKeptSeedItsTagIsNoted() {
        assertNotNull(replaceStuckBehindTheLock(keep = true))
        assertEquals(listOf(tagOf(words)), tags)
        assertEquals(SeedVault.Answer.Found(words), vault.read())
    }
}
