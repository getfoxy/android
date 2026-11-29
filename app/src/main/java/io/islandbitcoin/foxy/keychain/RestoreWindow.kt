package io.islandbitcoin.foxy.keychain

/** How far restoreSecrets reaches (Foxy/Keychain/SeedCandidates.swift, RestoreWindow). */
object RestoreWindow {
    const val BEYOND: Long = 1000
    const val CANDIDATE_CAP: Long = 20_000

    /** The saved seed: the range ends at most 1000 past the keyset's next counter. */
    fun savedSeedAllowed(start: Long, count: Int, next: Long): Boolean {
        if (count <= 0 || start < 0) return false
        val end = Bytes.add(start, count.toLong()) ?: return false
        val limit = Bytes.add(next, BEYOND) ?: return true
        return end <= limit
    }

    /** What seedAdopt (P3) raises each counter to: 1000 short of the end served. */
    fun adoptedCounters(servedEnds: Map<String, Long>): Map<String, Long> =
        servedEnds.mapValues { if (it.value > BEYOND) it.value - BEYOND else 0 }

    /**
     * The page's counters for seedAdopt (RestoreWindow.countersBySlot, iOS b19/money 1a896855, review N8): one per
     * slot ([CounterRules.slot], the highest; an id with no slot is left out), and the `most` highest of those, by value
     * and then by id. More ids than the counter file holds keysets made the whole adoption refuse. Two ids of one slot
     * with the same value keep the smaller id (iOS keeps whichever its dictionary met first; both name the same slot).
     */
    fun countersBySlot(given: Map<String, Long>, most: Int): Map<String, Long> {
        val best = HashMap<String, Pair<String, Long>>()
        for ((id, n) in given) {
            val slot = CounterRules.slot(id) ?: continue
            val low = id.lowercase()
            val had = best[slot]
            if (had != null && (had.second > n || (had.second == n && had.first <= low))) continue
            best[slot] = low to n
        }
        val top = best.values.sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }).take(maxOf(0, most))
        return top.associate { it.first to it.second }
    }

    /**
     * What seedAdopt raises each counter to when the page sends the counters its scans proved (RestoreWindow
     * .adoptedCounters(_:proved:), iOS b19/money 78f609a6, review R6): each named keyset to that value, but never past
     * the end its slot was served (a page cannot name a counter the words were not walked to), and no keyset it does
     * not name. Raising every slot to its served end less 1000 let a mint that answered a restore with made-up
     * signatures push a counter to 19,000, past every later restore. The same for the reach (review X1).
     */
    fun adoptedCounters(servedEnds: Map<String, Long>, proved: Map<String, Long>): Map<String, Long> {
        val bySlot = HashMap<String, Long>()
        for ((id, end) in servedEnds) {
            val slot = CounterRules.slot(id) ?: continue
            bySlot[slot] = maxOf(bySlot[slot] ?: 0, end)
        }
        val out = HashMap<String, Long>()
        for ((id, value) in proved) {
            val slot = CounterRules.slot(id) ?: continue
            val end = bySlot[slot] ?: continue
            val to = minOf(value, end)
            if (to > 0) out[id.lowercase()] = maxOf(out[id.lowercase()] ?: 0, to)
        }
        return out
    }

    /** Typed words: from 0, each request no more than 1000 past the furthest served, none past 20,000. */
    fun candidateAllowed(start: Long, count: Int, servedEnd: Long): Boolean {
        if (count <= 0 || start < 0) return false
        val end = Bytes.add(start, count.toLong()) ?: return false
        return end <= CANDIDATE_CAP && start <= servedEnd + BEYOND
    }
}
