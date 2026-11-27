package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.debug.Log
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * The phone's radio in reader mode, as [NfcCardLink] needs it ([ReaderModeRadio]
 * on a phone, a fake in the JVM tests).
 */
interface CardRadio {
    /** Whether this phone can read a card now: an NFC adapter, switched on. */
    fun available(): Boolean

    /** Start looking (reader mode on); each card that comes into the field is handed to `found`, on the radio's own thread. False when it could not start. */
    fun start(found: (CardTag) -> Unit): Boolean

    /** Stop looking (reader mode off). Nothing when not looking. */
    fun stop()
}

/** One card in the field ([ReaderModeRadio]'s IsoDep, or a fake). Blocking: never called on the main thread. */
interface CardTag {
    /** An ISO 14443-4 card that speaks commands (IsoDep); anything else is not a Foxy card. */
    val speaksCommands: Boolean

    @Throws(IOException::class)
    fun connect()

    /** The answer with its two status bytes on the end. */
    @Throws(IOException::class)
    fun transceive(apdu: ByteArray): ByteArray

    fun close()
}

/**
 * Foxy's own card sheet: Android has no system one, so this is drawn by the app
 * over the page ([CardSheetView]), in the states and with the words of iOS's
 * (the CoreNFC sheet: "Ready to Scan", the page's line, Cancel; a tick and a
 * word, or the reason in red). Main thread.
 */
interface CardSheet {
    /** Up, with `text` and a Cancel that calls `cancel`. */
    fun open(text: String, cancel: () -> Unit)

    /** The line changed. */
    fun show(text: String)

    /** A tick and `text`, then gone. */
    fun finish(text: String)

    /** `text` in red, then gone. */
    fun fail(text: String)

    /** Gone now, with nothing said (cancelled, timed out, the card lost, Foxy put away). */
    fun dismiss()

    /**
     * `action` once the sheet is off the screen: after [finish]'s or [fail]'s hold, or at once when nothing is up (a
     * test build's [SheetClock], iOS's `didInvalidateWithError`). A sheet with no view of its own calls it at once.
     */
    fun whenGone(action: () -> Unit) = action()
}

/** The main looper, as [NfcCardLink] needs it: a post, and a post later that can be taken back. */
interface CardMain {
    fun post(action: Runnable)

    /** `action` after `ms`; the function returned cancels it. */
    fun later(ms: Long, action: Runnable): () -> Unit
}

/**
 * A card over the phone's NFC radio (CardLink.swift `NFCCardLink`, the same
 * session rules with Android's parts): reader mode while the sheet waits for a
 * card, IsoDep for the commands, and Foxy's own sheet in place of iOS's.
 *
 * - A sheet waits [WAIT_MS] for a card, as iOS's waits a minute (and as its
 *   SimCardLink does, measured from each `begin` and `again`); then it ends,
 *   `timed out`.
 * - Cancel on the sheet ends the session, `cancelled`, as iOS's Cancel.
 * - A card that is not one that speaks commands is passed over; the sheet says
 *   [ONE_CARD] and goes on looking.
 * - Putting Foxy away ends it ([putAway]): reader mode is the resumed
 *   activity's only.
 * - The page closing it ([end]) answers a wait still open `cancelled`, and
 *   says nothing lost.
 *
 * Blocking work (connect, transceive) runs on [io], one command at a time;
 * everything else, and every callback, on the main thread through [main].
 * [io] may be shut down under a link that is still finishing (WebHost.destroy:
 * the renderer gone, or Foxy put away and destroyed at once); work it then
 * refuses is not done, and a card is let go here instead (closing is safe on
 * any thread), never a RejectedExecutionException on the main thread.
 *
 * A card let go is closed on [closer], never on [io]: a command the card has
 * stopped answering holds [io] for up to IsoDep's own ten seconds, and a close
 * queued behind it could not cut it short, so every later tap waited on it
 * (REL-CONN-43). A card that would not connect is let go too, and reader mode
 * is turned off and on again ([CYCLE_MS], at most [MOST_CYCLES] times running),
 * so a card resting on the phone is found afresh without being lifted.
 *
 * In a test build ([clocked]) each sheet writes one line as it goes, how long it took to show, how long the card was
 * held to the tick and how long the sheet took to go ([SheetClock], CardLink.swift at iOS 94ad8e11). A release build
 * measures nothing.
 */
