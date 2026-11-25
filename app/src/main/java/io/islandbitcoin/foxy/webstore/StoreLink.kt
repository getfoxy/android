package io.islandbitcoin.foxy.webstore

/**
 * The store on the bridge (Foxy/WebStore/StoreGate.swift, StoreLink): the
 * gate, the writer, the page's callbacks and the clock, all on the main
 * thread. The bridge hands it every `storePut` ([storePut]) and every other
 * action ([arrive]); with no link the bridge runs every action as it always
 * has.
 *
 * The pushes to the page are iOS's, word for word: `FoxyStore._durable`,
 * `_stalled` (with `window.__foxyStoreStall` left for a page whose store
 * object has not run yet), `_down` and, from the launch, `_report`.
 */
class StoreLink(
    mode: StoreGate.Mode,
    val writer: StoreWriter?,
    /** Runs a line of script in the page (main thread). */
    var evaluate: (String) -> Unit,
    var log: (String) -> Unit = {},
    /** A one-shot timer on the main thread; null runs no clock (the tests call [tick]). */
    private val schedule: ((Long, () -> Unit) -> Unit)? = null,
) {
    val gate = StoreGate(mode)

    /** Modes 2 and 3: the store went down broken; the host loads the page again from the file, or opens the store again ([afterBroken]). */
    var onBroken: ((String) -> Unit)? = null

    /**
     * Whether it went down because SQLite said the file itself is damaged or not a database (CORRUPT, NOTADB): loading
     * the page again against the same connection only meets it again (iOS a503fdd2, P2-M8).
     */
    var brokenByDamage = false
        internal set

    /** Milliseconds since 1970: the page's `dl` is on the same clock. */
    var now: () -> Double = { System.currentTimeMillis().toDouble() }

    /** What the host does when the store goes down broken ([afterBroken]). */
    enum class AfterBroken { RELOAD, REOPEN, STOP }

    companion object {
        /** The most times an app launch loads the page again or opens the store again after the store broke (P2-M8). */
        const val MOST_AGAIN = 3

        /**
         * What the host does when the store goes down broken, `times` the times it already did something: load the page
         * again from the file; for a damaged file, open the store again (a launch sees the damage and shows its stop); and
         * past [MOST_AGAIN], stop and say so rather than load forever (iOS a503fdd2, P2-M8).
         */
        fun afterBroken(damaged: Boolean, times: Int): AfterBroken =
            if (times >= MOST_AGAIN) AfterBroken.STOP else if (damaged) AfterBroken.REOPEN else AfterBroken.RELOAD

        /** How long the store must stay up before its breaks count from none again (iOS 5601f35e). */
        const val QUIET_RESET_MS = 600_000L

        /** The times counted before a break at `now`, the last having come at `last`: none again after [QUIET_RESET_MS] of quiet. */
        fun timesBefore(times: Int, last: Long?, now: Long): Int =
            if (last == null || now < last || now - last >= QUIET_RESET_MS) 0 else times

        /** A batch not durable after this long writes one log line. */
        const val SLOW_MS = 2_000.0
        /** After this long with no commit the store is down, stalled. */
        const val STALLED_MS = 10_000.0
        /** The clock's beat while a batch or an action waits. */
        const val TICK_MS = 250L

        /**
         * The shape of a `storePut`, checked before anything is taken: whole
         * numbers for gen and seq, and ops of [key, value or null] with string
         * keys and values. Nothing is converted here (that is the writer's, off
         * the main thread).
         */
        fun storeBatch(body: Map<String, Any?>): StoreWriter.Batch? {
            val gen = whole(body["gen"]) ?: return null
            val seq = whole(body["seq"]) ?: return null
            val ops = body["ops"] as? List<*> ?: return null
            for (op in ops) {
                val pair = op as? List<*> ?: return null
                if (pair.size != 2 || pair[0] !is String || !(pair[1] is String || pair[1] == null)) return null
            }
            return StoreWriter.Batch(gen, seq, ops)
        }

        private fun whole(v: Any?): Int? {
            val d = (v as? Number)?.toDouble() ?: return null
            if (d != Math.floor(d) || d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
            return d.toInt()
        }

        fun durableScript(gen: Int, seq: Int) = "window.FoxyStore && FoxyStore._durable($gen, $seq)"
        fun stalledScript(gen: Int, on: Boolean) = "window.__foxyStoreStall = [$gen, $on]; window.FoxyStore && FoxyStore._stalled($gen, $on)"
        fun downScript(gen: Int, why: String) = "window.FoxyStore && FoxyStore._down($gen, ${StoreScript.jsonString(why)})"
        fun reportScript(gen: Int, line: String) = "window.FoxyStore && FoxyStore._report && FoxyStore._report($gen, ${StoreScript.jsonString(line)})"
    }

    private class Outstanding(val seq: Int, val at: Double)

    /** When each batch of this page not yet durable was taken. */
    private val outstanding = ArrayList<Outstanding>()
    private var saidSlow = false
    private var copyStopTold = false
    private var armed = false

    /** Main-thread time per message, for the report (count, longest, over 16 ms). */
    var mainCount = 0; private set
    var mainLongestMs = 0.0; private set
    var mainOver16 = 0; private set

    /** Whether the store is stalled, for a page about to load (`.store.js` is made off the main thread). */
    @Volatile var stalledNow = false; private set

    init {
        writer?.committed = { upTo -> committed(upTo) }
        writer?.failed = { error, retrying -> failed(error, retrying) }
    }

    /** A page is about to load: its `gen`. */
    fun newPage(): Int {
        outstanding.clear()
        saidSlow = false
        return gate.newPage()
    }

    fun pageGone() {
        gate.pageGone()
        syncHolding()
    }

    /** The writer folds its log only while nothing is held at the door. */
    private fun syncHolding() {
        writer?.setHolding(gate.heldCount > 0)
    }

    /** `storePut` from the page. Answered to nobody. */
    fun storePut(body: Map<String, Any?>) {
        val started = now()
        try {
            val b = storeBatch(body)
            if (b == null) {
                // a batch that cannot be read cannot be numbered: the page and the file can no longer agree
                unreadable("a batch that could not be read")
                return
            }
            when (val p = gate.put(b.gen, b.seq)) {
                BatchOrder.Put.Accept -> {
                    outstanding.add(Outstanding(b.seq, now()))
                    StoreLangLink.notifyOps(b.ops)
                    writer?.put(b)
                    arm()
                }
                BatchOrder.Put.Stale, BatchOrder.Put.Ignored -> {}
                is BatchOrder.Put.Broken -> toldBroken(p.why)
            }
        } finally {
            noteMain(started)
        }
    }

    /** A message the bridge could not read while this store was awake (too long, or not a batch): the store cannot follow the page. */
    fun unreadable(why: String) {
        if (gate.down is StoreGate.Down.Broken) return
        if (gate.copyingStopped == null) toldBroken(why)
    }

    /** Any other message: through the gate. */
    fun arrive(action: String?, id: String, body: Map<String, Any?>, run: () -> Unit, refuse: () -> Unit) {
        val started = now()
        try {
            val w = whole(body["w"])
            val wg = whole(body["wg"])
            val dl = (body["dl"] as? Number)?.toDouble()
            gate.arrive(StoreGate.Message(action, id, w, dl, wg), now(), run, refuse)
            syncHolding()
            if (gate.heldCount > 0) arm()
        } finally {
            noteMain(started)
        }
    }

    private fun noteMain(started: Double) {
        val ms = now() - started
        mainCount += 1
        mainLongestMs = maxOf(mainLongestMs, ms)
        if (ms > 16) mainOver16 += 1
    }

    private val isStalled: Boolean get() = gate.down is StoreGate.Down.Stalled

    /**
     * A commit landed. The stall it ends is the store's, not a page's: it is
     * lifted and told to the page now loaded whether or not the commit
     * carried any of that page's batches.
     */
    private fun committed(upTo: Map<Int, Int>) {
        val wasStalled = isStalled
        gate.landed()
        val seq = upTo[gate.gen]
        if (seq != null) {
            gate.durable(gate.gen, seq, now())
            outstanding.removeAll { it.seq <= seq }
            saidSlow = false
        }
        syncHolding()
        if (wasStalled && !isStalled) {
            stalledNow = false
            log("a commit landed: sending is allowed again")
            tellStalled(false)
        }
        if (seq != null) evaluate(durableScript(gate.gen, seq))
    }

    /** The page hears a stall begin or end; the word is also left on the window for a page whose store object has not run yet. */
    private fun tellStalled(on: Boolean) = evaluate(stalledScript(gate.gen, on))

    private fun failed(error: NativeStore.PutError, retrying: Boolean) {
        if (retrying && !error.isBroken) {
            toldStalled(error.message ?: "a commit failed")
        } else {
            if (error.isDamage) brokenByDamage = true
            toldBroken(error.message ?: "a commit failed")
        }
    }

    private fun toldStalled(why: String) {
        if (gate.mode == StoreGate.Mode.ONE) return stopCopying(why)
        val already = isStalled
        gate.stall(why)
        syncHolding()
        if (!already && isStalled) {
            stalledNow = true
            log("STALLED: $why; nothing is sent until a commit lands")
            tellStalled(true)
        }
    }

    private fun toldBroken(why: String) {
        if (gate.mode == StoreGate.Mode.ONE) return stopCopying(why)
        gate.broke(why)
        stalledNow = false
        syncHolding()
        writer?.stop()
        log("BROKEN: $why; nothing is sent, and the page is loaded again from the file")
        evaluate(downScript(gate.gen, why))
        onBroken?.invoke(why)
    }

    /** Mode 1: the file stops following for this session. The page object stops batching; the wallet is not told. */
    private fun stopCopying(why: String) {
        val first = !copyStopTold
        copyStopTold = true
        if (first) log("the copy to the file stopped for this session: $why")
        gate.stall(why)
        writer?.stop()
        outstanding.clear()
        if (first) evaluate(downScript(gate.gen, why))
    }

    /** The clock: deadlines, the slow line, and the stall at 10 s. */
    fun tick() {
        val t = now()
        gate.tick(t)
        try {
            val oldest = outstanding.firstOrNull() ?: return
            val waited = t - oldest.at
            if (waited >= SLOW_MS && !saidSlow) {
                saidSlow = true
                log("a batch has waited ${waited.toLong()} ms for its commit")
            }
            if (waited >= STALLED_MS) toldStalled("no commit for ${(waited / 1000).toLong()} s")
        } finally {
            syncHolding()
        }
    }

    private fun arm() {
        val s = schedule ?: return
        if (armed) return
        armed = true
        s(TICK_MS) {
            armed = false
            tick()
            if (outstanding.isNotEmpty() || gate.heldCount > 0) arm()
        }
    }

    /** The report's line for this session's door, without names of anything but actions. */
    fun measures(): Map<String, Any?> {
        val per = LinkedHashMap<String, Any?>()
        for ((name, s) in gate.stats) {
            per[name] = linkedMapOf("n" to s.count, "longest" to s.longestMs.toLong(), "over50" to s.over50, "over250" to s.over250)
        }
        return linkedMapOf("holds" to per, "main" to linkedMapOf("n" to mainCount, "longest" to mainLongestMs.toLong(), "over16" to mainOver16))
    }
}
