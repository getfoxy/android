package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.SeedActions
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The seed's side of the native store on Android: the note beside the vault
 * (StoreSeedNotes), the vault telling it of every seed file written or deleted,
 * and the seed actions telling the store of a seed read (refused in the same
 * step when it is not the file's), made, replaced or deleted
 * (Foxy/Keychain/StoreSeedTag.swift `install`, SeedActions.swift, SeedStore.swift).
 */
class StoreSeedHooksTest {
    private val dir = TestSupport.tempDir("seedhooks")
    /** A seed file's stat as the platform gives it: a new value at each write (a new file, a new inode); here, its bytes' hash. */
    private var statFails = false

    @After
    fun clean() { dir.deleteRecursively() }

    private fun tagOf(words: String): String {
        val s = NUT13.seed(words)
        try { return StoreSeedTag.tag(s)!! } finally { s.wipe() }
    }

    /** A vault, the note over its files, the tag over the note, and the vault's hooks, as FoxyServices.wakeStoreSeed wires them. */
    private fun wired(): Triple<SeedVault, StoreSeedTag, StoreSeedNotes> {
        val vault = SeedVault(dir, FakeKeys())
        val notes = StoreSeedNotes(vault.seedFiles, File(dir, StoreSeedNotes.NOTE_NAME)) { f ->
            if (statFails) null else "h" + f.readBytes().contentHashCode()
        }
        val tag = StoreSeedTag(notes)
        vault.seedItemWritten = { words -> tag.writtenWords(words) }
        vault.seedItemDeleted = { tag.deleted() }
        return Triple(vault, tag, notes)
    }

    @Test
    fun theNoteFollowsEverySeedFileWrittenOrDeletedAndHoldsNoWords() {
        val (vault, tag, notes) = wired()
        assertEquals(StoreSeedTag.Stamp.NoSeed, notes.stamp())
        assertNull(vault.write(TestSupport.SAVED))
        val note = notes.read()!!
        assertEquals(tagOf(TestSupport.SAVED), note.tag)
        assertEquals((notes.stamp() as StoreSeedTag.Stamp.At).value, note.stamp)
        tag.forget()                                            // a cold launch
        assertEquals("same", tag.against(tagOf(TestSupport.SAVED)))
        val text = File(dir, StoreSeedNotes.NOTE_NAME).readText()
        for (w in TestSupport.SAVED.split(" ")) assertFalse("the note holds no word", Regex("\\b$w\\b").containsMatchIn(text))
        assertTrue(vault.delete())
        tag.forget()
        assertEquals(StoreSeedTag.Note(null, "-"), notes.read())
        assertEquals("the file's seed is gone from the phone", "different", tag.against(tagOf(TestSupport.SAVED)))
    }

    @Test
    fun aSeedFileWrittenByAnythingElseIsSeenAsUnknown() {
        val (vault, tag, notes) = wired()
        assertNull(vault.write(TestSupport.SAVED))
        // an older build writes a seed: the file changes, the note does not
        vault.seedItemWritten = null
        assertTrue(vault.delete())
        assertNull(vault.write(TestSupport.MADE))
        tag.forget()
        assertEquals("unknown", tag.against(tagOf(TestSupport.SAVED)))
        statFails = true
        assertEquals(StoreSeedTag.Stamp.Unreadable, notes.stamp())
        assertEquals("a stamp that cannot be read decides nothing", "none", tag.against(tagOf(TestSupport.SAVED)))
    }

    private fun env(vault: SeedVault, seen: MutableList<String>, changed: MutableList<String?>, refuse: Boolean = false) = SeedEnvironment(
        savedSeed = { vault.seedForSecrets() },
        seedPresent = { vault.isThere() },
        write = { vault.write(it) },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
        delete = { vault.delete() },
        seedSeen = { s -> seen.add(StoreSeedTag.tag(s)!!) },
        seedRefused = { refuse },
        seedChanged = { s -> changed.add(s?.let { StoreSeedTag.tag(it) }) },
    )

    @Test
    fun aSeedReadIsToldAndRefusedInTheSameStepWhenItIsNotTheFiles() {
        val (vault, _, _) = wired()
        assertNull(vault.write(TestSupport.SAVED))
        val seen = ArrayList<String>()
        val changed = ArrayList<String?>()
        SeedActions.cashuIdRecoverySecret(env(vault, seen, changed))
        assertEquals(listOf(tagOf(TestSupport.SAVED)), seen)
        val refused = try {
            SeedActions.cashuIdRecoverySecret(env(vault, seen, changed, refuse = true)); null
        } catch (e: SeedActions.Refusal) { e.message }
        assertEquals(SeedActions.NOT_THE_STORES_SEED, refused)
        assertEquals("heard before it was refused", 2, seen.size)
        assertEquals(emptyList<String?>(), changed)
    }

    @Test
    fun aSeedMadeOrDeletedIsTold() {
        val (vault, _, _) = wired()
        val seen = ArrayList<String>()
        val changed = ArrayList<String?>()
        val e = env(vault, seen, changed)
        assertEquals(null, SeedActions.create(e).error)
        assertEquals(listOf<String?>(tagOf(TestSupport.MADE)), changed)
        // ERASE: the seed deleted (null), then the new one made
        assertEquals(null, SeedActions.wipe(e).error)
        assertEquals(listOf(tagOf(TestSupport.MADE), null, tagOf(TestSupport.MADE)), changed)
    }

    /** The app's environment over the tag side, as FoxyServices.environment wires it with the store asleep (no link). */
    private fun asleep(vault: SeedVault, tag: StoreSeedTag, counters: CounterStore, reads: IntArray) = SeedEnvironment(
        savedSeed = { reads[0]++; vault.seedForSecrets() }, seedPresent = { vault.isThere() }, write = { vault.write(it) },
        counters = counters, candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        delete = { vault.delete() },
        seedSeen = { s -> tag.seenSeed(s) },
        seedChanged = { s -> tag.changedSeed(s) },
        currentTag = { tag.current() },
    )

    /**
     * Review 2026-11-20 android-2, M1: with the store asleep the seed's tag side is still there (FoxyServices.seedTag),
     * as iOS installs it at every launch: the note follows the seed, and nothing reaches a store (no link).
     */
    @Test
    fun withTheStoreAsleepTheNoteIsKeptAndNothingReachesAStore() {
        val (vault, tag, notes) = wired()
        assertNull(tag.link)
        val reads = IntArray(1)
        val e = asleep(vault, tag, CounterStore(File(dir, "counters")), reads)
        assertEquals(null, SeedActions.create(e).error)
        assertEquals(tagOf(TestSupport.MADE), notes.read()!!.tag)
        tag.forget()                                            // a cold launch
        reads[0] = 0
        assertEquals("known from the note, no seed read", tagOf(TestSupport.MADE), tag.current())
        assertEquals(0, reads[0])
        assertNull(tag.link)
    }

    /**
     * M1: the counter actions that derive nothing (counterSnapshot, both peeks, counterAdvance, countersImport) read no
     * seed in a new process, as 968c019's did: the tag is the note's, which the seed files' stat vouches for. And ERASE
     * settles a write whose record did not follow before it deletes, so the same words restored take their numbers back.
     */
    @Test
    fun withTheStoreAsleepTheCounterActionsThatDeriveNothingReadNoSeedAndEraseSettles() {
        val (vault, tag, _) = wired()
        val folder = File(dir, "counters")
        val reads = IntArray(1)
        assertNull(vault.write(TestSupport.SAVED))
        val ks = TestSupport.ALIASES[0]
        // a first process: a reserve reads the seed (it derives), and the note is mended by the read
        assertNull(SeedActions.counterReserve(SeedActions.CounterRequest(ks, 0, 0, 5), asleep(vault, tag, CounterStore(folder), reads)).error)
        assertEquals(1, reads[0])
        // a new process, the seed not kept for this visit
        tag.forget()
        vault.pageWillLoad()
        reads[0] = 0
        val e = asleep(vault, tag, CounterStore(folder), reads)
        assertNull(SeedActions.counterSnapshot(e).error)
        assertNull(SeedActions.counterReserve(SeedActions.CounterRequest(ks, 0, 0, 0), e).error)
        assertNull(SeedActions.p2pkReserve(0, e).error)
        assertNull(SeedActions.counterAdvance(SeedActions.AdvanceRequest(ks, 40), e).error)
        assertNull(SeedActions.countersImport(mapOf(ks to 50L), e).error)
        assertEquals("no seed read where 968c019 read none", 0, reads[0])
        // the counter written and its record not following (cut off between them), then a new process and ERASE
        val c = CounterStore(folder)
        c.fileOp = { op -> if (op == "write ${CounterStore.SEED_FILE_NAME}") throw Error("killed") }
        try { c.raise(mapOf(ks to 5_000L)) } catch (_: Error) {}
        tag.forget()
        vault.pageWillLoad()
        reads[0] = 0
        assertNull(SeedActions.wipe(asleep(vault, tag, CounterStore(folder), reads)).error)
        assertEquals("ERASE reads no seed for its settle", 1, reads[0])     // seedCreate's own check that none is saved
        // the same words restored: their counter comes back, never 0
        tag.forget()
        val back = SeedCandidates()
        val again = SeedEnvironment(
            savedSeed = { vault.seedForSecrets() }, seedPresent = { vault.isThere() }, write = { vault.write(it) },
            writeReplacing = { w, keep, confirm -> vault.write(w, replace = true, keepCandidate = keep, confirmReplace = confirm) },
            counters = CounterStore(folder), candidates = back, wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
            delete = { vault.delete() }, seedSeen = { s -> tag.seenSeed(s) }, seedChanged = { s -> tag.changedSeed(s) },
            currentTag = { tag.current() },
        )
        assertNull(SeedActions.adopt(back.add(TestSupport.SAVED), again) { true }.error)
        val next = SeedActions.counterReserve(SeedActions.CounterRequest(ks, 0, 0, 1), again)
        assertNull(next.error)
        assertTrue(next.text!!, next.text!!.contains("\"start\":5000"))
    }
}
