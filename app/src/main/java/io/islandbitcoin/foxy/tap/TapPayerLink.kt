package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.debug.Log
import java.util.UUID

/**
 * The offer a payer took, and the one session a payment may be sealed with (outside audit B4-H01; TapLink.swift
 * `TapOffered`, iOS 6b61cd6f). One for each listen ([TapPayer]), shared by every link it makes.
 *
 * Once a receiver's offer is in, its four digits are on the payer's screen. A Bluetooth reset, a word that did not get
 * through, the held link dropping, or the payment's clock running out each let that link go and looked again, and the look
 * linked to whatever Foxy receiver was touching: a new link and session, whose offer the bridge dropped, so the screen still
 * showed the first code while the payment went to the second phone. Now nothing links again in a listen that has an
 * offer, and a payment is sealed only with the session that offer came over. Before an offer a reset still looks again
 * (REL-CONN-12).
 */
class TapOffered<S : Any> {
    var taken = false
        private set
    private var session: S? = null

    /** The offer came over [session], and its code goes to the page. */
    fun take(session: S?) {
        taken = true
        this.session = session
    }

    /** A new link may start: only while no offer has been taken in this listen. */
    val mayLink: Boolean get() = !taken

    /** A payment may be sealed with [session]: only the very one the offer came over. */
    fun seals(session: S?): Boolean {
        val offered = this.session ?: return false
        return taken && session != null && offered === session
    }
}

/**
 * The paying phone's side of one link, from the moment its proximity verdict
 * picks a receiver, with the radio left out (Foxy/Bluetooth/TapLink.swift
 * `TapPayer`): the give-up clocks, the handshake down the doors, the offer, the
 * payment over the same link with its size first when it is large, the
 * asking wait, the result, the change and the word that it was kept, the
 * question asked again after Foxy was away, and what a write that failed means.
 *
 * Scanning, warming a quiet link, the proximity verdict ([TapProximity]) and
 * the near doors are the GATT client's (ENG-671), which plugs in underneath as
 * a [Radio] and makes a new link for every receiver it connects to: when this
 * one gives up ([Radio.giveUp]) it is spent, as iOS's `retry` starts over with
 * a new session. Everything runs on the [clock]'s thread.
 */
