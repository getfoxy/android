package io.islandbitcoin.foxy.webstore

import java.io.File

/**
 * The few things the store asks of its database, and nothing of its rules.
 *
 * Every rule (the checks at open, the batch, the counts, the sums, the caps,
 * the stages, the launch) is in plain Kotlin above this interface, so the JVM
 * suite proves it against a stand-in; [SqliteDisk] is the real file, on the
 * platform's own `android.database.sqlite`, proved by the instrumented tests.
 *
 * The shapes, as on iOS:
 *
 *     kv(key BLOB PRIMARY KEY, form INTEGER NOT NULL, value BLOB NOT NULL, sum BLOB NOT NULL) WITHOUT ROWID
 *     meta(name TEXT PRIMARY KEY, value)
 *
 * Every call throws [StoreFailure] when the database refuses.
 */
interface StoreDisk {
    /** The pragmas, set in this order. */
    fun setPragmas(pragmas: List<Pair<String, String>>)

    /** A pragma's value as the database reads it back. */
    fun pragma(name: String): String?

    /** The names of every table in the file. */
    fun tables(): Set<String>

    /** The rows of `kv`, however many, when `meta` is missing (a file with rows and no meta is bad). */
    fun kvCount(): Long

    /** `PRAGMA quick_check`'s lines: `["ok"]` for a whole file. */
    fun quickCheck(): List<String>

    /** Every row of `kv`, in the order of the key's bytes. */
    fun rows(): List<Row>

    fun metaText(name: String): String?
    fun metaBlob(name: String): ByteArray?

    /** The names in `meta` that start with this, in order. */
    fun metaNames(prefix: String): List<String>

    /** One transaction (`BEGIN IMMEDIATE` or stronger): committed when `work` returns, rolled back when it throws. */
    fun <T> transaction(work: (Tx) -> T): T

    /** `PRAGMA wal_checkpoint(PASSIVE)` or `(TRUNCATE)`. */
    fun checkpoint(truncate: Boolean)

    fun close()

    class Row(val key: ByteArray, val form: Int, val value: ByteArray, val sum: ByteArray)

    interface Tx {
        /** Makes `kv` (if not there) and `meta`. */
        fun createTables()
        fun putRow(key: ByteArray, form: Int, value: ByteArray, sum: ByteArray)
        fun deleteRow(key: ByteArray)
        /** A text value, or null to remove the name. */
        fun setMeta(name: String, value: String?)
        fun setMetaBlob(name: String, value: ByteArray)
    }

    /** Opens (and so makes) the database at this path. */
    fun interface Opener {
        fun open(file: File): StoreDisk
    }
}

/** The database refused: its result code (the primary code in the low byte) and its words. */
class StoreFailure(val code: Int, message: String) : Exception("$message (SQLite $code)") {
    /** The file itself is damaged or is not a database. */
    val isDamage: Boolean get() = (code and 0xFF).let { it == CORRUPT || it == NOTADB }

    /** The disk is full. */
    val isFull: Boolean get() = (code and 0xFF) == FULL

    companion object {
        const val ERROR = 1
        const val IOERR = 10
        const val CORRUPT = 11
        const val FULL = 13
        const val CANTOPEN = 14
        const val MISUSE = 21
        const val NOTADB = 26
    }
}
