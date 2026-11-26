package io.islandbitcoin.foxy.tap

/**
 * One GATT operation at a time on one connection, as Android requires: a
 * second `writeCharacteristic`, `writeDescriptor`, `readCharacteristic`,
 * `discoverServices` or `requestMtu` while one is outstanding is refused
 * (returns false) rather than queued. CoreBluetooth queues them itself, so
 * iOS's `TapPayer` never had to. `readRemoteRssi` is not one of them: it asks
 * the controller, not the other phone, and goes beside the queue
 * ([TapRssiRead]), so a signal reading that is slow to come back holds up no
 * write (REL-CONN-40).
 *
 * [add] queues an operation: [Op.start] begins it and says whether Android took
 * it; the callback that answers it calls [done], and the next one starts. One
 * Android would not take is answered at once with [Op.failed], unless it says
 * to try again ([Op.again]): a write Android 13 calls busy (201, a write of
 * another app's or the stack's own still going) is tried again after 50, 100
 * and 200 ms, and a discovery Android would not start once after 150 ms, the
 * queue held for it meanwhile. One whose answer never comes in [stall] seconds
 * is answered [Op.failed] too, and the queue goes on: a link the stack has lost
 * track of must not hold every later word. Everything runs on the [clock]'s
 * thread.
 *
 * Each operation says which callback answers it ([Op.answer], a [GattAnswer]),
 * and [done] names the callback that came: an answer for something no longer
 * in flight is dropped, never taken for the operation that is (ENG-679). On
 * the Pixel 8 Pro (Android 17) the stack runs its own service discovery first
 * on every connect and holds the app's MTU question behind it: the MTU was
 * given up on after 2 s and its `onMtuChanged` came 0.3 s later, in the middle
 * of the app's discovery, and ended it. A dropped answer does not stop the
 * operation in flight's [stall] timer: one whose own answer never comes still
 * fails, and the queue goes on.
 */
class TapGattQueue(
    private val clock: TapClock,
    private val stall: Double = STALL,
    private val say: (String) -> Unit = {},
) {
    companion object {
        /** Longer than any one ATT round trip should take, shorter than Android's own 30 s ATT timeout. */
        const val STALL = 10.0

        /** What [Op.start] answers when Android took the operation. */
        const val TOOK = 0

        /** What [Op.start] answers when Android would not take it, for no reason worth waiting on. */
        const val REFUSED = -1

        /** `BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY` (API 33): another write is still in the stack. */
        const val BUSY = 201

        /** A busy write is tried again after these, then failed. */
        val BUSY_AGAIN = doubleArrayOf(0.05, 0.1, 0.2)

        /** A discovery Android would not start is tried once more, after this. */
        val DISCOVERY_AGAIN = doubleArrayOf(0.15)

        private val NONE = DoubleArray(0)
    }

    /**
     * One operation: [start] answers [TOOK], [REFUSED] or Android's own status; one that answers [againOn] is tried
     * again after each of [again] in turn before it fails.
     */
    class Op(
        val name: String,
        val start: () -> Int,
        val failed: (String) -> Unit,
        val stall: Double,
        val answer: GattAnswer,
        val again: DoubleArray,
        val againOn: Int,
    ) {
        var tries = 0

        /** Android took it, and its answer is awaited: an answer before that is a late one for something else. */
        var started = false
    }

    private val waiting = ArrayDeque<Op>()
    private var current: Op? = null
    private var timer: TapClock.Timer? = null
    private var closed = false

    /** What is in flight now, by name (the tests and the log). */
    val inFlight: String? get() = current?.name
    val queued: Int get() = waiting.size

    fun add(
        name: String,
        answer: GattAnswer,
        start: () -> Boolean,
        failed: (String) -> Unit,
        stall: Double = this.stall,
        again: DoubleArray = NONE,
    ) = addCoded(name, answer, { if (start()) TOOK else REFUSED }, failed, stall, again, REFUSED)

    /** [add], for a start that says Android's own status ([TOOK], [BUSY], ...): one answering [againOn] is tried again. */
    fun addCoded(
        name: String,
        answer: GattAnswer,
        start: () -> Int,
        failed: (String) -> Unit,
        stall: Double = this.stall,
        again: DoubleArray = BUSY_AGAIN,
        againOn: Int = BUSY,
    ) {
        if (closed) {
            clock.after(0.0) { failed("the link is closed") }
            return
        }
        waiting.addLast(Op(name, start, failed, stall, answer, again, againOn))
        next()
    }

    /**
     * The operation in flight was answered (with whatever its callback said). [answer] is the
     * callback that came: when the operation in flight is answered by another, or nothing is in
     * flight, this is a late answer to one already given up on (or one Android sent unasked), and
     * nothing moves; the operation in flight keeps its stall timer. True when it ended the
     * operation in flight.
     */
    fun done(answer: GattAnswer): Boolean {
        val op = current
        // one waiting to be tried again has not started: an answer now is an earlier operation's
        if (op == null || op.answer != answer || !op.started) {
            say("a late ${answer.said} answer, for nothing in flight now${op?.let { " (${it.name} is)" } ?: ""}; ignored")
            return false
        }
        timer?.cancel()
        timer = null
        current = null
        next()
        return true
    }

    /** The link is gone: everything still queued is answered as failed, and nothing more starts. */
    fun close(why: String) {
        if (closed) return
        closed = true
        timer?.cancel()
        timer = null
        val left = listOfNotNull(current) + waiting
        current = null
        waiting.clear()
        for (op in left) clock.after(0.0) { op.failed(why) }
    }

    private fun next() {
        while (current == null && waiting.isNotEmpty() && !closed) {
            val op = waiting.removeFirst()
            current = op
            begin(op)
        }
    }

    /** Starts [op], which is [current]: in flight with its stall timer, held to be tried again, or failed and gone. */
    private fun begin(op: Op) {
        val code = try {
            op.start()
        } catch (e: SecurityException) {
            REFUSED
        }
        if (code == TOOK) {
            op.started = true
            timer = clock.after(op.stall) {
                if (current !== op) return@after
                say("${op.name} was never answered in ${op.stall} s; going on")
                current = null
                timer = null
                op.failed("${op.name} was never answered")
                next()
            }
            return
        }
        if (code == op.againOn && op.tries < op.again.size) {
            // the queue waits for it: what is behind it goes in order, after it
            val wait = op.again[op.tries++]
            say("Android would not take ${op.name} yet${if (code == BUSY) " (busy)" else ""}; trying again in ${(wait * 1000).toInt()} ms")
            timer = clock.after(wait) {
                if (current !== op || closed) return@after
                timer = null
                begin(op)
                next()
            }
            return
        }
        current = null
        say("Android would not take ${op.name}")
        clock.after(0.0) { op.failed("Android would not take ${op.name}") }
    }
}