class TapPayerLink(
    val service: UUID,
    private val radio: Radio,
    private val clock: TapClock,
    private val onStage: (TapStage) -> Unit,
    /** The offer, once it is in: the payload and the four digits. */
    private val done: (String, String) -> Unit,
    /** Change: the token, and how the page says it has written it down. */
    private val onChange: (String, (Boolean) -> Unit) -> Unit = { _, keep -> keep(false) },
    /** M11: the receiver agreed the price and sent the request. */
    private val onTerms: (String) -> Unit = {},
    private val newSession: (UUID) -> TapSession = { TapSession(TapSession.Role.PAYER, it) },
    private val diary: (String) -> Unit = Log::line,
    /** The listen's offer, shared by every link [TapPayer] makes in it (B4-H01). */
    private val offered: TapOffered<TapSession> = TapOffered(),
) {
    /** What the GATT client does for this link. Every call is made on the link's thread. */
    interface Radio {
        /** Turn notifications on for the out door; [TapPayerLink.subscribed] follows. */
        fun subscribe()

        /** One write with response on the in door; [TapPayerLink.wrote] follows. */
        fun write(piece: ByteArray)

        /** The most one write may carry. */
        fun writeLength(): Int

        /** Whether the link to the receiver is still up. */
        val connected: Boolean

        /** The link came to nothing before an offer: let it go and look again. */
        fun giveUp(why: String)

        /** The offer is in: this phone has the receiver it came for, so scanning stops. */
        fun holdLink()

        /** The receiver answered a payment: leave that phone alone a while (90 s, and 5 s of quiet). */
        fun answered()

        /** Let the connection go. */
        fun close()
    }

    /** What became of a payment handed over: the receiver's own word, or why it never got that far. */
    sealed class Handover {
        /** M6 came back. The text is the receiver's answer, as it sealed it. */
        data class Answered(val text: String) : Handover()

        /** The link went, or was never there. Nothing was confirmed: the payment falls back to its own transport. */
        data class Lost(val why: String) : Handover()
    }

    companion object {
        /** Connected and nothing came of it. */
        const val CONNECT_WAIT = 8.0

        /** Once the receiver has answered at all: its page may still be getting an invoice. */
        const val OFFER_WAIT = 30.0

        /** A person is reading a card on the other phone (M9). */
        const val PERSON_WAIT = 95.0

        /** After Foxy comes back with a payment handed over, how long the receiver has to say it again. */
        const val AGAIN_WAIT = 6.0

        /** The question is not asked again sooner than this. */
        const val AGAIN_EVERY = 5.0

        /** How often a stop waiting for a word still going out looks again. */
        const val CLOSE_WAIT = 2.0

        /** Above this many bytes on the wire, the size is said first. */
        const val SAY_SIZE_ABOVE = 16_000

        /**
         * How long a payment handed over waits for the receiver's answer (M6) before it is said lost: under the page's
         * own wait for `tapSend` (40 s, and a second for each 2,000 characters), so the link ends before the page gives up
         * (audit 2026-11-23, TAP-C1 b). An asking (M9) replaces it with [PERSON_WAIT].
         */
        const val RESULT_WAIT = 35.0

        /** The longest a held link that is ending waits for a word still going out ([endHeld]). */
        const val HELD_END_WAIT = 5.0

        fun resultWait(body: String): Double = RESULT_WAIT + Math.ceil(body.length / 2000.0)

        /**
         * After Foxy is back, how long a payment's answer that came due while it was away waits for the return's ask-again
         * (TapBridge `WOKE_AFTER`, then [AGAIN_WAIT]) before it is said lost; TapLink.swift `TapRadio.askAgainRoom`.
         */
        const val ASK_AGAIN_ROOM = 7.0
    }

    private var session: TapSession? = null
    private var incoming = TapProtocol.Bytes()
    private var giveUpTimer: TapClock.Timer? = null
    private var waitingOnPerson = false
    private var nearNow = false
    private var receiverSpoke = false
    private var linked = false
    private var finished = false
    private var spent = false
    private var spoke = false
    private val outgoing = TapOutbox()
    private var writing = false
    private var sendDone: ((Handover) -> Unit)? = null
    private var paymentSent = false
    private var askedAgainAt = Double.NEGATIVE_INFINITY
    private var againTimer: TapClock.Timer? = null
    private var againOut = false
    private var ackOut = false
    private var closingAfterWrites = false
    /** Which drain the [CLOSE_WAIT] clock was set for: one set for an earlier drain does nothing (iOS 3800889d). */
    private var drainRun = 0
    /** A held link ending ([endHeld]) once the word going out has gone: why it ends. */
    private var ending: String? = null
    /** Change handed to the page, whose word that it was kept is still to go back. */
    private var changePending = false
    /** The payment's answer wait, armed as its first piece is written. */
    private var resultWaitDue: Double? = null
    /** A question (M12) took its place in the count and did not go: the next word would not open at the receiver. */
    private var countAhead = false
    private var sendPieces = 0
    private var sentSaid = TapProgress()

    /** How far the payment in hand has got, as a percentage, for the page. */
    var progress = 0
        private set

    /** Given up on with this phone's key out and no code on the screen ([TapGuesses]). */
    var codeUnseen = false
        private set

    private fun say(what: String) = diary("[tap] pay: $what")

    /** The verdict picked this receiver and the link is being made: eight seconds for something to come of it. */
    fun connecting() {
        if (spent || finished) return
        onStage(TapStage.CONNECTING)
        nearNow = true
        giveUpTimer?.cancel()
        giveUpTimer = clock.after(CONNECT_WAIT) { retry("timed out") }
    }

    /** The doors are found and the verdict is in: subscribe, which is the first thing the receiver can hear. */
    fun speak() {
        // no second session in a listen whose offer the page has (B4-H01)
        if (spent || finished || session != null || !offered.mayLink) return
        session = newSession(service)
        radio.subscribe()
    }

    /**
     * The subscribe landed: the payer speaks first, so M1 goes out here.
     *
     * A subscribe that failed ([error] set) is ignored, as on iOS: there
     * `didUpdateNotificationStateFor` returns at `guard ch.isNotifying` before
     * its error branch is reached (TapLink.swift:1624-1625 at 8df0bb1), and a
     * failed subscribe is not notifying. The link then waits out
     * [CONNECT_WAIT] and gives up there, like an iOS payer.
     */
    fun subscribed(error: String? = null) {
        val made = session ?: return
        if (spoke || spent || finished) return
        if (error != null) {
            say("subscribing failed ($error); waiting out the connect clock, as iOS does")
            return
        }
        spoke = true
        (made.begin() as? TapSession.Step.Send)?.let { write(it.bytes) }
    }

    /** A notification on the out door: a piece of the receiver's next message. */
    fun notified(piece: ByteArray) {
        val made = session ?: return
        if (spent || finished) return
        if (!receiverSpoke) {
            receiverSpoke = true
            // longer, now that somebody is really there
            giveUpTimer?.cancel()
            giveUpTimer = clock.after(OFFER_WAIT) { retry("nothing came after the handshake") }
        }
        when (val got = incoming.add(piece)) {
            TapProtocol.Bytes.Result.More -> return
            TapProtocol.Bytes.Result.Bad -> retry("a message that would not read")
            is TapProtocol.Bytes.Result.Done -> heard(made, made.received(got.body))
        }
    }

    private fun heard(made: TapSession, step: TapSession.Step) {
        when (step) {
            is TapSession.Step.Send -> write(step.bytes)
            is TapSession.Step.Offer -> {
                // the handshake is over and the link is held: the payment goes back over it
                linked = true
                // taken before the page hears the code: no new link in this listen, and only this session seals (B4-H01)
                offered.take(made)
                giveUpTimer?.cancel()
                giveUpTimer = null
                radio.holdLink()
                onStage(TapStage.LINKED)
                done(step.text, step.code)
            }
            is TapSession.Step.Result -> {
                giveUpTimer?.cancel()
                giveUpTimer = null
                say("the receiver said ${step.text.take(60)}")
                radio.answered()
                finishSend(Handover.Answered(step.text))
                // a question that did not go left the count one ahead: nothing more can go over this link (RT-TAP-H5)
                if (countAhead) endHeld("the question took its place in the count and did not go")
            }
            is TapSession.Step.Change -> {
                // money: the page answers when it has written it down, and only then does M8 go back
                say("change arrived, handing it to the page")
                changePending = true
                onChange(step.text) { kept -> clock.after(0.0) { ackChange(kept) } }
            }
            TapSession.Step.Asking -> {
                /* Before the payment it is the price card: nothing of this phone's is held yet, and the page's own price
                 * clock ends the wait. The person clock and the once-only guard are for a payment handed over (iOS
                 * 81ee1474, external audit 2026-11-23, TAP-H1). */
                if (!paymentSent) {
                    say("they are asking a person about the price")
                    onStage(TapStage.ASKING)
                    return
                }
                // once only: a second M9 would let the other side hold this link open for as long as it kept sending them
                if (waitingOnPerson) {
                    say("a second asking; ignored")
                    return
                }
                say("they are asking a person; waiting")
                waitingOnPerson = true
                giveUpTimer?.cancel()
                giveUpTimer = clock.after(PERSON_WAIT) { retry("they never came back from asking a person") }
                onStage(TapStage.ASKING)
            }
            is TapSession.Step.Stop -> {
                made.stopped(step.why)
                retry(step.why)
            }
            is TapSession.Step.OtherVersion -> {
                made.stopped("the receiver speaks version ${step.theirs} of the tap; this phone speaks ${TapCrypto.VERSION}")
                onStage(TapStage.VERSION)
                retry("not a Foxy this phone can talk to (version ${step.theirs})")
            }
            is TapSession.Step.Terms -> {
                say("they agreed the price; the request is in")
                onTerms(step.text)
            }
            TapSession.Step.Waiting, is TapSession.Step.Linked, is TapSession.Step.Payment,
            TapSession.Step.ChangeTaken, is TapSession.Step.Quote, is TapSession.Step.Again,
            is TapSession.Step.PaymentSize,
            -> Unit
        }
    }

    /**
     * The GATT client found something wrong underneath (not a Foxy, the doors went,
     * the link would not open): give up on this link as [retry] does, before an offer.
     */
    fun fail(why: String) = retry(why)

    /** The link to give up on, before an offer: quiet when nothing had been said on screen. After it, [endHeld]. */
    private fun retry(why: String) {
        if (finished || spent) return
        if (linked) return endHeld(why)
        if (nearNow) {
            say("gave up on that one ($why); looking again")
            onStage(TapStage.GONE)
            onStage(TapStage.SEARCHING)
        }
        giveUpTimer?.cancel()
        giveUpTimer = null
        outgoing.drop()
        writing = false
        spent = true
        codeUnseen = session?.codeUnseen == true
        session?.end()
        session = null
        radio.giveUp(why)
    }

    /**
     * A held link given up (audit 2026-11-23, TAP-C1 a): the asking that never came back, a message that would not
     * read, the receiver's stop, no answer to a payment. Before, these called [retry], which did nothing once linked,
     * and the payer hung. A payment handed over is said lost (the page keeps its token and watches it), and the link
     * is let go so the payer looks again.
     */
    private fun endHeld(why: String) {
        if (finished || spent || ending != null) return
        say("gave up on the held link ($why)")
        giveUpTimer?.cancel()
        giveUpTimer = null
        againTimer?.cancel()
        againTimer = null
        closingAfterWrites = false
        finishSend(Handover.Lost("That phone stopped answering before it said what became of the payment."))
        ending = why
        /* The payment is said lost, so none of it goes on: its pieces still queued are dropped, and only the word that the
         * change was kept (M8) is drained (outside red team 2, RT-TAP-C1). */
        outgoing.keepOnlyAcks()
        /* A word that the change was kept still going out, or one the page is still to answer for (change being written
         * down): the link ends once it has gone, CLOSE_WAIT seconds at the most, so a receiver told nothing does not take
         * its change back (review of 2026-11-23, T1). */
        if (radio.connected && ((writing && ackOut) || outgoing.ackWaiting || changePending)) {
            say("a word is still going out; the held link ends once it has")
            clock.after(HELD_END_WAIT) { if (ending != null) letHeldGo() }
            return
        }
        letHeldGo()
    }

    /** The held link let go, and the payer looks again ([endHeld]). */
    private fun letHeldGo() {
        val why = ending ?: return
        ending = null
        outgoing.drop()
        writing = false
        linked = false
        spent = true
        finished = true
        codeUnseen = session?.codeUnseen == true
        session?.end()
        session = null
        onStage(TapStage.GONE)
        onStage(TapStage.SEARCHING)
        radio.giveUp(why)
    }

    /** M10: this phone's price, a question, or the word that an invoice is paid. Sent before anything is paid. */
    fun sendQuote(text: String): Boolean {
        if (!linked || !radio.connected) return false
        val made = session ?: return false
        val sealed = made.sealQuote(text) ?: return false
        write(sealed)
        say("sent the receiver a word on the link (a price, a question, or paid)")
        return true
    }

    /** M8, once the page has the change written down. A refusal is not sent: the receiver's clock answers it. */
    private fun ackChange(kept: Boolean) {
        changePending = false
        val made = session
        val sealed = if (kept && !finished && made != null) made.sealChangeTaken() else null
        if (sealed == null) {
            if (!kept) say("the page could not keep the change")
            // a held link ending waited for this word; there is none to send
            if (ending != null && !writing && outgoing.isEmpty) letHeldGo()
            // and a stop that waited for it closes now (RT-TAP-H5)
            if (closingAfterWrites && !writing && outgoing.isEmpty) {
                closingAfterWrites = false
                stop()
            }
            return
        }
        say("change written down; telling the receiver")
        ackOut = true
        write(sealed, ack = true)
    }

    /**
     * Ends this link once a word still going out has gone (TapLink.swift
     * `TapPayer.stop`), [CLOSE_WAIT] seconds at the most: the link closes when
     * [wrote] hears the write land or fail, or when the drain's own clock runs
     * out, whatever is still going out then (iOS 3800889d: the clock asked
     * `stop()` again, which saw the write still going and began another two
     * seconds, for as long as the write hung). A stop while a drain runs waits
     * for that drain (iOS 2f0b29fd, TAP-H4): it closed at once and cut the word
     * off. Only the drain a clock was set for is closed by it: a drain that ended
     * with its write gone, followed by another, is not cut short by the first
     * one's clock.
     */
    fun stop() = stop(force = false)

    private fun stop(force: Boolean) {
        if (closingAfterWrites && !force) return
        // the change being written down is a word still to go too: M8, or the receiver shows the change as a code (RT-TAP-H5)
        if (!force && (writing || !outgoing.isEmpty || changePending) && radio.connected) {
            closingAfterWrites = true
            val run = ++drainRun
            say("a word is still going out; the link closes once it has")
            clock.after(CLOSE_WAIT) {
                if (!TapPlace.drainEndCloses(closingAfterWrites, run, drainRun)) return@after
                say("the word did not finish going out in ${CLOSE_WAIT.toInt()}s; closing anyway")
                closingAfterWrites = false
                stop(force = true)
            }
            return
        }
        closingAfterWrites = false
        close()
    }

    private fun close() {
        if (finished) return
        finished = true
        giveUpTimer?.cancel()
        giveUpTimer = null
        outgoing.drop()
        radio.close()
        session?.end()
        session = null
        if (sendDone != null) finishSend(Handover.Lost("Nobody is connected any more."))
    }

    /** The receiver went. Mid-payment that is said now rather than waited out. */
    fun disconnected(error: String? = null) {
        if (sendDone != null) finishSend(Handover.Lost("That phone went away before it said what became of the payment."))
        if (nearNow) say("the link closed" + (error?.let { " — $it" } ?: ""))
        if (finished) return
        // a held link gone: let go, so the payer looks again (review of 2026-11-23, T2); nothing more can go over it
        if (linked) {
            if (ending != null) letHeldGo() else endHeld("disconnected")
            return
        }
        retry("disconnected")
    }

    // MARK: writes, one at a time and the next only when the last is acknowledged

    /** [question]: this is M12, and a failed write of one of its pieces is the question failing, not the payment. */
    private fun write(message: ByteArray, question: Boolean = false, ack: Boolean = false) {
        val frame = TapProtocol.framed(message) ?: run {
            say("a message too long to frame")
            return
        }
        outgoing.add(frame, radio.writeLength(), question, ack)
        pumpWrites()
    }

    private fun pumpWrites() {
        if (writing || outgoing.isEmpty || !radio.connected) return
        val piece = outgoing.take() ?: return
        writing = true
        resultWaitDue?.let { wait ->
            resultWaitDue = null
            giveUpTimer?.cancel()
            giveUpTimer = clock.after(wait) { resultDue() }
        }
        // the question is out only once one of its own pieces is
        againOut = outgoing.questionInFlight
        radio.write(piece)
    }

    /** The last write was acknowledged, or failed with [error]. */
    fun wrote(error: String? = null) {
        writing = false
        if (ending != null) {
            // a held link ending: once what was going out has gone (or would not), it is let go
            if (error != null) return letHeldGo()
            if (ackOut && outgoing.isEmpty) {
                ackOut = false
                say("the receiver was told the change was kept")
            }
            outgoing.written()
            if (outgoing.isEmpty && !changePending) return letHeldGo()
            return pumpWrites()
        }
        if (error != null) {
            say("a piece would not go — $error")
            outgoing.drop()
            // which word it was decides what follows
            val failed = TapWriteFailure.after(question = againOut, payment = sendDone != null, changeKept = ackOut)
            if (ackOut) {
                ackOut = false
                say("the word that the change was kept did not get through")
            }
            if (againOut) {
                // only the question "what became of it": its answer can still come unasked, and the wait set for it gives up
                againOut = false
                /* but it took its place in the count and did not go: the next word sealed (M8) would not open at the
                 * receiver, so once the answer is in, or now with none waited for, the held link goes (RT-TAP-H5) */
                countAhead = true
                if (closingAfterWrites) {
                    closingAfterWrites = false
                    stop()
                    return
                }
                if (sendDone != null) {
                    say("they could not take the question; still waiting for their answer")
                    return
                }
                endHeld("the question took its place in the count and did not go")
                return
            }
            if (sendDone != null) finishSend(Handover.Lost("That phone stopped taking the payment."))
            if (closingAfterWrites) {
                closingAfterWrites = false
                stop()
                return
            }
            /* any other word took its place in the count and did not go: the link cannot carry the next one. Nor after the
             * payment itself: its sealed pieces spent their places too, and a held link kept after it answered nothing more
             * (neon audit 2026-11-25, FOXY-MED-82) */
            if ((failed == TapWriteFailure.LET_LINK_GO || failed == TapWriteFailure.PAYMENT_LOST) && !finished) {
                say("that word took its place in the count and did not go; letting this link go and making another")
                linked = false
                retry("a word did not get through")
            }
            return
        }
        if (ackOut && outgoing.isEmpty) {
            ackOut = false
            say("the receiver was told the change was kept")
        }
        // the piece that went was the one in flight; the next one says whether it is the question's
        outgoing.written()
        againOut = false
        if (closingAfterWrites && outgoing.isEmpty) {
            closingAfterWrites = false
            stop()
            return
        }
        // a payment of many pieces says how far it has got
        if (sendDone != null && sendPieces > 12) {
            sentSaid.step(sendPieces - outgoing.count, sendPieces)?.let {
                progress = it
                onStage(TapStage.SENDING)
            }
        }
        pumpWrites()
    }

    // MARK: the payment, over the link that is already open

    /** Hand the payment to the receiver; [then] is told once what became of it. */
    fun send(body: String, then: (Handover) -> Unit) {
        if (sendDone != null) {
            then(Handover.Lost("A payment is already going over."))
            return
        }
        val made = session
        if (!linked || made == null || !radio.connected) {
            then(Handover.Lost("That phone is no longer connected."))
            return
        }
        /* Sealed only with the session whose code is on the screen: any other is a phone the person never saw a code for,
         * and the payment goes the way a lost link's does, to the request's own transport (B4-H01). */
        if (!offered.seals(made)) {
            say("this link is not the one whose code was shown; not sealing the payment to it")
            then(Handover.Lost("That phone is no longer connected."))
            return
        }
        // the size first, sealed first, when it will take a while; never for an ordinary payment
        val wire = made.paymentWireEstimate(body)
        val countBefore = made.sealedCount
        val size = if (wire > SAY_SIZE_ABOVE && body.toByteArray(Charsets.UTF_8).size <= TapCrypto.MOST_PAYMENT_TOTAL) {
            made.sealPaymentSize(wire)
        } else {
            null
        }
        val frames = made.sealPaymentFrames(body) ?: run {
            /* A size (or a first part) took its place in the count as it was sealed, and nothing went: every later word
             * would be sealed ahead of what the receiver expects and would not open there. A place is never given back,
             * so the held link goes, as for a word that did not get through (iOS 037c4058, external audit 2026-11-23;
             * any place taken, not only the size's, as the review's L3 asks). */
            if (made.sealedCount != countBefore) {
                say("the payment's size was sealed and the payment was not; letting the link go")
                endHeld("a payment that took its place in the count and did not go")
            }
            then(Handover.Lost("That payment could not be sealed."))
            return
        }
        sendDone = then
        paymentSent = true
        /* the receiver's answer (M6) is waited for, not forever (TAP-C1 b), counted from its first piece written (review
         * T6): set before that piece goes, or a payment of one piece had no clock at all (RT-TAP-H2) */
        resultWaitDue = resultWait(body)
        size?.let { write(it) }
        frames.forEach { write(it) }
        pumpWrites()
        sendPieces = outgoing.count
        progress = 0
        sentSaid = TapProgress()
    }

    /**
     * Foxy is in front or not (TapPayer.foreground). Android's clock runs on while Foxy is away, and the receiver's answer
     * may be waiting unheard: a payment's clock that came due meanwhile said it lost, the page sent the same token again
     * over the request's own way, and the person saw NOT PAID for a payment that had landed. Now it waits for the return,
     * and there for the ask-again ([askAgain]) and its own [AGAIN_WAIT]; with no ask-again it is lost after [ASK_AGAIN_ROOM]
     * (review of b4/radio round 2, M1 on Android; TapLink.swift `TapRadio.lateSend`).
     */
    fun foreground(on: Boolean) {
        away = !on
        if (!on || !lateWhileAway) return
        lateWhileAway = false
        if (sendDone == null) return
        say("back with a payment whose answer came due while Foxy was away; the ask-again decides")
        giveUpTimer?.cancel()
        giveUpTimer = clock.after(ASK_AGAIN_ROOM) {
            if (sendDone != null && againTimer == null) retry("no answer to the payment, nor an ask-again after Foxy came back")
        }
    }

    private var away = false
    private var lateWhileAway = false

    /** The payment's answer is due: lost, unless Foxy is away, when the return decides ([foreground]). */
    private fun resultDue() {
        if (sendDone == null) return
        if (away) {
            lateWhileAway = true
            say("no answer to the payment yet, and Foxy is away; the return's ask-again decides")
            return
        }
        retry("no answer to the payment")
    }

    private fun finishSend(how: Handover) {
        val tell = sendDone
        sendDone = null
        // a wait never armed is not left for the next word (an M12, an M8) to arm in its place (RT-TAP-H2)
        resultWaitDue = null
        againTimer?.cancel()
        againTimer = null
        tell?.invoke(how)
    }

    /**
     * Foxy is back in front with a payment handed over on this link: whatever
     * the receiver said meanwhile may be gone, so it is asked for again (M12),
     * and the receiver has [AGAIN_WAIT] seconds to answer.
     */
    fun askAgain() {
        val now = clock.now()
        val made = session ?: return
        if (!paymentSent || !linked || now - askedAgainAt <= AGAIN_EVERY || !radio.connected) return
        askedAgainAt = now
        incoming = TapProtocol.Bytes()
        val sealed = made.sealAgain() ?: return
        say("back in front with a payment handed over; asking the receiver to say it again")
        // marked as the question piece by piece, behind whatever is still going out
        write(sealed, question = true)
        if (sendDone == null) return
        againTimer?.cancel()
        againTimer = clock.after(AGAIN_WAIT) {
            if (sendDone == null) return@after
            say("the receiver did not say what became of it after Foxy came back")
            finishSend(Handover.Lost("That phone did not answer after Foxy came back."))
            // and the held link with it, so the payer looks again (review of 2026-11-23, T2)
            endHeld("no answer after Foxy came back")
        }
    }
}
