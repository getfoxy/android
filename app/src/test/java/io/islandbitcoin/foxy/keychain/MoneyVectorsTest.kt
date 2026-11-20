package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The restore window's money rules against fixtures/money-vectors.json, written by iOS's own RestoreWindow and
 * CounterRules at the commit in core/PIN (tools/money-vectors/generate.sh, iOS b19/money): what seedAdopt raises the
 * counters and the reach to, the page's counters merged by slot and capped, and how far the saved seed may be
 * restored once the reach is taken into account.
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
}
