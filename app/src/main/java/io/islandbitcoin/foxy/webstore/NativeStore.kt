package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.keychain.AtomicWrite
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.SecureRandom

/**
 * The wallet's store as a native file (Foxy/WebStore/NativeStore.swift).
 *
 * One SQLite database, `<no-backup files>/FoxyStore/wallet.sqlite`, with one
 * table of keys and values, the same strings the page keeps in localStorage
 * today. Nothing of the wallet's schema is in it: a key is the key's UTF-8
 * bytes and a value is the whole value ([StoreText]).
 *
 * `sum` is the first 8 bytes of SHA-256 over `key ‖ 0x00 ‖ form ‖ value`, and
 * `meta.rows` and `meta.fold` (the XOR of every row's sum) change in the same
 * transaction as the rows, so a missing or an extra row shows as well as a
 * damaged one.
 *
 * One connection, held for the life of the process and used by one thread at a
 * time ([StoreWriter]'s from the moment it has it).
 *
 * The words an old install kept in the page are never written ([NEVER_COPIED]).
 * The folder is app-private, out of every backup and device transfer
 * (res/xml/data_extraction_rules.xml excludes everything, and the no-backup
 * folder is never backed up besides).
 */
class NativeStore private constructor(val folder: File, private var disk: StoreDisk?) {

    companion object {
        const val FOLDER_NAME = "FoxyStore"
        const val FILE_NAME = "wallet.sqlite"

        /**
         * Native's own ceilings, in native bytes. A backstop, never the working
         * limit: the page counts a string at one byte a character when every
         * character is at or below U+00FF, and those take at most two in UTF-8;
         * any other string is counted at two and takes at most three. So the
         * page's walls times two (36 MiB × 2, 10 MiB × 2) sit under both.
         */
        const val STORE_CEILING = 80 * 1024 * 1024
        const val VALUE_CEILING = 24 * 1024 * 1024

        /**
         * No key past this (RT-AND2): a row's key and short value are read in one cursor window of 2 MiB, so a key of a
         * mebibyte or more made the file unreadable at every launch. The page's keys are short names.
         */
        const val KEY_CEILING = 64 * 1024

        /** Beside the store: the stage hint and the mark of a set-aside not yet finished. */
        const val HINT_NAME = "hint"
        const val SETTING_ASIDE_NAME = "setting-aside"

        /** Words an old install kept in localStorage until the phone took them: never copied into the file. */
        val NEVER_COPIED: Set<String> = setOf("foxy.seed.v1", "foxy.seed.v1.toPhone")

        /** The report rows kept, newest last. */
        const val REPORTS_KEPT = 20

        val SIDE_FILES = listOf("-wal", "-shm", "-journal")

        /**
         * The pragmas, in this order: the exclusive lock before WAL, so the log
         * keeps its index in the process's memory and no -shm file is made.
         * `fullfsync` and `checkpoint_fullfsync` are Apple's own and are read
         * as no-ops elsewhere: on Linux every sync SQLite asks for is an
         * `fsync`/`fdatasync`, which reaches the flash.
         */
        val PRAGMAS: List<Pair<String, String>> = listOf(
            "locking_mode" to "EXCLUSIVE",
            "journal_mode" to "WAL",
            "synchronous" to "FULL",
            "fullfsync" to "ON",
            "checkpoint_fullfsync" to "ON",
            "secure_delete" to "ON",
            "journal_size_limit" to "4194304",
            "temp_store" to "MEMORY",
            // never inside a commit a held action waits on: Foxy folds the log itself (StoreWriter)
            "wal_autocheckpoint" to "0",
        )

        /** `<no-backup files>/FoxyStore`: the app's own, never backed up. */
        fun liveFolder(noBackupFilesDir: File): File = File(noBackupFilesDir, FOLDER_NAME)

        fun file(folder: File): File = File(folder, FILE_NAME)

        fun exists(folder: File): Boolean = file(folder).exists()

        fun newSalt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }

        /**
         * Opens the store in `folder` (made first), sets the pragmas, and checks
         * every row. `unlocked` is asked again when the read is over: a read that
         * ended with the phone locked decides nothing.
         */
        fun open(folder: File, opener: StoreDisk.Opener, unlocked: () -> Boolean = { true }): Opened =
            open(folder, opener, notifyLang = true, unlocked = unlocked)

