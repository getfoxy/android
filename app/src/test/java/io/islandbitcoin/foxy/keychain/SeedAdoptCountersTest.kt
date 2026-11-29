package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.TestSupport.ALIASES
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * seedAdopt with the page's proved counters and reach, and the saved seed's
 * restore window widened to the reach (iOS b19/money: 1a896855, f913e3e6,
 * 78f609a6, d80131c6; reviews R6, N8, W2, X1, X2), as
 * FoxyTests/SeedActionsTests.swift holds the Swift. Also iOS's set-aside
 * fallback in adopt (fbce6483): old counters that cannot be set aside are
 * deleted, and only when neither works is the adoption refused.
 */
class SeedAdoptCountersTest {
    private val dir = TestSupport.tempDir("seed-adopt-counters")
    private val keys = FakeKeys()
    private val vault = SeedVault(dir, keys, deviceKeys = FakeKeys(), gate = SeedVaultProtectionTest.FakeGate())
    private val candidates = SeedCandidates().also { c -> vault.onForget = { c.forgetAll(it) } }
    private val counters = CounterStore(dir)
    private val flags = Flags(dir)
    private val window = SeedMigrationWindow(flags)
    private var asideFails = false
    private val env = SeedEnvironment(
        savedSeed = { vault.seedForSecrets() },
        seedPresent = { vault.isThere() },
        write = { vault.write(it) },
        counters = counters,
        candidates = candidates,
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { window.isOpen },
        closeMigrationWindow = { window.close(it) },
        flags = flags,
        writeReplacing = { w, keep, confirm -> vault.write(w, replace = true, keepCandidate = keep, confirmReplace = confirm) },
        setCountersAside = { if (asideFails) throw CounterStore.Failure.Unwritable() else it.moveAside() },
    )
    private val v00 = TestSupport.V00
    private val v01 = TestSupport.V01

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun range(id: String, start: Long, count: Int) =
        SeedActions.CounterRequest(id.lowercase(), NUT13.keysetVersion(id)!!, start, count)

    @Suppress("UNCHECKED_CAST")
    private fun parsed(reply: SeedReply): Map<String, Any?> = Json.parse(reply.text!!) as Map<String, Any?>

    /** The saved words, walked as a candidate from 0 to 20,000 on ALIASES[0]. */
    private fun walked(): String {
        assertNull(vault.write(TestSupport.SAVED))
        val id = candidates.add(TestSupport.SAVED)
        for (start in 0 until 20_000L step 1_000) {
            assertNull(SeedActions.restoreSecrets(SeedActions.RestoreRequest(range(ALIASES[0], start, 1_000), id), env).error)
        }
        return id
    }

    // MARK: RestoreWindow (SeedActionsTests testAdoptedCountersFromThePageAreHeldToWhatWasServed, testThePagesCountersAreMergedBySlotAndCapped)

    @Test
    fun adoptedCountersFromThePageAreHeldToWhatWasServed() {
        assertEquals("a slot served to 20,000 is raised to what was proved, by its other id too",
            mapOf(ALIASES[1].lowercase() to 37L), RestoreWindow.adoptedCounters(mapOf(ALIASES[0] to 20_000L, v01 to 250L), mapOf(ALIASES[1] to 37L)))
        assertEquals("never past what was served", mapOf(v01 to 250L), RestoreWindow.adoptedCounters(mapOf(v01 to 250L), mapOf(v01 to 900L)))
        assertEquals("nothing for a keyset never served", emptyMap<String, Long>(), RestoreWindow.adoptedCounters(mapOf(v01 to 250L), mapOf(v00 to 40L)))
        assertEquals("and none where nothing was proved", emptyMap<String, Long>(), RestoreWindow.adoptedCounters(mapOf(v01 to 250L), emptyMap()))
        assertEquals("a proved 0 raises nothing", emptyMap<String, Long>(), RestoreWindow.adoptedCounters(mapOf(v01 to 250L), mapOf(v01 to 0L)))
        assertEquals("an id with no slot is left out", emptyMap<String, Long>(), RestoreWindow.adoptedCounters(mapOf("zz" to 250L), mapOf("zz" to 9L)))
    }

