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
 * - `askAgain` (TorReturn.swift): jtorctl's EXTENDCIRCUIT does not hand back
 *   the circuit's id, so a circuit the set-up asked for cannot be told from
 *   one of Tor's own.
 *
 * The circuit and relay-link events (CIRC, ORCONN), `openLinks` and
 * `onDirectDeadline` are ported since build 4 (REL-CONN-21).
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
     * The page's askings that went unanswered in a row, and the request for new
     * circuits they may lead to: `SIGNAL NEWNYM`, Tor marking every circuit it
     * has as not for new requests and building new ones. Never a restart, never
     * Tor's network off and on: that is [Restart]'s (TorReturn.swift `Rebuild`).
     *
     * From launch, not only after a return (REL-CONN-23): a fresh launch, a short
     * trip away and a move from Wi-Fi onto cellular with Foxy in front all left
     * stalled circuits as they were. Asked again whenever [REBUILD_AFTER_SILENT]
     * in a row go unanswered and [REBUILD_COOL_DOWN_MS] has passed since the last
     * time; inside it the askings go on to the second stage (COOLING_DOWN).
     * `signal` sends the command on the control link and answers false at once
     * when there is none (nothing is used up then); its `done` says whether Tor
     * took it. The machine's thread only.
     */
    class Rebuild(private val signal: (done: (took: Boolean) -> Unit) -> Boolean) {
        enum class Answer(val words: String) {
            /** Tor was asked for new circuits. */
            SENT("rebuilding"),
            TOO_FEW("counted"),
            /** Tor was asked within [REBUILD_COOL_DOWN_MS]: the second stage decides. */
            COOLING_DOWN("asked a moment ago"),
            /** Tor is not up, or has no control link to ask on. */
            NO_LINK("no control link"),
        }

        var lastAsked: Long? = null
            private set

        /** Says what Tor answered, for the log. */
        var told: ((took: Boolean) -> Unit)? = null

        /** Foxy came back from the background with Tor parked; the count is the page's and the cool-down holds across returns. */
        fun returned() {}

        /** The page counted `silent` askings in a row that went unanswered. */
        fun silent(silent: Int, now: Long): Answer {
            // inside the minute every asking goes to the second stage, whatever the count, as it did once per return
            lastAsked?.let { if (now - it < REBUILD_COOL_DOWN_MS) return Answer.COOLING_DOWN }
            if (silent < REBUILD_AFTER_SILENT) return Answer.TOO_FEW
            val told = this.told
            if (!signal { took -> told?.invoke(took) }) return Answer.NO_LINK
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

        /** Tor was asked for new circuits ([Rebuild] answered SENT): a second stage may follow these, once (REL-CONN-23). */
        fun rebuilt(now: Long) {
            rebuiltAt = now
            heard = false
            doneThisReturn = false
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

    /**
     * (iOS Build 34 review of reply-fast, M2; TorReturn.swift `circuitIDs`) The ids of the circuits Tor lists (GETINFO
     * circuit-status, any lines of its answer, lines joined or not) as made for `login` (SOCKS_USERNAME="<login>"), so a
     * screen's watch can close its own circuits and none other. Only a plain login (ASCII letters, digits, '-', '_');
     * anything else finds nothing.
     */
    fun circuitIDs(login: String, status: List<String>): List<String> {
        if (login.isEmpty() || login.toByteArray(Charsets.UTF_8).size > 255 ||
            !login.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
        ) return emptyList()
        val want = "SOCKS_USERNAME=\"$login\""
        val out = ArrayList<String>()
        for (block in status) {
            for (raw in block.split('\n', '\r', '\u000B', '\u000C', '\u0085', '\u2028', '\u2029')) {
                // (review N1) Tor's one-line answer, one circuit: "circuit-status=7 BUILT …"
                var line = raw
                val eq = line.indexOf("circuit-status=")
                if (eq >= 0) line = line.substring(eq + "circuit-status=".length)
                val words = line.split(' ').filter { it.isNotEmpty() }
                if (words.size < 2 || !words[0].all { it in '0'..'9' } || words.drop(2).none { it == want }) continue
                out.add(words[0])
            }
        }
        return out
    }

    // MARK: Tor's circuit and relay-connection events (REL-CONN-21)

    /** One CIRC or ORCONN event, as the machine reads it: never a relay's name, fingerprint or address (TorReturn.swift `Event`). */
    data class Event(val kind: Kind, val id: String, val status: String, val hops: Int, val reason: String, val purpose: String = "") {
        enum class Kind { CIRCUIT, RELAY_LINK }
    }

    /** "CIRC 12 BUILT $A~a,$B~b PURPOSE=GENERAL …" or "ORCONN $A~a CONNECTED ID=7"; anything else is null (TorReturn.swift `parse`). */
    fun parse(line: String): Event? {
        val words = line.trim().split(' ').filter { it.isNotEmpty() }
        if (words.size < 3) return null
        fun value(key: String): String = words.drop(2).firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)?.replace("\"", "") ?: ""
        return when (words[0]) {
            "CIRC" -> {
                val hops = if (words.size >= 4 && !words[3].contains('=')) words[3].split(',').size else 0
                Event(Event.Kind.CIRCUIT, words[1], words[2], hops, value("REASON"), value("PURPOSE"))
            }
            "ORCONN" -> Event(Event.Kind.RELAY_LINK, value("ID"), words[2], 0, value("REASON"))
            else -> null
        }
    }

    // MARK: An onion delivery's own events

    /** The address of one of this phone's own onion services whose descriptor reached a directory: Tor's "HS_DESC UPLOADED <address> …", lower case. Null for any other line. */
    fun onionUploaded(line: String): String? {
        val w = line.split(' ')
        if (w.size < 3 || w[0] != "HS_DESC" || w[1] != "UPLOADED" || w[2].isEmpty()) return null
        return w[2].lowercase(java.util.Locale.ROOT)
    }

    /**
     * A payer's descriptor event (HS_DESC REQUESTED, RECEIVED, FAILED) in a few calm words, with the milliseconds since the
     * delivery began reaching their phone: never the address, the directory or the relays (FieldLog's troubles read "failed"
     * as trouble, and a directory without a descriptor is Tor's routine). Null for anything else (TorReturn.swift).
     */
    fun onionDescriptorWords(line: String, ms: Long): String? {
        val w = line.split(' ')
        if (w.size < 3 || w[0] != "HS_DESC") return null
        val reason = w.firstOrNull { it.startsWith("REASON=") }?.let { " (" + it.removePrefix("REASON=").lowercase(java.util.Locale.ROOT) + ")" } ?: ""
        return when (w[1]) {
            "REQUESTED" -> "+$ms ms their address's descriptor asked of a directory"
            "RECEIVED" -> "+$ms ms their address's descriptor came"
            "FAILED" -> "+$ms ms a directory did not have their descriptor$reason; Tor asks another"
            else -> null
        }
    }

    /**
     * An onion circuit's step in the same words: a payer's to a directory, its introduction and its rendezvous, and this
     * phone's own rendezvous for a payer (`ms` null: said with no clock). Built and not built only (TorReturn.swift).
     */
    fun onionCircuitWords(e: Event, ms: Long?): String? {
        if (e.kind != Event.Kind.CIRCUIT || (e.status != "BUILT" && e.status != "FAILED")) return null
        val what = when (e.purpose) {
            "HS_CLIENT_HSDIR" -> "a circuit to a directory"
            "HS_CLIENT_INTRO" -> "the introduction circuit"
            "HS_CLIENT_REND" -> "the rendezvous circuit"
            "HS_SERVICE_REND" -> "this phone's rendezvous circuit for a payer"
            else -> return null
        }
        val why = if (e.reason.isEmpty()) "" else " (${e.reason.lowercase(java.util.Locale.ROOT)})"
        return (ms?.let { "+$it ms " } ?: "") + what + if (e.status == "BUILT") " built" else " not built$why"
    }

    /** Whether an event is an onion circuit's step ([onionCircuitWords] reads it): a payer's, or this phone's rendezvous for one. */
    fun isOnionCircuit(e: Event): Boolean = e.kind == Event.Kind.CIRCUIT && (e.purpose.startsWith("HS_CLIENT") || e.purpose == "HS_SERVICE_REND")

    /** A relay connection that opened, or a circuit that reached another relay: the set-up is getting somewhere. A failure is not. */
    fun isProgress(e: Event): Boolean = when (e.kind) {
        Event.Kind.CIRCUIT -> e.status == "EXTENDED" || e.status == "BUILT"
        Event.Kind.RELAY_LINK -> e.status == "CONNECTED"
    }

    /** The relay connections open now, by Tor's id, after this event. */
    fun openLinks(open: Set<String>, e: Event): Set<String> {
        if (e.kind != Event.Kind.RELAY_LINK || e.id.isEmpty()) return open
        return when (e.status) {
            "CONNECTED" -> open + e.id
            "FAILED", "CLOSED" -> open - e.id
            else -> open
        }
    }

    enum class OnDeadline { RESTART, ANOTHER_CIRCUIT }

    /**
     * Direct has had its patience (five seconds) and has no circuit (TorReturn.swift `onDirectDeadline`): with a relay
     * connection open, another circuit is asked for over it and the clock given two more rounds, since a restart throws
     * the open connection away with it; with none open, or after those, the restart as before.
     */
    fun onDirectDeadline(relayLinksOpen: Int, extensions: Int): OnDeadline =
        if (relayLinksOpen > 0 && extensions < 2) OnDeadline.ANOTHER_CIRCUIT else OnDeadline.RESTART

    // MARK: Directory info (REL-CONN-53)

    /** `status/enough-dir-info`: "1" enough, "0" not, anything else (a timeout's null above all) unknown, asked again. */
    fun dirInfoAnswer(value: String?): Boolean? = when (value?.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    /** How many times an unknown answer is asked again, a second apart. */
    const val DIR_INFO_ASKS = 5

    // MARK: The phone moving between networks (REL-CONN-08)

    /**
     * Is this a move from one network to another while there is one (TorReturn.swift `isHandoff`)? Wi-Fi to cellular,
     * another network, a VPN on or off. Not none to some (the network back) nor the first answer.
     */
    fun isHandoff(wasKind: String, nowKind: String, wasPrint: String, nowPrint: String): Boolean {
        val away = setOf("none", "unknown", "")
        if (wasKind in away || nowKind in away) return false
        return wasKind != nowKind || wasPrint != nowPrint
    }

    /** A move is acted on once it has held this long, so the path changes one move makes are one. */
    const val HANDOFF_SETTLE_MS: Long = 500

    /**
     * While a request that moves money is out, the move waits for it, looking again every second, as long as the
     * longest money request may take (a melt, 90 s; its bridge 100 s), not less (review L1).
     */
    const val HANDOFF_MONEY_WAIT_MS: Long = 100_000

    /** A gap of no network this short between two networks is a move too (review L5; TorReturn.swift `handoffGap`). */
    const val HANDOFF_GAP_MS: Long = 1_500

    fun isHandoffAcrossGap(lastKind: String, lastPrint: String, nowKind: String, nowPrint: String, gapMs: Long): Boolean =
        gapMs in 0 until HANDOFF_GAP_MS && isHandoff(lastKind, nowKind, lastPrint, nowPrint)

    enum class OnHandoff { NOTHING, WAIT, RESTART }

    /**
     * What a move between networks does to Tor (TorReturn.swift `onHandoff`): its network off and on (`nudge`), never
     * SIGNAL NEWNYM, whose new circuits ride the same half-open guard connections. Only while Tor is up, in front and
     * has its link; never with money out, which it waits for and never cuts.
     */
    fun onHandoff(ready: Boolean, parked: Boolean, hasLink: Boolean, moneyOut: Boolean, waitedMs: Long): OnHandoff {
        if (!ready || parked || !hasLink) return OnHandoff.NOTHING
        if (!moneyOut) return OnHandoff.RESTART
        return if (waitedMs < HANDOFF_MONEY_WAIT_MS) OnHandoff.WAIT else OnHandoff.NOTHING
    }

    // MARK: Polling (PERF-APP-07)

    /**
     * How long to wait before looking again for something Tor is about to make (its control link, its SOCKS
     * listener): at once, then 25, 50, 100 ms and doubling, never more than `capMs` (TorReturn.swift `pollDelay`).
     * They were a fixed 250 ms and a whole second.
     */
    fun pollDelayMs(attempt: Int, capMs: Long): Long {
        if (attempt <= 0) return 0
        return minOf(capMs, 25L shl minOf(attempt - 1, 16))
    }
}
