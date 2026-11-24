package io.islandbitcoin.foxy.webstore

/**
 * The one rule, on the native side (Foxy/WebStore/StoreGate.swift): nothing
 * another party can act on leaves the wallet until every write made before it
 * is durable.
 *
 * The page stamps every gated message with `w`, the number of the last batch
 * of writes it had made when it posted it, with `wg`, the `gen` of the page
 * that made those writes, and with `dl`, its own deadline for the answer
 * (milliseconds since 1970). In modes 2 and 3 a gated action of any page but
 * the one now loaded is refused as it arrives: its batches are no longer
 * taken, so nothing it wrote can become durable, and it must never run on the
 * next page's commits. A gated action of this page runs only once
 * `durable >= w`; until then it is held, first in first out: while
 * anything is held every later message waits behind it, free or gated, except
 * `storePut`, `log` and the haptics, so a free action never overtakes a held
 * one (`tapReceiveStop` past a held `tapReceiveStart`). A held action is
 * answered as refused before sending at its deadline less half a second, so
 * the page never takes an action for lost while native later carries it out.
 *
 * Mode 1 holds nothing: a fault in the new store must not hold a payment of
 * the build the phone is running. It records instead what the door would have
 * cost, per action: how many would have waited, the longest wait, and how many
 * waited over 50 ms and over 250 ms.
 *
 * Store down. Stalled (no room, an error that may pass, 10 s with no commit):
 * every held and every later gated action is refused before sending, free
 * ones run, and batches are still taken and retried. Broken (a batch out of
 * order, past a ceiling, a damaged file): the same refusals, and no batch of
 * this page is taken again. In mode 1 either only stops the copying.
 *
 * Plain state with no clock or thread of its own: [StoreLink] feeds it on the
 * main thread, and fixtures/native-store.json drives it in the tests.
 */
class StoreGate(val mode: Mode) {

    enum class Mode(val n: Int) {
        ONE(1), TWO(2), THREE(3);

        companion object {
            fun of(n: Int): Mode = entries.first { it.n == n }
        }
    }

    sealed class Down(val why: String) {
        class Stalled(why: String) : Down(why)
        class Broken(why: String) : Down(why)
    }

    /**
     * One message as the gate sees it. [action] is null for a haptic, which has no action. [wg] is the `gen` of the
     * page that posted it (the page whose batches [w] counts).
     */
    class Message(val action: String?, val id: String, val w: Int?, val dl: Double?, val wg: Int? = null)

    /** The mode-1 measure of one action's would-be waits. */
    data class Stat(var count: Int = 0, var longestMs: Double = 0.0, var over50: Int = 0, var over250: Int = 0)

    private class Held(val message: Message, val run: () -> Unit, val refuse: () -> Unit)
    private class Measuring(val action: String, val w: Int, val since: Double)

    companion object {
        /**
         * Actions whose effect stays inside this phone and promises nothing to
         * anyone, so they need no write to be durable first. Every other action
         * is gated. docs/BRIDGE.md lists the same names with the same reasons
         * (StoreGateTest holds the two equal, and the vectors file too).
         */
        val FREE: Map<String, String> = linkedMapOf(
            "storePut" to "the store's own batches",
            "log" to "a line for the console and the LOGS screen",
            "covered" to "a nudge that the page has the screen to itself",
            "fieldLog" to "reads the LOGS screen's lines back",
            "fieldLogClear" to "forgets the LOGS screen's lines",
            "scan" to "opens the camera and reads a code into the page",
            "clipboard" to "reads the pasteboard into the page",
            "biometric" to "asks for the face or the passcode",
            "isDebug" to "reads whether this is a Debug build",
            "seedStatus" to "reads whether a seed is saved",
            "counterReserve" to "advances a native counter, which is durable before it answers",
            "counterReserveAt" to "advances a native counter, which is durable before it answers",
            "counterSnapshot" to "reads the native counters",
            "p2pkReserve" to "advances the native lock-key index, durable before it answers",
            "p2pkPubkeys" to "reads public lock keys",
            "previewStart" to "shows the camera inside the page",
            "previewStop" to "takes the camera away",
            "pasteStart" to "lays the system paste button over the page's",
            "pasteStop" to "takes the paste button away",
            "nameFieldStart" to "lays NAME CARD's field of the phone's own over the page's",
            "nameFieldStop" to "takes NAME CARD's field away",
            "awake" to "keeps the screen lit",
            "shakeStart" to "arms a shake of the phone",
            "shakeStop" to "disarms a shake of the phone",
        )

        /** Never wait, even behind a held action: the store's own batches and the log line (and the haptics, which carry no action). */
        val NEVER_WAIT: Set<String> = setOf("storePut", "log")

        /** What a refused action is answered with. The page reads it as "never left" (`unsent`). */
        const val REFUSAL = "Foxy could not save to this phone, so nothing was sent."

        /** A held action is refused this long before the page's own deadline. */
        const val DEADLINE_MARGIN_MS = 500L

        fun isFree(action: String): Boolean = action in FREE

        /**
         * With no store on the bridge every action runs, as it always has, unless the session was stopped with its
         * page still up (`shut`): from then until the next page is loaded a gated action is refused, never run with
         * no gate.
         */
        fun runsWithoutStore(action: String, shut: Boolean): Boolean = !shut || isFree(action)
    }

