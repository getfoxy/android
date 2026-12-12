package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.flashcard.CardGate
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

    /** What reading a kept list found: no list, its text, or a read that failed (iOS SeedStore's `.absent`, `.found`, `.failed`). */
    sealed class Loaded {
        object Absent : Loaded()
        class Found(val text: String) : Loaded()
        object Failed : Loaded()
    }

    /**
     * The list's text, none, or a read that failed: a list read as none when the phone would not give it, then saved with
     * one change, wrote over every other card's record (iOS 2b37ae2b, CRD-H4). A store that cannot fail says none for null.
     */
    fun load(name: String): Loaded = read(name)?.let { Loaded.Found(it) } ?: Loaded.Absent

    /**
     * null deletes. Whether it was done: the text is there to be read back (or the
     * list is gone). A list the phone could not keep is never taken as kept.
     */
    fun write(name: String, text: String?): Boolean

    /** Anything kept in memory of the lists is let go: the next read is the store's ([Cached]). */
    fun forget() {}

    /**
     * The lists over [inner], kept in memory once read (PERF-CARD-11): the owner key's rule reads them on every answer a
     * card gives in a tap (CardOwnerGate.saw), and each read was a file read and a JSON parse on the main thread. A list
     * is read from the store the first time it is asked for, and kept, under a lock. Every write still goes to the store
     * and is read back there: the list is let go before the write and not kept again until the read after it, so the
     * read-back that follows a write is the store's. A write that fails lets every list go. A read that fails keeps
     * nothing, so the next read asks the store again and the rule fails closed as before. [forget] (the seed changed or
     * wiped) lets everything go. One for the process, so every page's rule reads the same lists.
     */
    class Cached(private val inner: CardKept) : CardKept {
        private val lock = Any()
        private val lists = HashMap<String, Loaded>()

        override fun read(name: String): String? = (load(name) as? Loaded.Found)?.text

        override fun load(name: String): Loaded = synchronized(lock) {
            lists[name]?.let { return it }
            val got = inner.load(name)
            if (got !is Loaded.Failed) lists[name] = got
            got
        }

        override fun write(name: String, text: String?): Boolean = synchronized(lock) {
            lists.remove(name)
            val done = inner.write(name, text)
            if (!done) lists.clear()
            done
        }

        override fun forget() = synchronized(lock) { lists.clear() }
    }

    class Files(private val dir: File) : CardKept {
        private fun file(name: String): File {
            val list = name.replace(Regex("\\.broken[0-9]?$"), "")
            require(list == MOVES || list == LIFTS || list == SETUP || list == PEGS) { "not a card file" }
            return File(dir, "$name.json")
        }

        override fun read(name: String): String? = (load(name) as? Loaded.Found)?.text

        override fun load(name: String): Loaded = try {
            val f = file(name)
            when {
                f.isFile -> Loaded.Found(f.readText(Charsets.UTF_8))
                // something there that is no file, or a folder the phone will not list: not known, never none
                f.exists() -> Loaded.Failed
                else -> Loaded.Absent
            }
        } catch (e: IOException) {
            Log.line("[foxy] card: a kept list could not be read (${e.javaClass.simpleName})")
            Loaded.Failed
        } catch (e: SecurityException) {
            Log.line("[foxy] card: a kept list could not be read (${e.javaClass.simpleName})")
            Loaded.Failed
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
        /** Lists whose reads fail (the tests: a phone that will not give a file). */
        val unreadable = HashSet<String>()
        /** Lists whose writes are refused (the tests: a full disk). */
        val unwritable = HashSet<String>()
        override fun read(name: String): String? = if (name in unreadable) null else files[name]
        override fun load(name: String): Loaded = if (name in unreadable) Loaded.Failed else super.load(name)
        override fun write(name: String, text: String?): Boolean {
            if (name in unwritable) return false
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

        /**
         * The suffix of the name a list this build cannot read is kept aside under, whole (CardOwnerGate.readList; iOS
         * 83395d82 `SeedStore.brokenSuffix`).
         */
        const val BROKEN = ".broken"

        /** How many unreadable copies of one list are kept aside: `.broken`, then `.broken2` to this. */
        const val MOST_BROKEN = 5

        /** The `n`th place a list's unreadable copy is kept aside (1: `.broken`). */
        fun brokenName(name: String, n: Int): String = name + BROKEN + (if (n == 1) "" else n.toString())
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

    /** Wrong PINs answered in this card session (CardGate.wrongPin), held to CardGate.MOST_WRONG_PINS (FOXY-HIGH-18). */
    private var wrongPins = 0

    /**
     * PIN checks let go in this session and not answered yet: counted against the same cap as the wrong ones when they are
     * sent, so a page that sends many without waiting cannot get more tries past the cap than it could one by one (review of
     * b32/android, R2). One whose answer never came (the card left) stays counted.
     */
    private var pinsOut = 0

    /**
     * Why a command may not go to the card, checked before it is sent; null when it may (iOS FoxyBridge+Flashcard):
     * a claim for an owner key that is not this phone's for the card held, or a PIN check past the session's most.
     * A PIN check it lets go is counted as sent (pinsOut): call it only right before the command is sent.
     */
    @Synchronized
    fun refusal(command: ByteArray): String? {
        if (!CardOwner.claimSendable(command, seen.key) { ownerKeys[Bytes.hex(it)] }) {
            Log.line("[foxy] card: a claim for an owner key that is not this phone's for the card held: not sent")
            return CLAIM_REFUSED
        }
        if (!CardGate.pinCheckAllowed(command, wrongPins + pinsOut)) {
            Log.line("[foxy] card: $wrongPins wrong PINs and $pinsOut unanswered in this session: no more PIN checks sent")
            return TOO_MANY_PINS
        }
        // let go: counted from here until its answer
        if (CardGate.checksPin(command)) pinsOut += 1
        return null
    }

    /** A card answer to `command`, counted where it is a wrong PIN, for the session it was sent in. */
    @Synchronized
    fun answered(command: ByteArray, answer: ByteArray, sentIn: Int) {
        if (sentIn != session || !CardGate.checksPin(command)) return
        if (pinsOut > 0) pinsOut -= 1
        if (CardGate.wrongPin(answer)) wrongPins += 1
    }

    /** A card session begins: yeses given since the last one are for it, and what the last card said is forgotten. */
    @Synchronized
    fun sessionBegan() {
        session += 1
        sessionOpen = true
        wrongPins = 0
        pinsOut = 0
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
        // and the owner keys it was handed: a claim with one is only this page's (outside red team 2, B3-H7 reopened)
        ownerKeys.clear()
    }

    /**
     * The seed was made, replaced or erased: the owner keys noted were the old seed's, and a claim with one of them made the
     * card the old words' holder's, never this phone's (outside red team 2: B3-H7 reopened for up to 16 keys until restart).
     * And the keeper's yeses and what the card said were given under the old words: a yes for wallet A is not wallet B's
     * (outside audit #3, M2). The card secrets and the kept lists stay, as on iOS (the keeper, 2026-11-23).
     */
    @Synchronized
    fun seedChanged() {
        ownerKeys.clear()
        approvals.clear()
        seen = CardOwner.Seen()
        kept.forget()
    }

    /** The seed was changed or wiped under the page (the vault's own word): the lists are read from the store afresh. */
    fun forgetKept() = kept.forget()

    /**
     * The sheet looks for a card again: perhaps another card, so what the last one said is not this one's, and a lift's
     * yes that named no card is not that other card's (audit 2026-11-23).
     */
    @Synchronized
    fun again() {
        seen = CardOwner.Seen()
        approvals.removeAll { (a, _) -> a.lift && a.card == null }
    }

    /**
     * This phone's owner key for each card it was asked for (cardOwnerKey), by the card key's hex, the newest last, in memory
     * only ([CardOwner.MOST_OWNER_KEYS_NOTED] at the most): a claim is noted and pegged only where it gave the card that key
     * ([CardOwner.claimIsOurs], iOS 8e70e8d6, B3-H7).
     */
    private val ownerKeys = LinkedHashMap<String, ByteArray>()

    /** The owner key cardOwnerKey derived for `card`, noted before the page hears it (iOS `noteOwnerKey`). */
    @Synchronized
    fun noteOwnerKey(card: ByteArray, pub: ByteArray) {
        val name = Bytes.hex(card)
        ownerKeys.remove(name)
        ownerKeys[name] = pub.copyOf()
        while (ownerKeys.size > CardOwner.MOST_OWNER_KEYS_NOTED) ownerKeys.remove(ownerKeys.keys.first())
    }

    /**
     * Sixteen random bytes for the card held to prove its key (AUTH) over, in this tap (`cardAuthNonce`, iOS 35e29be8,
     * external audit 2026-11-23, B3-H7): kept in [seen] and used by the AUTH answer that follows ([saw]), once; gone with
     * the tap. Only in a session open now, once the card gave its key (GET_KEY); null otherwise. `fill` fills the bytes
     * from the platform's CSPRNG (SecureRandom on a phone).
     */
    @Synchronized
    fun authNonce(fill: (ByteArray) -> Unit): ByteArray? {
        if (!sessionOpen || seen.key == null) return null
        val nonce = ByteArray(16)
        fill(nonce)
        seen.authNonce = nonce
        return nonce.copyOf()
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
                // "no owner" and "an owner" never both held (CardOwner.seenAfterInfo, iOS cf8ab472)
                seen = CardOwner.seenAfterInfo(seen, body)
                // the figures it said, kept as the keeper's where none are kept yet (CardOwner.figuresAdopted, AND-H10)
                /* and its record, budget and switch where the card proved its key (CardOwner.recordAdopted, FOXY-HIGH-16): here too,
                 * since this answer is where "an owner" is first known when a tap reads GET_CARD before GET_INFO. iOS d0deb8bb adopts
                 * only at the AUTH and GET_CARD, so in that order it keeps no record at all (CardOwnerGateTest.RECORD_KEPT_AT_INFO) */
                seen.key?.let { adoptFigures(it); adoptRecord(it) }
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
            // the card proved it holds the key it gave (AUTH), checked here: what a claim in this tap may peg (CardOwner.pegsAtClaim),
            // only over the sixteen bytes this phone handed out for this tap's AUTH (cardAuthNonce), used once (iOS 35e29be8, B3-H7)
            0x15 -> {
                val key = seen.key
                val nonce = seen.authNonce
                if (key != null && nonce != null) {
                    seen.authNonce = null
                    if (CardOwner.authProved(command, body, key, nonce)) {
                        seen.proved = true
                        // what this tap said before the proof is the card's own now: kept where nothing is kept for it (FOXY-HIGH-16)
                        adoptRate(key)
                        adoptFigures(key)
                        adoptRecord(key)
                    }
                }
            }
            // the card took an owner (SET_OWNER): its key is kept as one that has, for good
            // only SET_OWNER P1 = 0, the claim (iOS build 3 NFC-M5): another P1 takes no owner
            0x43 -> if (command[2] == 0x00.toByte()) {
                val key = seen.key
                /* only a claim that gave the card this phone's own owner key for it (the one cardOwnerKey derived): a claim for any
                 * other key made the card somebody else's, and it is neither noted as set up here nor pegged (iOS 8e70e8d6, B3-H7) */
                if (key != null && !CardOwner.claimIsOurs(command, ownerKeys[Bytes.hex(key)])) {
                    Log.line("[foxy] card: it took an owner key that is not this phone's for it: not noted as set up here, nothing pegged")
                } else if (key != null) {
                    if (!keepSetUp(key)) Log.line("[foxy] card: a card that took an owner could not be noted on the phone")
                    /* the holder's numbers held from this tap's SET_LIMIT_PIN, pegged now that the card took this phone as its owner,
                     * and only for a card that proved its key in this tap, over this tap's own nonce (iOS cf8ab472 H3, 35e29be8 B3-H7) */
                    val value = CardOwner.pegsAtClaim(seen, keptPegs(), seen.proved)
                    if (value != null) {
                        if (value.size in CardOwner.LIMIT_SIZES && !keepPeg(key, CardOwner.figures(value))) {
                            Log.line("[foxy] card: the holder's numbers could not be pegged on the phone")
                        }
                        /* with the budget and switch they carry, this phone's own write (iOS 27a2b536, FOXY-HIGH-16): kept from the
                         * set-up, a later read's answer does not set them (recordAdopted fills only what is not kept) */
                        settlePeg(key, null, CardOwner.budgetOf(value), CardOwner.windowOf(value))
                        // and the rate written with them, the rate agreed at its set-up (CardOwner.rateAgreed)
                        val rate = CardOwner.rateOf(value)
                        if (rate != null && rate > 0) {
                            if (keepRate(key, rate)) seen.agreed = rate
                            else Log.line("[foxy] card: the rate written at its set-up could not be kept on the phone")
                        }
                    }
                }
                // it has an owner now: no longer one being set up (CardOwner.seenAfterClaim)
                seen = CardOwner.seenAfterClaim(seen)
            }
            0x16 -> CardOwner.recordSeen(body)?.let { (unit, mint) ->
                seen.unit = unit
                seen.mint = mint
                // its rollover budget (00 is the default, 7) and its no-PIN window's switch, which a limit written unasked carries as they are
                val budget = body[77].toInt() and 0xff
                seen.budget = if (budget == 0) 7 else budget
                seen.window = body[87].toInt() and 0xff
                seen.key?.let { adoptRecord(it) }
            }
            // the holder's numbers written at a card's first set-up (SET_LIMIT_PIN, under the PIN, before this phone claims it):
            // the figures the keeper chose, pegged at those sats for the re-peg at a later price (CardOwner.repegged), once the
            // card takes this phone as its owner (0x43 P1 = 0, above) and only for a card that proved its key: held until then
            // (iOS cf8ab472, red team 2026-11-23 H3). Only in the tap that sets the card up (it said no owner, and its key never
            // took one here), and never over a peg kept for its key: any other 9000 moves nothing
            0x33 -> if (seen.key != null && command.size >= 5 && CardOwner.pegsAtSetUp(seen, keptPegs())) {
                val length = command[4].toInt() and 0xff
                seen.heldPegs = command.copyOfRange(5, minOf(command.size, 5 + length))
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
            // a record the card took: a move kept for it is done with, and one this phone signed is the card's record (FOXY-HIGH-16)
            0x32 -> {
                seen.moveSigned?.let {
                    doneMove(it)
                    seen.moveSigned = null
                }
                val signed = seen.recordSigned
                val key = seen.key
                seen.recordSigned = null
                // only a card that proved its key in this tap: a device's 9000 is no card taking it (review of b32/android, R3)
                if (signed != null && key != null && seen.proved) settlePeg(key, CardOwner.recordMint(signed), null, null)
            }
            // a limit this phone signed, taken: the budget and switch it carried are the card's (FOXY-HIGH-16)
            0x34 -> {
                val signed = seen.limitSigned
                val key = seen.key
                seen.limitSigned = null
                // only a card that proved its key in this tap (review of b32/android, R3)
                if (signed != null && key != null && seen.proved) settlePeg(key, null, CardOwner.budgetOf(signed), CardOwner.windowOf(signed))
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
        val pegs = if (request.label == CardOwner.Label.SET_LIMIT || request.label == CardOwner.Label.SET_CARD) keptPegs() else emptyList()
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
        // kept for the card once it answers 9000 to it (saw: 0x32, 0x34), whatever way it was signed (FOXY-HIGH-16)
        when (request.label) {
            CardOwner.Label.SET_CARD -> seen.recordSigned = request.value.copyOf()
            CardOwner.Label.SET_LIMIT -> seen.limitSigned = request.value.copyOf()
            else -> {}
        }
        // a reset signed: only now may a RESET_CARD answered 9000 let the phone forget this card (CardOwner.dropsAtReset)
        // (a whole reset only: a give-up with a value leaves the card set up, iOS 26336c52, CRD-H1)
        if (CardOwner.signsWholeReset(request)) seen.resetSigned = request.key
        return true
    }

    // MARK: The kept lists (CardMoves, CardLifts, CardsSetUp, CardPegs)
    //
    // Each read twice over: `kept…()` (none where the list could not be read) for what decides, `stored…()` (null where it
    // could not be read) for every write, which then refuses: a list read as none and saved with one change wrote over every
    // other card's record (iOS 2b37ae2b, CRD-H4; ecca5e0e, B3-H6).

    /** Whether this phone has seen the card with this key take an owner (CardsSetUp.has). */
    @Synchronized
    fun setUpBefore(card: ByteArray): Boolean = keptSetUp().any { it.contentEquals(card) }

    private fun keptSetUp(): List<ByteArray> = storedSetUp() ?: emptyList()

    /** The keys kept, a text that is no key left out (as iOS's compactMap); null where the list could not be read. */
    private fun storedSetUp(): List<ByteArray>? = readList(CardKept.SETUP, { it is String }) { (it as? String)?.let { h -> CardOwner.key(h) } }

    /** Whether the card's key is no longer kept (a reset this phone signed: the card may be set up again under its key). */
    private fun dropSetUp(card: ByteArray): Boolean {
        val list = storedSetUp() ?: return false
        if (list.none { it.contentEquals(card) }) return true
        if (!kept.write(CardKept.SETUP, Json.write(list.filter { !it.contentEquals(card) }.map { Bytes.hex(it) }))) return false
        return keptSetUp().none { it.contentEquals(card) }
    }

    /** The pegs kept (CardPegs.kept). */
    @Synchronized
    fun keptPegs(): List<CardOwner.Peg> = storedPegs() ?: emptyList()

    /** The pegs kept, or null where the list could not be read (CardPegs.stored). */
    /** Whether a withdrawal's read of `card` should prove its key after all (CardOwner.needsProof): read only. */
    @Synchronized
    fun needsProof(card: ByteArray): Boolean = CardOwner.needsProof(card, seen, storedPegs())

    private fun storedPegs(): List<CardOwner.Peg>? = readList(CardKept.PEGS, { m -> m is Map<*, *> && pegOf(m) != null }) { (it as? Map<*, *>)?.let(::pegOf) }

    /** Whether the card's peg now holds `figures` over what it held: written, and read back (CardPegs.keep). */
    private fun keepPeg(card: ByteArray, figures: Map<CardOwner.Figure, Long>): Boolean {
        val list = storedPegs() ?: return false
        val peg = (list.firstOrNull { it.card.contentEquals(card) } ?: CardOwner.Peg(card)).with(figures)
        if (!kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap)))) return false
        return keptPegs().any { it == peg }
    }

    /** Whether the card's peg now holds `rate` as the rate the keeper agreed to (CardOwner.rateAgreed): written, and read back. A rate of 0 keeps nothing (CardPegs.keep(card:rate:)). */
    private fun keepRate(card: ByteArray, rate: Long): Boolean {
        if (rate <= 0) return false
        val list = storedPegs() ?: return false
        val peg = (list.firstOrNull { it.card.contentEquals(card) } ?: CardOwner.Peg(card)).withRate(rate)
        if (!kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap)))) return false
        return keptPegs().any { it == peg }
    }

    /**
     * A card this phone kept no agreed rate for (one set up before it was kept): the rate it said in this tap is taken as the
     * one agreed, at this first owner's read, so that every rate signed after it is held near it (CardOwner.rateAgreed). Not
     * once a rate was signed in this tap: a rate signed never counts as agreed (the keeper's 2026-11-19 rule). Nothing where
     * the pegs could not be read (iOS ecca5e0e, B3-H6).
     */
    private fun adoptRate(key: ByteArray) {
        val pegs = storedPegs() ?: return
        val said = seen.said ?: return
        // and never once the pegs are full: a card pushed out of them by others is not given its own rate back unasked (iOS 6060463c)
        if (!CardOwner.seedsAgreed(key, seen, pegs)) return
        if (keepRate(key, said)) seen.agreed = said
        else Log.line("[foxy] card: the rate it holds could not be kept on the phone as the one agreed")
    }

    /**
     * A card's figures said to its owner's grant in this tap, kept as the keeper's where none are kept for it
     * (CardOwner.figuresAdopted): what a limit written with nobody asked is held to (CardOwner.repegged), never the
     * figures said in the tap itself (AND-H10). Nothing where the pegs could not be read: read as none, this card's
     * figures were saved over every other card's pegs and agreed rates (iOS ecca5e0e, external audit 2026-11-23, B3-H6).
     */
    private fun adoptFigures(key: ByteArray) {
        val list = storedPegs() ?: return
        val lifted = keptLifts().any { it.card.contentEquals(key) }
        val figures = CardOwner.figuresAdopted(key, seen, list, lifted) ?: return
        val peg = (list.firstOrNull { it.card.contentEquals(key) } ?: CardOwner.Peg(key)).holding(figures)
        val ok = kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap))) && keptPegs().any { it == peg }
        if (!ok) Log.line("[foxy] card: the figures it holds could not be kept on the phone as the keeper's")
    }

    /**
     * The record (unit and mint) and the settings of a card that proved its key in this tap, kept where its peg holds none
     * of them (CardOwner.recordAdopted): what a record or a limit written with nobody asked is held to, never a later tap's
     * record answer (FOXY-HIGH-16). Nothing where the pegs could not be read.
     */
    private fun adoptRecord(key: ByteArray) {
        val list = storedPegs() ?: return
        val peg = CardOwner.recordAdopted(key, seen, list) ?: return
        val ok = kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap))) && keptPegs().any { it == peg }
        if (!ok) Log.line("[foxy] card: its record could not be kept on the phone")
    }

    /** A record or settings this phone signed and the card took, kept in its peg (iOS `Peg.settled`). */
    private fun settlePeg(key: ByteArray, record: Pair<Int, ByteArray>?, budget: Int?, window: Int?) {
        if (record == null && budget == null && window == null) return
        val list = storedPegs() ?: return
        val was = list.firstOrNull { it.card.contentEquals(key) }
        if (was == null && list.size >= CardOwner.MOST_PEGS) return
        val peg = (was ?: CardOwner.Peg(key)).settled(record, budget, window)
        if (peg == was) return
        val ok = kept.write(CardKept.PEGS, Json.write(CardOwner.keepPeg(list, peg).map(::pegMap))) && keptPegs().any { it == peg }
        if (!ok) Log.line("[foxy] card: what it took could not be kept on the phone")
    }

    /** The rate agreed for the card, 0 for none kept (CardPegs.rate). */
    @Synchronized
    fun rateAgreed(card: ByteArray): Long = keptPegs().firstOrNull { it.card.contentEquals(card) }?.rate ?: 0L

    /** Whether no peg is kept for the card any more (CardPegs.drop). */
    private fun dropPeg(card: ByteArray): Boolean {
        val list = storedPegs() ?: return false
        if (list.none { it.card.contentEquals(card) }) return true
        val rest = list.filter { !it.card.contentEquals(card) }
        return kept.write(CardKept.PEGS, if (rest.isEmpty()) null else Json.write(rest.map(::pegMap))) && keptPegs().none { it.card.contentEquals(card) }
    }

    /** Whether the card's key is kept as one that has taken an owner: written, and read back (CardsSetUp.keep). */
    private fun keepSetUp(card: ByteArray): Boolean {
        val list = storedSetUp() ?: return false
        if (list.any { it.contentEquals(card) }) return true
        if (!kept.write(CardKept.SETUP, Json.write(CardOwner.keepSetUp(list, card).map { Bytes.hex(it) }))) return false
        return keptSetUp().any { it.contentEquals(card) }
    }

    @Synchronized
    fun keptMoves(): List<CardOwner.Approval> = storedMoves() ?: emptyList()

    /** A move kept for another label (none is written) is left out, as before; a list item of another shape makes the list unreadable. */
    private fun storedMoves(): List<CardOwner.Approval>? =
        readList(CardKept.MOVES, { m -> m is Map<*, *> && m["label"] is String }) { (it as? Map<*, *>)?.let(::moveOf) }

    @Synchronized
    fun keptLifts(): List<CardOwner.Lift> = storedLifts() ?: emptyList()

    private fun storedLifts(): List<CardOwner.Lift>? = readList(CardKept.LIFTS, { m -> m is Map<*, *> && liftOf(m) != null }) { (it as? Map<*, *>)?.let(::liftOf) }

    /** Whether the move is kept: written, and read back. */
    private fun keepMove(move: CardOwner.Approval): Boolean {
        val list = storedMoves()
        if (list == null) {
            Log.line("[foxy] card: the moves kept could not be read; the move was not kept")
            return false
        }
        if (!writeMoves(CardOwner.keepMove(list, move))) return false
        return keptMoves().any { it.card?.contentEquals(move.card) == true }
    }

    private fun doneMove(card: ByteArray) {
        val list = storedMoves() ?: return
        if (list.none { it.card?.contentEquals(card) == true }) return
        writeMoves(list.filter { it.card?.contentEquals(card) != true })
        Log.line("[foxy] card: the move kept for it is written")
    }

    /** Whether the lift's put-back is kept: written, and read back. */
    private fun keepLift(lift: CardOwner.Lift): Boolean {
        val list = storedLifts() ?: return false
        if (!writeLifts(CardOwner.keepLift(list, lift))) return false
        return keptLifts().any { it.card.contentEquals(lift.card) }
    }

    /** Whether no lift is kept for the card any more. */
    private fun dropLift(card: ByteArray): Boolean {
        val list = storedLifts() ?: return false
        if (list.none { it.card.contentEquals(card) }) return true
        return writeLifts(list.filter { !it.card.contentEquals(card) }) && keptLifts().none { it.card.contentEquals(card) }
    }

    /** The card is seen holding these limits: a lift kept for it whose figures they are is done with. */
    private fun settleLift(card: ByteArray, limits: Map<CardOwner.Figure, Long>) {
        val list = storedLifts() ?: return
        val done: (CardOwner.Lift) -> Boolean = { it.card.contentEquals(card) && CardOwner.holds(it, limits) }
        if (list.none(done)) return
        writeLifts(list.filterNot(done))
        Log.line("[foxy] card: its limit is seen put back")
    }

    /**
     * A kept list: none for no file, null where the phone would not give it (iOS SeedStore.readList, CRD-H4). A file
     * this build cannot read as such a list (cut short, edited, a later build's shape: not a list, or an item that is
     * not `shaped`) is kept aside whole under its name with [CardKept.BROKEN] (the first copy kept aside is never
     * written over), taken from its own name, and the list starts afresh as none: read as none in place, a guarded write
     * saved one entry over every other card's; read as null for good, no card could be set up again (iOS ab6c4de2,
     * 83395d82). One that cannot be set aside stays as it is, and reads as null. An item that is `shaped` but that `of`
     * leaves out (a text that is no card key, a move of another label) is left out, as before.
     */
    private fun <T> readList(name: String, shaped: (Any?) -> Boolean, of: (Any?) -> T?): List<T>? {
        val text = when (val loaded = kept.load(name)) {
            is CardKept.Loaded.Failed -> return null
            is CardKept.Loaded.Absent -> return emptyList()
            is CardKept.Loaded.Found -> loaded.text
        }
        val list = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        }
        if (list != null && list.all(shaped)) return list.mapNotNull(of)
        return if (setAside(name, text)) emptyList() else null
    }

    /**
     * An unreadable list's file kept under `<name>.broken` and taken from its own name; true once both are done. A later
     * one goes to `.broken2` and on to `.broken`[CardKept.MOST_BROKEN], never over a copy kept already; past the last
     * place the newest takes the last place, so the first ones stay and the latest is there too (review 2026-11-24, L2).
     */
    private fun setAside(name: String, text: String): Boolean {
        var keptAside = false
        for (n in 1..CardKept.MOST_BROKEN) {
            val aside = CardKept.brokenName(name, n)
            when (kept.load(aside)) {
                is CardKept.Loaded.Found -> if (n == CardKept.MOST_BROKEN) keptAside = kept.write(aside, text) else continue
                is CardKept.Loaded.Absent -> keptAside = kept.write(aside, text)
                is CardKept.Loaded.Failed -> keptAside = false
            }
            break
        }
        if (!keptAside || !kept.write(name, null)) {
            Log.line("[foxy] card: a kept list cannot be read by this build and could not be set aside; left as it is")
            return false
        }
        Log.line("[foxy] card: a kept list cannot be read by this build; kept aside, and the list starts afresh")
        return true
    }

    private fun writeMoves(list: List<CardOwner.Approval>) =
        kept.write(CardKept.MOVES, if (list.isEmpty()) null else Json.write(list.map(::moveMap)))

    private fun writeLifts(list: List<CardOwner.Lift>) =
        kept.write(CardKept.LIFTS, if (list.isEmpty()) null else Json.write(list.map(::liftMap)))

    companion object {
        /** Refusals of a command before it is sent (`cardSend`, `cardSendMany`), as iOS words them. */
        const val CLAIM_REFUSED = "That is not a command Foxy sends to a card."
        const val TOO_MANY_PINS = "Too many wrong PINs. Try again later."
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
            p.unit?.let { put("unit", it.toLong()) }
            p.mint?.let { put("mint", Bytes.hex(it)) }
            p.budget?.let { put("budget", it.toLong()) }
            p.window?.let { put("window", it.toLong()) }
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
            // the record and settings kept with it (FOXY-HIGH-16); a peg kept before them reads with none. Unit and mint only together.
            val unit = if (m.containsKey("unit")) whole(m["unit"])?.takeIf { it in 0..255 }?.toInt() ?: return null else null
            val mint = if (m.containsKey("mint")) bytesOf(m["mint"])?.takeIf { it.size in 1..80 } ?: return null else null
            if ((unit == null) != (mint == null)) return null
            val budget = if (m.containsKey("budget")) whole(m["budget"])?.takeIf { it in 1..30 }?.toInt() ?: return null else null
            val window = if (m.containsKey("window")) whole(m["window"])?.takeIf { it in 0..255 }?.toInt() ?: return null else null
            return CardOwner.Peg(card, day, tap, noPin, rate, held, unit, mint, budget, window)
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
