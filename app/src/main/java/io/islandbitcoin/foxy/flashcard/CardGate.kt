package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.bridge.Json
import java.text.BreakIterator

/**
 * What the page may say to a card, decided before a byte is sent: a port of
 * Foxy/Flashcard/CardGate.swift (getfoxy/iOS 8df0bb1).
 *
 * The page builds the commands (build/wallet/08a-flashcard.js) and the phone
 * carries them. A phone that carried anything it was handed would let a page
 * that had been got at talk to whatever was held to it: a bank card, a
 * passport, a door key. So the phone reads each command first, and carries two
 * kinds only: the one that chooses a card's applet, by its full name, and the
 * applet's own instructions, and those not until the applet has answered that
 * it was chosen. Android has no list of applet names in the manifest that
 * narrows which cards the app is handed (iOS's Info.plist does): this gate is
 * the only one.
 *
 * One name is chosen: the Cashu Card's applet ([CASHU_APPLET]), as iOS chooses it from
 * Build 27 on (CardGate.swift at ca41d6c9), and only a card that says it is 02 03 or
 * later ([chosen]) is carried more than the choosing. Foxy's own 1.x applet is not
 * chosen any more: only Cashu Card 2.3 is spoken to.
 *
 * Nothing here touches NFC, so the JVM tests hold it to its rules (CardGateTest).
 */
object CardGate {
    /**
     * The applet on a Cashu Card (applet/build.xml in https://github.com/cashucard/cashucard):
     * F0, "CASHUCARD" and 01. Its package's ten bytes also begin the names of the card's
     * opener and its tag, so it is chosen by this whole name and by nothing shorter.
     */
    val CASHU_APPLET: ByteArray = byteArrayOf(0xF0.toByte(), 0x43, 0x41, 0x53, 0x48, 0x55, 0x43, 0x41, 0x52, 0x44, 0x01)

    /** The applets a SELECT may name, whole: the Cashu Card's alone. */
    val APPLETS: List<ByteArray> = listOf(CASHU_APPLET)

    /**
     * The least minor a card of major 02 may say on being chosen: 02 03, the first that finishes its own change.
     * A later minor adds to the commands and takes none away, so any is read.
     */
    const val LEAST_MINOR: Int = 0x03

    /**
     * Software 3.0 (the card program's D205): major 03, and a reader takes every minor of it. Its instructions are
     * 2.3's: no command is added that this app sends, and none is taken away (CardGate.swift at iOS 34c5ee64).
     */
    const val MAJOR_THREE: Int = 0x03

    /** The applet's class byte. */
    const val APPLET_CLASS: Int = 0xB0

    /**
     * The instructions a phone uses with a card of 2.3 or 3.0 (the same thirty-six: 3.0 changed answers, not
     * instructions), and no others the applet has:
     * thirty-six, CardGate.swift's at ca41d6c9 (Build 27) byte for byte. Those the applet
     * has and the page does not send stay out, so the phone will not carry them for a
     * page that had been got at: the count of proofs (12), the record a reader keeps to
     * settle a payment (1B), locking a card for good (50), switching its tag (52) and
     * sealing its certificate (54). 20 is no command of 2.3's. The keys of one date's
     * pieces (1D) are asked under the PIN or the owner's grant; the inbox (1E) is carried
     * for the pickup of money sent to a card.
     */
    val INSTRUCTIONS: Set<Int> = setOf(
        0x01, 0x10, 0x11, 0x13, 0x14, 0x15, 0x16, 0x17, // what it is, its key, what it holds, proof it is the card, its record, which pieces it holds
        0x18, // the card's own log (it gives it to its owner, or under its PIN)
        0x19, // the openings of the change the card made for itself, to finish its pieces
        0x1A, // the mint's proof the card keeps with an unspent piece; and 30 with P1 = 1 writes a piece with it
        0x1C, // the card's certificate, read: who made it
        0x1D, // the card's keys for one date, which a load's pieces are locked to (under the PIN or the owner's grant)
        0x1E, // the card's inbox: money sent to the card, picked up
        0x22, 0x23, 0x24, 0x25, // one signature for a payment: its pieces, its outputs, the signature, and the last one again
        0x26, // one output of a payment's change, which the card makes for itself
        0x27, // one opening of that change made into its piece on the card, under the mint's answer for it
        0x30, 0x31, 0x32, // write a piece, free used places, its record
        0x33, // the holder's limits under the PIN, on a card with no owner
        0x34, // set the card's limits (the owner's proof, no PIN)
        0x36, // show the card a Bitcoin block header: its clock is the time in the newest it has taken
        0x37, // tell the card this phone's own time, a note it keeps for the tap and trusts for nothing
        0x38, // teach the card a keyset's keys, or show it the key an opening of its change is bound to
        0x40, 0x41, 0x42, // its PIN: check, set, change
        0x43, // give it its owner key, or change it
        0x44, // a nonce to answer with the owner's proof
        0x45, // the owner's grant, in this tap
        0x51, // reset the card to what it was in its packet, under the owner's proof; or (P1 = 1) give up one opening of its change
        0x53, // the card's clock let roll again: a newer block header, under the owner's proof or (no owner) the PIN
        0x1F, // 3.3: the printed code's keys; its viewing key once, sealed; one note's secret under the PIN
        0x28, 0x29, 0x2A, 0x2B, // 3.3: a pickup from the printed code (or a waiting payment checked): begun, its pieces, the card's outputs, signed
        0x2C, // 3.3: the pickup owed, its rows and the card's ring of pickups
    )