        fun open(folder: File, opener: StoreDisk.Opener, notifyLang: Boolean, unlocked: () -> Boolean = { true }): Opened {
            try {
                prepare(folder)
            } catch (e: Exception) {
                return Opened.Unreadable("the store's folder could not be made: ${e.message}")
            }
            val disk = try {
                opener.open(file(folder))
            } catch (f: StoreFailure) {
                return if (f.isDamage) Opened.Bad("opening: ${f.message}", null) else Opened.Unreadable("opening: ${f.message}")
            } catch (e: Exception) {
                return Opened.Unreadable("opening: $e")
            }
            val store = NativeStore(folder, disk)
            var result: Opened
            try {
                disk.setPragmas(PRAGMAS)
                store.makeTablesIfNew()
                store.checkWhole()
                result = Opened.Good(store)
            } catch (f: StoreFailure) {
                store.close()
                result = if (f.isDamage) Opened.Bad(f.message ?: "", null) else Opened.Unreadable(f.message ?: "")
            } catch (b: BadFile) {
                val reached = store.tryReached()
                store.close()
                result = Opened.Bad(b.why, reached)
            } catch (e: Exception) {
                store.close()
                result = Opened.Unreadable(e.toString())
            }
            if (!unlocked()) {
                (result as? Opened.Good)?.store?.close()
                return Opened.Unreadable("the phone was locked during the read")
            }
            if (notifyLang) (result as? Opened.Good)?.store?.let { StoreLangLink.notify(it.lang) }
            return result
        }

        private fun prepare(folder: File) {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("the folder could not be made")
            // before the store is opened or made: a set-aside a kill cut short is finished, and a log with no
            // file beside it is moved aside, because SQLite would replay it into the new, empty file
            finishSetAside(folder)
            moveOrphans(folder)
        }

        // the hint

        /**
         * `FoxyStore/hint`: the stage a phone had reached when the store was last
         * read, as a few ASCII digits. Only a hint, read in one case alone (the
         * store unreadable twice, StoreStages.decide): `meta.reached` is the truth.
         */
        fun readHint(folder: File): Int? {
            val f = File(folder, HINT_NAME)
            val d = try { f.readBytes() } catch (_: IOException) { return null }
            if (d.size > 8) return null
            return String(d, Charsets.US_ASCII).trim().toIntOrNull()
        }

        /** Whether it was written. A launch whose file is past the hint writes it again (StoreLaunch, iOS b19/store ca95ad46). */
        fun writeHint(folder: File, reached: Int): Boolean =
            try { AtomicWrite.write(File(folder, HINT_NAME), reached.toString().toByteArray(Charsets.US_ASCII)); true } catch (_: IOException) { false }

        // a bad file, set aside

        /**
         * Renames the store and the files beside it to `wallet.bad-<unix time>…`
         * in the same folder. Never deletes anything. Returns the new name.
         *
         * The connection must be closed first. The order is the one a kill
         * cannot turn into a wrong store: a mark naming the target, forced to
         * the disk; the main file; then its log and the rest; then the mark
         * removed. A kill after the main file has moved leaves a log with no
         * file, which the next open moves aside (never replayed into a new
         * file), and the mark makes that open finish the renames first.
         *
         * `stopAfter` (tests) returns after that many renames, as a kill would.
         */
        fun setAside(folder: File, nowSeconds: Long = System.currentTimeMillis() / 1000, stopAfter: Int? = null): File {
            val target = freeBadName(folder, "wallet.bad-", nowSeconds)
            val mark = File(folder, SETTING_ASIDE_NAME)
            writeForced(target.name.toByteArray(Charsets.UTF_8), mark)
            syncFolder(folder)
            var done = 0
            fun stop() = stopAfter != null && done >= stopAfter
            if (stop()) return target
            val main = file(folder)
            if (main.exists()) {
                move(main, target)
                syncFolder(folder)
                done++
                if (stop()) return target
            }
            for (side in SIDE_FILES) {
                val from = File(folder, FILE_NAME + side)
                if (from.exists()) {
                    move(from, File(folder, target.name + side))
                    syncFolder(folder)
                    done++
                    if (stop()) return target
                }
            }
            mark.delete()
            syncFolder(folder)
            return target
        }

