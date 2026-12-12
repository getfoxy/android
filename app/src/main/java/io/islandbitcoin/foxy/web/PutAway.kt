package io.islandbitcoin.foxy.web

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.notify.SomethingNewWake
import io.islandbitcoin.foxy.tor.Cancel
import io.islandbitcoin.foxy.tor.Tor
import io.islandbitcoin.foxy.tor.TorScheduler

/**
 * Putting Foxy away and bringing it back (docs/BRIDGE.md §2; FoxyWebView.swift:999-1179),
 * driven by ProcessLifecycleOwner, and by the screen going off ([screenOff]) without its 700 ms wait.
 *
 * Away: the seed kept only for the work of leaving, the field log's diary saved,
 * the screen let sleep, `_putAway(true)` pushed; after 0.4 s `_tidying` is read
 * every 0.25 s and [Route.leaving] decides, waiting up to 20 s while a swap,
 * melt, mint or restore is out (the bridge's money in flight) or the change
 * top-up runs, and 3 s for anything else; then the seed for leaving goes, the
 * door shuts, and Tor comes off the network (parked: it has no connection to
 * lose and holds nothing against its guards). The door is kept shut while
 * Foxy is away (26 s at most, as iOS holds).
 *
 * The 20 s is a ceiling the page cannot hold open (docs/ROUTE.md "parked when
 * the work is done or after 20 s, whichever first"): a read of `_tidying` that
 * has not answered in [READ_AT_MOST_MS] counts as not tidying (a WebView whose
 * JS is throttled may never call back). That timeout is a main-looper post like
 * every look, so a look is decided at least every [READ_AT_MOST_MS] +
 * [LOOK_EVERY_MS] whatever the page does, and [Route.leaving] answers Leave
 * once 20 s have passed: Tor is parked by 20 s + 1.25 s at the latest.
 *
 * Back: the door opens, the seed kept for leaving goes, Tor sets up again,
 * `__foxyUptime` and then `_resumed(secondsAway)` are pushed. Every timer is a
 * main-looper post, cancelled on a return and on destroy. No service, alarm or
 * job (S21).
 */
