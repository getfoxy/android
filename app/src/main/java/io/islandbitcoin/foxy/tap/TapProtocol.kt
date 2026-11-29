package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.bridge.TapRules
import java.security.MessageDigest
import java.util.Locale

/**
 * Tap to pay: the parts with no radio in them (Foxy/Bluetooth/TapProtocol.swift):
 * the framing both directions use, the first version's code and text assembler,
 * and the bounds on what a stranger in range may make this phone hold.
 *
 * What an offer may be (`isPayload`, `isInvoice`, `isRequest`) is
 * [TapRules], which the bridge already checks `tapReceiveStart` with; this
 * reads the same rules rather than a second copy of them.
 */
object TapProtocol {

    /**
     * The most a payment message may announce. Below 65535 on purpose: the frame
     * says its length in two bytes, so a cap at or above that is not a cap.
     */
    const val MAX_PAYMENT = 48 * 1024

    const val NONCE_LENGTH = 16
    const val MAX_INVOICE = TapRules.MOST_INVOICE_BYTES

    /** Both ways of being paid, and the JSON around them. */
    const val MAX_PAYLOAD = TapRules.MOST_PAYLOAD_BYTES

    /** The most a frame's two-byte length can say. */
    const val MOST_FRAME = 0xffff

    /**
     * The first version's four digits: SHA-256("foxy tap v1" ‖ 0 ‖ payload ‖ nonce),
     * the first four bytes big-endian, mod 10000. Kept, as iOS keeps it.
     */
    fun code(payload: String, nonce: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256")
        h.update("foxy tap v1".toByteArray(Charsets.UTF_8))
        h.update(0)
        h.update(payload.toByteArray(Charsets.UTF_8))
        h.update(nonce)
        val d = h.digest()
        val n = ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or
            ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
        return String.format(Locale.ROOT, "%04d", n % 10000)
    }

    fun isInvoice(s: String): Boolean = TapRules.isInvoice(s)

    fun isRequest(s: String): Boolean = TapRules.isRequest(s)

    fun isPayload(s: String): Boolean = TapRules.isPayload(s)

    /**
     * A message as it goes over the air: two bytes of length, big-endian, then
     * its bytes. Null for one the two bytes cannot say, which no sealed message
     * reaches (one is at most 48 KB and a little).
     */
    fun framed(body: ByteArray): ByteArray? {
        if (body.size > MOST_FRAME) return null
        return byteArrayOf((body.size ushr 8).toByte(), body.size.toByte()) + body
    }

    /** The text of the first version's offer, framed the same way. */
    fun frame(text: String): ByteArray? = framed(text.toByteArray(Charsets.UTF_8))

    /** A framed message cut into what one write or one notification carries. */
    fun pieces(frame: ByteArray, size: Int): List<ByteArray> {
        val step = maxOf(20, size)
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < frame.size) {
            out.add(frame.copyOfRange(i, minOf(i + step, frame.size)))
            i += step
        }
        return out
    }

    /**
     * The pieces of a framed text message put back together (the first
     * version's offer, and a payment as text). [limit] and [check] are what the
     * two directions differ by.
     */
    class Assembler(
        private val limit: Int = MAX_PAYLOAD,
        private val check: (String) -> Boolean = TapRules::isPayload,
    ) {
        sealed class Result {
            data object More : Result()
            data class Done(val text: String) : Result()
            data object Bad : Result()
        }

        var buffer = ByteArray(0)
            private set

        /** A message that will not read lets go of everything held: the next piece starts a new one (iOS 2f0b29fd, TAP-M1). */
        fun add(piece: ByteArray): Result {
            buffer += piece
            if (buffer.size < 2) return Result.More
            val want = ((buffer[0].toInt() and 0xff) shl 8) or (buffer[1].toInt() and 0xff)
            if (want <= 0 || want > limit) return bad()
            if (buffer.size < 2 + want) return Result.More
            if (buffer.size != 2 + want) return bad()
            val text = TapSession.utf8(buffer.copyOfRange(2, buffer.size))
            if (text == null || !check(text)) return bad()
            return Result.Done(text)
        }

        private fun bad(): Result {
            buffer = ByteArray(0)
            return Result.Bad
        }

        companion object {
            /** For the payment direction: bigger, and text is all it must be. */
            fun forPayment() = Assembler(MAX_PAYMENT) { it.isNotEmpty() }
        }
    }

    /**
     * The same framing, for messages that are not text: v2's public keys,
     * nonces and ciphertext. Hands back what arrived, unchanged.
     */
    class Bytes(private val limit: Int = MAX_PAYMENT) {
        sealed class Result {
            data object More : Result()
            class Done(val body: ByteArray) : Result() {
                override fun equals(other: Any?) = other is Done && other.body.contentEquals(body)
                override fun hashCode() = body.contentHashCode()
            }
            data object Bad : Result()
        }

        /** How much of the message in hand has arrived, how long it says it is, and its kind. */
        data class Progress(val have: Int, val want: Int, val kind: Int?)

        var buffer = ByteArray(0)
            private set

        /** Null until the length is known. */
        val progress: Progress?
            get() {
                if (buffer.size < 2) return null
                val want = 2 + (((buffer[0].toInt() and 0xff) shl 8) or (buffer[1].toInt() and 0xff))
                return Progress(buffer.size, want, if (buffer.size > 2) buffer[2].toInt() and 0xff else null)
            }

        /** A message that will not read leaves nothing behind it: the next one is read from its own first byte (audit 2026-11-23, TAP-C1 c). */
        fun add(piece: ByteArray): Result {
            buffer += piece
            if (buffer.size < 2) return Result.More
            val want = ((buffer[0].toInt() and 0xff) shl 8) or (buffer[1].toInt() and 0xff)
            if (want <= 0 || want > limit) return bad()
            if (buffer.size < 2 + want) return Result.More
            if (buffer.size != 2 + want) return bad()
            val body = buffer.copyOfRange(2, buffer.size)
            buffer = ByteArray(0)
            return Result.Done(body)
        }

        private fun bad(): Result {
            buffer = ByteArray(0)
            return Result.Bad
        }
    }
}