class NfcCardLink(
    private val radio: CardRadio,
    private val sheet: CardSheet,
    private val main: CardMain,
    private val io: Executor,
    private val clocked: Boolean = false,
    private val clockSource: () -> Long = System::nanoTime,
    /** Where a card is closed: a small thread of its own each time, so a close never waits behind [io]. */
    private val closer: Executor = Executor { Thread(it, "foxy-card-close").start() },
) : CardLink {
    companion object {
        /** How long the sheet waits for a card. */
        const val WAIT_MS = 60_000L

        /**
         * What the sheet says when what is held to the phone is not a card that
         * speaks commands (iOS: "Hold one card to the top of the phone"; an
         * Android phone's antenna is on its back).
         */
        const val ONE_CARD = "Hold one card to the back of the phone"

        /** What a sheet still waiting for a card ends with when Foxy is put away (CardLink.swift `wentAway`). */
        const val PUT_AWAY = "Foxy was put away"

        /**
         * How long a test build's sheet line waits for Foxy's sheet to say it has gone ([CardSheet.whenGone]) before it
         * is written "gone not seen" (CardLink.swift `keptFor`, iOS 09536b0b): longer than the sheet's longest hold
         * ([CardSheetModel.FAIL_MS]).
         */
        const val KEPT_MS = 6_000L

        /** How long reader mode stays off when it is turned off and on again after a card would not connect. */
        const val CYCLE_MS = 150L

        /** Reader mode is turned off and on at most this many times running for cards that would not connect. */
        const val MOST_CYCLES = 2
    }

    override var onGone: (() -> Unit)? = null
    override var onProgress: ((String, String) -> Unit)? = null

    /** The session is open: the sheet is up. */
    private var open = false
    private var card: CardTag? = null
    private var found: ((CardLinkError?) -> Unit)? = null
    private var stopWaiting: (() -> Unit)? = null

    /** Which look this is: a card found by an earlier one, or after the session ended, is let go. */
    private var look = 0

    /** Reader mode turned off and on for cards that would not connect, since a card last connected or the look began. */
    private var cycles = 0

    /**
     * One more each time the card in hand is let go (looked for again, the session ended, the card lost): a batch on [io]
     * reads it before each command and stops when it has moved, and a command that waited on [io] is not sent once it has
     * moved ([send]), so nothing asked of one card goes to it after it was let go, or to a card found afterwards.
     */
    @Volatile
    private var generation = 0

    /** This sheet's moments ([SheetClock]), a test build only. */
    private var clock = SheetClock(clockSource)

    override fun begin(text: String, found: (CardLinkError?) -> Unit) {
        this.found = found
        if (!radio.available()) {
            Log.line("[card] sheet: this phone has no NFC, or it is switched off")
            tell(CardLinkError.UNAVAILABLE)
            return
        }
        open = true
        if (clocked) {
            // a sheet before this one on the same link whose line was never written is written first
            clock.take(clockSource(), "a new sheet opened", seen = false)?.let { Log.line(it) }
            clock = SheetClock(clockSource).also { it.open() }
        }
        sheet.open(text) { invalidate(CardLinkError.CANCELLED, "cancelled on the sheet") }
        Log.line("[card] sheet: open")
        looking()
    }

    override fun again(text: String, found: (CardLinkError?) -> Unit) {
        if (!open) return found(CardLinkError.CANCELLED)
        letCardGo()
        // an older wait for a card is answered, never left hanging; the session goes on (REL-CONN-43)
        tell(CardLinkError.INTERRUPTED)
        this.found = found
        sheet.show(text)
        Log.line("[card] sheet: looking for the card again")
        if (clocked) clock.lookedAgain()
        // off and on: a card still in the field is found afresh, as iOS's restartPolling finds it
        radio.stop()
        looking()
    }

    private fun looking() {
        val mine = ++look
        cycles = 0
        stopWaiting?.invoke()
        stopWaiting = main.later(WAIT_MS) {
            if (mine == look && open && card == null) invalidate(CardLinkError.TIMED_OUT, "nobody held a card up")
        }
        val started = radio.start(listener(mine))
        if (!started) invalidate(CardLinkError.UNAVAILABLE, "reader mode would not start")
        // Android has no system sheet to slide up: Foxy's own is drawn already, and this is reader mode switched on
        else if (clocked) clock.becameShown()
    }

    /** Reader mode's callback for look [mine]: the card felt, on the radio's thread, before the hop to the main thread. */
    private fun listener(mine: Int): (CardTag) -> Unit = { tag ->
        val felt = if (clocked) clockSource() else 0L
        main.post { tagFound(tag, mine, felt) }
    }

    /**
     * A card would not connect: reader mode off, and on again [CYCLE_MS] later for the same look, so a card left resting
     * on the phone is found afresh (a glitch in the connect leaves Android blind to it until it is lifted). At most
     * [MOST_CYCLES] times running.
     */
    private fun cycleRadio(mine: Int) {
        if (cycles >= MOST_CYCLES) return
        cycles++
        radio.stop()
        main.later(CYCLE_MS) {
            if (mine != look || !open || card != null) return@later
            if (!radio.start(listener(mine))) invalidate(CardLinkError.UNAVAILABLE, "reader mode would not start again")
        }
    }

    private fun tagFound(tag: CardTag, mine: Int, felt: Long = 0L) {
        if (mine != look || !open || card != null || found == null) {
            // not this look's, or no one is waiting for a card: it is let go, and the page asks again (cardAgain) if it wants it
            release(tag)
            return
        }
        if (!tag.speaksCommands) {
            sheet.show(ONE_CARD)
            Log.line("[card] sheet: something in the field that is not a card that speaks commands")
            return
        }
        onIo(instead = { closeHere(tag) }) {
            val connected = try {
                tag.connect()
                true
            } catch (e: IOException) {
                false
            } catch (e: RuntimeException) {
                false
            }
            main.post {
                if (mine != look || !open || card != null) {
                    release(tag)
                } else if (!connected) {
                    // as iOS: a card that would not connect is left, and the sheet goes on looking; here with reader mode begun again
                    Log.line("[card] sheet: a card that would not connect; still looking")
                    release(tag)
                    cycleRadio(mine)
                } else {
                    card = tag
                    cycles = 0
                    if (clocked && felt > 0) clock.cardFelt(felt)
                    stopWaiting?.invoke()
                    stopWaiting = null
                    sheet.show(CardGate.SCANNING)
                    onProgress?.invoke("connected", CardGate.SCANNING)
                    tell(null)
                }
            }
        }
    }

    override var timed: ((ByteArray, ByteArray?, Double) -> Unit)? = null

    /**
     * One command on [io], behind whatever is there first (a batch, another command). It goes only to the card in hand when
     * it was asked: where that card has been let go before [io] reaches it (looked for again, the session ended, the card
     * lost), nothing is sent and it is answered lost (outside audit B4-H02, iOS 636142cf). The close of a card let go runs
     * on [closer], so without this a command still waiting could reach the old card before its close landed.
     */
    override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
        val tag = card
        if (tag == null || !open) return done(null, CardLinkError.LOST)
        val mine = generation
        val measure = timed
        var took = 0.0
        var answeredAt = 0L
        val answered = { answer: ByteArray? ->
            measure?.invoke(apdu, answer, took)
            if (clocked && answer != null && answeredAt > 0) clock.answered(answeredAt)
            if (answer == null) {
                if (card === tag) letCardGo()
                onProgress?.invoke("lost", CardLinkError.LOST.words)
                done(null, CardLinkError.LOST)
            } else {
                done(answer, null)
            }
        }
        // no io to carry it on: the card is as good as lost
        onIo(instead = { answered(null) }) {
            // the card it was asked for was let go while it waited: not sent (B4-H02)
            if (generation != mine) {
                main.post { answered(null) }
                return@onIo
            }
            val began = if (measure == null) 0L else System.nanoTime()
            val answer = try {
                tag.transceive(apdu).takeIf { it.size >= 2 }
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            }
            if (measure != null) took = (System.nanoTime() - began) / 1e9
            if (clocked) answeredAt = clockSource()
            main.post { answered(answer) }
        }
    }

    override val batches: Boolean get() = true

    /**
     * The whole batch in one task on [io], and one post back to the main thread when it ends (PERF-CARD-08): a hop to the
     * main thread between commands, where the page is drawing, cost 5 to 15 ms each.
     */
    override fun sendBatch(apdus: List<ByteArray>, allows: (ByteArray) -> Boolean, done: (List<ByteArray>, CardLinkError?) -> Unit) {
        val tag = card
        if (tag == null || !open) return done(emptyList(), CardLinkError.LOST)
        val list = apdus.map { it.copyOf() }
        val mine = generation
        val measure = timed
        onIo(instead = { batchEnded(tag, list, emptyList(), DoubleArray(0), lost = true, cutShort = false, answeredAt = 0L, done) }) {
            val answers = ArrayList<ByteArray>()
            val took = DoubleArray(list.size)
            var lost = false
            var cutShort = false
            var answeredAt = 0L
            for ((i, apdu) in list.withIndex()) {
                // the card looked for again, or the session ended, since the batch began: nothing more goes to it
                if (generation != mine) {
                    cutShort = true
                    break
                }
                if (!allows(apdu)) break
                val began = if (measure == null) 0L else System.nanoTime()
                val answer = try {
                    tag.transceive(apdu).takeIf { it.size >= 2 }
                } catch (e: IOException) {
                    null
                } catch (e: RuntimeException) {
                    null
                }
                if (measure != null) took[i] = (System.nanoTime() - began) / 1e9
                if (answer == null) {
                    lost = true
                    break
                }
                if (clocked) answeredAt = clockSource()
                answers.add(answer)
                if (!CardGate.succeeded(answer)) break
            }
            main.post { batchEnded(tag, list, answers, took, lost, cutShort, answeredAt, done) }
        }
    }

    private fun batchEnded(
        tag: CardTag,
        list: List<ByteArray>,
        answers: List<ByteArray>,
        took: DoubleArray,
        lost: Boolean,
        cutShort: Boolean,
        answeredAt: Long,
        done: (List<ByteArray>, CardLinkError?) -> Unit,
    ) {
        timed?.let { measure ->
            for (i in answers.indices) measure(list[i], answers[i], took.getOrElse(i) { 0.0 })
            if (lost && answers.size < list.size) measure(list[answers.size], null, took.getOrElse(answers.size) { 0.0 })
        }
        if (clocked && answeredAt > 0) clock.answered(answeredAt)
        when {
            lost -> {
                if (card === tag) letCardGo()
                onProgress?.invoke("lost", CardLinkError.LOST.words)
                done(answers, CardLinkError.LOST)
            }
            // the page moved on (cardAgain, cardEnd) under the batch: what was not sent is lost to it, and it already knows why
            cutShort -> done(answers, CardLinkError.LOST)
            else -> done(answers, null)
        }
    }

    override fun say(text: String) {
        if (text.isEmpty()) return
        if (open) sheet.show(text)
        onProgress?.invoke("say", text)
    }

    override fun end(error: String?, text: String?) {
        if (!open) {
            // closed while nothing was open: a wait still told is ended
            tell(CardLinkError.CANCELLED)
            return
        }
        if (clocked) clock.closing(if (error.isNullOrEmpty()) "ok" else if (error == PUT_AWAY) "put away" else "error")
        close()
        // a sheet still waiting for a card is told it is over here, as iOS's `end` tells it
        tell(CardLinkError.CANCELLED)
        if (!error.isNullOrEmpty()) {
            onProgress?.invoke("end", error)
            sheet.fail(error)
        } else {
            onProgress?.invoke("end", text ?: "")
            sheet.finish(text ?: "")
        }
        Log.line("[card] sheet: closed by the page")
        clockLine(null)
        gone()
    }

    override fun putAway() {
        if (!open) return
        if (card == null && found != null) {
            Log.line("[card] sheet: Foxy was put away while it waited for a card; the wait ends")
            end(PUT_AWAY, null)
        } else {
            invalidate(CardLinkError.CANCELLED, "Foxy was put away")
        }
    }

    /** The session ends under the page (Cancel, the wait, no radio, Foxy away): it is told the card is lost, and why. */
    private fun invalidate(why: CardLinkError, note: String) {
        if (!open) return
        close()
        sheet.dismiss()
        Log.line("[card] sheet: ended, $note")
        clockLine(note)
        onProgress?.invoke("lost", why.words)
        tell(why)
        gone()
    }

    private fun close() {
        open = false
        look++
        stopWaiting?.invoke()
        stopWaiting = null
        radio.stop()
        letCardGo()
    }

    private fun letCardGo() {
        generation++
        val tag = card ?: return
        card = null
        release(tag)
    }

    /**
     * A card let go: closed at once on [closer], which cuts short a command still blocked on it on [io] (IsoDep's close
     * ends its transceive); here when no thread can be had.
     */
    private fun release(tag: CardTag) {
        try {
            closer.execute { closeHere(tag) }
        } catch (e: RejectedExecutionException) {
            closeHere(tag)
        } catch (e: OutOfMemoryError) {
            closeHere(tag)
        }
    }

    private fun closeHere(tag: CardTag) {
        try {
            tag.close()
        } catch (e: RuntimeException) {
            // closing a card that has gone says nothing worth hearing
        }
    }

    /** [task] on [io]; when [io] refuses it (shut down), [instead] runs on this thread. */
    private fun onIo(instead: () -> Unit, task: () -> Unit) {
        try {
            io.execute(task)
        } catch (e: RejectedExecutionException) {
            instead()
        }
    }

    /**
     * The sheet's one line ([SheetClock]), written once the sheet is off the screen; `why` when the page did not close
     * it. The clock is begun again, so a sheet is written once. A sheet that never says it has gone (its view thrown
     * away with the activity before its hold ended) is written "gone not seen" after [KEPT_MS], as iOS's link kept for
     * its end (CardLink.swift, iOS 09536b0b); whichever comes first takes the line ([SheetClock.take]).
     */
    private fun clockLine(why: String?) {
        if (!clocked) return
        val c = clock
        clock = SheetClock(clockSource)
        if (c.opened == 0L) return
        val fallback = main.later(KEPT_MS) {
            c.take(clockSource(), why, seen = false)?.let {
                Log.line("[card] sheet: Foxy's sheet said nothing of its end in ${KEPT_MS / 1000} s")
                Log.line(it)
            }
        }
        sheet.whenGone {
            fallback()
            c.take(clockSource(), why)?.let { Log.line(it) }
        }
    }

    private fun tell(why: CardLinkError?) {
        val f = found ?: return
        found = null
        f(why)
    }

    private fun gone() {
        val g = onGone
        onGone = null
        g?.invoke()
    }
}