class PutAway(
    private val host: () -> Page?,
    private val vault: SeedVault,
    /** Tor off the network, once the work of leaving is done. */
    private val parkTor: () -> Unit = { Tor.park() },
    /** Tor back, after this many seconds away. */
    private val torBack: (Long) -> Unit = { Tor.resumed(it) },
    private val sched: TorScheduler = MainLooper,
    /**
     * True while Foxy's own screen-lock confirmation is up (DeviceAuth.confirming,
     * API 28-29): Settings' activity over Foxy stops it, and that stop may not be
     * a put-away. The seed being read, the seed screen about to open, a candidate
     * and the door are let be until the confirmation answers ([promptAnswered]),
     * [PROMPT_AT_MOST_MS] at most. Only a yes proves the person at the screen
     * lock is the one who asked: a no or a cancel (the person may have left from
     * the prompt and someone else come back to it) puts away what was skipped
     * and is a return like any other, so the page PIN-locks (`_resumed`).
     */
    private val ownPrompt: () -> Boolean = { false },
    /**
     * ENG-668: Foxy is put away (CardTapDelivery.wentToBackground): a card's address
     * that comes with the return waits until the page has been told Foxy is back.
     */
    private val wentAway: () -> Unit = {},
    /**
     * ENG-668: the page has just been told of a return (`_resumed`), and in that
     * order (CardTapDelivery.cameBack, FoxyWebView.swift:1173-1178): it raises its
     * lock on hearing it, and a card tapped on the way back must find the lock up.
     */
    private val resumedTold: () -> Unit = {},
    /**
     * RT-AND1: this PutAway's first start. An activity made again while Foxy was away (a setting not in
     * `configChanges`, such as the language or Bold text) brings a new PutAway whose first start comes back from
     * nothing, but the process-wide question queue was closed by the old one's put-away: reopen it here
     * (`services.prompts.reopen()`), or every question is a no until the next trip away and back.
     */
    private val firstStart: () -> Unit = {},
    /**
     * Whether the screen is on and taking input now (PowerManager.isInteractive in the app). A screen-off is acted on
     * only while it is still off: SCREEN_OFF is an ordered broadcast, and one heard after a quick off and on, with the
     * activity back in front, put away the wallet in front and left that trip unlocked (review of ab4/highs, L1).
     */
    private val interactive: () -> Boolean = { false },
) : DefaultLifecycleObserver {
    /** What putting away needs of the page (WebHost). */
    interface Page {
        fun keepAwake(on: Boolean)
        fun evaluate(js: String)
        /** evaluateJavascript with its result; may never answer while the page's JS is throttled. */
        fun read(js: String, answer: (String?) -> Unit)
        /** Swaps, melts, mints and restores the mint has not answered (FoxyBridge.moneyInFlight). */
        val moneyInFlight: Int
        fun pushUptime()

        /** No camera pane, seed screen or onion address is left up for a page put away (P3, ENG-672). */
        fun letGo() {}

        /** Foxy is back after being put away: an onion address may be made again (ENG-672). */
        fun cameBack() {}
    }

    companion object {
        /** The PutAway of the page up now (MainActivity's), for the stops of Foxy's other activities. Main thread. */
        private var front: PutAway? = null

        fun attach(p: PutAway) { front = p }

        fun detach(p: PutAway) { if (front === p) front = null }

        /**
         * One of Foxy's other activities (the scanner, a seed screen) stopped: the same decision as MainActivity's stop
         * ([activityStopped]). With one of them in front, MainActivity had stopped earlier with the screen on, and a
         * screen-off heard late is ignored, so that trip was decided by nobody and came back unlocked (review of
         * ab4/mediums, L1). Main thread.
         */
        fun anActivityStopped() { front?.activityStopped() }

        const val FIRST_LOOK_MS = 400L
        const val LOOK_EVERY_MS = 250L
        const val HOLD_EVERY_MS = 500L
        const val HOLD_AT_MOST_MS = 26_000L

        /** A read of `_tidying` not answered by then counts as not tidying. */
        const val READ_AT_MOST_MS = 1_000L

        /**
         * A stop under Foxy's own confirmation still away after this long (the
         * person left from the prompt) is put away after all: the confirmation's
         * own wait, after which its answer is a no (DeviceAuth.ANSWER_WAIT_MS).
         */
        const val PROMPT_AT_MOST_MS = 120_000L

        /**
         * Back from a stop under the confirmation with no answer yet (the result
         * comes after ProcessLifecycleOwner's start): an answer not in by then
         * counts as a no.
         */
        const val ANSWER_AT_MOST_MS = 2_000L

        /**
         * What the page is told of a return (`_resumed`), which raises the lock for one second or more (iOS 47cc2b16,
         * TorReturn.pageAway, LOCK-C1): any real trip to the background is at least one, however short. There was a grace
         * under a second once, and through the app switcher and back inside it the wallet came back open. The seconds are
         * counted on `SystemClock.elapsedRealtime()`, which runs while the phone sleeps and which setting the date cannot
         * move (iOS moved to CLOCK_MONOTONIC_RAW for the same, 9c913786).
         */
        fun pageAway(wentAway: Boolean, away: Long): Long = if (wentAway) maxOf(1L, away) else 0L
    }

    /** The main looper, as [TorScheduler]: every timer cancellable. */
    private object MainLooper : TorScheduler {
        private val main = Handler(Looper.getMainLooper())
        override fun now(): Long = SystemClock.elapsedRealtime()
        override fun post(r: () -> Unit) {
            main.post(r)
        }
        override fun after(ms: Long, r: () -> Unit): Cancel {
            val token = Any()
            main.postAtTime({ r() }, token, SystemClock.uptimeMillis() + ms)
            return Cancel { main.removeCallbacksAndMessages(token) }
        }
    }

    private val timers = mutableListOf<Cancel>()
    private var backgroundedAt: Long? = null
    private var parkRun = 0
    private var startedOnce = false

    /** The last stop was under Foxy's own confirmation, and nothing was put away for it. */
    private var promptStop = false

    /** When that stop came, for the seconds away of a return the confirmation did not prove. */
    private var promptStoppedAt = 0L

    /** The confirmation answered while Foxy was still stopped under it (true for a yes). */
    private var promptAnswer: Boolean? = null

    /** Back from a stop under the confirmation, its answer not in yet: nothing is decided until it is. */
    private var awaitingAnswer = false

    /** Foxy is in front: started, and not put away (or stopped under its own confirmation) since. */
    private var inFront = false

    /**
     * Put away when the screen went off ([screenOff]), before ProcessLifecycleOwner's stop, which comes 700 ms after the
     * activity's (FOXY-HIGH-27): that stop, when it comes, is this one. Should the activity start again first (the screen
     * back on inside the 700 ms), no stop comes and no start follows: the return is the activity's ([shownAgain]).
     */
    private var awayEarly = false

    private fun after(ms: Long, r: () -> Unit) {
        timers.add(sched.after(ms, r))
    }

    private fun cancelTimers() {
        timers.forEach { it.cancel() }
        timers.clear()
    }

    override fun onStop(owner: LifecycleOwner) = processStopped()

    override fun onStart(owner: LifecycleOwner) = processStarted()

    /** ProcessLifecycleOwner's stop: Foxy put away, unless the screen going off put it away already. */
    fun processStopped() {
        if (awayEarly) {
            // the screen-off's put-away was this stop, 700 ms early
            awayEarly = false
            return
        }
        away()
    }

    /** ProcessLifecycleOwner's start. */
    fun processStarted() {
        awayEarly = false
        back()
    }

    /**
     * The screen went off (ACTION_SCREEN_OFF, [ScreenOff]): with Foxy in front, it is put away now, not after
     * ProcessLifecycleOwner's 700 ms, inside which a person coming back to the phone found the wallet as it was
     * (FOXY-HIGH-27). Under Foxy's own screen-lock confirmation the confirmation's rules decide, as for any stop.
     * Off with Foxy away already: nothing.
     */
    fun screenOff() {
        if (!inFront) return
        if (interactive()) {
            // heard late, with the screen on again and the activity back: that trip was the activity's stop, or none
            Log.line("[foxy] put away: a screen-off heard with the screen on again; nothing put away for it")
            return
        }
        Log.line("[foxy] put away: the screen went off with Foxy in front")
        awayEarly = true
        away()
    }

    /**
     * MainActivity stopped (onStop): with the screen off, the stop is the screen going off, and Foxy is put away now. The
     * screen stops taking input before the activity is stopped for it, and a stop comes before the next start, so this
     * decision has no race with the broadcast (review of ab4/highs, L1). With the screen on (Home, another app), nothing:
     * ProcessLifecycleOwner's stop decides, as before.
     */
    fun activityStopped() = screenOff()

    /**
     * The activity is in front again (onResume). After a screen-off's put-away that ProcessLifecycleOwner never followed
     * with a stop (the screen back on inside its 700 ms), this is the return: none of its own will come.
     */
    fun shownAgain() {
        if (!awayEarly) return
        awayEarly = false
        back()
    }

    /** Foxy is put away (ProcessLifecycleOwner's stop), unless the stop is Foxy's own confirmation. */
    fun away() {
        inFront = false
        if (awaitingAnswer) {
            // gone again before the confirmation answered: the return proved nothing, so this is a put-away
            awaitingAnswer = false
            promptAnswer = null
            cancelTimers()
            return awayNow(promptStoppedAt)
        }
        if (ownPrompt()) {
            Log.line("[foxy] put away: the screen lock's confirmation is over Foxy; nothing is put away for it until it answers")
            promptStop = true
            promptStoppedAt = sched.now()
            promptAnswer = null
            parkRun += 1
            val run = parkRun
            after(PROMPT_AT_MOST_MS) {
                if (run == parkRun && promptStop) {
                    Log.line("[foxy] put away: still away ${PROMPT_AT_MOST_MS / 1000}s after the confirmation; putting away")
                    promptStop = false
                    promptAnswer = null
                    awayNow(promptStoppedAt)
                }
            }
            return
        }
        awayNow()
    }

    /**
     * The screen-lock confirmation's answer (DeviceAuth.confirmAnswered), main
     * thread. Ignored unless a stop was let be for it.
     */
    fun promptAnswered(yes: Boolean) {
        when {
            awaitingAnswer -> settle(yes)
            // still stopped: kept for the return, which decides (the 120 s still puts away)
            promptStop -> promptAnswer = yes
        }
    }

    /** Back from a stop under the confirmation, with its answer. */
    private fun settle(yes: Boolean) {
        SomethingNewWake.putAwayWorking = false
        awaitingAnswer = false
        promptAnswer = null
        parkRun += 1
        cancelTimers()
        if (yes) {
            // the screen lock was given: the person who asked is the one back, nothing was put away
            Log.line("[foxy] put away: back from the confirmation, given; nothing was put away")
            return
        }
        // not proved: what the stop skipped is put away now, and the page hears a return (and PIN-locks)
        // a real trip, however short: the page locks (LOCK-C1)
        val away = pageAway(true, maxOf(0L, (sched.now() - promptStoppedAt) / 1000))
        Log.line("[foxy] put away: back from the confirmation, not given; a return after ${away}s")
        vault.putAway()
        vault.endLeaving()
        host()?.letGo()
        Route.openDoor()
        // Tor was never taken off the network for this stop: there is nothing to set up again
        val h = host() ?: return
        h.cameBack()
        h.pushUptime()
        h.evaluate("window.FoxyWallet && window.FoxyWallet._resumed($away)")
        resumedTold()
    }

    private fun awayNow(since: Long = sched.now()) {
        backgroundedAt = since
        // (Build 34 audit H9) SOMETHING NEW's run waits while this still works (SomethingNewRules.start); (R2) a newer one
        SomethingNewWake.putAwayWorking = true
        SomethingNewWake.putAways += 1
        wentAway()
        vault.putAway()
        // off the main thread, after the lines before it (PERF-APP-04)
        FieldLog.saveInBackground()
        host()?.keepAwake(false)
        host()?.letGo()
        parkRun += 1
        val run = parkRun
        val began = sched.now()
        var restSince: Long? = null
        var left = false

        fun hold() {
            if (run != parkRun) return
            if (sched.now() - began > HOLD_AT_MOST_MS) return
            /* (Build 34 audit H9) SOMETHING NEW's run has the door open and parks Tor itself as it ends: the door is not shut
             * under it here; looked at again in half a second */
            if (SomethingNewWake.isRunning) return after(HOLD_EVERY_MS) { hold() }
            Route.shutDoor()
            after(HOLD_EVERY_MS) { hold() }
        }

        /* Tor off the network, but not under SOMETHING NEW's run (audit H9): it is waited for, and parked once it is over (a
         * run that began before this putting-away leaves Tor to it, SomethingNewRules.deadlinePark's `newerPutAway`) */
        fun parkWhenFree() {
            if (run != parkRun) return
            if (SomethingNewWake.isRunning) return after(HOLD_EVERY_MS) { parkWhenFree() }
            parkTor()
            hold()
        }

        fun leave(afterMs: Long) {
            if (run != parkRun || left) return
            left = true
            vault.endLeaving()
            // the work of being put away is over: a SOMETHING NEW run waiting for it may start (audit H9)
            SomethingNewWake.putAwayWorking = false
            /* (outside audit #3 AND-H6) not under a SOMETHING NEW run, which has the door open for its own questions and shuts
             * it, parking Tor, as it ends (`hold` and `parkWhenFree` wait for it) */
            if (!SomethingNewWake.isRunning) Route.shutDoor()
            after(afterMs) { parkWhenFree() }
        }

        fun decide(page: Page, tidying: Boolean): Boolean {
            val money = page.moneyInFlight
            val out = Route.out
            val now = sched.now()
            if (money > 0 || tidying) restSince = null else if (out > 0 && restSince == null) restSince = now
            val step = Route.leaving(money, tidying, out, now - began, restSince?.let { now - it } ?: 0)
            if (step is Route.Leaving.Leave) {
                if (tidying || money > 0) Log.line("[foxy] put away: still busy with the mint after 20s; leaving anyway")
                leave(step.afterMs)
                return true
            }
            return false
        }

        fun look() {
            if (run != parkRun || left) return
            // no page: no work of leaving to wait for
            val page = host() ?: return leave(0)
            var answered = false
            fun answer(tidying: Boolean) {
                if (answered || run != parkRun || left) return
                answered = true
                if (!decide(page, tidying)) after(LOOK_EVERY_MS) { look() }
            }
            // a page that does not answer within the second is not tidying (its JS may be throttled)
            after(READ_AT_MOST_MS) {
                if (!answered) Log.line("[foxy] put away: the page did not answer _tidying in ${READ_AT_MOST_MS}ms")
                answer(false)
            }
            page.read("!!(window.FoxyWallet && window.FoxyWallet._tidying)") { answer(it == "true") }
        }

        host()?.evaluate("window.FoxyWallet && window.FoxyWallet._putAway && window.FoxyWallet._putAway(true)")
        after(FIRST_LOOK_MS) { look() }
    }

    /** Foxy is back (ProcessLifecycleOwner's start). */
    fun back() {
        val first = !startedOnce
        startedOnce = true
        inFront = true
        if (promptStop) {
            // back from under Foxy's own confirmation: nothing was put away; its answer decides whether anything comes back
            promptStop = false
            parkRun += 1
            cancelTimers()
            val answer = promptAnswer
            if (answer != null) return settle(answer)
            awaitingAnswer = true
            val run = parkRun
            after(ANSWER_AT_MOST_MS) {
                if (run == parkRun && awaitingAnswer) {
                    Log.line("[foxy] put away: the confirmation did not answer in ${ANSWER_AT_MOST_MS}ms after the return; taken as no")
                    settle(false)
                }
            }
            return
        }
        // back: a putting-away still waiting stops here, and requests may leave again
        parkRun += 1
        cancelTimers()
        vault.endLeaving()
        SomethingNewWake.putAwayWorking = false
        Route.openDoor()
        if (first) return firstStart()
        val wentAway = backgroundedAt != null
        val away = backgroundedAt?.let { maxOf(0L, (sched.now() - it) / 1000) } ?: 0L
        backgroundedAt = null
        torBack(away)
        val h = host() ?: return
        h.cameBack()
        h.pushUptime()
        // any real trip to the background locks, however short (LOCK-C1, iOS 47cc2b16)
        h.evaluate("window.FoxyWallet && window.FoxyWallet._resumed(${pageAway(wentAway, away)})")
        resumedTold()
    }

    /** The activity is going: no timer outlives it. */
    fun cancel() {
        SomethingNewWake.putAwayWorking = false
        parkRun += 1
        awaitingAnswer = false
        awayEarly = false
        inFront = false
        cancelTimers()
    }
}
