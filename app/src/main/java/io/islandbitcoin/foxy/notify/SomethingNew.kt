package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.debug.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * SOMETHING NEW (iOS Build 34, Foxy/Notify/SomethingNew.swift at fe25a351; docs/NOTIFICATIONS.md there): off by default.
 * Turned on, the phone looks every six hours or so, over Tor, at its own mints and the Ecash ID's inbox
 * (SomethingNewWake.kt), and says "You have something new in Foxy" only if something came.
 *
 * Android (the keeper, 2026-12-11): the wake is Android's own JobScheduler periodic job (D1), there is no server and no
 * push (D8), so nothing about the switch ever leaves the phone: iOS's relay registration (/r, /u), its push token and its
 * ledger have nothing to do here. The hooks iOS gives them stay ([turnOff], [walletDeleted]) and do the rest of their
 * work: the switch off, the kept file gone, the job cancelled. The first home screen's one ask is Android 13's
 * POST_NOTIFICATIONS question, once; on Android 12 and older, or where it is granted already, no question (D3). Battery
 * optimisation is never asked about (D4).
 *
 * This object holds the rules' state and nothing of Android: the switch ([store]), the kept file ([kept]), the
 * notification centre ([center]) and the job ([jobs]) are handed in by SomethingNewAndroid.install, and by the tests.
 * Kept-file work is serialised on one lock; a wrap read is written in a batch half a second later, off the caller's thread.
 */
object SomethingNew {
    /** The switch, the phone's own word (SharedPreferences on a phone). */
    interface Store {
        var on: Boolean
    }

    /** What the system's notifications answer, and how one is shown. */
    interface Center {
        enum class Status { AUTHORIZED, NOT_DETERMINED, DENIED }

        fun status(): Status

        /** The system's own question (Android 13+'s POST_NOTIFICATIONS); `done` on the main thread. */
        fun request(done: (Boolean) -> Unit)

        /** "You have something new in Foxy": one at a time, a new one replacing the last. */
        fun post()

        /** Remove any delivered SOMETHING NEW alert (when Foxy opens / returns to front). */
        fun removeDelivered() {}
    }

    /** The periodic job (JobScheduler on a phone). */
    interface Jobs {
        fun schedule()
        fun cancel()
    }

    @Volatile var store: Store = object : Store { override var on = false }
    @Volatile var kept: SomethingNewRules.KeptFile? = null
    @Volatile var center: Center? = null
    @Volatile var jobs: Jobs? = null

    /** Whether Foxy is in front now (never post a SOMETHING NEW banner while Foxy is already open). */
    @Volatile var inFront: () -> Boolean = { false }

