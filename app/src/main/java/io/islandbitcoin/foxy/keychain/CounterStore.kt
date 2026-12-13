package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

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
 * go aside under one stamp, `foxy-counters.replaced.<stamp>.<tag>.json` (the tag
 * of the seed they counted for, or `unknown`), and the store starts empty; a seed
 * that comes back takes back the highest of its own ([bringBackLocked]).
 *
 * Beside `next` the index file keeps `"quote"` (iOS Build 33): the next index a mint quote's NUT-20 key is derived from
 * ([P2PK.Use.QUOTE], its own path), counted apart from the lock keys, with no pace and room to 2^31 − 1, so invoices never
 * spend the lock keys' 20,000 or their 2,000 a day. Absent, it is the lock keys' `next` ([parseP2PKQuote]).
 *
 * A third, `foxy-counters-seed.json`, `{"files": {…}, "seed": "<tag>"}`: which
 * seed the counter, lock-key and reach files count for ([SeedTag]), and the
 * counter and lock-key files as this build last left them ([fingerprint]),
 * written again ahead of every write of either, naming it as it will land
 * ([precedeRecordLocked]). Every counter action first calls [belongTo], which
 * sets another seed's files aside before anything is derived
 * (docs/SEED-ADOPT-ORDER.md, iOS's at 2dd2b216 with b21/seed-claim 1da57312,
 * ported exactly). It is never deleted.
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
        /** A lock-key reservation past what a restore walks (P2PK.LAST_SCANNED): a key there is one the words never find again. */
        class PastLockKeys : Failure("past the lock keys a restore walks")
        /** More lock keys asked for than this day or this minute gives ([p2pkReserve]); a later ask may have them. */
        class TooManyLockKeys : Failure("too many lock keys asked for; try again later")
        /** A quote-key reservation past the last normal BIP-32 index: the page makes a random key instead (iOS `pastQuoteKeys`). */
        class PastQuoteKeys : Failure("past the last quote key")

        override fun equals(other: Any?): Boolean = other != null && other::class == this::class
        override fun hashCode(): Int = this::class.hashCode()
    }

    /** `foxy-counters-seed.json` as read (iOS `SeedRecord`). */
    sealed class SeedRecord {
        /** No file: no build of this scheme has named the files (an older build's, or none). */
        object Absent : SeedRecord()

        /** A file there that is not a record this build can take: another seed's files, which seed not known. */
        object Malformed : SeedRecord()

        /**
         * The tag of the seed the files count for, and the counter and lock-key files as this build last left them, by
         * name ([fingerprint]); null in a file of the first form, `{"seed": "<tag>"}` alone, which vouches for nothing.
         */
        data class Record(val tag: String, val files: Map<String, String>?) : SeedRecord()
    }

    companion object {
        const val FILE_NAME = "foxy-counters.json"
        const val P2PK_FILE_NAME = "foxy-p2pk.json"

        /** The highest index p2pkConfirm moves `next` past: room is left for one reservation below P2PK.LAST_SCANNED (iOS `p2pkConfirmLast`). */
        const val P2PK_CONFIRM_LAST: Long = P2PK.LAST_SCANNED - P2PK.MOST_RESERVED

        /**
         * The pace lock keys are reserved at (review of b32/android, R4): at most [RESERVE_BURST] at once, one more every
         * [RESERVE_REFILL_S] seconds after that, and at most [MOST_RESERVED_PER_DAY] in one UTC day. The day's count is kept
         * in the index file itself ("day", "dayReserved"), fingerprinted in the seed record with the index, so launching Foxy
         * again starts nothing over: a script needs ten days, not ten launches, to reach [P2PK.LAST_SCANNED]. The page keeps 8
         * in its pool, so a person never meets these (a till's long shift: one key a request, 2,000 a day). A restore walks with
         * p2pkPubkeys and p2pkConfirm, which these never hold back and which leave the day's count as it was.
         */
        const val RESERVE_BURST = 256
        const val RESERVE_REFILL_S = 10L
        const val MOST_RESERVED_PER_DAY = 2_000
        /**
         * How long after a restore the person started ([restoreStarted]) p2pkConfirm may move `next` far: long enough for
         * the page's walks after the words are adopted, and the cards and requests it looks at then (iOS restoreLasts).
         */
        const val RESTORE_LASTS_S = 60L * 60
        private const val DAY_S = 86_400L
        /** Per slot, how far typed words were read when they were adopted ([raiseReach]; iOS b19/money 78f609a6). */
        const val REACH_FILE_NAME = "foxy-reach.json"
        /** Whose the counter, lock-key and reach files are (docs/SEED-ADOPT-ORDER.md). */
        const val SEED_FILE_NAME = "foxy-counters-seed.json"
        const val IMPORTED_FLAG = "foxy.counters.imported"

        /** The steps of [moveAside], for the tests that cut a seed change off at each (SeedAdoptOrderTest). */
        const val STEP_REACH_DROPPED = "reachDropped"
        const val STEP_COUNTERS_MOVED = "countersMoved"
        const val STEP_INDEX_MOVED = "indexMoved"
        /** seedAdopt's reach moved out of the way before the write ([parkReach]). */
        const val STEP_REACH_PARKED = "reachParked"
        /** A seed's own set-aside numbers brought back, before the record names it ([claimLocked]). */
        const val STEP_BROUGHT_BACK = "broughtBack"

        const val LARGEST_NEXT: Long = 1L shl 53

        /** The tag in the names of files set aside whose seed is not known. */
        const val UNKNOWN_TAG = "unknown"

        /** How far past this clock an older build's set-aside stamp may be and still count as a seed change since the record: a day. */
        const val FUTURE_SLACK: Long = 86_400

        /**
         * How near the top a set-aside number may be and still be brought back (review 2026-11-20 round 2, L2): 2^20
         * below one past the last counter of its keyset's version or the last lock-key index.
         */
        const val BRING_BACK_MARGIN: Long = 1L shl 20

        private const val COUNTERS_PREFIX = "foxy-counters.replaced."
        private const val P2PK_PREFIX = "foxy-p2pk.replaced."

        fun replacedFile(directory: File, stamp: Long, tag: String) = File(directory, "$COUNTERS_PREFIX$stamp.$tag.json")
        fun replacedP2PKFile(directory: File, stamp: Long, tag: String) = File(directory, "$P2PK_PREFIX$stamp.$tag.json")

        fun isTag(tag: String): Boolean = tag.length == 16 && tag.all { it in '0'..'9' || it in 'a'..'f' }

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

        /**
         * The file's `"quote"` (the quote keys' `next`), or null when it has none, or one that is not a whole number an index
         * could be ([quoteUnreadable] tells the two apart: only none lets the lock keys' `next` stand for it).
         */
        fun parseP2PKQuote(data: ByteArray): Long? {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return null
            } as? Map<*, *> ?: return null
            return wholeNumber(obj["quote"], P2PK.LARGEST_NEXT)
        }

        /**
         * Whether the file has a `"quote"` that will not read as an index (outside audit #3, M3). The lock keys' `next` must
         * not be reserved from: it is often below the quote keys' own, and every quote key between them would be handed out
         * a second time. A reservation is refused instead ([Failure.Unreadable]), and the page makes a random key; a peek
         * and a walk's window still read the lock keys' next as a hint, so FIND LOST MONEY keeps working. iOS's
         * parseP2PKQuote reads such a field as none (the same gap).
         */
        fun quoteUnreadable(data: ByteArray): Boolean {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return false
            } as? Map<*, *> ?: return false
            return obj.containsKey("quote") && wholeNumber(obj["quote"], P2PK.LARGEST_NEXT) == null
        }

        /** What a `"quote"` that would not read is written back as, so a later write of the lock keys never makes it none. */
        const val QUOTE_UNREADABLE = "unreadable"

        /**
         * The day's reservations an index file holds: the UTC day (days since 1970) and how many were reserved in it. (0, 0) for a
         * file written before they were kept; null for fields there that are not whole numbers (counted as a full day).
         */
        fun parseP2PKDay(data: ByteArray): Pair<Long, Int>? {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return null
            } as? Map<*, *> ?: return null
            if (!obj.containsKey("day") && !obj.containsKey("dayReserved")) return 0L to 0
            val day = wholeNumber(obj["day"], P2PK.LARGEST_NEXT) ?: return null
            val used = wholeNumber(obj["dayReserved"], MOST_RESERVED_PER_DAY.toLong() * 2) ?: return null
            return day to used.toInt()
        }

        /**
         * `{"seed": "<16 lowercase hex>", "files": {"foxy-counters.json": "<fingerprint>", "foxy-p2pk.json": "…"}}`,
         * `files` naming only the files that are there, or `{"seed": "<tag>"}` alone; anything else is [SeedRecord.Malformed].
         */
        fun parseSeedRecord(data: ByteArray): SeedRecord {
            val obj = try {
                Json.parse(String(data, Charsets.UTF_8))
            } catch (e: Json.Malformed) {
                return SeedRecord.Malformed
            } catch (e: RuntimeException) {
                return SeedRecord.Malformed
            } as? Map<*, *> ?: return SeedRecord.Malformed
            val tag = obj["seed"] as? String ?: return SeedRecord.Malformed
            if (!isTag(tag)) return SeedRecord.Malformed
            if (!obj.containsKey("files")) return SeedRecord.Record(tag, null)
            val raw = obj["files"] as? Map<*, *> ?: return SeedRecord.Malformed
            val files = HashMap<String, String>()
            for ((k, v) in raw) {
                val name = k as? String ?: return SeedRecord.Malformed
                val value = v as? String ?: return SeedRecord.Malformed
                if ((name != FILE_NAME && name != P2PK_FILE_NAME) || value.isEmpty()) return SeedRecord.Malformed
                files[name] = value
            }
            return SeedRecord.Record(tag, files)
        }

        /**
         * `foxy-counters.replaced.<digits>.json` or `foxy-p2pk.replaced.<digits>.json`: the name Build 26 and Build 27
         * set a seed's files aside under (no tag). Returns the stamp, null otherwise.
         */
        fun untaggedStamp(name: String, prefix: String): Long? {
            val suffix = ".json"
            if (!name.startsWith(prefix) || !name.endsWith(suffix) || name.length <= prefix.length + suffix.length) return null
            val digits = name.substring(prefix.length, name.length - suffix.length)
            if (!digits.all { it in '0'..'9' }) return null
            return digits.toLongOrNull()
        }

        /** `<prefix><digits>.<tag>.json`. */
        fun isSetAside(name: String, prefix: String, tag: String): Boolean {
            val suffix = ".$tag.json"
            if (!name.startsWith(prefix) || !name.endsWith(suffix) || name.length <= prefix.length + suffix.length) return false
            return name.substring(prefix.length, name.length - suffix.length).all { it in '0'..'9' }
        }

        /** A file's modification time as seconds and nanoseconds. */
        data class MTime(val seconds: Long, val nanos: Long)

        /**
         * `lstat`'s modification time, to the nanosecond: on a phone `Os.lstat`'s `st_mtim` (API 27+), never
         * `File.lastModified` or `Files.getLastModifiedTime`, which some file systems cut to milliseconds. Off a phone
         * (the JVM unit tests) the `unix` attribute view, which carries the nanoseconds the host's stat has. Null for a
         * file not there; throws [Failure.Unreadable] for one that cannot be looked at. The tests may stand in another.
         */
        @Volatile internal var mtime: (File) -> MTime? = ::liveMTime

        private val onAndroid: Boolean = System.getProperty("java.vendor")?.contains("Android") == true

        fun liveMTime(f: File): MTime? {
            if (onAndroid) {
                return try {
                    val st = android.system.Os.lstat(f.path)
                    MTime(st.st_mtim.tv_sec, st.st_mtim.tv_nsec)
                } catch (e: android.system.ErrnoException) {
                    if (e.errno == android.system.OsConstants.ENOENT) null else throw Failure.Unreadable()
                }
            }
            return try {
                val t = Files.getAttribute(f.toPath(), "unix:lastModifiedTime", LinkOption.NOFOLLOW_LINKS) as FileTime
                val ns = t.to(TimeUnit.NANOSECONDS)
                MTime(Math.floorDiv(ns, 1_000_000_000L), Math.floorMod(ns, 1_000_000_000L))
            } catch (e: NoSuchFileException) {
                null
            } catch (e: IOException) {
                throw Failure.Unreadable()
            }
        }

        /**
         * A file as this build left it: `<SHA-256 of its bytes, 64 hex> <size> <mtime seconds>.<9-digit nanoseconds>`,
         * null when it is not there. Compared whole, never parsed. Any write (a temporary file renamed over it) gives it
         * a new modification time, so even the same bytes written again read as changed; a rename keeps it. Not the
         * inode: a copy of the folder keeps the time and not the inode. Throws [Failure.Unreadable] for a file there that
         * cannot be read now.
         */
        fun fingerprint(f: File): String? {
            val t = mtime(f) ?: return null
            val data = try {
                f.readBytes()
            } catch (e: IOException) {
                throw Failure.Unreadable()
            }
            val hash = Bytes.hex(MessageDigest.getInstance("SHA-256").digest(data))
            return "$hash ${data.size} ${t.seconds}.${"%09d".format(java.util.Locale.ROOT, t.nanos)}"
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
    val seedFile: File get() = File(directory, SEED_FILE_NAME)

    private val lock = Any()
    private var counters: Map<String, Long>? = null
    private val served = HashMap<String, Long>()
    private var p2pkStored: Long? = null
    /** Its `"quote"` as last read or written (null: not in the file, so the lock keys' `next`). Read with [p2pkStored], and cleared wherever that is. */
    private var p2pkQuoteStored: Long? = null
    /**
     * The file's `"quote"` is there and will not read ([quoteUnreadable]): quote keys are not reserved and no walk's find is
     * written past ([p2pkQuoteConfirm]); a peek and a walk's window read the lock keys' next as a hint. Written back as
     * unreadable, and set only as the file says it.
     */
    private var p2pkQuoteBad = false
    private var p2pkServedEnd: Long = 0
    /** The same for the quote keys' walks (p2pkPubkeys with use quote): their own, so a quote walk opens no lock key. */
    private var p2pkQuoteServedEnd: Long = 0
    /** `foxy-reach.json` as last read or written; null until first read. */
    private var reachStored: Map<String, Long>? = null
    /** `foxy-counters-seed.json` as last read or written; null until read (and after a read that failed). */
    private var seedRecordStored: SeedRecord? = null
    /** The seed last found to be the files' ([belongTo]), held weakly, and its tag: a tag is not derived again for it. */
    private var seenSeed: java.lang.ref.WeakReference<NUT13.Seed>? = null
    private var seenTag: String? = null
    /**
     * The tag whose set-aside numbers this process has brought back (and older builds' set-asides re-tagged) since the
     * last set-aside: nothing but this process changes the folder while it runs, so they are not looked for again.
     */
    private var settledTag: String? = null

    /** How a file is deleted; the tests make it fail. True when it is gone. */
    @Volatile internal var removeFile: (File) -> Boolean = { it.delete() }
    /** How a file is set aside or put back (a rename); the tests make it fail. */
    @Volatile internal var renameFile: (File, File) -> Boolean = { from, to -> from.renameTo(to) }
    /** How the reach is written empty when it cannot be deleted ([dropReach]); the tests make it fail. */
    @Volatile internal var emptyReach: () -> Unit = { writeFile(reachFile, "{}".toByteArray(Charsets.UTF_8)) }
    /** Told each step of a seed change as it is done; the tests stop the "process" there. */
    @Volatile internal var step: (String) -> Unit = {}
    /**
     * Told before every change this store makes to the folder ("write <name>", "rename <from> <to>", "delete <name>"),
     * and within a write after its temporary file is written ("tmpWritten <name>") and after its rename ("renamed
     * <name>"): the sequence sweep (SeedOrderSweepTest) stops the "process" at each one in turn, as iOS's
     * SeedOrderSweepTests does at its file operations.
     */
    @Volatile internal var fileOp: (String) -> Unit = {}

    /**
     * A temporary file written, flushed and renamed over `f`. `beforeRename`, given the temporary file's fingerprint,
     * runs between the flush and the rename (the counter and index files' record is written there,
     * [precedeRecordLocked]); a rename keeps the bytes and the time, so the file renamed has that fingerprint. A
     * fingerprint that cannot be made refuses the write ([Failure.Unwritable]); so does anything `beforeRename` throws,
     * and nothing is renamed.
     */
    private fun writeFile(f: File, bytes: ByteArray, beforeRename: ((String) -> Unit)? = null) {
        fileOp("write ${f.name}")
        AtomicWrite.write(f, bytes) { tmp ->
            fileOp("tmpWritten ${f.name}")
            if (beforeRename != null) beforeRename(fingerprint(tmp) ?: throw Failure.Unwritable())
        }
        fileOp("renamed ${f.name}")
    }

    private fun rename(from: File, to: File): Boolean {
        fileOp("rename ${from.name} ${to.name}")
        return renameFile(from, to)
    }

    private fun remove(f: File): Boolean {
        fileOp("delete ${f.name}")
        return removeFile(f)
    }

    // MARK: How far a restore read (iOS CounterStore.swift, review W2, 2026-11-19)

    /**
     * Per slot ([CounterRules.slot]), the end of what a restore from typed words was served when they were adopted.
     * The saved seed may be restored that far and [RestoreWindow.BEYOND] past it: reading only, the counter does not
     * move with it. Those secrets were already handed out by the restore, so nothing new is exposed. A file of its
     * own, emptied when the seed changes. Not money: an unreadable file widens nothing.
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
            writeFile(reachFile, Json.write(r).toByteArray(Charsets.UTF_8))
            reachStored = r
        } catch (e: IOException) {
            Log.line("[foxy] counters: how far the restore read was not saved (${e.message})")
        }
    }

    /** Lock held. */
    private fun loadReach(): Map<String, Long> {
        reachStored?.let { return it }
        val r = readReach(reachFile)
        reachStored = r
        return r
    }

    private fun readReach(f: File): Map<String, Long> {
        val out = HashMap<String, Long>()
        val obj = try {
            if (f.exists()) Json.parse(String(f.readBytes(), Charsets.UTF_8)) as? Map<*, *> else null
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
        return out
    }

    /**
     * Lock held. The reach is the seed's that is going. A file that cannot be deleted is written empty instead: left as
     * it was, the next launch read the old seed's reach for the new seed (review X2). False when it could be neither:
     * the set-aside then fails, as one whose counters could not go does (review 2026-11-20 Y3). A reach parked under
     * `parkedOf` (seedAdopt's, [parkReach]) is the same seed's and goes too; one that will not go is not read until
     * that seed comes back.
     */
    private fun dropReach(parkedOf: String?): Boolean {
        if (parkedOf != null) {
            val parked = parkedReachFile(parkedOf)
            if (parked.exists()) remove(parked)
        }
        reachStored = emptyMap()
        if (!reachFile.exists()) return true
        if (remove(reachFile) && !reachFile.exists()) return true
        Log.line("[foxy] counters: how far the old seed was read could not be deleted; emptied instead")
        return try {
            emptyReach()
            true
        } catch (e: IOException) {
            Log.line("[foxy] counters: how far the old seed was read could not be emptied either (${e.message})")
            reachStored = null
            false
        }
    }

    // MARK: Whose counters these are (docs/SEED-ADOPT-ORDER.md)

    /**
     * The tag of the seed the files count for: null when no file names one, [UNKNOWN_TAG] for a file that is not a
     * record. Throws [Failure.Unreadable] when the file is there and cannot be read now.
     */
    fun seedTag(): String? = synchronized(lock) {
        when (val r = loadSeedRecord()) {
            SeedRecord.Absent -> null
            SeedRecord.Malformed -> UNKNOWN_TAG
            is SeedRecord.Record -> r.tag
        }
    }

    /** The record as read now (tests). */
    fun seedRecord(): SeedRecord = synchronized(lock) { loadSeedRecord() }

    /**
     * The files now count for the seed tagged `tag` ([claimLocked]: what was set aside under the same tag brought back,
     * then the record written). Throws [Failure.Unwritable], or [Failure.Unreadable] for a file that cannot be read
     * now. Called after a seed change has set the old files aside, never before.
     */
    fun markSeed(tag: String) = synchronized(lock) { claimLocked(tag) }

    /** Before `seed` is used with these files: [belongTo] with its tag. Throws [Failure.Unreadable] for a seed whose tag cannot be made. */
    fun belongTo(seed: NUT13.Seed) {
        val known = synchronized(lock) { if (seenSeed?.get() === seed) seenTag else null }
        val tag = known ?: SeedTag.of(seed) ?: throw Failure.Unreadable()
        belongTo(tag)
        synchronized(lock) {
            seenSeed = java.lang.ref.WeakReference(seed)
            seenTag = tag
        }
    }

    /**
     * Before the seed tagged `tag` is used with these files (docs/SEED-ADOPT-ORDER.md, "Using the files with a seed",
     * the table in its order). Throws [Failure.Unreadable] for a seed file, counter file or index file that is there and
     * cannot be read now (that passes by itself, and nothing is derived meanwhile), [Failure.Unwritable] when another
     * seed's files can be neither set aside nor deleted, or the record cannot be written.
     *
     * This and the use that follows are two holds of the lock; no seed change comes between them because every seed
     * and counter action runs on the one seed executor (SeedBridge), seed changes included.
     */
    fun belongTo(tag: String) = synchronized(lock) {
        if (!isTag(tag)) throw Failure.Unreadable()
        val stored = loadSeedRecord()
        if (stored is SeedRecord.Record && stored.tag == tag && settledTag == tag) {
            refreshRecordLocked(tag)
            return@synchronized
        }
        // an older build's set-asides of the files as the record names them, named for the record's seed (M1, L3)
        retagOlderAsidesLocked()
        if (stored is SeedRecord.Record && stored.tag == tag) {
            // its own numbers set aside before, by a seed change cut off after its write, brought back (M2)
            bringBackLocked(tag)
            refreshRecordLocked(tag)
            restoreParkedReachLocked(tag)
            settleLocked(tag)
            return@synchronized
        }
        val files = (stored as? SeedRecord.Record)?.files
        when {
            stored is SeedRecord.Absent -> {} // an older build's files, or none
            stored is SeedRecord.Record && files != null && changedSinceLocked(files) -> {
                if (files.isEmpty() || movedSinceLocked(files)) {
                    /* A seed change since this build named the files, then counting for the seed saved now: what changed
                     * is this seed's. A file still exactly as the record names it, or changed but not itself moved since,
                     * was counted before that seed change, for the record's seed: set aside. */
                    Log.line("[foxy] counters: counted after a seed change since this build named them; they are this seed's")
                    if (!dropReach(stored.tag)) throw Failure.Unwritable()
                    val current = currentFilesLocked()
                    val stays = current.keys.filter { name ->
                        val was = files[name] ?: return@filter false
                        current[name] == was || !movedSinceLocked(files, name)
                    }.toSet()
                    if (stays.isNotEmpty()) setAsideOrDiscardLocked(stays)
                } else {
                    /* Changed, with no sign of a seed change since the record: another seed's counted on in place. Set
                     * aside, the safe side: a counter too high for its seed loses money, too low loses none (M1). */
                    Log.line("[foxy] counters: changed since this build named them for another seed, with no seed change since; set aside")
                    setAsideOrDiscardLocked(null)
                }
            }
            else -> {
                Log.line("[foxy] counters: counted for another seed; set aside before this seed uses them")
                setAsideOrDiscardLocked(null)
            }
        }
        claimLocked(tag)
    }

    /** Lock held. Set aside (`only`: just these of the counter and index files), else deleted, else [Failure.Unwritable]. */
    private fun setAsideOrDiscardLocked(only: Set<String>?) {
        try {
            moveAsideLocked(only)
        } catch (e: Failure) {
            if (!discardLocked(only)) {
                Log.line("[foxy] counters: another seed's could be neither set aside nor deleted; none is handed out")
                throw Failure.Unwritable()
            }
        }
    }

    /** Lock held. Every set-aside file here, any naming: (its name, the file it was). */
    private fun asidesLocked(): List<Pair<String, String>> =
        (directory.list() ?: emptyArray()).sorted().mapNotNull { name ->
            when {
                name.startsWith(COUNTERS_PREFIX) && name.endsWith(".json") -> name to FILE_NAME
                name.startsWith(P2PK_PREFIX) && name.endsWith(".json") -> name to P2PK_FILE_NAME
                else -> null
            }
        }

    private fun prefixOf(file: String) = if (file == FILE_NAME) COUNTERS_PREFIX else P2PK_PREFIX

    /**
     * Lock held. Whether a seed change began after this build last wrote the record (`files` non-empty), by either of
     * two signs, both positive evidence: a file the record names, set aside (any naming); or an older build's set-aside
     * (untagged) stamped at or after the record file's modification time, in whole seconds, and not more than a day
     * past this clock ([FUTURE_SLACK], round 3, L-d). `only`: the signs for that one of the two files alone.
     */
    private fun movedSinceLocked(files: Map<String, String>, only: String? = null): Boolean {
        val recorded: Long? = try { mtime(seedFile)?.seconds?.let { maxOf(0, it) } } catch (e: Failure) { null }
        val latest = maxOf(0, now()) + FUTURE_SLACK
        for ((name, file) in asidesLocked()) {
            if (only != null && file != only) continue
            val stamp = untaggedStamp(name, prefixOf(file))
            if (recorded != null && stamp != null && stamp >= recorded && stamp <= latest) return true
            val named = files[file] ?: continue
            val fp = try { fingerprint(File(directory, name)) } catch (e: Failure) { null }
            if (fp == named) return true
        }
        return false
    }

    /**
     * Lock held. An older build's set-aside (untagged) of a file exactly as the record names it is that file, and so the
     * record's seed's: renamed to carry the record's tag. A rename that fails, or a name taken, is passed over. Nothing
     * for no record, a malformed one, or one that names no files (L3).
     */
    private fun retagOlderAsidesLocked() {
        val r = (try { loadSeedRecord() } catch (e: Failure) { null }) as? SeedRecord.Record ?: return
        val files = r.files ?: return
        if (!isTag(r.tag) || files.isEmpty()) return
        for ((name, file) in asidesLocked()) {
            val prefix = prefixOf(file)
            val stamp = untaggedStamp(name, prefix) ?: continue
            val named = files[file] ?: continue
            val f = File(directory, name)
            val fp = try { fingerprint(f) } catch (e: Failure) { null }
            if (fp != named) continue
            val target = File(directory, "$prefix$stamp.${r.tag}.json")
            if (target.exists()) continue
            if (rename(f, target)) {
                Log.line("[foxy] counters: $name, set aside by an older build, is the seed's the record names; named for it")
            } else {
                Log.line("[foxy] counters: $name could not be named for its seed")
            }
        }
    }

    /** Whether any file of the seed's is here with anything in it: counters (or a file that cannot be read), a lock-key index, a reach. */
    fun holdsAnything(): Boolean = synchronized(lock) {
        p2pkFile.exists() || loadReach().isNotEmpty() || try { load().isNotEmpty() } catch (e: Failure) { true }
    }

    /**
     * Lock held. Re-tag, then the record naming `tag` with the files as they are now, then whatever was set aside under
     * `tag` brought back ([bringBackLocked]), each write named by the record before it lands as every write is, then a
     * reach parked under `tag` put back. The record comes first (review 2026-11-20 android-2, M2, iOS b21/seed-claim):
     * brought back before it, a kill between the two left this seed's numbers under a record of the last seed, naming
     * files since set aside, and an older build's seed change cut off after that had them taken for its seed.
     */
    private fun claimLocked(tag: String) {
        if (!isTag(tag)) throw Failure.Unwritable()
        retagOlderAsidesLocked()
        writeRecordLocked(tag, currentFilesLocked())
        bringBackLocked(tag)
        step(STEP_BROUGHT_BACK)
        restoreParkedReachLocked(tag)
        settleLocked(tag)
    }

    /**
     * Lock held. The files are now `tag`'s. What a restore or a scan served is this session's and was served for the seed
     * before, so a change from one tag to another clears it (iOS c04e0180, 00509a98, B3-H8; audit 2026-11-23 AND-H5); the
     * first settle (nothing before it) keeps what was noted.
     */
    private fun settleLocked(tag: String) {
        val was = settledTag
        if (was != null && was != tag) {
            served.clear()
            p2pkServedEnd = 0
            p2pkQuoteServedEnd = 0
            restoreSince = null
        }
        settledTag = tag
    }

    /**
     * Lock held. The record of `tag` rewritten when the files are no longer as it names them: a write of this build cut
     * off between its record and its rename (the record names a file that never landed), or an older build counting on
     * for this same seed.
     */
    private fun refreshRecordLocked(tag: String) {
        val files = currentFilesLocked()
        val r = seedRecordStored
        if (r is SeedRecord.Record && r.tag == tag && r.files == files) return
        writeRecordLocked(tag, files)
    }

    /**
     * Lock held. Before this build's write of the counter file or the index file (`name`) lands, the record names it:
     * the same tag, the other file as it is now, and this one by `fingerprint`, its temporary file's, which the rename
     * keeps (review 2026-11-20 android-2, M2; iOS `precedeRecordLocked`, b21/seed-claim). So every file this build
     * leaves is one the record names, and a file the record does not name is an older build's (or a hand-made one). A
     * kill between the two leaves the record naming a file that never landed beside the file before it: a record just
     * written, naming nothing that was ever set aside.
     *
     * Nothing for no record, a malformed one, or one that cannot be read now (nothing for them to name). Rewritten only
     * when it differs from the record as last read or written ([seedRecordStored], which a failed record write clears).
     * The other file that cannot be read refuses the write ([currentFilesLocked]'s [Failure.Unreadable]), and so does a
     * record that cannot be written ([Failure.Unwritable]): the file stays as it was.
     */
    private fun precedeRecordLocked(name: String, fingerprint: String) {
        val r = (try { loadSeedRecord() } catch (e: Failure) { null }) as? SeedRecord.Record ?: return
        val files = HashMap(currentFilesLocked())
        files[name] = fingerprint
        val stored = seedRecordStored
        if (stored is SeedRecord.Record && stored.tag == r.tag && stored.files == files) return
        writeRecordLocked(r.tag, files)
    }

    /** Lock held. Whether the counter file or the index file is there and is not as `recorded` names it. */
    private fun changedSinceLocked(recorded: Map<String, String>): Boolean =
        currentFilesLocked().any { recorded[it.key] != it.value }

    /** Lock held. The counter file and the index file, by name, as they are now; a file not there is not named. */
    private fun currentFilesLocked(): Map<String, String> {
        val out = HashMap<String, String>()
        for (f in listOf(file, p2pkFile)) fingerprint(f)?.let { out[f.name] = it }
        return out
    }

    /** Lock held. The record's tag when the counter and index files are as it names them; [UNKNOWN_TAG] otherwise. */
    private fun asideTagLocked(): String {
        val r = (try { loadSeedRecord() } catch (e: Failure) { null }) as? SeedRecord.Record ?: return UNKNOWN_TAG
        val files = r.files ?: return UNKNOWN_TAG
        val changed = try { changedSinceLocked(files) } catch (e: Failure) { true }
        return if (changed) UNKNOWN_TAG else r.tag
    }

    /**
     * Lock held. The tag each file is set aside under, file by file (round 2, M1): the record's for a file exactly as it
     * names it; for a lock-key index it names otherwise, the record's too unless a seed change moved it since;
     * [UNKNOWN_TAG] otherwise.
     */
    private fun asideTagsLocked(): Pair<String, String> {
        val r = (try { loadSeedRecord() } catch (e: Failure) { null }) as? SeedRecord.Record
        val files = r?.files
        val now = try { currentFilesLocked() } catch (e: Failure) { null }
        if (r == null || files == null || now == null) return UNKNOWN_TAG to UNKNOWN_TAG
        val counters = if (now[FILE_NAME] == files[FILE_NAME]) r.tag else UNKNOWN_TAG
        val index = when {
            now[P2PK_FILE_NAME] == files[P2PK_FILE_NAME] -> r.tag
            files[P2PK_FILE_NAME] == null || movedSinceLocked(files, P2PK_FILE_NAME) -> UNKNOWN_TAG
            else -> r.tag
        }
        return counters to index
    }

    /** Lock held. Read once and kept; a file that cannot be read now is not kept, so it is read again next time. */
    private fun loadSeedRecord(): SeedRecord {
        seedRecordStored?.let { return it }
        if (!seedFile.exists()) {
            seedRecordStored = SeedRecord.Absent
            return SeedRecord.Absent
        }
        val data = try {
            seedFile.readBytes()
        } catch (e: IOException) {
            Log.line("[foxy] counters: whose they are cannot be read now; no counter is handed out until it can be")
            throw Failure.Unreadable()
        }
        val record = parseSeedRecord(data)
        if (record == SeedRecord.Malformed) {
            Log.line("[foxy] counters: whose they are is not a record this build can read; taken as another seed's")
        }
        seedRecordStored = record
        return record
    }

    /** Lock held. */
    private fun writeRecordLocked(tag: String, files: Map<String, String>) {
        if (!isTag(tag)) throw Failure.Unwritable()
        try {
            writeFile(seedFile, Json.write(mapOf("files" to files, "seed" to tag)).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            seedRecordStored = null
            Log.line("[foxy] counters: whose they are was not saved; no counter is handed out")
            throw Failure.Unwritable()
        }
        seedRecordStored = SeedRecord.Record(tag, HashMap(files))
    }

    // MARK: A seed that comes back (review 2026-11-20 A3)

    /**
     * Lock held. The largest lock-key index, and per keyset the largest counter, set aside under `tag`, where larger
     * than what is here and within [BRING_BACK_MARGIN] of the top: a seed that comes back never hands out its own lock
     * keys or counters a second time. Only ever raises. Never another tag's, [UNKNOWN_TAG]'s or an untagged name. A
     * set-aside file that cannot be read is passed over, and so is a file here that cannot be read (its own refusal
     * stands).
     */
    private fun bringBackLocked(tag: String) {
        if (!isTag(tag)) return
        val names = (directory.list() ?: emptyArray()).sorted()
        var index: Long? = null
        // the quote keys' index set aside with it (its `"quote"`, else its `next`, which stood for it)
        var quoteIndex: Long? = null
        // a set-aside "quote" that would not read: its value is not known, so the lock keys' next does not stand for it (M3)
        var quoteBad = false
        val aside = ArrayList<Map<String, Long>>()
        for (name in names) {
            val f = File(directory, name)
            if (isSetAside(name, P2PK_PREFIX, tag)) {
                val data = try { f.readBytes() } catch (e: IOException) { null }
                val n = data?.let { parseP2PK(it) }
                if (n == null) {
                    Log.line("[foxy] lock keys: $name could not be read; not brought back")
                    continue
                }
                if (n > P2PK.LARGEST_NEXT - BRING_BACK_MARGIN) {
                    Log.line("[foxy] lock keys: $name holds $n, within $BRING_BACK_MARGIN of the last index; not brought back")
                    continue
                }
                index = maxOf(index ?: 0, n)
                if (quoteUnreadable(data)) {
                    Log.line("[foxy] quote keys: $name holds an index that could not be read; no quote key is handed out")
                    quoteBad = true
                    continue
                }
                val q = parseP2PKQuote(data) ?: n
                if (q <= P2PK.LARGEST_NEXT - BRING_BACK_MARGIN) quoteIndex = maxOf(quoteIndex ?: 0, q)
            } else if (isSetAside(name, COUNTERS_PREFIX, tag)) {
                val c = try { parse(f.readBytes()) } catch (e: IOException) { null }
                if (c == null) {
                    Log.line("[foxy] counters: $name could not be read; not brought back")
                    continue
                }
                aside.add(CounterRules.merged(c))
            }
        }
        index?.let { n ->
            val here = try { loadP2PK() } catch (e: Failure) { null }
            if (here == null) {
                Log.line("[foxy] lock keys: the index here cannot be read; the one set aside was not brought back")
            } else {
                if (n > here) {
                    saveP2PK(n)
                    Log.line("[foxy] lock keys: this seed was here before; its index brought back to $n")
                }
                // and the quote keys': a seed that comes back never hands out its quote keys a second time either
                val q = quoteIndex
                if (quoteBad) {
                    /* one set aside would not read: how far its quote keys went is not known, so none is reserved (M3); said
                     * in memory only once the file says it (a write that fails throws, and the bring-back stops there) */
                    saveP2PKFile(loadP2PK(), null, null, quoteBad = true)
                    Log.line("[foxy] quote keys: this seed was here before, its quote index unreadable; none is reserved")
                } else if (q != null && !p2pkQuoteBad && q > (p2pkQuoteStored ?: (p2pkStored ?: 0))) {
                    saveP2PKQuote(q)
                    Log.line("[foxy] quote keys: this seed was here before; their index brought back to $q")
                }
            }
        }
        if (aside.isNotEmpty()) {
            val loaded = try { load() } catch (e: Failure) { null }
            if (loaded == null) {
                Log.line("[foxy] counters: the counter file here cannot be read; the ones set aside were not brought back")
                return
            }
            val c = HashMap(loaded)
            val before = HashMap(c)
            for (one in aside) {
                for ((id, value) in one.toSortedMap()) {
                    val version = NUT13.keysetVersion(id) ?: continue
                    if (value > CounterRules.ceiling(version) - BRING_BACK_MARGIN) {
                        Log.line("[foxy] counters: a set-aside counter of $value is within $BRING_BACK_MARGIN of its keyset's last; not brought back")
                        continue
                    }
                    val k = try { key(id, c) } catch (e: Failure) { continue }
                    c[k] = maxOf(c[k] ?: 0, value)
                }
            }
            if (c != before) {
                save(c)
                Log.line("[foxy] counters: this seed was here before; its counters brought back where higher")
            }
        }
    }

    // MARK: The reach while a seed is replaced (review 2026-11-20 F)

    /** Where the reach waits while a seed is replaced: `foxy-reach.parked.<tag>.json`. */
    fun parkedReachFile(tag: String) = File(directory, "foxy-reach.parked.$tag.json")

    /**
     * seedAdopt, after the person's yes and before the new seed is written: the reach moved out of the way, under the
     * tag of the seed it is the reach of, so it cannot stop the set-aside after the write. A write that does not happen
     * puts it back ([unparkReach]); a kill before the write leaves it parked, and the seed's next use puts it back. A
     * reach that cannot be moved is copied there and then deleted, else emptied; one that cannot go either way refuses
     * the adoption here, with nothing changed ([Failure.Unwritable]).
     */
    fun parkReach() = synchronized(lock) {
        if (!reachFile.exists()) return@synchronized
        val target = parkedReachFile(asideTagLocked())
        if (target.exists()) remove(target)
        if (!rename(reachFile, target)) {
            Log.line("[foxy] counters: how far the seed was read could not be moved out of the way; copied and dropped instead")
            val kept = loadReach()
            try {
                writeFile(target, Json.write(kept).toByteArray(Charsets.UTF_8))
            } catch (e: IOException) {
                Log.line("[foxy] counters: nor copied; the seed is not replaced")
                throw Failure.Unwritable()
            }
            if (!dropReach(null)) {
                Log.line("[foxy] counters: nor dropped; the seed is not replaced")
                remove(target)
                reachStored = null
                throw Failure.Unwritable()
            }
        }
        reachStored = emptyMap()
        step(STEP_REACH_PARKED)
    }

    /** The seed was not replaced after all: the parked reach back where it was. */
    fun unparkReach() = synchronized(lock) { putBackLocked(parkedReachFile(asideTagLocked())) }

    /** Lock held. */
    private fun restoreParkedReachLocked(tag: String) = putBackLocked(parkedReachFile(tag))

    /** Lock held. A parked reach back: where a reach is here already, it is newer, and the parked one goes. */
    private fun putBackLocked(parked: File) {
        if (!parked.exists()) return
        if (reachFile.exists()) {
            remove(parked)
            return
        }
        if (rename(parked, reachFile)) {
            reachStored = null
            Log.line("[foxy] counters: how far the seed was read is back")
        } else {
            Log.line("[foxy] counters: how far the seed was read could not be put back")
        }
    }

    // MARK: The counters

    fun snapshot(): Map<String, Long> = synchronized(lock) { load() }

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

    /**
     * At most [P2PK.MOST_RESERVED] in one call, and never past [P2PK.LAST_SCANNED]: a key past the walk's end is one a
     * restore from the words never finds, so money locked to it is lost with the phone, and a script calling this over and
     * over (313 calls of 64) put every later request there. Refused out loud instead (neon audit 2026-11-25, FOXY-HIGH-19,
     * iOS `pastLockKeys`).
     */
    fun p2pkReserve(count: Int): Long = synchronized(lock) {
        val start = loadP2PK()
        if (count <= 0) return@synchronized start
        if (count > P2PK.MOST_RESERVED || !P2PK.indicesFit(start, count)) throw Failure.OutOfRange()
        if (start + count > P2PK.LAST_SCANNED) throw Failure.PastLockKeys()
        // the pace (RESERVE_BURST, RESERVE_REFILL_S, MOST_RESERVED_PER_DAY): refused before anything moves
        val day = takePaceLocked(count) ?: throw Failure.TooManyLockKeys()
        saveP2PK(start + count, day)
        start
    }

    /**
     * Lock held. `count` lock keys taken from the reservation pace, or null when it does not give them (nothing taken then).
     * The bucket in memory is refilled either way; the answer is the day's count, written with the caller's own write
     * (iOS CounterStore.takePaceLocked, B4-H13).
     */
    private fun takePaceLocked(count: Int): Pair<Long, Int>? {
        val t = now()
        val at = reserveAt
        if (at == null) {
            reserveBucket = RESERVE_BURST.toLong()
        } else if (t > at) {
            reserveBucket = minOf(RESERVE_BURST.toLong(), reserveBucket + (t - at) / RESERVE_REFILL_S)
        }
        // a clock that went back refills nothing; one that moved on keeps the part of RESERVE_REFILL_S not yet earned
        reserveAt = if (at == null || t < at) t else at + ((t - at) / RESERVE_REFILL_S) * RESERVE_REFILL_S
        // the day's count, from the file; a clock set back carries the later day's count into today rather than starting it
        // over, and is never held to a day still to come
        val today = t.floorDiv(DAY_S)
        val (keptDay, keptUsed) = storedDay(today)
        val used = if (keptDay >= today) keptUsed else 0
        if (used + count > MOST_RESERVED_PER_DAY || reserveBucket < count) return null
        reserveBucket -= count
        return today to used + count
    }

    /**
     * When a restore the person started on the phone's own screen was adopted ([restoreStarted]): for [RESTORE_LASTS_S]
     * after it, [p2pkConfirm] may move `next` as far as a walk found (STR-H5). Memory only, and cleared with what was
     * served: a seed change ends it (iOS CounterStore.restoreSince, B4-H13).
     */
    private var restoreSince: Long? = null

    /**
     * Typed words were adopted (seedAdopt, after the person typed them on the phone's own restore screen, seedEnter): a
     * restore the phone itself started. For [RESTORE_LASTS_S] p2pkConfirm may move `next` as far as a walk found.
     */
    fun restoreStarted() = synchronized(lock) { restoreSince = now() }

    /** Whether a restore the person started is still running ([restoreStarted], [RESTORE_LASTS_S]). */
    fun restoreRunning(): Boolean = synchronized(lock) { restoringLocked() }

    /** Lock held. A clock that went back before the start ends it. */
    private fun restoringLocked(): Boolean {
        val since = restoreSince ?: return false
        val gone = now() - since
        return gone in 0 until RESTORE_LASTS_S
    }

    /** What [p2pkReserve] may still give this minute: keys in the bucket and when it was last filled (in memory; the day's count is on disk). */
    private var reserveBucket = 0L
    private var reserveAt: Long? = null

    /** The day's count as the index file holds it; `today` full where it cannot be read ([parseP2PKDay]): today only. */
    private fun storedDay(today: Long): Pair<Long, Int> {
        if (!p2pkFile.exists()) return 0L to 0
        val bytes = try {
            p2pkFile.readBytes()
        } catch (e: IOException) {
            throw Failure.Unreadable()
        }
        return parseP2PKDay(bytes) ?: (today to MOST_RESERVED_PER_DAY)
    }

    fun noteP2PKServed(end: Long) = synchronized(lock) { p2pkServedEnd = maxOf(p2pkServedEnd, end) }

    fun highestP2PKServed(): Long = synchronized(lock) { p2pkServedEnd }

    /**
     * A scan's index whose key is asked for (p2pkKey): `next` moved past it, so the window still reaches it after a
     * relaunch and a new request never reuses it (iOS 22faadb6, STR-H5). Only inside what a scan served this session, so a
     * page cannot move it further than it walked. Never lowered; true when the file now reaches past `index`.
     * Never to within [P2PK.MOST_RESERVED] of [P2PK.LAST_SCANNED] ([P2PK_CONFIRM_LAST]): one scan to the walk's end and its
     * last key moved `next` to 20,000, and every later request's lock key past what a restore walks (FOXY-HIGH-19).
     */
    fun p2pkConfirm(index: Long): Boolean = synchronized(lock) {
        if (index < 0 || index >= p2pkServedEnd || index >= P2PK_CONFIRM_LAST) return@synchronized false
        val next = loadP2PK()
        if (index < next) return@synchronized true
        /* Far only during a restore the person started (B4-H13, the keeper's decision of 2026-12-02, 6b). Otherwise a page
         * could walk one index near the end, ask its key and use up the range in three calls; so outside a restore `next`
         * moves by at most P2PK.MOST_RESERVED, taken from the reservation pace as a reservation of that many is, and a
         * farther find leaves `next` where it is (false). The key itself is answered either way (p2pkKey). */
        if (restoringLocked()) {
            saveP2PK(index + 1)
            return@synchronized true
        }
        val moved = index + 1 - next
        if (moved > P2PK.MOST_RESERVED) return@synchronized false
        val day = takePaceLocked(moved.toInt()) ?: return@synchronized false
        saveP2PK(index + 1, day)
        true
    }

    // MARK: The quote keys' index (P2PK.Use.QUOTE, iOS Build 33)

    /** Lock held. The next index a mint quote's NUT-20 key is derived from: the file's `"quote"`, else the lock keys' `next`. */
    private fun loadQuoteNext(): Long {
        val next = loadP2PK()
        /* A "quote" there that will not read: the lock keys' next stands for it only as a hint, for a peek, a walk and the
         * window a walk serves (FIND LOST MONEY, a restore whose quote record is gone); never as a reservation
         * ([p2pkQuoteReserve]) or a confirmed move ([p2pkQuoteConfirm]), which hand out or write an index (M3). */
        return p2pkQuoteStored ?: next
    }

    /** The next quote-key index. */
    fun p2pkQuoteNext(): Long = synchronized(lock) { loadQuoteNext() }

    /**
     * Reserves quote-key indices `next ..< next + count` and returns the start, written before it is returned, as a lock
     * key's is. Its own count (`"quote"`), never the lock keys': no pace, no daily most and no 20,000 (iOS review of
     * b33/receive-keys, H2). Past the last normal BIP-32 index (2^31 − 1) it refuses ([Failure.PastQuoteKeys]), and the
     * page makes a random key. A count of 0 only reads `next`.
     */
    fun p2pkQuoteReserve(count: Int): Long = synchronized(lock) {
        val start = loadQuoteNext()
        if (count <= 0) return@synchronized start
        // a "quote" that will not read: no quote key is reserved from a guess at it (M3); the page makes a random key
        if (p2pkQuoteBad) throw Failure.Unreadable()
        if (count > P2PK.MOST_RESERVED) throw Failure.OutOfRange()
        if (!P2PK.indicesFit(start, count)) throw Failure.PastQuoteKeys()
        saveP2PKQuote(start + count)
        start
    }

    /** p2pkPubkeys with use quote handed out `..< end`. */
    fun noteQuoteServed(end: Long) = synchronized(lock) { p2pkQuoteServedEnd = maxOf(p2pkQuoteServedEnd, end) }

    /** The end of the furthest quote-key range p2pkPubkeys served this process. */
    fun highestQuoteServed(): Long = synchronized(lock) { p2pkQuoteServedEnd }

    /**
     * A quote key a walk found, asked for (p2pkKey, use quote): the quote keys' `next` moved past it, so a restored phone's
     * next invoice never takes a key its old phone already used (iOS review of b33/receive-keys, L5). Only inside what a walk
     * served this session, and by at most [P2PK.QUOTE_CONFIRM_MOST] outside a restore the person started ([restoreStarted]);
     * during one, however far. Never lowered; true when `next` is now past `index`. Takes nothing from the lock keys' pace.
     */
    fun p2pkQuoteConfirm(index: Long): Boolean = synchronized(lock) {
        if (index < 0 || index >= p2pkQuoteServedEnd || index >= P2PK.LAST_INDEX) return@synchronized false
        val next = loadQuoteNext()
        // nor written past a key a walk found: that would make a guess the index, and clear the flag (M3)
        if (p2pkQuoteBad) return@synchronized false
        if (index < next) return@synchronized true
        if (!restoringLocked() && index + 1 - next > P2PK.QUOTE_CONFIRM_MOST) return@synchronized false
        saveP2PKQuote(index + 1)
        true
    }

    // MARK: Set aside

    /**
     * The seed changed: both files go aside under one stamp, named for the seed they counted for (or `unknown`), the
     * reach goes, and the store starts empty. A reach that can be neither deleted nor emptied fails it before anything
     * is moved ([Failure.Unwritable]), so the caller's fallback ([discard]) or refusal follows. Returns where the
     * counter file went.
     */
    fun moveAside(): File? = synchronized(lock) { moveAsideLocked(null) }

    /**
     * Lock held. `only`: just these of the counter file and the index file ([belongTo], a seed change since the record);
     * the reach is dropped only with both.
     */
    private fun moveAsideLocked(only: Set<String>?): File? {
        /* the served lock-key window cleared at the very start, as iOS does (review X2), and the restores' served ends with
         * it, so counterAdvance cannot reach what another seed's scan (a candidate's words) was served (iOS 22faadb6,
         * P2-H13; audit 2026-11-23 AND-H5) */
        p2pkServedEnd = 0
        p2pkQuoteServedEnd = 0
        restoreSince = null
        served.clear()
        settledTag = null
        // named before anything moves, while the files can still be compared with the record
        val tag = asideTagLocked()
        val (countersTag, indexTag) = asideTagsLocked()
        if (only == null) {
            if (!dropReach(tag)) throw Failure.Unwritable()
            step(STEP_REACH_DROPPED)
        }
        val hasCounters = (only == null || FILE_NAME in only) && file.exists()
        val hasIndex = (only == null || P2PK_FILE_NAME in only) && p2pkFile.exists()
        if (!hasCounters && !hasIndex) {
            if (only == null) {
                counters = emptyMap()
                p2pkStored = 0; p2pkQuoteStored = null; p2pkQuoteBad = false
            }
            return null
        }
        var stamp = now()
        while ((hasCounters && replacedFile(directory, stamp, countersTag).exists()) ||
            (hasIndex && replacedP2PKFile(directory, stamp, indexTag).exists())
        ) {
            stamp += 1
        }
        var moved: File? = null
        if (hasCounters) {
            val target = replacedFile(directory, stamp, countersTag)
            if (!rename(file, target)) {
                Log.line("[foxy] counters: could not be set aside")
                throw Failure.Unwritable()
            }
            moved = target
            Log.line("[foxy] counters: set aside as ${target.name}")
            step(STEP_COUNTERS_MOVED)
            counters = emptyMap()
        } else if (only == null) {
            counters = emptyMap()
        }
        if (hasIndex) {
            val target = replacedP2PKFile(directory, stamp, indexTag)
            if (rename(p2pkFile, target)) {
                p2pkStored = 0; p2pkQuoteStored = null; p2pkQuoteBad = false
                Log.line("[foxy] lock keys: the index set aside as ${target.name}")
            } else {
                /* An index that will not move (round 2, L1): its value copied aside under its tag, then the file
                 * deleted, else written back to 0; the new seed starts fresh. A copy that cannot be written, or a file
                 * that can be neither deleted nor reset, fails the set-aside; the caller then deletes, else refuses. */
                Log.line("[foxy] lock keys: the index file could not be set aside; copied, then reset")
                copyIndexLocked(target)
                if (!remove(p2pkFile) || p2pkFile.exists()) {
                    try {
                        writeFile(p2pkFile, Json.write(mapOf("next" to 0L)).toByteArray(Charsets.UTF_8))
                    } catch (e: IOException) {
                        Log.line("[foxy] lock keys: the index file could be neither deleted nor reset")
                        p2pkStored = null; p2pkQuoteStored = null; p2pkQuoteBad = false
                        throw Failure.Unwritable()
                    }
                }
                p2pkStored = 0; p2pkQuoteStored = null; p2pkQuoteBad = false
            }
            step(STEP_INDEX_MOVED)
        } else if (only == null) {
            p2pkStored = 0; p2pkQuoteStored = null; p2pkQuoteBad = false
        }
        return moved
    }

    /** Lock held. The index's value written to `target`: [Failure.Unreadable] for an index that cannot be read, [Failure.Unwritable] for a copy that cannot be written. */
    private fun copyIndexLocked(target: File) {
        val value = loadP2PK()
        // and the quote keys' index with it, so the seed that comes back takes that back too ([bringBackLocked])
        val body = p2pkQuoteStored?.let { mapOf("next" to value, "quote" to it) }
            ?: if (p2pkQuoteBad) mapOf("next" to value, "quote" to QUOTE_UNREADABLE) else mapOf("next" to value)
        try {
            writeFile(target, Json.write(body).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.line("[foxy] lock keys: the index could not be copied aside")
            throw Failure.Unwritable()
        }
    }

    /**
     * The files deleted, when they could not be set aside, and the store empty: true when neither is left and the reach
     * went too. For a seed already replaced, whose old counters must not count on under the new one.
     */
    fun discard(): Boolean = synchronized(lock) { discardLocked(null) }

    /** Lock held. `only`: just these of the two files, and the reach left. */
    private fun discardLocked(only: Set<String>?): Boolean {
        val tag = asideTagLocked()
        settledTag = null
        if (only != null) {
            for (f in listOf(file, p2pkFile)) {
                if (f.name in only && f.exists()) remove(f)
            }
            val gone = only.all { !File(directory, it).exists() }
            if (FILE_NAME in only) counters = null
            if (P2PK_FILE_NAME in only) { p2pkStored = null; p2pkQuoteStored = null; p2pkQuoteBad = false }
            return gone
        }
        for (f in listOf(file, p2pkFile)) {
            if (f.exists() && !remove(f)) Log.line("[foxy] ${f.name}: could not be deleted either")
        }
        p2pkServedEnd = 0
        p2pkQuoteServedEnd = 0
        restoreSince = null
        served.clear()
        val reachGone = dropReach(tag)
        val gone = !file.exists() && !p2pkFile.exists()
        counters = if (gone) emptyMap() else null
        p2pkStored = if (gone) 0 else null; p2pkQuoteStored = null; p2pkQuoteBad = false
        return gone && reachGone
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

    /** Memory changes only once the file has. The record of whose they are names the new file before it lands ([precedeRecordLocked]). */
    private fun save(c: Map<String, Long>) {
        try {
            writeFile(file, Json.write(c).toByteArray(Charsets.UTF_8)) { fp -> precedeRecordLocked(FILE_NAME, fp) }
        } catch (e: IOException) {
            Log.line("[foxy] counters: not saved; no counter is handed out")
            throw Failure.Unwritable()
        } catch (e: Failure) {
            Log.line("[foxy] counters: not saved (${e.text}); no counter is handed out")
            throw Failure.Unwritable()
        }
        counters = HashMap(c)
    }

    private fun loadP2PK(): Long {
        p2pkStored?.let { return it }
        if (!p2pkFile.exists()) {
            p2pkStored = 0; p2pkQuoteStored = null; p2pkQuoteBad = false
            return 0
        }
        val data = try {
            p2pkFile.readBytes()
        } catch (e: IOException) {
            null
        }
        val parsed = data?.let { parseP2PK(it) }
        if (parsed == null) {
            Log.line("[foxy] lock keys: the index file could not be read; no lock key is handed out")
            throw Failure.Unreadable()
        }
        p2pkStored = parsed
        p2pkQuoteStored = parseP2PKQuote(data!!)
        p2pkQuoteBad = p2pkQuoteStored == null && quoteUnreadable(data)
        if (p2pkQuoteBad) Log.line("[foxy] quote keys: their index could not be read; no quote key is reserved")
        return parsed
    }

    /**
     * The record names the new index before it lands ([precedeRecordLocked]). `day`: the day's reservations to keep with it
     * ([p2pkReserve]); null keeps what the file held, so a restore's p2pkConfirm leaves the day's count as it was.
     */
    private fun saveP2PK(next: Long, day: Pair<Long, Int>? = null) = saveP2PKFile(next, p2pkQuoteStored, day)

    /** Lock held. The quote keys' `next`, written with the lock keys' and the day's count as they stand. */
    private fun saveP2PKQuote(quote: Long) = saveP2PKFile(loadP2PK(), quote, null)

    /** Lock held. `{"next": n}`, the day's count where there is one, and `"quote"` where there is one. */
    private fun saveP2PKFile(next: Long, quote: Long?, day: Pair<Long, Int>?, quoteBad: Boolean = p2pkQuoteBad && quote == null) {
        try {
            val (d, used) = day ?: try { storedDay(now().floorDiv(DAY_S)) } catch (e: Failure) { 0L to 0 }
            val body = LinkedHashMap<String, Any>()
            body["next"] = next
            if (d != 0L || used != 0) { body["day"] = d; body["dayReserved"] = used.toLong() }
            if (quote != null) body["quote"] = quote else if (quoteBad) body["quote"] = QUOTE_UNREADABLE
            writeFile(p2pkFile, Json.write(body).toByteArray(Charsets.UTF_8)) { fp -> precedeRecordLocked(P2PK_FILE_NAME, fp) }
        } catch (e: IOException) {
            Log.line("[foxy] lock keys: the index was not saved; no lock key is handed out")
            throw Failure.Unwritable()
        } catch (e: Failure) {
            Log.line("[foxy] lock keys: the index was not saved (${e.text}); no lock key is handed out")
            throw Failure.Unwritable()
        }
        p2pkStored = next
        p2pkQuoteStored = quote
        p2pkQuoteBad = quote == null && quoteBad
    }
}
