package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The store on the bridge (StoreLink): the gate, a real StoreWriter over the
 * stand-in database, the page's pushes and the clock, with a thread of the
 * test's own standing for the main thread. Ported from the link tests of
 * FoxyTests/StoreGateTests.swift.
 */
class StoreLinkTest {
    private lateinit var root: File
    private lateinit var folder: File
    private lateinit var store: NativeStore
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
    private val writers = ArrayList<StoreWriter>()

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("link")
        folder = File(root, NativeStore.FOLDER_NAME)
        store = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
    }

    @After
    fun tearDown() {
        writers.forEach { it.shutdown() }
        mainThread.shutdownNow()
        store.close()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    /** Runs `work` on the stand-in main thread and waits for it. */
    private fun <T> onMain(work: () -> T): T = mainThread.submit(work).get(10, TimeUnit.SECONDS)

    private fun writer(over: NativeStore = store): StoreWriter = StoreWriter(over).also {
        it.callbacks = java.util.concurrent.Executor { r -> mainThread.execute(r) }
        writers.add(it)
    }

    private fun until(seconds: Long = 5, done: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000
        while (!onMain(done)) {
            if (System.nanoTime() > end) fail("never happened")
            Thread.sleep(5)
        }
    }

    private fun batch(gen: Int, seq: Int, vararg ops: Pair<String, String?>): Map<String, Any?> =
        mapOf("action" to "storePut", "id" to "s$gen.$seq", "gen" to gen.toDouble(), "seq" to seq.toDouble(), "ops" to ops.map { listOf(it.first, it.second) })

    /** Holds the writer's thread until the latch opens: the commit cannot land yet. */
    private fun hold(w: StoreWriter): CountDownLatch = CountDownLatch(1).also { gate -> w.onThread { gate.await(10, TimeUnit.SECONDS) } }

    private fun rows(w: StoreWriter): Map<String, String> {
        var out: Map<String, String> = emptyMap()
        w.onThread { out = it.readAll().toMap() }
        w.settle()
        return out
    }

    @Test
    fun theLinkHoldsAnActionUntilItsWriteIsOnDisk() {
        val w = writer()
        val page = CopyOnWriteArrayList<String>()
        val link = onMain { StoreLink(StoreGate.Mode.TWO, w, { page.add(it) }) }
        val gen = onMain { link.newPage() }
        val held = hold(w)
        var ran = false
        onMain {
            link.storePut(batch(gen, 1, "foxy.cashu.swaps" to "[1]"))
            link.arrive("mintRequest", "a", mapOf("w" to 1.0, "wg" to gen.toDouble()), { ran = true }, { fail("refused") })
        }
        assertFalse("the action ran before its write was durable", onMain { ran })
        assertEquals(listOf("mintRequest"), onMain { link.gate.heldNames })
        held.countDown()
        until { ran }
        assertTrue(page.contains("window.FoxyStore && FoxyStore._durable($gen, 1)"))
        assertEquals(mapOf("foxy.cashu.swaps" to "[1]"), rows(w))
    }

    @Test
    fun modeOneRunsAtOnceAndMeasures() {
        val w = writer()
        val link = onMain { StoreLink(StoreGate.Mode.ONE, w, {}) }
        val gen = onMain { link.newPage() }
        val held = hold(w)
        var ran = false
        onMain {
            link.storePut(batch(gen, 1, "k" to "v"))
            link.arrive("mintRequest", "a", mapOf("w" to 1.0, "wg" to gen.toDouble()), { ran = true }, { fail("refused") })
        }
        assertTrue("mode 1 held an action", onMain { ran })
        held.countDown()
        until { link.gate.stats["mintRequest"]?.count == 1 }
        assertEquals(1, onMain { link.measures() }.let { ((it["holds"] as Map<*, *>)["mintRequest"] as Map<*, *>)["n"] })
    }

    /** A failed commit that may pass is a stall: the held action is refused, nothing is lost, and once a commit lands sending is allowed again. */
    @Test
    fun aFailedCommitStallsAndRecovers() {
        val w = writer()
        w.retryAfterMs = 50
        var failures = 1
        w.fault = { if (failures > 0) { failures -= 1; NativeStore.PutError.Sqlite(StoreFailure.FULL, "database or disk is full") } else null }
        val page = CopyOnWriteArrayList<String>()
        val link = onMain { StoreLink(StoreGate.Mode.TWO, w, { page.add(it) }) }
        val gen = onMain { link.newPage() }
        var refused = false
        onMain {
            link.storePut(batch(gen, 1, "foxy.flashcard.taken" to "[signed]"))
            link.arrive("mintRequest", "a", mapOf("w" to 1.0, "wg" to gen.toDouble()), { fail("sent while the write was not on disk") }, { refused = true })
        }
        until { refused }
        assertTrue(page.any { it.contains("FoxyStore._stalled($gen, true)") })
        until { page.contains("window.FoxyStore && FoxyStore._durable($gen, 1)") }
        assertNull(onMain { link.gate.down })
        assertTrue(page.any { it.contains("FoxyStore._stalled($gen, false)") })
        assertEquals("the stalled batch was kept and landed", mapOf("foxy.flashcard.taken" to "[signed]"), rows(w))
        var ran = false
        onMain { link.arrive("mintRequest", "b", mapOf("w" to 1.0, "wg" to gen.toDouble()), { ran = true }, { fail("refused after the commit") }) }
        assertTrue(ran)
    }

    /**
     * A page loaded again while the store is stalled: the new page is told of it
     * as it loads (its `.store.js` says so), and the first commit to land lifts
     * it and is told to the new page, whichever page's batches it carried.
     */
    @Test
    fun aPageLoadedAgainWhileStalledIsToldAndTheStallEndsWithTheFirstCommit() {
        for (diskStaysFull in listOf(false, true)) {
            val own = (NativeStore.open(File(root, if (diskStaysFull) "full" else "room"), FakeDisk.OPENER) as NativeStore.Opened.Good).store
            val w = writer(own)
            w.retryAfterMs = 50
            val stillFull = java.util.concurrent.atomic.AtomicBoolean(true)
            w.fault = { if (stillFull.get()) NativeStore.PutError.Sqlite(StoreFailure.FULL, "database or disk is full") else null }
            val page = CopyOnWriteArrayList<String>()
            val link = onMain { StoreLink(StoreGate.Mode.TWO, w, { page.add(it) }) }
            val gen1 = onMain { link.newPage() }
            var refused = false
            onMain {
                link.storePut(batch(gen1, 1, "foxy.cashu.swaps" to "[1]"))
                link.arrive("mintRequest", "a", mapOf("w" to 1.0, "wg" to gen1.toDouble()), { fail("sent before its write was on disk") }, { refused = true })
            }
            until { refused }
            assertTrue(link.stalledNow)

            // the page is loaded again: its store script says the store is stalled
            onMain { link.pageGone() }
            val gen2 = onMain { link.newPage() }
            val told = page.size
            val made = CountDownLatch(1)
            var script: ByteArray? = null
            w.storeScriptMaker(2, gen2, false, emptyList()) { link.stalledNow }.invoke { script = it; made.countDown() }
            assertTrue(made.await(5, TimeUnit.SECONDS))
            val text = String(script!!, Charsets.US_ASCII)
            assertTrue("the new page's store script does not say the store is stalled: ${text.take(120)}",
                text.contains("\"gen\":$gen2") && text.contains("\"stalled\":true"))

            if (!diskStaysFull) {
                stillFull.set(false)
                until { link.gate.down == null }
                assertTrue("the new page was not told the stall ended", page.drop(told).any { it.contains("FoxyStore._stalled($gen2, false)") })
                assertFalse(link.stalledNow)
                var ran = false
                onMain { link.arrive("mintRequest", "b", mapOf("w" to 0.0, "wg" to gen2.toDouble()), { ran = true }, { fail("refused after a commit landed") }) }
                assertTrue("a send with nothing of its own unwritten was not run once the store could save", ran)
            } else {
                var refused2 = false
                onMain {
                    link.storePut(batch(gen2, 1, "foxy.cashu.pending" to "[]"))
                    link.arrive("mintRequest", "c", mapOf("w" to 1.0, "wg" to gen2.toDouble()), { fail("sent while stalled") }, { refused2 = true })
                }
                until { refused2 }
                stillFull.set(false)
                until { link.gate.down == null && page.contains("window.FoxyStore && FoxyStore._durable($gen2, 1)") }
                assertTrue(page.drop(told).any { it.contains("FoxyStore._stalled($gen2, false)") })
                assertEquals(2, rows(w).size)
            }
            w.stop()
            w.settle()
            w.onThread { it.close() }
            w.settle()
        }
    }

    /**
     * A gated action of a page that is no longer the one loaded is refused as it arrives, never held: its batches
     * are no longer taken, and it must never run on the next page's commits.
     */
    @Test
    fun anActionOfAnEarlierPageNeverRunsOnTheNextPagesCommits() {
        val w = writer()
        val link = onMain { StoreLink(StoreGate.Mode.TWO, w, {}) }
        val gen1 = onMain { link.newPage() }
        val held = hold(w)
        onMain { link.storePut(batch(gen1, 1, "foxy.cashu.swaps" to "[1]")) }
        // the page goes before its write is on disk, and the next one loads
        onMain { link.pageGone() }
        val gen2 = onMain { link.newPage() }
        var refused = false
        onMain {
            link.arrive("mintRequest", "old", mapOf("w" to 1.0, "wg" to gen1.toDouble()), { fail("an earlier page's send ran") }, { refused = true })
        }
        assertTrue("refused as it arrived", onMain { refused })
        assertEquals(0, onMain { link.gate.heldCount })
        var ran = false
        onMain {
            link.storePut(batch(gen2, 1, "foxy.cashu.pending" to "[]"))
            link.arrive("mintRequest", "new", mapOf("w" to 1.0, "wg" to gen2.toDouble()), { ran = true }, { fail("refused") })
        }
        held.countDown()
        until { ran }
    }

    /** A batch past a ceiling is broken: refused whole, and the page told. */
    @Test
    fun aBatchPastACeilingIsBroken() {
        val w = writer()
        val page = CopyOnWriteArrayList<String>()
        var broken: String? = null
        val link = onMain { StoreLink(StoreGate.Mode.THREE, w, { page.add(it) }).also { it.onBroken = { why -> broken = why } } }
        val gen = onMain { link.newPage() }
        val big = "x".repeat(NativeStore.VALUE_CEILING + 1)
        var refused = false
        onMain {
            link.storePut(batch(gen, 1, "k" to big))
            link.arrive("tapSend", "a", mapOf("w" to 1.0, "wg" to gen.toDouble()), { fail("sent") }, { refused = true })
        }
        until { refused }
        assertTrue(page.any { it.startsWith("window.FoxyStore && FoxyStore._down($gen, ") })
        assertTrue(rows(w).isEmpty())
        assertTrue(onMain { link.gate.down } is StoreGate.Down.Broken)
        assertNotNull("the host is told, to load the page again from the file", broken)
    }

    @Test
    fun aBatchThatCannotBeReadIsBroken() {
        val link = StoreLink(StoreGate.Mode.TWO, null, {})
        val gen = link.newPage().toDouble()
        for (bad in listOf(
            mapOf("gen" to gen, "seq" to 1.0),
            mapOf("gen" to gen, "seq" to 1.0, "ops" to listOf(listOf("k"))),
            mapOf("gen" to gen, "seq" to 1.0, "ops" to listOf(listOf("k", 5.0))),
            mapOf("gen" to gen, "seq" to 1.5, "ops" to emptyList<Any>()),
            mapOf("gen" to "1", "seq" to 1.0, "ops" to emptyList<Any>()),
        )) {
            assertNull("$bad", StoreLink.storeBatch(bad))
        }
        assertNotNull(StoreLink.storeBatch(mapOf("gen" to gen, "seq" to 1.0, "ops" to listOf(listOf("k", null), listOf("j", "v")))))
        link.storePut(mapOf("gen" to gen, "seq" to 1.0, "ops" to listOf(listOf("k"))))
        assertTrue("a batch that could not be read did not break the store", link.gate.down is StoreGate.Down.Broken)
    }

    /** The deadline is the page's: a held action never outlives it. */
    @Test
    fun theClockRefusesAtThePagesDeadline() {
        val link = StoreLink(StoreGate.Mode.TWO, null, {})
        var t = 1_000_000.0
        link.now = { t }
        val gen = link.newPage()
        link.storePut(batch(gen, 1, "k" to "v"))
        var refused = false
        link.arrive("inboxAnswer", "a", mapOf("w" to 1.0, "wg" to gen.toDouble(), "dl" to t + 5000), { fail("ran") }, { refused = true })
        t += 4400; link.tick()
        assertFalse(refused)
        t += 100; link.tick()
        assertTrue(refused)
    }

    /** No commit for 10 s is a stall, in mode 2; in mode 1 it only stops the copying. */
    @Test
    fun tenSecondsWithNoCommitIsAStall() {
        for (mode in listOf(StoreGate.Mode.ONE, StoreGate.Mode.TWO)) {
            val page = ArrayList<String>()
            val link = StoreLink(mode, null, { page.add(it) })
            var t = 0.0
            link.now = { t }
            val gen = link.newPage()
            link.storePut(batch(gen, 1, "k" to "v"))
            t = 9_999.0; link.tick()
            assertNull(link.gate.down)
            assertNull(link.gate.copyingStopped)
            t = 10_000.0; link.tick()
            if (mode == StoreGate.Mode.ONE) {
                assertNull(link.gate.down)
                assertNotNull(link.gate.copyingStopped)
                // the page object stops batching, once; the wallet is not told
                assertEquals(1, page.count { it.contains("FoxyStore._down($gen, ") })
            } else {
                assertTrue("not stalled", link.gate.down is StoreGate.Down.Stalled)
                assertTrue(page.contains(StoreLink.stalledScript(gen, true)))
            }
        }
    }

    /** The clock runs only while a batch or an action waits, on the timer the host gives. */
    @Test
    fun theClockBeatsOnlyWhileSomethingWaits() {
        val timers = ArrayList<Pair<Long, () -> Unit>>()
        val link = StoreLink(StoreGate.Mode.TWO, null, {}, {}) { ms, f -> timers.add(ms to f) }
        val gen = link.newPage()
        link.arrive("scan", "s", emptyMap(), {}, { fail() })
        assertTrue("nothing waits: no timer", timers.isEmpty())
        link.storePut(batch(gen, 1, "k" to "v"))
        assertEquals(listOf(StoreLink.TICK_MS), timers.map { it.first })
        link.storePut(batch(gen, 2, "k" to "w"))
        assertEquals("one timer at a time", 1, timers.size)
        timers.removeAt(0).second()
        assertEquals("still waiting: the clock beats again", 1, timers.size)
    }
}
