package io.islandbitcoin.foxy.webstore

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteMisuseException
import java.io.File

/**
 * The store's file on the platform's own SQLite (`android.database.sqlite`).
 *
 * Three things the platform would do on its own are turned off:
 *  - a file SQLite calls corrupt is never deleted: the default error handler
 *    removes it, so this one does nothing, and the launch sets the file aside;
 *  - no `android_metadata` table is made (`NO_LOCALIZED_COLLATORS`), so a file
 *    holds the store's two tables and nothing else, as on iOS;
 *  - write-ahead logging is never switched on through the platform, which
 *    would open a pool of connections: the store's own pragmas switch it on, on
 *    the one connection, after `locking_mode=EXCLUSIVE`.
 *
 * What "durable" means here: a transaction is committed with
 * `journal_mode=WAL` and `synchronous=FULL`, so `COMMIT` returns only after the
 * log has been written and `fsync`ed. A power cut or a kill after that keeps
 * the commit; one before it loses that transaction whole and nothing before it.
 */
class SqliteDisk private constructor(private val db: SQLiteDatabase) : StoreDisk {

    companion object {
        val OPENER = StoreDisk.Opener { file -> open(file) }

        private val KEEP_THE_FILE = DatabaseErrorHandler { /* never deleted: the launch sets it aside */ }

        fun open(file: File): SqliteDisk = wrap {
            SqliteDisk(
                SQLiteDatabase.openDatabase(
                    file.path, null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                    KEEP_THE_FILE,
                ),
            )
        }

        /** The platform's exceptions as SQLite's result codes. */
        private fun <T> wrap(work: () -> T): T = try {
            work()
        } catch (e: SQLiteFullException) {
            throw StoreFailure(StoreFailure.FULL, e.message ?: "database or disk is full")
        } catch (e: SQLiteDatabaseCorruptException) {
            throw StoreFailure(StoreFailure.CORRUPT, e.message ?: "database disk image is malformed")
        } catch (e: SQLiteDiskIOException) {
            throw StoreFailure(StoreFailure.IOERR, e.message ?: "disk I/O error")
        } catch (e: SQLiteCantOpenDatabaseException) {
            throw StoreFailure(StoreFailure.CANTOPEN, e.message ?: "unable to open database file")
        } catch (e: SQLiteAccessPermException) {
            throw StoreFailure(StoreFailure.CANTOPEN, e.message ?: "access permission denied")
        } catch (e: SQLiteMisuseException) {
            throw StoreFailure(StoreFailure.MISUSE, e.message ?: "misuse")
        } catch (e: SQLiteException) {
            val m = e.message ?: ""
            // "file is not a database" reaches the platform as a plain SQLiteException on some versions
            val code = if (m.contains("not a database", ignoreCase = true) || m.contains("code 26")) StoreFailure.NOTADB
            else if (m.contains("malformed", ignoreCase = true) || m.contains("code 11")) StoreFailure.CORRUPT
            else StoreFailure.ERROR
            throw StoreFailure(code, m)
        }

        private inline fun <T> Cursor.each(row: (Cursor) -> T): List<T> = use { c ->
            val out = ArrayList<T>()
            while (c.moveToNext()) out.add(row(c))
            out
        }
    }

    private fun one(sql: String, args: Array<String>? = null): String? = wrap {
        db.rawQuery(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
    }

    override fun setPragmas(pragmas: List<Pair<String, String>>) {
        // a pragma that answers a row is read through a query (the platform refuses one in execSQL)
        for ((name, value) in pragmas) wrap { db.rawQuery("PRAGMA $name=$value", null).use { it.moveToFirst() } }
    }

    override fun pragma(name: String): String? = one("PRAGMA $name")

    override fun tables(): Set<String> = wrap {
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).each { it.getString(0) }.toSet()
    }

    override fun kvCount(): Long = one("SELECT count(*) FROM kv")?.toLongOrNull() ?: 0

    override fun quickCheck(): List<String> = wrap { db.rawQuery("PRAGMA quick_check", null).each { it.getString(0) ?: "" } }

    override fun rows(): List<StoreDisk.Row> = wrap {
        db.rawQuery("SELECT key, form, value, sum FROM kv ORDER BY key", null).each {
            StoreDisk.Row(it.getBlob(0) ?: ByteArray(0), it.getInt(1), it.getBlob(2) ?: ByteArray(0), it.getBlob(3) ?: ByteArray(0))
        }
    }

    override fun metaText(name: String): String? = one("SELECT value FROM meta WHERE name = ?", arrayOf(name))

    override fun metaBlob(name: String): ByteArray? = wrap {
        db.rawQuery("SELECT value FROM meta WHERE name = ?", arrayOf(name)).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) null
            else if (c.getType(0) == Cursor.FIELD_TYPE_BLOB) c.getBlob(0) else c.getString(0).toByteArray(Charsets.UTF_8)
        }
    }

    override fun metaNames(prefix: String): List<String> = wrap {
        db.rawQuery("SELECT name FROM meta WHERE substr(name, 1, ?) = ? ORDER BY name", arrayOf(prefix.length.toString(), prefix))
            .each { it.getString(0) }
    }

    private val tx = object : StoreDisk.Tx {
        override fun createTables() {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv(key BLOB PRIMARY KEY, form INTEGER NOT NULL, value BLOB NOT NULL, sum BLOB NOT NULL) WITHOUT ROWID")
            db.execSQL("CREATE TABLE meta(name TEXT PRIMARY KEY, value)")
        }

        override fun putRow(key: ByteArray, form: Int, value: ByteArray, sum: ByteArray) {
            db.execSQL("INSERT OR REPLACE INTO kv(key, form, value, sum) VALUES (?, ?, ?, ?)", arrayOf<Any>(key, form.toLong(), value, sum))
        }

        override fun deleteRow(key: ByteArray) {
            db.execSQL("DELETE FROM kv WHERE key = ?", arrayOf<Any>(key))
        }

        override fun setMeta(name: String, value: String?) {
            if (value == null) db.execSQL("DELETE FROM meta WHERE name = ?", arrayOf<Any>(name))
            else db.execSQL("INSERT OR REPLACE INTO meta(name, value) VALUES (?, ?)", arrayOf<Any>(name, value))
        }

        override fun setMetaBlob(name: String, value: ByteArray) {
            db.execSQL("INSERT OR REPLACE INTO meta(name, value) VALUES (?, ?)", arrayOf<Any>(name, value))
        }
    }

    override fun <T> transaction(work: (StoreDisk.Tx) -> T): T = wrap {
        // BEGIN EXCLUSIVE: the one connection holds the file alone anyway
        db.beginTransaction()
        try {
            val out = work(tx)
            db.setTransactionSuccessful()
            out
        } finally {
            db.endTransaction()
        }
    }

    override fun checkpoint(truncate: Boolean) {
        wrap { db.rawQuery("PRAGMA wal_checkpoint(${if (truncate) "TRUNCATE" else "PASSIVE"})", null).use { it.moveToFirst() } }
    }

    override fun close() {
        db.close()
    }
}
