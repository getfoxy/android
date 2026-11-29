package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.webstore.StoreSeedTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

/**
 * The red team's sequence sweeps over Android's code, as iOS's FoxyTests/SeedOrderSweepTests.swift has them (b21/seed-claim
 * 1da57312, after review 2026-11-20 android-2 M2): the traced four-event sequence, a record of no files, and a sample of
 * 3,000 four-event sequences every run; every pair with -Pfoxy.sweep=pairs and the triples from a write cut between its
 * record and its rename with -Pfoxy.sweep=triples. Each event is cut off at an observed operation (every file operation
 * of the counter store through its `fileOp` hook, before each change and after each temporary file and each rename,
 * every step, the keychain's write and delete) or not at all, then two fresh processes reserve a counter and a lock
 * index for the saved seed.
 *
 * Oracle, per seed (A, B, C): `end`, the end of what was handed out (answered) for it by any build; `bound`, the most
 * its own files could hold (end plus every reservation tried for it, cut off or not). A reserve answering more than the
 * bound is CROSS (a seed counting on from another seed's numbers: money a restore from the words does not find); a
 * refusal with a seed saved, in a fresh process, is BRICK. Neither may happen, but for the older build's own hole
 * ([olderBuildsOwnHole]). A reserve below `end` is REUSE: the
 * documented limits (docs/SEED-ADOPT-ORDER.md "Limits": an older build counting for a new seed on the old seed's files
 * after a cut seed change; the new seed restarts at 0, refused-as-signed outputs are skipped, lock keys may repeat:
 * privacy, no loss) allow it only after an older build's event, and this checks it is never seen otherwise.
 *
 * Events named "old…" play Build 26/27 at the file level: untagged set-aside names stamped with the clock (set back an
 * hour, or in the record's own second, in the …Back and …Tie events), no record, temp-and-rename writes, the keychain
 * written before the set-aside; Build 27's ERASE as its code runs, its create and its migrate with no seed saved.
 *
 * The folder is copied between states. A copy keeps a file's time to the microsecond only, so the fingerprint's clock
 * here is cut to the microsecond (CounterStore.mtime): the comparison is the same, and a copy reads as the file it is.
 * With -Pfoxy.sweep=ns it is not cut, so every copy reads as a file changed since its record (a record behind its files
 * everywhere, the harder case).
 *
 * Two ways the seed's tag is known ([SeedEnvironment.currentTag]). Awake: always, straight from the words (the tests'
 * oracle). Asleep: as the app has it whether its native store wakes or sleeps (FoxyServices.seedTag, review 2026-11-20
 * android-2 M1): a [StoreSeedTag] made fresh in each process, over a note that the seed's writes and deletes by this
 * build follow (cut off between the seed's write and the note's at every write), dated by a stamp every seed write
 * moves, the older builds' included; told of every seed read, made, replaced or deleted. That is the production path:
 * a tag not known there (a note behind) is not known here either.
 */
class SeedOrderSweepTest {
    private val root = TestSupport.tempDir("seed-order-sweep")
    private val folder = File(root, "counters")
    private val flagsDir = File(root, "flags")
    private val ks = TestSupport.ALIASES[0]
    private val sweep = (System.getProperty("foxy.sweep") ?: "").split(',', '+', ' ').filter { it.isNotEmpty() }.toSet()
    /** The tag as the app knows it (asleep) rather than straight from the words (awake). */
    private var asleep = false

    /** The note beside the seed (StoreSeedNotes on a phone) and the seed files' stamp, which every seed write moves. */
    private var note: StoreSeedTag.Note? = null
    private var seedStamp = 0L

    private inner class NoteKeychain : StoreSeedTag.Keychain {
        override fun stamp(): StoreSeedTag.Stamp = if (keychain == null) StoreSeedTag.Stamp.NoSeed else StoreSeedTag.Stamp.At("s$seedStamp")
        override fun read(): StoreSeedTag.Note? = note
        override fun write(note: StoreSeedTag.Note): Boolean {
            this@SeedOrderSweepTest.note = note
            return true
        }
    }
    private val words = mapOf("A" to TestSupport.SAVED, "B" to TestSupport.TYPED_OTHER, "C" to TestSupport.MADE)

    private var keychain: String? = null
    private val tags = HashMap<String, String>()
    private var ops = 0
    private var killAt: Int? = null
    private var killedLabel: String? = null

    private class Killed(val label: String) : Error(label)

