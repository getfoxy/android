package io.islandbitcoin.foxy.tor

import io.islandbitcoin.foxy.debug.Log

/** A scheduled run that may be called off. */
fun interface Cancel {
    fun cancel()
}

/** Where the machine runs: one thread (the main looper on a phone), a clock in ms, and timers. */
interface TorScheduler {
    fun now(): Long
    fun post(r: () -> Unit)
    fun after(ms: Long, r: () -> Unit): Cancel
}

/**
 * Tor's control link as the machine uses it. Every call answers once, on the
 * scheduler: with Tor's reply, or empty (`false`, `null`) after `timeoutMs`.
 */
interface TorControl {
    fun setConf(settings: List<Pair<String, String>>, timeoutMs: Long = 10_000, done: (ok: Boolean, message: String) -> Unit)
    fun getInfo(key: String, timeoutMs: Long = 10_000, done: (String?) -> Unit)
    fun extendCircuit(timeoutMs: Long = 5_000, done: (Boolean) -> Unit)

    /**
     * `ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,<target>` ([TorOnion.isTarget]):
     * the new service id (56 characters, no ".onion"), or null (TorService.swift
     * `addOnion`). A control link that cannot make one answers null.
     */
    fun addOnion(target: String, timeoutMs: Long = 20_000, done: (String?) -> Unit) = done(null)

    /** `DEL_ONION <id>`, answered by nobody (TorService.swift `removeOnion`). */
    fun delOnion(serviceId: String) {}

    /**
     * `DEL_ONION <id>`, and whether Tor answered it at all (an OK, or no such address): false for no answer, or no link,
     * so the end is sent again (OnionLedger, REL-CONN-31). A control link that cannot tell sends it and answers true.
     */
    fun delOnionAnswered(serviceId: String, timeoutMs: Long = 10_000, done: (Boolean) -> Unit) {
        delOnion(serviceId)
        done(true)
    }

    /**
     * `SIGNAL <name>`: whether Tor answered 250 (TorService.swift `rebuild`, SIGNAL
     * NEWNYM, 4 s). A control link that cannot send one answers false.
     */
    fun signal(name: String, timeoutMs: Long = 4_000, done: (Boolean) -> Unit) = done(false)

    /**
     * `SETEVENTS STATUS_CLIENT CIRC ORCONN` (TorService.swift `watchCircuits`): Tor's circuit and relay-connection
     * events on this link from now on, STATUS_CLIENT kept. Whether Tor took it; a link that cannot answers false.
     */
    fun watchCircuits(timeoutMs: Long = 5_000, done: (Boolean) -> Unit) = done(false)

    /**
     * `CLOSECIRCUIT <id>` (TorService.swift `closeCircuits`, iOS Build 34): whether Tor answered 250. A control link that
     * cannot send one answers false.
     */
    fun closeCircuit(id: String, timeoutMs: Long = 5_000, done: (Boolean) -> Unit) = done(false)

    /** The link is let go (a relaunch, or its daemon ended): its worker stops; nothing more is asked of it. */
    fun close() {}
}

/** Tor itself: tor-android's TorService in this process, bound, never in the foreground. */
interface TorDaemon {
    /**
     * Write `torrc` and start Tor. Then, on the scheduler, [TorMachine.controlReady]
     * once the control link is up, or [TorMachine.daemonFinished] when Tor
     * would not start or its thread ended.
     */
    fun launch(torrc: String)

    /** Tor's thread has ended (it would not start, or it stopped). */
    val finished: Boolean

    /** A relay list saved by an earlier run: not the first setup. */
    fun hasRelayList(): Boolean

    /** Where Tor keeps its cache, which the directory seed's marker sits in. */
    fun seedDir(): java.io.File?
}

/**
 * Tor in this process: start, ready, the transport ladder, stuck detection,
 * park and resume, restart. A port of Foxy/Tor/TorService.swift, with Android
 * standing in for iOS where they differ:
 *
 * - tor-android owns the control link (a Unix control socket only this app can
 *   open, authenticated by it); Foxy uses that one link, so there is no
 *   reconnecting of links and no recovery of a listener iOS reclaimed. A link
 *   that does not answer a set-up's first command twice (4 s each, a second
 *   apart) is given up, and RETRY launches Tor again (REL-CONN-21).
 * - Tor runs in tor-android's bound service; when its thread ends, RETRY
 *   launches it again (tor-android can; iOS's TorThread cannot).
 * - no Orbot bypass (ANDROID-MAPPING decision 3): Orbot is "none".
 *
 * Kept from iOS: the SOCKS port read from `net/listeners/socks` (loopback only,
 * 20 tries a second apart, a generation guard, forgotten before anything that
 * can reopen the listener); ready only on a circuit with directory info and a
 * port; the ladder direct (three goes) → obfs4 → Snowflake with each
 * transport's patience and the extensions for a bootstrap still moving; the
 * stall watch on Tor's byte count; Tor off the network when Foxy is put away
 * and when the phone has no network, and a fresh set-up on every return.
 *
 * Every method runs on the scheduler's one thread.
 */
