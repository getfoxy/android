package io.islandbitcoin.foxy.tor

/**
 * The rules that decide what Foxy coming back from the background does to Tor,
 * as plain functions and two small counters: a port of Foxy/Tor/TorReturn.swift
 * (getfoxy/iOS 34b338a, Build 26). No Tor here and no Android: TorReturnTest
 * holds the rules with a clock it moves.
 *
 * Times are milliseconds on the machine's clock ([TorScheduler.now]); iOS keeps
 * seconds as TimeInterval, so each constant is iOS's times a thousand.
 *
 * Not ported, and why:
 * - `leftKnown` / `awayReckoned` (TorReturn.swift:163-186): iOS can launch Foxy
 *   in the background for a Bluetooth accessory, and its first coming to the
 *   front has no time away. Android starts the activity only in front, and
 *   PutAway always has the time it was put away, so the time away is always
 *   known.
 * - `linkAnswerWait` and `deadLinkReconnects` (TorReturn.swift:233-238): iOS
 *   reconnects a control link iOS reclaimed. tor-android owns the one control
 *   link (TorMachine's header), which is never reconnected.
 * - `onDirectDeadline` and the circuit/relay-link events (CIRC, ORCONN): the
 *   machine does not subscribe to those events yet (ANDROID-MAPPING.md).
 */
object TorReturn {
    // MARK: A return to the foreground

    /** A Tor that is up, and was brought back on the network less than this long ago, is left as it is by a return (TorReturn.swift:127). */
    const val UP_LEFT_ALONE_MS: Long = 30_000

    /**
     * Does Foxy coming back find the route up, with nothing to set up
     * (TorReturn.swift:148-152)? Up and not parked, and brought back on the
     * network less than half a minute ago: counted from when Foxy was put away,
     * or from when Tor was last brought back on the network, whichever is later.
     * iOS's `listenerUp` (a SOCKS listener iOS reclaimed) has no Android
     * counterpart: tor-android's listener is not taken from a stopped activity.
     */
    fun returnFindsRouteUp(ready: Boolean, wasParked: Boolean, awayMs: Long, sinceBroughtBackMs: Long?): Boolean {
        if (!ready || wasParked) return false
        return minOf(awayMs, sinceBroughtBackMs ?: awayMs) < UP_LEFT_ALONE_MS
    }

    /** A set-up younger than this, that is still moving, is not started over by a return (TorReturn.swift:189). */
    const val YOUNG_SET_UP_MS: Long = 15_000

    /** "Still moving": something from Tor within this long (TorReturn.swift:192). */
    const val MOVING_WITHIN_MS: Long = 3_000

    /**
     * Does Foxy coming back leave the set-up that is running alone
     * (TorReturn.swift:210-216)? Never after Tor was parked, never after a
     * failure. Otherwise yes when the focus was taken and given back without
     * Foxy leaving (`away` under a second), or when a set-up begun moments ago
     * is still moving: starting it over switched Tor's network off in the
     * middle of a handshake with its guard.
     */
    fun returnLeavesSetUpAlone(
        wasParked: Boolean,
        awayMs: Long,
        failed: Boolean,
        stuck: Boolean,
        setUpRunning: Boolean,
        setUpAgeMs: Long?,
        quietMs: Long,
    ): Boolean {
        if (wasParked || failed || !setUpRunning) return false
        if (awayMs < 1_000) return true
        if (stuck || setUpAgeMs == null) return false
        return setUpAgeMs < YOUNG_SET_UP_MS && quietMs < MOVING_WITHIN_MS
    }

    // MARK: A circuit that is up and carries nothing

    /** Askings in a row, each on a fresh circuit and each unanswered since a return, that lead to new circuits (TorReturn.swift:276). */
    const val REBUILD_AFTER_SILENT = 3

    /** After one request for new circuits, another waits at least this long, across returns too (TorReturn.swift:280). */
    const val REBUILD_COOL_DOWN_MS: Long = 60_000

    /**
     * The page's askings that went unanswered after a return, and the one
     * request for new circuits they may lead to: `SIGNAL NEWNYM`, Tor marking
     * every circuit it has as not for new requests and building new ones.
     * Never a restart, never Tor's network off and on: that is [Restart]'s.
     * At most once per return, never within [REBUILD_COOL_DOWN_MS] of the last
     * (TorReturn.swift:294-337). `signal` sends the command on the control link
     * and answers false at once when there is none (nothing is used up then);
     * its `done` says whether Tor took it. The machine's thread only.
     */
    class Rebuild(private val signal: (done: (took: Boolean) -> Unit) -> Boolean) {
        enum class Answer(val words: String) {
            /** Tor was asked for new circuits. */
            SENT("rebuilding"),
            TOO_FEW("counted"),
            NOT_AFTER_RETURN("not after a return"),
            DONE_THIS_RETURN("already asked on this return"),
            COOLING_DOWN("asked a moment ago"),
            /** Tor is not up, or has no control link to ask on. */
            NO_LINK("no control link"),
        }

        private var armed = false
        private var askedThisReturn = false
        var lastAsked: Long? = null
            private set