    /** Where a run lists its observed operations, when asked. */
    private var opLabels: MutableList<String>? = null

    private fun observe(label: String) {
        ops++
        opLabels?.add(label)
        if (killAt != null && ops == killAt && killedLabel == null) {
            killedLabel = label
            throw Killed(label)
        }
    }

    @Before
    fun setUp() {
        AtomicWrite.flush = false
        if ("ns" !in sweep) CounterStore.mtime = { f ->
            CounterStore.liveMTime(f)?.let { CounterStore.Companion.MTime(it.seconds, it.nanos / 1000 * 1000) }
        }
    }

    @After
    fun tearDown() {
        AtomicWrite.flush = true
        CounterStore.mtime = { CounterStore.liveMTime(it) }
        root.deleteRecursively()
    }

    private inner class Proc(private val observed: Boolean) {
        val counters = CounterStore(folder).also { c ->
            if (observed) {
                c.fileOp = { observe("op:$it") }
                c.step = { observe("cs:$it") }
            }
        }
        val candidates = SeedCandidates()
        /** This process's knowledge of the seed's tag (FoxyServices.seedTag); new with each process. */
        val tag = StoreSeedTag(NoteKeychain())

        /** The vault's hooks: the note follows a seed written or deleted by this build, after the seed's own write. */
        private fun seedWritten(w: String) {
            seedStamp++
            if (observed) observe("keychainWritten")
            if (asleep) tag.writtenWords(w)
        }

        val env = SeedEnvironment(
            savedSeed = {
                val w = keychain
                if (w == null) SeedVault.SecretsSeed.Absent else SeedVault.SecretsSeed.Found(NUT13.seed(w))
            },
            seedPresent = { keychain != null },
            write = { w ->
                if (keychain != null && keychain != w) SeedVault.DIFFERENT_SEED
                else {
                    keychain = w
                    seedWritten(w)
                    null
                }
            },
            writeReplacing = { w, keep, confirm ->
                val current = keychain
                if (current != null && current != w && !confirm()) "The saved seed was not replaced."
                else {
                    keychain = w
                    seedWritten(w)
                    candidates.forgetAll(keep)
                    null
                }
            },
            delete = {
                keychain = null
                seedStamp++
                if (observed) observe("keychainDeleted")
                if (asleep) tag.deleted()
                true
            },
            counters = counters, candidates = candidates, wordlist = { TestSupport.wordlist }, generate = { words.getValue("C") },
            migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(flagsDir),
            step = { if (observed) observe("sa:$it") },
            seedSeen = if (asleep) { s -> tag.seenSeed(s) } else null,
            seedChanged = if (asleep) { s -> tag.changedSeed(s) } else null,
            // awake: straight from the words; asleep: StoreSeedTag.current, as FoxyServices wires it
            currentTag = if (asleep) { { tag.current() } } else { { keychain?.let { w -> tags.getOrPut(w) { SeedTag.of(NUT13.seed(w))!! } } } },
        )
    }

    private fun startOf(r: SeedReply): Long? =
        if (r.error != null) null else ((Json.parse(r.text!!) as Map<*, *>)["start"] as Double).toLong()

    private fun reserve(p: Proc, count: Int) = SeedActions.counterReserve(SeedActions.CounterRequest(ks, 0, 0, count), p.env)
    private fun lock(p: Proc) = SeedActions.p2pkReserve(1, p.env)

    // MARK: The ledger

    private data class L(val cEnd: Long = 0, val cBound: Long = 0, val lEnd: Long = 0, val lBound: Long = 0)

    private var ledger = HashMap<String, L>()
    private val violations = ArrayList<String>()
    private var ctx = ""

    private val saved: String? get() = keychain?.let { k -> words.entries.first { it.value == k }.key }
    private fun other() = if (saved == "A") "B" else "A"
    private fun l(s: String) = ledger.getOrPut(s) { L() }

    private fun checkCounter(s: String, v: Long) {
        val x = l(s)
        if (v < x.cEnd) violations.add("REUSE counter $s: $v < ${x.cEnd}  [$ctx]")
        if (v > maxOf(x.cBound, x.cEnd)) violations.add("CROSS counter $s: $v > bound ${x.cBound}  [$ctx]")
    }