    @Test
    fun thePagesCountersAreMergedBySlotAndCapped() {
        assertEquals("one per slot, the highest", mapOf(ALIASES[1].lowercase() to 9L, v01 to 3L),
            RestoreWindow.countersBySlot(mapOf(ALIASES[0] to 5L, ALIASES[1] to 9L, v01 to 3L), 256))
        val many = (0 until 300).associate { "01" + "%064x".format(it) to (it + 1).toLong() }
        val capped = RestoreWindow.countersBySlot(many, 256)
        assertEquals(256, capped.size)
        assertEquals("the 256 highest are kept", 45L, capped.values.minOrNull())
        assertEquals("ids come back lowercased", mapOf(v01 to 3L), RestoreWindow.countersBySlot(mapOf(v01.uppercase() to 3L), 256))
        assertEquals("most 0 keeps nothing", emptyMap<String, Long>(), RestoreWindow.countersBySlot(mapOf(v01 to 3L), 0))
    }

    // MARK: adopt (SeedActionsTests)

    @Test
    fun adoptingWithThePagesCountersRaisesOnlyThose() {
        val id = walked()
        val reply = SeedActions.adopt(id, env, mapOf(ALIASES[0] to 37L)) { throw AssertionError("the saved words need no yes") }
        assertEquals(mapOf("adopted" to false, "same" to true), parsed(reply))
        assertEquals("not 19,000", 37L, counters.next(ALIASES[0]))
    }

    @Test
    fun adoptingWithoutThePagesCountersStillRaisesTo1000ShortOfTheServedEnd() {
        val id = walked()
        assertEquals(mapOf("adopted" to false, "same" to true), parsed(SeedActions.adopt(id, env) { true }))
        assertEquals("an older page that sends none: as before", 19_000L, counters.next(ALIASES[0]))
        assertEquals("and no reach", 0L, counters.reach(ALIASES[0]))
    }

    @Test
    fun theSavedSeedIsRestoredAsFarAsAdoptedWordsWereRead() {
        val id = walked()
        assertEquals(mapOf("adopted" to false, "same" to true),
            parsed(SeedActions.adopt(id, env, mapOf(ALIASES[0] to 900L), mapOf(ALIASES[0] to 20_000L)) { true }))
        assertEquals("the counter is the page's, not the walk's end", 900L, counters.next(ALIASES[0]))
        assertNull("the saved seed reads past the counter, as far as the words were read and 1000 more",
            SeedActions.restoreSecrets(SeedActions.RestoreRequest(range(ALIASES[1], 20_000, 100), null), env).error)
        assertEquals("outside the restore window",
            SeedActions.restoreSecrets(SeedActions.RestoreRequest(range(ALIASES[1], 21_000, 100), null), env).error)
        @Suppress("UNCHECKED_CAST")
        val reach = parsed(SeedActions.counterSnapshot(env))["reach"] as Map<String, Any?>
        assertEquals("by slot", mapOf(CounterRules.slot(ALIASES[0]) to 20_000.0), reach)
        assertTrue(parsed(SeedActions.counterSnapshot(env)).containsKey("counters"))
        counters.moveAside()
        assertEquals("a seed change drops it", 0L, counters.reach(ALIASES[0]))
        assertEquals("on the disk too", 0L, CounterStore(dir).reach(ALIASES[0]))
    }

    @Test
    fun servedWithNothingProvedRaisesNoReach() {
        val id = walked()
        assertEquals(mapOf("adopted" to false, "same" to true), parsed(SeedActions.adopt(id, env, mapOf(ALIASES[0] to 900L)) { true }))
        assertEquals(0L, counters.reach(ALIASES[0]))
        assertEquals("outside the restore window",
            SeedActions.restoreSecrets(SeedActions.RestoreRequest(range(ALIASES[1], 15_000, 100), null), env).error)
    }

    @Test
    fun aReachIsNeverPastWhatWasServed() {
        val id = walked()
        SeedActions.adopt(id, env, mapOf(ALIASES[0] to 900L), mapOf(ALIASES[0] to 1_000_000L, v01 to 5_000L)) { true }
        assertEquals("cut to the served end", 20_000L, counters.reach(ALIASES[0]))
        assertEquals("a keyset never walked has none", 0L, counters.reach(v01))
    }

    @Test
    fun aReachFileThatCannotBeDeletedIsEmptied() {
        counters.raiseReach(mapOf(ALIASES[0] to 5_000L))
        assertEquals(5_000L, counters.reach(ALIASES[0]))
        counters.removeFile = { false }
        counters.moveAside()
        assertEquals("the next launch reads no reach from the old seed", 0L, CounterStore(dir).reach(ALIASES[0]))
    }

    /** A reach file in the way of both its delete and its empty write: a directory with a file in it stands in. */
    private fun reachStuck() {
        counters.removeFile = { f -> if (f.name == CounterStore.REACH_FILE_NAME) false else f.delete() }
        val f = java.io.File(dir, CounterStore.REACH_FILE_NAME)
        f.delete()
        f.mkdir()
        java.io.File(f, "pin").writeText("x")
    }