class TorMachine(
    private val sched: TorScheduler,
    private val daemon: TorDaemon,
    private val transports: PluggableTransports,
    private val memory: TransportMemory,
    private val release: Boolean,
    /** Whether the phone has any network now ('unknown' counts as yes). */
    private val hasNetwork: () -> Boolean,
    /** Tor connected: the open connection, if the person chose it, ends (S11). */
    private val onEstablished: () -> Unit = {},
    /** Tor's listener moved or Tor left the network: pooled connections to the old one go. */
    private val onPortForgotten: () -> Unit = {},
    /**
     * Tor took a request for new circuits (NEWNYM): idle pooled connections ride circuits it has retired and go, none
     * in flight is cut (REL-CONN-23; TorService.swift's `Route.letJobsGo`).
     */
    private val onNewCircuits: () -> Unit = {},
    /**
     * Tor took NEWNYM, and only then (not a move between networks): the page's spare rides a retired circuit and is let go
     * (iOS Build 34 TorService `newCircuits` → the page's `_newCircuits`; outside review of Build 31, M3).
     */
    private val onNewnym: () -> Unit = {},
) {
    companion object {
        /** The only SOCKS login [closeCircuits] closes: a case screen's watch (ReplyWatches.circuitName). */
        val WATCH_LOGIN = Regex("reply-w-[0-9a-f]{16}")
        /** A circuit id as Tor gives it: digits only. */
        val CIRCUIT_ID = Regex("[0-9]{1,16}")
        /** The longest a relaunch for a control link given up while Tor was up waits for money out over it. */
        const val WEDGED_MONEY_WAIT_MS: Long = 20_000
        /** About twenty seconds of asking for the SOCKS listener at [TorReturn.pollDelayMs]'s pace (PERF-APP-07). */
        const val SOCKS_READS = 26
        const val STALL_AFTER_MS: Long = 5_000
        const val DIRECT_TRIES_MAX = 2

        /**
         * A set-up's first command (`DisableNetwork 1`) is waited on for its own deadline, [CONTROL_ANSWER_MS], and
         * asked once more [CONTROL_RETRY_MS] later before the link is given up (REL-CONN-21). A separate three-second
         * timer used to run beside the command's own four: a reply at 3.1 s under a cold start's load was taken for no
         * reply, the set-up said it failed and the network was left off. [CONTROL_WAIT_MS] is the whole wait.
         */
        const val CONTROL_ANSWER_MS: Long = 4_000
        const val CONTROL_RETRY_MS: Long = 1_000
        const val CONTROL_WAIT_MS: Long = CONTROL_ANSWER_MS + CONTROL_RETRY_MS + CONTROL_ANSWER_MS

        /**
         * A RETRY or RESTART TOR this soon after a set-up began joins it
         * instead of starting another (ENG-652). Every set-up switches Tor's
         * network off, which kills the circuits the one before it was
         * building, and Tor blames their guards: three stacked inside a second
         * (a return, the next activity's start, a restart) left every primary
         * guard "not reachable", and Tor held each new stream "waiting for
         * circuit" until the SOCKS handshake timed out, 30 s, with a circuit
         * established.
         */
        const val SET_UP_JOIN_MS: Long = 4_000

        /** What [TorControl.setConf] says when its deadline passed with no reply (JtorctlControl's empty answer). */
        const val NO_ANSWER = "no answer"
    }

    /** Told on every change the page should hear, on the scheduler. */
    var onChange: (() -> Unit)? = null

    /** A debug build's forced transport (`FoxyForceTransport`), for the exit test. */
    var forced: TorTransport? = null

    private var launched = false
    private var control: TorControl? = null
    /**
     * The daemon's control link never came ([noControl]), or a call on it never came back
     * ([controlWedged]). A RETRY or RESTART then launches Tor again: the link is not asked for
     * a second time on the same daemon, so without this Tor stayed down until Foxy was
     * force-quit (audit 2026-11-23). iOS reconnects its control link instead.
     */
    private var controlGaveUp = false
    @Volatile var ready = false
        private set
    @Volatile var socksPort = 0
        private set
    private var circuitUp = false
    /** Not until Tor says "1" or ENOUGH_DIR_INFO: a timeout is not enough (REL-CONN-53). */
    private var dirInfo = false
    var everUp = false
        private set
    var firstSetup = false
        private set
    private var failed = false
    var progress = 0
        private set
    var transport = TorTransport.DIRECT
        private set
    private var tried = mutableSetOf<TorTransport>()
    private var armedAt = 0L
    private var progressAtArm = 0
    private var bootEventAt = Long.MIN_VALUE / 2
    private var bootSaid = 0
    private var extensions = 0
    private var deadline: Cancel? = null

    /** The tests': whether Tor has said a circuit is up, and whether the set-up's deadline is armed. */
    internal val circuitSaidUp: Boolean get() = circuitUp
    internal val deadlineArmed: Boolean get() = deadline != null
    private var lifeAt = 0L
    private var stuckTold = false
    private var lifeTicking = false
    private var keepClock = false
    private var clockKeptFor = -1
    private var setUpGen = 0
    private var setUpPending = false
    private var setUpAt = Long.MIN_VALUE / 2
    /**
     * Whether a CIRCUIT_ESTABLISHED now is about Tor's network as it is: false
     * from a `DisableNetwork 1` until the `DisableNetwork 0` after it is
     * answered. Tor writes an event on the control link before its reply to a
     * later command, and the network being off builds nothing, so an event
     * heard in between is about circuits that `DisableNetwork 1` closed.
     */
    private var circuitsCount = true
    var parked = false
        private set

    /**
     * The control link on which Tor answered "off the network" as Foxy was put away. A return on that same link has
     * nothing to switch off, and its set-up goes straight to the settings: one round trip less (PERF-APP-07,
     * TorService.swift `offOnLink`/`alreadyOff`). Cleared by anything that switches the network on.
     */
    private var offOnLink: TorControl? = null

    /**
     * Which Tor daemon this is: one more each time one is launched, and each
     * time one's thread ends. Every onion address lives in the daemon that made
     * it (Flags=Detach ties it to the daemon, not the control link), so an
     * address made under an older number is gone whatever its listener says
     * (DeliveryBridge's spare and open inbox). iOS has no relaunch, so no
     * counterpart.
     */
    @Volatile var daemonGeneration = 0
        private set
    private var socksGen = 0
    private var socksReadingGen = -1
    private var blackout = false
    private var directTries = 0
    private var offForBlackout = false
    private var networkBackAt = Long.MIN_VALUE / 2
    private var nudgedEventAt: Long? = null
    /** When Tor's network was last switched off and on by [nudge], for any reason (TorService.swift `nudgedAt`). */
    private var nudgedAt: Long? = null
    /** When a return last brought a parked Tor back on the network (TorService.swift `broughtBackAt`). */
    private var broughtBackAt: Long? = null
    /** The relay connections Tor has open now, by its id for them (ORCONN, REL-CONN-21). */
    private var openLinks: Set<String> = emptySet()
    /** The tests': how many relay connections are open. */
    internal val relayLinksOpen: Int get() = openLinks.size
    /** Moves with every move between networks: a later one replaces one still settling (REL-CONN-08). */
    private var handoffGen = 0
    private var stallWatching = false
    private var stallAsking = false
    private var stallOn = false
    private var stallGen = 0
    private var stallBytes: Long? = null
    private var stallSince = 0L
    private var stallSawData = false

    val isRunning: Boolean get() = ready

    val stopped: Boolean get() = launched && daemon.finished

    /** "up", "connecting", "failed", "stuck" or "stopped" (TorService.swift `state`). */
    val state: String
        get() = when {
            ready -> "up"
            stopped -> "stopped"
            failed -> "failed"
            stuck -> "stuck"
            else -> "connecting"
        }

    val stuck: Boolean
        get() = TorStuck.offered(
            TorStuck.connecting(running = launched, ready = ready, failed = failed, stopped = stopped, parked = parked, offNetwork = offForBlackout),
            hasLink = control != null,
            quietMs = sched.now() - lifeAt,
            bytesCounted = transport == TorTransport.DIRECT,
            snowflake = transport == TorTransport.SNOWFLAKE,
        )

    private fun changed() {
        onChange?.invoke()
    }

    private fun noteLife() {
        lifeAt = sched.now()
    }

    // MARK: Starting

    /** Start Tor; or, if it is running without a circuit, try again now. */
    fun start() {
        if (ready) return
        // asked before `failed` is cleared: a failed set-up is never joined (ROUTE.md)
        val join = joinable()
        failed = false
        when {
            !launched -> {
                changed()
                launch()
            }
            stopped -> relaunch("Tor had stopped")
            controlGaveUp -> relaunch("Tor's control link was given up")
            control == null -> {
                armDeadline()
                changed()
            }
            join -> Log.line("[foxy] tor: retrying — a set-up began ${sched.now() - setUpAt}ms ago; joining it")
            else -> setUp("retrying")
        }
    }

    /**
     * A set-up began less than [SET_UP_JOIN_MS] ago and is still going: not
     * failed, not parked, not off for want of a network, its link up. Another
     * now would only switch the network off under the circuits it is building.
     */
    private fun joinable(): Boolean =
        launched && !ready && !failed && !parked && !offForBlackout && !setUpPending && control != null &&
            sched.now() - setUpAt < SET_UP_JOIN_MS

    /**
     * RESTART TOR and RETRY: a full set-up, keeping the fallback clock and the
     * transports already tried (TorService.swift `restart`). Not over a set-up
     * that began a moment ago because the network came back.
     */
    fun restart(reason: String) {
        if (ready) return
        if (!launched) return start()
        if (stopped) return relaunch(reason)
        if (controlGaveUp) return relaunch("$reason; Tor's control link was given up")
        if (parked) return setUp(reason)
        if (sched.now() - networkBackAt < 4_000 && control != null) {
            Log.line("[foxy] tor: $reason — already setting up, the network came back a moment ago")
            return
        }
        if (joinable()) {
            Log.line("[foxy] tor: $reason — a set-up began ${sched.now() - setUpAt}ms ago; joining it")
            return
        }
        Log.line("[foxy] tor: restarting ($reason): a new set-up")
        noteLife()
        keepClock = true
        failed = false
        if (deadline == null) armDeadline()
        changed()
        setUp(reason)
    }

    /**
     * A new daemon for one whose thread ended. `parked` is left as it is: a
     * RETRY while Foxy is away (the page's `torRetry` keeps running in the
     * background) launches Tor off the network (`DisableNetwork 1` in its
     * torrc, so it never connects; `controlReady` sends it again the moment
     * its link is up); the return sets it up.
     */
    private fun relaunch(reason: String) {
        Log.line(if (parked) "[foxy] tor: $reason; starting Tor again, off the network until Foxy comes back" else "[foxy] tor: $reason; starting Tor again")
        control?.close()
        control = null
        /* the old daemon may still be alive (a wedged link): its port is not the new one's, so nothing is marked up on it
         * and pooled connections to it go; and its pluggable transports end with it (RT-AND4) */
        forgetSocksPort()
        transports.stopAll()                      // whatever the transport (REL-CONN-19)
        controlGaveUp = false
        launched = false
        ready = false
        circuitUp = false
        dirInfo = false                           // a new daemon says its own (review M3)
        failed = false
        changed()
        launch()
        if (parked) {
            // nothing is set up while away, so there is no bootstrap to time
            deadline?.cancel()
            deadline = null
        }
    }

    private fun launch() {
        daemonGeneration += 1
        launched = true
        circuitsCount = true
        transport = forced ?: memory.remembered
        /* Put away: Tor boots off the network, and no pluggable transport is started for it. One started here dialled
         * its broker and bridges with Foxy in the background for as long as it stayed there; the return's set-up starts
         * the transport and applies its settings (REL-CONN-19, FOXY-MED-84: launch and relaunchWhenQuiet while parked). */
        var settings = if (parked && transport != TorTransport.DIRECT) emptyList() else transportSettings(transport)
        if (settings == null) {
            transport = TorTransport.DIRECT
            settings = emptyList()
        }
        tried = mutableSetOf(transport)
        blackout = !hasNetwork()
        directTries = 0
        firstSetup = !daemon.hasRelayList()
        if (firstSetup) Log.line("[foxy] tor: no relay list saved yet: the first setup")
        if (transport != TorTransport.DIRECT) Log.line("[foxy] tor: starting through ${transport.wire}")
        armDeadline()
        noteLife()
        if (!lifeTicking) {
            lifeTicking = true
            lifeTick()
        }
        Log.line(if (parked) "[foxy] tor starting off the network; it chooses its SOCKS port" else "[foxy] tor starting; it chooses its SOCKS port")
        // away: Tor boots with its network off, so a control link that never comes leaves it offline
        daemon.launch(TorConfig.torrc(release, settings, offline = parked))
    }

    /** tor-android's control link is up. */
    fun controlReady(ctrl: TorControl) {
        control = ctrl
        offOnLink = null
        noteLife()
        // a new daemon's link: the last one's addresses went with it; the same daemon's: its ends not taken go now (REL-CONN-31)
        if (onionsOfDaemon != daemonGeneration) {
            onions.forget()
            onionsOfDaemon = daemonGeneration
        } else {
            tidyOnions(ctrl)
        }
        if (parked) {
            // put away before the link came up: Tor goes off the network now and
            // nothing is set up until Foxy comes back (Android keeps the process
            // running where iOS suspends it, so a late bootstrap would stay online)
            setUpPending = false
            val gen = setUpGen
            circuitsCount = false
            ctrl.setConf(listOf("DisableNetwork" to "1"), 4_000) { ok, message ->
                if (gen == setUpGen && parked) {
                    transports.stopAll()          // whatever the transport: none runs while away (REL-CONN-19)
                    Log.line(if (ok) "[foxy] tor: off the network; Foxy was put away before its control link came up" else "[foxy] tor: could not switch its network off ($message)")
                }
            }
            // the watch runs from here on (it rests while parked); the set-up on the return turns it on
            watchForStall()
            changed()
            return
        }
        askDirInfo(ctrl)
        // the circuit and relay-connection events, a moment after tor-android asked for its own STATUS_CLIENT (REL-CONN-21)
        sched.after(1_000) { if (control === ctrl) watchCircuits(ctrl) }
        // where Tor has got to, asked rather than waited for: a link that came up late heard no steps
        ctrl.getInfo("status/bootstrap-phase", 5_000) { line ->
            if (control !== ctrl || line == null) return@getInfo
            val p = Regex("PROGRESS=(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@getInfo
            if (p <= 0) return@getInfo
            Log.line("[foxy] tor: already at $p% when the control link came up")
            bootSaid = maxOf(bootSaid, p)
            bootEventAt = sched.now()
            if (p > progress && p < 100) {
                progress = p
                changed()
            }
        }
        readSocksPort()
        stallReset()
        watchForStall()
        if (setUpPending) {
            setUpPending = false
            setUp("control link connected")
        }
        changed()
    }

    /** tor-android started but no control link came within its wait: Foxy says it could not connect. */
    fun noControl(why: String) {
        Log.line("[foxy] tor: $why")
        controlGaveUp = true
        fail()
    }

    /**
     * A call on [ctrl] has not come back long after its deadline: its one worker is stuck, and
     * every later call would wait behind it. Given up like a link that never came: the next
     * RETRY or RESTART launches Tor again; one not up yet is said to have failed now.
     */
    fun controlWedged(ctrl: TorControl) {
        if (ctrl !== control || controlGaveUp) return
        Log.line("[foxy] tor: a call on the control link never came back; giving the link up")
        controlGaveUp = true
        if (!ready) return fail()
        /* Up, but with no control link Tor cannot be set up, parked or asked for a circuit again, and start/restart return
         * while ready (review of 2026-11-23): it is taken as not up, and launched again once no money is out over it,
         * [WEDGED_MONEY_WAIT_MS] at the most. */
        ready = false
        circuitUp = false
        changed()
        relaunchWhenQuiet(sched.now())
    }

    /** Whether money is out over the route now (the bridge's money in flight); set by Tor. */
    var moneyOut: () -> Boolean = { false }

    /** Parked or not: a launch while parked starts no pluggable transport (`launch`, REL-CONN-19). */
    private fun relaunchWhenQuiet(since: Long) {
        if (!controlGaveUp || stopped || !launched) return
        if (moneyOut() && sched.now() - since < WEDGED_MONEY_WAIT_MS) {
            sched.after(1_000) { relaunchWhenQuiet(since) }
            return
        }
        relaunch("Tor's control link was given up while it was up")
    }

    /** Tor's thread ended, or it never started. */
    fun daemonFinished(why: String) {
        Log.line("[foxy] tor: stopped ($why)")
        // its onion addresses ended with it
        daemonGeneration += 1
        control?.close()
        control = null
        ready = false
        circuitUp = false
        forgetSocksPort()
        deadline?.cancel()
        deadline = null
        changed()
    }

    // MARK: Events

    /**
     * A STATUS_CLIENT event, as tor-android hands it on: `severity action
     * KEY=value ...` (control-spec "Status events").
     */
    fun statusEvent(data: String) {
        val parts = splitEvent(data)
        if (parts.size < 2) return
        val severity = parts[0]
        val action = parts[1]
        val args = parts.drop(2).mapNotNull { a ->
            val i = a.indexOf('=')
            if (i <= 0) null else a.substring(0, i) to a.substring(i + 1).trim('"')
        }.toMap()
        when {
            action == "CIRCUIT_ESTABLISHED" -> {
                noteLife()
                if (!circuitsCount) {
                    Log.line("[foxy] tor: a circuit from before the network went off; not counted")
                    return
                }
                established()
            }
            action == "CIRCUIT_NOT_ESTABLISHED" -> {
                noteLife()
                lost()
            }
            action == "ENOUGH_DIR_INFO" || action == "NOT_ENOUGH_DIR_INFO" -> {
                noteLife()
                dirInfoChanged(action == "ENOUGH_DIR_INFO")
            }
            action == "BOOTSTRAP" && severity == "WARN" -> {
                val reason = args["REASON"] ?: return
                if (lastTrouble != reason) {
                    lastTrouble = reason
                    Log.line("[foxy] tor: not getting through at ${args["PROGRESS"] ?: "?"}% — $reason (${args["COUNT"] ?: "?"} so far)")
                }
            }
            action == "BOOTSTRAP" -> {
                val p = args["PROGRESS"]?.toIntOrNull() ?: return
                noteLife()
                bootEventAt = sched.now()
                bootSaid = maxOf(bootSaid, p)
                if (p <= progress) return
                progress = p
                daemon.seedDir()?.let { TorSeed.reached(p, it) }
                changed()
            }
        }
    }

    private var lastTrouble: String? = null

    /** Words split on spaces, a quoted value kept whole. */
    internal fun splitEvent(data: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quoted = false
        for (c in data) {
            when {
                c == '"' -> {
                    quoted = !quoted
                    cur.append(c)
                }
                c == ' ' && !quoted -> {
                    if (cur.isNotEmpty()) out.add(cur.toString())
                    cur.clear()
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun established() {
        circuitUp = true
        if (parked) return
        if (setUpPending) return
        if (!dirInfo) {
            if (!ready) Log.line("[foxy] tor: circuit up, waiting for directory info")
            return
        }
        if (socksPort == 0) {
            if (!ready) Log.line("[foxy] tor: circuit up, reading its SOCKS port")
            readSocksPort()
            return
        }
        deadline?.cancel()
        deadline = null
        if (ready) return
        ready = true
        // the route is open: inboxes waiting to ask a relay again ask it now (NostrInbox.routeOpened, R2-L1)
        io.islandbitcoin.foxy.nostr.NostrInbox.routeOpened()
        everUp = true
        directTries = 0
        daemon.seedDir()?.let { TorSeed.proven(it) }
        firstSetup = false
        bootSaid = 0
        failed = false
        progress = 100
        if (blackout && transport != TorTransport.DIRECT) {
            Log.line("[foxy] tor: ${transport.wire} got through, but the phone was off the network on the way here — not remembering it")
            memory.remembered = TorTransport.DIRECT
        } else if (forced == null) {
            memory.remembered = transport
        }
        blackout = false
        tried = mutableSetOf(transport)
        // continuing unprotected lasts until Tor can carry the traffic
        onEstablished()
        Log.line("[foxy] tor: circuit established")
        changed()
    }

    /** Silent to the person, but the route closes at once until a circuit is back. */
    private fun lost() {
        circuitUp = false
        if (!ready) return
        ready = false
        Log.line("[foxy] tor: circuit lost, reconnecting")
        armDeadline()
        changed()
    }

    private fun fail() {
        deadline?.cancel()
        deadline = null
        if (ready || failed) return
        failed = true
        Log.line("[foxy] tor: could not connect")
        changed()
    }

    /**
     * Whether Tor has the directory info to build circuits: "1" or "0" is the answer, and anything else (a timeout's
     * null) is asked again a second later, [TorReturn.DIR_INFO_ASKS] times at most, while `ctrl` is still the link.
     * A timeout used to read as enough, `v != "0"` (REL-CONN-53).
     */
    private fun askDirInfo(ctrl: TorControl, tries: Int = 0) {
        ctrl.getInfo("status/enough-dir-info") { v ->
            if (control !== ctrl) return@getInfo
            val enough = TorReturn.dirInfoAnswer(v)
            if (enough != null) {
                dirInfoChanged(enough)
            } else if (tries + 1 < TorReturn.DIR_INFO_ASKS) {
                sched.after(1_000) { askDirInfo(ctrl, tries + 1) }
            }
        }
    }

    /** Tor's circuit and relay-connection events on `ctrl` (REL-CONN-21; TorService.swift `watchCircuits`). */
    private fun watchCircuits(ctrl: TorControl) {
        ctrl.watchCircuits { took -> if (!took && control === ctrl) Log.line("[foxy] tor: no circuit events from Tor") }
    }

    /**
     * A CIRC or ORCONN event, as tor-android's link hands it on ("CIRC 12 EXTENDED …"): relay connections opening count
     * as life, so a set-up building its circuit is not called stuck, and the ones open are kept for direct's patience
     * ([TorReturn.onDirectDeadline]). Names no relay (REL-CONN-21).
     */
    fun circuitEvent(line: String) {
        val e = TorReturn.parse(line) ?: return
        openLinks = TorReturn.openLinks(openLinks, e)
        if (TorReturn.isProgress(e)) noteLife()
    }

    private fun dirInfoChanged(enough: Boolean) {
        if (enough == dirInfo) return
        dirInfo = enough
        if (enough) {
            Log.line("[foxy] tor: directory info complete")
            if (circuitUp) established()
        } else if (ready) {
            ready = false
            Log.line("[foxy] tor: directory info incomplete; new circuits wait for it")
            armDeadline()
            changed()
        }
    }

    // MARK: The SOCKS port

    /** Asked until Tor answers, one read per listener at a time (TorService.swift:204-229). */
    private fun readSocksPort(attempt: Int = 0, asked: Int? = null) {
        val ctrl = control ?: run {
            socksReadingGen = -1
            return
        }
        val gen = asked ?: socksGen
        if (gen != socksGen) return
        if (asked == null) {
            if (socksReadingGen == gen) return
            socksReadingGen = gen
        }
        ctrl.getInfo("net/listeners/socks", 3_000) { value ->
            if (gen != socksGen) return@getInfo
            val port = value?.let { loopbackPort(it) } ?: 0
            if (port == 0) {
                if (attempt < SOCKS_READS) {
                    // 25, 50, 100 ms … up to a second, where it was a second each time (PERF-APP-07)
                    sched.after(TorReturn.pollDelayMs(attempt + 1, 1_000)) { readSocksPort(attempt + 1, gen) }
                } else {
                    socksReadingGen = -1
                    Log.line("[foxy] tor: reports no SOCKS listener")
                }
                return@getInfo
            }
            socksReadingGen = -1
            if (port != socksPort) Log.line("[foxy] tor: SOCKS on 127.0.0.1:$port")
            socksPort = port
            if (circuitUp) established()
        }
    }

    /** "127.0.0.1:53211", quoted, the first of any listed. Loopback only. */
    internal fun loopbackPort(raw: String): Int? {
        val first = raw.replace("\"", "").trim().split(' ').firstOrNull() ?: return null
        val prefix = "127.0.0.1:"
        if (!first.startsWith(prefix)) return null
        val port = first.removePrefix(prefix).toIntOrNull() ?: return null
        return if (port in 1..65535) port else null
    }

    /** Before anything that can make Tor close and reopen its listener: no request goes to a port until Tor says it is its own. */
    private fun forgetSocksPort() {
        socksPort = 0
        socksGen += 1
        onPortForgotten()
        if (ready) {
            ready = false
            changed()
        }
    }

    // MARK: Set-up, park, resume

    /**
     * A private connection set up on the daemon that is already running, the
     * way launch sets one up (TorService.swift:463-571): not ready, no port,
     * network off, the transport started fresh, its settings applied, network
     * on, the port read again, a circuit asked for, ready on Tor's own
     * CIRCUIT_ESTABLISHED.
     */
    fun setUp(reason: String) {
        if (parked) {
            Log.line("[foxy] tor: $reason — waiting for Foxy to come back")
            return
        }
        if (!launched) return start()
        setUpGen += 1
        val gen = setUpGen
        setUpAt = sched.now()
        val keep = keepClock
        keepClock = false
        clockKeptFor = if (keep) gen else -1
        noteLife()
        stallOff()
        if (!keep) {
            deadline?.cancel()
            deadline = null
        }
        ready = false
        circuitUp = false
        failed = false
        everUp = false
        socksPort = 0
        socksGen += 1
        onPortForgotten()
        progress = 0
        if (!keep) tried = mutableSetOf(transport)
        changed()
        val ctrl = control ?: run {
            setUpPending = true
            armDeadline()
            return
        }
        // this set-up runs on the link there is: none waits for a link any more (iOS 4b94612b)
        setUpPending = false
        if (!hasNetwork()) {
            offForBlackout = true
            Log.line("[foxy] tor: $reason — the phone has no network; off it until there is one")
            circuitsCount = false
            ctrl.setConf(listOf("DisableNetwork" to "1"), 4_000) { _, _ -> }
            return
        }
        /* the network is there: off for a blackout no longer, so the next one is acted on (`networkWentAway`), not taken for
         * one already dealt with (iOS 4b94612b, red team 2026-11-23) */
        offForBlackout = false
        Log.line("[foxy] tor: setting up a private connection ($reason) through ${transport.wire}")
        circuitsCount = false
        /* Off the network already, on this very link, since Foxy was put away: nothing to switch off. Direct only, where
         * the settings change nothing; a bridge's start keeps its full order (TorService.swift `alreadyOff`). */
        val alreadyOff = transport == TorTransport.DIRECT && offOnLink === ctrl
        offOnLink = null
        if (alreadyOff) {
            Log.line("[foxy] tor: off the network since Foxy was put away; straight to its settings")
            return networkOff(gen, ctrl)
        }
        firstCommand(gen, ctrl, tries = 0)
    }

    /**
     * The set-up's first command, `DisableNetwork 1`, on its own deadline ([CONTROL_ANSWER_MS]): its answer, a yes or
     * a refusal, goes on to the settings; no answer is asked once more after [CONTROL_RETRY_MS], and a second silence
     * gives the link up, so RETRY launches Tor again rather than set up on a link that says nothing (REL-CONN-21).
     */
    private fun firstCommand(gen: Int, ctrl: TorControl, tries: Int) {
        ctrl.setConf(listOf("DisableNetwork" to "1"), CONTROL_ANSWER_MS) { ok, message ->
            if (gen != setUpGen || control !== ctrl) return@setConf
            if (ok || message != NO_ANSWER) return@setConf networkOff(gen, ctrl)
            if (tries < 1) {
                Log.line("[foxy] tor: the control link did not answer in ${CONTROL_ANSWER_MS / 1000}s; asking once more")
                sched.after(CONTROL_RETRY_MS) { if (gen == setUpGen && control === ctrl) firstCommand(gen, ctrl, tries + 1) }
                return@setConf
            }
            Log.line("[foxy] tor: the control link is not answering")
            controlGaveUp = true
            fail()
        }
    }

    private fun networkOff(gen: Int, ctrl: TorControl) {
        setUpProgress(10)
        watchCircuits(ctrl)                       // again on every set-up: SETEVENTS replaces, and is cheap
        transports.stopAll()                      // one left from before a switch to direct too (REL-CONN-19)
        val settings = transportSettings(transport)
        if (settings == null) {
            // this transport will not start now: on with the network, and the next one
            networkOn(gen, ctrl) { deadlineExpired() }
            return
        }
        setUpProgress(20)
        if (clockKeptFor != gen) armDeadline()
        // networkOn keeps the network off if a newer set-up, a put-away or the network going has taken over
        apply(settings, ctrl) { networkOn(gen, ctrl) }
    }

    private fun networkOn(gen: Int, ctrl: TorControl, then: (() -> Unit)? = null) {
        // never on for a set-up something newer superseded: that could be Foxy put away (S21)
        if (gen != setUpGen) return
        offOnLink = null
        ctrl.setConf(listOf("DisableNetwork" to "0")) { ok, _ ->
            if (gen != setUpGen) return@setConf
            circuitsCount = true
            if (!ok) Log.line("[foxy] tor: could not switch the network back on")
            openLinks = emptySet()
            stallReset()
            setUpProgress(30)
            askDirInfo(ctrl)
            readSocksPort()
            if (then == null) {
                if (clockKeptFor != gen) armDeadline()
                askForCircuit(gen)
            } else {
                then()
            }
        }
    }

    /** One general circuit asked for, every 5 s until Tor announces one: after a long idle it may predict none. */
    private fun askForCircuit(gen: Int) {
        if (gen != setUpGen || ready || circuitUp) return
        val ctrl = control ?: return
        ctrl.extendCircuit(5_000) { }
        sched.after(5_000) { askForCircuit(gen) }
    }

    private fun setUpProgress(p: Int) {
        if (p <= progress || p >= 100) return
        progress = p
        changed()
    }

    /**
     * Foxy is going to the background: Tor comes off the network now, so it has
     * no connection to lose and nothing to hold against a guard
     * (TorService.swift `backgrounded`). `done` once Tor answered or 4 s passed.
     */
    fun backgrounded(done: () -> Unit) {
        val ctrl = control
        if (!launched || parked) return done()
        if (stopped) {
            // a Tor whose thread ended has nothing on the network to take off, so
            // no DisableNetwork; it is still marked away, so a RETRY before the
            // return launches the new Tor off the network (`relaunch`)
            parked = true
            setUpGen += 1
            setUpPending = false
            stallOff()
            deadline?.cancel()
            deadline = null
            Log.line("[foxy] tor: put away while stopped; a new Tor stays off the network until Foxy comes back")
            changed()
            return done()
        }
        if (ctrl == null) {
            // Tor is starting and its control link is not up yet: parked now, so
            // `controlReady` takes it off the network the moment the link arrives
            parked = true
            setUpGen += 1
            setUpPending = false
            stallOff()
            deadline?.cancel()
            deadline = null
            ready = false
            circuitUp = false
            Log.line("[foxy] tor: put away before its control link came up; off the network once it does")
            changed()
            return done()
        }
        parked = true
        setUpGen += 1
        val gen = setUpGen
        setUpPending = false
        circuitsCount = false
        stallOff()
        deadline?.cancel()
        deadline = null
        ready = false
        circuitUp = false
        socksPort = 0
        socksGen += 1
        onPortForgotten()
        changed()
        openLinks = emptySet()
        ctrl.setConf(listOf("DisableNetwork" to "1"), 4_000) { ok, message ->
            if (gen == setUpGen && parked) {
                transports.stopAll()              // whatever the transport (REL-CONN-19)
                // Tor said it is off, on this link: the return has nothing to switch off (`setUp`, alreadyOff)
                if (ok) offOnLink = ctrl
                Log.line(if (ok) "[foxy] tor: off the network while Foxy is in the background" else "[foxy] tor: could not switch its network off ($message)")
            }
            done()
        }
    }

    /**
     * The app came forward after `awayS` seconds (TorService.swift:524-583): a
     * fresh set-up, unless the route is up and was on the network moments ago
     * ([TorReturn.returnFindsRouteUp]) or a set-up is running that a return
     * should leave to finish ([TorReturn.returnLeavesSetUpAlone]). A return
     * from parked is also where the page's unanswered askings count from
     * ([silentAskings]).
     */
    fun resumed(awayS: Long) {
        if (!launched) return
        val wasParked = parked
        val now = sched.now()
        val sinceBroughtBack = broughtBackAt?.let { now - it }
        parked = false
        if (wasParked) {
            broughtBackAt = now
            rebuild.returned()
            restartRule.returned()
        }
        if (stopped) return relaunch("back after ${awayS}s; Tor had stopped")
        // a link given up while away (no answer to a set-up, a wedged call): nothing can be set up on it (REL-CONN-21)
        if (controlGaveUp) return relaunch("back after ${awayS}s; Tor's control link was given up")
        val awayMs = awayS * 1_000
        if (TorReturn.returnFindsRouteUp(ready, wasParked, awayMs, sinceBroughtBack)) {
            Log.line("[foxy] tor: back after ${awayS}s and the circuit is up; nothing to set up")
            return
        }
        val age = if (setUpAt > Long.MIN_VALUE / 2) now - setUpAt else null
        if (TorReturn.returnLeavesSetUpAlone(
                wasParked = wasParked, awayMs = awayMs, failed = failed, stuck = stuck,
                setUpRunning = deadline != null || setUpPending, setUpAgeMs = age, quietMs = now - lifeAt,
            )
        ) {
            Log.line("[foxy] tor: back after ${awayS}s with a set-up already running" + (if (awayS < 1) "" else ", begun ${(age ?: 0) / 1000}s ago and still moving") + "; left alone")
            return
        }
        setUp("back after ${awayS}s")
    }

    // MARK: New circuits, when the ones Tor has carry nothing

    /**
     * [TorReturn.Rebuild] on the control link: `SIGNAL NEWNYM`, only while Tor
     * is up and Foxy is in front (TorService.swift:1958-1972). Nothing else is
     * touched: no restart, Tor's network stays on, its SOCKS listener open.
     */
    private val rebuild = TorReturn.Rebuild { done ->
        val ctrl = control
        if (!ready || parked || ctrl == null) return@Rebuild false
        ctrl.signal("NEWNYM", 4_000) { took ->
            // idle pooled connections ride the circuits Tor has just retired: they go, none in flight is cut (REL-CONN-23)
            if (took) onNewCircuits()
            if (took) onNewnym()
            done(took)
        }
        true
    }.also { r ->
        r.told = { took ->
            Log.line(if (took) "[foxy] tor: Tor took the request for new circuits; the next requests go on new ones" else "[foxy] tor: Tor did not take the request for new circuits")
        }
    }

    /**
     * [TorReturn.Restart] on the switch Tor's own stalls already use, the
     * network off and on ([nudge]), only while Tor is up and Foxy is in front
     * (TorService.swift:1977-1982).
     */
    private val restartRule = TorReturn.Restart {
        if (!ready || parked || control == null) return@Restart false
        Log.line(
            "[foxy] tor: ${TorReturn.RESTART_AFTER_SILENT} more askings unanswered within ${TorReturn.RESTART_WITHIN_MS / 1000}s after the new circuits, " +
                "and no host has answered since the return; starting Tor's connections again (network off and on)",
        )
        nudge()
        true
    }

    /** A host answered a request through the route, whatever it said: Tor carries, and the second stage is off for this return. */
    fun hostAnswered() {
        restartRule.answered()
    }

    /**
     * The page has asked `count` times in a row on another circuit, each left
     * unanswered (`torRebuild`; TorService.swift `silentAskings`), from launch on (REL-CONN-23).
     * "rebuilding" when Tor was asked for new circuits; once it has been on this
     * return, the second stage's words, "restarting" when Tor's network was
     * switched off and on; otherwise why not. `moneyOut`: a swap or a restore is
     * out, and is not cut.
     */
    fun silentAskings(count: Int, moneyOut: Boolean): String {
        val now = sched.now()
        val answer = rebuild.silent(count, now)
        when (answer) {
            TorReturn.Rebuild.Answer.SENT -> {
                restartRule.rebuilt(now)
                Log.line("[foxy] tor: $count askings in a row on fresh circuits went unanswered since the return; asking Tor for new circuits (NEWNYM)")
            }
            TorReturn.Rebuild.Answer.TOO_FEW -> {}
            TorReturn.Rebuild.Answer.COOLING_DOWN -> {
                // asked for new circuits within the minute: the second stage decides (REL-CONN-23)
                val second = restartRule.silent(now, nudgedAt, moneyOut)
                when (second) {
                    TorReturn.Restart.Answer.SENT, TorReturn.Restart.Answer.TOO_FEW,
                    TorReturn.Restart.Answer.DONE_THIS_RETURN, TorReturn.Restart.Answer.NOT_AFTER_REBUILD -> {}
                    else -> Log.line("[foxy] tor: $count askings in a row unanswered since the return; Tor's connections not started again (${second.words})")
                }
                return second.words
            }
            else -> Log.line("[foxy] tor: $count askings in a row unanswered since the return; no new circuits asked for (${answer.words})")
        }
        return answer.words
    }

    /** Tor is on its way up: launched, not ready, stopped, failed or parked (TorService.swift:2024-2026). */
    val onItsWay: Boolean get() = launched && !ready && !stopped && !failed && !parked

    /** `then` once Tor is up, or after `withinMs`, or as soon as it is no longer on its way (TorService.swift:2029-2037). */
    fun whenUp(withinMs: Long, then: () -> Unit) {
        val until = sched.now() + withinMs
        fun look() {
            if (ready || sched.now() >= until || !onItsWay) return then()
            sched.after(250) { look() }
        }
        look()
    }

    // MARK: Onion services, for payment requests delivered over Tor

    /**
     * A new onion address forwarding to 127.0.0.1:`localPort`, for as long as
     * a Cashu payment request is on screen (TorService.swift `addOnion`).
     *
     * NEW:ED25519-V3 with DiscardPK: Tor makes a key and nothing keeps it, so
     * every request gets an address never seen before and never seen again,
     * and no payer can tell two of this wallet's requests came from one phone.
     * Detach: the address outlives the control link that made it; [removeOnion]
     * ends it. Null unless Tor is up (ready) with its control link.
     */
    fun addOnion(target: String, done: (String?) -> Unit) {
        val ctrl = control
        if (!ready || ctrl == null || !TorOnion.isTarget(target)) return done(null)
        val gen = daemonGeneration
        // ends that did not reach Tor before, sent now that the link is up (REL-CONN-31)
        if (onions.pending.isNotEmpty()) tidyOnions(ctrl)
        onions.addAsked()
        ctrl.addOnion(target) { id ->
            if (id == null) Log.line("[foxy] tor: no onion address")
            // made by a daemon that has since ended: the address went with it
            if (gen != daemonGeneration) return@addOnion done(null)
            val made = id?.takeIf { io.islandbitcoin.foxy.network.OnionAddress.isServiceId(it) }
            onions.addAnswered(made)
            done(made)
        }
    }

    /** The addresses made by this daemon and not ended, and the ends Tor did not take ([OnionLedger], REL-CONN-31). */
    val onions = OnionLedger()
    private var onionsOfDaemon = 0

    /**
     * End an address [addOnion] made. An end that cannot reach Tor now (no control link, or no answer) is sent again on
     * the next chance ([tidyOnions]): it was dropped, and a detached address stayed up for as long as that Tor ran (neon
     * audit REL-CONN-31). One whose daemon has ended went with it.
     */
    fun removeOnion(serviceId: String) {
        if (!io.islandbitcoin.foxy.network.OnionAddress.isServiceId(serviceId)) return
        onions.ending(serviceId)
        val ctrl = control ?: return onions.endNotTaken(serviceId)
        sendDelOnion(ctrl, serviceId)
    }

    private fun sendDelOnion(ctrl: TorControl, serviceId: String) {
        ctrl.delOnionAnswered(serviceId) { taken -> if (taken) onions.ended(serviceId) else onions.endNotTaken(serviceId) }
    }

    /**
     * On a link that is up: every end waiting is sent, and Tor's own list of detached addresses is held up against the
     * ones this app holds, any other ended (OnionLedger). Tor's list is not read while an address is being made.
     */
    private fun tidyOnions(ctrl: TorControl) {
        if (onions.adding > 0) {
            onions.toEnd(null).forEach { sendDelOnion(ctrl, it) }
            return
        }
        ctrl.getInfo("onions/detached", 5_000) { answer ->
            if (control !== ctrl) return@getInfo
            val ends = onions.toEnd(answer?.let { OnionLedger.detachedIds(it) })
            if (ends.isNotEmpty()) Log.line("[foxy] tor: ${ends.size} onion address(es) left up are ended")
            ends.forEach { sendDelOnion(ctrl, it) }
        }
    }

    /**
     * (iOS Build 34 review of reply-fast, M2; TorService.swift `closeCircuits(login:)`) Every circuit Tor lists as made for
     * the SOCKS login `login` is closed: a case screen's watch that went, so a payment that starts now shares Tor with nothing
     * of it. With no control link, nothing (the circuits age out as Tor's own do).
     */
    fun closeCircuits(login: String) {
        // (outside audit #3, LOW) only a watch's login, of its one shape, and only circuit ids of digits are ever asked to close
        if (!WATCH_LOGIN.matches(login)) return
        val ctrl = control ?: return
        ctrl.getInfo("circuit-status", 5_000) { answer ->
            if (control !== ctrl || answer == null) return@getInfo
            val ids = TorReturn.circuitIDs(login, listOf(answer)).filter { CIRCUIT_ID.matches(it) }
            // how many, never which: the login names a case screen's visit
            if (ids.isNotEmpty()) Log.line("[foxy] tor: a watch's ${ids.size} circuit(s) closed")
            for (id in ids) ctrl.closeCircuit(id, 5_000) {}
        }
    }

    // MARK: The phone's network

    /**
     * The network monitor's word (TorService.swift `networkWent`): whether there is a network, and whether this change
     * is a move from one network to another ([TorReturn.isHandoff]).
     */
    fun networkWent(have: Boolean, handoff: Boolean = false) {
        if (!have) {
            blackout = true
            // after a moment: a handover from wifi to cellular is a brief gap
            sched.after(1_500) { if (!hasNetwork()) networkWentAway() }
        } else {
            sched.post {
                networkCameBack()
                if (handoff) networkMoved()
            }
        }
    }

    /**
     * The phone moved from one network to another with Tor up (REL-CONN-08; TorService.swift `networkMoved`). Its guard
     * connections were made from the old network and stay half open for 30 to 120 s while Tor says its circuit is up.
     * Once the move has settled, idle pooled connections go and Tor's network is switched off and on ([nudge]); never
     * NEWNYM, never with money out ([TorReturn.onHandoff]), which it waits for a second at a time.
     */
    private fun networkMoved() {
        handoffGen += 1
        val hg = handoffGen
        val began = sched.now()
        sched.after(TorReturn.HANDOFF_SETTLE_MS) { handoffSettled(hg, began, first = true) }
    }

    private fun handoffSettled(hg: Int, began: Long, first: Boolean) {
        if (hg != handoffGen) return
        if (first) onNewCircuits()                // idle pooled connections go; none in flight is cut
        val waited = sched.now() - began
        when (TorReturn.onHandoff(ready, parked, control != null, moneyOut(), waited)) {
            TorReturn.OnHandoff.NOTHING -> if (waited >= TorReturn.HANDOFF_MONEY_WAIT_MS) {
                Log.line("[foxy] tor: the phone moved to another network; money was out for ${waited / 1000}s, so Tor's connections are left as they are")
            }
            TorReturn.OnHandoff.WAIT -> {
                if (first) Log.line("[foxy] tor: the phone moved to another network; waiting for the money out before Tor's connections start again")
                sched.after(1_000) { handoffSettled(hg, began, first = false) }
            }
            TorReturn.OnHandoff.RESTART -> {
                Log.line("[foxy] tor: the phone moved to another network; starting Tor's connections again on it")
                nudge()
            }
        }
    }

    private fun networkWentAway() {
        val ctrl = control
        if (!launched || parked || offForBlackout || ctrl == null) return
        offForBlackout = true
        setUpGen += 1
        setUpPending = false
        circuitsCount = false
        stallOff()
        deadline?.cancel()
        deadline = null
        ready = false
        circuitUp = false
        socksPort = 0
        socksGen += 1
        onPortForgotten()
        openLinks = emptySet()
        // and the transport with it: Snowflake or obfs4 dialled its broker and bridges through the whole blackout (REL-CONN-19)
        transports.stopAll()
        changed()
        ctrl.setConf(listOf("DisableNetwork" to "1"), 4_000) { ok, message ->
            Log.line(if (ok) "[foxy] tor: off the network while the phone has none" else "[foxy] tor: could not switch its network off ($message)")
        }
    }

    private fun networkCameBack() {
        // with Tor up throughout, the network's return is the route's: inboxes ask their relays now (R2-L1)
        if (ready) io.islandbitcoin.foxy.nostr.NostrInbox.routeOpened()
        if (!offForBlackout) return
        offForBlackout = false
        if (!launched || parked || ready) return
        networkBackAt = sched.now()
        directTries = 0
        setUp("the network is back")
    }

    // MARK: The clock and the ladder

    private fun armDeadline(extending: Boolean = false) {
        deadline?.cancel()
        if (!extending) extensions = 0
        armedAt = sched.now()
        progressAtArm = progress
        val wait = if (transport == TorTransport.DIRECT && firstSetup) maxOf(20_000, transport.patienceMs) else transport.patienceMs
        deadline = sched.after(wait) {
            deadline = null
            if (!ready) deadlineExpired()
        }
    }

    /** A bootstrap out of time: the next transport not yet tried, or the failure the page shows (TorService.swift:363-488). */
    private fun deadlineExpired() {
        if (ready) return
        if (!hasNetwork()) {
            blackout = true
            if (control != null && !offForBlackout && !parked) {
                Log.line("[foxy] tor: no network at all, so ${transport.wire} is not what is wrong")
                networkWentAway()
                return
            }
            armDeadline(extending = true)
            return
        }
        if (stopped) {
            changed()
            return
        }
        if (circuitUp && !dirInfo) {
            Log.line("[foxy] tor: ${transport.wire} has a circuit and is fetching directory info, giving it longer")
            // and asked again: Tor says ENOUGH_DIR_INFO only on a change, so it could otherwise stay false for good (review M3)
            control?.let { askDirInfo(it) }
            armDeadline(extending = true)
            return
        }
        val now = sched.now()
        if (now - bootEventAt < 3_000 && progress < 100 && extensions < 4) {
            extensions += 1
            Log.line("[foxy] tor: ${transport.wire} reported a step a moment ago, giving it longer")
            armDeadline(extending = true)
            return
        }
        if (progress > progressAtArm && progress < 100 && extensions < 2) {
            extensions += 1
            Log.line("[foxy] tor: ${transport.wire} still bootstrapping at $progress%, giving it longer")
            armDeadline(extending = true)
            return
        }
        if (control == null) {
            armDeadline(extending = true)
            return
        }
        if (transport == TorTransport.DIRECT && bootSaid >= 15 && progress < 100 && now - bootEventAt < 60_000) {
            if (now - bootEventAt >= 25_000 && nudgedEventAt != bootEventAt) {
                nudgedEventAt = bootEventAt
                Log.line("[foxy] tor: direct has reported nothing for ${(now - bootEventAt) / 1000}s at $bootSaid%; starting its connections again")
                nudge()
                armDeadline(extending = true)
                return
            }
            Log.line("[foxy] tor: direct is loading the relay list ($bootSaid%), giving it longer")
            armDeadline(extending = true)
            return
        }
        /* Not out of a circuit on its way over a relay connection already open: another circuit is asked for over it and
         * the clock given two more rounds, rather than the restart throwing the open connection away (REL-CONN-21;
         * TorService.swift, `TorReturn.onDirectDeadline`). Tor's ORCONN events say which are open. */
        if (transport == TorTransport.DIRECT && TorReturn.onDirectDeadline(openLinks.size, extensions) == TorReturn.OnDeadline.ANOTHER_CIRCUIT) {
            extensions += 1
            Log.line("[foxy] tor: direct has ${openLinks.size} relay connection(s) open and no circuit after ${transport.patienceMs / 1000}s; asking for another circuit and giving it longer")
            control?.extendCircuit(5_000) { }
            armDeadline(extending = true)
            return
        }
        if (transport == TorTransport.DIRECT && directTries < DIRECT_TRIES_MAX) {
            directTries += 1
            Log.line("[foxy] tor: direct has not moved in ${transport.patienceMs / 1000}s; restarting it (try ${directTries + 1} of ${DIRECT_TRIES_MAX + 1})")
            setUp("direct did not move")
            return
        }
        val next = TorTransport.ORDER.firstOrNull { it !in tried }
        if (next == null) {
            fail()
            return
        }
        switchTransport(next)
    }

    private fun transportSettings(t: TorTransport): List<Pair<String, String>>? {
        if (t == TorTransport.DIRECT) return emptyList()
        return try {
            Bridges.settings(t, transports.start(t))
        } catch (e: Exception) {
            Log.line("[foxy] tor: ${t.wire} would not start (${e.message})")
            null
        }
    }

    private fun switchTransport(next: TorTransport) {
        tried.add(next)
        // the transport before goes first, whatever it was: once on direct nothing stopped it (REL-CONN-19, FOXY-MED-84)
        transports.stopAll()
        val ctrl = control
        val settings = if (ctrl == null) null else transportSettings(next)
        if (ctrl == null || settings == null) {
            deadlineExpired()
            return
        }
        Log.line("[foxy] tor: ${transport.wire} did not connect after ${(sched.now() - armedAt) / 1000}s at $progress%, trying ${next.wire}")
        transport = next
        directTries = 0
        progress = 0
        noteLife()
        armDeadline()
        changed()
        val gen = setUpGen
        apply(settings, ctrl) {
            if (gen != setUpGen) return@apply
            readSocksPort()
            askForCircuit(gen)
        }
    }

    /**
     * One SETCONF for the transport (TorService.swift `apply`): a single
     * configuration change, so Tor closes and reopens its listener once. For
     * direct, `UseBridges 0` is enough.
     */
    private fun apply(settings: List<Pair<String, String>>, ctrl: TorControl, then: () -> Unit) {
        val args = settings.ifEmpty { listOf("UseBridges" to "0") }
        forgetSocksPort()
        ctrl.setConf(args) { ok, message ->
            if (!ok) Log.line("[foxy] tor: settings refused: $message")
            then()
        }
    }

    /**
     * Switching the network off and on: Tor tries its relays again now, keeping what it fetched. Its circuits go with
     * the network, so the circuit is not up until Tor says one is again, and the deadline is armed for it where none was
     * (an extension: the ladder's count is left as it is), so a nudge that brings no circuit back still ends in the next
     * step (neon audit 2026-11-25, REL-CONN-18).
     */
    internal fun nudge() {
        val ctrl = control ?: return
        if (parked) return
        val gen = setUpGen
        nudgedAt = sched.now()
        offOnLink = null
        Log.line("[foxy] tor: retrying")
        forgetSocksPort()
        stallReset()
        circuitsCount = false
        circuitUp = false
        if (deadline == null) armDeadline(extending = true)
        ctrl.setConf(listOf("DisableNetwork" to "1")) { _, _ ->
            if (gen != setUpGen || parked) return@setConf
            ctrl.setConf(listOf("DisableNetwork" to "0")) { ok, _ ->
                if (gen != setUpGen || parked) return@setConf
                if (!ok) Log.line("[foxy] tor: could not switch the network back on")
                circuitsCount = true
                stallReset()
                readSocksPort()
            }
        }
    }

    // MARK: The stall watch and stuck

    private fun stallReset() {
        stallOn = true
        stallGen += 1
        stallBytes = null
        stallSawData = false
        stallSince = sched.now()
    }

    private fun stallOff() {
        stallOn = false
        stallGen += 1
    }

    private fun watchForStall() {
        if (stallWatching) return
        stallWatching = true
        stallTick()
    }

    /** Once a second, Tor's byte count, while direct Tor is connecting for the first time since launch or a return. */
    private fun stallTick() {
        sched.after(1_000) { stallTick() }
        val ctrl = control ?: return
        if (!stallOn || stallAsking || ready || everUp || parked || transport != TorTransport.DIRECT) return
        val gen = stallGen
        stallAsking = true
        ctrl.getInfo("traffic/read", 2_000) { value ->
            stallAsking = false
            val bytes = value?.trim()?.toLongOrNull()
            if (gen != stallGen || ready || bytes == null) return@getInfo
            val now = sched.now()
            val before = stallBytes
            if (before == null) {
                stallBytes = bytes
                stallSince = now
                return@getInfo
            }
            if (bytes != before) {
                stallBytes = bytes
                stallSince = now
                stallSawData = true
                noteLife()
                return@getInfo
            }
            if (!stallSawData || now - stallSince < STALL_AFTER_MS) return@getInfo
            Log.line("[foxy] tor: no data for ${STALL_AFTER_MS / 1000}s at $progress%, starting its connections again")
            nudge()
        }
    }

    /** Once a second from launch: tell the page when stuck starts or ends. */
    private fun lifeTick() {
        sched.after(1_000) { lifeTick() }
        val now = stuck
        if (now == stuckTold) return
        stuckTold = now
        Log.line(if (now) "[foxy] tor: nothing has moved for ${(sched.now() - lifeAt) / 1000}s; RESTART TOR offered" else "[foxy] tor: moving again; RESTART TOR withdrawn")
        changed()
    }
}
