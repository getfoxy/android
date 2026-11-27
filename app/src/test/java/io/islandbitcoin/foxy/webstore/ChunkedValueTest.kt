package io.islandbitcoin.foxy.webstore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Audit 2026-11-23, AND-C1: a value over about 2 MiB was written fine, and the next launch could not
 * read the store (Android's CursorWindow), for good. SqliteDisk now reads a value over 1 MiB in pieces
 * of 1 MiB with `substr`, each its own row. The piecing is checked here against what SQLite's substr on
 * a BLOB answers (1-based, bytes); the instrumented SqliteDiskTest and the validation's AuditC1Test run
 * the real file.
 */
class ChunkedValueTest {
    /** SQLite's substr(X, start, count) on a BLOB: 1-based, cut at the end. */
    private fun substr(v: ByteArray, start: Long, count: Int): ByteArray {
        val from = (start - 1).toInt().coerceIn(0, v.size)
        return v.copyOfRange(from, minOf(v.size, from + count))
    }

    @Test
    fun aValueIsPutBackWholeAtEveryLengthAroundTheChunk() {
        val chunk = 16
        for (n in listOf(0, 1, 15, 16, 17, 31, 32, 33, 100)) {
            val v = ByteArray(n) { (it * 7 + 3).toByte() }
            val asked = ArrayList<Pair<Long, Int>>()
            val got = ChunkedValue.read(n.toLong(), chunk) { s, c ->
                asked.add(s to c)
                substr(v, s, c)
            }
            assertArrayEquals("$n bytes", v, got)
            assertEquals("$n bytes: pieces", (n + chunk - 1) / chunk, asked.size)
            assertTrue("no piece longer than the chunk", asked.all { it.second in 1..chunk })
        }
    }

    @Test
    fun aValueOfTenMiBIsReadInPiecesNoneOverOneMiB() {
        val n = 10 * 1024 * 1024 + 5
        val v = ByteArray(n) { it.toByte() }
        var most = 0
        val got = ChunkedValue.read(n.toLong()) { s, c ->
            most = maxOf(most, c)
            substr(v, s, c)
        }
        assertArrayEquals(v, got)
        assertEquals(ChunkedValue.CHUNK, most)
        assertTrue(ChunkedValue.inline(ChunkedValue.INLINE.toLong()))
        assertFalse(ChunkedValue.inline(ChunkedValue.INLINE + 1L))
        assertTrue("with its key and sum, a row read whole fits the 2 MiB window", ChunkedValue.INLINE + 4096 < 2 * 1024 * 1024)
    }

    @Test
    fun aValueThatChangedOrWentBetweenTheReadsIsNotTakenAsWhole() {
        for (answer in listOf<ByteArray?>(null, ByteArray(3))) {
            try {
                ChunkedValue.read(40, 16) { _, c -> if (c == 16) ByteArray(16) else answer }
                fail("a short or missing piece was taken")
            } catch (e: StoreFailure) {
                assertEquals(StoreFailure.ERROR, e.code)
            }
        }
    }

    /** RT-AND2: a row longer than any write could make is a damaged file, refused before 2 GiB is asked for. */
    @Test
    fun aLengthPastTheValueCeilingIsADamagedFileNotAnAllocation() {
        var asked = 0
        try {
            ChunkedValue.read(NativeStore.VALUE_CEILING + 1L) { _, c -> asked++; ByteArray(c) }
            fail("taken")
        } catch (e: StoreFailure) {
            // CORRUPT, so the launch reads the file as damaged (START EMPTY offered), not as one to wait for (FOXY-MED-73)
            assertEquals(StoreFailure.CORRUPT, e.code)
            assertTrue(e.isDamage)
        }
        try {
            ChunkedValue.read(-1L) { _, c -> ByteArray(c) }
            fail("taken")
        } catch (e: StoreFailure) {
            assertTrue(e.isDamage)
        }
        assertEquals("no piece asked for", 0, asked)
    }

    @Test
    fun aKeyIsAHexLiteralAndNothingElse() {
        assertEquals("X''", ChunkedValue.literal(ByteArray(0)))
        assertEquals("X'00FF27'", ChunkedValue.literal(byteArrayOf(0, -1, 0x27)))
    }

    /** SqliteDisk reads the length first, the value with its row only when it is short, and the rest by key in pieces. */
    @Test
    fun theDiskReadsLongValuesInPieces() {
        val disk = File("src/main/java/io/islandbitcoin/foxy/webstore/SqliteDisk.kt").readText()
        val rows = disk.substringAfter("override fun rows()").substringBefore("override fun metaText")
        assertTrue("length first", "length(CAST(value AS BLOB))" in rows)
        assertTrue("the value with its row only when short", "CASE WHEN length(CAST(value AS BLOB)) <= \${ChunkedValue.INLINE} THEN value END" in rows)
        assertTrue("the rest in pieces", "ChunkedValue.read(length)" in rows && "substr(CAST(value AS BLOB), \$start, \$count)" in rows)
        assertFalse("never the whole table's values in one query", "SELECT key, form, value, sum FROM kv" in rows)
        val meta = disk.substringAfter("override fun metaBlob").substringBefore("override fun metaNames")
        assertTrue("a long meta value in pieces too", "ChunkedValue.read(length)" in meta)
    }
}
