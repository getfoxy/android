package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import java.io.File
import java.io.IOException

/**
 * The NUT-13 counters, kept natively (Foxy/Keychain/CounterStore.swift): per
 * keyset, the next counter a secret is derived from.
 *
 * A counter handed out twice makes outputs the mint has already signed. So a
 * counter only moves forward, and no range is handed out until the file that
 * records it has been written ([AtomicWrite]: whole, fsynced, renamed).
 *
 * `foxy-counters.json` in `noBackupFilesDir`, `{keysetId: next}`: one entry per
 * derivation path ([CounterRules]); at most 256 keysets; a file that is there
 * and cannot be read stops every reservation. A second file, `foxy-p2pk.json`,
 * `{"next": n}`, holds the next P2PK lock-key index. When the seed changes both
 * go aside under one stamp and the store starts empty.
 */
class CounterStore(
    val directory: File,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    sealed class Failure(val text: String) : Exception(text) {
        class Unreadable : Failure("the counters could not be read")
        class Unwritable : Failure("the counters could not be saved")
        class AlreadyIssued : Failure("range already issued")
        class OutOfRange : Failure("outside the keyset's counters")
        class TooFarAhead : Failure("too far ahead")
        class TooManyKeysets : Failure("too many keysets")
        class AlreadyImported : Failure("counters were already imported")

        override fun equals(other: Any?): Boolean = other != null && other::class == this::class
        override fun hashCode(): Int = this::class.hashCode()
    }

    companion object {
        const val FILE_NAME = "foxy-counters.json"
        const val P2PK_FILE_NAME = "foxy-p2pk.json"
        /** Per slot, how far typed words were read when they were adopted ([raiseReach]; iOS b19/money 78f609a6). */
        const val REACH_FILE_NAME = "foxy-reach.json"
        /** The tag of the seed the counter, lock-key and reach files count for ([SeedTag], docs/SEED-ADOPT-ORDER.md). */
        const val SEED_FILE_NAME = "foxy-counters-seed.json"
        const val IMPORTED_FLAG = "foxy.counters.imported"

        /** The steps of [moveAside], for the tests that cut a seed change off at each (SeedAdoptOrderTest). */
        const val STEP_REACH_DROPPED = "reachDropped"
        const val STEP_COUNTERS_MOVED = "countersMoved"
        const val STEP_INDEX_MOVED = "indexMoved"
        const val LARGEST_NEXT: Long = 1L shl 53

        /** No seed file. */
        private const val NO_TAG = ""
        private val TAG_FORM = Regex("^[0-9a-f]{16}$")

        fun replacedFile(directory: File, stamp: Long) = File(directory, "foxy-counters.replaced.$stamp.json")
        fun replacedP2PKFile(directory: File, stamp: Long) = File(directory, "foxy-p2pk.replaced.$stamp.json")

        /** A counter file, or null if any entry is not a lowercase 00/01 id with a whole number 0..2^53. */
        fun parse(data: ByteArray): Map<String, Long>? {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return null
            } as? Map<*, *> ?: return null
            val out = HashMap<String, Long>()
            for ((k, v) in obj) {
                val id = k as String
                if (NUT13.keysetVersion(id) == null || id != id.lowercase()) return null
                val n = wholeNumber(v, LARGEST_NEXT) ?: return null
                out[id] = n
            }
            return out
        }

        /** `{"next": n}`, or null when `next` is missing or not a whole number an index could be. */
        fun parseP2PK(data: ByteArray): Long? {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return null
            } as? Map<*, *> ?: return null
            return wholeNumber(obj["next"], P2PK.LARGEST_NEXT)
        }

        private fun wholeNumber(v: Any?, most: Long): Long? {
            val d = v as? Double ?: return null
            if (!d.isFinite() || d < 0 || d != Math.floor(d) || d > most.toDouble()) return null
            return d.toLong()
        }
    }

    val file: File get() = File(directory, FILE_NAME)
    val p2pkFile: File get() = File(directory, P2PK_FILE_NAME)
    val reachFile: File get() = File(directory, REACH_FILE_NAME)

    private val lock = Any()
    private var counters: Map<String, Long>? = null
    private val served = HashMap<String, Long>()
    private var p2pkStored: Long? = null
    private var p2pkServedEnd: Long = 0
    /** `foxy-reach.json` as last read or written; null until first read. */
    private var reachStored: Map<String, Long>? = null

    /** How a file is deleted ([dropReach], [discard]); the tests make it fail. True when it is gone. */
    @Volatile internal var removeFile: (File) -> Boolean = { it.delete() }
    /** How a file is set aside ([moveAside]); the tests make it fail. */
    @Volatile internal var renameFile: (File, File) -> Boolean = { from, to -> from.renameTo(to) }
    /** Told each step of [moveAside] as it is done; the tests stop the "process" there. */
    @Volatile internal var step: (String) -> Unit = {}

    // MARK: How far a restore read (iOS CounterStore.swift, review W2, 2026-11-19)

    /**
     * Per slot ([CounterRules.slot]), the end of what a restore from typed words was served when they were adopted.
     * The saved seed may be restored that far and [RestoreWindow.BEYOND] past it: reading only, the counter does not
     * move with it. A mint that signs nothing it can prove keeps the counter 900 past the last proved signature (the
     * page's rule), and money it signed past that was found only after a refused receive; now RESTORE finds it. Those
     * secrets were already handed out by the restore, so nothing new is exposed. A file of its own, emptied when the
     * seed changes. Not money: an unreadable file widens nothing.
     */
    fun reach(keysetId: String): Long {
        val slot = CounterRules.slot(keysetId) ?: return 0
        return synchronized(lock) { loadReach()[slot] ?: 0 }
    }

    fun reachAll(): Map<String, Long> = synchronized(lock) { loadReach() }

    /** Raised to `ends` (by keyset id), never lowered; at most [CounterRules.MOST_KEYSETS] slots. A write that fails is logged. */
    fun raiseReach(ends: Map<String, Long>) = synchronized(lock) {
        val r = HashMap(loadReach())
        val before = HashMap(r)
        for ((id, end) in ends.toSortedMap()) {
            val slot = CounterRules.slot(id) ?: continue
            val version = NUT13.keysetVersion(id) ?: continue
            if (end <= 0) continue
            if (r[slot] == null && r.size >= CounterRules.MOST_KEYSETS) continue
            r[slot] = maxOf(r[slot] ?: 0, CounterRules.capped(end, version))
        }
        if (r == before) return@synchronized
        try {
            AtomicWrite.write(reachFile, Json.write(r).toByteArray(Charsets.UTF_8))
            reachStored = r
        } catch (e: IOException) {
            Log.line("[foxy] counters: how far the restore read was not saved (${e.message})")
        }
    }

    /** Lock held. */
    private fun loadReach(): Map<String, Long> {
        reachStored?.let { return it }
        val out = HashMap<String, Long>()
        val obj = try {
            if (reachFile.exists()) Json.parse(String(reachFile.readBytes(), Charsets.UTF_8)) as? Map<*, *> else null
        } catch (e: IOException) {
            null
        } catch (e: Json.Malformed) {
            null
        }
        if (obj != null) {
            for ((slot, value) in obj) {
                val n = wholeNumber(value, LARGEST_NEXT) ?: continue
                out[slot as String] = n
            }
        }
        reachStored = out
        return out
    }

    /**
     * Lock held. The reach is the seed's that is going. A file that cannot be deleted is written empty instead: left as
     * it was, the next launch read the old seed's reach for the new seed (review X2). False when it could be neither:
     * the set-aside then fails, as one whose counters could not go does (review 2026-11-20 Y3).
     */
    private fun dropReach(): Boolean {
        reachStored = emptyMap()
        if (!reachFile.exists()) return true
        if (removeFile(reachFile) && !reachFile.exists()) return true
        Log.line("[foxy] counters: how far the old seed was read could not be deleted; emptied instead")
        return try {
            AtomicWrite.write(reachFile, "{}".toByteArray(Charsets.UTF_8))
            true
        } catch (e: IOException) {
            Log.line("[foxy] counters: how far the old seed was read could not be emptied either (${e.message})")
            reachStored = null
            false
        }
    }

    // MARK: Whose counters these are (docs/SEED-ADOPT-ORDER.md)

    val seedFile: File get() = File(directory, SEED_FILE_NAME)

    /** `foxy-counters-seed.json` as last read or written: [NO_TAG] for no file; null until first read. */
    private var seedTagStored: String? = null
    /** The seed last found to be the files' ([belongTo]), held weakly, and its tag: a tag is not derived again for it. */
    private var seenSeed: java.lang.ref.WeakReference<NUT13.Seed>? = null
    private var seenTag: String? = null

    /** The tag of the seed the files count for, or null when no file names one. Throws [Failure.Unreadable]. */
    fun seedTag(): String? = synchronized(lock) { loadSeedTag().takeIf { it != NO_TAG } }

    /**
     * The files now count for the seed tagged `tag`: written whole, before anything is counted for that seed. Throws
     * [Failure.Unwritable]. Called after a seed change has set the old files aside, never before (a cut-off between the
     * two must leave the old seed's tag beside the old seed's files).
     */
    fun markSeed(tag: String) = synchronized(lock) { writeSeedTag(tag) }

    /**
     * Before the seed `seed` is used with these files: where they count for another seed (a seed change cut off
     * between its write and the set-aside, or an older build's change), they are set aside first, or deleted where
     * they cannot be ([discard]), and named for this seed; where no file names a seed (an older build's files), they
     * are this seed's and are named so. Throws [Failure.Unreadable] for a seed file that cannot be read and
     * [Failure.Unwritable] when the files of another seed can be neither set aside nor deleted, or the name cannot be
     * written: nothing is derived then.
     */
    fun belongTo(seed: NUT13.Seed) {
        val known = synchronized(lock) { if (seenSeed?.get() === seed) seenTag else null }
        val tag = known ?: SeedTag.of(seed) ?: throw Failure.Unreadable()
        belongTo(tag)
        synchronized(lock) {
            seenSeed = java.lang.ref.WeakReference(seed)
            seenTag = tag
        }
    }

    fun belongTo(tag: String) = synchronized(lock) {
        val stored = loadSeedTag()
        if (stored == tag) return@synchronized
        if (stored != NO_TAG) {
            Log.line("[foxy] counters: counted for another seed; set aside before this seed uses them")
            try {
                moveAside()
            } catch (e: Exception) {
                if (!discard()) {
                    Log.line("[foxy] counters: another seed's could be neither set aside nor deleted; none is handed out")
                    throw Failure.Unwritable()
                }
            }
        }
        writeSeedTag(tag)
    }

    /** Lock held. */
    private fun loadSeedTag(): String {
        seedTagStored?.let { return it }
        if (!seedFile.exists()) {
            seedTagStored = NO_TAG
            return NO_TAG
        }
        val tag = try {
            (Json.parse(String(seedFile.readBytes(), Charsets.UTF_8)) as? Map<*, *>)?.get("seed") as? String
        } catch (e: IOException) {
            null
        } catch (e: Json.Malformed) {
            null
        }
        if (tag == null || !TAG_FORM.matches(tag)) {
            Log.line("[foxy] counters: whose they are could not be read; no counter is handed out")
            throw Failure.Unreadable()
        }
        seedTagStored = tag
        return tag
    }

    /** Lock held. */
    private fun writeSeedTag(tag: String) {
        require(TAG_FORM.matches(tag))
        try {
            AtomicWrite.write(seedFile, Json.write(mapOf("seed" to tag)).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            seedTagStored = null
            Log.line("[foxy] counters: whose they are was not saved; no counter is handed out")
            throw Failure.Unwritable()
        }
        seedTagStored = tag
    }

    fun snapshot(): Map<String, Long> = synchronized(lock) { load() }

    /** Whether any file of the seed's is here with anything in it: counters, a lock-key index, a reach. */
    fun holdsAnything(): Boolean = synchronized(lock) {
        p2pkFile.exists() || loadReach().isNotEmpty() || try { load().isNotEmpty() } catch (e: Failure) { true }
    }

    fun next(keysetId: String): Long = synchronized(lock) {
        val c = load()
        c[CounterRules.storedKey(keysetId, c.keys)] ?: 0
    }

    fun importMax(incoming: Map<String, Long>): Map<String, Long> = synchronized(lock) {
        val c = HashMap(load())
        val before = HashMap(c)
        for ((id, value) in incoming.toSortedMap()) {
            val version = NUT13.keysetVersion(id) ?: continue
            val k = key(id, c)
            c[k] = maxOf(c[k] ?: 0, CounterRules.capped(value, version))
        }
        if (c != before) save(c)
        c
    }

    /** importMax, once per install. A failure leaves the import still to do. */
    fun importOnce(incoming: Map<String, Long>, flags: Flags): Map<String, Long> {
        if (flags.isSet(IMPORTED_FLAG)) throw Failure.AlreadyImported()
        val merged = importMax(incoming)
        try {
            flags.set(IMPORTED_FLAG)
        } catch (e: IOException) {
            throw Failure.Unwritable()
        }
        return merged
    }

    /** Reserves `next ..< next + count` and returns its start, written first. A count of 0 only reads. */
    fun reserve(keysetId: String, version: Int, count: Int): Long = synchronized(lock) {
        val c = HashMap(load())
        val start = c[CounterRules.storedKey(keysetId, c.keys)] ?: 0
        if (count <= 0) return@synchronized start
        if (!NUT13.countersFit(version, start, count)) throw Failure.OutOfRange()
        val stored = key(keysetId, c)
        c[stored] = start + count
        save(c)
        start
    }

    /** Reserves `start ..< start + count`, burning every counter below `start`. */
    fun reserveAt(keysetId: String, version: Int, start: Long, count: Int) = synchronized(lock) {
        val c = HashMap(load())
        val k = key(keysetId, c)
        val current = c[k] ?: 0
        if (start < current) throw Failure.AlreadyIssued()
        if (CounterRules.reserveAt(current, start) != CounterRules.Move.ALLOWED) throw Failure.TooFarAhead()
        if (count <= 0 || !NUT13.countersFit(version, start, count)) throw Failure.OutOfRange()
        c[k] = start + count
        save(c)
    }

    /** Moves `next` up to `value`, never down; at most 100 past it or to what a restore served. */
    fun advance(keysetId: String, value: Long): Long = synchronized(lock) {
        val c = HashMap(load())
        val version = NUT13.keysetVersion(keysetId) ?: throw Failure.OutOfRange()
        val slot = CounterRules.slot(keysetId) ?: throw Failure.OutOfRange()
        val found = CounterRules.storedKey(keysetId, c.keys)
        val current = c[found] ?: 0
        if (value <= current) return@synchronized current
        if (CounterRules.advance(current, value, served[slot] ?: 0, version) != CounterRules.Move.ALLOWED) {
            throw Failure.TooFarAhead()
        }
        val k = key(keysetId, c)
        c[k] = value
        save(c)
        value
    }

    /** Each entry raised to at least the end given, never lowered, cut to the ceiling. */
    fun raise(ends: Map<String, Long>): Map<String, Long> = synchronized(lock) {
        val c = HashMap(load())
        val before = HashMap(c)
        for ((id, end) in ends.toSortedMap()) {
            val version = NUT13.keysetVersion(id) ?: continue
            if (end <= 0) continue
            val k = key(id, c)
            c[k] = maxOf(c[k] ?: 0, CounterRules.capped(end, version))
        }
        if (c != before) save(c)
        c
    }

    fun noteServed(keysetId: String, end: Long) {
        val slot = CounterRules.slot(keysetId) ?: return
        synchronized(lock) { served[slot] = maxOf(served[slot] ?: 0, end) }
    }

    fun highestServed(keysetId: String): Long {
        val slot = CounterRules.slot(keysetId) ?: return 0
        return synchronized(lock) { served[slot] ?: 0 }
    }

    // MARK: The lock-key index

    fun p2pkNext(): Long = synchronized(lock) { loadP2PK() }

    fun p2pkReserve(count: Int): Long = synchronized(lock) {
        val start = loadP2PK()
        if (count <= 0) return@synchronized start
        if (!P2PK.indicesFit(start, count)) throw Failure.OutOfRange()
        saveP2PK(start + count)
        start
    }

    fun noteP2PKServed(end: Long) = synchronized(lock) { p2pkServedEnd = maxOf(p2pkServedEnd, end) }

    fun highestP2PKServed(): Long = synchronized(lock) { p2pkServedEnd }

    // MARK: Set aside

    /**
     * The seed changed: both files go aside under one stamp, the reach goes, and the store starts empty. A reach that
     * can be neither deleted nor emptied fails it before anything is moved ([Failure.Unwritable]), so the caller's
     * fallback ([discard]) or refusal follows.
     */
    fun moveAside(): File? = synchronized(lock) {
        if (!dropReach()) throw Failure.Unwritable()
        step(STEP_REACH_DROPPED)
        val hasCounters = file.exists()
        val hasIndex = p2pkFile.exists()
        p2pkServedEnd = 0
        if (!hasCounters && !hasIndex) {
            counters = emptyMap()
            p2pkStored = 0
            return@synchronized null
        }
        var stamp = now()
        while ((hasCounters && replacedFile(directory, stamp).exists()) ||
            (hasIndex && replacedP2PKFile(directory, stamp).exists())
        ) {
            stamp += 1
        }
        var moved: File? = null
        if (hasCounters) {
            val target = replacedFile(directory, stamp)
            if (!renameFile(file, target)) {
                Log.line("[foxy] counters: could not be set aside")
                throw Failure.Unwritable()
            }
            moved = target
            Log.line("[foxy] counters: set aside as ${target.name}")
            step(STEP_COUNTERS_MOVED)
        }
        counters = emptyMap()
        if (hasIndex) {
            val target = replacedP2PKFile(directory, stamp)
            if (renameFile(p2pkFile, target)) {
                p2pkStored = 0
                Log.line("[foxy] lock keys: the index set aside as ${target.name}")
                step(STEP_INDEX_MOVED)
            } else {
                // left where it is: the same index under a new seed derives a different key
                Log.line("[foxy] lock keys: the index file could not be set aside; it is kept and counts on, which reuses no key")
                p2pkStored = null
            }
        } else {
            p2pkStored = 0
        }
        moved
    }

    /**
     * The files deleted, when they could not be set aside, and the store empty: true when neither is left and the
     * reach went too (CounterStore.discard). For a seed already replaced, whose old counters must not count on under the new one.
     * Kept, they put the new seed's next ecash at the old seed's high counters, past where any restore from the new
     * words looks; gone, a restore scans from zero and finds it.
     */
    fun discard(): Boolean = synchronized(lock) {
        for (f in listOf(file, p2pkFile)) {
            if (f.exists() && !removeFile(f)) Log.line("[foxy] ${f.name}: could not be deleted either")
        }
        p2pkServedEnd = 0
        val reachGone = dropReach()
        val gone = !file.exists() && !p2pkFile.exists()
        counters = if (gone) emptyMap() else null
        p2pkStored = if (gone) 0 else null
        gone && reachGone
    }

    // MARK: The file (lock held)

    private fun key(keysetId: String, c: Map<String, Long>): String {
        val k = CounterRules.storedKey(keysetId, c.keys)
        if (c[k] == null && c.size >= CounterRules.MOST_KEYSETS) throw Failure.TooManyKeysets()
        return k
    }

    private fun load(): Map<String, Long> {
        counters?.let { return it }
        if (!file.exists()) {
            counters = emptyMap()
            return emptyMap()
        }
        val parsed = try {
            parse(file.readBytes())
        } catch (e: IOException) {
            null
        }
        if (parsed == null) {
            Log.line("[foxy] counters: the file could not be read; no counter is handed out")
            throw Failure.Unreadable()
        }
        val merged = CounterRules.merged(parsed)
        if (merged.size != parsed.size) {
            Log.line("[foxy] counters: ${parsed.size - merged.size} entries of the same derivation path merged")
        }
        counters = merged
        return merged
    }

    /** Memory changes only once the file has. */
    private fun save(c: Map<String, Long>) {
        try {
            AtomicWrite.write(file, Json.write(c).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.line("[foxy] counters: not saved; no counter is handed out")
            throw Failure.Unwritable()
        }
        counters = HashMap(c)
    }

    private fun loadP2PK(): Long {
        p2pkStored?.let { return it }
        if (!p2pkFile.exists()) {
            p2pkStored = 0
            return 0
        }
        val parsed = try {
            parseP2PK(p2pkFile.readBytes())
        } catch (e: IOException) {
            null
        }
        if (parsed == null) {
            Log.line("[foxy] lock keys: the index file could not be read; no lock key is handed out")
            throw Failure.Unreadable()
        }
        p2pkStored = parsed
        return parsed
    }

    private fun saveP2PK(next: Long) {
        try {
            AtomicWrite.write(p2pkFile, Json.write(mapOf("next" to next)).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.line("[foxy] lock keys: the index was not saved; no lock key is handed out")
            throw Failure.Unwritable()
        }
        p2pkStored = next
    }
}
