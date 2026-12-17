package io.islandbitcoin.foxy.notify

/**
 * SOMETHING NEW's background run (iOS Foxy/Notify/SomethingNewWake.swift at fe25a351): JobScheduler's periodic job
 * (SomethingNewJob) wakes Foxy and this runs, on the main thread, only while no activity of Foxy's is started (audit L4).
 * In order, the work ending by [SomethingNewRules.WORK_ENDS_S] and the whole run, Tor parked again included, by
 * [SomethingNewRules.DEADLINE_S] (28 s, review L1):
 *
 *  0. (audit H9) Foxy's own putting-away, if it still works (PutAway, before Tor is parked), is waited for: the run would
 *     open the door it is shutting.
 *  1. Tor, started or brought back on the network (at most [SomethingNewRules.TOR_WAIT_S]). No Tor: nothing is asked, cut.
 *  2. (iOS: what is owed to the relay. Android has no relay, D8: nothing.)
 *  3. With a live page (the activity alive and stopped, its page loaded: D2), the page's own work (`newBackground`): the
 *     prepared collect, then the look. The page is not told the route is open while it runs ([quietPage]), and it takes in
 *     no route change itself (`newLooking`), so nothing of its own starts behind the look. With no live page (the process
 *     started cold for the job, or the activity destroyed) no WebView is ever started (D2): only step 4.
 *  4. Beside it, the Ecash ID's inbox is looked at with no seed (NewPeek): the inbox's own REQs of the day, resent.
 *  5. The notification, once, only for what was not told before (SomethingNew.tell).
 *  6. (iOS: a beta batch. Beta reports stay stubbed on Android, D5: never.)
 *  7. Tor off the network again and the door shut, as when Foxy is put away, by the same rule as the deadline's (R2b);
 *     then the page is told the route as it is.
 *
 * Each step waits only for the time left ([SomethingNewRules.stepWait], review L2). JobScheduler's onStopJob ends the run at
 * once ([endRun], audit review R4), Tor parked as at the deadline; (outside audit #3 AND-H6, iOS d5ef2319) a run ended early
 * is over, and JobScheduler told, only once Tor has parked, at most [SomethingNewRules.PARK_WAIT_MOST_S] on. Foxy brought to
 * the front during a run ([cameToFrontDuringRun], iOS 33c8587e) gives the route back to the page at once.
 */
object SomethingNewWake {
    /** What the run needs of the phone: SomethingNewJob's on a phone, a stand-in in the tests. Every call on the main thread. */
    interface Env {
        /** A monotonic clock, in ms. */
        fun now(): Long

        /** `r` on the main thread after `ms`. */
        fun after(ms: Long, r: () -> Unit)

        /** No activity of Foxy's is started (audit L4: the run is a background run; a paused activity is still on screen). */
        val background: Boolean

        /** The live page's money in flight (FoxyBridge.moneyInFlight): Tor is never parked under it. */
        val moneyOut: Boolean

        /** Tor up within `withinMs`: started if it never was (the process cold), brought back if it was parked. */
        fun bringUpTor(withinMs: Long, done: (Boolean) -> Unit)

        /** Route's door open for the run's own questions. */
        fun openDoor()

        /** The door shut and Tor off the network, as when Foxy is put away; `done` once it is (4 s at most). */
        fun park(done: () -> Unit)

        /** The live page: the activity alive and its page loaded (never one made for the run, D2), or null. */
        fun page(): Page?

        /** One of the relays the inbox listens on, picked at random. */
        fun peekRelay(): String?

        /** A look at the Ecash ID's inbox (NewPeek on the phone's sockets). */
        fun peek(): NewPeek

        /** Today, as a UTC day number. */
        fun day(): Int

        fun log(line: String)
    }

    /** What the run asks of a live page. */
    interface Page {
        /** Whether the page has the run (`FoxyWallet.newBackground`), within two seconds. */
        fun ready(done: (Boolean) -> Unit)

        /** The page's work within `ms`: what it found, how many questions it asked, cut short, invoices collected and quotes seen paid. */
        fun run(ms: Long, done: (found: List<String>, checks: Int, cut: Boolean, collected: Int, quotes: Int) -> Unit)

        /** The run is over: the page up at its end is told the route as it is now (FoxyBridge.routeToPageAfterRun). */
        fun routeAfterRun()

        /**
         * (outside audit #3 AND-H6; iOS 33c8587e) Foxy came to the front during the run: the page takes in the route again at
         * once (`FoxyWallet._newLookEnd`), and its own run is let go of (its answer no longer read).
         */
        fun cameToFront() {}
    }

    /** True while a run is under way: the page is not told of the route (NetBridge.pushPrivacy, tellPageTheRoute). */
    @Volatile var quietPage = false
        private set
    private var running = false

    /** True while a run is under way (PutAway's hold neither shuts the door nor parks Tor under it: audit H9). */
    val isRunning: Boolean get() = running

    /** (audit H9) True while Foxy's own putting-away still works (PutAway, before Tor is parked). A run waits for it. */
    @Volatile var putAwayWorking = false

