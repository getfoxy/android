package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
    private val events = ArrayList<String>()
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
    private fun replaceStuckBehindTheLock(keep: Boolean = false, putBackWorks: Boolean = false): String? {
        assertNull(vault.write(words))
        assertNull(vault.setProtection(SeedVault.DEVICE))
        passcode = false
        vault.seedItemWritten = { written.add(it) }
        vault.seedTagInForce = { tags.add(it); events.add("tag") }
        vault.afterWriteBeforeDelete = { dir.setWritable(false) }
        // the copy behind the lock would not go, and what follows it may work (a delete refused once, not a folder gone bad)
        if (putBackWorks) vault.beforePutBack = { dir.setWritable(true) }
        // the visit's seed kept, so the write's rules read nothing
        if (keep) vault.keep(NUT13.seed(words), vault.epochNow)
        return try {
            vault.write(other, replace = true) { true }
        } finally {
            dir.setWritable(true)
            vault.afterWriteBeforeDelete = null
            vault.beforePutBack = null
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

    /**
     * Review 2026-11-24, M1 (Android only): with only the kept seed to hand, the refused words stayed in the copy outside
     * the screen lock. Once the copy behind the lock is invalidated (the screen lock taken off), read() falls through to the
     * copy outside it (AND-H6) and the refused words became the seed. The copy holding them is now deleted, and the seed in
     * force's tag noted after that delete.
     */
    @Test
    fun theRefusedWordsAreNeverLeftOutsideTheLockToBecomeTheSeed() {
        vault.seedItemDeleted = { events.add("deleted") }
        assertNotNull(replaceStuckBehindTheLock(keep = true, putBackWorks = true))
        vault.seedTagInForce = null
        assertEquals("the words in force while their copy opens", SeedVault.Answer.Found(words), vault.read())
        assertEquals("the tag noted after the delete", listOf(tagOf(words)), tags)
        // the first delete is the outside copy going as SECURE FOXY moves the words behind the lock; the second, the refused words
        assertEquals("the refused words deleted, then the tag noted", listOf("deleted", "deleted", "tag"), events)
        deviceKeys.invalidated = true
        val read = vault.read()
        assertNotEquals("the refused words never become the seed", SeedVault.Answer.Found(other), read)
    }

    @Test
    fun theWordsInForcePutBackWhereTheyCanBe() {
        assertNotNull(replaceStuckBehindTheLock(putBackWorks = true))
        deviceKeys.invalidated = true
        assertEquals("the copy outside holds the words in force", SeedVault.Answer.Found(words), vault.read())
    }
}