        /** A set-aside a kill cut short, finished: whatever of the store is still under the live names goes to the name the mark gives. */
        fun finishSetAside(folder: File) {
            val mark = File(folder, SETTING_ASIDE_NAME)
            if (!mark.exists()) return
            val named = try { String(mark.readBytes(), Charsets.UTF_8) } catch (_: IOException) { "" }
            val target = if (named.startsWith("wallet.bad-") && named.endsWith(".sqlite") && !named.contains("/")) {
                File(folder, named)
            } else {
                freeBadName(folder, "wallet.bad-", System.currentTimeMillis() / 1000)
            }
            val main = file(folder)
            if (main.exists()) {
                if (target.exists()) {
                    // never written over: the live file goes under a name of its own, with its log
                    val other = freeBadName(folder, "wallet.bad-", System.currentTimeMillis() / 1000)
                    move(main, other)
                    for (side in SIDE_FILES) {
                        val from = File(folder, FILE_NAME + side)
                        if (from.exists()) move(from, File(folder, other.name + side))
                    }
                } else {
                    move(main, target)
                }
                syncFolder(folder)
            }
            for (side in SIDE_FILES) {
                val from = File(folder, FILE_NAME + side)
                val to = File(folder, target.name + side)
                if (from.exists() && !to.exists()) {
                    move(from, to)
                    syncFolder(folder)
                }
            }
            mark.delete()
            syncFolder(folder)
        }

        /**
         * A log, shared-memory or journal file with no `wallet.sqlite` beside it is
         * moved aside, under the newest `wallet.bad-` name when that name has no
         * such file yet, else `wallet.orphan-<unix time>`. SQLite replays a log it
         * finds beside a new, empty file.
         */
        fun moveOrphans(folder: File, nowSeconds: Long = System.currentTimeMillis() / 1000) {
            if (file(folder).exists()) return
            val orphans = SIDE_FILES.filter { File(folder, FILE_NAME + it).exists() }
            if (orphans.isEmpty()) return
            val newestBad = setAsideFiles(folder).map { it.first }
                .filter { it.startsWith("wallet.bad-") && it.endsWith(".sqlite") }
                .maxWithOrNull { a, b -> compareStamps(badStamp(a), badStamp(b)) }
            val base = if (newestBad != null && orphans.all { !File(folder, newestBad + it).exists() }) {
                newestBad
            } else {
                freeBadName(folder, "wallet.orphan-", nowSeconds).name
            }
            for (side in orphans) move(File(folder, FILE_NAME + side), File(folder, base + side))
            syncFolder(folder)
        }

        private fun badStamp(name: String): List<Long> =
            name.removePrefix("wallet.bad-").takeWhile { it != '.' }.split("-").map { it.toLongOrNull() ?: 0 }

