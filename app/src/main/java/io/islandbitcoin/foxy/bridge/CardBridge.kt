package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.flashcard.CardTimes
import io.islandbitcoin.foxy.keychain.CardOwner

/**
 * A card that holds ecash, held to the phone: the session actions of
 * Foxy/Bridge/FoxyBridge+Flashcard.swift (getfoxy/iOS 8df0bb1), ported.
 *
 * Six actions for the session, and one session at a time. The page opens a
 * session (`cardBegin`), talks to the card through it (`cardSend`, and
 * several commands at once with `cardSendMany`), may change
 * the line of text on the phone's sheet (`cardSay`), looks for a card that left
 * part way (`cardAgain`), and closes it (`cardEnd`). What it may say to the
 * card is [CardGate]'s to decide, command by command: this app's applet,
 * chosen by name, and then that applet's own instructions. Nothing a card says
 * or is told is kept or logged here. One of the commands carries the card's PIN.
 *
 * The session ends by itself when the page closes it, when the person cancels
 * the sheet, after a minute with no card, and when Foxy leaves the foreground
 * ([putAway]). How the session reports itself to the page is the `_card` push
 * ([CardGate.progressScript]), only while it is the session in hand.
 *
 * The link is the host's ([PageHost.cardLink]): the radio on a phone, the card
 * simulator in a debug build without one, none in the JVM tests unless a test
 * gives one. Main thread.
 */