    private fun checkLock(s: String, v: Long) {
        val x = l(s)
        if (v < x.lEnd) violations.add("REUSE lock $s: $v < ${x.lEnd}  [$ctx]")
        if (v > maxOf(x.lBound, x.lEnd)) violations.add("CROSS lock $s: $v > bound ${x.lBound}  [$ctx]")
    }

    // MARK: The events

    private fun evReserve(p: Proc) {
        val s = saved ?: return
        ledger[s] = l(s).let { it.copy(cBound = maxOf(it.cBound, it.cEnd) + 5) }
        val v = startOf(reserve(p, 5)) ?: return
        checkCounter(s, v)
        ledger[s] = l(s).let { it.copy(cEnd = maxOf(it.cEnd, v + 5)) }
    }

    private fun evLock(p: Proc) {
        val s = saved ?: return
        ledger[s] = l(s).let { it.copy(lBound = maxOf(it.lBound, it.lEnd) + 1) }
        val v = startOf(lock(p)) ?: return
        checkLock(s, v)
        ledger[s] = l(s).let { it.copy(lEnd = maxOf(it.lEnd, v + 1)) }
    }

    private fun evAdvance(p: Proc) {
        val s = saved ?: return
        val to = l(s).cEnd + 50
        ledger[s] = l(s).let { it.copy(cBound = maxOf(it.cBound, to)) }
        if (SeedActions.counterAdvance(SeedActions.AdvanceRequest(ks, to), p.env).error == null) ledger[s] = l(s).let { it.copy(cEnd = maxOf(it.cEnd, to)) }
    }

    private fun evImport(p: Proc) {
        val s = saved ?: return
        val to = l(s).cEnd + 70
        ledger[s] = l(s).let { it.copy(cBound = maxOf(it.cBound, to)) }
        if (SeedActions.countersImport(mapOf(ks to to), p.env).error == null) ledger[s] = l(s).let { it.copy(cEnd = maxOf(it.cEnd, to)) }
    }

    private fun evAdopt(p: Proc) {
        val c = p.candidates.add(words.getValue(other()))
        SeedActions.adopt(c, p.env) { true }
    }

    private fun evWipe(p: Proc) { SeedActions.wipe(p.env) }
    private fun evCreate(p: Proc) { SeedActions.create(p.env) }

    // Build 26/27, at the file level
    private var stampSalt = 0L
    /** 0: the clock as it is (after the record); -1: set back an hour since the record; 2: the record file's own second. */
    private var stampMode = 0

    private fun recordSecond(): Long? = CounterStore.liveMTime(File(folder, CounterStore.SEED_FILE_NAME))?.seconds

    /** Build 26/27's moveAside: counters, then index, under one stamp, and the reach deleted. `onlyIfCounters`: its create's. */
    private fun oldMoveAside(onlyIfCounters: Boolean = false) {
        var stamp = System.currentTimeMillis() / 1000 + (++stampSalt) * 7
        if (stampMode != 0) recordSecond()?.let { r -> stamp = if (stampMode == -1) r - 3600 - stampSalt else r }
        while (File(folder, "foxy-counters.replaced.$stamp.json").exists() || File(folder, "foxy-p2pk.replaced.$stamp.json").exists()) stamp++
        val c = File(folder, CounterStore.FILE_NAME)
        val i = File(folder, CounterStore.P2PK_FILE_NAME)
        // Build 27's create sets aside only a counter file with counters in it
        if (onlyIfCounters && oldRead(CounterStore.FILE_NAME).isEmpty()) return
        if (c.exists()) { c.renameTo(File(folder, "foxy-counters.replaced.$stamp.json")); observe("old:countersMoved") }
        if (i.exists()) { i.renameTo(File(folder, "foxy-p2pk.replaced.$stamp.json")); observe("old:indexMoved") }
        val r = File(folder, CounterStore.REACH_FILE_NAME)
        if (r.exists()) { r.delete(); observe("old:reachRemoved") }
    }

    private fun oldWrite(obj: Map<String, Any?>, name: String) {
        folder.mkdirs()
        val tmp = File(folder, ".$name.old.tmp")
        tmp.writeText(Json.write(obj))
        observe("old:tmp:$name")
        tmp.renameTo(File(folder, name))
        observe("old:renamed:$name")
    }

