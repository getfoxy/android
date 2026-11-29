package io.islandbitcoin.foxy

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.islandbitcoin.foxy.webstore.NativeStore
import io.islandbitcoin.foxy.webstore.SqliteDisk
import io.islandbitcoin.foxy.webstore.StoreWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The store's file on the phone's own SQLite (webstore/SqliteDisk.kt): the
 * pragmas as SQLite reads them back, the two tables and nothing else, rows
 * across a reopen, the ceiling, the order of a group, a damaged file kept and
 * never deleted, and a kill between commits leaving the first N whole. The
 * rules themselves are proved on the JVM (webstore tests); these prove the
 * platform under them. Every test uses its own folder, never the app's store.
 */
@RunWith(AndroidJUnit4::class)
class SqliteDiskTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "store-test-${System.nanoTime()}").apply { mkdirs() }
    private val folder = File(root, NativeStore.FOLDER_NAME)

    @After
    fun clean() {
        root.deleteRecursively()
    }

    private fun open(f: File = folder): NativeStore = when (val o = NativeStore.open(f, SqliteDisk.OPENER)) {
        is NativeStore.Opened.Good -> o.store
        is NativeStore.Opened.Bad -> error("bad: ${o.why}")
        is NativeStore.Opened.Unreadable -> error("unreadable: ${o.why}")
    }

    private fun put(s: NativeStore, vararg kv: Pair<String, String?>) = s.put(kv.map { NativeStore.Change(it.first, it.second) })

    @Test
    fun aNewFileHasItsPragmasAndOnlyItsTwoTables() {
        val s = open()
        assertTrue(s.madeNow)
        assertEquals("wal", s.pragma("journal_mode")?.lowercase())
        assertEquals("exclusive", s.pragma("locking_mode")?.lowercase())
        assertEquals("2", s.pragma("synchronous"))         // FULL
        assertEquals("0", s.pragma("wal_autocheckpoint"))
        assertEquals("1", s.pragma("secure_delete"))
        put(s, "foxy.a" to "1")
        // the exclusive lock keeps the log's index in memory: no shared-memory file beside the store
        assertFalse(File(folder, "wallet.sqlite-shm").exists())
        s.close()
        val db = SQLiteDatabase.openDatabase(NativeStore.file(folder).path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
        }
        db.close()
        assertEquals(listOf("kv", "meta"), tables)
    }

    @Test
    fun rowsAndEveryKindOfStringSurviveAReopen() {
        val strings = listOf("plain", "é", "🦊", "\uD800", "a\u0000b", "")
        val s = open()
        put(s, *strings.mapIndexed { i, v -> "foxy.k$i" to v }.toTypedArray())
        s.setMeta(mapOf("reached" to "1"))
        s.close()
        val again = open()
        assertEquals(1, again.reached)
        val back = again.readAll().toMap()
        strings.forEachIndexed { i, v -> assertEquals(v, back["foxy.k$i"]) }
        again.close()
    }

    /**
     * The platform sets its own default journal and sync mode as it opens a
     * connection (SQLiteConnection.setJournalFromConfiguration and
     * setSyncModeFromConfiguration), before the store's pragmas run. Over a file
     * that already holds commits in WAL, with its log unfolded, the store's
     * modes must still be the ones in force after the open, and every commit
     * still there.
     */
    @Test
    fun theModesAfterTheOpenAreTheStoresOverAFileWithAnUnfoldedLog() {
        val s = open()
        put(s, "foxy.a" to "1")
        put(s, "foxy.b" to "2")
        assertTrue("the log holds the commits, unfolded", File(folder, "wallet.sqlite-wal").length() > 0)
        s.close()
        val again = open()
        assertEquals("wal", again.pragma("journal_mode")?.lowercase())
        assertEquals("exclusive", again.pragma("locking_mode")?.lowercase())
        assertEquals("2", again.pragma("synchronous"))
        assertEquals("0", again.pragma("wal_autocheckpoint"))
        assertEquals(listOf("foxy.a" to "1", "foxy.b" to "2"), again.readAll())
        put(again, "foxy.c" to "3")
        assertFalse(File(folder, "wallet.sqlite-shm").exists())
        again.close()
        val third = open()
        assertEquals(3, third.readAll().size)
        third.close()
    }

    @Test
    fun aValuePastTheCeilingIsRefusedAndNothingChanges() {
        val s = open()
        put(s, "foxy.a" to "1")
        try {
            put(s, "foxy.a" to "2", "foxy.big" to "x".repeat(NativeStore.VALUE_CEILING + 1))
            fail("taken")
        } catch (e: NativeStore.PutError.Ceiling) {
            assertTrue(e.isBroken)
        }
        assertEquals(listOf("foxy.a" to "1"), s.readAll())
        s.close()
    }

    @Test
    fun aGroupIsCommittedInOrderWithTheLastValueOfEachKey() {
        val s = open()
        val w = StoreWriter(s)
        w.put(StoreWriter.Batch(1, 1, listOf(listOf("foxy.a", "1"), listOf("foxy.b", "1"))))
        w.put(StoreWriter.Batch(1, 2, listOf(listOf("foxy.a", "2"), listOf("foxy.b", null))))
        w.settle()
        var rows: List<Pair<String, String>> = emptyList()
        w.onThread { rows = it.readAll(); it.close() }
        w.settle()
        w.shutdown()
        assertEquals(listOf("foxy.a" to "2"), rows)
    }

    @Test
    fun aDamagedFileIsKeptAndSetAsideNeverDeleted() {
        val s = open()
        put(s, "foxy.a" to "1")
        s.checkpoint(true)
        s.close()
        // the page after the header written over: SQLite calls it damaged or not a database; the platform must not delete it
        val f = NativeStore.file(folder)
        val bytes = f.readBytes()
        for (i in 100 until minOf(bytes.size, 4096)) bytes[i] = 0x5A
        f.writeBytes(bytes)
        val o = NativeStore.open(folder, SqliteDisk.OPENER)
        assertTrue("$o", o is NativeStore.Opened.Bad)
        assertTrue("the platform kept the file", f.exists())
        val to = NativeStore.setAside(folder)
        assertTrue(to.exists())
        assertTrue(open().madeNow)
    }

    /**
     * A kill between commits, as iOS makes it: the store's files copied while
     * the connection is still open (the log's index only in memory), then the
     * copy opened. It holds exactly the first N commits, whole.
     */
    @Test
    fun aKillBetweenCommitsLeavesTheFirstNWhole() {
        val s = open()
        val images = ArrayList<File>()
        for (n in 1..12) {
            put(s, "foxy.last" to "$n", "foxy.n$n" to "x".repeat(2_000))
            if (n % 3 == 0) {
                val image = File(root, "image-$n").apply { mkdirs() }
                for (side in listOf("", "-wal")) {
                    val from = File(folder, NativeStore.FILE_NAME + side)
                    if (from.exists()) from.copyTo(File(image, NativeStore.FILE_NAME + side))
                }
                images.add(image)
            }
        }
        s.close()
        for (image in images) {
            val n = image.name.removePrefix("image-").toInt()
            val c = open(image)
            val rows = c.readAll().toMap()
            assertEquals("$n", rows["foxy.last"])
            for (i in 1..12) assertEquals("image $n, row $i", i <= n, rows.containsKey("foxy.n$i"))
            c.close()
        }
    }
}
