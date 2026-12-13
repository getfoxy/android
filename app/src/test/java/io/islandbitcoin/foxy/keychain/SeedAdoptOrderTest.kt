package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.TestSupport.ALIASES
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * The seed's counters across a seed change cut off at every step (docs/SEED-ADOPT-ORDER.md, iOS's at 2dd2b216; a port
 * of FoxyTests/SeedAdoptOrderTests.swift, case for case, with its round 2 and round 3 cases, and of the reach and
 * settle cases of FoxyTests/SeedActionsTests.swift).
 *
 * Each case runs a seed change (adopt, wipe, create) and stops the "process" at one step: an [Error] thrown out of the
 * step hook, which no catch of an Exception on the way takes, so the folder and the stub keychain stay exactly as the
 * step left them (iOS copies the folder at the step instead; Swift's catch would take a thrown kill). A new process
 * over that folder and keychain then asks for what a payment asks first (a counter range, a lock key, the restore
 * window). The phone must hold either the old seed with all of its counters, its lock-key index and its reach, or the
 * new seed with counters that are not the old seed's.
 */
class SeedAdoptOrderTest {
    private val root = TestSupport.tempDir("seed-adopt-order")
    private val folder = File(root, "counters").apply { mkdirs() }
    private val flagsDir = File(root, "flags").apply { mkdirs() }
    private val saved = TestSupport.SAVED
    private val made = TestSupport.MADE
    private val typedOther = TestSupport.TYPED_OTHER
    private val a = ALIASES[0]

    /** The keychain's words: they outlive a process, as the keychain does. */
    private var keychain: String? = null
    /** The seed's tag as StoreSeedTag.current knows it without a prompt; null: not known. */
    private var tagKnown: String? = null
    /** A problem the keychain's write reports after it has written (SeedVault.write's read-back), null for none. */
    private var writeProblem: String? = null
    /** Reads of the saved seed (each a biometric or screen-lock prompt on a phone), and how many came before a delete. */
    private var seedReads = 0
    /** How many times the card viewing keys were let go (SeedEnvironment.forgetCardViews). */
    private var forgotCardViews = 0
    private var seedReadsAtDelete: Int? = null

    /** A process ending: an Error, so no catch of an Exception on the way swallows it. */
    private class Killed(val at: String) : Error("killed at $at")

    /** One run of the app over the folder: its own counter store and candidates, as a new process has. */
    private inner class Process(
        val killAt: String? = null,
        savedSeed: (() -> SeedVault.SecretsSeed)? = null,
        windowOpen: Boolean = false,
        writeReplacing: ((String, String?, () -> Boolean) -> String?)? = null,
    ) {
        val counters = CounterStore(folder).also { c -> c.step = { s -> if (s == killAt) throw Killed(s) } }
        val candidates = SeedCandidates()
        val env = SeedEnvironment(
            savedSeed = savedSeed ?: {
                seedReads++
                val words = keychain
                if (words == null) SeedVault.SecretsSeed.Absent
                else try { SeedVault.SecretsSeed.Found(NUT13.seed(words)) } catch (e: NUT13.Failure) { SeedVault.SecretsSeed.Failed }
            },
            seedPresent = { keychain != null },
            write = { words ->
                if (keychain != null && keychain != words) SeedVault.DIFFERENT_SEED
                else {
                    keychain = words
                    null
                }
            },
            writeReplacing = writeReplacing ?: { words, keep, confirm ->
                val current = keychain
                if (current != null && current != words && !confirm()) "The saved seed was not replaced."
                else {
                    keychain = words
                    candidates.forgetAll(keep)
                    writeProblem
                }
            },
            delete = {
                if (seedReadsAtDelete == null) seedReadsAtDelete = seedReads
                keychain = null
                true
            },
            counters = counters, candidates = candidates, wordlist = { TestSupport.wordlist }, generate = { made },
            migrationWindowOpen = { windowOpen }, closeMigrationWindow = {}, flags = Flags(flagsDir),
            step = { s -> if (s == killAt) throw Killed(s) },
            currentTag = { tagKnown },
            forgetCardViews = { forgotCardViews++ },
        )

        /** Runs `body`, which must be cut off at [killAt]. */
        fun killed(body: () -> Unit) {
            try {
                body()
                fail("the run did not reach $killAt")
            } catch (k: Killed) {
                assertEquals(killAt, k.at)
            }
        }
    }

    @After
    fun tearDown() {
        root.walkBottomUp().forEach { it.setReadable(true); it.setWritable(true) }
        root.deleteRecursively()
    }

    private fun range(id: String, start: Long, count: Int) = SeedActions.CounterRequest(id.lowercase(), NUT13.keysetVersion(id)!!, start, count)

    private fun start(reply: SeedReply, what: String): Long? {
        assertNull("$what: ${reply.error}", reply.error)
        val o = Json.parse(reply.text ?: return null) as Map<*, *>
        return (o["start"] as Double).toLong()
    }

    /** The next counter range's start, as a payment's first ask reserves it. */
    private fun reserveStart(p: Process): Long? = start(SeedActions.counterReserve(range(a, 0, 1), p.env), "reserve")

    private fun lockStart(p: Process): Long? = start(SeedActions.p2pkReserve(1, p.env), "lock key")

    private fun restore(p: Process, id: String?, s: Long, n: Int) =
        SeedActions.restoreSecrets(SeedActions.RestoreRequest(range(a, s, n), id), p.env)

    private fun savedSeedIs(words: String): Boolean {
        val k = keychain ?: return false
        return NUT13.seed(k).sameBytes(NUT13.seed(words))
    }

    private fun tag(words: String): String = SeedTag.of(NUT13.seed(words))!!
    private fun names(): List<String> = (folder.list() ?: emptyArray()).sorted()
    private val seedFile get() = File(folder, CounterStore.SEED_FILE_NAME)

    /** The old seed in use: counter 5,000 on `a`, lock keys to 10, a reach of 20,000 on `a`. */
    private fun oldSeedInUse() {
        folder.deleteRecursively()
        folder.mkdirs()
        keychain = saved
        val p = Process()
        assertEquals(0L, reserveStart(p))
        p.counters.raise(mapOf(a to 5_000L))
        repeat(10) { lockStart(p) }
        p.counters.raiseReach(mapOf(a to 20_000L))
    }

    /** What the next process finds: the old seed with all of its counters, or the new one with none of them. */
    private fun holds(at: String, newWords: String, raised: Long?) {
        val p = Process()
        if (savedSeedIs(saved)) {
            assertEquals("$at: the old seed keeps its counter", 5_000L, reserveStart(p))
            assertEquals("$at: and its lock-key index", 10L, lockStart(p))
            assertEquals("$at: and its reach", 20_000L, p.counters.reach(a))
        } else {
            assertTrue("$at: the new seed", savedSeedIs(newWords))
            val s = reserveStart(p)
            assertNotEquals("$at: the new seed never counts on from the old seed's 5,000", 5_000L, s)
            assertTrue("$at: from 0 or from what the page proved ($s)", s == 0L || s == raised)
            assertEquals("$at: a lock-key index of its own", 0L, lockStart(p))
            assertNotEquals("$at: and not the old seed's reach", 20_000L, p.counters.reach(a))
            assertNotNull("$at: no saved-seed restore past what the new seed's page proved", restore(p, null, 19_000, 100).error)
            assertEquals("$at: the files now name the new seed", tag(newWords), p.counters.seedTag())
        }
        // and the process after that agrees with this one
        val again = Process()
        assertEquals("$at: settled", p.counters.next(a), again.counters.next(a))
        assertEquals("$at: settled", p.counters.p2pkNext(), again.counters.p2pkNext())
    }

    private val adoptSteps = listOf(
        SeedActions.STEP_SEED_CHECKED, CounterStore.STEP_REACH_PARKED, SeedActions.STEP_WRITTEN,
        CounterStore.STEP_REACH_DROPPED, CounterStore.STEP_COUNTERS_MOVED, CounterStore.STEP_INDEX_MOVED,
        SeedActions.STEP_SET_ASIDE, CounterStore.STEP_BROUGHT_BACK, SeedActions.STEP_MARKED, SeedActions.STEP_RAISED,
        SeedActions.STEP_REACHED,
    )

    @Test
    fun anAdoptionCutOffAtAnyStepLeavesOneSeedWithItsOwnCounters() {
        for (at in adoptSteps) {
            oldSeedInUse()
            val p = Process(killAt = at)
            val c = p.candidates.add(typedOther)
            for (s in listOf(0L, 1_000L)) assertNull(restore(p, c, s, 1_000).error)
            p.killed { SeedActions.adopt(c, p.env, mapOf(a to 900L), mapOf(a to 1_500L)) { true } }
            holds(at, typedOther, 900)
        }
    }

    @Test
    fun anAdoptionThatRunsThroughCountsTheNewSeedFromWhatThePageProved() {
        oldSeedInUse()
        val p = Process()
        val c = p.candidates.add(typedOther)
        assertNull(restore(p, c, 0, 1_000).error)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(c, p.env, mapOf(a to 900L), mapOf(a to 1_000L)) { true }.text)
        val q = Process()
        assertEquals(900L, reserveStart(q))
        assertEquals(1_000L, q.counters.reach(a))
        assertEquals(tag(typedOther), q.counters.seedTag())
    }

    @Test
    fun aWipeCutOffAtAnyStepLeavesOneSeedWithItsOwnCounters() {
        for (at in listOf(SeedActions.STEP_SETTLED, SeedActions.STEP_DELETED, CounterStore.STEP_REACH_DROPPED,
            CounterStore.STEP_COUNTERS_MOVED, CounterStore.STEP_INDEX_MOVED, SeedActions.STEP_WRITTEN, SeedActions.STEP_MARKED)) {
            oldSeedInUse()
            val p = Process(killAt = at)
            p.killed { SeedActions.wipe(p.env) }
            val q = Process()
            // cut off with no seed: the page makes one (seedCreate), which starts from nothing
            if (keychain == null) assertEquals(at, "{\"created\":true}", SeedActions.create(q.env).text)
            holds(at, made, null)
        }
    }

    /** A seed made with no seed saved: whatever was left (a lock-key index alone) is set aside first, and a cut after the write still counts nothing on. */
    @Test
    fun aCreateCutOffAfterItsWriteCountsNothingOn() {
        for (at in listOf(SeedActions.STEP_WRITTEN, SeedActions.STEP_MARKED)) {
            oldSeedInUse()
            val pre = Process()
            assertNotNull(pre.counters.moveAside())
            repeat(7) { lockStart(pre) } // the old seed's index alone, as a cut wipe may leave it
            keychain = null
            val p = Process(killAt = at)
            p.killed { SeedActions.create(p.env) }
            val q = Process()
            assertTrue(savedSeedIs(made))
            assertEquals("$at: the old seed's lock-key index does not count on", 0L, lockStart(q))
            assertEquals(at, 0L, reserveStart(q))
        }
    }

    // MARK: The seed file itself

    @Test
    fun filesFromAnOlderBuildWithNoSeedFileAreTheSavedSeedsAndAreNamedSoAtTheFirstUse() {
        keychain = saved
        val p = Process()
        p.counters.raise(mapOf(a to 77L))
        assertFalse("raise names no seed", seedFile.exists())
        val q = Process()
        assertEquals(77L, reserveStart(q))
        assertEquals(tag(saved), q.counters.seedTag())
        // exactly {"files": {name: fingerprint}, "seed": "<tag>"}, naming the files as they are now
        val record = CounterStore.parseSeedRecord(seedFile.readBytes())
        assertEquals(CounterStore.SeedRecord.Record(tag(saved), mapOf(CounterStore.FILE_NAME to CounterStore.fingerprint(q.counters.file)!!)), record)
        val text = seedFile.readText()
        assertTrue(text, text.startsWith("{\"files\":{\"foxy-counters.json\":\"") && text.endsWith("\"},\"seed\":\"${tag(saved)}\"}"))
        // the fingerprint: sha256, size, seconds and nine digits of nanoseconds
        val fp = CounterStore.fingerprint(q.counters.file)!!
        assertTrue(fp, Regex("^[0-9a-f]{64} [0-9]+ [0-9]+\\.[0-9]{9}$").matches(fp))
    }

    /** Review C: a seed file that is there and is not a record is another seed's: set aside as `unknown`, the saved seed afresh. */
    @Test
    fun aSeedFileThatIsNotARecordIsTakenAsAnotherSeedsAndSetAside() {
        val t = tag(saved)
        for (bad in listOf("", "{\"seed\":5}", "not json", "{\"seed\":\"${t.uppercase()}\"}", "{\"seed\":\"$t$t\"}",
            "{\"seed\":\"0123\"}", "{\"seed\":\"$t\",\"files\":7}", "{\"seed\":\"$t\",\"files\":{\"x.json\":\"1\"}}",
            "{\"seed\":\"$t\",\"files\":null}", "{\"seed\":\"$t\",\"files\":{\"foxy-p2pk.json\":\"\"}}",
            "{\"seed\":\"$t\"}".take(14))) {
            oldSeedInUse()
            seedFile.writeText(bad)
            val q = Process()
            assertEquals(bad, CounterStore.UNKNOWN_TAG, q.counters.seedTag())
            assertEquals("$bad: the saved seed starts afresh", 0L, reserveStart(q))
            assertEquals(bad, 0L, lockStart(q))
            assertEquals(bad, 0L, q.counters.reach(a))
            assertEquals("$bad: the files now name the saved seed", t, q.counters.seedTag())
            val left = names()
            assertTrue("$bad: $left", left.any { it.startsWith("foxy-counters.replaced.") && it.endsWith(".unknown.json") })
            assertTrue("$bad: $left", left.any { it.startsWith("foxy-p2pk.replaced.") && it.endsWith(".unknown.json") })
            assertEquals("$bad: settled", 1L, reserveStart(Process()))
        }
    }

    /** The first form (Android 968c019, never shipped): a tag that vouches for no files. */
    @Test
    fun aFirstFormRecordVouchesForNothing() {
        oldSeedInUse()
        seedFile.writeText("{\"seed\":\"0000000000000000\"}")
        val q = Process()
        assertEquals(CounterStore.SeedRecord.Record("0000000000000000", null), q.counters.seedRecord())
        assertEquals(0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
        assertTrue(names().toString(), names().any { it.startsWith("foxy-counters.replaced.") && it.endsWith(".unknown.json") })
        // the same seed's first-form record: its files are its own (same tag), and the record now names them
        oldSeedInUse()
        seedFile.writeText("{\"seed\":\"${tag(saved)}\"}")
        val r = Process()
        assertEquals(5_000L, reserveStart(r))
        assertEquals(10L, lockStart(r))
        assertNotNull((r.counters.seedRecord() as CounterStore.SeedRecord.Record).files)
    }

    /** A seed file there that cannot be read now refuses while it cannot be read, moves nothing, and is read again as soon as it can be. */
    @Test
    fun aSeedFileThatCannotBeReadNowRefusesOnlyWhileItCannotBe() {
        oldSeedInUse()
        assertTrue(seedFile.setReadable(false))
        val q = Process()
        assertEquals("the counters could not be read", SeedActions.counterReserve(range(a, 0, 1), q.env).error)
        assertEquals("the counters could not be read", SeedActions.p2pkReserve(1, q.env).error)
        assertEquals("the counters could not be read", SeedActions.counterSnapshot(q.env).error)
        assertTrue(seedFile.setReadable(true))
        assertEquals("readable again: the same seed's own counters", 5_000L, reserveStart(q))
        assertEquals(10L, lockStart(q))
        assertEquals(20_000L, q.counters.reach(a))
        assertEquals(5_001L, reserveStart(Process()))
    }

    // MARK: An older build's seed change (review A1)

    /** An older build at work in the folder (Build 26 or 27 after a downgrade): it knows no seed file. Played by a store run with the seed file out of the way. */
    private fun olderBuild(body: (CounterStore) -> Unit) {
        val away = File(root, "seed-file-away")
        assertTrue(seedFile.renameTo(away))
        body(CounterStore(folder))
        assertTrue(away.renameTo(seedFile))
    }

    /** An older build's own set-aside: untagged names stamped with the wall clock's seconds, the reach deleted. */
    private fun olderBuildSetsAside(store: CounterStore, stamp: Long = System.currentTimeMillis() / 1000) {
        for ((from, to) in listOf(store.file to "foxy-counters.replaced.$stamp.json", store.p2pkFile to "foxy-p2pk.replaced.$stamp.json")) {
            if (from.exists()) assertTrue(from.renameTo(File(folder, to)))
        }
        store.reachFile.delete()
    }

    @Test
    fun anOlderBuildsSeedChangeIsTakenForTheSeedSavedNow() {
        oldSeedInUse()
        keychain = typedOther
        olderBuild { old ->
            olderBuildSetsAside(old)
            old.raise(mapOf(a to 900L))
            assertEquals(900L, old.reserve(a, 0, 1_100))
            repeat(7) { old.p2pkReserve(1) }
        }
        val q = Process()
        assertEquals("the seed saved now counts on from where the older build left it", 2_000L, reserveStart(q))
        assertEquals("and hands out none of its lock keys again", 7L, lockStart(q))
        assertEquals("no reach of the seed before", 0L, q.counters.reach(a))
        assertEquals(tag(typedOther), q.counters.seedTag())
        assertEquals("settled", 2_001L, reserveStart(Process()))
    }

    @Test
    fun anOlderBuildsEraseAndNewWalletIsTakenForTheNewWallet() {
        oldSeedInUse()
        keychain = null
        olderBuild { old -> olderBuildSetsAside(old) }
        keychain = made
        olderBuild { old ->
            assertEquals(0L, old.reserve(a, 0, 300))
            repeat(4) { old.p2pkReserve(1) }
        }
        val q = Process()
        assertEquals(300L, reserveStart(q))
        assertEquals(4L, lockStart(q))
    }

    @Test
    fun anOlderBuildsSeedChangeWithNothingCountedStartsAfresh() {
        oldSeedInUse()
        keychain = typedOther
        olderBuild { old -> olderBuildSetsAside(old) }
        val q = Process()
        assertEquals(0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
    }

    /** The same bytes written again by an older build still read as written: the time is part of the fingerprint. */
    @Test
    fun anOlderBuildsWriteOfTheSameBytesStillReadsAsChanged() {
        oldSeedInUse()
        val counterBytes = File(folder, CounterStore.FILE_NAME).readBytes()
        keychain = typedOther
        olderBuild { old ->
            olderBuildSetsAside(old)
            Thread.sleep(10)
            AtomicWrite.write(old.file, counterBytes) // B happened to reach A's 5,000
        }
        assertEquals("B's own 5,000, taken", 5_000L, reserveStart(Process()))
    }

    /** A record that did not follow this build's last write is brought up to date before a seed is replaced. */
    @Test
    fun aStaleRecordIsBroughtUpToDateBeforeTheSeedIsReplaced() {
        oldSeedInUse()
        val before = seedFile.readBytes()
        Process().counters.raise(mapOf(a to 6_000L)) // the record follows...
        seedFile.writeBytes(before) // ...and a kill had lost that
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(typedOther)
        assertNull(restore(p, c, 0, 1_000).error)
        p.killed { SeedActions.adopt(c, p.env, mapOf(a to 900L)) { true } }
        val q = Process()
        assertTrue(savedSeedIs(typedOther))
        assertEquals("the old seed's 6,000 set aside, not taken", 0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
    }

    /** Words adopted with no seed saved (an ERASE cut off after its delete): what was left is set aside before the write. */
    @Test
    fun adoptingWithNoSeedSavedSetsTheLeftoversAsideBeforeTheWrite() {
        oldSeedInUse()
        val before = seedFile.readBytes()
        Process().counters.raise(mapOf(a to 6_000L))
        seedFile.writeBytes(before) // the record left behind by a kill
        keychain = null
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(typedOther)
        assertNull(restore(p, c, 0, 1_000).error)
        p.killed { SeedActions.adopt(c, p.env, mapOf(a to 900L)) { true } }
        val q = Process()
        assertTrue(savedSeedIs(typedOther))
        assertEquals(0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
        assertEquals(0L, q.counters.reach(a))
    }

    // MARK: A seed that comes back (review A3)

    /** A, then B, then A again: A's lock-key index and counters come back from A's own set-aside files, never lower, never B's; at any step of the return. */
    @Test
    fun aSeedThatComesBackTakesBackItsOwnIndexAndCountersAtAnyStep() {
        for (at in listOf<String?>(null) + adoptSteps) {
            oldSeedInUse()
            val p = Process()
            val b = p.candidates.add(typedOther)
            assertNull(restore(p, b, 0, 1_000).error)
            assertEquals("{\"adopted\":true}", SeedActions.adopt(b, p.env, mapOf(a to 900L), mapOf(a to 950L)) { true }.text)
            assertEquals("B takes none of A's index", 0L, lockStart(p))
            repeat(20) { lockStart(p) } // B's index to 21, past A's 10
            assertEquals(900L, reserveStart(p))
            val q = Process(killAt = at)
            val back = q.candidates.add(saved)
            assertNull(restore(q, back, 0, 1_000).error)
            // the page proved less than A had counted
            if (at == null) {
                assertEquals("{\"adopted\":true}", SeedActions.adopt(back, q.env, mapOf(a to 300L)) { true }.text)
            } else {
                q.killed { SeedActions.adopt(back, q.env, mapOf(a to 300L)) { true } }
            }
            val label = at ?: "through"
            val r = Process()
            if (savedSeedIs(typedOther)) {
                assertEquals("$label: B keeps its own", 901L, reserveStart(r))
                assertEquals(label, 21L, lockStart(r))
            } else {
                assertTrue(label, savedSeedIs(saved))
                assertEquals("$label: A's own counter back, not the page's 300 nor B's", 5_000L, reserveStart(r))
                assertEquals("$label: A's own index back, not 0 and not B's 21", 10L, lockStart(r))
            }
            assertEquals("$label: settled", r.counters.p2pkNext(), Process().counters.p2pkNext())
        }
    }

    /**
     * The quote keys' index (`"quote"` in foxy-p2pk.json, iOS Build 33) goes aside and comes back with the lock keys': a seed
     * that comes back never hands out its own quote keys a second time (iOS SeedAdoptOrderTests, the same numbers).
     */
    @Test
    fun aSeedThatComesBackTakesBackItsOwnQuoteIndex() {
        oldSeedInUse()
        val p = Process()
        assertEquals("none made yet: from the lock keys' next", 10L, quoteStart(p))
        repeat(29) { quoteStart(p) }
        assertEquals("the lock keys' index untouched", 10L, p.counters.p2pkNext())
        val b = p.candidates.add(typedOther)
        assertNull(restore(p, b, 0, 1_000).error)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(b, p.env, mapOf(a to 900L), mapOf(a to 950L)) { true }.text)
        assertEquals("B takes none of A's quote index", 0L, quoteStart(p))
        val q = Process()
        val back = q.candidates.add(saved)
        assertNull(restore(q, back, 0, 1_000).error)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(back, q.env, mapOf(a to 300L)) { true }.text)
        val r = Process()
        assertEquals("A's own quote index back, not B's and not the lock keys'", 40L, quoteStart(r))
        assertEquals("and its lock index as before", 10L, lockStart(r))
    }

    private fun quoteStart(p: Process): Long? = start(SeedActions.p2pkReserve(1, p.env, P2PK.Use.QUOTE), "quote key")

    /** Set aside as `unknown` (no record vouched for them), files are never brought back to any seed. */
    @Test
    fun filesSetAsideAsUnknownAreNeverBroughtBack() {
        oldSeedInUse()
        seedFile.writeText("not json")
        val q = Process()
        assertEquals(0L, lockStart(q))
        assertEquals(0L, reserveStart(q))
        val back = q.candidates.add(saved)
        assertNull(restore(q, back, 0, 1_000).error)
        assertEquals("{\"adopted\":false,\"same\":true}", SeedActions.adopt(back, q.env) { true }.text)
        assertEquals(1L, lockStart(Process()))
    }

    @Test
    fun filesOfAnotherSeedThatCanBeNeitherSetAsideNorDeletedStopEveryCounter() {
        oldSeedInUse()
        val q = Process()
        seedFile.writeText("{\"seed\":\"0000000000000000\"}")
        q.counters.removeFile = { false }
        q.counters.renameFile = { _, _ -> false }
        q.counters.emptyReach = { throw IOException("no") }
        assertEquals("the counters could not be saved", SeedActions.counterReserve(range(a, 0, 1), q.env).error)
        assertEquals("the counters could not be saved", SeedActions.p2pkReserve(1, q.env).error)
        assertTrue("nothing moved", File(folder, CounterStore.FILE_NAME).exists())
        assertEquals("and the files still name the other seed", "0000000000000000", q.counters.seedTag())
    }

    /** A window checked before the seed was read is checked again once the files are the seed's. */
    @Test
    fun theRestoreWindowIsCheckedAgainOnceTheFilesAreTheSeeds() {
        oldSeedInUse()
        val q = Process()
        seedFile.writeText("{\"seed\":\"0000000000000000\"}")
        assertEquals("the 5,000 was another seed's", "outside the restore window", restore(q, null, 5_500, 100).error)
        assertEquals("set aside", 0L, q.counters.next(a))
        assertTrue("kept aside, not deleted: ${names()}", names().any { it.startsWith("foxy-counters.replaced.") })
        assertTrue(names().toString(), names().any { it.startsWith("foxy-p2pk.replaced.") })
    }

    // MARK: Round 2

    /** R2-1: a cut adoption, then an older build's lock key for the new seed and no seed change: set aside under A; B fresh; A back has all of its own. */
    @Test
    fun r2_1_aCutAdoptionThenAnOlderBuildsLockKeyTakesNoneOfTheOldSeedsCounters() {
        oldSeedInUse()
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(typedOther)
        p.killed { SeedActions.adopt(c, p.env) { true } }
        olderBuild { old -> assertEquals(10L, old.p2pkReserve(1)) } // B's request, locked to index 10
        val q = Process()
        assertTrue(savedSeedIs(typedOther))
        assertEquals("B never counts on from A's 5,000", 0L, reserveStart(q))
        assertEquals("B counts on from none of A's indices", 0L, lockStart(q))
        val at = tag(saved)
        assertTrue(names().toString(), names().any { it.startsWith("foxy-counters.replaced.") && it.endsWith(".$at.json") })
        val back = q.candidates.add(saved)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(back, q.env) { true }.text)
        val r = Process()
        assertEquals(5_000L, reserveStart(r))
        assertEquals("A's 10 or higher: the older build's 11 counted on from it", 11L, lockStart(r))
    }

    @Test
    fun r2_1_aCutAdoptionWithNoOlderBuildSetsEverythingAside() {
        oldSeedInUse()
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(typedOther)
        p.killed { SeedActions.adopt(c, p.env) { true } }
        val q = Process()
        assertEquals(0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
    }

    /** The older build's own hole: its adoption cut between write and set-aside, then counting for the new seed on the old files: set aside, not taken. */
    @Test
    fun anOlderBuildsOwnCutSeedChangeIsSetAsideNotTaken() {
        oldSeedInUse()
        keychain = typedOther
        olderBuild { old ->
            assertEquals(5_000L, old.reserve(a, 0, 5))
            assertEquals(10L, old.p2pkReserve(1))
        }
        val q = Process()
        assertEquals(0L, reserveStart(q))
        assertEquals(0L, lockStart(q))
    }

    /** An older build's set-aside stamped before this build last wrote the record is not a seed change since. */
    @Test
    fun anOldUntaggedSetAsideFromBeforeTheRecordIsNoSignOfASeedChange() {
        oldSeedInUse()
        File(folder, "foxy-counters.replaced.1700000000.json").writeText("{\"009a1f293253e41e\":7}")
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(typedOther)
        p.killed { SeedActions.adopt(c, p.env) { true } }
        olderBuild { old -> old.p2pkReserve(1) }
        assertEquals(0L, reserveStart(Process()))
    }

    /** An older build's set-aside of the files exactly as the record names them is the record's seed's: named for it, brought back. */
    @Test
    fun anOlderBuildsSetAsideOfTheRecordsFilesIsBroughtBackForThatSeed() {
        oldSeedInUse()
        keychain = typedOther
        olderBuild { old ->
            olderBuildSetsAside(old)
            assertEquals(0L, old.reserve(a, 0, 3))
        }
        val q = Process()
        assertEquals("B's own, taken", 3L, reserveStart(q))
        val back = q.candidates.add(saved)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(back, q.env) { true }.text)
        val r = Process()
        assertEquals("A's own, from the older build's set-aside", 5_000L, reserveStart(r))
        assertEquals(10L, lockStart(r))
        // the older build alone, A→B→A: this build finds A saved and A's files aside, untagged
        oldSeedInUse()
        keychain = typedOther
        val now = System.currentTimeMillis() / 1000
        olderBuild { old -> olderBuildSetsAside(old, now) }
        keychain = saved
        olderBuild { old -> olderBuildSetsAside(old, now + 1) }
        val s = Process()
        assertEquals(5_000L, reserveStart(s))
        assertEquals(10L, lockStart(s))
    }

    /** R2-2 (M2): a cut ERASE, then the same words restored with no seed saved, cut after the write: the same-tag branch brings them back. */
    @Test
    fun r2_2_aCutEraseThenTheSameWordsCutAfterTheWriteTakeBackTheirOwn() {
        oldSeedInUse()
        val w = Process(killAt = SeedActions.STEP_DELETED)
        w.killed { SeedActions.wipe(w.env) }
        assertNull(keychain)
        val p = Process(killAt = SeedActions.STEP_WRITTEN)
        val c = p.candidates.add(saved)
        p.killed { SeedActions.adopt(c, p.env) { true } }
        val q = Process()
        assertTrue(savedSeedIs(saved))
        assertEquals(5_000L, reserveStart(q))
        assertEquals(10L, lockStart(q))
        assertEquals("settled", 5_001L, reserveStart(Process()))
    }

    /** M2 (ii): a write whose record did not follow it, then a normal ERASE: settled first, so the set-aside names the seed. */
    @Test
    fun anEraseAfterAStaleRecordSetsTheFilesAsideUnderTheSeedsTag() {
        oldSeedInUse()
        val before = seedFile.readBytes()
        Process().counters.raise(mapOf(a to 6_000L))
        seedFile.writeBytes(before) // a kill lost the record's follow
        tagKnown = tag(saved) // StoreSeedTag.current, no prompt
        assertEquals("{\"created\":true,\"wiped\":true}", SeedActions.wipe(Process().env).text)
        tagKnown = null
        val at = tag(saved)
        assertTrue(names().toString(), names().any { it.startsWith("foxy-counters.replaced.") && it.endsWith(".$at.json") })
        assertFalse(names().toString(), names().any { it.endsWith(".unknown.json") })
        val q = Process()
        val back = q.candidates.add(saved)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(back, q.env) { true }.text)
        assertEquals(6_000L, reserveStart(Process()))
    }

    /** L1: an index that will not move at A→B is copied aside under A and the file deleted (else written back to 0); A back takes it back. */
    @Test
    fun anIndexThatWillNotMoveIsCopiedAsideAndTheNewSeedStartsFresh() {
        for (deletable in listOf(true, false)) {
            oldSeedInUse()
            val p = Process()
            p.counters.renameFile = { from, to -> if (from.name == CounterStore.P2PK_FILE_NAME) false else from.renameTo(to) }
            if (!deletable) p.counters.removeFile = { f -> if (f.name == CounterStore.P2PK_FILE_NAME) false else f.delete() }
            val c = p.candidates.add(typedOther)
            assertEquals("{\"adopted\":true}", SeedActions.adopt(c, p.env) { true }.text)
            assertEquals("deletable $deletable: B starts fresh", 0L, lockStart(p))
            val q = Process()
            assertEquals("{\"adopted\":true}", SeedActions.adopt(q.candidates.add(saved), q.env) { true }.text)
            assertEquals("deletable $deletable: A's own index back", 10L, lockStart(Process()))
        }
    }

    /** L2: a set-aside number near the top (planted, or broken) is not brought back; one just inside the bound is. */
    @Test
    fun aSetAsideNumberNearTheTopIsNotBroughtBack() {
        oldSeedInUse()
        val p = Process()
        assertEquals("{\"adopted\":true}", SeedActions.adopt(p.candidates.add(typedOther), p.env) { true }.text)
        val t = tag(saved)
        val one = "01" + "ab".repeat(32)
        val m = CounterStore.BRING_BACK_MARGIN
        for ((name, body) in listOf(
            "foxy-counters.replaced.1.$t.json" to "{\"$a\":2147483647,\"$one\":9007199254740992}",
            "foxy-p2pk.replaced.1.$t.json" to "{\"next\":2147483648}",
            "foxy-counters.replaced.2.$t.json" to "{\"$a\":${(1L shl 31) - m + 1}}",
        )) File(folder, name).writeText(body)
        val q = Process()
        assertEquals("{\"adopted\":true}", SeedActions.adopt(q.candidates.add(saved), q.env) { true }.text)
        val r = Process()
        assertEquals("A's own, not a planted top", 5_000L, reserveStart(r))
        assertEquals(10L, lockStart(r))
        assertNull("a 01 keyset still counts", SeedActions.counterReserve(range(one, 0, 1), r.env).error)
        // a number just inside the bound is brought back: it leaves the seed 2^20 counters
        File(folder, "foxy-counters.replaced.3.$t.json").writeText("{\"$a\":${(1L shl 31) - m}}")
        val s = Process()
        assertEquals("{\"adopted\":true}", SeedActions.adopt(s.candidates.add(typedOther), s.env) { true }.text)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(s.candidates.add(saved), s.env) { true }.text)
        assertEquals((1L shl 31) - m, reserveStart(Process()))
    }

    /** L4: words moved in with no seed saved (seedMigrate) set the leftovers aside before the write. */
    @Test
    fun aMigrationSetsTheLeftoversAsideBeforeItsWrite() {
        oldSeedInUse()
        assertTrue(seedFile.delete())
        keychain = null // an ERASE cut off after its delete
        assertEquals("{\"migrated\":true}", SeedActions.migrate(typedOther, Process(windowOpen = true).env) { true }.text)
        var m = Process()
        assertEquals("no record: the leftovers are not taken for the migrated words", 0L, reserveStart(m))
        assertEquals(0L, lockStart(m))
        oldSeedInUse()
        keychain = null
        assertEquals("{\"migrated\":true}", SeedActions.migrate(typedOther, Process(windowOpen = true).env) { true }.text)
        assertTrue(savedSeedIs(typedOther))
        m = Process()
        assertEquals(0L, reserveStart(m))
        assertEquals(0L, lockStart(m))
        assertTrue(names().toString(), names().any { it.endsWith(".${tag(saved)}.json") })
    }

    // MARK: Round 3: ERASE is never refused over counters, and asks for nothing more

    /** L-a: the settle before ERASE fails (the record cannot be written; a counter file that cannot be read): logged, and the ERASE goes on. */
    @Test
    fun anEraseIsNeverRefusedOverTheCounters() {
        for (how in listOf("record unwritable", "counter file unreadable")) {
            oldSeedInUse()
            val before = seedFile.readBytes()
            Process().counters.raise(mapOf(a to 6_000L))
            seedFile.writeBytes(before) // a stale record: the settle must write it
            val p = Process()
            val counterFile = File(folder, CounterStore.FILE_NAME)
            if (how == "record unwritable") {
                p.counters.fileOp = { op -> if (op == "write ${CounterStore.SEED_FILE_NAME}") throw IOException("disk full") }
            } else {
                assertTrue(counterFile.setReadable(false))
            }
            tagKnown = tag(saved)
            val reply = SeedActions.wipe(p.env)
            tagKnown = null
            counterFile.setReadable(true)
            assertEquals("$how: ${reply.error}", "{\"created\":true,\"wiped\":true}", reply.text)
            assertTrue(how, savedSeedIs(made))
            assertEquals("$how: the new seed counts from nothing", 0L, reserveStart(Process()))
        }
    }

    /** L-b: the settle uses the tag known without a prompt; not known, it is skipped and the seed is not read for it. */
    @Test
    fun anEraseReadsNoSeedToSettleTheCounters() {
        for (known in listOf(false, true)) {
            oldSeedInUse()
            seedReads = 0
            seedReadsAtDelete = null
            tagKnown = if (known) tag(saved) else null
            assertEquals("{\"created\":true,\"wiped\":true}", SeedActions.wipe(Process().env).text)
            tagKnown = null
            assertEquals("known $known: no seed read before the delete", 0, seedReadsAtDelete)
        }
    }

    /** H1-bis: a write the keychain cannot vouch for is answered as a write ("the seed was replaced, but"), never as a refusal before it. */
    @Test
    fun aWriteTheKeychainCannotVouchForIsAnsweredAsReplaced() {
        oldSeedInUse()
        writeProblem = SeedVault.UNKNOWN_OUTCOME + "it did not read back"
        val p = Process()
        val reply = SeedActions.adopt(p.candidates.add(typedOther), p.env) { true }
        writeProblem = null
        assertEquals("the seed was replaced, but the keychain could not say so (it did not read back)", reply.error)
        assertFalse(SeedActions.ADOPT_REFUSED_BEFORE_WRITE.contains(reply.error))
        assertTrue(savedSeedIs(typedOther))
        assertEquals(0L, reserveStart(Process()))
        // a problem with another seed read back there is passed on as it is (not written)
        oldSeedInUse()
        writeProblem = "the keychain refused the write"
        val q = Process()
        assertEquals("the keychain refused the write", SeedActions.adopt(q.candidates.add(typedOther), q.env) { true }.error)
        writeProblem = null
    }

    /**
     * iOS outside review of Build 32, L9 (SeedActionsTests.testCardViewsGoOnAnUnknownAdoptionAndAtACreateWithNoSeed): the two
     * ways the old wallet's card viewing keys outlived it. An adoption the vault would not answer for (the new seed is likely
     * written) let none go, and neither did the next launch's seedCreate after an ERASE cut off between its delete and its
     * wipe of the keys. Each lets them go now; a seedCreate refused because a seed is saved does not. Fails first at 3bb1869
     * (no hook: 0 in both).
     */
    @Test
    fun cardViewsGoOnAnUnknownAdoptionAndAtACreateWithNoSeed() {
        oldSeedInUse()
        writeProblem = SeedVault.UNKNOWN_OUTCOME + "it did not read back"
        val p = Process()
        assertNotNull(SeedActions.adopt(p.candidates.add(typedOther), p.env) { true }.error)
        writeProblem = null
        assertEquals("an adoption the vault would not answer for lets the old card viewing keys go", 1, forgotCardViews)

        forgotCardViews = 0
        assertEquals("a seed already exists", SeedActions.create(Process().env).error)
        assertEquals("a seed saved: its card viewing keys stay", 0, forgotCardViews)

        // an ERASE killed after its delete: the next launch finds no seed and makes one
        keychain = null
        assertEquals("""{"created":true}""", SeedActions.create(Process().env).text)
        assertEquals("no seed: no wallet owns the card viewing keys left behind", 1, forgotCardViews)

        // and a plain refusal after a write that did not happen lets nothing go
        oldSeedInUse()
        forgotCardViews = 0
        writeProblem = "the keychain refused the write"
        val q = Process()
        assertEquals("the keychain refused the write", SeedActions.adopt(q.candidates.add(typedOther), q.env) { true }.error)
        writeProblem = null
        assertEquals(0, forgotCardViews)
    }

    @Test
    fun everyRefusalBeforeTheWriteIsOnThePagesList() {
        oldSeedInUse()
        val before = SeedActions.ADOPT_REFUSED_BEFORE_WRITE
        var p = Process()
        assertTrue("unknown candidate", before.contains(SeedActions.adopt("nobody", p.env) { true }.error))
        assertTrue("the person's No", before.contains(SeedActions.adopt(p.candidates.add(typedOther), p.env) { false }.error))
        p = Process(savedSeed = { SeedVault.SecretsSeed.Failed })
        assertTrue("the seed not read", before.contains(SeedActions.adopt(p.candidates.add(typedOther), p.env) { true }.error))
        // a counter file that cannot be read stops the settle before the write
        p = Process()
        val c = p.candidates.add(typedOther)
        val stale = seedFile.readBytes()
        Process().counters.raise(mapOf(a to 6_000L))
        seedFile.writeBytes(stale)
        val counterFile = File(folder, CounterStore.FILE_NAME)
        assertTrue(counterFile.setReadable(false))
        val unreadable = SeedActions.adopt(c, p.env) { true }.error
        counterFile.setReadable(true)
        assertTrue("$unreadable", before.contains(unreadable))
        assertTrue("nothing written", savedSeedIs(saved))
        // a reach that can go neither way: refused before the write, and on the list
        p = Process()
        p.counters.renameFile = { from, to -> if (from.name == CounterStore.REACH_FILE_NAME) false else from.renameTo(to) }
        p.counters.removeFile = { f -> if (f.name == CounterStore.REACH_FILE_NAME) false else f.delete() }
        p.counters.emptyReach = { throw IOException("no") }
        p.counters.fileOp = { op -> if (op.startsWith("write foxy-reach.parked.")) throw IOException("no") }
        val stuck = SeedActions.adopt(p.candidates.add(typedOther), p.env) { true }.error
        assertTrue("$stuck", before.contains(stuck))
        assertTrue(savedSeedIs(saved))
    }

    /** iOS tests/fixtures/native-rules.json `adoptBeforeWrite`, word for word and in order, as NativeRulesTests holds the Swift to it. */
    @Test
    fun theRefusalsBeforeTheAdoptWriteAreTheTablesOfIos() {
        @Suppress("UNCHECKED_CAST")
        val table = (TestSupport.fixture("native-rules.json") as Map<String, Any?>)["adoptBeforeWrite"] as List<String>
        assertEquals(table, SeedActions.ADOPT_REFUSED_BEFORE_WRITE)
        assertFalse(table.any { it.startsWith("the seed was replaced, but") })
        assertTrue(io.islandbitcoin.foxy.bridge.SeedBridge.BUSY in table)
        assertFalse(io.islandbitcoin.foxy.bridge.SeedBridge.ADOPT_STOPPED in table)
    }

    /** L-d: an older build's set-aside stamped more than a day past the clock is no sign of a seed change since the record. */
    @Test
    fun anOlderBuildsStampFarInTheFutureIsNoSignOfASeedChange() {
        for ((ahead, taken) in listOf(0L to true, (CounterStore.FUTURE_SLACK - 60) to true, (2 * CounterStore.FUTURE_SLACK) to false)) {
            oldSeedInUse()
            olderBuild { old ->
                old.raise(mapOf(a to 6_000L))
                olderBuildSetsAside(old, System.currentTimeMillis() / 1000 + ahead)
            }
            keychain = typedOther
            olderBuild { old -> assertEquals(0L, old.reserve(a, 0, 300)) }
            assertEquals("stamp $ahead s ahead", if (taken) 300L else 0L, reserveStart(Process()))
        }
    }

    @Test
    fun theTagIsNoSecretAndIsTheStoresTag() {
        val seed = NUT13.seed(saved)
        val t = SeedTag.of(seed)!!
        assertTrue(CounterStore.isTag(t))
        assertEquals("one derivation, shared with the store's file", io.islandbitcoin.foxy.webstore.StoreSeedTag.tag(seed), t)
        assertFalse("not part of the seed", seed.hex().contains(t))
        assertNotEquals(t, SeedTag.of(NUT13.seed(typedOther)))
    }

    // MARK: The reach and the settle (iOS SeedActionsTests, 2dd2b216)

    /** Review F: a reach that cannot move refuses the adoption with nothing changed. */
    @Test
    fun anAdoptionWhoseOldReachCannotMoveIsRefusedWithNothingChanged() {
        oldSeedInUse()
        val p = Process()
        val id = p.candidates.add(typedOther)
        assertNull(restore(p, id, 0, 1_000).error)
        p.counters.removeFile = { f -> if (f.name == CounterStore.REACH_FILE_NAME) false else f.delete() }
        p.counters.emptyReach = { throw IOException("no") }
        p.counters.renameFile = { from, to -> if (from.name == CounterStore.REACH_FILE_NAME) false else from.renameTo(to) }
        p.counters.fileOp = { op -> if (op.startsWith("write foxy-reach.parked.")) throw IOException("no") }
        assertEquals("the counters could not be saved", SeedActions.adopt(id, p.env) { true }.error)
        assertTrue("the seed was not replaced", savedSeedIs(saved))
        val fresh = Process()
        assertEquals("the old seed keeps its counters", 5_000L, fresh.counters.next(a))
        assertEquals("and its reach", 20_000L, fresh.counters.reach(a))
        assertEquals("and the files still name it", tag(saved), fresh.counters.seedTag())
    }

    /** A reach that can be neither deleted nor emptied, but moves: the adoption goes through, and the new seed has none of it. */
    @Test
    fun anAdoptionWhoseOldReachCanBeNeitherDeletedNorEmptiedGoesThroughWithoutIt() {
        oldSeedInUse()
        val p = Process()
        val id = p.candidates.add(typedOther)
        assertNull(restore(p, id, 0, 1_000).error)
        p.counters.removeFile = { f -> if (f.name == CounterStore.REACH_FILE_NAME) false else f.delete() }
        p.counters.emptyReach = { throw IOException("no") }
        assertEquals("{\"adopted\":true}", SeedActions.adopt(id, p.env) { true }.text)
        assertTrue(savedSeedIs(typedOther))
        val fresh = Process()
        assertEquals("the old seed's reach never reached the new seed", 0L, fresh.counters.reach(a))
        assertEquals("and its counters start from zero", 0L, fresh.counters.next(a))
        assertEquals(tag(typedOther), fresh.counters.seedTag())
        assertFalse("the parked reach went with the old seed: ${names()}", names().any { it.startsWith("foxy-reach") })
    }

    /** A replace declined, or a write refused after the yes: the reach moved out of the way is back. */
    @Test
    fun aReplaceThatDoesNotHappenPutsTheReachBack() {
        oldSeedInUse()
        val p = Process()
        val id = p.candidates.add(typedOther)
        assertNull(restore(p, id, 0, 1_000).error)
        assertEquals("Nothing was changed.", SeedActions.adopt(id, p.env) { false }.error)
        assertEquals("declined", 20_000L, Process().counters.reach(a))
        val q = Process(writeReplacing = { _, _, confirm -> if (confirm()) "the keychain refused the write" else "The saved seed was not replaced." })
        val id2 = q.candidates.add(typedOther)
        assertEquals("the keychain refused the write", SeedActions.adopt(id2, q.env) { true }.error)
        assertTrue(savedSeedIs(saved))
        val fresh = Process()
        assertEquals("refused after the yes", 20_000L, fresh.counters.reach(a))
        assertEquals(5_000L, fresh.counters.next(a))
    }

    /** The saved seed's files left named for another seed (a seed change cut off after its write); the next process. */
    private fun filesOfTheSeedBefore() {
        oldSeedInUse()
        keychain = typedOther
    }

    @Test
    fun aSnapshotAndAPeekAnswerForTheSavedSeedNotTheOneBefore() {
        filesOfTheSeedBefore()
        val q = Process()
        assertEquals(emptyMap<String, Any>(), (Json.parse(SeedActions.counterSnapshot(q.env).text!!) as Map<*, *>)["counters"])
        assertEquals(0L, start(SeedActions.counterReserve(range(a, 0, 0), q.env), "peek"))
        assertEquals(0L, start(SeedActions.p2pkReserve(0, q.env), "peek"))
        assertEquals(tag(typedOther), q.counters.seedTag())
    }

    @Test
    fun anAdvanceIsNotLostToTheSetAsideThatFollowsIt() {
        filesOfTheSeedBefore()
        val q = Process()
        val r = SeedActions.counterAdvance(SeedActions.AdvanceRequest(a, 50), q.env)
        assertEquals(50.0, (Json.parse(r.text!!) as Map<*, *>)["next"])
        assertEquals("the next reserve starts where the advance put it, not at 0", 50L, reserveStart(q))
    }

    @Test
    fun anImportIsNotLostToTheSetAsideThatFollowsIt() {
        filesOfTheSeedBefore()
        val q = Process()
        assertNull(SeedActions.countersImport(mapOf(a to 70L), q.env).error)
        assertEquals(70L, reserveStart(q))
    }

    /** With the seed's tag known without a prompt, settling reads no seed; without it, the seed is read as a reserve reads it. */
    @Test
    fun settlingReadsTheSeedOnlyWhenItsTagIsNotKnown() {
        filesOfTheSeedBefore()
        val q = Process()
        tagKnown = tag(typedOther)
        val before = seedReads
        assertEquals(emptyMap<String, Any>(), (Json.parse(SeedActions.counterSnapshot(q.env).text!!) as Map<*, *>)["counters"])
        SeedActions.counterAdvance(SeedActions.AdvanceRequest(a, 20), q.env)
        assertEquals("the seed was not asked for", before, seedReads)
        tagKnown = null
        SeedActions.counterSnapshot(q.env)
        assertEquals(before + 1, seedReads)
        keychain = null
        assertEquals("no seed", SeedActions.counterSnapshot(q.env).error)
    }
}