    @Test
    fun aReachThatCanBeNeitherDeletedNorEmptiedStopsTheSetAside() {
        counters.reserve(v00, 0, 7)
        counters.raiseReach(mapOf(ALIASES[0] to 20_000L))
        reachStuck()
        assertEquals(CounterStore.Failure.Unwritable(), runCatching { counters.moveAside() }.exceptionOrNull())
        assertFalse("and discard says so", counters.discard())
    }

    @Test
    fun aReachThatCanBeNeitherDeletedNorEmptiedButMovesIsParkedAndTheAdoptionGoesThrough() {
        assertNull(vault.write(TestSupport.SAVED))
        counters.reserve(v00, 0, 5_000)
        counters.raiseReach(mapOf(ALIASES[0] to 20_000L))
        val id = candidates.add(TestSupport.TYPED_OTHER)
        reachStuck()
        // review F (iOS 2dd2b216): the reach is moved out of the way before the write, so it cannot stop the set-aside
        assertEquals("{\"adopted\":true}", SeedActions.adopt(id, env) { true }.text)
        assertEquals("the old seed's reach never widens the new seed's restore window", 0L, CounterStore(dir).reach(ALIASES[0]))
    }

    @Test
    fun theReachIsRaisedOnlyAndCapped() {
        counters.raiseReach(mapOf(ALIASES[0] to 5_000L))
        counters.raiseReach(mapOf(ALIASES[2] to 4_000L))
        assertEquals("never lowered, by slot", 5_000L, counters.reach(ALIASES[3]))
        counters.raiseReach(mapOf(v00 to (1L shl 40)))
        assertEquals("cut to a 00 keyset's ceiling", 1L shl 31, counters.reach(v00))
        counters.raiseReach(mapOf(v01 to 0L, "nonsense" to 9L))
        assertEquals(0L, counters.reach(v01))
        val full = CounterStore(TestSupport.tempDir("reach-full"))
        full.raiseReach((0 until 300).associate { "01" + "%064x".format(it) to 10L })
        assertEquals("at most 256 slots", 256, full.reachAll().size)
        full.directory.deleteRecursively()
    }

    @Test
    fun anUnreadableReachFileWidensNothing() {
        java.io.File(dir, CounterStore.REACH_FILE_NAME).writeText("""{"00:1":"9000","x":true,"y":-1,"z":1.5,"w":1e16}""")
        assertTrue(CounterStore(dir).reachAll().isEmpty())
        java.io.File(dir, CounterStore.REACH_FILE_NAME).writeText("not json")
        assertTrue(CounterStore(dir).reachAll().isEmpty())
    }

    @Test
    fun aDifferentSeedRaisesTheNewCountersAndReachOnlyAfterTheOldOnesGo() {
        assertNull(vault.write(TestSupport.SAVED))
        counters.reserve(v00, 0, 7)
        counters.raiseReach(mapOf(v00 to 3_000L))
        val id = candidates.add(TestSupport.TYPED_OTHER)
        candidates.serve(id, v00, 0, 1000)
        candidates.serve(id, v00, 1000, 1000)
        assertEquals(mapOf("adopted" to true), parsed(SeedActions.adopt(id, env, mapOf(v00 to 120L), mapOf(v00 to 1_500L)) { true }))
        assertEquals("the page's counter", 120L, counters.next(v00))
        assertEquals("the new seed's reach, the old one's gone", 1_500L, counters.reach(v00))
    }

    // MARK: the set-aside fallback (iOS fbce6483)

    @Test
    fun oldCountersThatCannotBeSetAsideAreDeleted() {
        assertNull(vault.write(TestSupport.SAVED))
        counters.reserve(v00, 0, 5_000)
        val id = candidates.add(TestSupport.TYPED_OTHER)
        asideFails = true
        assertEquals(mapOf("adopted" to true), parsed(SeedActions.adopt(id, env) { true }))
        assertEquals("the old seed's 5,000 does not count on under the new one", 0L, counters.next(v00))
        assertFalse(java.io.File(dir, CounterStore.FILE_NAME).exists() && CounterStore(dir).next(v00) == 5_000L)
    }

    @Test
    fun oldCountersThatCanBeNeitherSetAsideNorDeletedRefuse() {
        assertNull(vault.write(TestSupport.SAVED))
        counters.reserve(v00, 0, 5_000)
        val id = candidates.add(TestSupport.TYPED_OTHER)
        asideFails = true
        counters.removeFile = { false }
        assertEquals("the seed was replaced, but its old counters could be neither set aside nor deleted",
            SeedActions.adopt(id, env) { true }.error)
    }
}
