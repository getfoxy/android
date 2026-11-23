package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.AtomicWrite
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import java.io.File
import java.io.IOException

/**
 * Where the moves and lifts the keeper said yes to are kept between taps, and the
 * cards this phone has seen take an owner, and the sats a bitcoin card's dollar
 * figures were set at (iOS keeps them in the Keychain, this device only: `CardMoves`,
 * `CardLifts`, `CardsSetUp`, `CardPegs` in NativeSeedBridge.swift).
 * On a phone, four small files in `noBackupFilesDir`, written whole or not at
 * all, gone with the app; the page cannot reach them.
 */
interface CardKept {
    fun read(name: String): String?

    /**
     * null deletes. Whether it was done: the text is there to be read back (or the
     * list is gone). A list the phone could not keep is never taken as kept.
     */
    fun write(name: String, text: String?): Boolean

    class Files(private val dir: File) : CardKept {
        private fun file(name: String): File {
            require(name == MOVES || name == LIFTS || name == SETUP || name == PEGS) { "not a card file" }
            return File(dir, "$name.json")
        }

        override fun read(name: String): String? = try {
            val f = file(name)
            if (f.isFile) f.readText(Charsets.UTF_8) else null
        } catch (e: IOException) {
            null
        }

        override fun write(name: String, text: String?): Boolean {
            val f = file(name)
            return try {
                if (text == null) {
                    if (f.exists() && !f.delete()) {
                        Log.line("[foxy] card: a kept list could not be removed")
                        false
                    } else {
                        true
                    }
                } else {
                    AtomicWrite.write(f, text.toByteArray(Charsets.UTF_8))
                    // read back: a full disk or a file system that lies is not a list kept
                    val back = read(name) == text
                    if (!back) Log.line("[foxy] card: a kept list did not read back as written")
                    back
                }
            } catch (e: IOException) {
                Log.line("[foxy] card: a kept list could not be written (${e.javaClass.simpleName})")
                false
            } catch (e: SecurityException) {
                Log.line("[foxy] card: a kept list could not be written (${e.javaClass.simpleName})")
                false
            }
        }
    }

    /** For the JVM tests, and a bridge made with nothing else. */
    class Memory : CardKept {
        val files = HashMap<String, String>()
        override fun read(name: String): String? = files[name]
        override fun write(name: String, text: String?): Boolean {
            if (text == null) files.remove(name) else files[name] = text
            return true
        }
    }

    companion object {
        const val MOVES = "foxy.card.moves"
        const val LIFTS = "foxy.card.lifts"
        /** The keys of the cards this phone has seen take an owner (SET_OWNER answered 9000), as hex, the newest last. */
        const val SETUP = "foxy.card.setup"
        /** A bitcoin card's figures set in dollars, as sats at the moment they were chosen (CardOwner.Peg), by card (Build 27). */
        const val PEGS = "foxy.card.pegs"
    }
}

/**
 * The keeper's yes as the phone holds it, and the owner key's rule for every
 * label but load: the port of NativeSeedBridge.swift's `cardOwnerAllows`,
 * `dropSpentCardApprovals`, `cardSessionBegan`/`Ended`, `cardSaw`, and the four
 * kept lists `CardMoves`, `CardLifts`, `CardsSetUp` and `CardPegs` (iOS Build 27,
 * ca41d6c9: a Cashu Card of 2.3).
 *
 * The yeses ([approvals]) are given before a card session (`cardOwnerApprove`)
 * and are for the next one to begin; each ends with that session, or after 90 s
 * (a lift's, once its session has begun, lasts the session); four at the most.
 * What the card said in the session ([seen]) is only what the phone carried
 * from the card itself ([saw]): the page cannot write it. Every method is
 * synchronized: the bridge calls it from the main thread, the tests from theirs.
 */
