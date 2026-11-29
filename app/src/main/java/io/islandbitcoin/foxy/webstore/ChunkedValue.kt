package io.islandbitcoin.foxy.webstore

/**
 * How [SqliteDisk] reads a value too long for one CursorWindow (audit 2026-11-23, AND-C1).
 *
 * Android copies each row a query answers into a CursorWindow of 2 MiB; a row that does not
 * fit throws `SQLiteBlobTooBigException`, which the store reads as a file it cannot open, at
 * every launch. Writes never meet the window, and the store's limits allow values far longer
 * (the page's 10 MiB, NativeStore's 24 MiB). So a value over [INLINE] bytes is not read with
 * its row: its length is, and the value is read after in pieces of [CHUNK] bytes, each its own
 * one-column row (`substr` on a BLOB counts bytes, from 1). iOS reads with sqlite3 directly and
 * has no window.
 */
object ChunkedValue {
    /** A value of this many bytes or fewer comes with its row: with the key and the sum, well under the window. */
    const val INLINE = 1 shl 20

    /** Each piece of a longer value. */
    const val CHUNK = 1 shl 20

    /** Whether a value of [length] bytes is read with its row. */
    fun inline(length: Long): Boolean = length <= INLINE

    /**
     * A value of [length] bytes, from [piece] (its 1-based start and how many bytes): pieces of [chunk]
     * bytes, in order. A piece that comes back another length than asked (the row changed or went
     * between the reads) is a store that cannot be read as it stands.
     */
    fun read(length: Long, chunk: Int = CHUNK, piece: (start: Long, count: Int) -> ByteArray?): ByteArray {
        /* no write makes a value past VALUE_CEILING: a longer one is a damaged file, not 2 GiB to allocate (RT-AND2), and said
         * as damage (CORRUPT), so the launch offers the damaged-store path rather than waiting on it for good (FOXY-MED-73) */
        if (length < 0 || length > NativeStore.VALUE_CEILING) throw StoreFailure(StoreFailure.CORRUPT, "a value of $length bytes")
        val out = ByteArray(length.toInt())
        var at = 0L
        while (at < length) {
            val count = minOf(chunk.toLong(), length - at).toInt()
            val got = piece(at + 1, count) ?: throw StoreFailure(StoreFailure.ERROR, "a value went while it was read")
            if (got.size != count) throw StoreFailure(StoreFailure.ERROR, "a value changed while it was read")
            got.copyInto(out, at.toInt())
            at += count
        }
        return out
    }

    /** A key as an SQL blob literal (`X'…'`): hex digits only, so nothing in it is read as SQL. */
    fun literal(key: ByteArray): String {
        val digits = "0123456789ABCDEF"
        val sb = StringBuilder(key.size * 2 + 3).append("X'")
        for (b in key) {
            val v = b.toInt() and 0xff
            sb.append(digits[v ushr 4]).append(digits[v and 15])
        }
        return sb.append('\'').toString()
    }
}