    /** A short command at its longest: four of header, a length, 255 of data and the length expected back. */
    const val LONGEST: Int = 4 + 1 + 255 + 1

    /** What a command is: the choosing of the applet, or one of its instructions. */
    sealed class Command {
        object Select : Command() {
            override fun toString() = "Select"
        }

        data class Applet(val ins: Int) : Command()
    }

    /** Hex from the page, as bytes: whole bytes, hex and nothing else, and no longer than a command can be. */
    fun bytes(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0 || hex.length > LONGEST * 2) return null
        val out = ByteArray(hex.length / 2)
        var high = 0
        for ((i, c) in hex.withIndex()) {
            val v = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> return null
            }
            if (i % 2 == 0) high = v else out[i / 2] = ((high shl 4) or v).toByte()
        }
        return out
    }

    private val DIGITS = "0123456789abcdef".toCharArray()

    fun hex(data: ByteArray): String {
        val out = CharArray(data.size * 2)
        for ((i, b) in data.withIndex()) {
            val v = b.toInt() and 0xFF
            out[i * 2] = DIGITS[v ushr 4]
            out[i * 2 + 1] = DIGITS[v and 15]
        }
        return String(out)
    }

    /**
     * What this command is, or null when it is not one this app sends.
     *
     * It must be a well-formed short command first: a header alone, a header
     * and the length expected back, or a header, a length, that many bytes and
     * perhaps the length expected back. A command whose length byte does not
     * match what follows it is read differently by different cards.
     */
    fun read(apdu: ByteArray): Command? {
        if (apdu.size < 4 || apdu.size > LONGEST) return null
        val after = apdu.size - 4
        var data = ByteArray(0)
        if (after > 1) {
            val lc = apdu[4].toInt() and 0xFF
            if (lc <= 0 || !(after == 1 + lc || after == 2 + lc)) return null
            data = apdu.copyOfRange(5, 5 + lc)
        }
        val cla = apdu[0].toInt() and 0xFF
        val ins = apdu[1].toInt() and 0xFF
        if (cla == 0x00 && ins == 0xA4) {
            if ((apdu[2].toInt() and 0xFF) != 0x04 || (apdu[3].toInt() and 0xFF) != 0x00 || APPLETS.none { data.contentEquals(it) }) return null
            return Command.Select
        }
        if (cla != APPLET_CLASS || ins !in INSTRUCTIONS) return null
        return Command.Applet(ins)
    }

    /**
     * Whether the card's answer to the choosing says it is a card this phone speaks to: two bytes, 02 and a minor of
     * [LEAST_MINOR] or more, or 03 ([MAJOR_THREE]) and any minor, then 9000. A card of 02 00 to 02 02, the card's
     * opener (9000 with no version) and anything else is not chosen, and is carried nothing but the choosing.
     */
    fun chosen(answer: ByteArray): Boolean {
        if (answer.size != 4 || answer[2] != 0x90.toByte() || answer[3] != 0x00.toByte()) return false
        val major = answer[0].toInt() and 0xff
        return (major == 0x02 && (answer[1].toInt() and 0xff) >= LEAST_MINOR) || major == MAJOR_THREE
    }

    /** Whether to carry it now. Until the applet has answered that it was chosen ([chosen]), the only thing said to a card is the choosing. */
    fun allows(apdu: ByteArray, selected: Boolean): Boolean = when (read(apdu)) {
        Command.Select -> true
        is Command.Applet -> selected
        null -> false
    }

    /**
     * The most wrong PINs (VERIFY_PIN answered 63CX) one card session carries; the next VERIFY_PIN is not sent (iOS
     * `mostWrongPins`). The page's own most in a tap is three, and a person typing it again once or twice more is room
     * enough; a script in the page burning a card's tries, or its waits, stops here (neon audit 2026-11-25, FOXY-HIGH-18).
     */
    const val MOST_WRONG_PINS = 5

    /** Whether a command is VERIFY_PIN to this app's applet. */
    fun checksPin(apdu: ByteArray): Boolean = read(apdu) == Command.Applet(0x40)

    /** Whether an answer is a wrong PIN: 63CX. */
    fun wrongPin(answer: ByteArray): Boolean =
        answer.size >= 2 && answer[answer.size - 2] == 0x63.toByte() && (answer[answer.size - 1].toInt() and 0xF0) == 0xC0

    /** Whether a VERIFY_PIN may go, with `wrong` wrong PINs already answered in this session. Any other command may. */
    fun pinCheckAllowed(apdu: ByteArray, wrong: Int): Boolean = !checksPin(apdu) || wrong < MOST_WRONG_PINS

    /**
     * The most commands one batch carries (`cardSendMany`): a few seconds of a card's
     * work at the most, so the sheet's line is told how far it has got between batches
     * (CardGate.swift `batchMost`).
     */
    const val BATCH_MOST: Int = 16

    /** The most in a batch that only reads ([BATCH_READS]): each is quick, and a card's pieces or proofs are read in one trip. */
    const val BATCH_MOST_READS: Int = 32

    /**
     * The instructions a batch may carry (PERF-CARD-08; CardGate.swift `batchInstructions`, the same list): what the card
     * is (01), its key (10), its record (16), its pieces (17), its change's openings (19), the mint's proof kept with a
     * piece (1A), a payment's outputs (23), its change (26) and that change loaded (27), a piece written (30), and a
     * keyset's keys taught (38, with P1 = 1 or 3 only). Never the choosing, a proof of the key (11, 15), a PIN (40 to
     * 42), the owner's commands (43 to 45), limits or a record written (32 to 34), a reset (51), a signature (22, 24,
     * 25), a date's keys (1D), the clock (36, 37, 53), or anything else: each of those goes alone, and the page looks at
     * its answer before the next.
     */
    val BATCH_INSTRUCTIONS: Set<Int> = setOf(0x01, 0x10, 0x16, 0x17, 0x19, 0x1A, 0x23, 0x26, 0x27, 0x30, 0x38)

    /** Those of [BATCH_INSTRUCTIONS] that only read: a batch of nothing else may carry [BATCH_MOST_READS]. */
    val BATCH_READS: Set<Int> = setOf(0x01, 0x10, 0x16, 0x17, 0x19, 0x1A)

    /**
     * A batch from the page, as commands: one to [BATCH_MOST] of them ([BATCH_MOST_READS] when every one only reads),
     * each one of [BATCH_INSTRUCTIONS] to this app's own applet once it has been chosen; never the choosing itself,
     * never any other command. Null, with nothing to be sent, where any one is not (CardGate.swift `batch`).
     */
    fun batch(hexes: List<String>, selected: Boolean): List<ByteArray>? {
        if (!selected || hexes.isEmpty() || hexes.size > BATCH_MOST_READS) return null
        val out = ArrayList<ByteArray>()
        var reads = true
        for (h in hexes) {
            val apdu = bytes(h) ?: return null
            val ins = (read(apdu) as? Command.Applet)?.ins ?: return null
            if (ins !in BATCH_INSTRUCTIONS) return null
            // a keyset's keys taught (1), or the key an opening of the change is bound to (3): no other P1
            if (ins == 0x38 && apdu[2] != 0x01.toByte() && apdu[2] != 0x03.toByte()) return null
            if (ins !in BATCH_READS) reads = false
            out.add(apdu)
        }
        if (out.size > (if (reads) BATCH_MOST_READS else BATCH_MOST)) return null
        return out
    }

    /** A batch's answers for the page: each as hex, in order, joined by commas, with `lost` last where the card left before the next was answered. */
    fun batchAnswer(answers: List<ByteArray>, lost: Boolean): String =
        (answers.map { hex(it) } + if (lost) listOf("lost") else emptyList()).joinToString(",")

    /** Whether an answer says the command was carried out (9000). */
    fun succeeded(answer: ByteArray): Boolean =
        answer.size >= 2 && answer[answer.size - 2] == 0x90.toByte() && answer[answer.size - 1] == 0x00.toByte()

    /** How the phone's card sheet ends: with the tick, or with the "!" and a line that says what to do next. */
    enum class EndMark { CHECK, BANG }

    /**
     * How a tap ended, as the page names it (`cardEnd`'s `outcome`), and the mark the sheet ends with (CardGate.swift
     * `endMarks`). The tick is only for a tap that finished what it was for (`done`, and a card let go once it has
     * signed, `released`); whatever else ends a tap is the "!", and an outcome this table does not know is the "!" too.
     */
    val END_MARKS: Map<String, EndMark> = mapOf(
        "done" to EndMark.CHECK,
        "released" to EndMark.CHECK,
        "pin-needed" to EndMark.BANG,
        "limit-reached" to EndMark.BANG,
        "wrong-pin" to EndMark.BANG,
        "tap-again" to EndMark.BANG,
        "tap-limit" to EndMark.BANG,
        "keep-holding" to EndMark.BANG,
        "partial" to EndMark.BANG,
        "gone" to EndMark.BANG,
        "interrupted" to EndMark.BANG,
        "cancelled" to EndMark.BANG,
        "waiting" to EndMark.BANG,
        "no-route" to EndMark.BANG,
        "payment-failed" to EndMark.BANG,
        "other-mint" to EndMark.BANG,
        "not-enough" to EndMark.BANG,
        "error" to EndMark.BANG,
    )

    /** The mark for a tap's end. With no outcome named it is a success only where no error was said. */
    fun endMark(outcome: String?, failed: Boolean = false): EndMark {
        if (outcome.isNullOrEmpty()) return if (failed) EndMark.BANG else EndMark.CHECK
        return END_MARKS[outcome] ?: EndMark.BANG
    }

    /** What the phone's sheet says from the moment a card has connected until the page says something else. */
    const val SCANNING = "Reading the card"

    /** The stages the phone reports to the page as a session goes on. */
    val STAGES: Set<String> = setOf("connected", "say", "end", "lost")

    /**
     * The script that tells the page how the session is going (`_card`), or
     * null when the stage is not one of the four. The words are cut down to a
     * line first, then written as a JSON string ([Json.quote]), so nothing in
     * them can end the string or the call: a quote, a backslash, every control
     * character and the angle brackets are escaped.
     */
    fun progressScript(stage: String, text: String): String? {
        if (stage !in STAGES) return null
        return "window.FoxyWallet && window.FoxyWallet._card && window.FoxyWallet._card({\"stage\":\"" + stage + "\",\"text\":" +
            Json.quote(line(text)) + "})"
    }

    /** The most a line on the sheet holds, in characters as a person counts them (Swift's `prefix(120)`). */
    const val LINE_MOST: Int = 120

    /**
     * A line for the phone's own card sheet: one line, nothing that is not
     * print, and short. The page chooses the words; it does not get to put a
     * paragraph, or a control character, on a native sheet. As Swift's
     * CharacterSet.controlCharacters (Cc and Cf) and .newlines are taken out,
     * scalar by scalar, and the rest cut to [LINE_MOST] grapheme clusters.
     */
    fun line(text: String?): String {
        val kept = StringBuilder()
        val s = text ?: ""
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()) continue
            if (cp in 0x0A..0x0D || cp == 0x85 || cp == 0x2028 || cp == 0x2029) continue
            kept.appendCodePoint(cp)
        }
        val all = kept.toString()
        val clusters = BreakIterator.getCharacterInstance()
        clusters.setText(all)
        var end = 0
        repeat(LINE_MOST) {
            val next = clusters.next()
            if (next == BreakIterator.DONE) return all
            end = next
        }
        return all.substring(0, end)
    }
}
