package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.TestSupport.ALIASES
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The seed's counters across a seed change cut off at every step (docs/SEED-ADOPT-ORDER.md; review 2026-11-20 (a)).
 *
 * The counter files name the seed they count for (`foxy-counters-seed.json`, [SeedTag]); the first use of the seed in a
 * process sets aside files made under another seed before anything is derived. Each case below runs a seed change
 * (adopt, wipe) and stops the "process" at one step, then starts a new one over the same folder and keys and asks for
 * what a payment asks first (a counter range, a lock key, the restore window). The phone must hold either the old seed
 * with its counters, or the new seed with counters that are not the old seed's.
 */
class SeedAdoptOrderTest {
    private val dir = TestSupport.tempDir("seed-adopt-order")
    private val keys = FakeKeys()
    private val deviceKeys = FakeKeys()
    private val gate = SeedVaultProtectionTest.FakeGate()
    private val a = ALIASES[0]
    private val v01 = TestSupport.V01

    /** A process ending: an Error, so no catch of an Exception on the way swallows it. */
    private class Killed(val at: String) : Error("killed at $at")

    /** One run of the app over the folder: its own vault, candidates and counter store, as a new process has. */
    private inner class Process(var killAt: String? = null) {
        val vault = SeedVault(dir, keys, deviceKeys = deviceKeys, gate = gate)
        val candidates = SeedCandidates().also { c -> vault.onForget = { c.forgetAll(it) } }
        val counters = CounterStore(dir).also { c -> c.step = { s -> if (s == killAt) throw Killed(s) } }
        val flags = Flags(dir)
        val window = SeedMigrationWindow(flags)
        val env = SeedEnvironment(
            savedSeed = { vault.seedForSecrets() }, seedPresent = { vault.isThere() }, write = { vault.write(it) },
            counters = counters, candidates = candidates, wordlist = { TestSupport.wordlist }, generate = { TestSupport.MADE },
            migrationWindowOpen = { window.isOpen }, closeMigrationWindow = { window.close(it) }, flags = flags,
            writeReplacing = { w, keep, confirm -> vault.write(w, replace = true, keepCandidate = keep, confirmReplace = confirm) },
            delete = { vault.delete() },
            step = { s -> if (s == killAt) throw Killed(s) },
        )

        fun range(id: String, start: Long, count: Int) = SeedActions.CounterRequest(id.lowercase(), NUT13.keysetVersion(id)!!, start, count)

        /** The next counter range's start, as a payment's first ask reserves it. */
        fun reserveStart(id: String): Long {
            val r = SeedActions.counterReserve(range(id, 0, 1), env)
            assertNull("reserve: ${r.error}", r.error)
            return ((Json.parse(r.text!!) as Map<*, *>)["start"] as Double).toLong()
        }

        fun lockStart(): Long {
            val r = SeedActions.p2pkReserve(1, env)
            assertNull("lock key: ${r.error}", r.error)
            return ((Json.parse(r.text!!) as Map<*, *>)["start"] as Double).toLong()
        }

        fun savedSeedIs(words: String): Boolean {
            val saved = (vault.seedForSecrets() as SeedVault.SecretsSeed.Found).seed
            val w = NUT13.seed(words)
            return try { saved.sameBytes(w) } finally { w.wipe() }
        }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** The old seed in use: counter 5,000 on `a`, lock keys to 10, a reach of 20,000 on `a`. */
    private fun oldSeedInUse() {
        val p = Process()
        assertNull(p.vault.write(TestSupport.SAVED))
        assertEquals(0L, p.reserveStart(a))
        p.counters.raise(mapOf(a to 5_000L))
        repeat(10) { p.lockStart() }
        p.counters.raiseReach(mapOf(a to 20_000L))
    }

    /** What the next process finds: the old seed with all of its counters, or the new one with none of them. */
    private fun holds(at: String, newWords: String, raised: Long?) {
        val p = Process()
        if (p.savedSeedIs(TestSupport.SAVED)) {
            assertEquals("$at: the old seed keeps its counter", 5_000L, p.reserveStart(a))
            assertEquals("$at: and its lock-key index", 10L, p.lockStart())
            assertEquals("$at: and its reach", 20_000L, p.counters.reach(a))
        } else {
            assertTrue("$at: the new seed", p.savedSeedIs(newWords))
            val start = p.reserveStart(a)
            assertNotEquals("$at: the new seed never counts on from the old seed's 5,000", 5_000L, start)
            assertTrue("$at: from 0 or from what the page proved ($start)", start == 0L || start == raised)
            assertEquals("$at: a lock-key index of its own", 0L, p.lockStart())
            assertNotEquals("$at: and not the old seed's reach", 20_000L, p.counters.reach(a))
            assertTrue("$at: every saved-seed restore past 1,000 refused unless the page proved more",
                SeedActions.restoreSecrets(SeedActions.RestoreRequest(p.range(a, 19_000, 100), null), p.env).error != null)
        }
        // and the next process after that agrees with this one
        val again = Process()
        assertEquals("$at: settled", p.counters.next(a), again.counters.next(a))
    }

    private val adoptSteps = listOf(
        SeedActions.STEP_SEED_CHECKED, SeedActions.STEP_WRITTEN,
        CounterStore.STEP_REACH_DROPPED, CounterStore.STEP_COUNTERS_MOVED, CounterStore.STEP_INDEX_MOVED,
        SeedActions.STEP_SET_ASIDE, SeedActions.STEP_MARKED, SeedActions.STEP_RAISED, SeedActions.STEP_REACHED,
    )

    @Test
    fun anAdoptionCutOffAtAnyStepLeavesOneSeedWithItsOwnCounters() {
        for (at in adoptSteps) {
            dir.deleteRecursively(); dir.mkdirs(); keys.key = null; deviceKeys.key = null
            oldSeedInUse()
            val p = Process(killAt = at)
            val c = p.candidates.add(TestSupport.TYPED_OTHER)
            var s = 0L
            while (s < 2_000) { assertNull(SeedActions.restoreSecrets(SeedActions.RestoreRequest(p.range(a, s, 1000), c), p.env).error); s += 1000 }
            var killed = false
            try {
                SeedActions.adopt(c, p.env, mapOf(a to 900L), mapOf(a to 1_500L)) { true }
            } catch (k: Killed) {
                killed = true
            }
            assertTrue("the run was cut off at $at", killed)
            holds(at, TestSupport.TYPED_OTHER, 900L)
        }
    }

    @Test
    fun anAdoptionThatRunsThroughCountsTheNewSeedFromWhatThePageProved() {
        oldSeedInUse()
        val p = Process()
        val c = p.candidates.add(TestSupport.TYPED_OTHER)
        assertNull(SeedActions.restoreSecrets(SeedActions.RestoreRequest(p.range(a, 0, 1000), c), p.env).error)
        assertEquals("{\"adopted\":true}", SeedActions.adopt(c, p.env, mapOf(a to 900L), mapOf(a to 1_000L)) { true }.text)
        val q = Process()
        assertEquals(900L, q.reserveStart(a))
        assertEquals(1_000L, q.counters.reach(a))
        assertEquals(SeedTag.of(NUT13.seed(TestSupport.TYPED_OTHER)), q.counters.seedTag())
    }

    @Test
    fun aWipeCutOffAtAnyStepLeavesOneSeedWithItsOwnCounters() {
        for (at in listOf(SeedActions.STEP_DELETED, CounterStore.STEP_REACH_DROPPED, CounterStore.STEP_COUNTERS_MOVED,
            CounterStore.STEP_INDEX_MOVED, SeedActions.STEP_WRITTEN, SeedActions.STEP_MARKED)) {
            dir.deleteRecursively(); dir.mkdirs(); keys.key = null; deviceKeys.key = null
            oldSeedInUse()
            val p = Process(killAt = at)
            try {
                SeedActions.wipe(p.env)
            } catch (_: Killed) {
            }
            val q = Process()
            if (q.vault.seedForSecrets() == SeedVault.SecretsSeed.Absent) {
                // cut off with no seed: the page makes one (seedCreate), which starts from nothing
                assertEquals("{\"created\":true}", SeedActions.create(q.env).text)
            }
            holds(at, TestSupport.MADE, null)
        }
    }

    // MARK: the seed file itself

    @Test
    fun filesFromAnOlderBuildWithNoSeedFileAreTheSavedSeedsAndAreNamedSoAtTheFirstUse() {
        val p = Process()
        assertNull(p.vault.write(TestSupport.SAVED))
        p.counters.raise(mapOf(a to 77L))
        File(dir, CounterStore.SEED_FILE_NAME).delete()
        val q = Process()
        assertEquals(77L, q.reserveStart(a))
        assertEquals(SeedTag.of(NUT13.seed(TestSupport.SAVED)), q.counters.seedTag())
    }

    @Test
    fun aSeedFileThatCannotBeReadStopsEveryCounterAsAnUnreadableCounterFileDoes() {
        oldSeedInUse()
        File(dir, CounterStore.SEED_FILE_NAME).writeText("{\"seed\":5}")
        val q = Process()
        assertEquals("the counters could not be read", SeedActions.counterReserve(q.range(a, 0, 1), q.env).error)
        File(dir, CounterStore.SEED_FILE_NAME).writeText("not json")
        assertEquals("the counters could not be read", SeedActions.counterReserve(Process().range(a, 0, 1), Process().env).error)
    }

    @Test
    fun filesOfAnotherSeedThatCanBeNeitherSetAsideNorDeletedStopEveryCounter() {
        oldSeedInUse()
        File(dir, CounterStore.SEED_FILE_NAME).writeText("{\"seed\":\"0000000000000000\"}")
        val q = Process()
        q.counters.removeFile = { false }
        q.counters.renameFile = { _, _ -> false }
        assertEquals("the counters could not be saved", SeedActions.counterReserve(q.range(a, 0, 1), q.env).error)
        assertTrue("nothing moved", File(dir, CounterStore.FILE_NAME).exists())
    }

    @Test
    fun theTagIsNoSecretAndNotTheSeeds() {
        val seed = NUT13.seed(TestSupport.SAVED)
        val tag = SeedTag.of(seed)!!
        assertTrue(Regex("^[0-9a-f]{16}$").matches(tag))
        assertEquals("one derivation, shared with the store's file", io.islandbitcoin.foxy.webstore.StoreSeedTag.tag(seed), tag)
        assertFalse("not a prefix of the seed", seed.hex().startsWith(tag))
        assertNotEquals(tag, SeedTag.of(NUT13.seed(TestSupport.TYPED_OTHER)))
    }
}