    private val order = BatchOrder()
    val gen: Int get() = order.gen
    /** The last batch of this page taken. */
    val received: Int get() = order.received
    /** The last batch of this page made durable. */
    var durable = 0; private set
    var down: Down? = null; private set
    /** Mode 1: why the copying stopped this session, if it did. */
    var copyingStopped: String? = null; private set
    private val statsNow = LinkedHashMap<String, Stat>()
    val stats: Map<String, Stat> get() = statsNow.mapValues { it.value.copy() }
    private var held = ArrayList<Held>()
    private var measuring = ArrayList<Measuring>()

    val heldCount: Int get() = held.size
    val heldNames: List<String> get() = held.map { it.message.action ?: "haptic" }

    /**
     * A new page: a new `gen`. The old page's held actions are dropped, never
     * run and never answered (there is nobody to answer): they are `unsent` to
     * whatever record named them.
     */
    fun newPage(): Int {
        val g = order.newPage()
        durable = 0
        held = ArrayList()
        measuring = ArrayList()
        if (down is Down.Broken) down = null
        return g
    }

    /** The page is gone: what it had held is dropped, never run and never answered. Its `gen` stays until the next page. */
    fun pageGone() {
        held = ArrayList()
        measuring = ArrayList()
    }

    /** A batch arrives. Taken only as the next of the current page. */
    fun put(gen: Int, seq: Int): BatchOrder.Put {
        if (gen < order.gen) return BatchOrder.Put.Stale
        if (copyingStopped != null) return BatchOrder.Put.Ignored
        if (down is Down.Broken) return BatchOrder.Put.Ignored
        val p = order.put(gen, seq)
        if (p is BatchOrder.Put.Broken) broke(p.why)
        return p
    }

    /** A message arrives. `run` or `refuse` is called now or later, once. */
    fun arrive(m: Message, now: Double, run: () -> Unit, refuse: () -> Unit) {
        val action = m.action ?: return run()                       // a haptic
        if (action in NEVER_WAIT) return run()
        val free = isFree(action)
        if (mode == Mode.ONE) {
            val w = m.w
            if (!free && copyingStopped == null && w != null && w > durable) measuring.add(Measuring(action, w, now))
            return run()
        }
        if (down != null) {
            if (free) run() else refuse()
            return
        }
        if (!free && (m.w == null || m.wg != gen)) return refuse()
        if (held.isNotEmpty() || (!free && (m.w ?: 0) > durable)) {
            held.add(Held(m, run, refuse))
            return
        }
        run()
    }

    /**
     * A commit landed, whichever page its batches came from: the store can
     * save again, so a stall ends here even when the commit carried only an
     * earlier page's batches. Nothing held runs on this alone: each still
     * waits for its own `w`.
     */
    fun landed() {
        if (mode == Mode.ONE || down !is Down.Stalled) return
        down = null
        release()
    }

    /** Everything up to `seq` of page `gen` is durable (cumulative). */
    fun durable(gen: Int, seq: Int, now: Double) {
        if (gen != order.gen || seq <= durable) return
        durable = seq
        if (mode == Mode.ONE) {
            measure(now)
            return
        }
        if (down is Down.Stalled) down = null
        release()
    }

    private fun measure(now: Double) {
        val left = ArrayList<Measuring>()
        for (m in measuring) {
            if (m.w > durable) { left.add(m); continue }
            val ms = now - m.since
            val s = statsNow.getOrPut(m.action) { Stat() }
            s.count += 1
            s.longestMs = maxOf(s.longestMs, ms)
            if (ms > 50) s.over50 += 1
            if (ms > 250) s.over250 += 1
        }
        measuring = left
    }

    /** Runs the held actions from the front while each may run. */
    private fun release() {
        while (held.isNotEmpty()) {
            val first = held[0]
            val m = first.message
            val free = m.action?.let { isFree(it) } ?: true
            if (!free && (m.w ?: Int.MAX_VALUE) > durable) return
            held.removeAt(0)
            first.run()
        }
    }

    /** The clock: a held action whose page deadline is near is refused. */
    fun tick(now: Double) {
        if (held.isEmpty()) return
        val kept = ArrayList<Held>()
        val late = ArrayList<Held>()
        for (h in held) {
            val dl = h.message.dl
            if (dl != null && now >= dl - DEADLINE_MARGIN_MS) late.add(h) else kept.add(h)
        }
        if (late.isEmpty()) return
        held = kept
        for (h in late) h.refuse()
        release()
    }

    /** A commit failed in a way that may pass, or none landed for 10 s. */
    fun stall(why: String) {
        if (mode == Mode.ONE) return stopCopying(why)
        if (down is Down.Broken) return
        down = Down.Stalled(why)
        refuseAll()
    }

    /** Broken: no batch of this page is taken again. */
    fun broke(why: String) {
        if (order.broken == null) order.breakDown(why)
        if (mode == Mode.ONE) return stopCopying(why)
        down = Down.Broken(why)
        refuseAll()
    }

    private fun stopCopying(why: String) {
        if (copyingStopped == null) copyingStopped = why
        measuring = ArrayList()
    }

    private fun refuseAll() {
        val all = held
        held = ArrayList()
        for (h in all) h.refuse()
    }
}