        private fun compareStamps(a: List<Long>, b: List<Long>): Int {
            for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i])
            return a.size.compareTo(b.size)
        }

        private fun freeBadName(folder: File, prefix: String, nowSeconds: Long): File {
            val t = nowSeconds.toString()
            var stamp = t
            var n = 1
            fun taken(s: String): Boolean = (listOf("") + SIDE_FILES).any { File(folder, "$prefix$s.sqlite$it").exists() }
            while (taken(stamp)) {
                n++
                stamp = "$t-$n"
            }
            return File(folder, "$prefix$stamp.sqlite")
        }

        private fun move(from: File, to: File) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }

        /** Written and forced to the disk before anything that depends on it. */
        fun writeForced(data: ByteArray, to: File) {
            FileOutputStream(to).use { out ->
                out.write(data)
                out.flush()
                out.fd.sync()
            }
        }

        /** The folder's entries forced to the disk, so a rename is not undone. Best effort. */
        fun syncFolder(folder: File) {
            try {
                FileChannel.open(folder.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: Exception) {
            }
        }

        /** The files set aside (and logs found with no file), with their sizes, for the storage screen and ERASE. */
        fun setAsideFiles(folder: File): List<Pair<String, Long>> =
            (folder.list()?.toList() ?: emptyList())
                .filter { it.startsWith("wallet.bad-") || it.startsWith("wallet.orphan-") }
                .sorted()
                .map { it to File(folder, it).length() }

        /**
         * ERASE only: every file set aside is removed. Each is a whole wallet, and
         * ERASE is the person asking for the wallet to go. Nothing else in Foxy
         * removes them. Returns the names removed.
         */
        fun removeSetAside(folder: File): List<String> {
            val gone = setAsideFiles(folder).map { it.first }.filter { File(folder, it).delete() }
            if (gone.isNotEmpty()) syncFolder(folder)
            return gone
        }
    }

    sealed class Opened {
        /** Opened, read whole, and every check passed. */
        class Good(val store: NativeStore) : Opened()
        /** Opened and read whole, and a check failed, or the database said the file is damaged or not a database. */
        class Bad(val why: String, val reached: Int?) : Opened()
        /** Could not be opened or read to the end, or the phone was locked by the end of the read. Nothing is decided on this. */
        class Unreadable(val why: String) : Opened()
    }

    /** A check that failed on a file that was read whole. */
    class BadFile(val why: String) : Exception(why)

    sealed class PutError(message: String) : Exception(message) {
        /** Past a native ceiling: the batch is refused whole. */
        class Ceiling(what: String) : PutError("past a ceiling: $what")
        /** A key with no UTF-8 form, or a value that is not a string. */
        class Shape(what: String) : PutError("not storable: $what")
        /** The database refused the commit. */
        class Sqlite(val code: Int, what: String) : PutError(what)

        /** Broken: the store must not take another batch of this page. */
        val isBroken: Boolean
            get() = when (this) {
                is Ceiling, is Shape -> true
                is Sqlite -> isDamage
            }

        /** SQLite's word that the file itself is damaged or not a database: a connection that met it meets it again (P2-M8). */
        val isDamage: Boolean
            get() = this is Sqlite && (code and 0xFF).let { it == StoreFailure.CORRUPT || it == StoreFailure.NOTADB }
    }

    /** One change: a value, or null to remove the key. */
    class Change(val key: String, val value: String?)

    private class Entry(val sum: ByteArray, val size: Long)

    /** key → (sum, bytes counted for the ceiling), kept equal to the table. */
    private var index = HashMap<String, Entry>()
    var rows = 0; private set
    var fold: ByteArray = StoreText.ZERO_FOLD; private set
    var bytes = 0L; private set
    /** The file had no tables until this open made them. */
    var madeNow = false; private set
    /** 16 random bytes, made with the file and never exported: the key of the report's name hashes. */
    var salt = ByteArray(0); private set
    /** The page's stored language preference (`foxy.lang`), captured on open and updated on put. */
    var lang: String? = null; private set

    val isClosed: Boolean get() = disk == null

    fun close() {
        val d = disk ?: return
        disk = null
        opening = null
        try { d.close() } catch (_: Exception) {}
    }

    private fun d(): StoreDisk = disk ?: throw StoreFailure(StoreFailure.MISUSE, "the store is closed")

    private fun makeTablesIfNew() {
        val tables = d().tables()
        if ("meta" in tables) {
            if ("kv" !in tables) throw BadFile("meta without kv")
            return
        }
        if ("kv" in tables) {
            val n = d().kvCount()
            if (n > 0) throw BadFile("$n rows and no meta")
        }
        // tables that are not the store's: another app's file under the store's name, never a new phone's
        val foreign = tables.filter { it != "kv" && !it.startsWith("sqlite_") }
        if (foreign.isNotEmpty()) throw BadFile("${foreign.size} table(s) that are not the store's")
        // a file with no meta table and nothing else is a new file (reached 0), never a bad one
        d().transaction { tx ->
            tx.createTables()
            tx.setMeta("rows", "0")
            tx.setMeta("reached", "0")
            tx.setMeta("made", (System.currentTimeMillis() / 1000).toString())
            tx.setMetaBlob("fold", StoreText.ZERO_FOLD)
            tx.setMetaBlob("salt", newSalt())
        }
        madeNow = true
    }

    /** quick_check, then every row read, its sum made again, and the count and the fold held to meta. */
    private fun checkWhole() {
        val verdict = d().quickCheck()
        if (verdict != listOf("ok")) throw BadFile("quick_check: " + verdict.take(3).joinToString("; "))
        var n = 0
        var f = StoreText.ZERO_FOLD
        var total = 0L
        val idx = HashMap<String, Entry>()
        var loadedLang: String? = null
        /* The rows as readAll gives them, kept from this read for the first page load (PERF-APP-03): the launch read and
         * decoded every row here and dropped it, then read and decoded all of them again for the page. */
        val snap = ArrayList<Pair<String, String>>()
        for (r in d().rows()) {
            if (r.form != 0 && r.form != 1) throw BadFile("a row of form ${r.form}")
            val name = StoreText.utf8(r.key) ?: throw BadFile("a key that is not UTF-8")
            val v = StoreText.Stored(r.form, r.value)
            val decoded = StoreText.decode(v) ?: throw BadFile("a value that is not its form")
            val made = StoreText.sum(r.key, v)
            if (!made.contentEquals(r.sum)) throw BadFile("a row whose sum differs")
            n++
            f = StoreText.xor(f, made)
            val size = (r.key.size + r.value.size).toLong()
            total += size
            idx[name] = Entry(made, size)
            if (name == StoreLangLink.KEY) loadedLang = decoded
            snap.add(name to decoded)
        }
        val metaRows = meta("rows")?.toIntOrNull()
        if (metaRows != n) throw BadFile("$n rows and meta says ${meta("rows") ?: "nothing"}")
        val metaFold = d().metaBlob("fold")
        if (metaFold == null || !metaFold.contentEquals(f)) throw BadFile("the fold differs")
        val r = meta("reached")?.toIntOrNull()
        if (r == null || r !in 0..3) throw BadFile("reached is ${meta("reached") ?: "missing"}")
        rows = n
        fold = f
        bytes = total
        index = idx
        lang = loadedLang
        opening = snap
        val s = d().metaBlob("salt")
        if (s != null && s.size == 16) {
            salt = s
        } else {
            // a file made before the salt was: one is made now, once
            val made = newSalt()
            d().transaction { it.setMetaBlob("salt", made) }
            salt = made
        }
    }

    private fun tryReached(): Int? = try { if (disk == null) null else meta("reached")?.toIntOrNull() } catch (_: Exception) { null }

    /**
     * The rows the open's check read and verified, answered by readAll until the first write or until the page has been
     * given them (`dropOpeningRows`, StoreWriter.view): the launch reads them too, before the page (PERF-APP-03).
     */
    private var opening: List<Pair<String, String>>? = null

    /** Whether the open's rows are still held for readAll (tests). */
    val holdsOpeningRows: Boolean get() = opening != null

    /** The open's rows are let go: the page has them, and a later readAll reads the file. */
    fun dropOpeningRows() { opening = null }

    /** Every row, as the page wrote it, in key order. */
    fun readAll(): List<Pair<String, String>> {
        opening?.let { return it }
        val out = ArrayList<Pair<String, String>>()
        for (r in d().rows()) {
            val k = StoreText.utf8(r.key)
            val v = StoreText.decode(StoreText.Stored(r.form, r.value))
            if (k == null || v == null) throw StoreFailure(StoreFailure.CORRUPT, "a row could not be read back")
            out.add(k to v)
        }
        return out
    }

    /** Whether the file holds money or history ([StoreStages.holdsMoney]). Only the piles, the log and words are kept for it. */
    fun holdsMoney(): Boolean {
        val rows = ArrayList<Pair<String, String>>()
        for (r in d().rows()) {
            val k = StoreText.utf8(r.key) ?: continue
            if (!OldStore.isMoney(k)) continue
            StoreText.decode(StoreText.Stored(r.form, r.value))?.let { rows.add(k to it) }
        }
        return StoreStages.holdsMoney(rows)
    }

    /** The sums by key, for comparing with the old store without the values. */
    fun sums(): Map<String, ByteArray> = index.mapValues { it.value.sum }

    /** Each row's stored length in bytes (key and value), for the report. */
    fun sizes(): Map<String, Long> = index.mapValues { it.value.size }

    /**
     * Writes `changes` (already one per key) and `extra` meta in one
     * transaction and commits. A commit that returns has been forced to the
     * disk (`synchronous=FULL` under WAL). Anything thrown leaves the file and
     * this object as they were.
     */
    fun put(changes: List<Change>, extra: Map<String, String> = emptyMap(), notifyLang: Boolean = true) {
        val disk = disk ?: throw PutError.Sqlite(StoreFailure.MISUSE, "the store is closed")
        // the open's rows are the file's no longer
        opening = null
        class Plan(val key: ByteArray, val value: StoreText.Stored?, val sum: ByteArray?)
        // everything worked out before the transaction, so a refusal changes nothing
        val plan = ArrayList<Plan>()
        var n = rows
        var f = fold
        var total = bytes
        val idx = HashMap(index)
        for (c in changes) {
            val k = StoreText.keyBytes(c.key) ?: throw PutError.Shape("a key with no UTF-8 form")
            if (k.size > KEY_CEILING) throw PutError.Ceiling("a key of ${k.size} bytes")
            if (c.key in NEVER_COPIED) continue
            val old = idx[c.key]
            if (old != null) { n--; f = StoreText.xor(f, old.sum); total -= old.size }
            val value = c.value
            if (value != null) {
                val v = StoreText.encode(value)
                if (v.bytes.size > VALUE_CEILING) throw PutError.Ceiling("a value of ${v.bytes.size} bytes")
                val s = StoreText.sum(k, v)
                val size = (k.size + v.bytes.size).toLong()
                n++; f = StoreText.xor(f, s); total += size
                idx[c.key] = Entry(s, size)
                plan.add(Plan(k, v, s))
            } else {
                idx.remove(c.key)
                if (old != null) plan.add(Plan(k, null, null))
            }
        }
        if (total > STORE_CEILING) throw PutError.Ceiling("a store of $total bytes")
        try {
            disk.transaction { tx ->
                for (p in plan) {
                    if (p.value != null && p.sum != null) tx.putRow(p.key, p.value.form, p.value.bytes, p.sum)
                    else tx.deleteRow(p.key)
                }
                tx.setMeta("rows", n.toString())
                tx.setMetaBlob("fold", f)
                for (name in extra.keys.sorted()) tx.setMeta(name, extra[name])
            }
        } catch (e: StoreFailure) {
            throw PutError.Sqlite(e.code, e.message ?: "")
        }
        rows = n
        fold = f
        bytes = total
        index = idx
        var langChanged = false
        var nextLang = lang
        for (c in changes) {
            if (c.key == StoreLangLink.KEY) {
                langChanged = true
                nextLang = c.value
            }
        }
        if (langChanged) {
            lang = nextLang
            if (notifyLang) StoreLangLink.notify(nextLang)
        }
        noteHint(extra["reached"])
    }

    fun meta(name: String): String? = d().metaText(name)

    /** Meta values alone, in one transaction (no row changes); null removes a name. `rows` and `fold` are never set here. */
    fun setMeta(values: Map<String, String?>) {
        val disk = disk ?: throw PutError.Sqlite(StoreFailure.MISUSE, "the store is closed")
        try {
            disk.transaction { tx ->
                for (name in values.keys.sorted()) {
                    if (name == "rows" || name == "fold") continue
                    tx.setMeta(name, values[name])
                }
            }
        } catch (e: StoreFailure) {
            throw PutError.Sqlite(e.code, e.message ?: "")
        }
        noteHint(values["reached"])
    }

    val reached: Int get() = meta("reached")?.toIntOrNull() ?: 0

    /** After `reached` of 2 or more is committed: the hint beside the file. */
    private fun noteHint(reached: String?) {
        val r = reached?.toIntOrNull() ?: return
        // a stage this build knows, 2 or 3: never one past it, which would stop every later launch as a newer build's
        if (r !in 2..StoreStages.LAST_STAGE) return
        if ((readHint(folder) ?: 0) < r) writeHint(folder, r)
    }

    // the seed's tag

    /** The seed's fingerprint kept in `meta.seedTag` ([StoreSeedTag]). Never the words, never a private key. */
    fun setSeedTag(tag: String) = setMeta(mapOf("seedTag" to tag))

    val seedTag: String? get() = meta("seedTag")

    // the report

    fun addReport(line: String) {
        val names = d().metaNames("report.")
        val last = names.lastOrNull()?.removePrefix("report.")?.toIntOrNull() ?: 0
        val change = HashMap<String, String?>()
        change["report.%08d".format(java.util.Locale.ROOT, last + 1)] = line
        for (old in names.dropLast(maxOf(0, REPORTS_KEPT - 1))) change[old] = null
        setMeta(change)
    }

    fun reports(): List<String> = d().metaNames("report.").mapNotNull { d().metaText(it) }

    /** Folds the log back into the main file: PASSIVE copies what it can, TRUNCATE copies everything and empties the log. */
    fun checkpoint(truncate: Boolean = true) {
        try { d().checkpoint(truncate) } catch (_: Exception) {}
    }

    /** The log's size on disk, in bytes (0 when there is none). */
    fun logBytes(): Long = File(folder, "$FILE_NAME-wal").length()

    /** A pragma's value as the database reads it back (tests). */
    fun pragma(name: String): String? = d().pragma(name)
}
