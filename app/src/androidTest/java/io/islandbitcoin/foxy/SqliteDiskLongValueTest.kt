package io.islandbitcoin.foxy

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.islandbitcoin.foxy.webstore.NativeStore
import io.islandbitcoin.foxy.webstore.SqliteDisk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Audit 2026-11-23, AND-C1 (the validation's AuditC1Test, turned round): a value the store takes is one
 * the next open reads, whatever its length up to the page's 10 MiB. Before, any value over Android's
 * 2 MiB CursorWindow made the file Unreadable at every launch.
 */
@RunWith(AndroidJUnit4::class)
class SqliteDiskLongValueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "long-value-${System.nanoTime()}").apply { mkdirs() }
    private val folder = File(root, NativeStore.FOLDER_NAME)

    @After fun clean() { root.deleteRecursively() }

    private fun writeThenOpen(size: Int, wide: Boolean) {
        val f = File(folder, "s$size$wide").apply { mkdirs() }
        val s = (NativeStore.open(f, SqliteDisk.OPENER) as NativeStore.Opened.Good).store
        val v = if (wide) "ā".repeat(size / 2) else "x".repeat(size)
        s.put(listOf(NativeStore.Change("foxy.cashu.proofs", v), NativeStore.Change("foxy.small", "1")))
        s.close()
        val o = NativeStore.open(f, SqliteDisk.OPENER)
        assertTrue("$size chars wide=$wide: $o", o is NativeStore.Opened.Good)
        val store = (o as NativeStore.Opened.Good).store
        val all = store.readAll().toMap()
        store.close()
        assertEquals("$size chars wide=$wide read back whole", v, all["foxy.cashu.proofs"])
        assertEquals("1", all["foxy.small"])
    }

    @Test
    fun valuesAroundTheWindowAndPastIt() {
        writeThenOpen(1_900_000, false)
        writeThenOpen(2_200_000, false)
        writeThenOpen(2_200_000, true)
        writeThenOpen(10 * 1024 * 1024, false)
    }
}
