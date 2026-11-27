package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * ERASE and the file (FOXY-HIGH-25). The seed's delete reaches the store inside seedWipe (StoreLaunch.erased), before the
 * page has removed a row: the page removes every `foxy.` key only once seedWipe has answered. The fold ERASE made then
 * came before the removals, and they stayed in the log until the next put-away. Now the log is folded whole after them.
 *
 * What ERASE leaves, as iOS's leaves it (its wipe path at build3/trunk d0deb8bb): the WebView's old store (the launch reads
 * it at every start for START EMPTY's on-chain records and for another build's writes), the card lists, the hosts allowed
 * and the last run's log lines are not removed by an ERASE on iOS either, and are not here.
 */
class StoreEraseTest {
    private lateinit var root: File
    private lateinit var folder: File
    private val notes = object : StoreLaunch.Notes {
        val m = HashMap<String, Any>()
        override fun int(key: String) = m[key] as? Int ?: 0
        override fun string(key: String) = m[key] as? String
        override fun put(key: String, value: Int) { m[key] = value }
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
    private val link = StoreSeedLink(
        against = { t -> if (t.isNullOrEmpty()) "none" else if (t == TAG) "same" else "different" },
        known = { TAG },
    )
    private var current: StoreLaunch? = null

    companion object {
        const val TAG = "00112233aabbccdd"
        const val PILE = "foxy.cashu.proofs.https://mint.example.com"
    }

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("erase")
        folder = File(root, NativeStore.FOLDER_NAME)
    }

    @After
    fun tearDown() {
        current?.closeForSession()
        StoreLaunch.settleOpens()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun batch(seq: Int, vararg ops: Pair<String, String?>) = StoreWriter.Batch(1, seq, ops.map { listOf(it.first, it.second) })

    @Test
    fun theLogIsFoldedWholeAfterThePagesRemovalsNotOnlyBeforeThem() {
        val old = FakeOldStore("foxy.schema" to "7", PILE to "[{\"secret\":\"s1\",\"amount\":8}]", "foxy.cashu.log" to "[]")
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, StoreStages.BUILD, "test", nativeOnly = true)
        current = l
        l.begin()
        assertTrue(l.afterCheck(old) is StoreLaunch.Outcome.Load)
        val w = l.writer!!
        w.foldIdleMs = 20
        w.put(batch(1, "foxy.mint" to "https://mint.example.com"))
        w.settle()
        // ERASE: the seed deleted (seedWipe), then the page removes every foxy. key it holds
        l.erased()
        w.settle()
        FakeDisk.events.clear()
        w.put(batch(2, PILE to null, "foxy.cashu.log" to null, "foxy.mint" to null, "foxy.schema" to null))
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            w.settle()
            if (FakeDisk.events.contains("fold whole")) break
            Thread.sleep(20)
        }
        val events = FakeDisk.events.toList()
        val lastCommit = events.lastIndexOf("commit")
        assertTrue("the removals committed: $events", lastCommit >= 0)
        assertTrue("the log folded whole after the page's removals: $events", events.subList(lastCommit, events.size).contains("fold whole"))
        assertEquals("and the rows are gone", emptyMap<String, String>(), run {
            var rows: Map<String, String> = emptyMap()
            w.onThread { rows = it.readAll().toMap() }
            w.settle()
            rows
        })
    }

    @Test
    fun aCommitWithNoRemovalIsNotTheErase() {
        val old = FakeOldStore("foxy.schema" to "7", PILE to "[]")
        val l = StoreLaunch(folder, FakeDisk.OPENER, notes, link, true, StoreStages.BUILD, "test", nativeOnly = true)
        current = l
        l.begin()
        assertTrue(l.afterCheck(old) is StoreLaunch.Outcome.Load)
        val w = l.writer!!
        w.foldIdleMs = 20
        w.foldEveryMs = 60_000
        l.erased()
        w.settle()
        FakeDisk.events.clear()
        // a batch the page posted before seedWipe answered, committed after: no row removed, so nothing is folded whole yet
        w.put(batch(1, "foxy.mint" to "https://mint.example.com"))
        Thread.sleep(150)
        w.settle()
        assertTrue("folded whole before the removals: ${FakeDisk.events}", !FakeDisk.events.contains("fold whole"))
    }
}