    private fun oldRead(name: String): Map<String, Any?> = try {
        @Suppress("UNCHECKED_CAST")
        (Json.parse(File(folder, name).readText()) as? Map<String, Any?>) ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    /** An older build's keychain write: the seed files' stamp moves, and no note follows. */
    private fun oldKeychain(w: String?) {
        keychain = w
        seedStamp++
        observe(if (w == null) "old:keychainDeleted" else "old:keychainWritten")
    }

    private fun evOldAdopt(@Suppress("UNUSED_PARAMETER") p: Proc) {
        oldKeychain(words.getValue(other()))
        oldMoveAside()
    }

    private fun evOldReserve(@Suppress("UNUSED_PARAMETER") p: Proc) {
        val s = saved ?: return
        val c = HashMap(oldRead(CounterStore.FILE_NAME))
        val v = (c[ks] as? Double)?.toLong() ?: 0
        ledger[s] = l(s).let { it.copy(cBound = maxOf(it.cBound, it.cEnd, v) + 5) }
        c[ks] = v + 5
        oldWrite(c, CounterStore.FILE_NAME)
        ledger[s] = l(s).let { it.copy(cEnd = maxOf(it.cEnd, v + 5)) }
    }

    private fun evOldLock(@Suppress("UNUSED_PARAMETER") p: Proc) {
        val s = saved ?: return
        val v = (oldRead(CounterStore.P2PK_FILE_NAME)["next"] as? Double)?.toLong() ?: 0
        ledger[s] = l(s).let { it.copy(lBound = maxOf(it.lBound, it.lEnd, v) + 1) }
        oldWrite(mapOf("next" to v + 1), CounterStore.P2PK_FILE_NAME)
        ledger[s] = l(s).let { it.copy(lEnd = maxOf(it.lEnd, v + 1)) }
    }

    /** ERASE and a new wallet: delete, set aside, write C. */
    private fun evOldWipe(@Suppress("UNUSED_PARAMETER") p: Proc) {
        oldKeychain(null)
        oldMoveAside()
        oldKeychain(words.getValue("C"))
    }

    /** Build 26/27's ERASE as its code runs: delete, set aside both, then create, which sets aside again only a counter file with counters in it, then writes C. */
    private fun evOldWipe27(@Suppress("UNUSED_PARAMETER") p: Proc) {
        oldKeychain(null)
        oldMoveAside()
        oldMoveAside(onlyIfCounters = true)
        oldKeychain(words.getValue("C"))
    }

    /** Its create where no seed is saved (after an ERASE cut off after its delete), and its migrate there. */
    private fun evOldCreate(@Suppress("UNUSED_PARAMETER") p: Proc) {
        if (keychain != null) return
        oldMoveAside(onlyIfCounters = true)
        oldKeychain(words.getValue("C"))
    }

    private fun evOldMigrate(@Suppress("UNUSED_PARAMETER") p: Proc) {
        if (keychain != null) return
        oldKeychain(words.getValue("B"))
    }

    private fun clocked(mode: Int, body: (Proc) -> Unit): (Proc) -> Unit = { p ->
        stampMode = mode
        try { body(p) } finally { stampMode = 0 }
    }

    /** iOS SeedOrderSweepTests' eighteen events, in its order (the four-event sample draws from them by index). */
    private val events: List<Pair<String, (Proc) -> Unit>> = listOf(
        "res" to ::evReserve, "lock" to ::evLock, "adv" to ::evAdvance, "imp" to ::evImport, "adopt" to ::evAdopt,
        "wipe" to ::evWipe, "create" to ::evCreate, "oldAdopt" to ::evOldAdopt, "oldRes" to ::evOldReserve,
        "oldLock" to ::evOldLock, "oldWipe" to ::evOldWipe,
        "oldAdoptBack" to clocked(-1, ::evOldAdopt), "oldAdoptTie" to clocked(2, ::evOldAdopt),
        "oldWipeBack" to clocked(-1, ::evOldWipe), "oldWipeTie" to clocked(2, ::evOldWipe), "oldWipe27" to ::evOldWipe27,
        "oldCreate" to ::evOldCreate, "oldMigrate" to ::evOldMigrate,
    )

    private fun event(name: String) = events.first { it.first == name }

    // MARK: States

    private class State(
        val dir: File, val keychain: String?, val ledger: Map<String, L>, val salt: Long,
        val note: StoreSeedTag.Note?, val seedStamp: Long,
    )

    private var snaps = 0

    private fun copyTree(from: File, to: File) {
        to.mkdirs()
        if (!from.exists()) return
        Files.walk(from.toPath()).use { s ->
            s.forEach { p ->
                val t = to.toPath().resolve(from.toPath().relativize(p))
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(t)
                else {
                    Files.copy(p, t, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING)
                    // the time to the microsecond, as the fingerprint's clock here reads it
                    val ns = (Files.getAttribute(p, "unix:lastModifiedTime", LinkOption.NOFOLLOW_LINKS) as FileTime).to(TimeUnit.MICROSECONDS)
                    Files.setLastModifiedTime(t, FileTime.from(ns, TimeUnit.MICROSECONDS))
                }
            }
        }
    }

    private fun snap(): State {
        val d = File(root, "snap${++snaps}")
        copyTree(folder, File(d, "counters"))
        copyTree(flagsDir, File(d, "flags"))
        return State(d, keychain, HashMap(ledger), stampSalt, note, seedStamp)
    }

    private fun load(s: State) {
        folder.deleteRecursively()
        flagsDir.deleteRecursively()
        copyTree(File(s.dir, "counters"), folder)
        copyTree(File(s.dir, "flags"), flagsDir)
        keychain = s.keychain
        ledger = HashMap(s.ledger)
        stampSalt = s.salt
        note = s.note
        seedStamp = s.seedStamp
    }

    private fun drop(s: State) { s.dir.deleteRecursively() }

    /** Runs `ev` from `s`, cut off at the k-th observed operation (null: not cut). The state after, and the operations it observed. */
    private fun run(s: State, ev: Pair<String, (Proc) -> Unit>, kill: Int?, labels: MutableList<String>? = null): Pair<State, Int> {
        load(s)
        ops = 0
        killAt = kill
        killedLabel = null
        opLabels = labels
        try {
            ev.second(Proc(observed = true))
        } catch (k: Killed) {
            // a cut event answered nothing: the ledger took only its bounds
            ctx += "!" + k.label
        } finally {
            opLabels = null
        }
        val n = ops
        killAt = null
        return snap() to n
    }

    private fun finalChecks() {
        for (round in 1..2) {
            val p = Proc(observed = false)
            val s = saved ?: return
            val r = reserve(p, 1)
            val lk = lock(p)
            val v = startOf(r)
            if (v != null) {
                checkCounter(s, v)
                ledger[s] = l(s).let { it.copy(cEnd = maxOf(it.cEnd, v + 1)) }.let { it.copy(cBound = maxOf(it.cBound, it.cEnd)) }
            } else violations.add("BRICK counter (round $round): ${r.error}  [$ctx]")
            val w = startOf(lk)
            if (w != null) {
                checkLock(s, w)
                ledger[s] = l(s).let { it.copy(lEnd = maxOf(it.lEnd, w + 1)) }.let { it.copy(lBound = maxOf(it.lBound, it.lEnd)) }
            } else violations.add("BRICK lock (round $round): ${lk.error}  [$ctx]")
        }
    }

    private fun start(): State {
        folder.deleteRecursively()
        flagsDir.deleteRecursively()
        folder.mkdirs()
        flagsDir.mkdirs()
        keychain = words.getValue("A")
        // A saved by this build: the note follows its write (and the first reserve's read would write it anyway)
        note = null
        seedStamp = 1
        val p = Proc(observed = false)
        if (asleep) p.tag.writtenWords(keychain!!)
        startOf(reserve(p, 1))
        p.counters.raise(mapOf(ks to 5_000L))
        repeat(10) { startOf(lock(p)) }
        p.counters.raiseReach(mapOf(ks to 20_000L))
        ledger = hashMapOf("A" to L(5_000, 5_000, 10, 10))
        stampSalt = 0
        return snap()
    }

    private fun cuts(n: Int, most: Int = Int.MAX_VALUE): List<Int?> = listOf<Int?>(null) + (1..maxOf(1, minOf(n, most))).toList()

    /** The events of a path ("adopt@7!cs:x > oldAdopt > …"), by name. */
    private fun pathEvents(v: String): List<String> =
        v.substringAfter("[").substringBeforeLast("]").split(" > ").map { it.substringBefore("@").substringBefore("!").substringBefore("(") }

    /**
     * The older build's own hole (docs/SEED-ADOPT-ORDER.md "Limits", iOS b21/seed-claim: 1 or 2 in 5,000 there too): a
     * counter CROSS whose path holds two older builds' events or more, one of them cut just after its keychain write,
     * and no event of this build from the first of them on (iOS 2e8f8a00 `judge`: the files are the older build's
     * doing). An older build cannot be made to follow the record; its seed change cut there counts the next seed on in
     * place, as that build itself would. A path with this build's event between two older ones (android-2 M2's traced
     * sequence) is no hole of the older build's, and stays a failure.
     */
    private fun olderBuildsOwnHole(v: String): Boolean {
        if (!v.startsWith("CROSS counter")) return false
        val raw = v.substringAfter("[").substringBeforeLast("]").split(" > ")
        val names = pathEvents(v)
        val first = names.indexOfFirst { it.startsWith("old") }
        if (first < 0) return false
        val older = first until names.size
        return older.all { names[it].startsWith("old") } && older.count() >= 2 && older.any { raw[it].contains("!old:keychainWritten") }
    }

    /**
     * The verdict: no BRICK; no counter CROSS but the older build's own hole ([olderBuildsOwnHole]); REUSE and a lock-key
     * CROSS (an index too high for its seed: indices wasted, the safe side) only after an older build's event.
     */
    private fun verdict(states: Int, what: String) {
        val kinds = violations.groupBy { it.substringBefore(":") + " | " + it.substringAfter("[").substringBefore("]").replace(Regex("[@!][^ >]*"), "") }
        val crossCounter = violations.filter { it.startsWith("CROSS counter") }
        val hole = crossCounter.filter(::olderBuildsOwnHole)
        val crossLock = violations.filter { it.startsWith("CROSS lock") }
        val brick = violations.filter { it.startsWith("BRICK") }
        val reuse = violations.filter { it.startsWith("REUSE") }
        val unexplained = (reuse + crossLock).filter { v -> pathEvents(v).none { it.startsWith("old") } }
        println("SWEEP $what: $states end states, ${violations.size} violations; CROSS counter ${crossCounter.size} (the older build's own hole ${hole.size}), " +
            "CROSS lock ${crossLock.size}, BRICK ${brick.size}, REUSE ${reuse.size}, with no older build's event before ${unexplained.size}")
        for ((k, v) in kinds.toSortedMap()) println("  ${v.size}x $k\n      e.g. ${v.first()}")
        assertEquals("$what: a seed counted on from another seed's numbers:\n" + (crossCounter - hole.toSet()).take(20).joinToString("\n"), 0, crossCounter.size - hole.size)
        assertEquals("$what: a seed saved and no counter handed out:\n" + brick.take(20).joinToString("\n"), 0, brick.size)
        assertEquals("$what: REUSE or a lock-key CROSS no older build's event explains:\n" + unexplained.take(20).joinToString("\n"), 0, unexplained.size)
        assertTrue(states > 0)
    }

    private fun label(what: String) = (if (asleep) "$what asleep" else what) + (if ("ns" in sweep) " ns" else "")

    // MARK: The sequences (iOS FoxyTests/SeedOrderSweepTests.swift, b21/seed-claim 1da57312)

    /**
     * android-2 M2, the traced sequence: this build's A→B cut after the reach dropped (B saved, A's files and record); an
     * older build adopts A (A's files aside, untagged); this build's next use of A names them for A and brings A's numbers
     * back, cut at every operation; an older build adopts B, whole or cut after its keychain write. Before the record was
     * written ahead of each write, B then took A's brought-back 5,000 and lock key 10 as its own.
     */
    @Test
    fun theTracedFourEventSequenceCountsNoSeedOnFromAnothersNumbers() = traced()

    @Test
    fun theTracedFourEventSequenceAsTheAppKnowsTheTag() {
        asleep = true
        traced()
    }

    private fun traced() {
        val s0 = start()
        fun cut(s: State, name: String, at: String): Int {
            val labels = ArrayList<String>()
            val (t, _) = run(s, event(name), null, labels)
            drop(t)
            val i = labels.indexOf(at)
            assertTrue("$name has no $at: $labels", i >= 0)
            return i + 1
        }
        val k1 = cut(s0, "adopt", "cs:" + CounterStore.STEP_REACH_DROPPED)
        ctx = "adopt@$k1"
        val (s1, _) = run(s0, event("adopt"), k1)
        ctx += " > oldAdopt"
        val (s2, _) = run(s1, event("oldAdopt"), null)
        val labels = ArrayList<String>()
        val (t3, n3) = run(s2, event("res"), null, labels)
        drop(t3)
        assertTrue("the record is written ahead: $labels", labels.contains("op:tmpWritten " + CounterStore.SEED_FILE_NAME))
        val base = ctx
        var states = 0
        for (k3 in cuts(n3)) {
            ctx = base + " > res" + (k3?.let { "@$it" } ?: "")
            val base3 = ctx
            val (s3, _) = run(s2, event("res"), k3)
            for (k4 in listOf<Int?>(null, 1)) {
                ctx = base3 + " > oldAdopt" + (k4?.let { "@$it" } ?: "")
                val (s4, _) = run(s3, event("oldAdopt"), k4)
                load(s4)
                finalChecks()
                drop(s4)
                states++
            }
            drop(s3)
        }
        drop(s1)
        drop(s2)
        verdict(states, label("traced"))
    }

    /**
     * The same hole through a record that names no files (`{}`, a seed just made): this build's write cut after its
     * rename, then an older build's adoption of other words cut after its keychain write. Before the record was written
     * ahead, the `{}` rule took the made seed's file for the adopted words (they counted on from 5). Now the record names
     * the file before it lands: another seed's, set aside.
     */
    @Test
    fun aWriteUnderARecordOfNoFilesIsNeverTakenForTheNextSeed() = noFiles()

    @Test
    fun aWriteUnderARecordOfNoFilesAsTheAppKnowsTheTag() {
        asleep = true
        noFiles()
    }

    private fun noFiles() {
        val otherWords = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        folder.deleteRecursively()
        flagsDir.deleteRecursively()
        folder.mkdirs()
        flagsDir.mkdirs()
        keychain = null
        note = null
        seedStamp = 0
        ledger = HashMap()
        val made = SeedActions.create(Proc(observed = false).env)
        assertEquals(null, made.error)
        val s0 = snap()
        val labels = ArrayList<String>()
        val (t, _) = run(s0, event("res"), null, labels)
        drop(t)
        val landed = labels.indexOf("op:renamed " + CounterStore.FILE_NAME)
        assertTrue("$labels", landed >= 0)
        val (s1, _) = run(s0, event("res"), landed + 1)
        load(s1)
        // the older build's write; its set-aside never came
        keychain = otherWords
        seedStamp++
        assertEquals("the adopted words count from 0, not from the made seed's 5", 0L, startOf(reserve(Proc(observed = false), 1)))
        assertEquals(0L, startOf(lock(Proc(observed = false))))
        drop(s0)
        drop(s1)
    }

    /** SplitMix64: the four-event sample's fixed sequence, the red team's (iOS SplitMix). */
    private class SplitMix(private var state: ULong) {
        fun next(): ULong {
            state += 0x9e3779b97f4a7c15uL
            var z = state
            z = (z xor (z shr 30)) * 0xbf58476d1ce4e5b9uL
            z = (z xor (z shr 27)) * 0x94d049bb133111ebuL
            return z xor (z shr 31)
        }
    }

    /**
     * Four events, each cut off nowhere (one time in three) or at a random observed operation, sampled with the red
     * team's fixed seed: 3,000 sequences (-Dfoxy.sweepFour, or FOXY_SEED_SWEEP_FOUR, to change it).
     */
    @Test
    fun aFourEventSampleCountsNoSeedOnFromAnothersNumbers() = four()

    @Test
    fun aFourEventSampleAsTheAppKnowsTheTag() {
        asleep = true
        four()
    }

    private fun four() {
        val samples = (System.getenv("FOXY_SEED_SWEEP_FOUR") ?: "").toIntOrNull() ?: 3_000
        val s0 = start()
        // the random seed in hex, FOXY_SEED_SWEEP_SEED, to sample other sequences (iOS 2e8f8a00)
        val rng = SplitMix(System.getenv("FOXY_SEED_SWEEP_SEED")?.toULongOrNull(16) ?: 0x5eed_2026_1120uL)
        for (i in 0 until samples) {
            var s = s0
            val path = ArrayList<String>()
            val keep = ArrayList<State>()
            ctx = ""
            repeat(4) {
                val e = events[(rng.next() % events.size.toULong()).toInt()]
                val (t, n) = run(s, e, null)
                drop(t)
                val k: Int? = if (rng.next() % 3uL == 0uL || n == 0) null else (rng.next() % n.toULong()).toInt() + 1
                ctx = path.joinToString(" > ") + (if (path.isEmpty()) "" else " > ") + e.first + (k?.let { "@$it" } ?: "")
                val (s2, _) = run(s, e, k)
                path.add(e.first + (k?.let { "@$it" } ?: ""))
                keep.add(s2)
                s = s2
            }
            load(s)
            finalChecks()
            keep.forEach(::drop)
        }
        drop(s0)
        verdict(samples, label("four-event sample"))
    }

    /** Every pair of events, each cut off at every operation or not at all. Long: -Pfoxy.sweep=pairs. */
    @Test
    fun everyPairOfEventsCutAnywhereLeavesNoSeedCountingOnFromAnotherAndNoneStopped() {
        assumeTrue("pairs" in sweep)
        pairs()
    }

    /** The same, the tag known as the app knows it, its native store asleep or awake (M1). Long: -Pfoxy.sweep=pairs. */
    @Test
    fun everyPairOfEventsCutAnywhereAsTheAppKnowsTheTagLeavesNoSeedCountingOnFromAnotherAndNoneStopped() {
        assumeTrue("pairs" in sweep)
        asleep = true
        pairs()
    }

    private fun pairs() {
        val s0 = start()
        var states = 0
        for (e1 in events) {
            val (t1, n1) = run(s0, e1, null)
            drop(t1)
            for (k1 in cuts(n1)) {
                ctx = e1.first + (k1?.let { "@$it" } ?: "")
                val base = ctx
                val (s1, _) = run(s0, e1, k1)
                for (e2 in events) {
                    ctx = base + " > " + e2.first
                    val (t2, n2) = run(s1, e2, null)
                    drop(t2)
                    for (k2 in cuts(n2)) {
                        ctx = base + " > " + e2.first + (k2?.let { "@$it" } ?: "")
                        val (s2, _) = run(s1, e2, k2)
                        load(s2)
                        finalChecks()
                        drop(s2)
                        states++
                    }
                }
                drop(s1)
            }
        }
        verdict(states, label("pairs"))
    }

    /**
     * A counter or index write cut off in the window where its record and its file disagree (after the record written
     * ahead of it, before the file's rename), then every event cut off anywhere, then every event cut off at any of its
     * first 12 operations. Long: -Pfoxy.sweep=triples.
     */
    @Test
    fun everyTripleAfterAStaleRecordLeavesNoSeedCountingOnFromAnotherAndNoneStopped() {
        assumeTrue("triples" in sweep)
        triples()
    }

    /** The same, the tag known as the app knows it (M1). Long: -Pfoxy.sweep=triples. */
    @Test
    fun everyTripleAfterAStaleRecordAsTheAppKnowsTheTagLeavesNoSeedCountingOnFromAnotherAndNoneStopped() {
        assumeTrue("triples" in sweep)
        asleep = true
        triples()
    }

    private fun triples() {
        val s0 = start()
        var states = 0
        for (e1 in events.filter { it.first in setOf("res", "lock", "adv", "imp") }) {
            val labels = ArrayList<String>()
            val (t, _) = run(s0, e1, null, labels)
            drop(t)
            val files = setOf("op:renamed " + CounterStore.FILE_NAME, "op:renamed " + CounterStore.P2PK_FILE_NAME)
            val first = labels.indexOfFirst { it in files }
            val record = if (first < 0) -1 else labels.subList(0, first).lastIndexOf("op:renamed " + CounterStore.SEED_FILE_NAME)
            assertTrue("${e1.first}: no record written ahead of its write: $labels", record >= 0)
            ctx = "${e1.first}@${record + 1}(stale record)"
            val base1 = ctx
            val (s1, _) = run(s0, e1, record + 1)
            for (e2 in events) {
                val (t2, n2) = run(s1, e2, null)
                drop(t2)
                for (k2 in cuts(n2)) {
                    ctx = base1 + " > " + e2.first + (k2?.let { "@$it" } ?: "")
                    val base2 = ctx
                    val (s2, _) = run(s1, e2, k2)
                    for (e3 in events) {
                        ctx = base2 + " > " + e3.first
                        val (t3, n3) = run(s2, e3, null)
                        drop(t3)
                        for (k3 in cuts(n3, 12)) {
                            ctx = base2 + " > " + e3.first + (k3?.let { "@$it" } ?: "")
                            val (s3, _) = run(s2, e3, k3)
                            load(s3)
                            finalChecks()
                            drop(s3)
                            states++
                        }
                    }
                    drop(s2)
                }
            }
            drop(s1)
        }
        verdict(states, label("triples after a stale record"))
    }
}
