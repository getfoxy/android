package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The group commit, the order of batches, and what a page load is given (StoreWriter, BatchOrder). */
class StoreWriterTest {
    private lateinit var root: File
    private lateinit var folder: File
    private lateinit var store: NativeStore
    private lateinit var w: StoreWriter

    /** `read` on the writer's thread, whose times are its own (STR-H14). */
    private fun <T> onWriter(read: () -> T): T {
        val box = java.util.concurrent.atomic.AtomicReference<T>()
        val done = CountDownLatch(1)
        w.onThread { box.set(read()); done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return box.get()
    }

    /** iOS b07b65eb (STR-H14): the commit times are read on the writer's thread only. */
    @Test
    fun theWritersTimesAreReadOnItsThreadOnly() {
        w.put(batch(1, 1, "foxy.a" to "1"))
        w.settle()
        assertEquals(1, onWriter { w.commitTimes.size })
        val refused = try { w.commitTimes; false } catch (_: AssertionError) { true }
        assertTrue("read off the writer's thread is refused", refused)
    }

    @Before
    fun setUp() {
        FakeDisk.reset()
        root = TestSupport.tempDir("writer")
        folder = File(root, NativeStore.FOLDER_NAME)
        store = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store
        w = StoreWriter(store)
    }

    @After
    fun tearDown() {
        w.shutdown()
        FakeDisk.reset()
        root.deleteRecursively()
    }

    private fun batch(gen: Int, seq: Int, vararg ops: Pair<String, String?>) = StoreWriter.Batch(gen, seq, ops.map { listOf(it.first, it.second) })

    private fun rows(): Map<String, String> {
        var out: Map<String, String> = emptyMap()
        w.onThread { out = it.readAll().toMap() }
        w.settle()
        return out
    }

    @Test
    fun theWriterCommitsBatchesInOrderAsOneGroupWithTheLastValueOfEachKey() {
        val told = CopyOnWriteArrayList<Map<Int, Int>>()
        w.committed = { told.add(it) }
        val gate = CountDownLatch(1)
        w.onThread { gate.await(5, TimeUnit.SECONDS) }      // the thread busy: the batches wait as one group
        w.put(batch(1, 1, "foxy.a" to "1", "foxy.b" to "1"))
        w.put(batch(1, 2, "foxy.a" to "2", "foxy.c" to "1"))
        w.put(batch(1, 3, "foxy.b" to null))
        gate.countDown()
        w.settle()
        assertEquals(mapOf("foxy.a" to "2", "foxy.c" to "1"), rows())
        assertEquals(listOf(mapOf(1 to 3)), told.toList())
        assertEquals(1, onWriter { w.commitTimes.size })
    }

    @Test
    fun collapseKeepsTheLastValueInTheOrderFirstSeenAndRefusesWhatIsNotAPair() {
        val c = StoreWriter.collapse(listOf(batch(1, 1, "b" to "1", "a" to "1"), batch(1, 2, "b" to null, "c" to "2")))
        assertEquals(listOf("b" to null, "a" to "1", "c" to "2"), c.map { it.key to it.value })
        for (bad in listOf<List<Any?>>(listOf(listOf("k")), listOf(listOf(1, "v")), listOf(listOf("k", 3.0)), listOf("k"), listOf(listOf("\uDC00", "v")))) {
            try {
                StoreWriter.collapse(listOf(StoreWriter.Batch(1, 1, bad)))
                throw AssertionError("taken: $bad")
            } catch (e: NativeStore.PutError.Shape) {
                assertTrue(e.isBroken)
            }
        }
    }

    /** A prefix, never a mixture: after any number of batches, the file holds exactly the first N whole. */
    @Test
    fun whatIsOnDiskIsAlwaysAPrefixOfBatches() {
        val images = CopyOnWriteArrayList<ByteArray>()
        FakeDisk.afterCommit = { images.add(it.readBytes()) }
        for (i in 1..60) w.put(batch(1, i, "foxy.last" to "$i", "foxy.n$i" to "x", "foxy.n${i - 1}" to if (i % 3 == 0) null else "x"))
        w.settle()
        assertTrue(images.isNotEmpty())
        for (image in images) {
            val st = FakeDisk.read(image)!!
            val names = st.kv.values.map { String(it.key) }.toSet()
            val n = String(st.kv.values.first { String(it.key) == "foxy.last" }.value).toInt()
            for (i in 1..60) {
                val want = i <= n && !(i + 1 <= n && (i + 1) % 3 == 0)
                assertEquals("batch $n, key n$i", want, "foxy.n$i" in names)
            }
        }
    }

    @Test
    fun aCommitThatMayPassIsKeptAndTriedAgainInOrder() {
        w.retryAfterMs = 50
        val failures = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val committed = CopyOnWriteArrayList<Map<Int, Int>>()
        w.failed = { e, retrying -> failures.add(e.message!! to retrying) }
        w.committed = { committed.add(it) }
        FakeDisk.refuseWrites.add(NativeStore.file(folder).path)
        w.put(batch(1, 1, "foxy.a" to "1"))
        w.settle()
        w.put(batch(1, 2, "foxy.a" to "2", "foxy.b" to "1"))
        w.settle()
        assertTrue(failures.isNotEmpty())
        assertTrue(failures.all { it.second })
        assertTrue(committed.isEmpty())
        // while it is stalled, a page load is given the durable rows and the batches received
        val seen = CountDownLatch(1)
        var view: List<Pair<String, String>>? = null
        w.view { view = it.getOrNull(); seen.countDown() }
        seen.await(5, TimeUnit.SECONDS)
        assertEquals(listOf("foxy.a" to "2", "foxy.b" to "1"), view)
        FakeDisk.refuseWrites.clear()
        val deadline = System.currentTimeMillis() + 5_000
        while (committed.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(listOf(mapOf(1 to 2)), committed.toList())
        assertEquals(mapOf("foxy.a" to "2", "foxy.b" to "1"), rows())
    }

    @Test
    fun aBatchThatCanNeverBeWrittenStopsTheWriter() {
        val failures = CopyOnWriteArrayList<Boolean>()
        w.failed = { _, retrying -> failures.add(retrying) }
        w.put(StoreWriter.Batch(1, 1, listOf(listOf("foxy.a", 7.0))))
        w.settle()
        w.put(batch(1, 2, "foxy.b" to "1"))
        w.settle()
        assertEquals(listOf(false), failures.toList())
        assertTrue("nothing is taken after a broken batch", rows().isEmpty())
        w.resume()
        w.put(batch(2, 1, "foxy.c" to "1"))
        w.settle()
        assertEquals(mapOf("foxy.c" to "1"), rows())
    }

    @Test
    fun theStoreScriptInModeOneIsMadeAtOnceWhileTheThreadIsBusy() {
        val gate = CountDownLatch(1)
        w.onThread { gate.await(5, TimeUnit.SECONDS) }
        var made: ByteArray? = null
        val make = w.storeScriptMaker(1, 3, offered = false, report = listOf("{}"))
        make { made = it }
        assertNotNull("mode 1 waits for nothing", made)
        assertFalse(String(made!!).contains("\"data\""))
        gate.countDown()
    }

    @Test
    fun theStoreScriptInModeTwoIsTheDurableRowsAndTheBatchesReceived() {
        w.put(batch(1, 1, "foxy.a" to "1", "foxy.b" to "x"))
        w.settle()
        val gate = CountDownLatch(1)
        w.onThread { gate.await(5, TimeUnit.SECONDS) }
        w.put(batch(1, 2, "foxy.b" to null, "foxy.c" to "2"))
        val done = CountDownLatch(1)
        var made: ByteArray? = null
        val make = w.storeScriptMaker(2, 1, offered = false, report = emptyList())
        make { made = it; done.countDown() }
        gate.countDown()
        done.await(5, TimeUnit.SECONDS)
        val text = String(made!!)
        assertTrue(text, text.contains("\"data\":[[\"foxy.a\",\"1\"],[\"foxy.c\",\"2\"]]"))
    }

    /** PERF-APP-17: past the size that folds the log at once, a held action still comes first. */
    @Test
    fun aLogPastTheSizeIsNotFoldedInFrontOfAHeldAction() {
        w.foldAtOnceBytes = 1
        w.foldIdleMs = 30
        w.foldEveryMs = 30
        w.setHolding(true)
        w.put(batch(1, 1, "foxy.a" to "1"))
        w.settle()
        Thread.sleep(150)
        w.settle()
        assertEquals("folded in front of a held action", 0, onWriter { w.checkpointTimes.size })
        w.setHolding(false)
        w.put(batch(1, 2, "foxy.b" to "2"))
        val deadline = System.currentTimeMillis() + 3_000
        while (onWriter { w.checkpointTimes.isEmpty() } && System.currentTimeMillis() < deadline) { Thread.sleep(20); w.settle() }
        assertTrue("never folded once nothing was held", onWriter { w.checkpointTimes.isNotEmpty() })
    }

    @Test
    fun theLogIsNeverFoldedWhileAnActionIsHeldAndIsWhenIdle() {
        w.foldIdleMs = 30
        w.foldEveryMs = 30
        w.setHolding(true)
        w.put(batch(1, 1, "foxy.a" to "1"))
        w.settle()
        Thread.sleep(150)
        w.settle()
        assertEquals("never folded while something is held", 0, onWriter { w.checkpointTimes.size })
        w.setHolding(false)
        val deadline = System.currentTimeMillis() + 3_000
        while (onWriter { w.checkpointTimes.isEmpty() } && System.currentTimeMillis() < deadline) { Thread.sleep(20); w.settle() }
        assertEquals(1, onWriter { w.checkpointTimes.size })
    }

    /** Audit 2026-11-23: each put during a failing disk started a retry chain of its own; one waits at a time now. */
    @Test
    fun oneRetryWaitsAtATimeHoweverManyPutsCome() {
        w.retryAfterMs = 300
        val failures = java.util.concurrent.atomic.AtomicInteger()
        w.failed = { _, _ -> failures.incrementAndGet() }
        FakeDisk.refuseWrites.add(NativeStore.file(folder).path)
        for (i in 1..10) {
            w.put(batch(1, i, "foxy.a" to "$i"))
            w.settle()
        }
        val afterPuts = failures.get()
        Thread.sleep(1_000)
        w.settle()
        val retries = failures.get() - afterPuts
        assertTrue("one chain, about every 300 ms: $retries", retries in 1..5)
        // the retry still waiting takes nothing once stopped (a delayed task outlives the executor's shutdown)
        w.stop()
        w.settle()
        FakeDisk.refuseWrites.clear()
    }

    @Test
    fun putAwayFoldsOnlyWhenNothingIsCarried() {
        val answers = CopyOnWriteArrayList<Boolean>()
        w.putAway { answers.add(it) }
        w.settle()
        w.retryAfterMs = 60_000
        FakeDisk.refuseWrites.add(NativeStore.file(folder).path)
        w.put(batch(1, 1, "foxy.a" to "1"))
        w.settle()
        w.putAway { answers.add(it) }
        w.settle()
        assertEquals(listOf(true, false), answers.toList())
    }

    // which batches are taken

    @Test
    fun aBatchIsTakenOnlyAsTheNextOfTheCurrentPage() {
        val o = BatchOrder()
        assertEquals(1, o.newPage())
        assertTrue(o.put(1, 1) is BatchOrder.Put.Accept)
        assertTrue(o.put(1, 2) is BatchOrder.Put.Accept)
        val gap = o.put(1, 4)
        assertTrue(gap is BatchOrder.Put.Broken)
        assertEquals("batch 4 arrived after 2", (gap as BatchOrder.Put.Broken).why)
        assertTrue("nothing of a broken page is taken again", o.put(1, 3) is BatchOrder.Put.Ignored)
        assertEquals(2, o.newPage())
        assertTrue("an older page's batch is ignored", o.put(1, 3) is BatchOrder.Put.Stale)
        assertTrue(o.put(2, 1) is BatchOrder.Put.Accept)
        assertTrue("a page this store never started", o.put(5, 1) is BatchOrder.Put.Broken)
        o.newPage()
        assertTrue("a repeated batch breaks it too", o.put(3, 1) is BatchOrder.Put.Accept && o.put(3, 1) is BatchOrder.Put.Broken)
    }
}