/**
 * Which edges to hold together, by the pair of phones (TapProtocol.swift
 * `TapEdges`). The payer works out both edges and names the receiver's by its
 * choice of near door. The table is iOS's as it is. **Pixel models: to be
 * measured** (docs/DEVICE-TESTS.md "Tap to pay: the Pixel pays", A12): an
 * Android receiver serves no model and an unknown one takes the default, as on
 * iOS; Pixels in this table are an upstream change.
 */
object TapEdges {
    /** Receivers a payer holds its right edge against (the receiver's left). */
    val leftEdgeReceivers: Set<String> = setOf(
        "iPhone18,1", // 17 Pro, measured
        "iPhone18,2", // 17 Pro Max, assumed
        "iPhone19,2", // 18 Pro, assumed
        "iPhone19,3", "iPhone19,7", // 18 Pro Max, assumed
    )

    data class Edges(val payer: String, val receiver: String)

    @Suppress("UNUSED_PARAMETER")
    fun edges(payer: String, receiver: String): Edges =
        if (receiver in leftEdgeReceivers) Edges("right", "left") else Edges("left", "right")
}

/**
 * What becomes of change a receiver has sent, as the payer's word arrives or
 * does not (TapProtocol.swift `ChangeHandover`). The page is answered once:
 * [Word.KEPT] when the payer says it wrote the change down, [Word.NOT_HANDED]
 * when the wait runs out or the payer goes first. A "kept" after that is
 * [Word.LATE]: the page takes the code down and writes "given back".
 */
class ChangeHandover {
    enum class Word { KEPT, NOT_HANDED, LATE }

    var answered = false
        private set

    /** The payer said it kept the change (`true`), or the wait ended without that. What to tell the page, or null. */
    fun heard(kept: Boolean): Word? {
        if (answered) return if (kept) Word.LATE else null
        answered = true
        return if (kept) Word.KEPT else Word.NOT_HANDED
    }
}

/** How far something large has got, said every four points and not more often (`TapProgress`). */
class TapProgress {
    // four below zero, so that the first word (0) is said at once
    private var last = -4

    /** The percentage to say now, or null when it has not moved enough. `cap` is 99 on the side still waiting. */
    fun step(done: Int, total: Int, cap: Int = 100): Int? {
        if (total <= 0) return null
        val pct = maxOf(0, minOf(cap, (done.toLong() * 100 / total).toInt()))
        if (pct < last + 4) return null
        last = pct
        return pct
    }
}

/**
 * Who holds a receiver's one place (`TapPlace`). The place is taken by the first
 * word (M1, a write), never by a subscribe: a phone that only listens holds nothing.
 */
object TapPlace {
    @Suppress("UNUSED_PARAMETER")
    fun taken(writer: String, holder: String?, listening: Boolean, linked: Boolean, early: Boolean): Boolean =
        holder == null && listening && !linked && !early

    /**
     * Whether every piece of a long write is on the input door. One answer
     * covers the whole batch, so a piece on any other door refuses them all.
     */
    fun allOnInput(doors: List<java.util.UUID>, input: java.util.UUID): Boolean =
        doors.isNotEmpty() && doors.all { it == input }

    /*
     * And how the place is given back. A first word is all it takes to hold
     * it, so everything that ends a handshake that came to nothing gives it
     * back: the clock, bytes that will not read, the phone leaving.
     */