    /** (audit review R2) How many times Foxy has begun being put away (PutAway): a run that sees it move has a newer one beside it. */
    @Volatile var putAways = 0

    /** (audit review R4) Ends the run under way at once (JobScheduler stopped the job); null with none. */
    var endRun: (() -> Unit)? = null
        private set

    /** What Foxy coming to the front does to the run under way ([cameToFrontDuringRun]); null with none. */
    private var front: (() -> Unit)? = null

    /**
     * (outside audit #3 AND-H6; iOS 33c8587e `cameToFrontDuringRun`) An activity of Foxy's started while a run is under way
     * (FoxyApplication): the page is told the route now and takes it in (`_newLookEnd`), so the person does not wait out the
     * run's time before Foxy connects, sweeps or pays; the run's look at the ID's inbox and its page's work are let go of, and
     * the run ends (Foxy in front: Tor is left up). Its end tells the page the route once more. Main thread.
     */
    fun cameToFrontDuringRun() {
        if (!running || !quietPage) return
        quietPage = false
        front?.invoke()
    }

    /** One run. `done(shown)` on the main thread, always, by the deadline after it began. */
    fun wake(why: String, env: Env, done: (Boolean) -> Unit) {
        // never when off: nothing is asked, nothing is shown
        if (!SomethingNew.enabled) {
            env.log("[foxy] something new: woke ($why) and it is off; nothing done")
            return done(false)
        }
        if (running) return done(false)
        running = true
        quietPage = true
        val began = env.now()
        fun elapsed(): Double = (env.now() - began) / 1000.0
        fun wait(): Double = SomethingNewRules.stepWait(elapsed())
        env.log("[foxy] something new: woke ($why)")

        var over = false
        val putAwaysAtStart = putAways
        fun finish(shown: Boolean) {
            if (over) return
            over = true
            endRun = null
            front = null
            running = false
            quietPage = false
            /* the page up now hears the route as it is now: parked in the background, up if Foxy came to the front meanwhile;
             * the page there is at the end, whichever (iOS: WebHostController.current), not the one the run used: a page
             * made meanwhile (a run in a cold process, Foxy opened during it) was told nothing while the run kept it quiet */
            env.page()?.routeAfterRun()
            done(shown)
        }

        /* (audit H9) Ended early (its deadline, or JobScheduler stopping it): Tor off the network and the door shut on the way
         * out, since the run opened both; but (review R2) never under money in flight nor under a newer putting-away.
         * (outside audit #3 AND-H6; iOS d5ef2319, 33c8587e) The run, and with it JobScheduler's job, is over once Tor has
         * parked: told first, Android could take the process's time back with Tor still on the network. At most
         * PARK_WAIT_MOST_S on, and never past the run's own deadline. */
        var ending = false
        val parkGate = SomethingNewRules.ParkGate()
        fun endNow(reason: String) {
            if (over || ending) return
            ending = true
            env.log("[foxy] something new: $reason; ended")
            if (parkGate.parking) {
                parkGate.wait { finish(false) }
                val most = minOf(SomethingNewRules.PARK_WAIT_MOST_S, SomethingNewRules.parkWait(elapsed()))
                env.after((most * 1000).toLong()) { finish(false) }
                return
            }
            if (SomethingNewRules.deadlinePark(env.background, env.moneyOut, putAwayWorking, putAways != putAwaysAtStart)) {
                parkGate.park({ done -> env.park(done) }) { finish(false) }
                val most = minOf(SomethingNewRules.PARK_WAIT_MOST_S, SomethingNewRules.parkWait(elapsed()))
                env.after((most * 1000).toLong()) { finish(false) }
                return
            }
            finish(false)
        }
        endRun = { endNow("JobScheduler stopped the job") }
        env.after(((SomethingNewRules.DEADLINE_S - 0.25) * 1000).toLong()) { endNow("the run reached its deadline") }

        /* Tor leaves the network again and the door shuts, as when Foxy is put away; not when Foxy came to the front
         * meanwhile, and (R2b) by the deadline's rule. Money of the app's own still out is waited for until the work's time. */
        fun putAway(then: () -> Unit) {
            fun step() {
                if (over || ending) return
                if (parkGate.parking) return parkGate.wait { if (!over) then() }
                if (!env.background) return then()
                if (env.moneyOut && elapsed() < SomethingNewRules.WORK_ENDS_S) return env.after(250) { step() }
                if (!SomethingNewRules.deadlinePark(true, env.moneyOut, putAwayWorking, putAways != putAwaysAtStart)) {
                    env.log("[foxy] something new: Tor left as it is (money in flight, or Foxy put away again meanwhile)")
                    return then()
                }
                parkGate.park({ done -> env.park(done) }) { if (!over) then() }
            }
            step()
        }

        fun end(found: List<String>, checks: Int, plan: SomethingNewRules.Plan, cut: Boolean, collected: Int = 0, wraps: Int = 0, quotes: Int = 0) {
            if (over || ending) return
            val shown = SomethingNew.tell(found)
            val ms = (elapsed() * 1000).toLong()
            env.log("[foxy] something new: done in $ms ms; ${found.size} finding(s), " + (if (shown) "told" else "nothing new to tell") +
                (if (collected > 0) ", $collected invoice(s) collected" else "") + (if (wraps > 0) ", $wraps wrap(s) kept" else "") +
                (if (quotes > 0) ", $quotes paid seen" else "") + ", $checks check(s), " + plan.name.lowercase() + (if (cut) "; cut short" else ""))
            putAway { finish(shown) }
        }

        /* (outside audit #3 AND-H6) Foxy in front: the page takes the route in now, and the run's page work and look are let go
         * of (each answers at once, cut short), so the run ends and tells the page the route once more */
        var runningPage: Page? = null
        var runningPeek: NewPeek? = null
        front = {
            env.log("[foxy] something new: Foxy came to the front; the route goes back to the page now")
            val page = env.page()
            page?.cameToFront()
            page?.routeAfterRun()
            runningPeek?.cancel()
            runningPage?.let { if (it !== page) it.cameToFront() }
        }

        fun look() {
            env.bringUpTor((minOf(SomethingNewRules.TOR_WAIT_S, wait()) * 1000).toLong()) { up ->
                val torMs = (elapsed() * 1000).toLong()
                if (over) return@bringUpTor
                if (!up) {
                    env.log("[foxy] something new: no Tor in $torMs ms")
                    return@bringUpTor end(emptyList(), 0, SomethingNewRules.Plan.PEEK, cut = true)
                }
                env.openDoor()
                val live = env.page()
                val ready: (Boolean) -> Unit = ready@{ isReady ->
                    if (over) return@ready
                    /* (outside audit #3 AND-H6; the outside audit's IOS-M2) Foxy came to the front meanwhile: the page's own work
                     * is not started (it would hold the route back from the page again), and the run ends with nothing looked at */
                    if (!quietPage) return@ready end(emptyList(), 0, SomethingNewRules.Plan.PEEK, cut = true)
                    val plan = SomethingNewRules.plan(storeOpen = isReady, page = isReady)
                    env.log("[foxy] something new: Tor in $torMs ms; " + if (plan == SomethingNewRules.Plan.LOOK) "looking" else "the Ecash ID's inbox only (no page)")
                    val found = ArrayList<String>()
                    var checks = 0
                    var cut = false
                    var collected = 0
                    var quotes = 0
                    var wraps = 0
                    var waiting = 0
                    var started = false
                    fun leave() {
                        waiting--
                        if (waiting == 0 && started) end(found, checks, plan, cut, collected, wraps, quotes)
                    }
                    // the page: its prepared collect and its look
                    if (plan == SomethingNewRules.Plan.LOOK && live != null && wait() >= 1.5) {
                        waiting++
                        runningPage = live
                        val ms = (wait() * 1000).toLong()
                        val pageBegan = env.now()
                        live.run(ms) { keys, asked, pageCut, c, q ->
                            if (over) return@run
                            for (k in keys) if (k !in found) found.add(k)
                            checks += asked
                            cut = cut || pageCut
                            collected += c
                            quotes += q
                            env.log("[foxy] something new: the page took ${env.now() - pageBegan} ms, $asked check(s), ${keys.size} finding(s)" +
                                if (c > 0) ", $c invoice(s) collected" else "")
                            leave()
                        }
                    }
                    // the Ecash ID's inbox, looked at with no seed: the inbox's own REQs of the day, resent
                    val today = env.day()
                    val asks = SomethingNew.lookAsks(today)
                    val read = if (asks.isEmpty()) null else SomethingNew.wrapsRead
                    val relay = if (read == null) null else env.peekRelay()
                    if (asks.isNotEmpty() && read != null && relay != null && wait() >= 1) {
                        waiting++
                        val peek = env.peek()
                        runningPeek = peek
                        val peekBegan = env.now()
                        val marks = SomethingNew.activeMarks(today)
                        peek.run(asks, relay, read, marks, (wait() * 1000).toLong()) { fresh, ended ->
                            if (over) return@run
                            for (id in fresh) found.add("w:$id")
                            checks += 1
                            cut = cut || !ended
                            // kept sealed for the open, where the inbox opens them first (prefetch)
                            wraps += SomethingNew.keepHeld(peek.held)
                            env.log("[foxy] something new: the Ecash ID's inbox looked at in ${env.now() - peekBegan} ms, ${fresh.size} new")
                            leave()
                        }
                    }
                    started = true
                    if (waiting == 0) end(found, checks, plan, cut, collected, wraps, quotes)
                }
                if (live == null) ready(false) else live.ready(ready)
            }
        }

        // (audit H9) never under Foxy's own putting-away while it still works: waited for, then done nothing
        fun afterPutAway(go: () -> Unit) {
            when (SomethingNewRules.start(putAwayWorking, elapsed())) {
                SomethingNewRules.Start.GO -> go()
                SomethingNewRules.Start.WAIT -> env.after(250) { if (!over) afterPutAway(go) }
                SomethingNewRules.Start.SKIP -> {
                    env.log("[foxy] something new: Foxy was still being put away with too little time left; nothing looked at this time")
                    finish(false)
                }
            }
        }
        afterPutAway { look() }
    }
}
