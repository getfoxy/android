package io.islandbitcoin.foxy.webstore

/**
 * What the page is given at launch (Foxy/WebStore/StoreStages.swift, StoreScript).
 *
 * `.store.js`: `window.__foxyStore = {mode, gen, cap, offered, stalled, report, data}`,
 * pure ASCII with every other code unit escaped, so a lone surrogate reaches
 * the page as the code unit it was. Made in memory, never a file. And the
 * document-start script `window.__foxyStoreMode = {mode, gen}`, which does not
 * depend on `.store.js` arriving.
 */
object StoreScript {

    const val MODE_SCRIPT_PREFIX = "window.__foxyStoreMode="

    /** The path the page asks for, under its own origin. */
    const val PATH = "/.store.js"

    private const val HEX = "0123456789abcdef"

    /**
     * A byte buffer of the size asked for. `make` counts the script's bytes first (`literalSize`) and asks for exactly
     * that, so the script is written once into one array and handed over as it is (PERF-APP-03, FOXY-MED-80): it was
     * a buffer grown to six bytes for every character of the longest value, doubled, and copied again at the end, six
     * or seven times a large store's size at once, at every launch.
     */
    private class Out(capacity: Int) {
        var b = ByteArray(maxOf(capacity, 0))
        var n = 0
        fun ensure(more: Int) { if (n + more > b.size) { grown++; b = b.copyOf(maxOf(b.size + b.size / 2, n + more)) } }
        fun byte(x: Int) { ensure(1); b[n++] = x.toByte() }
        fun ascii(s: String) { ensure(s.length); for (c in s) b[n++] = c.code.toByte() }
        fun bytes(): ByteArray = if (n == b.size) b else b.copyOf(n)
    }

    /** Times a buffer had to grow past what was asked for it (tests: `make` never grows one). */
    @Volatile internal var grown = 0

    private fun plain(c: Int): Boolean = c in 0x20..0x7E && c != 0x22 && c != 0x5C && c != 0x3C && c != 0x3E && c != 0x26

    /** The bytes `append` writes for `s`, quotes included. */
    fun literalSize(s: String): Int {
        var n = 2
        for (ch in s) {
            val c = ch.code
            n += when {
                plain(c) -> 1
                c == 0x22 || c == 0x5C || c == 0x0A || c == 0x0D || c == 0x09 -> 2
                else -> 6
            }
        }
        return n
    }

    /** A JSON string literal of these exact code units, in ASCII: `<`, `>` and `&` escaped too, so no part of it can close a tag. */
    fun jsonString(s: String): String {
        val o = Out(literalSize(s))
        append(s, o)
        return String(o.bytes(), Charsets.US_ASCII)
    }

    private fun append(s: String, o: Out, size: Int = literalSize(s)) {
        o.ensure(size)
        val b = o.b
        var j = o.n
        b[j++] = 0x22
        for (ch in s) {
            val c = ch.code
            if (plain(c)) {
                b[j++] = c.toByte()
                continue
            }
            when (c) {
                0x22 -> { b[j++] = 0x5C; b[j++] = 0x22 }
                0x5C -> { b[j++] = 0x5C; b[j++] = 0x5C }
                0x0A -> { b[j++] = 0x5C; b[j++] = 0x6E }
                0x0D -> { b[j++] = 0x5C; b[j++] = 0x72 }
                0x09 -> { b[j++] = 0x5C; b[j++] = 0x74 }
                else -> {
                    b[j++] = 0x5C; b[j++] = 0x75
                    b[j++] = HEX[(c shr 12) and 0xF].code.toByte(); b[j++] = HEX[(c shr 8) and 0xF].code.toByte()
                    b[j++] = HEX[(c shr 4) and 0xF].code.toByte(); b[j++] = HEX[c and 0xF].code.toByte()
                }
            }
        }
        b[j++] = 0x22
        o.n = j
    }

    /** The `cap` a mode answers (`storeCap`), in bytes as the page counts them. */
    fun cap(mode: Int): Long = if (mode >= 3) 32L * 1024 * 1024 else Math.round(4.5 * 1024 * 1024)

    /**
     * `stalled`: the store could not save when the page asked for it (modes 2 and 3), so a page loaded during a
     * stall starts knowing it. `data` is null in mode 1, which is given no rows.
     */
    fun make(mode: Int, gen: Int, offered: Boolean, report: List<String>, data: List<Pair<String, String>>?, stalled: Boolean = false): ByteArray {
        val head = "window.__foxyStore={\"mode\":$mode,\"gen\":$gen,\"cap\":${cap(mode)},\"offered\":$offered,\"stalled\":${stalled && mode >= 2},\"report\":["
        // the exact size first: one array, written once (`Out`)
        var size = head.length.toLong() + 1 + 3
        report.forEachIndexed { i, line -> size += literalSize(line) + if (i > 0) 1 else 0 }
        if (data != null) {
            size += ",\"data\":[".length + 1
            data.forEachIndexed { i, (k, v) -> size += literalSize(k) + literalSize(v) + 3 + if (i > 0) 1 else 0 }
        }
        val o = Out(minOf(size, Int.MAX_VALUE.toLong() - 8).toInt())
        o.ascii(head)
        report.forEachIndexed { i, line ->
            if (i > 0) o.byte(0x2C)
            append(line, o, 0)
        }
        o.byte(0x5D)
        if (data != null) {
            o.ascii(",\"data\":[")
            data.forEachIndexed { i, (k, v) ->
                if (i > 0) o.byte(0x2C)
                o.byte(0x5B)
                append(k, o, 0)
                o.byte(0x2C)
                append(v, o, 0)
                o.byte(0x5D)
            }
            o.byte(0x5D)
        }
        o.ascii("};\n")
        return o.bytes()
    }

    /** The document-start script: the mode and the page's `gen`. */
    fun modeScript(mode: Int, gen: Int): String = "$MODE_SCRIPT_PREFIX{\"mode\":$mode,\"gen\":$gen};"
}

/**
 * `.store.js` is armed once for each load of the main page, answered once,
 * and refused until armed again (Foxy/WebStore/WebSchemeHandler.swift): a
 * second request in one load, or one from a load with no store, gets nothing.
 */
class StoreScriptDoor {
    private var maker: (((ByteArray?) -> Unit) -> Unit)? = null

    @Synchronized
    fun arm(make: ((ByteArray?) -> Unit) -> Unit) { maker = make }

    /** A load with no store (the session runs without the file): nothing an earlier launch armed is served. */
    @Synchronized
    fun disarm() { maker = null }

    @get:Synchronized
    val armed: Boolean get() = maker != null

    /** The maker for this request, or null when refused. Taking it disarms the door. */
    @Synchronized
    fun take(): (((ByteArray?) -> Unit) -> Unit)? = maker.also { maker = null }
}