    /** The handshake clock has run: before the link, whatever was half-written, the place goes. */
    fun givenBackByClock(linked: Boolean): Boolean = !linked

    /** A message that would not read, before the link: the place goes as for a stop. */
    fun givenBackByBadBytes(linked: Boolean): Boolean = !linked

    /**
     * The holder left while something was in flight: the place goes when
     * nothing reached the page, no answer was sent and no change is owed.
     * Anything that did reach the page is the page's to finish.
     */
    fun givenBackByLeaving(paymentHeard: Boolean, resultSent: Boolean, changeOwed: Boolean): Boolean =
        !paymentHeard && !resultSent && !changeOwed

    /**
     * A stop from the holder: the place goes, and the receiver is back on the air, only before the link. Once linked (a
     * code on both screens, a payment heard, an answer sent, change owed) the session is the one that link made, and a
     * stop neither clears it nor lets another phone in; what is in flight is the page's to finish, and the link's alone
     * (iOS 367dd1ed).
     */
    fun givenBackByStop(linked: Boolean, paymentHeard: Boolean, resultSent: Boolean, changeOwed: Boolean): Boolean =
        !linked && !paymentHeard && !resultSent && !changeOwed

    /** The answer to a payment goes to the session that heard it, and to that phone: never to one that came after it. */
    fun answerGoesTo(heard: Any?, from: String?, now: Any?, talkingTo: String?): Boolean =
        heard != null && heard === now && from != null && from == talkingTo

    /**
     * What a stop asks of a link: let go now, wait for what is in flight (the first stop while busy, which sets the one
     * deadline), or go on waiting (a stop while one waits already). A second stop while busy let go at once, and with it
     * the payment the first had waited for (iOS 2f0b29fd, red team TAP-H4).
     */
    enum class StopStep { NOW, WAIT, STILL_WAITING }

    fun stopStep(busy: Boolean, stopping: Boolean): StopStep = when {
        !busy -> StopStep.NOW
        stopping -> StopStep.STILL_WAITING
        else -> StopStep.WAIT
    }

    /**
     * Whether a payer's two seconds' drain, set for drain [run], closes the link when its time is up: only while that same
     * drain is still waiting on its write; and then it closes it, whatever is still going out (iOS 3800889d).
     */
    fun drainEndCloses(closing: Boolean, run: Int, current: Int): Boolean = closing && run == current

    /*
     * How long the page's answer to a payment is waited for, and a stop with it (iOS a98b8458, external audit 2026-11-23).
     *
     * M9 after the payment (a person asked about it) gives the answer ASKING_WAIT from that M9. The bridge dropped the
     * answer's key 30 s after the payment whatever M9 said, and a stop waited 27 s whether or not M9 had gone: a person who
     * said yes at 35 s found no key, no M6 went, and the payer was told the payment was lost while this phone may have kept
     * the money. An M9 before the payment (the price card) is not the payment's: its arrival set the clock back to
     * RESULT_WAIT.
     */

    /**
     * Seconds the bridge keeps the page's answer key from [now]: RESULT_WAIT + 5 after the payment, or ASKING_WAIT + 5
     * after an M9 sent once it was in. Nothing left (zero or less) is dropped.
     */
    fun answerKeyLeft(now: Double, paidAt: Double, askingAt: Double?): Double {
        val end = if (askingAt != null && askingAt >= paidAt) {
            maxOf(paidAt + TapReceiverLink.RESULT_WAIT, askingAt + TapReceiverLink.ASKING_WAIT) + 5
        } else {
            paidAt + TapReceiverLink.RESULT_WAIT + 5
        }
        return end - now
    }

    /**
     * When a waiting stop lets go: its wait from [now] (ASKING_WAIT once a person is asked, else RESULT_WAIT, and two
     * seconds for the answer to cross), never before the one it is [waiting] on already.
     */
    fun stopUntil(now: Double, askingSent: Boolean, waiting: Double?): Double =
        maxOf(waiting ?: 0.0, now + (if (askingSent) TapReceiverLink.ASKING_WAIT else TapReceiverLink.RESULT_WAIT) + 2)
}

/**
 * How often, and how much, a payer's M12 ("say it again") makes the receiver say again: once in [GAP] seconds, and only
 * while what waits to go out stays under [MOST_QUEUED] bytes. Each M12 put every message since the counter back in the
 * queue, with no limit (iOS 2f0b29fd, red team TAP-M2).
 */
class TapAgain {
    companion object {
        const val GAP = 2.0
        const val MOST_QUEUED = 256 * 1024
    }

    private var last: Double? = null

