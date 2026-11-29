package io.islandbitcoin.foxy.webstore

import android.content.SharedPreferences
import io.islandbitcoin.foxy.bridge.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The launch of the native store, between the lock screen and the page
 * (Foxy/WebStore/StoreLaunch.swift), as plain steps a worker thread runs one
 * after another:
 *
 *  - [begin] (L1): the file is opened and checked whole, with the phone asked
 *    whether it is unlocked before and after.
 *  - [afterCheck] (L2, L4 to L6): the old store is read by a script in a page of
 *    the wallet's origin ([OldStore]), every decision is [StoreStages.decide]'s,
 *    and each step changes one store or nothing. In mode 1 the comparison and
 *    the correction are the writer's first item, never waited for by the page.
 *  - [preparePage] (L7): the mode's document-start script and `.store.js` armed
 *    for one load of the page.
 *
 * Every step is safe to run twice, so a launch killed anywhere starts again
 * cleanly: nothing is renamed before it is closed, a new file is made only
 * after the rename, and the old store is only ever written by one script at a
 * time, each of which can be cut off and run again.
 *
 * Threads. The file's connection is used by one thread at a time: by the
 * shared open thread while it is opened, set aside, made or closed (one launch
 * after another), by the launch's own thread before the writer exists, and by
 * the writer's thread alone from then on. The launch's calls block; they are
 * never made on the main thread.
 */
