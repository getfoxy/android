package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The restore window's money rules against fixtures/money-vectors.json, written by iOS's own RestoreWindow and
 * CounterRules at the commit in core/PIN (tools/money-vectors/generate.sh, iOS b19/money): what seedAdopt raises the
 * counters and the reach to, the page's counters merged by slot and capped, and how far the saved seed may be
 * restored once the reach is taken into account. And fixtures/money-ties.json, copied unchanged from iOS's
 * tests/fixtures at the pin (tools/gen-money-ties.js, written to Android's rule, which iOS took in 46263506): where two
 * ids of one slot tie, the smaller id is kept, and at the 256 cap the highest values and then the smaller ids, the
 * same answer every time (iOS FoxyTests/MoneyVectorsTests.swift).
 */
@Suppress("UNCHECKED_CAST")
class MoneyVectorsTest {
    private val v = TestSupport.fixture("money-vectors.json") as Map<String, Any?>

    private fun map(pairs: Any?): Map<String, Long> =
        (pairs as List<List<Any?>>).associate { it[0] as String to (it[1] as Double).toLong() }

    private fun cases(name: String) = v[name] as List<Map<String, Any?>>

    @Test
    fun theSourceIsThePinnedCommit() {
        val pinned = TestSupport.core.resolve("PIN").readLines().first { it.startsWith("commit=") }.removePrefix("commit=")
        assertTrue(v["source"] as String, (v["source"] as String).endsWith(pinned))
        assertEquals(RestoreWindow.BEYOND, (v["beyond"] as Double).toLong())
    }

    @Test
    fun thePagesCountersAreMergedBySlotAsIosMergesThem() {
        val all = cases("countersBySlot")
        assertTrue(all.size > 300)
        for ((i, c) in all.withIndex()) {
            val most = (c["most"] as Double).toInt()
            assertEquals("case $i (most $most)", map(c["kept"]), RestoreWindow.countersBySlot(map(c["given"]), most))
        }
    }

    @Test
    fun whatSeedAdoptRaisesToIsWhatIosRaisesTo() {
        val all = cases("adoptedCounters")
        assertTrue(all.size >= 400)
        for ((i, c) in all.withIndex()) {
            val served = map(c["served"])
            assertEquals("case $i, with the page's proved counters", map(c["raisedTo"]), RestoreWindow.adoptedCounters(served, map(c["proved"])))
            assertEquals("case $i, without", map(c["withoutProved"]), RestoreWindow.adoptedCounters(served))
        }
    }

    @Test
    fun theSavedSeedsWindowReachesAsFarAsIosLetsIt() {
        val all = cases("window")
        assertTrue(all.size >= 1500)
        for ((i, c) in all.withIndex()) {
            val counter = (c["counter"] as Double).toLong()
            val reach = (c["reach"] as Double).toLong()
            val start = (c["start"] as Double).toLong()
            val count = (c["count"] as Double).toInt()
            assertEquals("case $i", c["allowed"], RestoreWindow.savedSeedAllowed(start, count, maxOf(counter, reach)))
            assertEquals("case $i (typed words)", c["candidateAllowed"], RestoreWindow.candidateAllowed(start, count, reach))
        }
    }

    private val ties = (TestSupport.fixture("money-ties.json") as Map<String, Any?>)["cases"] as List<Map<String, Any?>>

    @Test
    fun tiesAreSettledAsIosNowSettlesThem() {
        assertTrue(ties.size >= 20)
        for (c in ties) {
            val most = (c["most"] as Double).toInt()
            assertEquals(c["name"] as String, map(c["kept"]), RestoreWindow.countersBySlot(map(c["given"]), most))
        }
    }

    /** The review's case, many times over, with the pairs met in either order and maps of different kinds. */
    @Test
    fun aTieAtTheCapIsTheSameEveryTime() {
        val cap = ties.first { it["name"] == "tie at the 256 cap" }
        val pairs = cap["given"] as List<List<Any?>>
        val want = map(cap["kept"])
        assertEquals(256, want.size)
        assertEquals("the smaller of the two tied ids is kept, and its slot with it", 500L, want["0000000000001234"])
        val seen = HashSet<List<String>>()
        for (run in 0 until 200) {
            val given: MutableMap<String, Long> = if (run % 2 == 1) HashMap(run * 3 + 1) else LinkedHashMap()
            for (p in if (run % 3 == 0) pairs else pairs.reversed()) given[p[0] as String] = (p[1] as Double).toLong()
            val kept = RestoreWindow.countersBySlot(given, 256)
            seen.add(kept.keys.sorted())
            assertEquals("run $run", want, kept)
        }
        assertEquals(1, seen.size)
    }

    /** raiseReach at the 256-slot cap takes the new slots in id order (iOS MoneyVectorsTests, the reach case). */
    @Test
    fun theReachAtItsCapTakesTheSmallerIdEveryTime() {
        val root = java.nio.file.Files.createTempDirectory("money-reach").toFile()
        try {
            val full = HashMap<String, Long>()
            for (k in 0 until CounterRules.MOST_KEYSETS - 1) full["01" + "%064x".format(k)] = 100
            val small = "01" + "a".repeat(64)
            val big = "01" + "b".repeat(64)
            for (run in 0 until 60) {
                val dir = java.io.File(root, "$run").apply { mkdirs() }
                CounterStore(dir).raiseReach(full)
                val ends: MutableMap<String, Long> = if (run % 2 == 1) HashMap() else LinkedHashMap()
                if (run % 3 == 0) { ends[big] = 900; ends[small] = 900 } else { ends[small] = 900; ends[big] = 900 }
                for (k in 0 until run % 5) ends["01" + "c".repeat(60) + "%04x".format(k)] = 50
                CounterStore(dir).raiseReach(ends)
                val reach = CounterStore(dir).reachAll()
                assertEquals("run $run", CounterRules.MOST_KEYSETS, reach.size)
                assertEquals("run $run: the smaller id takes the last slot", 900L, reach[CounterRules.slot(small)])
                assertEquals("run $run", null, reach[CounterRules.slot(big)])
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
