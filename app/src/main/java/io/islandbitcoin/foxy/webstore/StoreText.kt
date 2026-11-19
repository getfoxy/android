package io.islandbitcoin.foxy.webstore

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * The page's strings, kept exactly (Foxy/WebStore/NativeStore.swift, "Strings, exactly").
 *
 * A Kotlin String is a run of UTF-16 code units, as a JavaScript string is, so
 * nothing here is repaired on the way: a value is stored as UTF-8 (`form 0`)
 * when every surrogate in it is half of a pair, and otherwise as its code units,
 * UTF-16 little-endian (`form 1`), so the page gets back exactly what it wrote.
 * Java's own UTF-8 encoder would put `?` in place of a lone surrogate, so the
 * encoding is written out here.
 */
object StoreText {

    /** A value as it is written: its form and its bytes. */
    class Stored(val form: Int, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is Stored && other.form == form && other.bytes.contentEquals(bytes)
        override fun hashCode(): Int = form * 31 + bytes.contentHashCode()
    }

    val ZERO_FOLD: ByteArray get() = ByteArray(8)

    /** Whether every surrogate in the string is half of a pair. */
    fun wellFormed(s: String): Boolean {
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            if (!Character.isSurrogate(c)) { i++; continue }
            if (!Character.isHighSurrogate(c) || i + 1 >= n || !Character.isLowSurrogate(s[i + 1])) return false
            i += 2
        }
        return true
    }

    /** UTF-8 when every surrogate is paired, else the code units as UTF-16LE. */
    fun encode(s: String): Stored {
        val n = s.length
        if (n == 0) return Stored(0, ByteArray(0))
        val o = ByteArray(n * 3)
        var i = 0
        var j = 0
        while (i < n) {
            val c = s[i].code
            if (c < 0x80) { o[j++] = c.toByte(); i++; continue }
            if (c < 0x800) {
                o[j++] = (0xC0 or (c shr 6)).toByte(); o[j++] = (0x80 or (c and 0x3F)).toByte(); i++; continue
            }
            if (c in 0xD800..0xDFFF) {
                if (c > 0xDBFF || i + 1 >= n) return utf16(s)
                val d = s[i + 1].code
                if (d !in 0xDC00..0xDFFF) return utf16(s)
                val p = 0x10000 + ((c - 0xD800) shl 10) + (d - 0xDC00)
                o[j++] = (0xF0 or (p shr 18)).toByte(); o[j++] = (0x80 or ((p shr 12) and 0x3F)).toByte()
                o[j++] = (0x80 or ((p shr 6) and 0x3F)).toByte(); o[j++] = (0x80 or (p and 0x3F)).toByte()
                i += 2
                continue
            }
            o[j++] = (0xE0 or (c shr 12)).toByte(); o[j++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
            o[j++] = (0x80 or (c and 0x3F)).toByte()
            i++
        }
        return Stored(0, o.copyOf(j))
    }

    private fun utf16(s: String): Stored {
        val b = ByteArray(s.length * 2)
        for (i in s.indices) {
            val u = s[i].code
            b[2 * i] = (u and 0xFF).toByte()
            b[2 * i + 1] = (u shr 8).toByte()
        }
        return Stored(1, b)
    }

    /** UTF-8 read strictly: bytes that are not UTF-8 are refused, never replaced (a NUL is kept). */
    fun utf8(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** The string a stored value was, or null when the bytes cannot be one (a damaged row). */
    fun decode(v: Stored): String? = when (v.form) {
        0 -> utf8(v.bytes)
        1 -> if (v.bytes.size % 2 != 0) null else {
            val chars = CharArray(v.bytes.size / 2) { i ->
                ((v.bytes[2 * i].toInt() and 0xFF) or ((v.bytes[2 * i + 1].toInt() and 0xFF) shl 8)).toChar()
            }
            String(chars)
        }
        else -> null
    }

    /** A key's bytes, or null for a key that is not well-formed text (such a batch is refused whole). */
    fun keyBytes(k: String): ByteArray? = if (!wellFormed(k)) null else k.toByteArray(Charsets.UTF_8)

    /** The first 8 bytes of SHA-256 over `key ‖ 0x00 ‖ form ‖ value`. */
    fun sum(key: ByteArray, v: Stored): ByteArray {
        val h = MessageDigest.getInstance("SHA-256")
        h.update(key)
        h.update(byteArrayOf(0, v.form.toByte()))
        h.update(v.bytes)
        return h.digest().copyOf(8)
    }

    fun xor(a: ByteArray, b: ByteArray): ByteArray = ByteArray(minOf(a.size, b.size)) { (a[it].toInt() xor b[it].toInt()).toByte() }

    /**
     * As the page counts a string against its quota (foxy-store.js `counted`):
     * one byte a character when every character is at or below U+00FF, else two.
     */
    fun counted(s: String): Long {
        for (c in s) if (c.code > 0xFF) return s.length * 2L
        return s.length.toLong()
    }

    fun hex(b: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(b.size * 2)
        for (x in b) { out.append(digits[(x.toInt() shr 4) and 0xF]); out.append(digits[x.toInt() and 0xF]) }
        return out.toString()
    }
}