/**
 * The `BluetoothGattCallback` that answers a queued [TapGattQueue] operation.
 * Every operation and every answering callback names one, so neither can be
 * left out: an operation with no answer would again be ended by any late one
 * (ENG-679), and a mismatched one would drop its own real answer.
 */
enum class GattAnswer(val said: String) {
    /** `onMtuChanged`, for `requestMtu`. */
    MTU("MTU"),

    /** `onServicesDiscovered`, for `discoverServices`. */
    DISCOVERY("service discovery"),

    /** `onDescriptorWrite`, for the CCCD write that turns notifications on or off. */
    CCCD_WRITE("CCCD write"),

    /** `onCharacteristicWrite`, for `writeCharacteristic` (a long write's too: one callback after the execute). */
    WRITE("write"),

    /** `onCharacteristicRead`, for `readCharacteristic`. */
    READ("read"),

    /** `onReadRemoteRssi`, for `readRemoteRssi`. */
    RSSI("signal reading"),
}

/**
 * Android lets an app start a BLE scan at most five times in any thirty
 * seconds; the sixth is dropped without an error (`BluetoothLeScanner`,
 * "App is scanning too frequently"). This says whether a start now would be
 * one too many, and how long until it would not be.
 */
class TapScanBudget(
    private val most: Int = MOST,
    private val window: Double = WINDOW,
    /**
     * Seconds on the clock Android counts scan starts on: `SystemClock.elapsedRealtime()`, as AOSP's `ScanManager`
     * does, which goes on counting while the phone sleeps. The payer's own clock (`uptimeMillis`) stops in deep sleep,
     * and a budget on it took five starts from before an hour asleep as made a moment ago (REL-CONN-41). Only the
     * budget reads it ([elapsedNow]); every timer still runs on the payer's clock.
     */
    private val elapsed: () -> Double = { android.os.SystemClock.elapsedRealtime() / 1000.0 },
) {
    companion object {
        const val MOST = 5
        const val WINDOW = 30.0
    }

    private val starts = ArrayDeque<Double>()

    /** Now, on the clock the starts are counted on. */
    fun elapsedNow(): Double = elapsed()

    /** Seconds to wait before a start at [now] would be allowed: 0 when it may start now. */
    fun wait(now: Double): Double {
        while (starts.isNotEmpty() && now - starts.first() >= window) starts.removeFirst()
        return if (starts.size < most) 0.0 else starts.first() + window - now
    }

    /** A start was made at [now]. */
    fun started(now: Double) {
        starts.addLast(now)
    }

    /** How many more starts Android would take now. */
    fun room(now: Double): Int {
        wait(now)
        return most - starts.size
    }
}

