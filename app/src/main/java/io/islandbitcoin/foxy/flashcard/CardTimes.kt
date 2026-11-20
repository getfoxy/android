package io.islandbitcoin.foxy.flashcard

/**
 * How long the card took to answer each command of a sheet, for a test build's log (Foxy/Flashcard/CardTimes.swift,
 * iOS b19/card-speed, 2026-11-19).
 *
 * For every command carried to the card in a session ([CardLink.send]): its instruction byte and first parameter, the
 * status word the card answered, how long the tag took to answer (from the command handed to the tag to its answer, on
 * the thread that carried it, before the hop to the main thread), and what kind of answer it was: work, a "not yet"
 * (SPEND_ALL_SIGN answered with two bytes, the card's chosen wait) or a "keep holding" (6A98, a held count). Never the
 * command's data or the answer's: a PIN, a key, a secret, a signature or a piece is never here, and neither is any length.
 *
 * Kept only while a session is open, in a test build (a debug build here; iOS: not the App Store's), and handed to the
 * page once when it asks (`cardTimes`). A release build keeps nothing and measures nothing.
 */
class CardTimes {
    enum class Kind(val word: String) { WORK("work"), NOT_YET("not-yet"), HOLD("hold") }

    data class Entry(val ins: Int, val p1: Int, val sw: Int?, val ms: Double, val kind: Kind)

    companion object {
        /** At most this many a session: a set-up and a long payment are under a hundred. */
        const val MOST = 400

        /** What kind of answer `answer` (its data, then the two status bytes) is to `apdu`. */
        fun kind(apdu: ByteArray, answer: ByteArray?): Kind {
            if (answer == null || answer.size < 2) return Kind.WORK
            val sw = ((answer[answer.size - 2].toInt() and 0xff) shl 8) or (answer[answer.size - 1].toInt() and 0xff)
            if (sw == 0x6a98) return Kind.HOLD
            // SPEND_ALL_SIGN (0x24) answered 9000 with two bytes of data: "not yet", the wait the card's holder chose
            if (apdu.size >= 2 && (apdu[1].toInt() and 0xff) == 0x24 && sw == 0x9000 && answer.size == 4) return Kind.NOT_YET
            return Kind.WORK
        }
    }

    private val entries = ArrayList<Entry>()
    val list: List<Entry> get() = entries

    /** How many times the sheet looked for the card again (`cardAgain`) in this session. */
    var looks = 0
        private set

    /** One command carried, with the card's answer (null where it left) and the seconds the tag took. */
    fun note(apdu: ByteArray, answer: ByteArray?, seconds: Double) {
        if (entries.size >= MOST || apdu.size < 4) return
        val b0 = apdu[0].toInt() and 0xff
        val b1 = apdu[1].toInt() and 0xff
        val sw = if (answer != null && answer.size >= 2) {
            ((answer[answer.size - 2].toInt() and 0xff) shl 8) or (answer[answer.size - 1].toInt() and 0xff)
        } else null
        // a SELECT is named by its own first two bytes (00 A4) and its P1
        val ins = if (b0 == 0x00 && b1 == 0xa4) 0xa4 else b1
        val ms = Math.round(maxOf(0.0, seconds) * 10000).toDouble() / 10
        entries.add(Entry(ins, apdu[2].toInt() and 0xff, sw, ms, kind(apdu, answer)))
    }

    fun lookedAgain() {
        looks++
    }

    /** The list as the page reads it: {"looks": n, "c": [[ins, p1, "sw", ms, "kind"], ...]}, sw as four hex digits ("" where the card left). */
    fun json(): String {
        val rows = entries.joinToString(",") { e ->
            val ms = if (e.ms == Math.floor(e.ms)) e.ms.toLong().toString() else e.ms.toString()
            "[${e.ins},${e.p1},\"${e.sw?.let { "%04x".format(it) } ?: ""}\",$ms,\"${e.kind.word}\"]"
        }
        return "{\"c\":[$rows],\"looks\":$looks}"
    }
}