        /** Says what Tor answered, for the log. */
        var told: ((took: Boolean) -> Unit)? = null

        /** Foxy came back from the background with Tor parked: a return to count from. */
        fun returned() {
            armed = true
            askedThisReturn = false
        }

        /** The page counted `silent` askings in a row that went unanswered since the return. */
        fun silent(silent: Int, now: Long): Answer {
            if (!armed) return Answer.NOT_AFTER_RETURN
            if (askedThisReturn) return Answer.DONE_THIS_RETURN
            if (silent < REBUILD_AFTER_SILENT) return Answer.TOO_FEW
            lastAsked?.let { if (now - it < REBUILD_COOL_DOWN_MS) return Answer.COOLING_DOWN }
            val told = this.told
            if (!signal { took -> told?.invoke(took) }) return Answer.NO_LINK
            askedThisReturn = true
            lastAsked = now
            return Answer.SENT
        }
    }

    // MARK: When new circuits were not enough

    /** After the new circuits, how many more askings unanswered lead to Tor's network off and on (TorReturn.swift:348). */
    const val RESTART_AFTER_SILENT = 3

    /** Those askings all fall within this long (TorReturn.swift:351). */
    const val RESTART_WITHIN_MS: Long = 20_000

    /** No network off and on within this long of the last, of any cause (TorReturn.swift:354). */
    const val RESTART_COOL_DOWN_MS: Long = 300_000

    /**
     * The second stage, after [Rebuild]: Tor's network off and on (the
     * machine's `nudge`), which closes every connection Tor has, guards
     * included, and connects again (TorReturn.swift:370-436). Only after the
     * new circuits on this return, only when [RESTART_AFTER_SILENT] more
     * askings went unanswered within [RESTART_WITHIN_MS], only while no host at
     * all has answered since the return, at most once per return, never within
     * [RESTART_COOL_DOWN_MS] of the last network off and on, and never while a
     * request that moves money is out. `nudge` answers false at once when there
     * is no control link (nothing is used up then). The machine's thread only.
     */
    class Restart(private val nudge: () -> Boolean) {
        enum class Answer(val words: String) {
            SENT("restarting"),
            TOO_FEW("counted after new circuits"),
            NOT_AFTER_REBUILD("no new circuits asked for on this return"),
            ANSWERED("a host answered since the return"),
            DONE_THIS_RETURN("already restarted on this return"),
            COOLING_DOWN("Tor's connections started again a moment ago"),
            MONEY_OUT("money in flight"),
            NO_LINK("no control link"),
        }

        private var rebuiltAt: Long? = null
        private var heard = false
        private var doneThisReturn = false
        private val times = mutableListOf<Long>()

        /** Foxy came back from the background with Tor parked: everything starts over. */
        fun returned() {
            rebuiltAt = null
            heard = false
            doneThisReturn = false
            times.clear()
        }

        /** Tor was asked for new circuits on this return ([Rebuild] answered SENT). */
        fun rebuilt(now: Long) {
            rebuiltAt = now
            times.clear()
        }

        /** A host answered through the route, whatever it said: Tor carries. */
        fun answered() {
            heard = true
            times.clear()
        }

        /** Whether any host has answered since the return. */
        val hostAnswered: Boolean get() = heard

        /** One more asking unanswered after the new circuits. `lastNudge`: when Tor's network was last switched off and on, for any reason. */
        fun silent(now: Long, lastNudge: Long?, moneyOut: Boolean): Answer {
            val since = rebuiltAt
            if (since == null || now < since) return Answer.NOT_AFTER_REBUILD
            if (doneThisReturn) return Answer.DONE_THIS_RETURN
            if (heard) return Answer.ANSWERED
            times.add(now)
            times.removeAll { now - it > RESTART_WITHIN_MS }
            if (times.size < RESTART_AFTER_SILENT) return Answer.TOO_FEW
            if (lastNudge != null && now - lastNudge < RESTART_COOL_DOWN_MS) return Answer.COOLING_DOWN
            if (moneyOut) return Answer.MONEY_OUT
            if (!nudge()) return Answer.NO_LINK
            doneThisReturn = true
            times.clear()
            return Answer.SENT
        }
    }

    // MARK: An onion asked for while Tor comes back

    /** How long an .onion request waits for Tor that is on its way back (TorReturn.swift:441). */
    const val ONION_WAITS_FOR_TOR_MS: Long = 10_000

    /**
     * A request to an .onion refused only because Tor was not up at that moment
     * is checked once more when Tor is up, or after [ONION_WAITS_FOR_TOR_MS],
     * rather than failed at once (TorReturn.swift:453-459). Anything else is
     * answered at once. `torComing`: Tor is on its way up (launched, not ready,
     * not stopped, failed or parked).
     */
    fun onionWhenTorIsBack(
        problem: () -> String?,
        needsTor: String,
        torComing: () -> Boolean,
        wait: (then: () -> Unit) -> Unit,
        done: (problem: String?) -> Unit,
    ) {
        val first = problem()
        if (first != needsTor || !torComing()) return done(first)
        wait { done(problem()) }
    }
}