/**
 * When the payer's scan is started, kept going and stopped, apart from the
 * Android calls themselves ([start] and [stop]), so the JVM can drive it.
 *
 * - Android's five starts in thirty seconds ([budget]): a start that would be
 *   one too many is made when it no longer would be.
 * - Android's scan timeout. AOSP's `ScanManager` moves a scan that has run
 *   longer than `scan_timeout_millis` (30 minutes by default) to opportunistic
 *   mode, where it hears only what other apps' scans hear; a scan with a
 *   hardware filter is exempt (`isExemptFromScanDowngrade`: `!shouldUseAllPassFilter`),
 *   an unfiltered one is not, and `onScanFailed` is never called. The payer's
 *   scan has no filter (ENG-679, [TapScanRules.hardwareFilters]) and a funded
 *   home or send screen may be left in front for longer than that (the page
 *   itself waits 30 minutes, BRIDGE.md), so a scan that has run [CYCLE]
 *   seconds is stopped and started again, through the same budget. iOS has
 *   no such limit and the spec is silent.
 *
 * A start that fails after the payer asked for it (one deferred by the
 * budget, or a restart) is handed to [lost], so the payer starts it again
 * as it does after `onScanFailed`, and never listens to nothing in silence.
 * Everything runs on the [clock]'s thread.
 */
class TapScanCycle(
    private val clock: TapClock,
    private val budget: TapScanBudget,
    private val start: () -> Boolean,
    private val stop: () -> Unit,
    private val lost: () -> Unit,
    private val say: (String) -> Unit = {},
    private val cycle: Double = CYCLE,
) {
    companion object {
        /** Well inside AOSP's 30-minute `scan_timeout_millis`. */
        const val CYCLE = 25 * 60.0

        /** The longest a scan is held off for one link being made ([pause]). */
        const val PAUSE_MOST = 5.0
    }

    /** Whether Android is scanning for us now. */
    var scanning = false
        private set

    /** Whether the payer wants a scan. */
    var wanted = false
        private set

    private var later: TapClock.Timer? = null
    private var renew: TapClock.Timer? = null

    /** The payer wants a scan: true when one is running or will be once the budget allows. */
    fun startScan(): Boolean {
        wanted = true
        endPause()
        if (scanning || later != null) return true
        return startOrDefer()
    }

    /** The payer is done listening. */
    fun stopScan() {
        wanted = false
        endPause()
        later?.cancel()
        later = null
        renew?.cancel()
        renew = null
        if (!scanning) return
        scanning = false
        stop()
    }

    /** Whether the scan is held off for a link being made ([pause]). */
    var paused = false
        private set
    private var unpause: TapClock.Timer? = null

    /**
     * A link is being made to a phone after one already failed with GATT 133: the scan stops until it is up or has
     * failed ([resume]), [PAUSE_MOST] seconds at the most. Many controllers cannot hold a low-latency scan and a connect
     * at once and fail the connect (REL-CONN-40). Only while Android would take the start that ends the pause and one
     * more ([TapScanBudget.room]): a pause never leaves the payer waiting on the budget. False when nothing paused.
     */
    fun pause(): Boolean {
        if (!wanted || !scanning || paused || later != null) return false
        if (budget.room(budget.elapsedNow()) < 2) return false
        paused = true
        scanning = false
        renew?.cancel()
        renew = null
        stop()
        unpause = clock.after(PAUSE_MOST) {
            unpause = null
            resume()
        }
        return true
    }

    /** The link held off for is up, or failed, or let go: the scan the payer still wants starts again. */
    fun resume() {
        if (!paused) return
        endPause()
        if (wanted && !scanning && later == null && !startOrDefer()) lost()
    }

    private fun endPause() {
        paused = false
        unpause?.cancel()
        unpause = null
    }

    /** Android said the scan failed (`onScanFailed`): it is not running, and the payer starts it again. */
    fun failed() {
        scanning = false
        renew?.cancel()
        renew = null
    }

    private fun startOrDefer(): Boolean {
        val wait = budget.wait(budget.elapsedNow())
        if (wait > 0) {
            say("Android allows five scans in thirty seconds; listening again in ${"%.1f".format(wait)} s")
            later = clock.after(wait) {
                later = null
                if (wanted && !scanning && !startNow()) lost()
            }
            return true
        }
        return startNow()
    }

    private fun startNow(): Boolean {
        if (!start()) return false
        budget.started(budget.elapsedNow())
        scanning = true
        renew?.cancel()
        renew = clock.after(cycle) {
            renew = null
            if (!wanted || !scanning) return@after
            say("the scan has run ${(cycle / 60).toInt()} minutes; starting it again before Android stops listening for it")
            scanning = false
            stop()
            if (!startOrDefer()) lost()
        }
        return true
    }
}

