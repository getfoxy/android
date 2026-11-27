package io.islandbitcoin.foxy.webstore

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The store's one thread and the group commit (Foxy/WebStore/NativeStore.swift, StoreWriter).
 *
 * Batches arrive in the order the page made them. Every batch waiting when the
 * thread gets to them is applied in that order inside one transaction, with
 * only the last value of each key written (the group is atomic, so the earlier
 * ones are never on disk), and committed. After any kill the file holds the
 * first N batches whole.
 *
 * A commit that fails in a way that may pass (no room, an I/O error) keeps
 * every batch it had, in order, and tries again every [retryAfterMs]; one that
 * fails for good (a batch past a ceiling, a key with no UTF-8 form, a damaged
 * file) stops the writer. Either is told through [failed].
 */
class StoreWriter(private val store: NativeStore) {

    /** One batch as the page posted it: `ops` is `[[key, value or null], …]`, not yet checked. */
    class Batch(val gen: Int, val seq: Int, val ops: List<Any?>)

    private val thread: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "foxy-store").also { it.isDaemon = true }
    }
    @Volatile private var storeThread: Thread? = null

    private val lock = Object()
    private var arriving = ArrayList<Batch>()
    private var drainScheduled = false
    /** On the thread: batches of a failed commit, tried again first. */
    private var carried: List<Batch> = emptyList()
    private var stopped = false
    var retryAfterMs = 2_000L

    /** The last batch of each page now durable. */
    var committed: (Map<Int, Int>) -> Unit = {}
    /** A commit failed; `retrying` when it is tried again. */
    var failed: (NativeStore.PutError, Boolean) -> Unit = { _, _ -> }
    /** Tests: a fault for the next commit, asked before each one. */
    var fault: (() -> NativeStore.PutError?)? = null
    /** Where the callbacks run; the main thread in the app. */
    var callbacks: Executor = Executor { it.run() }

    /**
     * Commits made and their times in milliseconds, for the report (the last thousand). The writer's thread's: read on
     * it ([onThread]), never from another thread while a commit appends (iOS b07b65eb, STR-H14); a JVM test with
     * assertions on stops a read anywhere else.
     */
    val commitTimes: List<Double>
        get() {
            assert(onStoreThread) { "the commit times are read on the store's thread" }
            return commitTimesKept
        }
    private val commitTimesKept = ArrayList<Double>()
    /** Checkpoints run by the writer and their times in milliseconds; the thread's, as [commitTimes]. */
    val checkpointTimes: List<Double>
        get() {
            assert(onStoreThread) { "the checkpoint times are read on the store's thread" }
            return checkpointTimesKept
        }
    private val checkpointTimesKept = ArrayList<Double>()

    // folding the log, never in front of a held action

    var foldIdleMs = 1_000L
    var foldEveryMs = 30_000L
    var foldAtOnceBytes = 16L * 1024 * 1024
    private var holdingNow = false
    private var lastBatchAt = 0L
    private var lastFoldAt = 0L
    private var foldScheduled = false
    private var unfolded = false

    init {
        thread.execute { storeThread = Thread.currentThread() }
    }

    /** Whether the caller is on the store's thread. */
    val onStoreThread: Boolean get() = Thread.currentThread() === storeThread

    /** Something is held at the door; while it is, the writer never folds the log (a fold is a second forced write). */
    fun setHolding(on: Boolean) {
        synchronized(lock) { holdingNow = on }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun planFold() {
        // past the size, at once, but never in front of an action held at the door (PERF-APP-17): held, it waits for the idle fold
        val held = synchronized(lock) { holdingNow }
        if (store.logBytes() >= foldAtOnceBytes && !held) { fold(false); return }
        if (foldScheduled) return
        foldScheduled = true
        val wait = maxOf(foldIdleMs, foldEveryMs - (now() - lastFoldAt))
        thread.schedule({ foldIfIdle() }, wait, TimeUnit.MILLISECONDS)
    }

    private fun foldIfIdle() {
        foldScheduled = false
        val busy: Boolean
        val isStopped: Boolean
        synchronized(lock) {
            busy = holdingNow || arriving.isNotEmpty() || drainScheduled || stopped
            isStopped = stopped
        }
        if (isStopped) return
        if (busy || carried.isNotEmpty() || now() - lastBatchAt < foldIdleMs || now() - lastFoldAt < foldEveryMs) {
            if (unfolded) planFold()
            return
        }
        fold(false)
    }

    /*
     * ERASE ([foldWholeAfterRemovals], FOXY-HIGH-25): the log folded whole once the page's own removals have committed. ERASE's
     * own fold (StoreLaunch.erased) runs inside seedWipe, before the page has removed a row; the removals came after it and
     * stayed in the log until the next put-away. Both on the store's thread.
     */
    private var wholeFoldOwed = false
    private var wholeFoldDue = false

    /**
     * ERASE: the next commit that removes rows (the page removing every `foxy.` key once seedWipe answered) is followed, once
     * the writer is idle, by a whole fold of the log (TRUNCATE), so the file and its log hold nothing of the wallet that was
     * erased. Never in front of a held action, as every fold.
     */
    fun foldWholeAfterRemovals() {
        thread.execute { wholeFoldOwed = true }
    }

    private fun foldWholeIfIdle() {
        if (!wholeFoldDue) return
        val busy: Boolean
        synchronized(lock) {
            if (stopped) return
            busy = holdingNow || arriving.isNotEmpty() || drainScheduled
        }
        if (busy || carried.isNotEmpty() || now() - lastBatchAt < foldIdleMs) {
            thread.schedule({ foldWholeIfIdle() }, foldIdleMs, TimeUnit.MILLISECONDS)
            return
        }
        fold(true)
    }

    private fun fold(truncate: Boolean) {
        val t0 = System.nanoTime()
        store.checkpoint(truncate)
        if (truncate) wholeFoldDue = false
        lastFoldAt = now()
        unfolded = false
        keep(checkpointTimesKept, (System.nanoTime() - t0) / 1e6)
    }

    private fun keep(list: ArrayList<Double>, ms: Double) {
        list.add(ms)
        if (list.size > 1000) list.subList(0, list.size - 1000).clear()
    }

    /** Foxy put away: after every batch put before it, the log folded whole. `done` with whether it could be. */
    fun putAway(done: (Boolean) -> Unit) {
        thread.execute {
            if (carried.isNotEmpty() || synchronized(lock) { stopped }) { done(false); return@execute }
            fold(true)
            done(true)
        }
    }

    // what a page load is given

    /**
     * The rows a page loaded now must see: the durable rows, then every batch
     * received and not yet committed, in order. Never waits for a stalled
     * commit. `done` runs on the store's thread.
     */
    fun view(done: (Result<List<Pair<String, String>>>) -> Unit) {
        thread.execute {
            val waiting = synchronized(lock) { ArrayList(arriving) }
            done(runCatching {
                // a key removed and written again keeps its place, as iOS's view does
                val rows = LinkedHashMap<String, String?>()
                for ((k, v) in store.readAll()) rows[k] = v
                // the open's rows (PERF-APP-03) served this page; the next view reads the file
                store.dropOpeningRows()
                for (c in collapse(carried + waiting)) {
                    if (c.value != null || rows.containsKey(c.key)) rows[c.key] = c.value
                }
                rows.mapNotNull { (k, v) -> v?.let { k to it } }
            })
        }
    }

    /**
     * What `.store.js` is made from, for one page load. Mode 1 carries no data and
     * is made at once, waiting for nothing (the thread's first item at a mode-1
     * launch is the whole-store compare, and the page must not wait for it).
     * Modes 2 and 3 are made from [view]; a view that cannot be read answers
     * null, and the page then stops at its card rather than start empty.
     */
    fun storeScriptMaker(mode: Int, gen: Int, offered: Boolean, report: List<String>, stalled: () -> Boolean = { false }): ((ByteArray?) -> Unit) -> Unit =
        { done ->
            if (mode < 2) {
                done(StoreScript.make(mode, gen, offered, report, null))
            } else {
                val snapshotEpoch = StoreLangLink.epoch()
                view { result ->
                    val rows = result.getOrNull()
                    if (rows != null) StoreLangLink.notifyRowsIfUnchanged(rows, snapshotEpoch)
                    done(rows?.let { StoreScript.make(mode, gen, offered, store.reports(), it, stalled()) })
                }
            }
        }

    /** One batch, after every batch put before it. */
    fun put(b: Batch) {
        val schedule: Boolean
        synchronized(lock) {
            if (stopped) return
            arriving.add(b)
            schedule = !drainScheduled
            if (schedule) drainScheduled = true
        }
        if (schedule) thread.execute { drain() }
    }

    /** No batch is taken again (broken, or the copying stopped). */
    fun stop() {
        synchronized(lock) { stopped = true; arriving = ArrayList() }
        thread.execute { carried = emptyList() }
    }

    /** A new page after a broken one (modes 2 and 3): batches are taken again; the new page starts from the file. */
    fun resume() {
        synchronized(lock) { stopped = false; arriving = ArrayList() }
        thread.execute { carried = emptyList() }
    }

    /** Runs `work` on the store's thread after every batch put before it. */
    fun onThread(work: (NativeStore) -> Unit) {
        thread.execute { work(store) }
    }

    /** Waits until everything given to the thread so far has run (tests, and closing). */
    fun settle(timeoutMs: Long = 10_000) {
        val f = thread.submit {}
        f.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** The thread let go, once nothing more will be given to it. */
    fun shutdown() {
        thread.shutdown()
    }

    /** One retry waits at a time (store thread): each put during a failing disk started a chain of its own (audit 2026-11-23). */
    private var retryScheduled = false

    private fun retryLater() {
        if (retryScheduled) return
        retryScheduled = true
        thread.schedule({
            retryScheduled = false
            drain()
        }, retryAfterMs, TimeUnit.MILLISECONDS)
    }

    private fun drain() {
        val taken: List<Batch>
        val isStopped: Boolean
        synchronized(lock) {
            taken = arriving
            arriving = ArrayList()
            drainScheduled = false
            isStopped = stopped
        }
        if (isStopped) { carried = emptyList(); return }
        val group = carried + taken
        if (group.isEmpty()) return
        val started = System.nanoTime()
        var changes: List<NativeStore.Change> = emptyList()
        try {
            fault?.invoke()?.let { throw it }
            // StoreLink.storePut already notified StoreLangLink synchronously on the main thread in batch order;
            // skip re-notifying from this background commit so an older batch can never revert a newer storePut.
            changes = collapse(group)
            store.put(changes, notifyLang = false)
        } catch (e: NativeStore.PutError) {
            if (e.isBroken) {
                carried = emptyList()
                synchronized(lock) { stopped = true; arriving = ArrayList() }
                callbacks.execute { failed(e, false) }
            } else {
                carried = group
                callbacks.execute { failed(e, true) }
                retryLater()
            }
            return
        } catch (e: Exception) {
            carried = group
            val err = NativeStore.PutError.Sqlite(StoreFailure.ERROR, e.toString())
            callbacks.execute { failed(err, true) }
            retryLater()
            return
        }
        carried = emptyList()
        keep(commitTimesKept, (System.nanoTime() - started) / 1e6)
        lastBatchAt = now()
        unfolded = true
        val last = HashMap<Int, Int>()
        for (b in group) last[b.gen] = maxOf(last[b.gen] ?: 0, b.seq)
        callbacks.execute { committed(last) }
        // ERASE: the page's removals are in; the whole fold follows once the writer is idle
        if (wholeFoldOwed && changes.any { it.value == null }) {
            wholeFoldOwed = false
            wholeFoldDue = true
            thread.schedule({ foldWholeIfIdle() }, foldIdleMs, TimeUnit.MILLISECONDS)
        }
        // after the release is on its way: a fold never stands in front of it
        planFold()
    }

    companion object {
        /** The last value of each key across a group, in the order first seen. */
        fun collapse(group: List<Batch>): List<NativeStore.Change> {
            val latest = LinkedHashMap<String, NativeStore.Change>()
            for (b in group) {
                for (op in b.ops) {
                    val pair = op as? List<*>
                    val key = pair?.getOrNull(0) as? String
                    if (pair == null || pair.size != 2 || key == null) throw NativeStore.PutError.Shape("an op that is not [key, value]")
                    if (!StoreText.wellFormed(key)) throw NativeStore.PutError.Shape("a key with no UTF-8 form")
                    val value = when (val v = pair[1]) {
                        null -> null
                        is String -> v
                        else -> throw NativeStore.PutError.Shape("a value that is not a string")
                    }
                    // a LinkedHashMap keeps a key where it was first put
                    latest[key] = NativeStore.Change(key, value)
                }
            }
            return latest.values.toList()
        }
    }
}