class CardBridge(
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    /**
     * The owner key's rule (Build 26): each session begun and ended is told it, and
     * every answer the card gives in the session in hand is handed to it
     * ([CardOwnerGate.saw]) before the page hears it, so what the owner key signs
     * unasked is held to what the card itself said.
     */
    private val gate: CardOwnerGate = CardOwnerGate(CardKept.Memory()) { System.nanoTime() / 1_000_000 },
    /**
     * Whether this build times a card's commands (`cardTimes`, CardTimes): a test build (debug), as iOS times in Debug
     * and TestFlight; never a release build, which answers "off" and measures nothing.
     */
    private val timedBuild: Boolean = false,
) {
    companion object {
        val ACTIONS = setOf("cardBegin", "cardSend", "cardSendMany", "cardSay", "cardAgain", "cardEnd", "cardTimes", "cardAuthNonce", "cardOwnerNeedsProof", "cardTapReady")

        /** `cardAuthNonce` where the platform gave no random bytes (FoxyBridge+Flashcard.swift `handleCardAuthNonce`). */
        const val NO_RANDOM = "No random bytes for the card."

        private val random = java.security.SecureRandom()

        /** `cardTimes` in a release build. */
        const val TIMES_OFF = "off"

        const val NOT_A_COMMAND = "That is not a command for a card."
        const val NOT_FOXYS = "That is not a command Foxy sends to a card."

        /** The sheet's line when the page gives none (FoxyBridge+Flashcard.swift); a phone's antenna is on its back. */
        const val BEGIN_LINE = "Hold the card to the back of the phone"
        const val AGAIN_LINE = "Hold the card here again"
    }

    /** A test build's time for each command of the session open (CardTimes): begun again at each session. */
    private var cardTimes = CardTimes()

    /**
     * {}: the time of each command of the last session, as CardTimes.json gives it, once; begun again empty. Refused
     * ("off") in a release build, which keeps none (FoxyBridge+Flashcard.swift `handleCardTimes`).
     */
    private fun times(id: String) {
        host.post {
            if (!timedBuild) return@post resolve(id, null, TIMES_OFF)
            val text = cardTimes.json()
            cardTimes = CardTimes()
            resolve(id, text, null)
        }
    }

    /** The session in hand, and whether its applet has answered that it was chosen. */
    private var link: CardLink? = null
    private var selected = false

    /** Nothing chosen: a new session, a card looked for again, a session ended. */
    private fun unchoose() {
        selected = false
        unchosen++
    }

    /** One more each time the applet is not chosen any more ([unchoose]): a batch's answers after it are not the rule's to read. */
    private var unchosen = 0

    /**
     * A command came back with no answer (the card left, LOST): the applet is not chosen any more, and what the card
     * said in this tap (its grant, limits, key) is not kept for a signature asked before the page looks again
     * (audit 2026-11-23, AND-H11; NfcCardLink drops the card itself).
     */
    private fun lost() {
        unchoose()
        gate.again()
        // and an answer to a command sent behind the lost one (pipelined) is not the rule's to read (FOXY-MED-79)
        tap++
    }

    /** Whether an answer to `current` in tap `mine` is one the owner key's rule may read: the card still in hand. */
    private fun readable(current: CardLink, mine: Int) = link === current && tap == mine

    /**
     * Which card the session is talking to: one more each time a card is
     * looked for ([begin], [again]). A SELECT answered after the look moved on
     * was answered by the card that left, and chooses nothing for the next one,
     * which may be another card altogether (a bank card, a transit card).
     */
    private var tap = 0

    /** Whether a session is open (the tests). */
    val open: Boolean get() = link != null

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "cardBegin" -> begin(id, body)
            "cardSend" -> send(id, body)
            "cardSendMany" -> sendMany(id, body)
            "cardSay" -> say(id, body)
            "cardAgain" -> again(id, body)
            "cardEnd" -> end(id, body)
            "cardTimes" -> times(id)
            "cardAuthNonce" -> authNonce(id)
            "cardOwnerNeedsProof" -> needsProof(id, body)
            "cardTapReady" -> tapReady(id)
            else -> error("not a card action: $action")
        }
    }

    /**
     * {text}: open the phone's card sheet with this line on it. Answers "ok"
     * when a card is there to talk to, and otherwise why not: no NFC, the
     * sheet dismissed, or nobody held a card up.
     */
    private fun begin(id: String, body: Map<String, Any?>) {
        val text = CardGate.line(body["text"] as? String)
        host.post {
            // one at a time: a session the page left open is closed before the next opens
            link?.let { old ->
                link = null
                unchoose()
                gate.sessionEnded()
                old.end(null, null)
            }
            val made = host.cardLink()
            if (made == null) {
                resolve(id, null, CardLinkError.UNAVAILABLE.words)
                return@post
            }
            link = made
            unchoose()
            tap++
            /* A test build times each command for the tap's log line (CardTimes: the instruction, P1, the status word and the
             * tag's time, never the data). A release build sets no measure on the link, and nothing is timed or kept. */
            cardTimes = CardTimes()
            if (timedBuild) made.timed = { apdu, answer, took -> if (link === made) cardTimes.note(apdu, answer, took) }
            // the keeper's yeses given since the last session are for this one (cardOwnerApprove)
            gate.sessionBegan()
            made.onGone = {
                if (link === made) {
                    link = null
                    unchoose()
                    gate.sessionEnded()
                }
            }
            // what the sheet shows, shown on the page too: only while this is the session in hand
            made.onProgress = { stage, said ->
                if (link === made) CardGate.progressScript(stage, said)?.let { host.evaluate(it) }
            }
            made.begin(text.ifEmpty { BEGIN_LINE }) { why ->
                if (why != null) {
                    // interrupted: a cardAgain took this wait's place, and the session goes on
                    if (link === made && why != CardLinkError.INTERRUPTED) {
                        link = null
                        // no card: the session's yeses go with it
                        gate.sessionEnded()
                    }
                    resolve(id, null, why.words)
                } else {
                    resolve(id, "ok", null)
                }
            }
        }
    }

    /**
     * {apdu}: one command for the card, as hex. Answers the card's reply as hex,
     * its two status bytes last. Refused, with nothing sent, when it is not a
     * command this app sends to its own applet.
     */
    private fun send(id: String, body: Map<String, Any?>) {
        val apdu = (body["apdu"] as? String)?.let { CardGate.bytes(it) }
        if (apdu == null) return resolve(id, null, NOT_A_COMMAND)
        host.post {
            val current = link
            if (current == null) {
                resolve(id, null, CardLinkError.LOST.words)
                return@post
            }
            if (!CardGate.allows(apdu, selected)) {
                resolve(id, null, NOT_FOXYS)
                return@post
            }
            // a claim for this phone's own owner key only, and no more wrong PINs than a person types (FOXY-HIGH-18)
            gate.refusal(apdu)?.let { why ->
                resolve(id, null, why)
                return@post
            }
            val session = gate.session
            val choosing = CardGate.read(apdu) == CardGate.Command.Select
            val mine = tap
            /* A SELECT on its way: nothing is chosen until it answers, and the card drops its owner's grant whatever it
             * answers, so a command sent behind it (the page timed out and sent another) never runs as chosen and
             * granted on what the last SELECT left (audit 2026-11-23, AND-H11; iOS build 3's nil-SELECT clear). */
            if (choosing) {
                unchoose()
                gate.selected(true)
            }
            current.send(apdu) { answer, why ->
                if (answer == null) {
                    // the card left mid-command: nothing chosen and nothing it said kept, until the page looks again (AND-H11)
                    if (readable(current, mine)) lost()
                    resolve(id, null, (why ?: CardLinkError.LOST).words)
                } else {
                    // chosen, or chosen again and refused, or a card whose software this phone does not read: what the
                    // card last said, so long as it is still the card in hand (no cardAgain since it was asked)
                    if (choosing && link === current && tap == mine) {
                        selected = CardGate.chosen(answer)
                        // chosen again: the card has dropped its owner's grant, and so does what this phone keeps of it (NFC-H1)
                        gate.selected(selected)
                    }
                    gate.answered(apdu, answer, session)
                    // what the card said of its key, its limits and its record, for what the owner key signs unasked
                    if (readable(current, mine)) gate.saw(apdu, answer)
                    resolve(id, CardGate.hex(answer), null)
                }
            }
        }
    }

    /**
     * {apdus}: several commands for the card, sent back to back with no trip to the page
     * between them, as hex (FoxyBridge+Flashcard.swift `handleCardSendMany`). Answers each
     * reply as hex, in order, joined by commas; it stops after the first reply that is not
     * 9000 (that reply is the last), and ends with `lost` where the card left part way.
     * Refused, with nothing sent, where any one is not a command this app sends to its own
     * applet once chosen ([CardGate.batch], [CardGate.allows]): a card's reads, its load and
     * its change, and nothing that needs the page to look at an answer before the next. A link
     * that carries a batch itself does it in one trip off the main thread ([sendBatch]).
     */
    private fun sendMany(id: String, body: Map<String, Any?>) {
        val raw = body["apdus"] as? List<*> ?: emptyList<Any?>()
        // every entry a string, or none is sent: a list with something else in it is not counted short and sent in part
        val hexes = raw.filterIsInstance<String>()
        host.post {
            val current = link
            if (current == null) {
                resolve(id, null, CardLinkError.LOST.words)
                return@post
            }
            val apdus = if (hexes.size == raw.size) CardGate.batch(hexes, selected) else null
            if (apdus == null || apdus.size != raw.size || !apdus.all { CardGate.allows(it, selected) }) {
                resolve(id, null, NOT_FOXYS)
                return@post
            }
            val session = gate.session
            val mine = tap
            if (current.batches) return@post sendBatch(id, current, apdus, session, mine)
            val answers = ArrayList<ByteArray>()
            fun next(i: Int) {
                if (i >= apdus.size) return resolve(id, CardGate.batchAnswer(answers, lost = false), null)
                // the card looked for again, the session ended or the applet not chosen any more: nothing more is sent
                if (link !== current || tap != mine || !selected) {
                    return if (answers.isEmpty()) resolve(id, null, CardLinkError.LOST.words)
                    else resolve(id, CardGate.batchAnswer(answers, lost = true), null)
                }
                // each checked as it goes, as one sent alone is (FOXY-HIGH-18)
                gate.refusal(apdus[i])?.let { why ->
                    return if (answers.isEmpty()) resolve(id, null, why) else resolve(id, CardGate.batchAnswer(answers, lost = false), null)
                }
                current.send(apdus[i]) { answer, why ->
                    if (answer == null) {
                        if (readable(current, mine)) lost()
                        if (answers.isEmpty()) resolve(id, null, (why ?: CardLinkError.LOST).words)
                        else resolve(id, CardGate.batchAnswer(answers, lost = true), null)
                        return@send
                    }
                    gate.answered(apdus[i], answer, session)
                    if (readable(current, mine)) gate.saw(apdus[i], answer)
                    answers.add(answer)
                    if (!CardGate.succeeded(answer)) return@send resolve(id, CardGate.batchAnswer(answers, lost = false), null)
                    next(i + 1)
                }
            }
            next(0)
        }
    }

    /**
     * The batch on a link that carries it itself ([CardLink.sendBatch], PERF-CARD-08): every command checked by the owner
     * key's rule here first ([CardOwnerGate.refusal]: none a batch may carry is refused, PIN checks and claims never go in
     * one), then sent back to back off the main thread, each through [CardGate.allows] as it goes; the answers handed to
     * the rule in the order sent, on the main thread, before the page hears any of them.
     */
    private fun sendBatch(id: String, current: CardLink, apdus: List<ByteArray>, session: Int, mine: Int) {
        for (apdu in apdus) gate.refusal(apdu)?.let { why -> return resolve(id, null, why) }
        val chosen = unchosen
        current.sendBatch(apdus, allows = { CardGate.allows(it, selected = true) }) { answers, why ->
            // a SELECT the page sent while the batch was on the card has dropped what the rule kept: answers from before it are not read
            val read = readable(current, mine) && unchosen == chosen
            for (i in answers.indices) {
                gate.answered(apdus[i], answers[i], session)
                if (read) gate.saw(apdus[i], answers[i])
            }
            // the card left mid-batch: nothing chosen and nothing it said kept, as for one command (AND-H11)
            if (why != null && readable(current, mine)) lost()
            when {
                why == null -> resolve(id, CardGate.batchAnswer(answers, lost = false), null)
                answers.isEmpty() -> resolve(id, null, (why ?: CardLinkError.LOST).words)
                else -> resolve(id, CardGate.batchAnswer(answers, lost = true), null)
            }
        }
    }

    /**
     * {text}: the card left part way through, and the sheet stays up and looks
     * for it again, with this line on it. Answers "ok" when a card is there to
     * talk to (chosen afresh: the applet is chosen again before anything else),
     * and otherwise why not.
     */
    private fun again(id: String, body: Map<String, Any?>) {
        val text = CardGate.line(body["text"] as? String)
        host.post {
            val current = link
            if (current == null) {
                resolve(id, null, CardLinkError.CANCELLED.words)
                return@post
            }
            unchoose()
            tap++
            // perhaps another card: what the last one said is not this one's
            gate.again()
            cardTimes.lookedAgain()
            current.again(text.ifEmpty { AGAIN_LINE }) { why ->
                if (why != null) {
                    // interrupted: a later cardAgain took this wait's place, and the session goes on
                    if (link === current && why != CardLinkError.INTERRUPTED) {
                        link = null
                        gate.sessionEnded()
                    }
                    resolve(id, null, why.words)
                } else {
                    resolve(id, "ok", null)
                }
            }
        }
    }

    /**
     * {} → 32 hex: sixteen random bytes (SecureRandom) for the card held to prove its key (AUTH) over, in this tap
     * (iOS 35e29be8, external audit 2026-11-23, B3-H7). Kept in the tap's `seen` and used by the AUTH answer that follows
     * ([CardOwnerGate.saw], CardOwner.authProved), once; gone with the tap. Only for the card held, in an open session,
     * once it gave its key (GET_KEY); refused with LOST otherwise. An AUTH over bytes the page chose still answers the
     * page, and proves nothing to the phone.
     */
    /**
     * {key} → {"needs": true|false}: whether a read of this card that asks no proof of its key should ask it after all
     * (CardOwner.needsProof; iOS `handleCardOwnerNeedsProof`, review of b32/ios-native R2). Read only, from what the phone
     * keeps for the card and what this tap proved; nothing is changed. The key: 66 hex characters, 02 or 03, else "bad request".
     */
    private fun needsProof(id: String, body: Map<String, Any?>) {
        val key = CardOwner.key(body["key"]) ?: return resolve(id, null, "bad request")
        host.post { resolve(id, if (gate.needsProof(key)) """{"needs":true}""" else """{"needs":false}""", null) }
    }

    private fun authNonce(id: String) {
        host.post {
            if (link == null) return@post resolve(id, null, CardLinkError.LOST.words)
            val nonce = try {
                gate.authNonce { random.nextBytes(it) } ?: return@post resolve(id, null, CardLinkError.LOST.words)
            } catch (e: RuntimeException) {
                return@post resolve(id, null, NO_RANDOM)
            }
            resolve(id, CardGate.hex(nonce), null)
        }
    }

    /**
     * {}: the page has registered `FoxyWallet._cardTapped` (bootWallet), so a card tap that launched Foxy, or came while it
     * booted, is told now rather than at the next 300 ms ask (PERF-CARD-13). It only moves the ask forward: whether the
     * page acts on it, behind its lock screen or not, is the page's as before. Always "ok".
     */
    private fun tapReady(id: String) {
        host.post {
            host.cardTapReady()
            resolve(id, "ok", null)
        }
    }

    /** {text}: the line on the phone's sheet, changed while a session is open. */
    private fun say(id: String, body: Map<String, Any?>) {
        val text = CardGate.line(body["text"] as? String)
        host.post {
            link?.say(text)
            resolve(id, "ok", null)
        }
    }

    /**
     * {outcome?, text} or {outcome?, error}: close the sheet, with a tick and a word, or with the
     * "!" and a line that says what to do next. The tick is only where the page says the tap
     * finished what it was for (CardGate.endMark, Build 27). Also how the page takes down a
     * sheet still waiting for a card.
     */
    private fun end(id: String, body: Map<String, Any?>) {
        val failed = body["error"] as? String
        val said = CardGate.line(failed ?: (body["text"] as? String))
        val bang = CardGate.endMark(body["outcome"] as? String, failed != null) == CardGate.EndMark.BANG
        val error: String? = if (bang) said.ifEmpty { "See the screen." } else null
        val text = if (bang) "" else said
        host.post {
            val current = link
            // the link tells the page it has ended while it is still the session in hand
            current?.end(error, text)
            link = null
            unchoose()
            gate.sessionEnded()
            resolve(id, "ok", null)
        }
    }

    /** Foxy left the foreground: the session ends, as iOS's does (CardLink.swift `wentAway`). Main thread. */
    fun putAway() {
        link?.putAway()
    }

    /**
     * Foxy really put away (PutAway, not the activity's stop under Foxy's own screen-lock question): the keeper's yeses
     * go too (audit 2026-11-23). Main thread.
     */
    fun letGo() {
        gate.putAway()
    }

    /** The page went: its session goes with it, with nothing told to a page that is not there. Main thread. */
    fun pageGone() {
        /* no card session left open for a page that is gone: its sheet is closed, no answer from its card reaches the next
         * page (`tap`), what its card said goes, and the keeper's yeses given for it are not the next page's (iOS 64b732e3,
         * red team 2026-11-22 M5) */
        val current = link
        link = null
        unchoose()
        tap += 1
        gate.pageGone()
        if (current != null) {
            current.onProgress = null
            current.end(null, null)
        }
    }
}