/**
 * One link's signal reading (`readRemoteRssi`), beside its [TapGattQueue]: the reading asks the controller, not the
 * other phone, and Android does not hold it against the operation in flight. Queued, a reading slow to come back held
 * every write behind it for up to the queue's stall (REL-CONN-40). One at a time: a second asked while one is out is
 * answered failed at once; one never answered in [timeout] is answered failed, and a late answer after that is dropped.
 */
class TapRssiRead(private val clock: TapClock, private val timeout: Double = TIMEOUT) {
    companion object {
        const val TIMEOUT = 1.5
    }

    private var failed: (() -> Unit)? = null
    private var timer: TapClock.Timer? = null

    /** Whether a reading is out now. */
    val inFlight: Boolean get() = failed != null

    /** Asks: [start] begins it (false: Android would not); [failed] is told, once, when it will not come. */
    fun ask(start: () -> Boolean, failed: () -> Unit) {
        if (this.failed != null) {
            clock.after(0.0) { failed() }
            return
        }
        val took = try {
            start()
        } catch (e: SecurityException) {
            false
        }
        if (!took) {
            clock.after(0.0) { failed() }
            return
        }
        this.failed = failed
        timer = clock.after(timeout) {
            timer = null
            val f = this.failed ?: return@after
            this.failed = null
            f()
        }
    }

    /** Its answer came: true when it is the reading out now (then hand it on), false when it is a late one. */
    fun answered(): Boolean {
        if (failed == null) return false
        failed = null
        timer?.cancel()
        timer = null
        return true
    }

    /** The link is gone: a reading still out is answered failed. */
    fun close() {
        val f = failed ?: return
        failed = null
        timer?.cancel()
        timer = null
        clock.after(0.0) { f() }
    }
}

/**
 * How a GATT client is let go (REL-CONN-40): `disconnect()` now, and `close()` only once the link has said it is down
 * (`STATE_DISCONNECTED`) or [FALLBACK] seconds on, whichever is first, and never twice. Closed on the same tick as the
 * disconnect, the stack drops the client before the link-layer goodbye goes out, and the other phone holds a link to
 * nobody until its own supervision timeout runs out.
 */
class TapGattCloser(private val clock: TapClock, private val fallback: Double = FALLBACK) {
    companion object {
        const val FALLBACK = 0.5
    }

    private var close: (() -> Unit)? = null
    private var timer: TapClock.Timer? = null
    private var dropped = false

    /** Whether the client is let go and not closed yet. */
    val closing: Boolean get() = close != null

    /** Lets the client go: [disconnect] at once, [close] later. A second call does nothing. */
    fun drop(disconnect: () -> Unit, close: () -> Unit) {
        if (dropped) return
        dropped = true
        this.close = close
        disconnect()
        timer = clock.after(fallback) { closeNow() }
    }

    /** The link said it is down: closed now, if it was let go. */
    fun disconnected() {
        if (close != null) closeNow()
    }

    private fun closeNow() {
        val c = close ?: return
        close = null
        timer?.cancel()
        timer = null
        c()
    }
}

/**
 * The link's connection interval (PERF-APP-10): Android's balanced default is 30 to 50 ms between exchanges, and a
 * tap's handshake and payment are dozens of them, so the link asks for the high priority (11.25 to 15 ms) while it
 * is busy, and goes back to balanced once nothing has gone over it for [idle] seconds. [ask] is
 * `requestConnectionPriority`, true for high.
 */
class TapLinkPace(private val clock: TapClock, private val ask: (high: Boolean) -> Unit, private val idle: Double = IDLE) {
    companion object {
        const val IDLE = 10.0
    }

    private var high = false
    private var timer: TapClock.Timer? = null
    private var closed = false

    /** Something went over the link (it came up, an operation, a notification): high, and the idle clock begun again. */
    fun busy() {
        if (closed) return
        if (!high) {
            high = true
            ask(true)
        }
        timer?.cancel()
        timer = clock.after(idle) {
            timer = null
            if (high && !closed) {
                high = false
                ask(false)
            }
        }
    }

    /** The link is gone: nothing more is asked. */
    fun close() {
        closed = true
        timer?.cancel()
        timer = null
    }
}