    /** Whether to say again [adding] bytes now, with [queued] bytes waiting; counted as said when it answers true. */
    fun allow(now: Double, queued: Int, adding: Int): Boolean {
        val l = last
        if (l != null && now - l < GAP && now >= l) return false
        if (queued.toLong() + adding > MOST_QUEUED) return false
        last = now
        return true
    }
}

/**
 * The payer's words on their way out, piece by piece, each marked with
 * whether it is the question "what became of it" (M12), so a write that
 * fails is judged by the word the failed piece belonged to (`TapOutbox`).
 */
class TapOutbox {
    private class Piece(val bytes: ByteArray, val question: Boolean, val ack: Boolean)

    private val pieces = ArrayDeque<Piece>()

    /** Whether the piece on its way now is the question's. */
    var questionInFlight = false
        private set

    val isEmpty: Boolean get() = pieces.isEmpty()
    val count: Int get() = pieces.size

    /** A framed message, in pieces of [size]. */
    fun add(frame: ByteArray, size: Int, question: Boolean = false, ack: Boolean = false) {
        for (piece in TapProtocol.pieces(frame, size)) pieces.addLast(Piece(piece, question, ack))
    }

    /** The next piece to write, now on its way. */
    fun take(): ByteArray? {
        val next = pieces.removeFirstOrNull() ?: return null
        questionInFlight = next.question
        return next.bytes
    }

    /** Every piece still to go dropped but the word that the change was kept (M8): a held link that is ending (RT-TAP-C1). */
    fun keepOnlyAcks() {
        pieces.retainAll { it.ack }
    }

    /** Whether any piece of the word that the change was kept is still to go. */
    val ackWaiting: Boolean get() = pieces.any { it.ack }

    /** The piece on its way went. */
    fun written() {
        questionInFlight = false
    }

    /** Everything still to go is dropped: a piece failed, and the link carries nothing more. */
    fun drop() {
        pieces.clear()
    }

    /** Whether any piece of the question is still to go. */
    val questionWaiting: Boolean get() = pieces.any { it.question }
}

/**
 * How many handshakes may end before a code is on this screen (TapProtocol.swift `TapGuesses`).
 *
 * A handshake hands the other phone this side's key and nonce, and with them
 * the four digits this side would show. One that then ends with no code on this
 * screen is a try at the digits that no person saw, one chance in 10,000 each.
 * They are counted ([TapSession.codeUnseen]), and after [MOST] of them this side
 * stops: the receiver goes off the air until TAP is pressed again, which is a new
 * receiver with a count of its own; the payer stops linking until its page starts
 * a new listen. A code that reaches the screen is not counted: a person can see it.
 *
 * Three, so a real tap that fails once or twice still goes through on its own,
 * and the other phone gets at most three unseen tries for each press.
 */
class TapGuesses {
    companion object {
        const val MOST = 3
    }

    var unseen = 0
        private set

    /** A session is over. Counted when it gave this side's key and showed no code. */
    fun ended(codeUnseen: Boolean) {
        if (codeUnseen) unseen++
    }

    fun ended(session: TapSession?) = ended(session?.codeUnseen == true)

    /** No more handshakes on this screen. */
    val spent: Boolean get() = unseen >= MOST
}

/**
 * What a paying phone does about a word that would not go out (`TapWriteFailure`).
 * A sealed word takes its place in the count whether or not it goes, and a place
 * is never given back, so any other word lets the link go.
 */
enum class TapWriteFailure {
    /** The question "what became of it": the answer can still come unasked. */
    WAIT_FOR_ANSWER,

    /** The payment itself: it is the page's to finish, by another road. */
    PAYMENT_LOST,

    /** The word that change was kept: the last word on this link anyway. */
    NOTHING_MORE,

    /** Any other word: this link cannot carry the next one. */
    LET_LINK_GO,
    ;

    companion object {
        fun after(question: Boolean, payment: Boolean, changeKept: Boolean): TapWriteFailure = when {
            question -> WAIT_FOR_ANSWER
            payment -> PAYMENT_LOST
            changeKept -> NOTHING_MORE
            else -> LET_LINK_GO
        }
    }
}

/** What either side tells the page as it goes (TapLink.swift `TapStage`); the raw value is the page's word. */
enum class TapStage(val word: String) {
    SEARCHING("searching"), FAR("far"), CONNECTING("connecting"), LINKED("linked"),
    SENDING("sending"), RECEIVING("receiving"),
    CODE("code"),
    ASKING("asking"),
    GONE("gone"),
    SHAKE("shake"),
    NEARBY("nearby"),
    VERSION("version"),

    /** Handshakes on this screen ended before a code was shown, as many as [TapGuesses.MOST]. */
    PAUSED("paused"),
    OFF("off"), DENIED("denied"), UNSUPPORTED("unsupported"),
}
