package io.islandbitcoin.foxy.bridge

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A text the page hands over to be kept outside Foxy (the `exportText` action):
 * the unclaimed tokens a storage-full phone lists before anything is cleared,
 * which can be the only copy of money. The port of Foxy/Bridge/TextExport.swift.
 *
 * Never the clipboard: what is put there can reach other apps and never
 * expires. On Android the person chooses where the file goes in the system's own
 * "save as" screen (the storage access framework, ACTION_CREATE_DOCUMENT), and
 * Foxy writes the text into that one document and nowhere else: no temporary
 * file, no permission, nothing written until the person has chosen.
 */
object TextExport {
    /** The most the page may hand over: far more than every token a full store can hold, and a bound on a page that asks for more. */
    const val MAX_CHARACTERS = 16 * 1024 * 1024

    const val NO_SHEET = "Nothing to show the sheet on."
    const val NOTHING = "Nothing to save."
    const val BUSY = "Something else is already open."
    const val NOT_WRITTEN = "The file could not be written."
    const val SAVED = "saved"
    const val CANCELLED = "cancelled"

    /** The most of the page's label that goes into a file's name, in code points once cut to what a name keeps. */
    const val LABEL_MOST = 64

    /** The file's type, as the person's file app shows it. */
    const val MIME = "text/plain"

    enum class Refusal { EMPTY, TOO_LONG }

    /**
     * Whether a text from the page is one to export: not empty or all white space,
     * and no longer than [MAX_CHARACTERS]. Counted in Unicode code points, which is
     * never fewer than the characters iOS counts, so Android refuses no less.
     */
    fun check(text: String): Refusal? {
        if (text.isBlank()) return Refusal.EMPTY
        if (text.codePointCount(0, text.length) > MAX_CHARACTERS) return Refusal.TOO_LONG
        return null
    }

    /**
     * The file's name, as the person will see it where they put it: what it is and
     * the day (UTC), nothing else (no amount, no mint). The label is cut to letters,
     * marks, numbers and spaces, then to [LABEL_MOST] of them; none left is "export".
     */
    fun fileName(label: String, at: Date): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val kept = StringBuilder()
        var i = 0
        var count = 0
        while (i < label.length && count < LABEL_MOST) {
            val cp = label.codePointAt(i)
            if (cp == ' '.code || Character.isLetterOrDigit(cp) || markOrNumber(cp)) {
                kept.appendCodePoint(cp)
                count++
            }
            i += Character.charCount(cp)
        }
        val name = kept.toString().trim(' ')
        return "Foxy " + name.ifEmpty { "export" } + " " + day.format(at) + ".txt"
    }

    /** The rest of what iOS's `CharacterSet.alphanumerics` holds: marks, and numbers that are not digits. */
    private fun markOrNumber(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
        Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }
}