    /** Where the batched writes of wraps read go; a test calls [flushWraps] itself. */
    private val writer: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "foxy-something-new").apply { isDaemon = true } }
    }

    val enabled: Boolean get() = store.on

    /**
     * Where the kept file's work for the Ecash ID's inbox runs (review of P4, L4): never the main thread, where a full file
     * (about 450 KB) cost 10 to 65 ms a call on the emulator. One thread, in order: a plan seen before the look kept for it.
     * A test runs it in place.
     */
    @Volatile var worker: (Runnable) -> Unit = { writer.execute(it) }

    /**
     * (outside audit #3 AND-H4; iOS 33c8587e `seedTag`) The tag of the seed on the phone now, when known without asking the
     * person (StoreSeedTag.current, set by FoxyApplication); null where it is not known, and then the look sends nothing. A
     * test's own.
     */
    @Volatile var seedTag: () -> String? = { null }

    /** The words of the notification, as FoxyLang knows them (Localizable.strings "You have something new in Foxy"). */
    const val BODY = "You have something new in Foxy"
    const val TITLE = "Foxy"

    // MARK: The switch

    /**
     * The page's `somethingNew` action (FoxyBridge). `op`:
     *  - "first": the one ask by itself, on the first home screen: the system's question if it was never answered, and on
     *    with a yes: "ok" (on), "refused" (no, or refused before), "skip" (allowed already: left off, nothing asked).
     *  - "on": the switch turned on: the question if it was never answered; "ok" or "refused" (refused in Settings: the
     *    page says how to allow it there, and OPEN SETTINGS opens the app's notification settings).
     *  - "off": "ok".
     *  - "status": "on" or "off", the phone's own word.
     *  - "lookDrop": "ok", on or off (a new Ecash ID shown): the kept look's next-day REQs, made for the IDs before it, go.
     * `done` on the main thread for "first" and "on" (the question), at once for the rest.
     */
    fun handle(op: String, done: (String) -> Unit) = handle(op, emptyMap(), done)

    fun handle(op: String, body: Map<String, Any?>, done: (String) -> Unit) {
        when (op) {
            "first" -> turnOn(first = true, done)
            "on" -> turnOn(first = false, done)
            "off" -> {
                turnOff()
                done("ok")
            }
            "status" -> done(if (enabled) "on" else "off")
            /* (outside audit #3 AND-H7; iOS 33c8587e) a new Ecash ID shown: the next day's REQs, made for the IDs before it, go
             * (on the kept file's own thread, never the main one) */
            "lookDrop" -> {
                worker(Runnable { withKept { SomethingNewRules.lookNextDropped(it) to Unit } })
                done("ok")
            }
            "marks" -> {
                val today = (body["today"] as? Number)?.toInt() ?: (System.currentTimeMillis() / 86_400_000L).toInt()
                val raw = body["marks"] as? List<*> ?: emptyList<Any?>()
                val parsed = ArrayList<SomethingNewRules.Mark>(minOf(raw.size, SomethingNewRules.MARKS_MOST))
                for (item in raw) {
                    when (item) {
                        is List<*> -> {
                            val p = item.getOrNull(0) as? String ?: continue
                            val d = (item.getOrNull(1) as? Number)?.toInt() ?: continue
                            parsed.add(SomethingNewRules.Mark(p, d))
                        }
                        is Map<*, *> -> {
                            val p = item["p"] as? String ?: continue
                            val d = (item["d"] as? Number)?.toInt() ?: continue
                            parsed.add(SomethingNewRules.Mark(p, d))
                        }
                    }
                }
                worker(Runnable { keepMarks(parsed, today) })
                done("ok")
            }
            else -> done("")
        }
    }

    /** Re-reads Android's notification permission (launch and returning to the front): if notifications were turned off in Settings while SOMETHING NEW was on, turns it off here too. */
    fun syncPermission() {
        if (!enabled) return
        val status = center?.status() ?: return
        if (status != Center.Status.AUTHORIZED) {
            turnOff()
        }
    }

    private fun turnOn(first: Boolean, done: (String) -> Unit) {
        val refused = { refusedAt = clock(); done("refused") }
        val c = center ?: return refused()
        when (c.status()) {
            Center.Status.AUTHORIZED -> {
                if (first) return done("skip")
                switchedOn()
                done("ok")
            }
            Center.Status.NOT_DETERMINED -> c.request { granted ->
                if (!granted) return@request refused()
                switchedOn()
                done("ok")
            }
            Center.Status.DENIED -> refused()
        }
    }

    /** A monotonic clock in ms (a test's own). */
    @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** When SOMETHING NEW was last refused ([clock]); none yet: null. */
    @Volatile var refusedAt: Long? = null

    /** OPEN SETTINGS within this long of a refusal opens the app's notification settings (the page's NOTIFICATIONS ARE OFF). */
    const val SETTINGS_FOR_MS = 10 * 60 * 1000L

    /** Whether OPEN SETTINGS is the one under NOTIFICATIONS ARE OFF: SOMETHING NEW was refused in the last ten minutes. */
    fun notificationSettingsWanted(): Boolean = refusedAt?.let { clock() - it < SETTINGS_FOR_MS } ?: false

    /**
     * (outside audit #3 LOW) Another permission was asked (the camera's, Bluetooth's): the OPEN SETTINGS its refusal shows is
     * the app's own page, not SOMETHING NEW's notification settings.
     */
    fun otherPermissionAsked() {
        refusedAt = null
    }

    private fun switchedOn() {
        // (outside audit #3 LOW) on now: the refusal is over, and OPEN SETTINGS is the app's own page again
        refusedAt = null
        store.on = true
        Log.line("[foxy] something new: on; the phone looks every 6 hours")
        jobs?.schedule()
    }

    /** The switch turned off: what was kept for the look goes with it, and the job. */
    fun turnOff() {
        store.on = false
        synchronized(lock) {
            wrapsWaiting.clear()
            kept?.remove()
        }
        jobs?.cancel()
        Log.line("[foxy] something new: off")
    }

    /**
     * DELETE ALL DATA (SeedBridge `seedWipe`): off, and everything kept for it gone. iOS also forgets its push token and owes
     * the relay a removal (audit M12); Android has neither (D8), so this is [turnOff] where anything is on or kept.
     */
    fun walletDeleted() {
        val k = kept
        if (!enabled && (k == null || !k.file.exists())) return
        turnOff()
    }

    // MARK: What is kept for the look

    private val lock = Any()

    /**
     * Reads the file, lets `change` alter it and writes it back if it did. Null, and nothing written, where it cannot be read
     * now, or where nothing is installed (a JVM test with no file, a host before install).
     */
    fun <T> withKept(onlyOn: Boolean = false, change: (SomethingNewRules.Kept) -> Pair<SomethingNewRules.Kept, T>): T? {
        synchronized(lock) {
            /* (review of P4, L2) a write asked while on is let go when the switch went off meanwhile: turnOff and DELETE ALL
             * DATA remove the file under this lock, and a write after them would make it again */
            if (onlyOn && !enabled) return null
            val file = kept ?: return null
            val before = file.load() ?: return null
            val (after, out) = change(before)
            if (after != before) file.save(after)
            return out
        }
    }

    /**
     * The listen that heard every ID: today's REQs of today's group as the inbox sent them, and the next day's as it will
     * send them (CashuIdBridge). Kept only while SOMETHING NEW is on.
     */
    fun keepLook(look: SomethingNewRules.Look) {
        if (!enabled || (look.today.isEmpty() && look.tomorrow.isEmpty())) return
        // (outside audit #3 AND-H4) under the seed it was made with: another seed's look, wraps and told hashes go first
        val tag = seedTag()
        withKept(onlyOn = true) { k ->
            val under = SomethingNewRules.underSeed(k, tag)
            under.copy(look = look, seed = under.seed ?: tag) to Unit
        }
    }

    /**
     * (outside audit #3 AND-H4; iOS 33c8587e `seedIs`) The seed changed (made, replaced or restored: FoxyServices
     * `seedChanged`, on [worker]): what was kept under another seed goes now, its salt kept. Deleted (null) is [walletDeleted]'s.
     */
    fun seedIs(tag: String?) {
        if (!enabled || tag == null) return
        withKept { SomethingNewRules.underSeed(it, tag) to Unit }
    }

    /**
     * (Build 34 audit H10) A listen begins on `day` with the IDs' plan whose hash is `plan`: a look kept for another plan of
     * that day goes, so the look never sends REQs the inbox itself no longer sends (their fillers would show the real keys).
     */
    fun planSeen(day: Int, plan: String, next: String? = null) {
        if (!enabled) return
        withKept { k ->
            val look = k.look
            when {
                look == null -> k
                SomethingNewRules.lookStale(look, day, plan) -> k.copy(look = null)
                // (outside audit #3 AND-H7, beyond iOS) the next day's REQs made for another set of IDs than this listen's go
                next != null && SomethingNewRules.nextStale(look, day, next) -> SomethingNewRules.lookNextDropped(k)
                else -> k
            } to Unit
        }
    }

    /**
     * The REQs the look sends today: the inbox's own, or none. (outside audit #3 AND-H4, and the IOS-H1 form) Never another
     * seed's, nor any while the seed is not known: what was kept under another goes, and only the look kept under this one
     * is sent.
     */
    fun lookAsks(day: Int): List<CashuIdPeek.Ask> {
        val tag = seedTag()
        val reqs = withKept { k ->
            val under = SomethingNewRules.underSeed(k, tag)
            under to SomethingNewRules.lookReqs(under, day, tag)
        } ?: emptyList()
        return reqs.mapNotNull { CashuIdPeek.ask(it.since, it.keys) }
    }

    /** Wraps the inbox read, waiting to be written (one write for many: a listen reads them one after another). */
    private val wrapsWaiting = ArrayList<String>()
    private var wrapsWriteSoon = false

    /** A wrap to one of the ID's keys was read by the inbox: never news again. Any thread. */
    fun wrapRead(id: String) {
        if (!enabled || id.length != 64) return
        val schedule = synchronized(lock) {
            if (id !in wrapsWaiting) wrapsWaiting.add(id)
            val s = !wrapsWriteSoon
            wrapsWriteSoon = true
            s
        }
        if (schedule) writer.schedule({ flushWraps() }, 500, TimeUnit.MILLISECONDS)
    }

    /** The wraps waiting, written. */
    fun flushWraps() {
        val waiting = synchronized(lock) {
            val w = ArrayList(wrapsWaiting)
            wrapsWaiting.clear()
            wrapsWriteSoon = false
            w
        }
        if (waiting.isEmpty() || !enabled) return
        withKept(onlyOn = true) { k ->
            val wraps = ArrayList(k.wraps)
            for (id in waiting) if (id !in wraps) wraps.add(id)
            k.copy(wraps = if (wraps.size > SomethingNewRules.WRAPS_MOST) wraps.takeLast(SomethingNewRules.WRAPS_MOST) else wraps) to Unit
        }
    }

    /** The wraps read, or null where the file cannot be read now. */
    val wrapsRead: Set<String>?
        get() {
            flushWraps()
            return withKept { k -> k to k.wraps.toSet() }
        }

    /** (wake-collect) Wraps the look was sent, kept sealed for the open: how many were new to the file. Nothing while off. */
    fun keepHeld(events: List<SomethingNewRules.Held>): Int {
        if (!enabled || events.isEmpty()) return 0
        return withKept(onlyOn = true) { k ->
            val before = k.held?.size ?: 0
            val after = SomethingNewRules.hold(k, events)
            after to maxOf(0, (after.held?.size ?: 0) - before)
        } ?: 0
    }

    /** The wraps kept for the open, left in the file (review L2): the inbox is handed them, and [dropHeld] lets go of those it took. */
    fun heldNow(): List<String> {
        if (!enabled) return emptyList()
        return withKept { k -> k to SomethingNewRules.heldNow(k) } ?: emptyList()
    }

    /** `tried`: every wrap handed to the inbox this open; one never taken at HELD_TRIES_MOST opens goes (review L-c). */
    fun dropHeld(ids: Set<String>, tried: Set<String> = emptySet()) {
        if (ids.isEmpty() && tried.isEmpty()) return
        withKept { k -> SomethingNewRules.dropHeld(k, ids, tried) to Unit }
    }

    /** Copy marks for later copies of already-dealt-with Ecash ID payments, saved under the current seed while on. */
    fun keepMarks(marks: List<SomethingNewRules.Mark>, today: Int) {
        if (!enabled || marks.isEmpty()) return
        val tag = seedTag()
        withKept(onlyOn = true) { k ->
            val under = SomethingNewRules.underSeed(k, tag)
            val updated = SomethingNewRules.addMarks(under, marks, today)
            updated.copy(seed = updated.seed ?: tag) to Unit
        }
    }

    /** Active copy marks for UTC `day` under the current seed, pruning expired marks. */
    fun activeMarks(day: Int): Set<String> {
        val tag = seedTag()
        return withKept { k ->
            val under = SomethingNewRules.underSeed(k, tag)
            val pruned = SomethingNewRules.pruneMarks(under, day)
            val active = if (tag != null && pruned.seed == tag) SomethingNewRules.activeMarks(pruned, day) else emptySet()
            pruned to active
        } ?: emptySet()
    }

    // MARK: The notification

    /** Removes any delivered SOMETHING NEW alert (called when Foxy opens / comes to the front). */
    fun clearDelivered() {
        center?.removeDelivered()
    }

    /** Findings: the notification once, only for what was not read since the look started and not told before, and never while Foxy is in front. True if shown. */
    fun tell(found: List<String>): Boolean {
        if (!enabled || found.isEmpty() || inFront()) return false
        flushWraps()
        // only salted hashes are kept of what was told, in the file out of backups (review M3)
        val fresh = withKept(onlyOn = true) { k ->
            val remaining = SomethingNewRules.unread(found, k.wraps)
            val fresh = SomethingNewRules.fresh(remaining, k.told, k.salt)
            if (fresh.isEmpty()) k to false else k.copy(told = SomethingNewRules.remember(fresh, k.told)) to true
        } ?: false
        if (!fresh || inFront()) return false
        center?.post()
        return true
    }
}
