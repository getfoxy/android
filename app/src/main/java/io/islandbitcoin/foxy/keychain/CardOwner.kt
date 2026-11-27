package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R
import io.islandbitcoin.foxy.bridge.Json
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * A card's owner key, derived from the seed, and kept in native code: the port
 * of `CardOwner` in Foxy/Keychain/NUT13.swift (getfoxy/iOS ca41d6c9, Build 27). The card
 * is a Cashu Card of 2.3 (https://github.com/cashucard/cashucard).
 *
 * A card is shown its owner as a P-256 public key when it is set up, and the
 * owner proves it later by signing, with the private half, what the card is
 * asked to do: its label, a number the card gave in that tap, and the value. The
 * private half is worked out here, from the seed and the card's own key,
 * whenever it is wanted, and never leaves. The page is given the owner PUBLIC
 * key, signatures for a fixed list of labels (each with the shape of value that
 * label takes) and nothing else, so a page that had been got at cannot take the
 * key, and cannot have anything signed that this list does not name: not
 * LOCK_CARD, not SET_TAG, and not a time. Restoring the twelve words on another
 * phone, an iPhone included, makes the same key, so that phone is the owner of
 * every card this one was.
 *
 * h(counter) is HMAC-SHA256 keyed with the 64-byte BIP-39 seed, over
 * "CashuCard/owner", a zero byte, the card's 33-byte compressed public key and,
 * from counter 1 on, that counter as one more byte. d is h(0) mod n, n being
 * P-256's order; where that is 0 it is h(1) mod n, and so on.
 */
object CardOwner {
    val TAG: ByteArray = "CashuCard/owner".toByteArray(Charsets.US_ASCII)

    /** P-256's group order n, big-endian. */
    val ORDER: ByteArray get() = P256.ORDER

    /** The nonce a card gives: 16 bytes. */
    const val NONCE_LENGTH = 16

    /** The longest value any label takes: SET_CARD's data with the longest mint and a design (100 bytes before the mint, 77 for it and the design's three). */
    const val MOST_VALUE_BYTES = 180

    /**
     * What the page may have signed: the short names of the owner's commands,
     * and no others, in iOS's order. The bytes signed begin with "CashuCard/" and
     * the name, so LOCK_CARD ("CashuCard/lock") and the tag ("CashuCard/tag") are
     * not on this list and cannot be asked for. No name is the start of another.
     */
    enum class Label(val raw: String) {
        CHANGE_PIN("change-pin"),
        SET_LIMIT("set-limit"),
        SET_OWNER("set-owner"),
        SET_CARD("set-card"),
        LOAD("load"),

        /**
         * RESET, card software 1.17: the owner's proof is over the label and the nonce, and no value, as for load.
         * And its let-go, card software 1.22 (RESET_CARD with P1 = 1): one opening of the card's own change given
         * up, the proof over the label, the nonce and that opening's number, one byte from 0 to 7.
         */
        RESET("reset"),

        /**
         * REFRESH (Cashu Card 2.3): the owner's word that a block header is the time, which sets the card's rollover count
         * to 0. The value is the header (80 bytes), or in the owner's back form the header and 01 (81).
         */
        REFRESH("refresh");

        /**
         * Whether `value` has the shape this label's command takes:
         *  - change-pin: the new PIN, 4 to 8 bytes, each an ASCII digit;
         *  - set-limit: 4 bytes (the day's), 8 (and the one payment's), 12 (and the no-PIN allowance),
         *    13 (and the rollover budget, 1 to 30), 17 (and the rate, sats per dollar) or 18 (and the
         *    no-PIN window's switch, 00 or 01), every figure in the card's own unit (Cashu Card 2.3);
         *  - set-owner: the new owner key, 65 bytes, the first of them 04, and after it nothing, or a
         *    Bitcoin block header (80) the card takes as its clock's anchor; and after those, where the
         *    next owner's c is given, its check, 16 bytes: 65, 145, 81 or 161 in all;
         *  - refresh: a Bitcoin block header (80), or the header and 01 (81), the back form;
         *  - set-card: unit (1), refund key (33), 65 bytes the card does not read (the first 04, or
         *    all zeros), mint length L (1, from 1 to 77) and the mint (L bytes); and after the mint
         *    nothing, or the card's design (3, each a capital letter or a digit, or all three zero);
         *  - load: nothing;
         *  - reset: nothing, or one byte, the number of an opening of change, 0 to 7, or the anchor
         *    header (80) the card's clock is set to (an owner's reset of an empty card).
         * (NUT13.swift `CardOwner.Label.accepts` at Build 27.)
         */
        fun accepts(value: ByteArray): Boolean = when (this) {
            CHANGE_PIN -> value.size in 4..8 && value.all { it in 0x30..0x39 }
            SET_LIMIT -> value.size in LIMIT_SIZES && (value.size < 13 || (value[12].toInt() and 0xff) in 1..30) &&
                (value.size != 18 || (value[17].toInt() and 0xff) <= 1)
            SET_OWNER -> value.size in OWNER_SIZES && value[0] == 0x04.toByte()
            REFRESH -> value.size == 80 || (value.size == 81 && value[80] == 0x01.toByte())
            SET_CARD -> {
                if (value.size < 100) {
                    false
                } else if (value[34] != 0x04.toByte() && (34 until 99).any { value[it] != 0.toByte() }) {
                    false
                } else {
                    val mint = value[99].toInt() and 0xff
                    if (mint !in 1..77) {
                        false
                    } else if (value.size == 100 + mint) {
                        true
                    } else if (value.size != 103 + mint) {
                        // or with the design after the mint: three bytes more
                        false
                    } else {
                        val design = (100 + mint until value.size).map { value[it].toInt() and 0xff }
                        design.all { it == 0 } || design.all { it in 0x41..0x5A || it in 0x30..0x39 }
                    }
                }
            }
            LOAD -> value.isEmpty()
            RESET -> value.isEmpty() || (value.size == 1 && (value[0].toInt() and 0xff) <= 7) || value.size == 80
        }

        companion object {
            fun of(name: String): Label? = entries.firstOrNull { it.raw == name }
        }
    }

    /** One signature asked for, after its shape has been checked. */
    class SignRequest(
        /** The card's compressed public key, which says whose owner key signs. */
        val key: ByteArray,
        val label: Label,
        val nonce: ByteArray,
        val value: ByteArray,
        /** For set-card: the lock-key index this phone derived the record's refund key at, so the key can be checked to be this phone's own (P2PK). */
        val refundIndex: Long? = null,
    ) {
        /** The shape checks again, on a request built some other way than by [signRequest]. */
        val isWellFormed: Boolean get() = isCardKey(key) && nonce.size == NONCE_LENGTH && label.accepts(value)

        override fun equals(other: Any?): Boolean = other is SignRequest && key.contentEquals(other.key) &&
            label == other.label && nonce.contentEquals(other.nonce) && value.contentEquals(other.value) && refundIndex == other.refundIndex

        override fun hashCode(): Int = ((key.contentHashCode() * 31 + label.hashCode()) * 31 + nonce.contentHashCode()) * 31 + value.contentHashCode()

        override fun toString(): String = "SignRequest(${label.raw}, ${value.size} bytes)"
    }

    /** The lengths a limit's value takes ([Label.accepts]). */
    val LIMIT_SIZES: Set<Int> = setOf(4, 8, 12, 13, 17, 18)

    /** The lengths a new owner's value takes: the key, the key and an anchor header, and either with the next owner's c check. */
    val OWNER_SIZES: Set<Int> = setOf(65, 145, 81, 161)

    // MARK: What the page sends

    /** A card's public key as the page gives it: 33 bytes, compressed, so starting 02 or 03. */
    fun isCardKey(key: ByteArray): Boolean = key.size == 33 && (key[0] == 0x02.toByte() || key[0] == 0x03.toByte())

    private fun utf8Length(text: String) = text.toByteArray(Charsets.UTF_8).size

    /** A card's key from the page's text: 66 hex characters, either case, for 33 bytes that start 02 or 03. */
    fun key(text: Any?): ByteArray? {
        if (text !is String || utf8Length(text) != 66) return null
        val key = Bytes.fromHex(text) ?: return null
        return if (isCardKey(key)) key else null
    }

    /**
     * cardOwnerSign's {key, label, nonce, value}: the key as above; a label that is
     * exactly one of the six names; a nonce of 32 hex characters; and a value in hex
     * that has the shape the label takes (an empty string for load and reset).
     * Nothing is read until this has passed.
     */
    fun signRequest(body: Map<String, Any?>): SignRequest? {
        val key = key(body["key"]) ?: return null
        val name = body["label"] as? String ?: return null
        val label = Label.of(name) ?: return null
        val nonceText = body["nonce"] as? String ?: return null
        if (utf8Length(nonceText) != 2 * NONCE_LENGTH) return null
        val nonce = Bytes.fromHex(nonceText) ?: return null
        if (nonce.size != NONCE_LENGTH) return null
        val valueText = body["value"] as? String ?: return null
        if (utf8Length(valueText) > 2 * MOST_VALUE_BYTES) return null
        val value = Bytes.fromHex(valueText) ?: return null
        if (!label.accepts(value)) return null
        // set-card's refund index, where given: a whole number inside the lock keys the wallet walks to find one of its own
        // (P2PK.LAST_SCANNED, which the page's walk stops at too), so money a card sends back lands where the wallet looks
        var refundIndex: Long? = null
        if (body.containsKey("refundIndex")) {
            val n = body["refundIndex"] as? Double ?: return null
            if (label != Label.SET_CARD || !n.isFinite() || n < 0 || n >= P2PK.LAST_SCANNED.toDouble() || n != Math.floor(n)) return null
            refundIndex = n.toLong()
        }
        return SignRequest(key, label, nonce, value, refundIndex)
    }

    // MARK: What the phone asks before the card is held to it (NUT13.swift `CardOwner`, Build 26)

    /**
     * A new owner key for SET_OWNER is a point on P-256, the curve the card checks
     * the owner's proofs on, and not only 65 bytes that begin 04. A card given 65
     * bytes that are no key could never be given an order again, by anyone;
     * checked before the seed is read or anybody is asked. The value is the key, or
     * the key and the header that anchors the card's clock.
     */
    fun isOwnerKey(value: ByteArray): Boolean =
        value.size in OWNER_SIZES && value[0] == 0x04.toByte() && P256.decode(value.copyOfRange(0, 65)) != null

    /*
     * The keeper's yes, given before the card session.
     *
     * The page drives the card and reads its nonces, so a script in it could have
     * the owner key sign a reset, a new owner, a new mint or a new PIN in any tap.
     * The keeper is asked instead, in the phone's own dialog, at the screen where
     * the change begins and before any card is held up. A yes is kept as an
     * approval, and the owner key signs only a request that matches one.
     */

    /** The figures a limit carries: the day's, the one payment's, the no-PIN allowance. */
    enum class Figure(val raw: String) {
        DAY("day"), TAP("tap"), NO_PIN("noPin");

        companion object {
            fun of(name: String): Figure? = entries.firstOrNull { it.raw == name }
        }
    }

    /**
     * A yes to one command, before the tap.
     *  - change-pin, reset and set-owner: the exact bytes the card will be given.
     *  - set-card: the mint, and the units it may hold there (0 bitcoin, 1 dollars;
     *    none named is either). The key its money goes back to is checked against
     *    this phone's seed when it is signed (SeedActions.cardOwnerSign).
     *  - set-limit: which figures the keeper set, the number each was set to
     *    ([numbers], as the card holds it) and whether those are cents or sats
     *    ([cents]), and which of them were set to no limit ([off], 0 on the card, and
     *    only those). The value signed carries each named figure's number exactly, and
     *    the dialog says each one. Every other figure is held to the card's own: as it
     *    said it in this tap, or, where a lift kept for it has it seen lifted, as it was
     *    before that lift ([held]). With no figures and a [rate], the yes to that rate
     *    alone (iOS Build 27).
     *  - [card]: the card it is for, where the page knows it; then no other.
     *  - [keep]: a move to another mint whose record is written at a later tap:
     *    kept on the phone until the card takes that record.
     *  - [lift]: the command's tap also takes money off the card, and its limits are
     *    lifted for that and put back after; kept apart from the command's own
     *    ([split]), as a set-limit whose only match is a lift ([isLift]).
     * [at] is the bridge's clock in ms when the yes was given.
     */
    class Approval(
        val label: String,
        val value: ByteArray?,
        val mint: ByteArray?,
        val units: ByteArray?,
        val figures: List<Figure>?,
        val card: ByteArray?,
        val keep: Boolean,
        val at: Long,
        val lift: Boolean = false,
        /** set-limit: the figures the keeper set to no limit, each one of [figures]; null for none. */
        val off: List<Figure>? = null,
        /** set-limit: the number each of [figures] is set to, as the card holds it (0 for those in [off]). */
        val numbers: Map<Figure, Long>? = null,
        /** set-limit: whether [numbers] are cents (a dollar card) or sats. */
        val cents: Boolean? = null,
        /** set-limit: the rate the keeper was shown, sats per dollar; with no figures, the rate alone. */
        val rate: Long? = null,
    ) {
        fun copy(lift: Boolean = this.lift, at: Long = this.at): Approval =
            Approval(label, value, mint, units, figures, card, keep, at, lift, off, numbers, cents, rate)

        override fun equals(other: Any?): Boolean = other is Approval && label == other.label && same(value, other.value) &&
            same(mint, other.mint) && same(units, other.units) && figures == other.figures && same(card, other.card) &&
            keep == other.keep && at == other.at && lift == other.lift && off == other.off && numbers == other.numbers &&
            cents == other.cents && rate == other.rate

        override fun hashCode(): Int = listOf(label, value?.contentHashCode(), mint?.contentHashCode(), card?.contentHashCode(), keep, at, lift, off, numbers, cents, rate).hashCode()

        override fun toString(): String = "Approval($label${if (lift) ", lift" else ""}${if (keep) ", kept" else ""})"

        private fun same(a: ByteArray?, b: ByteArray?) = if (a == null || b == null) a == b else a.contentEquals(b)
    }

    /** What the page is told when the owner key will not sign: no yes for it, or a record whose money would go back to a key that is not this phone's. */
    const val DECLINED = "Nothing was changed on the card."

    /** How long a yes given before the tap lasts, unless its card session ends first. */
    const val APPROVAL_LIFE_MS = 90_000L

    /** Whether the bridge carries `value` as JSON true (a Boolean, never a number). */
    private fun isTrue(value: Any?) = value == true

    /** A JSON number that is a whole number a card's four bytes hold (never a Boolean, as iOS refuses CFBoolean). */
    private fun u32Number(value: Any?): Long? {
        val n = value as? Double ?: return null
        if (!n.isFinite() || n < 0 || n >= 4_294_967_296.0 || n != Math.floor(n)) return null
        return n.toLong()
    }

    /**
     * cardOwnerApprove {label, value | mint, units, card?, keep? | figures, off?, numbers, unit, lift?, rate?}:
     * the shape each label's approval takes, and nothing else (NUT13.swift `approval`). Load and refresh are asked
     * nothing. set-limit's `rate` (sats per dollar) is the rate the keeper was shown; with no figures, it is the yes
     * to that rate alone. `lift` (true, or absent) is taken with reset, set-card and set-limit, which with
     * it alone and no figures is the yes to a withdrawal's lift and no more. A key present
     * with JSON null is refused, as iOS refuses NSNull there.
     */
    fun approval(body: Map<String, Any?>, at: Long): Approval? {
        val name = body["label"] as? String ?: return null
        val label = Label.of(name) ?: return null
        if (label == Label.LOAD || label == Label.REFRESH) return null
        var card: ByteArray? = null
        if (body.containsKey("card")) card = key(body["card"]) ?: return null
        var lift = false
        if (body.containsKey("lift")) {
            if (!isTrue(body["lift"]) || label !in setOf(Label.RESET, Label.SET_CARD, Label.SET_LIMIT)) return null
            lift = true
        }
        return when (label) {
            Label.CHANGE_PIN, Label.RESET, Label.SET_OWNER -> {
                val text = body["value"] as? String ?: return null
                if (utf8Length(text) > 2 * MOST_VALUE_BYTES) return null
                val value = Bytes.fromHex(text) ?: return null
                if (!label.accepts(value)) return null
                if (label == Label.SET_OWNER && !isOwnerKey(value)) return null
                /* a yes to a reset is to the whole reset (no value) or to giving up one opening's change (its number): never the
                 * 80 bytes a reset can carry, which no flow asks a yes to and whose dialog would name an opening (iOS 64b732e3,
                 * red team 2026-11-22 H4) */
                if (label == Label.RESET && value.size > 1) return null
                Approval(name, value, null, null, null, card, false, at, lift)
            }
            Label.SET_CARD -> {
                val text = body["mint"] as? String ?: return null
                val mint = text.toByteArray(Charsets.UTF_8)
                if (mint.size !in 1..77 || !mint.all { (it.toInt() and 0xff) in 0x21..0x7E }) return null
                var units: ByteArray? = null
                if (body.containsKey("units")) {
                    val list = body["units"] as? List<*> ?: return null
                    if (list.isEmpty() || list.size > 2) return null
                    units = ByteArray(list.size) { i ->
                        when (list[i]) {
                            "sat" -> 0x00
                            "usd" -> 0x01
                            else -> return null
                        }
                    }
                }
                // iOS reads `keep` as `as? Bool ?? false`: anything but true is no kept move
                val keep = isTrue(body["keep"])
                // a move kept for a later tap is for one card, named
                if (keep && card == null) return null
                Approval(name, null, mint, units, null, card, keep, at, lift)
            }
            Label.SET_LIMIT -> {
                // the rate shown, where one is: a whole number of sats per dollar the card can hold
                var rate: Long? = null
                if (body.containsKey("rate")) {
                    // a price the page's own price check takes, $5,000 to $1,000,000 for one bitcoin (iOS f54e2b2a): no alert names "$0" or "$1"
                    rate = u32Number(body["rate"])?.takeIf { it in RATE_LOWEST..RATE_HIGHEST } ?: return null
                }
                // the rate alone: no figure the keeper sets, nothing lifted, every figure the card's own
                if (rate != null && !body.containsKey("figures")) {
                    if (lift || body.containsKey("off") || body.containsKey("numbers") || body.containsKey("unit")) return null
                    return Approval(name, null, null, null, null, card, false, at, rate = rate)
                }
                // the lift alone: no figure the keeper sets, and none set to no limit
                if (lift && !body.containsKey("figures")) {
                    if (body.containsKey("off")) return null
                    return Approval(name, null, null, null, null, card, false, at, true)
                }
                val list = body["figures"] as? List<*> ?: return null
                if (list.isEmpty() || list.size > 3) return null
                val figures = ArrayList<Figure>()
                for (f in list) {
                    val figure = (f as? String)?.let { Figure.of(it) } ?: return null
                    if (figure in figures) return null
                    figures.add(figure)
                }
                // the figures set to no limit: each one of those set, named once (NUT13.swift `approval`, a935dcbb)
                var off: List<Figure>? = null
                if (body.containsKey("off")) {
                    val names = body["off"] as? List<*> ?: return null
                    if (names.size > figures.size) return null
                    val none = ArrayList<Figure>()
                    for (f in names) {
                        val figure = (f as? String)?.let { Figure.of(it) } ?: return null
                        if (figure !in figures || figure in none) return null
                        none.add(figure)
                    }
                    off = none.ifEmpty { null }
                }
                // the number each figure set is set to, and no other: 0 exactly where it is set to none
                val given = body["numbers"] as? Map<*, *> ?: return null
                if (given.size != figures.size) return null
                val numbers = LinkedHashMap<Figure, Long>()
                for (figure in figures) {
                    val n = u32Number(given[figure.raw]) ?: return null
                    if ((n == 0L) != (off.orEmpty().contains(figure))) return null
                    numbers[figure] = n
                }
                // and what they are counted in: cents or sats
                val unit = body["unit"] as? String
                if (unit != "usd" && unit != "sat") return null
                Approval(name, null, null, null, figures, card, false, at, lift, off, numbers, unit == "usd", rate)
            }
            Label.LOAD, Label.REFRESH -> null
        }
    }

    /**
     * What a yes is kept as: the command's own approval with no lift in it, and,
     * where it named one, a set-limit approval that matches a lift and nothing
     * else ([isLift]), for the same card. A yes to the lift alone is that one.
     */
    fun split(approval: Approval): List<Approval> {
        if (!approval.lift) return listOf(approval)
        val lift = Approval(Label.SET_LIMIT.raw, null, null, null, null, approval.card, false, approval.at, true)
        if (approval.label == Label.SET_LIMIT.raw && approval.figures == null) return listOf(lift)
        return listOf(approval.copy(lift = false), lift)
    }

    /** What the card itself said in this tap, as the phone carried its answers: its limits (GET_INFO) and its record's unit and mint. */
    class Seen(
        var limits: Map<Figure, Long>? = null,
        var unit: Int? = null,
        var mint: ByteArray? = null,
        /** The card said it had no owner in this tap: this tap is its set-up. */
        var unowned: Boolean = false,
        /** The owner's grant (ALLOW_LOAD) was answered 9000 in this tap: a quick card says its limit on one payment only after it. */
        var granted: Boolean = false,
        /** The card's key, as it gave it in this tap (GET_KEY): what is signed is for this card and no other. */
        var key: ByteArray? = null,
        /** A record signed in this tap against a move kept for this card: the move is done with when the card answers 9000 to it. */
        var moveSigned: ByteArray? = null,
        /**
         * The card's key, when it gave it in this tap, was one this phone had already seen take an owner (iOS a935dcbb).
         * Nothing signs on a card's "no owner" any more ([signsUnasked], iOS 1a7de815), whatever this says: a phone
         * restored from the words has no such list. It still decides [pegsAtSetUp].
         */
        var setUpBefore: Boolean = false,
        /**
         * The rate the card said in this tap, sats per dollar, 0 for none (said to its owner's grant alone): what a rate
         * written with nobody asked is held near ([rateKept]).
         */
        var rate: Long? = null,
        /** The card's rollover budget (its record, byte 77, 00 read as the default 7), as it said it in this tap. */
        var budget: Int? = null,
        /** The card's no-PIN window's switch (its record, byte 87), as it said it in this tap. */
        var window: Int? = null,
        /** The card said in this tap that it has an owner (GET_INFO byte 16): a REFRESH is signed only for such a card, held. */
        var owned: Boolean = false,
        /** The rate the card itself said in this tap (GET_INFO), never moved by what is signed after it ([rate] is). */
        var said: Long? = null,
        /**
         * The rate the keeper last agreed to for the card held ([Peg.rate], filled by the gate from what the phone keeps):
         * every limit signed that carries a rate is held within [AGREED_BAND_PERCENT] of it ([rateAgreed]). Null for none.
         */
        var agreed: Long? = null,
        /** A rate was signed in this tap: what the card says after it is not taken as agreed (the keeper's 2026-11-19 rule). */
        var rateSigned: Boolean = false,
        /**
         * The card key this phone signed a reset for in this tap (against the keeper's yes): only a RESET_CARD answered 9000
         * after it lets the phone forget that card's set-up and its agreed rate ([dropsAtReset], iOS f54e2b2a).
         */
        var resetSigned: ByteArray? = null,
        /**
         * The holder's numbers a SET_LIMIT_PIN answered 9000 in this tap's set-up (its value, the phone's own command),
         * held here and pegged only once the card takes this phone as its owner, and only for a card that proved its key
         * ([pegsAtClaim]). A device that gives another card's key and says "no owner" pegs nothing for that card (iOS
         * cf8ab472, red team 2026-11-23 H3).
         */
        var heldPegs: ByteArray? = null,
        /** The card proved in this tap that it holds [key] (AUTH answered, its signature checked here over [authNonce]: [authProved]). */
        var proved: Boolean = false,
        /**
         * The sixteen random bytes this phone handed the page for this tap's AUTH (`cardAuthNonce`), used once: an AUTH
         * proves the card's key only over these, never over bytes the page chose (iOS 35e29be8, external audit 2026-11-23, B3-H7).
         */
        var authNonce: ByteArray? = null,
        /**
         * A record (SET_CARD) and a limit (SET_LIMIT) this phone signed in this tap, held until the card answers 9000 to it:
         * then the unit and mint, or the budget and switch, it carries are what the peg keeps for the card (FOXY-HIGH-16).
         */
        var recordSigned: ByteArray? = null,
        var limitSigned: ByteArray? = null,
    ) {
        fun copy(): Seen = Seen(
            limits, unit, mint, unowned, granted, key, moveSigned, setUpBefore, rate, budget, window, owned, said, agreed, rateSigned,
            resetSigned, heldPegs, proved, authNonce, recordSigned, limitSigned,
        )

        val isEmpty: Boolean get() = limits == null && unit == null && mint == null && !unowned && !granted && key == null &&
            moveSigned == null && !setUpBefore && rate == null && budget == null && window == null && !owned && said == null &&
            agreed == null && !rateSigned && resetSigned == null && heldPegs == null && !proved && authNonce == null &&
            recordSigned == null && limitSigned == null
    }

    private fun u32(bytes: ByteArray, i: Int): Long =
        ((bytes[i].toLong() and 0xff) shl 24) or ((bytes[i + 1].toLong() and 0xff) shl 16) or
            ((bytes[i + 2].toLong() and 0xff) shl 8) or (bytes[i + 3].toLong() and 0xff)

    /** The lengths of a GET_INFO answer this phone reads. */
    private val INFO_SIZES = setOf(29, 30, 42, 43, 51, 55, 59)

    /**
     * What this phone keeps of a card after a SELECT of its applet (iOS 51ad6121, NFC-H1). A card chosen again drops its
     * owner's grant (the applet holds it CLEAR_ON_DESELECT) and answers its limit on one payment as 0 to anyone without it,
     * which is "no limit" on the card. Kept as granted, that masked 0 was read as the card's own figure, and a SET_LIMIT with
     * the limit off then matched it and signed with nobody asked. So the grant and the limits it showed go; the card's key
     * stays, since the same card is still in the field and its key is not asked again. A SELECT the card refused leaves
     * nothing of this tap's card.
     */
    fun seenAfterSelect(seen: Seen, chosen: Boolean): Seen {
        if (!chosen) return Seen()
        val after = seen.copy()
        after.granted = false
        after.limits = null
        return after
    }

    /** Whether a GET_INFO answer (29, 30, 42, 43, 51, 55 or 59 bytes) says the card has no owner: byte 16. */
    fun unownedSeen(answer: ByteArray): Boolean = answer.size in INFO_SIZES && answer[16] == 0.toByte()

    /** Whether a GET_INFO answer says the card has an owner: byte 16. */
    fun ownedSeen(answer: ByteArray): Boolean = answer.size in INFO_SIZES && answer[16] == 1.toByte()

    /**
     * What a GET_INFO answered 9000 says of whether the card has an owner, kept in `seen`: "no owner" and "an owner" are
     * never both held, so a card that says it has one is no longer taken as one being set up (iOS cf8ab472, CARD-unowned).
     */
    fun seenAfterInfo(seen: Seen, answer: ByteArray): Seen {
        val after = seen.copy()
        if (unownedSeen(answer)) {
            after.unowned = true
            after.owned = false
        }
        if (ownedSeen(answer)) {
            after.owned = true
            after.unowned = false
        }
        return after
    }

    /**
     * The card has taken this phone as its owner (SET_OWNER P1 = 0 answered 9000): it no longer has no owner, and the
     * numbers held at its set-up have been dealt with ([pegsAtClaim], asked first). iOS cf8ab472.
     */
    fun seenAfterClaim(seen: Seen): Seen {
        val after = seen.copy()
        after.unowned = false
        after.heldPegs = null
        return after
    }

    /** The AUTH label: the card signs SHA-256(SHA-256(label) || SHA-256(label) || the phone's 16 bytes || its own 16 || its key). */
    val AUTH_LABEL: ByteArray = "CashuCard/auth".toByteArray(Charsets.US_ASCII)

    /**
     * Whether an AUTH answered 9000 proves the card holds `key`: the command carries the phone's sixteen random bytes,
     * the answer (status bytes taken off) the card's own sixteen and its BIP-340 signature, checked here as the page
     * checks it. The phone's bytes must be `nonce`, the ones this phone handed out for this tap's AUTH (`cardAuthNonce`):
     * a page that chose its own could replay a proof it had recorded once (iOS 35e29be8, external audit 2026-11-23, B3-H7).
     */
    fun authProved(command: ByteArray, answer: ByteArray, key: ByteArray, nonce: ByteArray?): Boolean {
        if (command.size < 21 || command[1] != 0x15.toByte() || command[4] != 16.toByte() || answer.size != 80 || key.size != 33) return false
        if (nonce == null || nonce.size != 16 || !command.copyOfRange(5, 21).contentEquals(nonce)) return false
        val tag = java.security.MessageDigest.getInstance("SHA-256").digest(AUTH_LABEL)
        val said = tag + tag + command.copyOfRange(5, 21) + answer.copyOfRange(0, 16) + key
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(said)
        return try {
            val curve = fr.acinq.secp256k1.Secp256k1.get()
            curve.pubkeyParse(key)
            curve.verifySchnorr(answer.copyOfRange(16, 80), digest, key.copyOfRange(1, 33))
        } catch (e: Exception) {
            false
        }
    }

    /**
     * The holder's numbers to peg for the card when it takes this phone as its owner (SET_OWNER P1 = 0 answered 9000), or
     * null: only numbers held at this tap's set-up ([Seen.heldPegs], [pegsAtSetUp] when SET_LIMIT_PIN answered), only for a
     * card that proved its key in this tap (`proved`: AUTH over this tap's own nonce, [authProved]; a proof from an earlier
     * tap stands for nothing, B3-H7), never over a peg kept for its key since (red team 2026-11-23 H3), and only numbers
     * the keeper can set here ([numbersSettable]). iOS cf8ab472, 0816f78b, 35e29be8.
     */
    fun pegsAtClaim(seen: Seen, pegs: List<Peg>, proved: Boolean): ByteArray? {
        val held = seen.heldPegs ?: return null
        val key = seen.key ?: return null
        if (!proved || !seen.unowned || seen.setUpBefore || !numbersSettable(held)) return null
        return if (pegs.any { it.card.contentEquals(key) }) null else held
    }

    /**
     * Whether a limit's numbers are ones the keeper can set on this phone: each figure 0 (off) or 1..[MOST_FIGURE] (the
     * keypad's nine digits), and the rate, where the value carries one, 0 (none) or [RATE_LOWEST]..[RATE_HIGHEST] (the
     * prices the page's price check takes). A set-up's numbers come from the phone's own command, so only a script in the
     * page writes others; they are never kept as the keeper's (iOS 0816f78b, external audit 2026-11-23, B3-H7).
     */
    fun numbersSettable(value: ByteArray): Boolean {
        if (!figures(value).values.all { it <= MOST_FIGURE }) return false
        val rate = rateOf(value) ?: return true
        return rate == 0L || rate in RATE_LOWEST..RATE_HIGHEST
    }

    /**
     * The owner key a claim (SET_OWNER P1 = 0) gives the card: the first 65 bytes of its data (04, X, Y), before the
     * clock's anchor (80 bytes) and the check of the owner's c (16) where it carries them. Null for a command of any
     * other shape (iOS 8e70e8d6).
     */
    fun claimOwner(command: ByteArray): ByteArray? {
        if (command.size < 5 || command[1] != 0x43.toByte() || command[2] != 0x00.toByte()) return null
        val length = command[4].toInt() and 0xff
        if (length !in setOf(65, 81, 145, 161) || command.size < 5 + length || command[5] != 0x04.toByte()) return null
        return command.copyOfRange(5, 70)
    }

    /**
     * Whether a claim answered 9000 gave the card this phone's owner key for it (`ours`: the key this phone derived for
     * that card, cardOwnerKey's answer, noted by the gate). A claim for any other key made the card somebody else's: it
     * is not noted as set up on this phone, and nothing is pegged for it (iOS 8e70e8d6, external audit 2026-11-23, B3-H7).
     */
    fun claimIsOurs(command: ByteArray, ours: ByteArray?): Boolean {
        if (ours == null || ours.size != 65) return false
        val given = claimOwner(command) ?: return false
        return given.contentEquals(ours)
    }

    /**
     * Whether a command may go to the card at all, as far as its owner key goes (iOS `claimSendable`): a claim (SET_OWNER
     * P1 = 0) only where it gives the card held (`key`, as it gave it in this tap) the owner key this phone derived for it
     * (`ours`). Checked before it is sent: after the card answered, a blank card being set up was already some other key's
     * (neon audit 2026-11-25, FOXY-HIGH-18). Every other command passes here.
     */
    fun claimSendable(command: ByteArray, key: ByteArray?, ours: (ByteArray) -> ByteArray?): Boolean {
        if (command.size < 3 || command[1] != 0x43.toByte() || command[2] != 0x00.toByte()) return true
        val card = key ?: return false
        return claimIsOurs(command, ours(card))
    }

    /** The owner key in cardOwnerKey's answer ({"pub": 130 hex, from 04}), or null. */
    fun ownerKeyAnswered(text: String?): ByteArray? {
        val json = try {
            text?.let { Json.parse(it) } as? Map<*, *>
        } catch (e: Json.Malformed) {
            null
        } ?: return null
        val hex = json["pub"] as? String ?: return null
        if (hex.length != 130) return null
        val pub = Bytes.fromHex(hex) ?: return null
        return if (pub.size == 65 && pub[0] == 0x04.toByte()) pub else null
    }

    /** The most owner keys the gate keeps noted (CardOwnerGate.noteOwnerKey), the newest kept. */
    const val MOST_OWNER_KEYS_NOTED = 16

    /**
     * A card's limits from its GET_INFO answer of 42 bytes (P1 = 1), 51 (P1 = 3) or 55
     * (P1 = 4), the status bytes off: the day's at 12, the one payment's at 30 and the
     * no-PIN allowance at 34. A quick card (byte 6, bit 16) says its limit on one
     * payment only after its owner's grant in this tap ([granted]); read before it, that
     * figure is left out. From 29 or 30 bytes, the day's alone, and only from a card
     * before 1.3. Null for any other answer.
     */
    fun limitsSeen(answer: ByteArray, granted: Boolean): Map<Figure, Long>? = when (answer.size) {
        29, 30 -> {
            val major = answer[0].toInt() and 0xff
            val minor = answer[1].toInt() and 0xff
            if (major == 0 || (major == 1 && minor < 3)) mapOf(Figure.DAY to u32(answer, 12)) else null
        }
        42, 43, 51, 55, 59 -> {
            val out = linkedMapOf(Figure.DAY to u32(answer, 12), Figure.NO_PIN to u32(answer, 34))
            if (granted || (answer[6].toInt() and 16) == 0) out[Figure.TAP] = u32(answer, 30)
            out
        }
        else -> null
    }

    /** The figures in a limit's value, by its length: 4 bytes the day's, 8 and the one payment's, 12 and the no-PIN allowance (16: and the rate, the phone's price). */
    fun figures(value: ByteArray): Map<Figure, Long> {
        val out = LinkedHashMap<Figure, Long>()
        if (value.size >= 4) out[Figure.DAY] = u32(value, 0)
        if (value.size >= 8) out[Figure.TAP] = u32(value, 4)
        if (value.size >= 12) out[Figure.NO_PIN] = u32(value, 8)
        return out
    }

    /**
     * The rate in a card's GET_INFO answer of 51, 55 or 59 bytes, bytes 44 to 47, 0 where the card has none. The card
     * says it to its owner, after its grant in this tap ([granted]), and zeros to anyone else. Null for any other answer.
     */
    fun rateSeen(answer: ByteArray, granted: Boolean): Long? {
        if (!granted || answer.size !in setOf(51, 55, 59)) return null
        return u32(answer, 44)
    }

    /** A rate written with nobody asked is held within half and twice the card's own (`rateBandLow`, `rateBandHigh`). */
    const val RATE_BAND_LOW = 1L
    const val RATE_BAND_HIGH = 2L

    /** Whether `rate` is within half and twice `card`, the rate the card said. A card that said none (0) is near no rate but none. */
    fun rateNear(rate: Long, card: Long): Boolean {
        if (card <= 0) return rate == 0L
        return rate * 2 >= card * RATE_BAND_LOW && rate <= card * RATE_BAND_HIGH
    }

    /** The rate a limit of 17 or 18 bytes carries (bytes 13 to 16); null for a shorter one, which carries none. */
    fun rateOf(value: ByteArray): Long? = if (value.size == 17 || value.size == 18) u32(value, 13) else null

    /** The rollover budget a limit of 13 bytes or more carries (byte 12); null for a shorter one. */
    fun budgetOf(value: ByteArray): Int? = if (value.size >= 13) value[12].toInt() and 0xff else null

    /** The no-PIN window's switch a limit of 18 bytes carries (byte 17); null for a shorter one. */
    fun windowOf(value: ByteArray): Int? = if (value.size == 18) value[17].toInt() and 0xff else null

    /** Whether the budget and the switch a limit carries are the card's own, as it said them in this tap. One the card did not say holds nothing. */
    fun settingsKept(request: SignRequest, seen: Seen, pegs: List<Peg> = emptyList()): Boolean {
        // as kept for the card (Peg.budget, Peg.window), or, where none is kept, as it said them in a tap it proved its key in
        // (FOXY-HIGH-16): on every path, a keeper's yes too, since the dialog never shows them (review of b32/android, R3)
        val said = trusted(seen)
        val peg = pegs.firstOrNull { it.card.contentEquals(request.key) }
        budgetOf(request.value)?.let { if (it != (peg?.budget ?: said.budget)) return false }
        windowOf(request.value)?.let { if (it != (peg?.window ?: said.window)) return false }
        return true
    }

    /** Whether a limit's rate is one the card's own holds it near: none carried, or one near the rate the card said in this tap. */
    fun rateKept(request: SignRequest, seen: Seen): Boolean {
        val rate = rateOf(request.value) ?: return true
        val said = seen.rate ?: return false
        return rateNear(rate, said)
    }

    /** The card as it will be once it takes a limit just signed: its figures and rate in the value, every other as it said it. */
    fun seenAfter(request: SignRequest, seen: Seen): Seen {
        if (request.label != Label.SET_LIMIT) return seen
        val out = seen.copy()
        // the rate it takes, which what is asked after it in the tap is held near; never taken as agreed
        rateOf(request.value)?.let {
            out.rate = it
            out.rateSigned = true
        }
        val limits = seen.limits ?: return out
        out.limits = limits + figures(request.value)
        return out
    }

    /**
     * A lift: the day's figure 0, and the one payment's 0 wherever the card said one; the
     * no-PIN allowance (where the value carries it) as the card said it; no figure the
     * card did not say; and a card that said in this tap that it has a limit to lift.
     */
    fun isLift(request: SignRequest, seen: Seen, pegs: List<Peg> = emptyList()): Boolean {
        val limits = seen.limits ?: return false
        if (request.label != Label.SET_LIMIT) return false
        if (!((limits[Figure.DAY] ?: 0) > 0 || (limits[Figure.TAP] ?: 0) > 0)) return false
        if (!rateKept(request, seen) || !rateAgreed(request, seen, pegs) || !settingsKept(request, seen, pegs)) return false
        val asked = figures(request.value)
        if (!asked.keys.all { limits[it] != null } || asked[Figure.DAY] != 0L) return false
        if (limits[Figure.TAP] != null && asked[Figure.TAP] != 0L) return false
        val noPin = asked[Figure.NO_PIN]
        if (noPin != null && noPin != limits[Figure.NO_PIN]) return false
        return true
    }

    /** A card's limits as they were before a lift, kept on the phone until they are put back. */
    class Lift(val card: ByteArray, val day: Long, val tap: Long?, val noPin: Long?) {
        constructor(card: ByteArray, from: Map<Figure, Long>) : this(card, from[Figure.DAY] ?: 0, from[Figure.TAP], from[Figure.NO_PIN])

        val figures: Map<Figure, Long>
            get() = buildMap {
                put(Figure.DAY, day)
                tap?.let { put(Figure.TAP, it) }
                noPin?.let { put(Figure.NO_PIN, it) }
            }

        override fun equals(other: Any?): Boolean = other is Lift && card.contentEquals(other.card) && day == other.day && tap == other.tap && noPin == other.noPin
        override fun hashCode(): Int = listOf(card.contentHashCode(), day, tap, noPin).hashCode()
        override fun toString(): String = "Lift($figures)"
    }

    /** Whether this card may be lifted now: no lift is kept for it, or the card is seen holding that lift's figures again. */
    fun mayLift(card: ByteArray, seen: Seen, kept: List<Lift>): Boolean {
        val lift = kept.firstOrNull { it.card.contentEquals(card) } ?: return true
        val limits = seen.limits ?: return false
        return lift.figures.all { (f, n) -> limits[f] == n }
    }

    /** Whether the card is seen holding a kept lift's figures, so that it is done with. */
    fun holds(lift: Lift, limits: Map<Figure, Long>): Boolean = lift.figures.all { (f, n) -> limits[f] == n }

    /**
     * Which kept lift `request` puts back, if any: a set-limit for that card that carries
     * the day's figure, and the one payment's where the lift has one, each the card's
     * before it was lifted, and no other figure but those; to a card seen lifted. Not used
     * up by being signed: the lift is done with when the card is seen holding its figures.
     */
    fun putsBack(request: SignRequest, kept: List<Lift>, seen: Seen, pegs: List<Peg> = emptyList()): Int? {
        val limits = seen.limits
        if (request.label != Label.SET_LIMIT || limits == null) return null
        if (!rateKept(request, seen) || !rateAgreed(request, seen, pegs) || !settingsKept(request, seen, pegs)) return null
        val asked = figures(request.value)
        val i = kept.indexOfFirst { lift ->
            lift.card.contentEquals(request.key) &&
                asked[Figure.DAY] == lift.day && (lift.tap == null || asked[Figure.TAP] == lift.tap) &&
                asked.all { (f, n) -> lift.figures[f] == n } &&
                limits[Figure.DAY] == 0L && (lift.tap == null || limits[Figure.TAP] == 0L)
        }
        return if (i >= 0) i else null
    }

    /** The lifts kept, with this card's replaced by `lift`, sixteen at the most. */
    fun keepLift(kept: List<Lift>, lift: Lift): List<Lift> = (kept.filter { !it.card.contentEquals(lift.card) } + lift).takeLast(16)

    /** A card's unit and mint from its record answer (the status bytes off): the unit at 2, the mint's length at 105 and the mint after it. */
    fun recordSeen(answer: ByteArray): Pair<Int, ByteArray>? {
        if (answer.size < 107) return null
        val length = answer[105].toInt() and 0xff
        if (length !in 1..80 || !(answer.size == 106 + length || answer.size == 109 + length)) return null
        return (answer[2].toInt() and 0xff) to answer.copyOfRange(106, 106 + length)
    }

    /** The mint a record names, and its unit. */
    fun recordMint(value: ByteArray): Pair<Int, ByteArray>? {
        if (value.size <= 100) return null
        val length = value[99].toInt() and 0xff
        if (value.size < 100 + length) return null
        return (value[0].toInt() and 0xff) to value.copyOfRange(100, 100 + length)
    }

    /**
     * The card's figures a set-limit holds to where the keeper named none: as the card said them in this tap, or,
     * where a lift is kept for the card and the card is seen lifted, as they were before that lift.
     */
    fun held(card: ByteArray, seen: Seen, kept: List<Lift>): Map<Figure, Long>? {
        val limits = seen.limits?.toMutableMap() ?: return null
        val lift = kept.firstOrNull { it.card.contentEquals(card) }
        if (lift != null && limits[Figure.DAY] == 0L && (lift.tap == null || limits[Figure.TAP] == 0L)) {
            for ((f, n) in lift.figures) limits[f] = n
        }
        return limits
    }

    /** Whether `request` is what `approval` said yes to. `kept`: the lifts kept on the phone ([held]). */
    fun matches(request: SignRequest, approval: Approval, seen: Seen, kept: List<Lift> = emptyList(), pegs: List<Peg> = emptyList()): Boolean {
        if (approval.label != request.label.raw) return false
        val card = approval.card
        if (card != null && !card.contentEquals(request.key)) return false
        return when (request.label) {
            Label.CHANGE_PIN, Label.RESET, Label.SET_OWNER -> approval.value?.contentEquals(request.value) == true
            Label.SET_CARD -> {
                val record = recordMint(request.value) ?: return false
                val mint = approval.mint ?: return false
                if (!record.second.contentEquals(mint)) return false
                approval.units?.any { (it.toInt() and 0xff) == record.first } ?: true
            }
            Label.SET_LIMIT -> {
                // a yes to a lift is matched by a lift, and by nothing else
                if (approval.lift) return isLift(request, seen, pegs)
                // the rate the keeper was shown, or one near the card's own as it said it in this tap and within 10% of the
                // rate the keeper last agreed to (a yes to limits that names no rate moves the rate no further than that)
                val carried = rateOf(request.value)
                if (carried != null && carried != approval.rate && (!rateKept(request, seen) || !rateAgreed(request, seen, pegs))) return false
                // the rate alone: that rate, every figure the card's own
                if (approval.figures == null) {
                    val rate = approval.rate ?: return false
                    if (carried != rate || !settingsKept(request, seen, pegs)) return false
                    val others = held(request.key, seen, kept) ?: return false
                    return figures(request.value).all { (f, n) -> others[f] == n }
                }
                val numbers = approval.numbers ?: return false
                val cents = approval.cents ?: return false
                // the numbers in what the card counts: its record's unit as it said it in this tap (1, dollars: cents)
                val unit = recordHeld(request.key, seen, pegs)?.first ?: seen.unit ?: return false
                if ((unit == 0x01) != cents || !settingsKept(request, seen, pegs)) return false
                val chosen = approval.figures.toSet()
                val asked = figures(request.value)
                // every figure named is in the value, at the number the keeper was shown
                if (!chosen.all { asked[it] != null }) return false
                val others = held(request.key, seen, kept)
                asked.all { (f, n) -> if (f in chosen) numbers[f] == n else others?.get(f) == n }
            }
            Label.LOAD, Label.REFRESH -> false
        }
    }

    /** The moves kept for a later tap, with the one `request` writes taken out: a yes kept for this card, to this mint and unit. Null when none matches. */
    fun useMove(kept: List<Approval>, request: SignRequest, seen: Seen): List<Approval>? {
        if (request.label != Label.SET_CARD) return null
        val i = kept.indexOfFirst { it.keep && it.card?.contentEquals(request.key) == true && matches(request, it, seen) }
        if (i < 0) return null
        return kept.filterIndexed { j, _ -> j != i }
    }

    /** The moves kept, a newer one for a card replacing the one before it, sixteen at the most. */
    fun keepMove(kept: List<Approval>, move: Approval): List<Approval> =
        (kept.filter { !sameCard(it.card, move.card) } + move).takeLast(16)

    private fun sameCard(a: ByteArray?, b: ByteArray?) = if (a == null || b == null) a == b else a.contentEquals(b)

    /**
     * Whether a SET_LIMIT_PIN answered 9000 (the holder's numbers at a card's first set-up) is kept as the figures and
     * rate agreed: only in a tap where the card said it had no owner and its key was never seen take one here, the tap
     * that sets it up (iOS f54e2b2a), and only where nothing is pegged for that key yet. Any other device that answers
     * 9000 to it moves nothing: an answer nothing proves never replaces what the keeper agreed to (iOS 64b732e3, red team
     * 2026-11-22 H3).
     */
    fun pegsAtSetUp(seen: Seen, pegs: List<Peg>): Boolean {
        if (!seen.unowned || seen.setUpBefore) return false
        val key = seen.key ?: return false
        return pegs.none { it.card.contentEquals(key) }
    }

    /**
     * Whether the owner key signs a load (ALLOW_LOAD, every top-up, which needs no yes): only in a card session open now,
     * for the card held, as it gave its key in this tap (GET_KEY). Never for a key and nonce with no card in the field
     * (iOS 64b732e3, red team 2026-11-22 M5).
     */
    fun loadSigns(request: SignRequest, seen: Seen, sessionOpen: Boolean): Boolean {
        if (request.label != Label.LOAD || !sessionOpen) return false
        val key = seen.key ?: return false
        return key.contentEquals(request.key)
    }

    /**
     * Whether a RESET_CARD (P1 = 0) answered 9000 lets this phone forget `key`'s set-up and its pegs: only after this
     * phone signed a reset for that key in this tap, against the keeper's yes. A device that answers 9000 to a reset
     * nobody signed moves nothing.
     */
    fun dropsAtReset(seen: Seen, key: ByteArray): Boolean = seen.resetSigned?.contentEquals(key) == true

    /**
     * Whether a reset signed lets a RESET_CARD answered 9000 in this tap forget the card ([Seen.resetSigned]): only a
     * whole reset, whose value is empty. A reset with a value (a 1-byte give-up) leaves the card set up, so what this
     * phone kept for it stays (iOS 26336c52, CRD-H1).
     */
    fun signsWholeReset(request: SignRequest): Boolean = request.label == Label.RESET && request.value.isEmpty()

    /** The most card keys kept as having taken an owner ([keepSetUp]). */
    const val MOST_SET_UP = 512

    /**
     * The card keys seen taking an owner, with `key` last, [MOST_SET_UP] at the most. None is ever pushed out (iOS
     * f54e2b2a): a key out of the list could say it has no owner and be set up again with any limit ([signsUnasked]),
     * so once the list is full a new key is not kept (and the set-up that needs it signs nothing) until a reset this
     * phone signed frees a place. A key already kept moves to the end.
     */
    fun keepSetUp(kept: List<ByteArray>, key: ByteArray): List<ByteArray> {
        if (kept.any { it.contentEquals(key) }) return kept.filter { !it.contentEquals(key) } + key
        if (kept.size >= MOST_SET_UP) return kept
        return kept + key
    }

    /**
     * A bitcoin card's figures as the keeper set them, in the sats they were at the moment the keeper chose them: a
     * later write of the same dollars at another price signs with nobody asked while each figure stays within half and
     * twice of these sats ([repegged]). Null is a figure not pegged.
     *
     * `rate`: the card's rate (sats to the dollar) the keeper last agreed to, on a card of either unit: the one written
     * at its set-up, or one a yes named (the rate alone, or with figures), or, for a card kept before this was, the rate
     * it said at the first owner's read that found none here. A rate written with nobody asked is held within half and
     * twice of it as well as of the card's own ([rateAgreed]), so that a price that drifts the same way at each visit
     * cannot walk it. Null, or 0, is none kept yet.
     */
    class Peg(
        val card: ByteArray,
        val day: Long? = null,
        val tap: Long? = null,
        val noPin: Long? = null,
        val rate: Long? = null,
        /**
         * Figures kept as the card held them at its first owner's read here ([figuresAdopted]): the keeper's as they
         * stand, which a limit with nobody asked writes exactly, never re-pegged (red team 2026-11-23 AND-H10, iOS
         * build 3's `held`). Null in a peg kept before this was. A figure in [figures] is the keeper's set one, and wins.
         */
        val held: Map<Figure, Long>? = null,
        /**
         * The card's unit and mint, kept together (FOXY-HIGH-16, iOS `Peg.unit`/`Peg.mint`): from the first owner's read
         * here in which the card proved its key ([recordAdopted]), or from a record this phone signed that the card took.
         * A record written with nobody asked is held to these, never to what a tap's record answer says. Null in a peg kept
         * before this was.
         */
        val unit: Int? = null,
        val mint: ByteArray? = null,
        /** The card's rollover budget and its no-PIN window's switch, kept the same way (iOS `Peg.budget`/`Peg.window`). */
        val budget: Int? = null,
        val window: Int? = null,
    ) {
        val figures: Map<Figure, Long>
            get() = buildMap {
                day?.let { put(Figure.DAY, it) }
                tap?.let { put(Figure.TAP, it) }
                noPin?.let { put(Figure.NO_PIN, it) }
            }

        private fun copy(
            day: Long? = this.day, tap: Long? = this.tap, noPin: Long? = this.noPin, rate: Long? = this.rate,
            held: Map<Figure, Long>? = this.held, unit: Int? = this.unit, mint: ByteArray? = this.mint,
            budget: Int? = this.budget, window: Int? = this.window,
        ) = Peg(card, day, tap, noPin, rate, held, unit, mint, budget, window)

        /** This peg with `figures` set over what it held. */
        fun with(figures: Map<Figure, Long>): Peg =
            copy(day = figures[Figure.DAY] ?: day, tap = figures[Figure.TAP] ?: tap, noPin = figures[Figure.NO_PIN] ?: noPin)

        /** This peg with `rate` as the rate agreed (0 is none, and is not kept). */
        fun withRate(rate: Long): Peg = if (rate > 0) copy(rate = rate) else this

        /** This peg with `figures` held as the card holds them ([held]), over what it held. */
        fun holding(figures: Map<Figure, Long>): Peg = if (figures.isEmpty()) this else copy(held = held.orEmpty() + figures)

        /** This peg with the record (unit and mint, together) and the settings given, where they are given (iOS `settled`). */
        fun settled(record: Pair<Int, ByteArray>?, budget: Int?, window: Int?): Peg = copy(
            unit = record?.first ?: unit, mint = record?.second ?: mint, budget = budget ?: this.budget, window = window ?: this.window,
        )

        override fun equals(other: Any?): Boolean = other is Peg && card.contentEquals(other.card) && day == other.day && tap == other.tap &&
            noPin == other.noPin && rate == other.rate && held.orEmpty() == other.held.orEmpty() && unit == other.unit &&
            (mint?.let { m -> other.mint?.contentEquals(m) == true } ?: (other.mint == null)) && budget == other.budget && window == other.window
        override fun hashCode(): Int = listOf(card.contentHashCode(), day, tap, noPin, rate, held.orEmpty(), unit, mint?.contentHashCode(), budget, window).hashCode()
        override fun toString(): String = "Peg($figures${rate?.let { ", rate $it" } ?: ""}${held?.let { ", held $it" } ?: ""}" +
            "${unit?.let { ", unit $it" } ?: ""}${mint?.let { ", mint ${it.size} bytes" } ?: ""}${budget?.let { ", budget $it" } ?: ""}" +
            "${window?.let { ", window $it" } ?: ""})"
    }

    /**
     * What a tap's own answers stand for when nobody is asked (iOS `trusted`): all of them where the card proved its key in
     * this tap (AUTH over this tap's native nonce), and where it did not, nothing of its record (GET_CARD's unit, mint,
     * budget and switch). An unproved device's record is never what a signature with nobody asked is held to; the peg kept
     * for the card is (neon audit 2026-11-25, FOXY-HIGH-16).
     */
    fun trusted(seen: Seen): Seen {
        if (seen.proved) return seen
        return seen.copy().also { it.unit = null; it.mint = null; it.budget = null; it.window = null }
    }

    /** The card's unit and mint as kept for it ([Peg.unit], [Peg.mint], together), or, where none is kept, as `seen` said them. */
    fun recordHeld(card: ByteArray, seen: Seen, pegs: List<Peg>): Pair<Int, ByteArray>? {
        val peg = pegs.firstOrNull { it.card.contentEquals(card) }
        val pu = peg?.unit
        val pm = peg?.mint
        if (pu != null && pm != null) return pu to pm
        if (seen.key?.contentEquals(card) != true) return null
        val unit = seen.unit ?: return null
        val mint = seen.mint ?: return null
        return unit to mint
    }

    /**
     * The peg for a card that proved its key in this tap, with its record (unit and mint together), its rollover budget and
     * its no-PIN switch kept where the peg had none of them yet (iOS `recordAdopted`): what a later signature with nobody
     * asked is held to, whatever a later tap's record says. Null where nothing is added, the card did not prove its key, or
     * the pegs kept are full.
     */
    fun recordAdopted(card: ByteArray, seen: Seen, pegs: List<Peg>): Peg? {
        if (!seen.proved || !seen.owned || seen.key?.contentEquals(card) != true) return null
        val was = pegs.firstOrNull { it.card.contentEquals(card) }
        if (was == null && pegs.size >= MOST_PEGS) return null
        val base = was ?: Peg(card)
        val unit = seen.unit
        val mint = seen.mint
        val record = if ((base.unit == null || base.mint == null) && unit != null && mint != null) unit to mint else null
        val peg = base.settled(record, seen.budget.takeIf { base.budget == null }, seen.window.takeIf { base.window == null })
        return if (peg == base) null else peg
    }

    /** The keeper's 2026-11-19 rule: a rate signed without the keeper's yes to it stays within this many percent of the rate agreed. */
    const val AGREED_BAND_PERCENT = 10L

    /**
     * Whether the price `rate` means (dollars for one bitcoin, 100,000,000 / rate) is within [AGREED_BAND_PERCENT] of the
     * price `agreed` means, up or down (iOS f54e2b2a `rateWithin`): agreed price x 0.9 <= price <= agreed price x 1.1, so
     * agreed / 1.1 <= rate <= agreed / 0.9, exactly in whole numbers: rate x 11 >= agreed x 10 and rate x 9 <= agreed x 10
     * (64 bits, which no 32-bit rate overflows). No agreed rate (0) holds none.
     */
    fun rateWithinAgreed(rate: Long, agreed: Long): Boolean {
        if (agreed <= 0) return false
        val a = agreed * 10
        return rate * (10 + AGREED_BAND_PERCENT / 10) >= a && rate * (10 - AGREED_BAND_PERCENT / 10) <= a
    }

    /** The rates a yes may name, sats per dollar: $1,000,000 to $5,000 for one bitcoin (iOS `rateLowest`, `rateHighest`). */
    const val RATE_LOWEST = 100L
    const val RATE_HIGHEST = 20_000L

    /**
     * Whether a limit's rate is one the keeper agreed to for this card holds: none carried, or one within
     * [AGREED_BAND_PERCENT] of the rate the keeper last agreed to ([Peg.rate]: the one written at its set-up, one a yes
     * named, or the one the card said at the first owner's read that found none kept, before anything was signed in that
     * tap). The keeper's rule of 2026-11-19, "10% everywhere": it holds what signs unasked, a lift, a put-back and a yes
     * to limits that names no rate; beyond it the keeper's yes, which names the new rate, is needed. A rate signed in this
     * tap never counts as agreed, so the band cannot be walked in a tap or across taps. With no rate agreed, only a card
     * that said it has none may write none. `pegs` (the phone's kept list) where the caller has it, else [Seen.agreed].
     * iOS d7a00a41 held half to twice of the agreed rate, and only for what signs unasked (the red team's iOS F1).
     */
    fun rateAgreed(request: SignRequest, seen: Seen, pegs: List<Peg> = emptyList()): Boolean {
        val rate = rateOf(request.value) ?: return true
        val agreed = pegs.firstOrNull { it.card.contentEquals(request.key) }?.rate?.takeIf { it > 0 } ?: seen.agreed?.takeIf { it > 0 }
            ?: return rate == 0L && seen.said == 0L
        return rateWithinAgreed(rate, agreed)
    }

    /** The most cards a peg is kept for ([keepPeg]): as many as the card keys kept as set up ([MOST_SET_UP]), iOS's `mostPegs`. */
    const val MOST_PEGS = 512

    /** The pegs kept, with this card's replaced by `peg`, [MOST_PEGS] at the most. */
    fun keepPeg(kept: List<Peg>, peg: Peg): List<Peg> = (kept.filter { !it.card.contentEquals(peg.card) } + peg).takeLast(MOST_PEGS)

    /**
     * Whether every figure a limit carries is the figure kept for this card (the keeper's, [Peg]: set at its set-up or
     * by a yes, [Peg.figures], or held as the card had it at the first owner's read that found none, [Peg.held]), or, on
     * a bitcoin card (unit 0), a set figure whose sats stay within half and twice of the sats it was set at (a re-peg at
     * today's price). Never merely because the card said it in this tap: GET_INFO's figures are an answer nothing proves,
     * and a relay that rewrote them had a routine rate update sign every limit off, or each at 0x7FFFFFFF, with nobody
     * asked (red team 2026-11-23 AND-H10, as iOS build 3). A figure kept at 0 (turned off) passes only as 0, to a card
     * that says 0 (red team 2026-11-22 H3). A dollar card's figures never move. Anything else asks the keeper.
     *
     * A bitcoin card is one that says so in a tap it proved its key in (`seen` is [trusted]) and, where a unit is kept for
     * it ([Peg.unit], FOXY-HIGH-16), is kept as one: a card kept as a dollar card is never re-pegged, whatever a later
     * tap's record says (iOS d0deb8bb `peg?.unit ?? seen.unit`; Android also asks the tap, so it never re-pegs where
     * either says otherwise).
     */
    fun repegged(request: SignRequest, seen: Seen, pegs: List<Peg>): Boolean {
        val limits = seen.limits ?: return false
        val peg = pegs.firstOrNull { it.card.contentEquals(request.key) }
        val set = peg?.figures.orEmpty()
        val held = peg?.held.orEmpty()
        val keptOther = peg?.unit?.let { it != 0x00 } == true
        return figures(request.value).all { (f, n) ->
            val was = set[f]
            if (was != null) {
                if (n == was) return@all was != 0L || limits[f] == 0L
                if (seen.unit != 0x00 || keptOther || was == 0L) return@all false
                return@all n * 2 >= was && n <= was * 2
            }
            val kept = held[f] ?: return@all false
            n == kept && (kept != 0L || limits[f] == 0L)
        }
    }

    /**
     * The figures a card said to its owner's grant in this tap (GET_INFO), taken as the keeper's ([Peg.held]) where none
     * is kept for them yet: a card set up before figures were kept, or on a phone restored from the words. As the rate is
     * at its first owner's read ([seedsAgreed]): only a card that said it has an owner, under the grant, with no lift kept
     * for it (its figures are lifted then, not the keeper's), before anything was signed in the tap, and only while the
     * pegs kept have room. Null for none (iOS build 3 `figuresAdopted`, AND-H10).
     */
    /**
     * The largest figure the keeper can set a limit to on this phone: the keypad takes nine digits (999,999,999 sats, or
     * $9,999,999.99 in cents). A card that says more at its first owner's read is not taken to hold the keeper's figure
     * ([figuresAdopted], iOS 22911482), and a set-up's numbers over it peg nothing ([numbersSettable]).
     */
    const val MOST_FIGURE = 999_999_999L

    /**
     * A figure a first owner's read may keep as the keeper's: a limit that is on, and no more than the keeper can set here
     * ([MOST_FIGURE]; 0x7FFFFFFF is no limit). A relay that rewrote the card's answer to one just below no limit is kept as
     * one with no figures, so a routine update to it asks (iOS 92f27df0, 22911482).
     */
    fun adoptable(n: Long): Boolean = n in 1..MOST_FIGURE

    /**
     * Whether a read of `card` that asks no proof of its key (a withdrawal's) should ask it after all (iOS `needsProof`,
     * review of b32/ios-native R2): true where the peg kept for it holds no unit, mint, budget or switch yet (a card set up
     * before they were kept) and the card has not proved its key in this tap. Without a proof the phone believes none of the
     * tap's own (`trusted`), so a lift or a put-back carrying them would be refused after the PIN; one AUTH keeps them for
     * good (`recordAdopted`). Pegs that could not be read (`pegs` null) say yes: the proof costs a second, a refusal a dead
     * end. Speed only: every rule still holds.
     */
    fun needsProof(card: ByteArray, seen: Seen, pegs: List<Peg>?): Boolean {
        if (seen.proved && seen.key?.contentEquals(card) == true) return false
        if (pegs == null) return true
        val peg = pegs.firstOrNull { it.card.contentEquals(card) } ?: return true
        return peg.unit == null || peg.mint == null || peg.budget == null || peg.window == null
    }

    fun figuresAdopted(card: ByteArray, seen: Seen, pegs: List<Peg>, lifted: Boolean): Map<Figure, Long>? {
        // only from a card that proved its key in this tap (FOXY-HIGH-16): a device answering as the card is never the keeper's figures
        if (!seen.proved || !seen.owned || !seen.granted || lifted || seen.rateSigned || seen.key?.contentEquals(card) != true) return null
        val limits = seen.limits ?: return null
        val peg = pegs.firstOrNull { it.card.contentEquals(card) }
        if (peg == null && pegs.size >= MOST_PEGS) return null
        val have = peg?.held.orEmpty() + peg?.figures.orEmpty()
        // never a figure of 0 (off) or over MOST_FIGURE (0x7FFFFFFF is no limit at all) without the keeper's yes: a relay at this
        // first read would otherwise make it the kept figure for good; left unkept, a routine update asks (AND-H10, iOS 22911482)
        val missing = limits.filter { (f, n) -> f !in have && adoptable(n) }
        return missing.ifEmpty { null }
    }

    /**
     * What signs with nobody asked, because it changes nothing the keeper chose:
     *  - a limit (Cashu Card 2.3, 17 or 18 bytes) whose figures are the card's own, said in this tap, or figures the
     *    keeper set in dollars re-pegged at today's price within half and twice of the sats they were set at
     *    ([repegged]); whose rollover budget and no-PIN switch are the card's own; and whose rate is within half and
     *    twice of the rate the card said in this tap and of the rate the keeper last agreed to ([rateAgreed]: the rate
     *    follows the phone's price, and cannot be walked away from that one); a card that said none is not given its
     *    first this way;
     *  - REFRESH, for the card held, which said in this tap that it has an owner: a block header is the time, where its
     *    time is within [REFRESH_FRESH_S] of this phone's clock ([headerFresh]);
     *  - a record at the card's own mint and unit, said in this tap: only its refund key
     *    changes, and that is checked to be this phone's (SeedActions.cardOwnerSign).
     */
    /** How far a REFRESH header's time may be from this phone's clock and still sign with nobody asked (iOS `refreshFresh`). */
    const val REFRESH_FRESH_S = 3L * 3600

    /**
     * Whether a REFRESH value (a block header, 80 bytes, or the header and 01) carries a time (bytes 68 to 71,
     * little-endian) within [REFRESH_FRESH_S] of `nowS`, seconds since 1970 (iOS `headerFresh`).
     */
    fun headerFresh(value: ByteArray, nowS: Long): Boolean {
        if (value.size != 80 && value.size != 81) return false
        var time = 0L
        for (i in 71 downTo 68) time = (time shl 8) or (value[i].toLong() and 0xff)
        return kotlin.math.abs(nowS - time) <= REFRESH_FRESH_S
    }

    fun signsUnasked(
        request: SignRequest,
        seen: Seen,
        pegs: List<Peg> = emptyList(),
        nowS: Long = System.currentTimeMillis() / 1000,
    ): Boolean = when (request.label) {
        /* Never because the card said in this tap that it has no owner (iOS b19/cardapp 1a7de815): that is its own answer,
         * which nothing proves, and a phone restored from the words has no list of the cards it set up (CardsSetUp is this
         * device's alone), so a relay of its own card saying "no owner" was signed any limit at all. A card of 2.3 takes
         * its first numbers under its PIN at its set-up (SET_LIMIT_PIN, before the claim), and a limit the owner key signs
         * is only ever for a card that has an owner: held to the same rules as every other. */
        Label.SET_LIMIT -> {
            // the card's record as kept for it, or said in a tap it proved its key in; never an unproved device's (FOXY-HIGH-16)
            val said = trusted(seen)
            when {
                rateOf(request.value) == null || !rateKept(request, seen) || !rateAgreed(request, seen, pegs) ||
                    !settingsKept(request, said, pegs) -> false
                else -> repegged(request, said, pegs)
            }
        }
        /* Only a header whose time is within REFRESH_FRESH_S of this phone's clock, in either form: the page refreshes only
         * with a header it fetched within that window, and the card checks nothing but its proof of work, so a real header
         * from days back, signed unasked, rewound the card's day and its rollover budget (neon audit 2026-11-25,
         * FOXY-HIGH-17). Outside it, the keeper is asked as for anything else. */
        Label.REFRESH -> seen.owned && seen.key?.contentEquals(request.key) == true && headerFresh(request.value, nowS)
        Label.SET_CARD -> {
            // at the mint and unit kept for the card (Peg), or said in a tap it proved its key in (FOXY-HIGH-16)
            val record = recordMint(request.value)
            val held = recordHeld(request.key, trusted(seen), pegs)
            record != null && held != null && record.first == held.first && record.second.contentEquals(held.second)
        }
        else -> false
    }

    /** How the owner key signs a request ([way]): a lift, unasked, a put-back of kept lift `index`, or yes `index`, used up. */
    sealed class Way {
        object Lift : Way()
        object Unasked : Way()
        data class PutBack(val index: Int) : Way()
        data class Yes(val index: Int) : Way()
    }

    /**
     * How the owner key signs `request` (any label but load), iOS's `CardOwner.way` (6060463c), in this order: a lift
     * under a lift's yes; what signs unasked; a put-back of a kept lift; a yes it matches (to be used up). `yeses` are
     * the yeses for this session alone, and the index is into them; `lifts` and `pegs` what the phone keeps. Pure: the
     * gate keeps and uses up what the way says (CardOwnerGate.allows). Null: nothing signs it.
     */
    fun way(
        request: SignRequest,
        seen: Seen,
        yeses: List<Approval>,
        lifts: List<Lift>,
        pegs: List<Peg>,
        nowS: Long = System.currentTimeMillis() / 1000,
    ): Way? {
        // the card held gave its key in this tap (GET_KEY), and what is signed is for it
        val key = seen.key ?: return null
        if (!key.contentEquals(request.key)) return null
        if (request.label == Label.SET_LIMIT && seen.limits != null && yeses.any { it.lift && matches(request, it, seen, pegs = pegs) } &&
            mayLift(request.key, seen, lifts)
        ) {
            return Way.Lift
        }
        if (signsUnasked(request, seen, pegs, nowS)) return Way.Unasked
        putsBack(request, lifts, seen, pegs)?.let { return Way.PutBack(it) }
        val i = yeses.indexOfFirst { !it.lift && matches(request, it, seen, lifts, pegs) }
        return if (i >= 0) Way.Yes(i) else null
    }

    /**
     * Whether the rate a card says to its owner's grant ([Seen.said]) is taken as the one agreed, at an owner's read
     * (iOS `seedsAgreed`): only for a card with no agreed rate kept (one set up before this phone kept one), only a rate
     * it holds (not 0), only while the pegs kept have room ([MOST_PEGS]), and not once a rate was signed in the tap. Once
     * the pegs are full, a card missing from them may have been pushed out by others (fake set-ups), and the rate it
     * holds now is no more than what was last signed for it: it is not taken as agreed, and nothing but its keeper's
     * yes to a rate signs one for it.
     */
    fun seedsAgreed(card: ByteArray, seen: Seen, pegs: List<Peg>): Boolean {
        val said = seen.said ?: return false
        // a rate no keeper could agree to here (RATE_LOWEST..RATE_HIGHEST) is not taken as agreed (iOS 0816f78b, B3-H7)
        if (said !in RATE_LOWEST..RATE_HIGHEST || seen.rateSigned) return false
        // and only from a card that proved its key in this tap (FOXY-HIGH-16)
        if (!seen.proved) return false
        return (pegs.firstOrNull { it.card.contentEquals(card) }?.rate ?: 0L) == 0L && pegs.size < MOST_PEGS
    }

    /** What the phone asks in its own dialog, outside the page, before a yes is kept. Every word is here; what is named is read from the approval. */
    data class Question(
        val title: String,
        val message: String,
        val yes: String,
        /** The screen lock after the yes, asked fresh: never the seed already opened, nor the moments after an unlock. */
        val askOwner: Boolean,
        /** What Android shows when it asks. */
        val reason: String,
    )

    /** How long the yes of a card question takes no tap once its dialog is up (CardOwner.armSeconds): every card question's. */
    const val ARM_MS = 600L

    /** How long, after a card question answered no (or not at all), another is refused: every card question (pauseSeconds). */
    const val PAUSE_MS = 10_000L

    /** The wait before `question`'s yes takes a tap: every card question's alike (iOS Build 27 `armAfter`). */
    @Suppress("UNUSED_PARAMETER")
    fun armAfter(question: Question): Long = ARM_MS

    /** Whether `question` is refused for [PAUSE_MS] after a card question was answered no: every card question. */
    @Suppress("UNUSED_PARAMETER")
    fun pausedAfterNo(question: Question): Boolean = true

    /** What a yes that names a lift adds to its question. */
    const val LIFT_WORDS = "Its limit is lifted for the money that comes off it, then put back as it was."

    fun question(approval: Approval): Question? {
        val asked = ownQuestion(approval) ?: return null
        if (!approval.lift) return asked
        // the lift alone says the lift itself, once (iOS b19/cardapp 1a7de815; red team 2026-11-19: it was said twice)
        if (Label.of(approval.label) == Label.SET_LIMIT && approval.figures == null) return asked
        // the lift, said in the same dialog: what it is for, and that it is put back
        val liftWords = FoxyLang.string(R.string.card_lift_words, LIFT_WORDS)
        return asked.copy(message = asked.message + " " + liftWords)
    }

    private fun ownQuestion(approval: Approval): Question? {
        val label = Label.of(approval.label) ?: return null
        val card = approval.card?.let {
            FoxyLang.string(R.string.card_key_begins, "The card whose key begins %1\$s.", shortHex(it.copyOfRange(1, it.size), 8))
        } ?: FoxyLang.string(R.string.card_next_held, "The next card held to this phone.")
        return when (label) {
            Label.LOAD, Label.REFRESH -> null
            Label.SET_LIMIT -> if (approval.lift && approval.figures == null) {
                val liftMsg = FoxyLang.string(
                    R.string.card_lift_message,
                    "Its limit is lifted for this withdrawal, so that it signs for the whole amount, then put back as it was.",
                )
                Question(
                    FoxyLang.string(R.string.card_lift_title, "Lift this card's limit?"),
                    "$card $liftMsg",
                    FoxyLang.string(R.string.card_lift_yes, "Lift"),
                    false,
                    "",
                )
            } else if (approval.figures == null && approval.rate != null) {
                val noChange = FoxyLang.string(R.string.card_rate_no_limit_change, "Its limits won't change.")
                Question(
                    FoxyLang.string(R.string.card_rate_title, "Change this card's Bitcoin price?"),
                    "$card ${rateWords(approval.rate)} $noChange",
                    FoxyLang.string(R.string.card_change_yes, "Change"),
                    false,
                    "",
                )
            } else {
                val names = mapOf(
                    Figure.DAY to FoxyLang.string(R.string.card_limit_day_name, "its daily limit"),
                    Figure.TAP to FoxyLang.string(R.string.card_limit_tap_name, "its limit on one payment"),
                    Figure.NO_PIN to FoxyLang.string(R.string.card_limit_nopin_name, "its allowance without a PIN"),
                )
                val off = approval.off.orEmpty()
                val cents = approval.cents ?: false
                // each figure set, with the number it is set to
                val set = approval.figures.orEmpty().filter { it !in off }.map { f ->
                    val amt = amount(approval.numbers?.get(f) ?: 0, cents)
                    when (f) {
                        Figure.DAY -> FoxyLang.string(R.string.card_limit_day_changes, "Its daily limit changes to %1\$s.", amt)
                        Figure.TAP -> FoxyLang.string(R.string.card_limit_tap_changes, "Its limit on one payment changes to %1\$s.", amt)
                        Figure.NO_PIN -> FoxyLang.string(R.string.card_limit_nopin_changes, "Its allowance without a PIN changes to %1\$s.", amt)
                    }
                }
                val none = approval.figures.orEmpty().filter { it in off }.mapNotNull { names[it] }
                val said = ArrayList<String>()
                if (set.isNotEmpty()) {
                    val pays = FoxyLang.string(R.string.card_limit_pays_without_phone, "The card pays that much without this phone.")
                    said.add((set + pays).joinToString(" "))
                }
                if (none.isNotEmpty()) {
                    val joined = list(none)
                    val line = if (none.size == 1) {
                        FoxyLang.string(
                            R.string.card_limit_off_one,
                            "%1\$s is taken off: no limit, so the card pays any amount there without this phone.",
                            joined,
                        )
                    } else {
                        FoxyLang.string(
                            R.string.card_limit_off_many,
                            "%1\$s are taken off: no limit, so the card pays any amount there without this phone.",
                            joined,
                        )
                    }
                    said.add(capitalized(line))
                }
                approval.rate?.let { said.add(rateWords(it)) }
                Question(
                    FoxyLang.string(R.string.card_limits_title, "Change this card's limits?"),
                    (listOf(card) + said).joinToString(" "),
                    FoxyLang.string(R.string.card_change_yes, "Change"),
                    false,
                    "",
                )
            }
            // the PIN is never shown here: what this dialog can say of it is that it changes, and how many digits it has
            Label.CHANGE_PIN -> {
                val pinMsg = FoxyLang.string(
                    R.string.card_pin_message,
                    "Its PIN becomes the %1\$d-digit PIN just typed on this phone, and the PIN it has now stops working.",
                    approval.value?.size ?: 0,
                )
                Question(
                    FoxyLang.string(R.string.card_pin_title, "Change this card's PIN?"),
                    "$card $pinMsg",
                    FoxyLang.string(R.string.card_pin_yes, "Change PIN"),
                    true,
                    FoxyLang.string(R.string.card_pin_reason, "Change a card's PIN"),
                )
            }
            Label.SET_OWNER -> {
                val value = approval.value ?: ByteArray(0)
                val ownerHex = groupedHex(if (value.isEmpty()) value else value.copyOfRange(1, value.size), OWNER_KEY_SHOWN)
                val ownerMsg = FoxyLang.string(
                    R.string.card_owner_message,
                    "From then on it takes orders only from the wallet whose key begins %1\$s, and no longer from this phone.",
                    ownerHex,
                )
                Question(
                    FoxyLang.string(R.string.card_owner_title, "Give this card to another wallet?"),
                    "$card $ownerMsg",
                    FoxyLang.string(R.string.card_owner_yes, "Give It Away"),
                    true,
                    FoxyLang.string(R.string.card_owner_reason, "Give a card to another wallet"),
                )
            }
            Label.SET_CARD -> {
                val mint = approval.mint?.let { m -> if (m.all { it >= 0 }) String(m, Charsets.US_ASCII) else null }
                    ?: FoxyLang.string(R.string.card_mint_unreadable, "a mint this phone cannot read")
                val units = approval.units
                val holds = when {
                    units != null && units.contentEquals(byteArrayOf(0x00)) -> FoxyLang.string(R.string.card_unit_bitcoin, "bitcoin")
                    units != null && units.contentEquals(byteArrayOf(0x01)) -> FoxyLang.string(R.string.card_unit_dollars, "dollars")
                    else -> FoxyLang.string(R.string.card_unit_current, "the currency it holds")
                }
                val moveMsg = FoxyLang.string(
                    R.string.card_move_message,
                    "It will hold %1\$s at %2\$s, and money it cannot spend goes back to this phone's own key.",
                    holds,
                    mint,
                )
                Question(
                    FoxyLang.string(R.string.card_move_title, "Move this card to another mint?"),
                    "$card $moveMsg",
                    FoxyLang.string(R.string.card_move_yes, "Move"),
                    true,
                    FoxyLang.string(R.string.card_move_reason, "Move a card to another mint"),
                )
            }
            Label.RESET -> {
                // the let-go of one opening's change is a value of one byte, its number; anything else is a whole reset
                val opening = approval.value?.takeIf { it.size == 1 }?.first()
                if (opening == null) {
                    val resetMsg = FoxyLang.string(
                        R.string.card_reset_message,
                        "It goes back to how it came, with a new key, and this phone no longer owns it.",
                    )
                    Question(
                        FoxyLang.string(R.string.card_reset_title, "Reset this card?"),
                        "$card $resetMsg",
                        FoxyLang.string(R.string.card_reset_yes, "Reset"),
                        true,
                        FoxyLang.string(R.string.card_reset_reason, "Reset a card"),
                    )
                } else {
                    val giveUpMsg = FoxyLang.string(
                        R.string.card_give_up_message,
                        "The change it is owed under opening %1\$d is given up for good.",
                        opening.toInt() and 0xff,
                    )
                    Question(
                        FoxyLang.string(R.string.card_give_up_title, "Give up this card's change?"),
                        "$card $giveUpMsg",
                        FoxyLang.string(R.string.card_give_up_yes, "Give Up"),
                        true,
                        FoxyLang.string(R.string.card_give_up_reason, "Give up a card's change"),
                    )
                }
            }
        }
    }

    /** A whole number with commas every three digits. */
    private fun grouped(v: Long): String = String.format(java.util.Locale.ROOT, "%,d", v)

    /** A limit's number as the dialog says it: cents as dollars ("$12", "$12.50", "$1,234.05"), sats as sats ("1 sat", "5,000 sats"). */
    fun amount(n: Long, cents: Boolean): String {
        if (!cents) return grouped(n) + if (n == 1L) " sat" else " sats"
        val part = n % 100
        return "$" + grouped(n / 100) + if (part == 0L) "" else "." + (if (part < 10) "0" else "") + part
    }

    /** A rate as the dialog says it: dollars for one bitcoin, to the nearest dollar. */
    fun rateWords(rate: Long): String {
        val dollars = if (rate > 0) (100_000_000L + rate / 2) / rate else 0L
        val price = "$" + grouped(dollars)
        return FoxyLang.string(
            R.string.card_rate_words,
            "It'll count one bitcoin as %1\$s when it checks a payment against its limits.",
            price,
        )
    }

    /** "a", "a and b", "a, b and c". */
    private fun list(items: List<String>): String = when (items.size) {
        0 -> FoxyLang.string(R.string.card_limits_default_name, "its limits")
        1 -> items[0]
        2 -> FoxyLang.string(R.string.card_list_two, "%1\$s and %2\$s", items[0], items[1])
        3 -> FoxyLang.string(R.string.card_list_three, "%1\$s, %2\$s and %3\$s", items[0], items[1], items[2])
        else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
    }

    /** The first `count` hex characters of `bytes`, lowercase. */
    private fun shortHex(bytes: ByteArray, count: Int): String = Bytes.hex(bytes).take(count)

    /**
     * How many hex characters of a new owner key the question shows: 24, 96 bits, which no one can find a second key to
     * match by trying keys, in six groups of four a person can read against the other wallet's.
     */
    const val OWNER_KEY_SHOWN = 24

    /** The first `count` hex characters of `bytes`, lowercase, in groups of four. */
    private fun groupedHex(bytes: ByteArray, count: Int): String = shortHex(bytes, count).chunked(4).joinToString(" ")

    private fun capitalized(text: String): String = text.take(1).uppercase(FoxyLang.localeFor()) + text.drop(1)

    // MARK: The key

    /** What is HMACed for a counter: the tag, a zero byte, the card's key and, from counter 1 on, the counter. */
    fun hashInput(cardKey: ByteArray, counter: Int): ByteArray {
        require(counter in 0..255)
        val head = TAG + byteArrayOf(0x00) + cardKey
        return if (counter > 0) head + byteArrayOf(counter.toByte()) else head
    }

    /**
     * d: the first h(counter) that is not 0 mod n, as 32 bytes, for counters 0, 1, 2
     * and so on. `hash` answers h(counter). A 256-bit value is below 2n, so mod n
     * is one subtraction. Null only if all 256 counters gave 0, which does not happen.
     */
    fun scalar(hash: (counter: Int) -> ByteArray): ByteArray? {
        for (counter in 0..255) {
            val digest = hash(counter)
            try {
                val d = NUT13.reducedOnce(digest, ORDER)
                if (!Bytes.isZero(d)) return d
            } finally {
                Bytes.wipe(digest)
            }
        }
        return null
    }

    /** The owner private key for the card with this key, as 32 bytes. The caller wipes it. */
    fun scalar(seed: NUT13.Seed, cardKey: ByteArray): ByteArray? {
        val mac = try {
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(seed.bytes(), "HmacSHA256")) }
        } catch (e: Exception) {
            throw NUT13.Failure.Platform()
        }
        return scalar { counter -> mac.doFinal(hashInput(cardKey, counter)) }
    }

    /** Runs `body` with this card's owner private key, and wipes it after. The key must not be kept or answered. */
    private fun <T> withPrivateKey(seed: NUT13.Seed, cardKey: ByteArray, body: (ByteArray) -> T): T {
        val d = scalar(seed, cardKey) ?: throw NUT13.Failure.InvalidKey()
        try {
            return body(d)
        } finally {
            Bytes.wipe(d)
        }
    }

    /** The owner public key: 65 bytes, 04 ‖ X ‖ Y. */
    fun publicKey(seed: NUT13.Seed, cardKey: ByteArray): ByteArray = withPrivateKey(seed, cardKey) { P256.publicKey(it) }

    /** What the card verifies: "CashuCard/" and the label, the nonce, the value. */
    fun message(label: Label, nonce: ByteArray, value: ByteArray): ByteArray =
        "CashuCard/".toByteArray(Charsets.US_ASCII) + label.raw.toByteArray(Charsets.US_ASCII) + nonce + value

    /** The owner's signature for a request that has passed its checks: ECDSA over P-256, SHA-256 of the message, DER. */
    fun signature(request: SignRequest, seed: NUT13.Seed): ByteArray {
        val signed = message(request.label, request.nonce, request.value)
        return withPrivateKey(seed, request.key) { P256.sign(it, signed) }
    }
}