class CardOwnerGate(
    private val kept: CardKept,
    /**
     * The clock a yes's 90 seconds are counted on, in ms: on a phone
     * `SystemClock.elapsedRealtime()` (WebHost), which keeps counting while the phone
     * sleeps, as iOS's wall time does, and which a change of the phone's time does not
     * move. A clock that stopped in sleep would let a yes given before an hour asleep
     * bind to the first session after it.
     */
    private val clock: () -> Long,
) {
    /** The yeses, each with the session it is for (null: the next to begin). */
    val approvals = ArrayList<Pair<CardOwner.Approval, Int?>>()
    var session = 0
        private set
    var sessionOpen = false
        private set
    var seen = CardOwner.Seen()

    /** A question about a card is up: another is refused. */
    var asking = false

    /**
     * Which page the yeses are for: one more each time the page starts loading
     * ([pageStarted]). A question asked by the page before is no yes for the page after.
     */
    var page = 0
        private set

    @Synchronized
    fun now(): Long = clock()

    /**
     * A yes given: the command's own and its lift's (CardOwner.split); a move kept on the
     * phone, the rest for the next session. False, with nothing kept, where a move could
     * not be kept on the phone: the keeper is told nothing was changed.
     */
    @Synchronized
    fun approved(approval: CardOwner.Approval): Boolean {
        val parts = CardOwner.split(approval)
        // the moves first: one that cannot be kept keeps nothing of this yes
        for (one in parts) if (one.keep && !keepMove(one)) {
            Log.line("[foxy] card: a move could not be kept on the phone; the yes is not kept")
            return false
        }
        for (one in parts) if (!one.keep) {
            // for the next card session: one already open is not it
            approvals.add(one to null)
            while (approvals.size > MOST_APPROVALS) approvals.removeAt(0)
        }
        return true
    }

    /**
     * The page has started loading (a reload included, which keeps this bridge): the
     * yeses given to the page before are dropped, bound or not. Moves and lifts kept on
     * the phone stay: they are for a card, not a page.
     */
    @Synchronized
    fun pageStarted() {
        page += 1
        approvals.clear()
    }

    /** Yeses past their 90 seconds, or bound to a session that has ended. */
    @Synchronized
    fun dropSpent(now: Long = clock()) {
        approvals.removeAll { (a, s) ->
            (now - a.at > CardOwner.APPROVAL_LIFE_MS && !(a.lift && s != null)) || (s != null && (s != session || !sessionOpen))
        }
    }

    /** A card session begins: yeses given since the last one are for it, and what the last card said is forgotten. */
    @Synchronized
    fun sessionBegan() {
        session += 1
        sessionOpen = true
        seen = CardOwner.Seen()
        dropSpent()
        for (i in approvals.indices) if (approvals[i].second == null) approvals[i] = approvals[i].first to session
    }

    /** The session has ended, for any reason: its yeses go with it. */
    @Synchronized
    fun sessionEnded() {
        sessionOpen = false
        seen = CardOwner.Seen()
        dropSpent()
    }

    /**
     * The card answered a SELECT of the applet in this tap ([CardOwner.seenAfterSelect], iOS 51ad6121, NFC-H1): chosen
     * again, it has dropped its owner's grant, and so does what this phone keeps of it (the limits the grant showed go,
     * its key stays); a SELECT it refused leaves nothing of it.
     */
    @Synchronized
    fun selected(chosen: Boolean) {
        seen = CardOwner.seenAfterSelect(seen, chosen)
    }

    /** Whether the owner key signs a load: for the card held, in a session open now (CardOwner.loadSigns, iOS 64b732e3, M5). */
    @Synchronized
    fun loadSigns(request: CardOwner.SignRequest): Boolean = CardOwner.loadSigns(request, seen, sessionOpen)

    /**
     * The page is gone (iOS 64b732e3, red team 2026-11-22 M5): its session ends, what its card said goes, and the keeper's
     * yeses given for it are not the next page's.
     */
    @Synchronized
    fun pageGone() {
        sessionEnded()
        approvals.clear()
    }

    /**
     * The sheet looks for a card again: perhaps another card, so what the last one said is not this one's, and a lift's
     * yes that named no card is not that other card's (audit 2026-11-23).
     */
    @Synchronized
    fun again() {
        seen = CardOwner.Seen()
        approvals.removeAll { (a, _) -> a.lift && a.card == null }
    }

    /** Foxy put away (audit 2026-11-23): the keeper's yeses given before it are not left for whoever holds the phone after. */
    @Synchronized
    fun putAway() {
        approvals.clear()
    }

    /**
     * An answer the card gave in this session, kept where it says the card's limits,
     * its key or its record (CardOwner.Seen). Only answers that end 9000, and the
     * owner's grant on a card of 2.3, which answers 6200 (the grant given, nothing written).
     */
    @Synchronized
    fun saw(command: ByteArray, answer: ByteArray) {
        if (command.size < 4 || answer.size < 2) return
        val grantGiven = (command[1].toInt() and 0xff) == 0x45 && answer.size == 2 &&
            answer[0] == 0x62.toByte() && answer[1] == 0x00.toByte()
        if (!grantGiven && (answer[answer.size - 2] != 0x90.toByte() || answer[answer.size - 1] != 0x00.toByte())) return
        val body = answer.copyOfRange(0, answer.size - 2)
        when (command[1].toInt() and 0xff) {
            0x01 -> {
                CardOwner.limitsSeen(body, seen.granted)?.let { limits ->
                    seen.limits = limits
                    // a lift kept for this card that this answer shows it holding again is done with: from this answer's own figures alone
                    seen.key?.let { settleLift(it, limits) }
                }
                if (CardOwner.unownedSeen(body)) seen.unowned = true
                if (CardOwner.ownedSeen(body)) seen.owned = true
                // the figures it said, kept as the keeper's where none are kept yet (CardOwner.figuresAdopted, AND-H10)
                seen.key?.let { adoptFigures(it) }
                // the rate the card said to its owner in this tap, which a rate written with nobody asked is held near
                CardOwner.rateSeen(body, seen.granted)?.let { rate ->
                    seen.rate = rate
                    seen.said = rate
                    seen.key?.let { adoptRate(it) }
                }
            }
            0x10 -> if (body.size == 33) {
                // another key in the same tap is another card: nothing the first one said is this one's (AND-H10, GET_KEY mid-tap)
                if (seen.key?.let { !it.contentEquals(body) } == true) seen = CardOwner.Seen()
                // whether this key has taken an owner before, as it stood when the card first gave it in this tap
                if (!(seen.key?.contentEquals(body) ?: false)) seen.setUpBefore = setUpBefore(body)
                seen.key = body
                // the rate the keeper agreed to for this card, as the phone keeps it; or the card's own, said before its key
                seen.agreed = rateAgreed(body).takeIf { it > 0 }
                adoptRate(body)
                adoptFigures(body)
            }
            // the card took an owner (SET_OWNER): its key is kept as one that has, for good
            // only SET_OWNER P1 = 0, the claim (iOS build 3 NFC-M5): another P1 takes no owner
            0x43 -> if (command[2] == 0x00.toByte()) {
                seen.key?.let { if (!keepSetUp(it)) Log.line("[foxy] card: a card that took an owner could not be noted on the phone") }
            }
            0x16 -> CardOwner.recordSeen(body)?.let { (unit, mint) ->
                seen.unit = unit
                seen.mint = mint
                // its rollover budget (00 is the default, 7) and its no-PIN window's switch, which a limit written unasked carries as they are
                val budget = body[77].toInt() and 0xff
                seen.budget = if (budget == 0) 7 else budget
                seen.window = body[87].toInt() and 0xff
            }
            // the holder's numbers written at a card's first set-up (SET_LIMIT_PIN, under the PIN, before this phone claims it):
            // the figures the keeper chose, pegged at those sats for the re-peg at a later price (CardOwner.repegged)
            // only in the tap that sets the card up (it said no owner, and its key never took one here), and never over a peg
            // kept for its key (iOS 64b732e3, H3): any other 9000 moves nothing
            0x33 -> {
                val key = seen.key
                if (key != null && command.size >= 5 && CardOwner.pegsAtSetUp(seen, keptPegs())) {
                    val length = command[4].toInt() and 0xff
                    val value = command.copyOfRange(5, minOf(command.size, 5 + length))
                    if (value.size in CardOwner.LIMIT_SIZES && !keepPeg(key, CardOwner.figures(value))) {
                        Log.line("[foxy] card: the holder's numbers could not be pegged on the phone")
                    }
                    // and the rate written with them, the rate agreed at its set-up (CardOwner.rateAgreed)
                    val rate = CardOwner.rateOf(value)
                    if (rate != null && rate > 0) {
                        if (keepRate(key, rate)) seen.agreed = rate
                        else Log.line("[foxy] card: the rate written at its set-up could not be kept on the phone")
                    }
                }
            }
            // a reset this phone signed (RESET_CARD P1 = 0): the card is nobody's, and what this phone kept for its key goes
            0x51 -> {
                val key = seen.key
                // only after this phone signed a reset for that key in this tap (CardOwner.dropsAtReset): a 9000 nobody's reset earned moves nothing
                if (command[2] == 0x00.toByte() && key != null && CardOwner.dropsAtReset(seen, key)) {
                    if (!dropSetUp(key)) Log.line("[foxy] card: a card reset could not be let go on the phone")
                    if (dropPeg(key)) seen.agreed = null
                    seen.resetSigned = null
                }
            }
            // the owner's grant (6200 on a card of 2.3; 9000 in the flows recorded before it): from here the card says its limit on one payment
            0x45 -> seen.granted = true
            // a record the card took: a move kept for it is done with
            0x32 -> seen.moveSigned?.let {
                doneMove(it)
                seen.moveSigned = null
            }
        }
    }

    /**
     * Whether the owner key signs `request` (any label but load), by iOS's rules, in
     * iOS's order: a lift against a lift's yes; what signs unasked; a put-back of a kept
     * lift; the keeper's yes for this command (used up); a move kept for this card. A yes
     * it uses is used up, a lift it signs is kept, and what the card will hold after it
     * is what the tap's next request is held to.
     */
    @Synchronized
    fun allows(request: CardOwner.SignRequest): Boolean {
        if (request.label == CardOwner.Label.LOAD) return false
        dropSpent()
        // the card held gave its key in this tap (GET_KEY), and what is signed is for it
        val key = seen.key
        if (key == null || !key.contentEquals(request.key)) {
            Log.line("[foxy] card: ${request.label.raw} not signed: it is not for the card held, as it gave its key in this tap")
            return false
        }
        val inSession: (Pair<CardOwner.Approval, Int?>) -> Boolean = { it.second == session && sessionOpen }
        val lifts = if (request.label == CardOwner.Label.SET_LIMIT) keptLifts() else emptyList()
        val pegs = if (request.label == CardOwner.Label.SET_LIMIT) keptPegs() else emptyList()
        // the yeses for this session, and where each is in what is kept
        val mine = approvals.indices.filter { inSession(approvals[it]) }
        when (val way = CardOwner.way(request, seen, mine.map { approvals[it].first }, lifts, pegs)) {
            CardOwner.Way.Lift -> {
                // kept for its session: a card of two currencies is lifted once for each, and put back between;
                // a lift whose put-back the phone could not keep is not signed (it would leave the card with no limit)
                val limits = seen.limits ?: return false
                if (!keepLift(CardOwner.Lift(request.key, limits))) {
                    Log.line("[foxy] card: its limit not lifted: what it was could not be kept on the phone to put back")
                    return false
                }
                Log.line("[foxy] card: its limit lifted against the keeper's yes before the tap; what it was is kept until it is put back")
            }
            CardOwner.Way.Unasked -> {
                // a card set up in this tap: its key is kept as one that has taken an owner, or nothing is signed for it
                if (request.label == CardOwner.Label.SET_LIMIT && seen.unowned && !keepSetUp(request.key)) {
                    Log.line("[foxy] card: set-limit not signed: the card being set up could not be noted on the phone")
                    return false
                }
                Log.line("[foxy] card: ${request.label.raw} signed unasked: it changes nothing the keeper chose")
            }
            // kept until the card is seen holding it (saw): one that never reached the card is asked again
            is CardOwner.Way.PutBack -> Log.line("[foxy] card: its limit put back as it was before it was lifted")
            is CardOwner.Way.Yes -> {
                val i = mine[way.index]
                // limits the keeper has just chosen: a lift from before them is not put back over them,
                // so one that cannot be dropped from the phone signs nothing (the yes is kept for a retry).
                // Every figure the keeper did not name was held to what it was before that lift (CardOwner.held).
                if (request.label == CardOwner.Label.SET_LIMIT && !dropLift(request.key)) {
                    Log.line("[foxy] card: set-limit not signed: a lift kept for the card could not be dropped")
                    return false
                }
                // the figures the keeper set, kept as theirs in the card's own unit (`matches` holds cents to a dollar card):
                // what a limit written with nobody asked is held to (CardOwner.repegged), on a bitcoin card within a re-peg at
                // a later price, on a dollar card exactly (AND-H10)
                val yes = approvals[i].first
                val numbers = yes.numbers
                if (request.label == CardOwner.Label.SET_LIMIT && numbers != null && !keepPeg(request.key, numbers)) {
                    Log.line("[foxy] card: set-limit not signed: the sats the keeper's figures were set at could not be kept on the phone")
                    return false
                }
                // a rate the keeper's yes named, written: the rate agreed for the card, which a rate written unasked is held near (CardOwner.rateAgreed)
                val shown = yes.rate
                if (request.label == CardOwner.Label.SET_LIMIT && shown != null && CardOwner.rateOf(request.value) == shown &&
                    !keepRate(request.key, shown)
                ) {
                    Log.line("[foxy] card: set-limit not signed: the rate the keeper agreed to could not be kept on the phone")
                    return false
                }
                if (request.label == CardOwner.Label.SET_LIMIT && shown != null && CardOwner.rateOf(request.value) == shown) seen.agreed = shown
                approvals.removeAt(i)
                Log.line("[foxy] card: ${request.label.raw} signed against the keeper's yes before the tap")
            }
            null -> if (request.label == CardOwner.Label.SET_CARD && CardOwner.useMove(keptMoves(), request, seen) != null) {
                // kept until the card takes it (SET_CARD answered 9000, saw): a record that never reached the card is signed again
                seen.moveSigned = request.key
                Log.line("[foxy] card: a move the keeper said yes to earlier is written now")
            } else {
                Log.line("[foxy] card: ${request.label.raw} not signed: the keeper said yes to nothing like it")
                return false
            }
        }
        // what the card holds once it takes this, for what is asked after it in the tap
        seen = CardOwner.seenAfter(request, seen)
        // a reset signed: only now may a RESET_CARD answered 9000 let the phone forget this card (CardOwner.dropsAtReset)
        if (request.label == CardOwner.Label.RESET) seen.resetSigned = request.key
        return true
    }

    // MARK: The kept lists (CardMoves, CardLifts, CardsSetUp)

    /** Whether this phone has seen the card with this key take an owner (CardsSetUp.has). */
    @Synchronized
    fun setUpBefore(card: ByteArray): Boolean = keptSetUp().any { it.contentEquals(card) }

    private fun keptSetUp(): List<ByteArray> {
        val text = kept.read(CardKept.SETUP) ?: return emptyList()
        val list = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return emptyList()
        return list.mapNotNull { (it as? String)?.let { h -> CardOwner.key(h) } }
    }

    /** Whether the card's key is no longer kept (a reset this phone signed: the card may be set up again under its key). */
    private fun dropSetUp(card: ByteArray): Boolean {
        val list = keptSetUp()
        if (list.none { it.contentEquals(card) }) return true
        if (!kept.write(CardKept.SETUP, Json.write(list.filter { !it.contentEquals(card) }.map { Bytes.hex(it) }))) return false
        return keptSetUp().none { it.contentEquals(card) }
    }

    /** The pegs kept (CardPegs.kept). */
    @Synchronized
    fun keptPegs(): List<CardOwner.Peg> = readList(CardKept.PEGS, ::pegOf)

    /** Whether the card's peg now holds `figures` over what it held: written, and read back (CardPegs.keep). */
    private fun keepPeg(card: ByteArray, figures: Map<CardOwner.Figure, Long>): Boolean {
        val list = keptPegs()
        val peg = (list.firstOrNull { it.card.contentEquals(card) } ?: CardOwner.Peg(card)).with(figures)
        if (!kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap)))) return false
        return keptPegs().any { it == peg }
    }

    /** Whether the card's peg now holds `rate` as the rate the keeper agreed to (CardOwner.rateAgreed): written, and read back. A rate of 0 keeps nothing (CardPegs.keep(card:rate:)). */
    private fun keepRate(card: ByteArray, rate: Long): Boolean {
        if (rate <= 0) return false
        val list = keptPegs()
        val peg = (list.firstOrNull { it.card.contentEquals(card) } ?: CardOwner.Peg(card)).withRate(rate)
        if (!kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap)))) return false
        return keptPegs().any { it == peg }
    }

    /**
     * A card this phone kept no agreed rate for (one set up before it was kept): the rate it said in this tap is taken as the
     * one agreed, at this first owner's read, so that every rate signed after it is held near it (CardOwner.rateAgreed). Not
     * once a rate was signed in this tap: a rate signed never counts as agreed (the keeper's 2026-11-19 rule).
     */
    private fun adoptRate(key: ByteArray) {
        val said = seen.said ?: return
        // and never once the pegs are full: a card pushed out of them by others is not given its own rate back unasked (iOS 6060463c)
        if (!CardOwner.seedsAgreed(key, seen, keptPegs())) return
        if (keepRate(key, said)) seen.agreed = said
        else Log.line("[foxy] card: the rate it holds could not be kept on the phone as the one agreed")
    }

    /**
     * A card's figures said to its owner's grant in this tap, kept as the keeper's where none are kept for it
     * (CardOwner.figuresAdopted): what a limit written with nobody asked is held to (CardOwner.repegged), never the
     * figures said in the tap itself (AND-H10).
     */
    private fun adoptFigures(key: ByteArray) {
        val lifted = keptLifts().any { it.card.contentEquals(key) }
        val figures = CardOwner.figuresAdopted(key, seen, keptPegs(), lifted) ?: return
        val list = keptPegs()
        val peg = (list.firstOrNull { it.card.contentEquals(key) } ?: CardOwner.Peg(key)).holding(figures)
        val ok = kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap))) && keptPegs().any { it == peg }
        if (!ok) Log.line("[foxy] card: the figures it holds could not be kept on the phone as the keeper's")
    }

    /** The rate agreed for the card, 0 for none kept (CardPegs.rate). */
    @Synchronized
    fun rateAgreed(card: ByteArray): Long = keptPegs().firstOrNull { it.card.contentEquals(card) }?.rate ?: 0L

    /** Whether no peg is kept for the card any more (CardPegs.drop). */
    private fun dropPeg(card: ByteArray): Boolean {
        val list = keptPegs()
        if (list.none { it.card.contentEquals(card) }) return true
        val rest = list.filter { !it.card.contentEquals(card) }
        return kept.write(CardKept.PEGS, if (rest.isEmpty()) null else Json.write(rest.map(::pegMap))) && keptPegs().none { it.card.contentEquals(card) }
    }

    /** Whether the card's key is kept as one that has taken an owner: written, and read back (CardsSetUp.keep). */
    private fun keepSetUp(card: ByteArray): Boolean {
        val list = keptSetUp()
        if (list.any { it.contentEquals(card) }) return true
        if (!kept.write(CardKept.SETUP, Json.write(CardOwner.keepSetUp(list, card).map { Bytes.hex(it) }))) return false
        return keptSetUp().any { it.contentEquals(card) }
    }

    @Synchronized
    fun keptMoves(): List<CardOwner.Approval> = readList(CardKept.MOVES, ::moveOf)

    @Synchronized
    fun keptLifts(): List<CardOwner.Lift> = readList(CardKept.LIFTS, ::liftOf)

    /** Whether the move is kept: written, and read back. */
    private fun keepMove(move: CardOwner.Approval): Boolean {
        if (!writeMoves(CardOwner.keepMove(keptMoves(), move))) return false
        return keptMoves().any { it.card?.contentEquals(move.card) == true }
    }

    private fun doneMove(card: ByteArray) {
        val list = keptMoves()
        if (list.none { it.card?.contentEquals(card) == true }) return
        writeMoves(list.filter { it.card?.contentEquals(card) != true })
        Log.line("[foxy] card: the move kept for it is written")
    }

    /** Whether the lift's put-back is kept: written, and read back. */
    private fun keepLift(lift: CardOwner.Lift): Boolean {
        if (!writeLifts(CardOwner.keepLift(keptLifts(), lift))) return false
        return keptLifts().any { it.card.contentEquals(lift.card) }
    }

    /** Whether no lift is kept for the card any more. */
    private fun dropLift(card: ByteArray): Boolean {
        val list = keptLifts()
        if (list.none { it.card.contentEquals(card) }) return true
        return writeLifts(list.filter { !it.card.contentEquals(card) }) && keptLifts().none { it.card.contentEquals(card) }
    }

    /** The card is seen holding these limits: a lift kept for it whose figures they are is done with. */
    private fun settleLift(card: ByteArray, limits: Map<CardOwner.Figure, Long>) {
        val list = keptLifts()
        val done: (CardOwner.Lift) -> Boolean = { it.card.contentEquals(card) && CardOwner.holds(it, limits) }
        if (list.none(done)) return
        writeLifts(list.filterNot(done))
        Log.line("[foxy] card: its limit is seen put back")
    }

    private fun <T> readList(name: String, of: (Map<*, *>) -> T?): List<T> {
        val text = kept.read(name) ?: return emptyList()
        val list = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return emptyList()
        return list.mapNotNull { (it as? Map<*, *>)?.let(of) }
    }

    private fun writeMoves(list: List<CardOwner.Approval>) =
        kept.write(CardKept.MOVES, if (list.isEmpty()) null else Json.write(list.map(::moveMap)))

    private fun writeLifts(list: List<CardOwner.Lift>) =
        kept.write(CardKept.LIFTS, if (list.isEmpty()) null else Json.write(list.map(::liftMap)))

    companion object {
        /** At most this many yeses are kept, the oldest going first. */
        const val MOST_APPROVALS = 4

        private fun hexOrNull(b: ByteArray?) = b?.let { Bytes.hex(it) }
        private fun bytesOf(v: Any?) = (v as? String)?.let { Bytes.fromHex(it) }
        private fun whole(v: Any?): Long? = (v as? Double)?.takeIf { it.isFinite() && it >= 0 && it == Math.floor(it) && it < 4_294_967_296.0 }?.toLong()

        fun moveMap(a: CardOwner.Approval): Map<String, Any?> = buildMap {
            put("label", a.label)
            hexOrNull(a.value)?.let { put("value", it) }
            hexOrNull(a.mint)?.let { put("mint", it) }
            hexOrNull(a.units)?.let { put("units", it) }
            a.figures?.let { f -> put("figures", f.map { it.raw }) }
            hexOrNull(a.card)?.let { put("card", it) }
            put("keep", a.keep)
            put("at", a.at)
            if (a.lift) put("lift", true)
        }

        fun moveOf(m: Map<*, *>): CardOwner.Approval? {
            val label = m["label"] as? String ?: return null
            if (label != CardOwner.Label.SET_CARD.raw) return null
            val card = bytesOf(m["card"]) ?: return null
            val mint = bytesOf(m["mint"]) ?: return null
            return CardOwner.Approval(
                label, bytesOf(m["value"]), mint, bytesOf(m["units"]),
                (m["figures"] as? List<*>)?.mapNotNull { (it as? String)?.let { f -> CardOwner.Figure.of(f) } },
                card, m["keep"] == true, (m["at"] as? Double)?.toLong() ?: 0L, m["lift"] == true,
            )
        }

        fun pegMap(p: CardOwner.Peg): Map<String, Any?> = buildMap {
            put("card", Bytes.hex(p.card))
            p.day?.let { put("day", it) }
            p.tap?.let { put("tap", it) }
            p.noPin?.let { put("noPin", it) }
            p.rate?.let { put("rate", it) }
            p.held?.let { h -> put("held", h.entries.associate { (f, n) -> f.raw to n }) }
        }

        fun pegOf(m: Map<*, *>): CardOwner.Peg? {
            val card = bytesOf(m["card"])?.takeIf { CardOwner.isCardKey(it) } ?: return null
            val day = if (m.containsKey("day")) whole(m["day"]) ?: return null else null
            val tap = if (m.containsKey("tap")) whole(m["tap"]) ?: return null else null
            val noPin = if (m.containsKey("noPin")) whole(m["noPin"]) ?: return null else null
            // a peg kept before it held a rate reads with none
            val rate = if (m.containsKey("rate")) whole(m["rate"]) ?: return null else null
            // figures held as the card had them (AND-H10); a peg kept before them reads with none
            val held = if (m.containsKey("held")) {
                val raw = m["held"] as? Map<*, *> ?: return null
                raw.entries.associate { (k, v) -> (CardOwner.Figure.of(k as? String ?: return null) ?: return null) to (whole(v) ?: return null) }
            } else {
                null
            }
            return CardOwner.Peg(card, day, tap, noPin, rate, held)
        }

        fun liftMap(l: CardOwner.Lift): Map<String, Any?> = buildMap {
            put("card", Bytes.hex(l.card))
            put("day", l.day)
            l.tap?.let { put("tap", it) }
            l.noPin?.let { put("noPin", it) }
        }

        fun liftOf(m: Map<*, *>): CardOwner.Lift? {
            val card = bytesOf(m["card"])?.takeIf { CardOwner.isCardKey(it) } ?: return null
            val day = whole(m["day"]) ?: return null
            val tap = if (m.containsKey("tap")) whole(m["tap"]) ?: return null else null
            val noPin = if (m.containsKey("noPin")) whole(m["noPin"]) ?: return null else null
            return CardOwner.Lift(card, day, tap, noPin)
        }
    }
}