class StoreLaunch(
    val folder: File,
    private val opener: StoreDisk.Opener,
    private val notes: Notes,
    private val seed: StoreSeedLink,
    /** A launch of a new app process (a hand-over is confirmed only then). */
    val newProcess: Boolean,
    /** The build stage this launch may move a phone to. */
    val build: Int = StoreStages.BUILD,
    /** The app's version, for the report rows. */
    private val buildName: String = "?",
    /**
     * A native-only launch (StoreStages.NATIVE_ONLY, iOS Build 27): mode 3 or no page, the old store brought in once
     * and never written ([afterCheckNative]). The app's launches are; false runs the staged move, kept for its tests.
     */
    val nativeOnly: Boolean = false,
) {
    /** Small values kept across launches (SharedPreferences in the app). */
    interface Notes {
        fun int(key: String): Int
        fun string(key: String): String?
        fun put(key: String, value: Int)
        fun put(key: String, value: String)
        fun remove(key: String)

        companion object {
            fun of(prefs: SharedPreferences): Notes = object : Notes {
                override fun int(key: String) = prefs.getInt(key, 0)
                override fun string(key: String) = prefs.getString(key, null)
                override fun put(key: String, value: Int) { prefs.edit().putInt(key, value).commit() }
                override fun put(key: String, value: String) { prefs.edit().putString(key, value).commit() }
                override fun remove(key: String) { prefs.edit().remove(key).commit() }
            }
        }
    }

    /** The launch outcome for the host. */
    sealed class Outcome {
        /** Load the page (the store, if any, is ready for it). */
        object Load : Outcome()
        /** Back to the lock screen: nothing was decided. */
        object Wait : Outcome()
        /** A message instead of the page: nothing is sent, both stores kept. */
        class Stop(val words: String) : Outcome()
    }

    /** What one load of the page is given. */
    class Page(val gen: Int, val mode: Int, val modeScript: String)

    companion object {
        /** The unreadable opens in a row, across launches. */
        const val STREAK_KEY = "foxy.nativeStore.unreadable"
        /** The launches in a row whose old store could not be read while the file is the truth. */
        const val EXPORT_STREAK_KEY = "foxy.nativeStore.exportFailed"
        /** The tag of a seed this build made, replaced or deleted, until the file has taken it. */
        const val PENDING_TAG_KEY = "foxy.nativeStore.seedTagPending"
        /** Beside the file: START EMPTY begun, removed when the new file is whole. */
        const val STARTING_EMPTY_NAME = "starting-empty"
        const val STARTED_EMPTY_JOB_KEY = "startedEmptyJob"
        /** In the file: the print of the old store it was brought in from (StoreStages.oldPrint), and how many keys came. */
        const val BROUGHT_FROM_KEY = "broughtFrom"
        const val BROUGHT_IN_KEY = "broughtIn"
        /** In the file before the hand-over is confirmed: the tag of the last seed read since the offer. */
        const val READ_SINCE_OFFER_KEY = "seedReadSinceOffer"
        /**
         * ERASE ran since the last comparison (set by [erased], removed once a comparison has run): a file left
         * holding money then is corrected to empty, never kept (StoreStages.Found.erased).
         */
        const val ERASED_KEY = "foxy.nativeStore.erased"
        /** Stage 1 launches in a row that made no file for want of free space, said in the first copy's report row. */
        const val LOW_SPACE_KEY = "foxy.nativeStore.lowSpace"
        /** At stage 1 no file is made with less free space than this: the old store, the truth, may need the room. */
        const val FREE_FLOOR: Long = 64L * 1024 * 1024
        /** How long the file's open may take before a session whose old store is the truth goes on without it. */
        @Volatile var openDeadlineMs: Long = 5_000
        /** How long the open may take on a phone whose file is, or may be, the truth: the launch waits for it. */
        const val OPEN_LIMIT_MS: Long = 60_000
        /** Tests: run on the open thread after the hint is read and before the file is opened (a slow disk). */
        @Volatile var openPause: (() -> Unit)? = null

        /** The usable space on the volume of `folder` (or of the first of its parents that exists); null when it will not say. */
        fun volumeFree(folder: File): Long? {
            var at: File? = folder
            while (at != null && !at.exists()) at = at.parentFile
            val free = try { at?.usableSpace } catch (_: Exception) { null } ?: return null
            return if (free > 0) free else null
        }

        /** Every open, set-aside, new file and close of the file, one after another, across launches. */
        private val openThread = Executors.newSingleThreadExecutor { r -> Thread(r, "foxy-store-open").also { it.isDaemon = true } }

        private fun <T> onOpen(work: () -> T): T = openThread.submit(work).get(OPEN_LIMIT_MS, TimeUnit.MILLISECONDS)

        /** Waits until every open and close given so far is done (tests, and a launch that follows a close). */
        fun settleOpens() { onOpen { } }

        fun stopWords(why: String?): String = when (why) {
            "twoWallets" -> "Another version of Foxy used this phone after this one, and the money it took is in a separate store.\n\nBoth are kept exactly as they are. Nothing was sent. Do not erase anything; ask for help before going on."
            "seedChanged" -> "The wallet's words on this phone are not the ones its store was made with.\n\nBoth are kept exactly as they are. Nothing was sent. Restore with your words, or ask for help."
            "seedUnknown" -> "Foxy must check that the wallet's words on this phone are the ones its store was made with.\n\nNothing was sent. Tap CHECK and approve, as when you pay."
            "cannotOpen" -> "Foxy could not open its stored wallet.\n\nNothing was changed or removed. Close Foxy and open it again."
            "oldWords" -> "This phone still holds wallet words from an older version of Foxy, in the store that version kept.\n\nNothing was moved, sent or changed. Install the previous version and open it once, so it moves the words to the phone, then install this one again."
            "newer" -> "A newer version of Foxy used this phone, and this version cannot read its store.\n\nNothing was sent or changed. Install the newest Foxy to open this wallet."
            else -> "Foxy could not read its store on this phone. Restore with your words.\n\nNothing was sent, and the damaged store is kept on the phone."
        }

        /** A START EMPTY a kill or a failure cut short, finished before the launch opens the file. null when there was none. */
        fun finishStartEmpty(folder: File, opener: StoreDisk.Opener, unlocked: () -> Boolean): String? {
            val mark = File(folder, STARTING_EMPTY_NAME)
            val d = try { mark.readText() } catch (_: Exception) { return null }
            val o = try { Json.parse(d) as? Map<*, *> } catch (_: Exception) { null }
            val stage = (o?.get("stage") as? Double)?.toInt()
            if (o == null || stage == null || stage !in 2..3) {
                // a mark that cannot be read is no choice of anyone's: it goes, and the launch decides as without it
                mark.delete()
                return "a START EMPTY mark that could not be read was removed"
            }
            return try {
                val onchain = (o[MARK_ONCHAIN] as? String)?.let { it to ((o[MARK_ONCHAIN_GIVEN] as? String) ?: OnchainCarry.given(listOf(it))) }
                val said = makeEmpty(folder, opener, stage, o["tag"] as? String, o["job"] as? String, null, unlocked, onchain)
                "START EMPTY cut short is finished: a new empty file at stage $stage" + (if (said.isEmpty()) "" else "; " + said.joinToString("; "))
            } catch (e: Exception) {
                "START EMPTY cut short could not be finished yet (${e.message}); tried again next launch"
            }
        }

        /** In START EMPTY's mark: the on-chain address records its new file is given, and the meta naming them (iOS ca561957). */
        const val MARK_ONCHAIN = "onchain"
        const val MARK_ONCHAIN_GIVEN = "onchainGiven"

        /**
         * START EMPTY's steps after its mark: the file set aside unless it is this job's new one, a new file given its
         * stage, tag, job and the on-chain address records (`onchain`: the value and the meta naming it), then the mark removed.
         */
        private fun makeEmpty(folder: File, opener: StoreDisk.Opener, stage: Int, tag: String?, job: String?, stopAfter: Int?,
                              unlocked: () -> Boolean = { true }, onchain: Pair<String, String>? = null): List<String> {
            val said = ArrayList<String>()
            val mark = File(folder, STARTING_EMPTY_NAME)
            if (NativeStore.exists(folder)) {
                when (val o = NativeStore.open(folder, opener, notifyLang = false, unlocked = unlocked)) {
                    is NativeStore.Opened.Good -> {
                        val s = o.store
                        if (job != null && s.meta(STARTED_EMPTY_JOB_KEY) == job) {
                            // this job's own file, whole (a kill came before the mark was removed): only the mark is left
                            s.close()
                            mark.delete()
                            return listOf("the new file was whole already")
                        }
                        // the new file a kill left before its stage was written: empty, at 0, and made by nothing else
                        val isNew = s.rows == 0 && s.reached == 0
                        s.close()
                        if (!isNew) said.add("the store that could not be used is kept as " + NativeStore.setAside(folder).name)
                    }
                    is NativeStore.Opened.Bad -> said.add("the store that could not be used is kept as " + NativeStore.setAside(folder).name)
                    is NativeStore.Opened.Unreadable -> throw NativeStore.BadFile("the file could not be read (${o.why})")
                }
            }
            if (stopAfter == 1) return said
            val s = (NativeStore.open(folder, opener, notifyLang = false, unlocked = unlocked) as? NativeStore.Opened.Good)?.store ?: throw NativeStore.BadFile("a new file could not be made")
            try {
                if (stopAfter == 2) return said
                val meta = HashMap<String, String>()
                meta["reached"] = stage.toString()
                meta["startedEmpty"] = "1"
                if (job != null) meta[STARTED_EMPTY_JOB_KEY] = job
                if (tag != null) meta["seedTag"] = tag
                if (onchain != null) {
                    // the records and the meta naming them in the one transaction that gives the file its stage
                    meta[OnchainCarry.META_KEY] = onchain.second
                    s.put(listOf(NativeStore.Change(OnchainCarry.KEY, onchain.first)), meta)
                    said.add("the on-chain address records kept")
                } else {
                    s.setMeta(meta)
                }
                s.addReport(StoreReport.json(mapOf("at" to now(), "said" to "started empty at stage $stage", "steps" to said)))
                mark.delete()
            } finally {
                s.close()
            }
            return said
        }

        private fun now(): Long = System.currentTimeMillis() / 1000

        /** The on-chain address records the file there holds, where it opens good; none otherwise. On the open thread. */
        private fun fileOnchain(folder: File, opener: StoreDisk.Opener): List<String> {
            if (!NativeStore.exists(folder)) return emptyList()
            val o = try { NativeStore.open(folder, opener, notifyLang = false) { true } } catch (_: Exception) { return emptyList() }
            val st = (o as? NativeStore.Opened.Good)?.store ?: return emptyList()
            return try {
                st.readAll().filter { it.first == OnchainCarry.KEY }.map { it.second }
            } catch (_: Exception) {
                emptyList()
            } finally {
                st.close()
            }
        }
    }

    var log: (String) -> Unit = {}
    /** Whether the phone is unlocked now (app data is readable from the first unlock; the host may ask the platform). */
    var unlocked: () -> Boolean = { true }
    /** Where the writer's callbacks and the launch's later words run; the main thread in the app. */
    var callbacks: Executor = Executor { it.run() }
    /** A report row the page has not seen (mode 1's comparison lands after the page loaded). */
    var onReport: ((String) -> Unit)? = null
    /** The session stopped after the page loaded (a seed read that is not the file's), with the words. */
    var sessionStopped: ((String) -> Unit)? = null
    /** The free space on the store's volume, in bytes; null when the phone will not say. */
    var freeBytes: () -> Long? = { volumeFree(folder) }

    /** `.store.js` for the load being prepared: armed by [preparePage], taken once by whatever serves it. */
    val door = StoreScriptDoor()

    @Volatile var store: NativeStore? = null; private set
    @Volatile var writer: StoreWriter? = null; private set
    @Volatile var mode = 1; private set
    var plan: StoreStages.Plan? = null; private set
    /** Whether the page is told the old store holds the offer. */
    var offered = false; private set
    private var offerMade = false
    private val reportRows = ArrayList<String>()

    private sealed class Opened {
        object Missing : Opened()
        class Good(val store: NativeStore) : Opened()
        class Bad(val why: String, val reached: Int?) : Opened()
        class Unreadable(val why: String) : Opened()

        val state: StoreStages.FileState
            get() = when (this) {
                Missing -> StoreStages.FileState.MISSING
                is Good -> StoreStages.FileState.GOOD
                is Bad -> StoreStages.FileState.BAD
                is Unreadable -> StoreStages.FileState.UNREADABLE
            }
    }

    /** What L1 read of a good file. */
    private class Facts(
        var reached: Int = 0,
        var oldCleared: Boolean = false,
        var seedTag: String? = null,
        var fromSpare: Boolean = false,
        var startedEmpty: Boolean = false,
        var seedReadOther: String? = null,
        /** A file at reached 0 or 1 holds money or history (StoreStages.holdsMoney). */
        var money: Boolean = false,
    )

    /** What the open thread found, handed to the launch only while the launch still waits for it. */
    private class InFlight {
        var given = false
        var hintRead = false
        var hint: Int? = null
        var done = false
        var opened: Opened? = null
        var facts = Facts()
        var store: NativeStore? = null
    }

    private var opened: Opened? = null
    private var facts = Facts()
    private var hint: Int? = null
    private var wasUnlocked = true
    private var seedSaid = "none"
    private var nextMode = 1
    /** The file's open did not answer within [openDeadlineMs] on a phone whose old store is the truth. */
    private var openTimedOut = false
    /** The name a file holding money the old store lacked was kept under (StoreStages.Plan.keptMoney). */
    private var keptAs: String? = null

    /** Why this launch stopped, or why its session was stopped. */
    var stopKind: String? = null; private set
    /** The old store's on-chain address records as this launch read them: START EMPTY's new file is given them. */
    private var oldOnchain: List<String> = emptyList()

    /** Set by a stop for a damaged store or a changed seed: the stage START EMPTY makes its new file at. */
    var startEmptyStage: Int? = null; private set

    // L1

    /**
     * L1. A missing file is opened (and so made) only once the launch has decided to make one.
     *
     * The open runs on the open thread. A phone whose old store is the truth (the hint read and below 2) waits for
     * it [openDeadlineMs], then goes on without the file this session; whatever the open finds after that is closed
     * where it lands. A phone whose file is, or may be, the truth, or whose hint could not be read yet, waits for the
     * open up to [OPEN_LIMIT_MS], as before.
     */
    fun begin() {
        // a session stopped by a seed read refused every read until now, the next launch
        if (seed.truthTag == StoreSeedLink.REFUSE_EVERY) seed.truthTag = null
        val before = unlocked()
        val box = InFlight()
        val started = System.nanoTime()
        val openEpoch = StoreLangLink.epoch()
        val job: Future<*> = openThread.submit {
            finishStartEmpty(folder, opener, unlocked)?.let { log(it) }
            val h = NativeStore.readHint(folder)
            synchronized(box) { box.hintRead = true; box.hint = h }
            openPause?.invoke()
            var found = Facts()
            var good: NativeStore? = null
            val result = when {
                // START EMPTY chosen and not yet finished: nothing is decided until it is
                File(folder, STARTING_EMPTY_NAME).exists() -> Opened.Unreadable("START EMPTY is not finished yet")
                !NativeStore.exists(folder) -> Opened.Missing
                else -> when (val o = NativeStore.open(folder, opener, notifyLang = false, unlocked = unlocked)) {
                    is NativeStore.Opened.Good -> {
                        val s = o.store
                        found = Facts(s.reached, s.meta("oldCleared") == "1", s.seedTag, s.meta("fromSpare") == "1",
                            s.meta("startedEmpty") == "1", s.meta("seedReadOther"))
                        // at stage 0 or 1 whether the copy holds money, read here with the open
                        if (s.reached <= 1) found.money = try { s.holdsMoney() } catch (_: Exception) { false }
                        good = s
                        Opened.Good(s)
                    }
                    is NativeStore.Opened.Bad -> Opened.Bad(o.why, o.reached)
                    is NativeStore.Opened.Unreadable -> Opened.Unreadable(o.why)
                }
            }
            val given = synchronized(box) {
                if (!box.given) { box.done = true; box.opened = result; box.facts = found; box.store = good }
                box.given
            }
            // the launch went on without it: whatever this open found is closed here, on the open thread
            if (given) good?.close() else good?.let { StoreLangLink.notifyIfUnchanged(it.lang, openEpoch) }
        }
        fun waitFor(ms: Long): Boolean = try {
            job.get(maxOf(0, ms), TimeUnit.MILLISECONDS); true
        } catch (_: TimeoutException) {
            false
        }
        var done = waitFor(openDeadlineMs)
        if (!done) {
            val gaveUp = synchronized(box) {
                // a native-only launch never goes on without the file: the page cannot run without it
                val may = !nativeOnly && !box.done && box.hintRead && (box.hint ?: 0) < 2
                if (may) box.given = true
                may
            }
            if (gaveUp) {
                openTimedOut = true
                hint = synchronized(box) { box.hint }
                wasUnlocked = true
                opened = Opened.Unreadable("the file's open did not answer within ${openDeadlineMs} ms")
                return
            }
            done = waitFor(OPEN_LIMIT_MS - (System.nanoTime() - started) / 1_000_000)
            if (!done) {
                // the launch's own time limit: given up, and what the open finds later is closed where it lands
                synchronized(box) { box.given = true; hint = box.hint }
                throw TimeoutException("the file's open did not answer in ${OPEN_LIMIT_MS / 1000} s")
            }
        }
        synchronized(box) {
            hint = box.hint
            facts = box.facts
            opened = box.opened
            store = box.store
        }
        wasUnlocked = before && unlocked()
    }

    /** The file is, or by the hint may be, the wallet's truth (stage 2 or 3): the page is then never started without it. */
    val fileIsTheTruth: Boolean
        get() {
            if ((hint ?: 0) >= 2) return true
            return when (val o = opened) {
                is Opened.Good -> facts.reached >= 2
                is Opened.Bad -> (o.reached ?: 0) >= 2
                else -> false
            }
        }

    // L2, L4 to L6

    /** After L1, with a page of the wallet's origin ready to run the old store's scripts. */
    fun afterCheck(old: OldStore): Outcome {
        if (opened == null) begin()
        if (nativeOnly) return afterCheckNative(old)
        val answer = old.run(OldStore.EXPORT, OldStore.arguments())
        val r = answer.getOrNull()
        if (r == null) {
            val why = answer.exceptionOrNull()?.message ?: "no answer"
            if (fileIsTheTruth) {
                // a page started now would run on the old store alone, a spare or a tombstone: it is not started
                val n = notes.int(EXPORT_STREAK_KEY) + 1
                notes.put(EXPORT_STREAK_KEY, n)
                log("THE OLD STORE COULD NOT BE READ ($why), $n launch(es) in a row; the file is the truth, so the page is not started without it")
                noteRow(mapOf("said" to "the old store could not be read at launch; the page was not started", "inARow" to n))
                closeForSession()
                return if (n >= StoreStages.UNREADABLE_BEFORE_MESSAGE) Outcome.Stop(stopWords("cannotOpen")) else Outcome.Wait
            }
            log("the old store could not be read for the comparison ($why); this launch runs as before, with no copy")
            closeForSession()
            return Outcome.Load
        }
        notes.remove(EXPORT_STREAK_KEY)
        return decideAndAct(old, r)
    }

    private fun decideAndAct(oldStore: OldStore, r: Map<String, Any?>): Outcome {
        var (old, items) = OldStore.exported(r)
        if (openTimedOut) {
            // the old store handed over (an offered phone): never a session without the file; back to the lock screen
            if (old.tombstone) {
                log("the file's open did not answer in time and the old store was handed over; back to the lock screen, nothing decided")
                closeForSession()
                return Outcome.Wait
            }
            log("THE FILE'S OPEN DID NOT ANSWER IN TIME; this session runs on the old store as before, with no copy, and the file is left as it is")
            plan = StoreStages.Plan(noFile = true)
            closeForSession()
            return Outcome.Load
        }
        val o = opened
        val state = o?.state ?: StoreStages.FileState.MISSING
        var streak = notes.int(STREAK_KEY)
        if (state == StoreStages.FileState.UNREADABLE) { streak += 1; notes.put(STREAK_KEY, streak) }
        else if (streak != 0) notes.remove(STREAK_KEY)
        var reached: Int? = null
        var oldCleared = false
        var fileTag: String? = null
        when (o) {
            is Opened.Good -> { reached = facts.reached; oldCleared = facts.oldCleared; fileTag = facts.seedTag }
            is Opened.Bad -> reached = o.reached
            else -> {}
        }
        // a tag this build gave the file that the file refused: written now, when the note vouches for the seed on the phone
        val s0 = store
        val pending = notes.string(PENDING_TAG_KEY)
        if (o is Opened.Good && s0 != null && !pending.isNullOrEmpty() && pending != fileTag && seed.known() == pending) {
            try {
                s0.setMeta(mapOf("seedTag" to pending, "seedReadOther" to null))
                log("the seed's tag the file had refused is written now")
                fileTag = pending
                facts.seedTag = pending
                facts.seedReadOther = null
                notes.remove(PENDING_TAG_KEY)
            } catch (e: Exception) {
                log("the seed's tag the file had refused could not be written yet (${e.message})")
            }
        }
        // an old store without its tombstone over a good file at stage 2 or 3: does it hold anything the file lacks
        val s1 = store
        if (o is Opened.Good && s1 != null && (reached ?: 0) >= 2 && !old.tombstone) {
            old = old.copy(holdsMore = StoreStages.holdsMore(items, old.legacyWords, s1.sums()))
        }
        var seedTag = seed.against(fileTag)
        val other = facts.seedReadOther
        if (seedTag == "none" && !other.isNullOrEmpty() && other != fileTag && o is Opened.Good) {
            // a session read a seed that was not the file's; the words may have been put back since: one read decides
            seedTag = "unknown"
        }
        val found = StoreStages.Found(
            build = build, file = state, reached = reached, old = old, newProcess = newProcess,
            unreadableStreak = if (state == StoreStages.FileState.UNREADABLE) streak else 0,
            oldCleared = oldCleared, hint = hint, unlocked = wasUnlocked && unlocked(), seedTag = seedTag,
            fileFromSpare = facts.fromSpare, startedEmpty = facts.startedEmpty, fileTagged = !fileTag.isNullOrEmpty(),
            fileMoney = facts.money, erased = notes.int(ERASED_KEY) != 0,
        )
        seedSaid = seedTag
        var p = StoreStages.decide(found)
        if (p.handover == "compareFirst" || (p.compare && build >= 2 && (reached ?: 0) == 1)) {
            // a launch that may hand over waits for the comparison's answer, then decides again with it
            val s = store
            if (s != null) {
                val c = StoreReport.compare(items, s.sums(), s.salt)
                p = StoreStages.decide(found.copy(equal = c.equal))
            }
        }
        return finish(p, oldStore, items, old)
    }

    private fun finish(p: StoreStages.Plan, oldStore: OldStore, items: List<Pair<String, String>>, old: StoreStages.Old): Outcome {
        plan = p
        log("launch: build $build, file ${opened?.state?.word ?: "?"}, plan mode ${p.mode}" +
            (if (p.noFile) ", no file this session" else "") + (if (p.handover != "none") ", hand-over ${p.handover}" else "") +
            (if (p.stage3 != "none") ", stage 3 ${p.stage3}" else "") + ", seed $seedSaid")
        when (p.open) {
            "wait" -> {
                log("the file could not be read (${unreadableWhy()}); back to the lock screen, nothing decided")
                closeForSession()
                return Outcome.Wait
            }
            "cannotOpen" -> {
                closeForSession()
                return Outcome.Stop(stopWords("cannotOpen"))
            }
            "stop" -> {
                // START EMPTY (the stop screen's one button) makes a new empty file at the stage the phone had reached,
                // never at a stage outside 2 to 3
                if (p.stop == "damaged" || p.stop == "seedChanged") {
                    startEmptyStage = minOf(StoreStages.LAST_STAGE, maxOf(2, reachedAtStop(), hint ?: 0))
                }
                stopKind = p.stop
                closeForSession()
                return Outcome.Stop(stopWords(p.stop))
            }
        }
        if (p.noFile) {
            log("THE FILE COULD NOT BE READ twice in a row (${unreadableWhy()}); this session runs on the old store as before, with no copy, and the file is left as it is")
            closeForSession()
            return Outcome.Load
        }
        var made = store?.madeNow ?: false
        val making = p.setAside || p.newFile || store == null
        // stage 1: no file is made with too little room left, which the old store (the truth) may need
        if (making && p.mode == 1 && p.card == null && !old.tombstone && (hint ?: 0) < 2) {
            val free = freeBytes()
            if (free != null && free < FREE_FLOOR) {
                val n = notes.int(LOW_SPACE_KEY) + 1
                notes.put(LOW_SPACE_KEY, n)
                log("too little free space (${free / (1024 * 1024)} MB, under ${FREE_FLOOR / (1024 * 1024)} MB): no file is made this launch ($n in a row); this session runs on the old store as before, with no copy")
                closeForSession()
                return Outcome.Load
            }
        }
        if (making) {
            // a bad file is renamed aside (closed first), then a new one is made; a missing file is made now
            val was = store
            store = null
            val result = onOpen {
                was?.close()
                var why = ""
                if (p.setAside) {
                    why = try { "set aside as " + NativeStore.setAside(folder).name } catch (e: Exception) { "COULD NOT BE SET ASIDE: ${e.message}" }
                }
                why to NativeStore.open(folder, opener) { true }
            }
            if (result.first.isNotEmpty()) {
                log((if (p.keptMoney) "the copy held money the old store has none of; it was " else "the damaged file was ") + result.first)
            }
            if (p.keptMoney && result.first.startsWith("set aside as ")) keptAs = result.first.removePrefix("set aside as ")
            val madeStore = (result.second as? NativeStore.Opened.Good)?.store
            if (madeStore == null) {
                log("a new file could not be made; this session runs on the old store as before, with no copy")
                return Outcome.Load
            }
            store = madeStore
            tagNewFile(madeStore)
            made = true
        }
        return act(p, oldStore, items, old, made)
    }

    // The native-only launch (iOS Build 27's file alone, with Android's bring-in)

    /**
     * After L1, native-only. The old store is read (the export, in the check page) because a new file is filled from it,
     * and because a good file is held to it: the old store written after it was brought in is an older build's money.
     * A launch that must bring the old store in and cannot read it waits, and after three in a row says it cannot open:
     * a new empty file is never made over money the old store may hold. A good file at reached 2 or 3 goes on without it.
     */
    private fun afterCheckNative(oldStore: OldStore): Outcome {
        val answer = oldStore.run(OldStore.EXPORT, OldStore.arguments())
        val r = answer.getOrNull()
        val o = opened
        val fileIsWallet = o is Opened.Good && facts.reached >= 2
        if (r == null && !fileIsWallet && o !is Opened.Unreadable) {
            val n = notes.int(EXPORT_STREAK_KEY) + 1
            notes.put(EXPORT_STREAK_KEY, n)
            log("THE OLD STORE COULD NOT BE READ (${answer.exceptionOrNull()?.message ?: "no answer"}), $n launch(es) in a row; it is brought in before anything else, so the page is not started")
            closeForSession()
            return if (n >= StoreStages.UNREADABLE_BEFORE_MESSAGE) Outcome.Stop(stopWords("cannotOpen")) else Outcome.Wait
        }
        if (r != null) notes.remove(EXPORT_STREAK_KEY)
        else log("the old store could not be read (${answer.exceptionOrNull()?.message ?: "no answer"}); the file is the wallet, and the launch goes on without it")
        val (old, items) = if (r != null) OldStore.exported(r) else StoreStages.Old() to emptyList()
        // the old store's on-chain address records, for a START EMPTY this launch may lead to (iOS ca561957)
        oldOnchain = items.filter { it.first == OnchainCarry.KEY }.map { it.second }
        val state = o?.state ?: StoreStages.FileState.MISSING
        var streak = notes.int(STREAK_KEY)
        if (state == StoreStages.FileState.UNREADABLE) { streak += 1; notes.put(STREAK_KEY, streak) }
        else if (streak != 0) notes.remove(STREAK_KEY)
        var reached: Int? = null
        var fileTag: String? = null
        when (o) {
            is Opened.Good -> { reached = facts.reached; fileTag = facts.seedTag }
            is Opened.Bad -> reached = o.reached
            else -> {}
        }
        // a tag this build gave the file that the file refused: written now, when the note vouches for the seed on the phone
        val s0 = store
        val pending = notes.string(PENDING_TAG_KEY)
        if (o is Opened.Good && s0 != null && !pending.isNullOrEmpty() && pending != fileTag && seed.known() == pending) {
            try {
                s0.setMeta(mapOf("seedTag" to pending, "seedReadOther" to null))
                fileTag = pending
                facts.seedTag = pending
                facts.seedReadOther = null
                notes.remove(PENDING_TAG_KEY)
            } catch (e: Exception) {
                log("the seed's tag the file had refused could not be written yet (${e.message})")
            }
        }
        var seedTag = seed.against(fileTag)
        val other = facts.seedReadOther
        if (seedTag == "none" && !other.isNullOrEmpty() && other != fileTag && o is Opened.Good) seedTag = "unknown"
        seedSaid = seedTag
        // the old store written since it was brought in, holding money: an older build ran on this phone since
        val brought = (o as? Opened.Good)?.let { store?.meta(BROUGHT_FROM_KEY) }
        val oldChanged = r != null && fileIsWallet && brought != null && old.money && StoreStages.oldPrint(items) != brought
        val found = StoreStages.Found(
            build = build, file = state, reached = reached, old = old, newProcess = newProcess,
            unreadableStreak = if (state == StoreStages.FileState.UNREADABLE) streak else 0,
            hint = hint, unlocked = wasUnlocked && unlocked(), seedTag = seedTag, fileTagged = !fileTag.isNullOrEmpty(),
            oldChanged = oldChanged,
        )
        val p = StoreStages.decideNativeOnly(found)
        plan = p
        log("launch (native only): file ${state.word}, reached ${reached ?: "-"}, " + (if (p.bringIn) "the old store brought in (${items.size} keys)" else "mode ${p.mode}") +
            (p.stop?.let { ", stop $it" } ?: "") + ", seed $seedSaid")
        when (p.open) {
            "wait" -> { closeForSession(); return Outcome.Wait }
            "cannotOpen" -> { closeForSession(); return Outcome.Stop(stopWords("cannotOpen")) }
            "stop" -> {
                if (p.stop == "damaged" || p.stop == "seedChanged") startEmptyStage = StoreStages.LAST_STAGE
                stopKind = p.stop
                closeForSession()
                return Outcome.Stop(stopWords(p.stop))
            }
        }
        if (p.setAside || p.newFile || store == null) {
            val was = store
            store = null
            val result = onOpen {
                was?.close()
                var why = ""
                if (p.setAside) {
                    /* A set-aside cut short leaves the file, or its log, under the live name, and a file opened there would be
                     * that one, or a new one that replays the old log: nothing is made (iOS StoreLaunch "could not be set
                     * aside; nothing was made", FOXY-MED-74). The next launch finishes the set-aside from its mark. */
                    why = try { "set aside as " + NativeStore.setAside(folder).name } catch (e: Exception) {
                        return@onOpen "COULD NOT BE SET ASIDE: ${e.message}" to null
                    }
                }
                why to NativeStore.open(folder, opener) { true }
            }
            if (result.first.isNotEmpty()) log("the file before was " + result.first)
            if (result.second == null) {
                log("the store there could not be set aside; nothing was made")
                closeForSession()
                return Outcome.Stop(stopWords("cannotOpen"))
            }
            val made = (result.second as? NativeStore.Opened.Good)?.store
            if (made == null) {
                log("a new file could not be made; the page is not started without it")
                closeForSession()
                return Outcome.Stop(stopWords("cannotOpen"))
            }
            store = made
            tagNewFile(made)
        }
        val s = store ?: return Outcome.Stop(stopWords("cannotOpen"))
        synchronized(reportRows) { reportRows.clear(); reportRows.addAll(s.reports()) }
        val w = StoreWriter(s)
        w.callbacks = callbacks
        writer = w
        seed.sink = { tag ->
            notes.put(PENDING_TAG_KEY, tag ?: "")
            if (seed.truthTag != null) seed.truthTag = tag
            w.onThread { st ->
                try {
                    st.setMeta(mapOf("seedTag" to (tag ?: ""), "seedReadOther" to null))
                    if (notes.string(PENDING_TAG_KEY) == (tag ?: "")) notes.remove(PENDING_TAG_KEY)
                } catch (e: Exception) {
                    callbacks.execute { log("the seed's tag could not be written to the file (${e.message}); it is written again at the next read of the seed") }
                }
            }
        }
        seed.fill = { tag -> w.onThread { st -> fill(st, tag) } }
        seed.known()?.let { seed.fill?.invoke(it) }
        if (p.bringIn) {
            // every key of the old store, in the one write that makes the file the wallet (reached 3); the old store is not written
            val changes = StoreReport.corrections(items, emptyMap())
            val meta = linkedMapOf("reached" to "3", "quiet" to "0", BROUGHT_FROM_KEY to StoreStages.oldPrint(items), BROUGHT_IN_KEY to changes.size.toString())
            val failed = onWriter(w) { st -> try { st.put(changes, meta); null } catch (e: Exception) { e.message ?: e.toString() } }
            if (failed != null) {
                log("THE OLD STORE COULD NOT BE BROUGHT IN ($failed); the page is not started, and the next launch tries again")
                closeForSession()
                return Outcome.Stop(stopWords("cannotOpen"))
            }
            val line = StoreReport.json(mapOf("at" to now(), "build" to buildName, "said" to "the old store brought in", "keys" to changes.size, "mode" to 3))
            w.onThread { st -> try { st.addReport(line) } catch (_: Exception) {} }
            synchronized(reportRows) { reportRows.add(line) }
            log("the old store brought in: ${changes.size} keys, the file is the wallet from now on (reached 3)")
        } else if (p.commitReached != null) {
            val failed = onWriter(w) { st -> try { st.setMeta(mapOf("reached" to p.commitReached.toString())); null } catch (e: Exception) { e.message ?: "refused" } }
            if (failed != null) log("reached ${p.commitReached} could not be written ($failed); the next launch writes it")
        }
        // the hint beside the file, written again where an earlier write of it did not land (it is written with no retry; iOS b19/store ca95ad46)
        val reachedNow = try { onWriter(w) { st -> st.reached } } catch (_: Exception) { 0 }
        val hintTo = minOf(reachedNow, StoreStages.LAST_STAGE)
        if (hintTo >= 2 && (NativeStore.readHint(folder) ?: 0) < hintTo && !NativeStore.writeHint(folder, hintTo)) {
            log("the hint beside the file could not be written; the next launch tries again")
        }
        nextMode = 3
        return then(w)
    }

    /** A new file takes the seed's tag when it is known. A tag pending for the file this replaces is not this file's to take. */
    private fun tagNewFile(s: NativeStore) {
        notes.remove(PENDING_TAG_KEY)
        val tag = seed.known() ?: return
        try { s.setSeedTag(tag) } catch (e: Exception) { log("the new file's seed tag could not be written (${e.message}); it is filled when the seed is next read") }
    }

    private fun reachedAtStop(): Int = when (val o = opened) {
        is Opened.Good -> facts.reached
        is Opened.Bad -> o.reached ?: 0
        else -> 0
    }

    /** One report row in the file, before the writer exists (a launch that stops or waits). */
    private fun noteRow(extra: Map<String, Any?>) {
        if (writer != null) return
        val s = store ?: return
        val o = LinkedHashMap(extra)
        o["at"] = now()
        o["build"] = buildName
        try { s.addReport(StoreReport.json(o)) } catch (e: Exception) { log("a report row could not be written: ${e.message}") }
    }

    private fun unreadableWhy(): String = (opened as? Opened.Unreadable)?.why ?: "?"

    /** Runs on the writer's thread and waits for its answer. */
    private fun <T> onWriter(w: StoreWriter, work: (NativeStore) -> T): T {
        val box = java.util.concurrent.CompletableFuture<T>()
        w.onThread { st -> try { box.complete(work(st)) } catch (e: Throwable) { box.completeExceptionally(e) } }
        return box.get(60, TimeUnit.SECONDS)
    }

    /** L4 to L6 with a good, open file. */
    private fun act(p: StoreStages.Plan, oldStore: OldStore, items: List<Pair<String, String>>, old: StoreStages.Old, made: Boolean): Outcome {
        val s = store ?: return Outcome.Load
        // every read of the file this launch needs, made here before the writer is given the connection
        val quietBefore = s.meta("quiet") == "1"
        val lastSession = s.meta("lastSession")
        val sums = s.sums()
        val sizes = s.sizes()
        val salt = s.salt
        synchronized(reportRows) { reportRows.clear(); reportRows.addAll(s.reports()) }
        val refollow = p.mode == 2 && !p.spareStale && p.handover == "none" && newProcess && unlocked() && old.tombstone &&
            old.follow != StoreStages.LIVE && !facts.startedEmpty
        val needRows = p.handover == "reoffer" || p.rewriteTombstone || refollow
        var fileRows: List<Pair<String, String>>? = null
        if (needRows) {
            try { fileRows = s.readAll() } catch (e: Exception) { log("the file's rows could not be read for the old store (${e.message}); it is not written this launch") }
        }
        val keptSchema = fileRows?.firstOrNull { it.first == StoreStages.TOMBSTONE_KEY }?.second

        val w = StoreWriter(s)
        w.callbacks = callbacks
        writer = w
        seed.sink = { tag ->
            // this build changed the seed: the file follows it, and until it has, the tag is pending
            notes.put(PENDING_TAG_KEY, tag ?: "")
            if (seed.truthTag != null) seed.truthTag = tag
            w.onThread { st ->
                try {
                    st.setMeta(mapOf("seedTag" to (tag ?: ""), "seedReadOther" to null))
                    if (notes.string(PENDING_TAG_KEY) == (tag ?: "")) notes.remove(PENDING_TAG_KEY)
                } catch (e: Exception) {
                    callbacks.execute { log("the seed's tag could not be written to the file (${e.message}); it is written again at the next read of the seed") }
                }
            }
        }
        seed.fill = { tag -> w.onThread { st -> fill(st, tag) } }
        // the tag the seed's note vouches for, given to the file as a read would give it; no person approved it, so
        // on an offer launch it goes before the step below, which forgets every read from before the offer
        seed.known()?.let { seed.fill?.invoke(it) }
        // a read of the seed before this offer vouches for nothing the confirmation needs: forgotten after every item
        // about the seed this launch queued, and the offer is made only once that write is known written
        val forgetting = if (p.handover == "offer" || p.handover == "reoffer") {
            java.util.concurrent.CompletableFuture<String?>().also { f ->
                w.onThread { st ->
                    try { st.setMeta(mapOf(READ_SINCE_OFFER_KEY to null)); f.complete(null) } catch (e: Exception) { f.complete(e.message ?: "refused") }
                }
            }
        } else null
        nextMode = p.mode
        offered = old.tombstone && p.mode == 1
        val steps = ArrayList<String>()
        if (p.keptMoney) steps.add("the copy held money while the old store held none; it is kept" + (keptAs?.let { " as $it" } ?: ""))
        if (p.rollback) steps.add("tombstone missing, same seed: a rollback or a replaced old store; written again")
        if (p.forgetCleared) {
            steps.add("the old store came back: it is cleared again")
            w.onThread { st -> try { st.setMeta(mapOf("oldCleared" to null)) } catch (e: Exception) { callbacks.execute { log("could not forget the clearing (${e.message}); the next launch tries again") } } }
        }
        if (p.noteCleared) {
            steps.add("the old store is seen cleared")
            w.onThread { st -> try { st.setMeta(mapOf("oldCleared" to "1")) } catch (e: Exception) { callbacks.execute { log("could not note the clearing (${e.message}); the next launch notes it") } } }
        }

        // L4 (mode 1): compare with the file as it is now, report, correct, as the writer's first item, not waited for
        if (p.compare) {
            val newReached = if (p.newReached > 0) p.newReached else maxOf(1, minOf(facts.reached, 1))
            val started = System.nanoTime()
            val meta = HashMap<String, String>()
            meta["reached"] = newReached.toString()
            meta["quiet"] = "0"
            if (made && p.card == "damagedSpare") meta["fromSpare"] = "1"
            val card = p.card
            val stepsNow = steps.toList()
            val erasedBefore = notes.int(ERASED_KEY) != 0
            val lowSpace = if (made) notes.int(LOW_SPACE_KEY) else 0
            w.onThread { st ->
                val c = StoreReport.compare(items, sums, salt, sizes)
                val fixes = StoreReport.corrections(items, sums)
                var putError = ""
                try { st.put(fixes, meta) } catch (e: Exception) { putError = e.message ?: e.toString() }
                val said = when {
                    putError.isNotEmpty() -> "the copy could not be written"
                    made -> "first copy made"
                    c.equal -> "stores agree"
                    else -> {
                        val n = c.onlyOld + c.onlyFile + c.differ
                        "$n key${if (n == 1) "" else "s"} differed after a " + (if (quietBefore) "quiet stop" else "stop mid-write")
                    }
                }
                val extra = LinkedHashMap<String, Any?>()
                extra["said"] = said; extra["quietBefore"] = quietBefore; extra["made"] = made
                extra["ms"] = (System.nanoTime() - started) / 1_000_000; extra["mode"] = 1
                if (putError.isNotEmpty()) extra["error"] = putError
                if (lastSession != null) try { extra["last"] = Json.parse(lastSession) } catch (_: Exception) {}
                if (stepsNow.isNotEmpty()) extra["steps"] = stepsNow
                if (card != null) extra["card"] = card
                if (lowSpace > 0 && putError.isEmpty()) extra["lowSpaceBefore"] = lowSpace
                val line = StoreReport.line(now(), buildName, c, extra)
                var reportError = ""
                try { st.addReport(line) } catch (e: Exception) { reportError = e.message ?: e.toString() }
                callbacks.execute {
                    log("L4: $said (${c.onlyOld} only in the old store, ${c.onlyFile} only in the file, ${c.differ} differ)")
                    if (putError.isEmpty()) {
                        // the comparison ran and the file follows the old store: ERASE's mark and the count of launches
                        // with too little room have been used
                        if (erasedBefore) notes.remove(ERASED_KEY)
                        if (lowSpace > 0) notes.remove(LOW_SPACE_KEY)
                    }
                    if (reportError.isNotEmpty()) log("the report row could not be written: $reportError")
                    tellPage(line)
                }
            }
        } else if (steps.isNotEmpty()) {
            val line = StoreReport.json(mapOf("at" to now(), "steps" to steps))
            w.onThread { st -> try { st.addReport(line) } catch (e: Exception) { callbacks.execute { log("the report row could not be written: ${e.message}") } } }
        }

        // L5: the hand-over (a stage-2 build or later; a stage-1 build never offers)
        when (p.handover) {
            "offer", "reoffer" -> {
                val notForgotten = forgetting?.get(60, TimeUnit.SECONDS)
                if (notForgotten != null) {
                    log("the seed read before the offer could not be forgotten ($notForgotten); no offer this launch, it is made at the next")
                    return then(w)
                }
                offerMade = true
                val args = LinkedHashMap(OldStore.arguments())
                if (p.handover == "reoffer" && keptSchema != null) args["keptSchema"] = keptSchema
                val a = oldStore.run(OldStore.OFFER, args)
                val v = a.getOrNull()
                when {
                    v == null -> log("the offer did not answer; tried again next launch")
                    v["error"] is String -> log("the offer was not made (${v["error"]}); did ${v["did"]}; tried again next launch")
                    else -> log("offered: ${(v["did"] as? List<*>)?.joinToString(", ")}")
                }
                return then(w)
            }
            "confirm" -> {
                // mode 2 only once reached 2 is on disk, and only on a file that carries the seed's tag
                val failed = onWriter(w) { st ->
                    val tag = st.seedTag ?: ""
                    val verdict = if (tag.isEmpty()) "no tag" else seed.against(tag)
                    if (verdict == "same" || (verdict == "none" && st.meta(READ_SINCE_OFFER_KEY) == tag)) {
                        try { st.setMeta(mapOf("reached" to "2")); null } catch (e: Exception) { e.message ?: "refused" }
                    } else if (verdict == "none") {
                        "the keychain cannot vouch for the file's seed tag and no read of the seed since the offer has; the next read does"
                    } else if (verdict == "no tag") {
                        "the file has no seed tag yet; it takes one at the next read of the seed"
                    } else {
                        "the file's seed tag is $verdict to the keychain; the next read of the seed puts it right"
                    }
                }
                if (failed != null) {
                    log("the hand-over could not be committed ($failed); this launch stays in mode 1 and the next confirms again")
                } else {
                    log("the hand-over is confirmed: the file is the truth from this launch (reached 2)")
                    nextMode = 2
                }
                return then(w)
            }
        }

        // mode 2: the spare
        if (p.mode == 2 || p.rewriteTombstone || p.spareStale) {
            val chain = ArrayList<Pair<String, Map<String, Any?>>>()
            if (p.rewriteTombstone) {
                val args = LinkedHashMap(OldStore.arguments())
                if (keptSchema != null) args["keptSchema"] = keptSchema
                chain.add(OldStore.OFFER to args)
            }
            if (p.spareStale) {
                chain.add(OldStore.SPARE_STALE to OldStore.arguments())
            } else if (refollow && fileRows != null) {
                // a stale spare made live again from the file, before the page loads
                val args = LinkedHashMap(OldStore.arguments())
                args["items"] = fileRows.map { listOf(it.first, it.second) }
                chain.add(OldStore.REFOLLOW to args)
            }
            for ((src, args) in chain) {
                oldStore.run(src, args).exceptionOrNull()?.let { log("a script on the old store did not answer: ${it.message}") }
            }
        }
        stage3(p, w, oldStore)
        return then(w)
    }

    /** What a seed read does to the file (on the writer's thread). */
    private fun fill(st: NativeStore, tag: String) {
        val had = st.seedTag ?: ""
        val pending = notes.string(PENDING_TAG_KEY)
        // before the hand-over is confirmed the read is also kept as the one since the offer
        val since: Map<String, String?> = if (st.reached < 2 && st.meta(READ_SINCE_OFFER_KEY) != tag) mapOf(READ_SINCE_OFFER_KEY to tag) else emptyMap()
        if (had.isEmpty() || (had != tag && (st.reached < 2 || pending == tag))) {
            try {
                st.setMeta(mapOf("seedTag" to tag, "seedReadOther" to null) + since)
                if (pending == tag) notes.remove(PENDING_TAG_KEY)
            } catch (e: Exception) {
                callbacks.execute { log("the seed's tag could not be written to the file: ${e.message}") }
            }
        } else if (had == tag) {
            val change = HashMap(since)
            if (st.meta("seedReadOther") != null) change["seedReadOther"] = null
            if (change.isNotEmpty()) try { st.setMeta(change) } catch (_: Exception) {}
        } else {
            // the file is the truth and the seed read now is not the one it was made under: the session stops, and the next launch
            try { st.setMeta(mapOf("seedReadOther" to tag)) } catch (_: Exception) {}
            try { st.addReport("{\"said\":\"the seed read in a session is not the file's; the session was stopped\"}") } catch (_: Exception) {}
            callbacks.execute {
                log("THE SEED READ NOW IS NOT THE ONE THE FILE WAS MADE UNDER; the session stops, and so does the next launch")
                seedNotTheFiles()
            }
        }
    }

    /** The end of the launch's steps: the mode taken, and from mode 2 on the file's tag published before the page loads. */
    private fun then(w: StoreWriter): Outcome {
        mode = nextMode
        offered = offered || offerMade
        if (mode >= 2) {
            val t = onWriter(w) { st -> st.seedTag ?: "" }
            if (writer === w) seed.truthTag = t.ifEmpty { null }
        }
        return Outcome.Load
    }

    /** L6: stage 3. */
    private fun stage3(p: StoreStages.Plan, w: StoreWriter, oldStore: OldStore) {
        if (p.stage3 == "none") return
        if (p.stage3 == "advance") {
            // reached 3 committed first, and only then the old store cleared; a commit that failed clears nothing
            val failed = onWriter(w) { st -> try { st.setMeta(mapOf("reached" to "3")); null } catch (e: Exception) { e.message ?: "refused" } }
            if (failed != null) {
                log("reached 3 could not be committed ($failed); the old store is not cleared, and this launch runs in mode 2")
                nextMode = 2
                return
            }
        }
        oldStore.run(OldStore.CLEAR, OldStore.arguments()).getOrNull()?.let { log("the old store cleared: $it") }
    }

    // L7

    /**
     * Before each load of the page, with the page's new `gen`: the mode's
     * document-start script, and `.store.js` armed on [door]. null when this
     * session runs without the file (then nothing is served, as before the store).
     */
    fun preparePage(gen: Int, stalled: () -> Boolean = { false }): Page? {
        val w = writer
        if (w == null) { door.disarm(); return null }
        val rows = synchronized(reportRows) { reportRows.takeLast(NativeStore.REPORTS_KEPT) }
        door.arm(w.storeScriptMaker(mode, gen, offered, rows, stalled))
        return Page(gen, mode, StoreScript.modeScript(mode, gen))
    }

    private fun tellPage(line: String) {
        synchronized(reportRows) { reportRows.add(line) }
        onReport?.invoke(line)
    }

    /**
     * Nothing of the file this session. The connection is closed on the open
     * thread (so the next launch's open comes after it), and once a writer has
     * it, on the writer's thread after whatever it is doing. `truth`: what the
     * truth tag becomes in the same step.
     */
    fun closeForSession(truth: String? = null) {
        val s = store
        val w = writer
        writer = null
        store = null
        door.disarm()
        if (w != null) { seed.sink = null; seed.fill = null; seed.truthTag = truth }
        if (s == null) return
        openThread.execute {
            if (w != null) {
                try { w.settle(); w.stop(); w.onThread { s.close() }; w.settle() } catch (_: Exception) {}
                w.shutdown()
            } else {
                s.close()
            }
        }
    }

    /** The seed read in this session is not the file's while the file is the truth: closed for the session, and the stop shown. */
    private fun seedNotTheFiles() {
        if (writer == null) return
        startEmptyStage = minOf(StoreStages.LAST_STAGE, maxOf(2, facts.reached, hint ?: 0))
        stopKind = "seedChanged"
        // every seed read is refused until the next launch: the truth tag goes straight to that, never through null
        closeForSession(StoreSeedLink.REFUSE_EVERY)
        sessionStopped?.invoke(stopWords("seedChanged"))
    }

    /** The stop screen's one button: "CHECK" (one approved read of the seed decides), "START EMPTY", or null. */
    val stopButton: String?
        get() = if (stopKind == "seedUnknown") "CHECK" else if (startEmptyStage != null) "START EMPTY" else null

    /** START EMPTY needs the seed's tag for its new file; without it the host reads the seed once, with approval, first. */
    val startEmptyNeedsRead: Boolean get() = startEmptyStage != null && seed.known() == null

    /**
     * The stop screen's one button, behind the system's own confirmation: the
     * file there is set aside (never deleted), and a new empty one made at the
     * stage the phone had reached, born with the seed's tag. The choice is
     * written beside the file first and removed only when the new file is
     * whole; a launch that finds it finishes the job before anything else.
     * `noSeed`: the host's read found no seed on the phone. `stopAfter` (tests)
     * returns after that many steps, as a kill would. True once the new file is on disk.
     */
    fun startEmpty(noSeed: Boolean = false, stopAfter: Int? = null): Boolean {
        val stage = startEmptyStage ?: return false
        val tag = seed.known()
        if (tag == null && !noSeed) {
            log("START EMPTY waits: the seed's tag is not known without a read of the seed; nothing was changed")
            return false
        }
        val job = UUID.randomUUID().toString()
        notes.remove(PENDING_TAG_KEY)
        closeForSession()
        val fromOld = oldOnchain
        val seedChanged = stopKind == "seedChanged"
        val (ok, said) = onOpen {
            try {
                /* The on-chain address records go into the new file, as into any new file: an address can be paid at any
                 * time, and its key is in its record alone (iOS ca561957). The old store's, as this launch read them, and
                 * (Android) the file's own where it still opens, for the addresses made since the bring-in live only there.
                 * After a changed seed, their counter ranges are left out: another seed reserved them. They are in the
                 * mark too, so a START EMPTY cut short is finished with them. */
                val values = fromOld + fileOnchain(folder, opener)
                val carried = OnchainCarry.carry(if (seedChanged) OnchainCarry.withoutRanges(values) else values)
                val onchain = carried?.let { it.first to OnchainCarry.given(listOf(it.first)) }
                val o = LinkedHashMap<String, Any?>()
                o["stage"] = stage; o["job"] = job
                if (tag != null) o["tag"] = tag
                if (onchain != null) { o[MARK_ONCHAIN] = onchain.first; o[MARK_ONCHAIN_GIVEN] = onchain.second }
                NativeStore.writeForced(StoreReport.json(o).toByteArray(Charsets.UTF_8), File(folder, STARTING_EMPTY_NAME))
                NativeStore.syncFolder(folder)
                if (stopAfter == 0) return@onOpen false to emptyList<String>()
                val said = makeEmpty(folder, opener, stage, tag, job, stopAfter, onchain = onchain)
                (stopAfter == null) to said
            } catch (e: Exception) {
                false to listOf(e.message ?: e.toString())
            }
        }
        log(if (ok) "START EMPTY: a new empty file at stage $stage; " + said.joinToString("; ")
            else "START EMPTY could not be done: " + said.joinToString("; ") + "; the next launch finishes it")
        return ok
    }

    // put away, and ERASE

    /** Foxy put away: the log folded, and how this session went kept for the next launch's report. `done` once written. */
    fun putAway(measures: Map<String, Any?> = emptyMap(), done: () -> Unit = {}) {
        val w = writer ?: run { done(); return }
        w.putAway { ok ->
            // on the writer's thread, whose connection this is
            w.onThread { st ->
                /* The writer's times are its thread's, read on it (iOS b07b65eb, STR-H14): read on the main thread they
                 * raced the commit appending to them. */
                val last = LinkedHashMap(measures)
                last["commitP95"] = p95(w.commitTimes)
                last["checkpointP95"] = p95(w.checkpointTimes)
                val text = StoreReport.json(last)
                try { st.setMeta(mapOf("quiet" to if (ok) "1" else "0", "lastSession" to text)) } catch (_: Exception) {}
                done()
            }
        }
    }

    /**
     * ERASE: the files set aside are whole wallets, and the person asked for the wallet to go. This runs inside seedWipe,
     * before the page removes its rows, so the log is folded whole again once those removals have committed
     * (StoreWriter.foldWholeAfterRemovals, FOXY-HIGH-25). Nothing else is removed here: what iOS's ERASE keeps (the
     * WebView's old store, the card lists, the hosts allowed, the last run's log lines) is kept here too.
     */
    fun erased() {
        notes.put(ERASED_KEY, 1)
        val w = writer
        if (w != null) {
            w.foldWholeAfterRemovals()
            w.onThread { st -> st.checkpoint(true); NativeStore.removeSetAside(folder) }
        } else {
            openThread.execute { NativeStore.removeSetAside(folder) }
        }
    }

    private fun p95(xs: List<Double>): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted()
        return Math.round(s[minOf(s.size - 1, (s.size * 0.95).toInt())] * 10) / 10.0
    }
}
