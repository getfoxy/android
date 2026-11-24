package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.network.OnionInbox
import io.islandbitcoin.foxy.nostr.NostrCrypto
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * What the three payment deliveries let the page send, apart from the bridges so the rules are tested on their own: a port
 * of Foxy/Bridge/DeliveryRules.swift (iOS build 3, b377babd).
 *
 * Red team 2026-11-22 NET-H2: a script that ran in the page could hand what the page holds to an address of its own through
 * `httpsPost`, `onionPost` or `nostrSend`, and nothing native asked. [io.islandbitcoin.foxy.network.HostApprovals] is the
 * one native answer to "a script ran in the page", and it guards `httpsPost` as it guards `mintRequest`: the first payment to
 * a website Foxy has not contacted asks in a native dialog ([askBeforePosting], [NetBridge]). `onionPost` and `nostrSend` are
 * every payment between two Foxys, so a dialog per peer or relay would be a new screen on most first payments: they get none,
 * and what they carry is held to a payment's shape and size instead ([onionPaymentProblem], [nostrProblem], [DeliveryBridge]).
 *
 * Outside audit 2026-11-23 (iOS B3-H11, Android AND-H12): every field of what they carry is held to its shape and size,
 * counted in UTF-8 bytes and matched whole, and a Nostr body is one of the messages the page sends (a payer's pieces a till
 * passes on held to their sizes, not to Foxy's shape). An onion payment is made again from what a payment holds and nothing
 * else ([onionPaymentBody], iOS F9). The relay rule (only relays Foxy ships or the person allowed) is built and switched off
 * ([GATE_RELAYS]) until the keeper decides, as on iOS.
 *
 * JSON here is [Json.parse]'s: numbers are [Double], booleans [Boolean], and a JSON null is a key that is there with the value
 * null, which every rule refuses where iOS's NSNull is refused.
 */
object DeliveryRules {
    /** The largest payment one Foxy's onion inbox takes ([OnionInbox.LARGEST_PAYMENT], 256 KiB). */
    const val ONION_LARGEST = OnionInbox.LARGEST_PAYMENT

    /** The most proofs one payment over an onion may carry: the receiver's own rule (07-request-delivery.js, 500). */
    const val ONION_MOST_PROOFS = 500

    /** The largest Nostr payment or message: half of NIP-44's longest (the page's `CID_SEND_MAX`). */
    const val NOSTR_LARGEST = NostrCrypto.LONGEST_MESSAGE / 2

    const val TOO_LARGE = "That payment is too large to send."
    const val NOT_A_PAYMENT = "That is not a payment Foxy will send."
    const val TOO_LARGE_FOR_NOSTR = "That payment is too large to send over Nostr."
    const val NOT_A_NOSTR_MESSAGE = "That is not a message Foxy will send over Nostr."

    /** The longest `memo` a payment carries, in UTF-8 bytes. */
    const val ONION_LONGEST_MEMO = 200

    /** The most signatures one proof's witness carries. */
    const val ONION_MOST_SIGNATURES = 16

    /** The longest mint address, unit and request id a payment names, in UTF-8 bytes. */
    const val LONGEST_MINT = 512
    const val LONGEST_UNIT = 16
    const val LONGEST_REQUEST_ID = 256

    /** The longest NUT-10 secret or witness, in UTF-8 bytes, and the most tags a secret carries and values a tag names. */
    const val LONGEST_SECRET = 4096
    const val MOST_TAGS = 8
    const val MOST_TAG_VALUES = 10

    /** The most tags, values per tag and bytes per value a passed-on secret carries. */
    const val PASSED_ON_MOST_TAGS = 16
    const val PASSED_ON_MOST_VALUES = 16
    const val PASSED_ON_LONGEST_VALUE = 128

    /** 2^53: the largest whole number a JSON number holds exactly. */
    private const val EXACT = 9_007_199_254_740_992.0

    /** The keys of a payment the page sends to another Foxy's onion, each with the type the page gives it. */
    val ONION_STRINGS = setOf("mint", "unit", "id", "memo", "from", "changeTo")
    val ONION_BOOLS = setOf("overpaid")

    /** The tags a P2PK lock carries (NUT-11), and nothing else. */
    val NUT11_TAGS = setOf("sigflag", "n_sigs", "pubkeys", "locktime", "refund", "n_sigs_refund")

    private val HEX64 = Regex("[0-9a-fA-F]{64}")
    private val HEX128 = Regex("[0-9a-fA-F]{128}")
    private val KEYSET_ID = Regex("00[0-9a-f]{14}|01[0-9a-f]{64}")
    private val ANY_KEYSET_ID = Regex("00[0-9a-fA-F]{14}|01[0-9a-fA-F]{64}|[A-Za-z0-9+/]{12}")
    private val POINT = Regex("0[23][0-9a-fA-F]{64}")
    private val PAYER_TAG = Regex("[0-9a-f]{16}")
    private val UNIT = Regex("[A-Za-z0-9_]{1,16}")
    private val REQUEST_ID = Regex("[\\x20-\\x7E]{1,256}")
    private val TAG_VALUE = Regex("[0-9A-Za-z_]{1,66}")
    private val DIGITS = Regex("[1-9][0-9]{0,15}")
    private val MINT = Regex(
        "[hH][tT][tT][pP][sS]?://[A-Za-z0-9\\-._~:!$&()*+,;=%\\[\\]]+(/[A-Za-z0-9\\-._~:/@!$&()*+,;=%\\[\\]]*)?",
    )

    private fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    /** Strict: a key named twice, at any depth (a body, a secret, a witness), is no message (RT-X1). */
    private fun parse(text: String): Any? = try {
        Json.parseStrict(text)
    } catch (_: Json.Malformed) {
        null
    } catch (_: RuntimeException) {
        null
    }

    // MARK: onionPost

    /**
     * Why a body is not one payment to another Foxy's onion, or null when it is one: at most [ONION_LARGEST] bytes, and
     * [onionPaymentBody] makes a payment of it.
     */
    fun onionPaymentProblem(body: ByteArray): String? {
        if (body.isEmpty() || body.size > ONION_LARGEST) return TOO_LARGE
        return if (onionPaymentBody(body) == null) NOT_A_PAYMENT else null
    }

    /**
     * The payment as it goes on the wire, made again from what a payment holds and nothing else, or null when the body is
     * not one (iOS F9): `proofs`, each with its keyset `id`, a whole positive `amount`, a `secret`, `C` and, where it has
     * them, its `witness` and `dleq`; and the keys of [ONION_STRINGS] and [ONION_BOOLS]. Anything else the page put in it,
     * of any size, is not sent. Keys are written sorted ([Json.write]).
     */
    fun onionPaymentBody(body: ByteArray): ByteArray? {
        if (body.isEmpty() || body.size > ONION_LARGEST) return null
        val obj = parse(String(body, Charsets.UTF_8)) as? Map<*, *> ?: return null
        @Suppress("UNCHECKED_CAST")
        val out = payment(obj as Map<String, Any?>, strict = false) ?: return null
        // written as the wire is ([Json.writeWire]), and held to the inbox's largest once written (RT-X1)
        val sent = Json.writeWire(out).toByteArray(Charsets.UTF_8)
        return if (sent.size > ONION_LARGEST) null else sent
    }

    /**
     * A payment's own fields, each held to its shape and size: `mint` an https address or an http one at an onion, `unit`
     * a short word, `id` a request's id, `from` a payer's tag, `memo` a short text, `changeTo` a point, `overpaid` a yes.
     * `strict` refuses a key that is none of a payment's (a Nostr body is sent as the page wrote it, so nothing can be left
     * out of it); otherwise such a key is left out of what is sent. `passedOn`: every piece held to the passed-on rules (a
     * till's pieces over Nostr); a piece with a witness is held to them anyway (handed on as it came, review round 2).
     */
    fun payment(
        obj: Map<String, Any?>,
        strict: Boolean,
        extra: Map<String, Field> = emptyMap(),
        digitAmounts: Boolean = false,
        passedOn: Boolean = false,
    ): Map<String, Any?>? {
        val proofs = obj["proofs"] as? List<*> ?: return null
        if (proofs.isEmpty() || proofs.size > ONION_MOST_PROOFS) return null
        val kept = ArrayList<Map<String, Any?>>()
        for (proof in proofs) {
            val p = proof as? Map<*, *> ?: return null
            val handedOn = passedOn || p.containsKey("witness")
            val id = p["id"] as? String ?: return null
            if (!(if (handedOn) ANY_KEYSET_ID else KEYSET_ID).matches(id)) return null
            if (!p.containsKey("amount") || !isAmount(p["amount"], digitAmounts)) return null
            val amount = p["amount"]
            val secret = p["secret"] as? String ?: return null
            if (!(if (handedOn) isPassedOnSecret(secret) else isSecret(secret))) return null
            val c = p["C"] as? String ?: return null
            if (!POINT.matches(c)) return null
            if (strict && !p.keys.all { it in setOf("id", "amount", "secret", "C", "witness", "dleq") }) return null
            val one = linkedMapOf<String, Any?>("id" to id, "amount" to amount, "secret" to secret, "C" to c)
            if (p.containsKey("witness")) {
                val witness = p["witness"]
                if (!(if (handedOn) isPassedOnWitness(witness) else isWitness(witness))) return null
                one["witness"] = witness
            }
            if (p.containsKey("dleq")) {
                val d = p["dleq"] as? Map<*, *> ?: return null
                if (!isDleq(d, exact = !handedOn)) return null
                one["dleq"] = d
            }
            kept.add(one)
        }
        val out = linkedMapOf<String, Any?>("proofs" to kept)
        for ((key, value) in obj) {
            if (key == "proofs") continue
            when {
                key in ONION_STRINGS -> {
                    val text = value as? String ?: return null
                    if (!paymentString(key, text)) return null
                    out[key] = text
                }
                key in ONION_BOOLS -> {
                    if (value !is Boolean) return null
                    out[key] = value
                }
                key in extra -> {
                    if (!extra.getValue(key).holds(value)) return null
                    out[key] = value
                }
                strict -> return null
            }
        }
        return out
    }

    /**
     * A proof's `amount`: a whole number, 1 or more, below 2^53, as a JSON number; and, with `digits`, as its digits in a
     * string, which is how a till's body over Nostr carries the amounts its pieces were kept with (08d-till.js `tillBodyOf`).
     */
    fun isAmount(amount: Any?, digits: Boolean): Boolean {
        if (amount is String) {
            if (!digits) return false
            return DIGITS.matches(amount) && amount.toDouble() < EXACT
        }
        val d = amount as? Double ?: return false
        return d >= 1 && d == Math.floor(d) && d < EXACT
    }

    /** One of a payment's strings, held to its shape: see [payment]. */
    fun paymentString(key: String, text: String): Boolean = when (key) {
        "mint" -> isMint(text)
        "unit" -> isUnit(text)
        "id" -> isRequestId(text)
        "from" -> PAYER_TAG.matches(text)
        "memo" -> bytes(text) <= ONION_LONGEST_MEMO
        "changeTo" -> POINT.matches(text)
        else -> false
    }

    /**
     * A mint's address as the wallet takes one (02-dleq-lock-holds-imports.js `mintUrlProblem`): https, or http at an onion;
     * only what an address is made of, with no sign-in, query or fragment (an `@` only in the path); a host, and a port of
     * figures where one is given; at most [LONGEST_MINT] bytes.
     */
    fun isMint(text: String): Boolean {
        if (bytes(text) > LONGEST_MINT || !MINT.matches(text)) return false
        // a percent that escapes nothing is no address (Foundation reads none as one)
        var i = text.indexOf('%')
        while (i >= 0) {
            if (i + 2 >= text.length || !isHex(text[i + 1]) || !isHex(text[i + 2])) return false
            i = text.indexOf('%', i + 1)
        }
        val scheme = text.substringBefore("://").lowercase(Locale.ROOT)
        val authority = text.substringAfter("://").substringBefore('/')
        val host: String
        val port: String
        if (authority.startsWith("[")) {
            if (!authority.contains(']')) return false
            host = authority.substring(1, authority.indexOf(']'))
            val after = authority.substring(authority.indexOf(']') + 1)
            if (after.isNotEmpty() && !after.startsWith(":")) return false
            port = after.removePrefix(":")
        } else {
            host = authority.substringBefore(':')
            port = authority.substringAfter(':', "")
        }
        if (host.isEmpty() || host.contains('[') || host.contains(']') || !port.all { it in '0'..'9' }) return false
        return when (scheme) {
            "https" -> true
            "http" -> host.lowercase(Locale.ROOT).trim('.').endsWith(".onion")
            else -> false
        }
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** A unit (sat, usd, msat...): a short word. */
    fun isUnit(text: String): Boolean = UNIT.matches(text)

    /** A payment request's id (NUT-18 `i`, a free string): printable ASCII, 1 to [LONGEST_REQUEST_ID] bytes (review F3). */
    fun isRequestId(text: String): Boolean = REQUEST_ID.matches(text)

    /**
     * A proof's `secret`: 64 hex, or NUT-10's shape as Foxy makes it, a P2PK lock: a JSON list of the kind and an object
     * whose `nonce` is 64 hex, whose `data` is a compressed key and whose `tags`, where there are any, are NUT-11's (each
     * named once, at most [MOST_TAGS], each with 1 to [MOST_TAG_VALUES] short values).
     */
    fun isSecret(secret: String): Boolean {
        if (HEX64.matches(secret)) return true
        if (bytes(secret) > LONGEST_SECRET) return false
        val list = parse(secret) as? List<*> ?: return false
        if (list.size != 2 || list[0] != "P2PK") return false
        val body = list[1] as? Map<*, *> ?: return false
        val nonce = body["nonce"] as? String ?: return false
        val data = body["data"] as? String ?: return false
        if (!HEX64.matches(nonce) || !POINT.matches(data)) return false
        if (!body.keys.all { it in setOf("nonce", "data", "tags") }) return false
        if (body.containsKey("tags")) {
            val rows = body["tags"] as? List<*> ?: return false
            if (rows.size > MOST_TAGS) return false
            val seen = HashSet<String>()
            for (row in rows) {
                val r = row as? List<*> ?: return false
                if (r.size < 2 || r.size > MOST_TAG_VALUES + 1) return false
                val name = r[0] as? String ?: return false
                if (name !in NUT11_TAGS || !seen.add(name)) return false
                if (!r.drop(1).all { v -> (v as? String)?.let { TAG_VALUE.matches(it) } == true }) return false
            }
        }
        return true
    }

    /** A witness as an object, or its JSON in a string (within [LONGEST_SECRET] bytes); null for anything else. */
    private fun witnessObject(witness: Any?): Map<*, *>? {
        if (witness is String) {
            if (bytes(witness) > LONGEST_SECRET) return null
            return parse(witness) as? Map<*, *>
        }
        return witness as? Map<*, *>
    }

    /** A proof's `witness`: `{"signatures": [128 hex, ...]}`, as an object or as its JSON in a string (NUT-11), and nothing else. */
    fun isWitness(witness: Any?): Boolean {
        val w = witnessObject(witness) ?: return false
        if (w.keys != setOf("signatures")) return false
        val sigs = w["signatures"] as? List<*> ?: return false
        if (sigs.size > ONION_MOST_SIGNATURES) return false
        return sigs.all { s -> (s as? String)?.let { HEX128.matches(it) } == true }
    }

    // MARK: pieces passed on as they came (iOS review of b40/delivery-rules F1)
    //
    // A till forwards its payer's own pieces to its keeper (08d-till.js `tillOutboxAdd(... ecash: true)`) as its `readPayment`
    // took them, from any wallet. Refusing one there strands money the cashier already said was taken, locked to the keeper.
    // So a Nostr payment's pieces are held to their sizes and to what NUT-00/02/10/11/12/14 allow, not to the shape Foxy makes.

    private val PRINTABLE_SECRET = Regex("[\\x21-\\x7E]{1,256}")
    private val PASSED_ON_NONCE = Regex("[\\x20-\\x7E]{1,128}")
    private val PASSED_ON_DATA = Regex("[0-9a-fA-F]{1,66}")
    private val PRINTABLE = Regex("[\\x20-\\x7E]*")
    private val SHORT_HEX_128 = Regex("[0-9a-fA-F]{1,128}")
    private val SHORT_HEX_64 = Regex("[0-9a-fA-F]{1,64}")

    /**
     * A passed-on piece's secret: printable ASCII of 1 to 256 (a plain secret, any wallet's), or NUT-10's shape: P2PK or
     * HTLC, a nonce of 1 to 128 printable ASCII, data of 1 to 66 hex, and tags null or up to [PASSED_ON_MOST_TAGS] lists of
     * strings of any name, each with up to [PASSED_ON_MOST_VALUES] printable values of at most [PASSED_ON_LONGEST_VALUE] bytes.
     */
    fun isPassedOnSecret(secret: String): Boolean {
        if (bytes(secret) > LONGEST_SECRET) return false
        if (!secret.startsWith("[")) return PRINTABLE_SECRET.matches(secret)
        val list = parse(secret) as? List<*> ?: return false
        if (list.size != 2 || (list[0] != "P2PK" && list[0] != "HTLC")) return false
        val body = list[1] as? Map<*, *> ?: return false
        val nonce = body["nonce"] as? String ?: return false
        val data = body["data"] as? String ?: return false
        if (!PASSED_ON_NONCE.matches(nonce) || !PASSED_ON_DATA.matches(data)) return false
        if (!body.keys.all { it in setOf("nonce", "data", "tags") }) return false
        if (!body.containsKey("tags") || body["tags"] == null) return true
        val rows = body["tags"] as? List<*> ?: return false
        if (rows.size > PASSED_ON_MOST_TAGS) return false
        return rows.all { row ->
            val r = row as? List<*> ?: return@all false
            if (r.isEmpty() || r.size > PASSED_ON_MOST_VALUES + 1) return@all false
            r.all { v ->
                val t = v as? String ?: return@all false
                bytes(t) <= PASSED_ON_LONGEST_VALUE && PRINTABLE.matches(t)
            }
        }
    }

    /**
     * A passed-on piece's witness (NUT-11, NUT-14): an object, or its JSON in a string, of `signatures` (up to
     * [ONION_MOST_SIGNATURES], each hex of 1 to 128) and, for an HTLC, `preimage` (hex of 1 to 64), and nothing else.
     */
    fun isPassedOnWitness(witness: Any?): Boolean {
        val w = witnessObject(witness) ?: return false
        if (w.isEmpty() || !w.keys.all { it == "signatures" || it == "preimage" }) return false
        // a witness is one signature or a preimage at least: `{"signatures":[]}` only switched a piece to these looser rules (RT-X1)
        if ((w["signatures"] as? List<*>).isNullOrEmpty() && !w.containsKey("preimage")) return false
        if (w.containsKey("signatures")) {
            val list = w["signatures"] as? List<*> ?: return false
            if (list.size > ONION_MOST_SIGNATURES) return false
            if (!list.all { s -> (s as? String)?.let { SHORT_HEX_128.matches(it) } == true }) return false
        }
        if (w.containsKey("preimage")) {
            val p = w["preimage"] as? String ?: return false
            if (!SHORT_HEX_64.matches(p)) return false
        }
        return true
    }

    /**
     * A proof's `dleq` (NUT-12): `e` and `s`, and `r` where it has one, each 64 hex, and nothing else. Not `exact`: each hex
     * of 1 to 64, a scalar some wallets write without its leading zeros (review F1).
     */
    fun isDleq(d: Map<*, *>, exact: Boolean = true): Boolean {
        if (!d.containsKey("e") || !d.containsKey("s") || !d.keys.all { it == "e" || it == "s" || it == "r" }) return false
        val shape = if (exact) HEX64 else SHORT_HEX_64
        return d.values.all { v -> (v as? String)?.let { shape.matches(it) } == true }
    }

    // MARK: nostrSend

    /**
     * Why a Nostr body is not sent, or null (outside audit 2026-11-23; it was its size alone): within [NOSTR_LARGEST] bytes,
     * and one of the messages the page sends, each key held to its shape: a payment (NUT-18's, or a till's to its keeper),
     * or one of the typed messages in [NOSTR_KINDS] (an Ecash ID payment and its copies, a card's mail and drop-offs).
     */
    fun nostrProblem(body: String): String? {
        if (body.isEmpty() || bytes(body) > NOSTR_LARGEST) return TOO_LARGE_FOR_NOSTR
        return if (nostrBody(body) == null) NOT_A_NOSTR_MESSAGE else null
    }

    fun nostrBodyShaped(body: String): Boolean = nostrBody(body) != null

    /** Whether `text` has a space, tab or line end outside its strings (a backslash escapes the next character in one). */
    private fun spacedOutsideStrings(text: String): Boolean {
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else if (c == '"') {
                inString = true
            } else if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                return true
            }
        }
        return false
    }

    /**
     * The Nostr body as it goes on the wire, or null when it is not one of the page's messages: the page's own text,
     * unchanged, once it has read with no key named twice at any depth ([parse], RT-X1) and held to its shape. Not written
     * again: a Drop Off ID batch is signed over JSON.stringify's key order (08k `doBatchDigest`), so a rewritten body broke
     * renewals and deletes (iOS review of rt2, REVIEW-rt2-ios-native). Whitespace outside a string is refused, as
     * JSON.stringify writes none, so spacing is no channel (note 3, REVIEW-rt2); spellings inside strings stay one within the size.
     */
    fun nostrBody(body: String): String? {
        if (spacedOutsideStrings(body)) return null
        @Suppress("UNCHECKED_CAST")
        val obj = parse(body) as? Map<String, Any?> ?: return null
        if (!obj.containsKey("type")) {
            if (payment(obj, strict = true, extra = TILL_FIELDS, digitAmounts = true, passedOn = true) == null) return null
        } else {
            val name = obj["type"] as? String ?: return null
            val kind = NOSTR_KINDS[name] ?: return null
            if (!kind.holds(obj)) return null
        }
        return body
    }

    /** A value in one of the page's typed Nostr messages, by its shape. Sizes are in UTF-8 bytes. */
    sealed class Field {
        abstract fun holds(value: Any?): Boolean

        /** A JSON number that is a whole number, 0 or more, below 2^53. */
        object Count : Field() {
            override fun holds(value: Any?): Boolean {
                val d = value as? Double ?: return false
                return d >= 0 && d == Math.floor(d) && d < EXACT
            }
        }

        /** Any finite JSON number. */
        object Num : Field() {
            override fun holds(value: Any?): Boolean {
                val d = value as? Double ?: return false
                return d.isFinite() && Math.abs(d) < EXACT
            }
        }

        object Bool : Field() {
            override fun holds(value: Any?): Boolean = value is Boolean
        }

        /** A count, or null. */
        object CountOrNull : Field() {
            override fun holds(value: Any?): Boolean = value == null || Count.holds(value)
        }

        /** At most this many hex characters (none allowed). */
        class Hex(private val most: Int) : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return bytes(s) <= most && ANY_HEX.matches(s)
            }
        }

        /** An id, a state, a bech32 key or ID: letters, digits and `_.:+/=-`, at most this many. */
        class Word(private val most: Int) : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return bytes(s) <= most && WORD.matches(s)
            }
        }

        /** Any text, at most this many bytes (a name, a note). */
        class Text(private val most: Int) : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return bytes(s) <= most
            }
        }

        /** An encoded token (cashuA/cashuB) or a card's hex, within [NOSTR_LARGEST]. */
        object Token : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return bytes(s) <= NOSTR_LARGEST && TOKEN.matches(s)
            }
        }

        /** Filler: zeros. */
        object Pad : Field() {
            override fun holds(value: Any?): Boolean = (value as? String)?.all { it == '0' } == true
        }

        object Mint : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return s.isEmpty() || isMint(s)
            }
        }

        object CurrencyUnit : Field() {
            override fun holds(value: Any?): Boolean {
                val s = value as? String ?: return false
                return s.isEmpty() || isUnit(s)
            }
        }

        /** A list of at most this many lists, each of exactly these. */
        class Rows(private val most: Int, private val shape: List<Field>) : Field() {
            override fun holds(value: Any?): Boolean {
                val rows = value as? List<*> ?: return false
                if (rows.size > most) return false
                return rows.all { row ->
                    val r = row as? List<*> ?: return@all false
                    r.size == shape.size && r.indices.all { shape[it].holds(r[it]) }
                }
            }
        }

        /** A list of at most this many of one. */
        class Many(private val most: Int, private val shape: Field) : Field() {
            override fun holds(value: Any?): Boolean {
                val items = value as? List<*> ?: return false
                return items.size <= most && items.all { shape.holds(it) }
            }
        }

        /** An object of these keys only, each the shape named; `required` must be there. */
        class Obj(private val keys: Map<String, Field>, private val required: Set<String>) : Field() {
            override fun holds(value: Any?): Boolean {
                val o = value as? Map<*, *> ?: return false
                if (!o.keys.containsAll(required)) return false
                return o.entries.all { (k, v) -> keys[k]?.holds(v) ?: false }
            }
        }

        /** Exactly this string or number. */
        class Exactly(private val allowed: Set<String>) : Field() {
            override fun holds(value: Any?): Boolean = when (value) {
                is String -> value in allowed
                // as NSNumber's stringValue writes it: 2.0 is "2"
                is Double -> (if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()) in allowed
                else -> false
            }
        }

        private companion object {
            val ANY_HEX = Regex("[0-9a-fA-F]*")
            val WORD = Regex("[A-Za-z0-9_.:+/=-]*")
            val TOKEN = Regex("cashu[AB][A-Za-z0-9_=+/-]+|[0-9a-fA-F]+")
        }
    }

    /** What a till adds to a payment for its keeper (08d-till.js `tillBodyOf`). */
    val TILL_FIELDS: Map<String, Field> = mapOf(
        "tip" to Field.Count, "base" to Field.Count, "at" to Field.Count, "value" to Field.Count, "rate" to Field.Num,
        "n" to Field.Hex(32), "notSale" to Field.Bool, "payHash" to Field.Hex(64), "codeOf" to Field.Word(16), "forUnit" to Field.Word(8),
    )

    /**
     * The typed messages the page sends over Nostr, by `type`, each key with its shape (08e-cashu-id.js, 08j-card-delivery.js,
     * 08k-card-dropoff.js). A key not listed, or one of the wrong shape, and the message is not sent.
     */
    val NOSTR_KINDS: Map<String, Field> = run {
        // a person's name for an ID or a drop-off, up to 40 characters, as the page cuts them
        val name = Field.Text(256)
        val key = Field.Hex(66)
        val sig = Field.Hex(128)
        val id = Field.Word(128)
        fun kind(type: String, versions: Set<String>, keys: Map<String, Field>, required: Set<String> = emptySet()): Field {
            val all = keys.toMutableMap()
            all["v"] = Field.Exactly(versions)
            all["type"] = Field.Exactly(setOf(type))
            return Field.Obj(all, required + setOf("v", "type"))
        }
        // 08j-card-delivery.js `cdBody` and 08k-card-dropoff.js: money for a card's box
        val cardDrop = kind("foxy-card-drop", setOf("1"), mapOf("W" to Field.Count, "j" to Field.Count, "id" to id, "D" to Field.Count,
            "token" to Field.Token, "tag" to id, "sig" to sig, "own" to sig, "mark" to sig, "pad" to Field.Pad), required = setOf("token"))
        mapOf(
            // 08e-cashu-id.js `cidBody`, `cidCopyBody`, `cidListBody`
            "foxy-cashu-id" to kind("foxy-cashu-id", setOf("2"), mapOf("token" to Field.Token, "E" to key, "from" to Field.Word(512),
                "tag" to key, "note" to Field.Text(560), "pad" to Field.Pad), required = setOf("token")),
            "foxy-cashu-id-copy" to kind("foxy-cashu-id-copy", setOf("1"), mapOf(
                "token" to Field.Token, "E" to key, "contact" to Field.Word(512), "to" to Field.Word(512), "locktime" to Field.Count,
                "index" to Field.Count, "refund" to key, "name" to name, "mint" to Field.Mint, "unit" to Field.CurrencyUnit, "amount" to Field.Count,
                "at" to Field.Count, "sentAt" to Field.CountOrNull, "pad" to Field.Pad), required = setOf("token")),
            "foxy-cashu-ids" to kind("foxy-cashu-ids", setOf("1"), mapOf("next" to Field.Count, "ids" to Field.Rows(200, listOf(Field.Count, name)),
                "at" to Field.Count, "tag" to key, "pad" to Field.Pad)),
            // 08j-card-delivery.js
            "foxy-card-drop" to cardDrop,
            "foxy-card-pickup" to kind("foxy-card-pickup", setOf("1"), mapOf("W" to Field.Count, "j" to Field.Count, "id" to id,
                "D" to Field.Count, "token" to Field.Token, "sig" to sig), required = setOf("token")),
            "foxy-card-handoff" to kind("foxy-card-handoff", setOf("1"), mapOf("W" to Field.Count, "j" to Field.Count, "id" to id,
                "D" to Field.Count, "token" to Field.Token, "sig" to sig, "pad" to Field.Pad), required = setOf("token")),
            "foxy-card-drop-copy" to kind("foxy-card-drop-copy", setOf("1"), mapOf(
                "id" to id, "card" to key, "refundKey" to key, "index" to Field.Count, "ownerC" to Field.Count, "mint" to Field.Mint,
                "unit" to Field.CurrencyUnit, "amount" to Field.Count, "D" to Field.Count, "at" to Field.Count, "token" to Field.Token, "from" to id,
                "incoming" to Field.Bool, "kept" to Field.Bool, "checked" to Field.Bool, "sid" to id, "stag" to id), required = setOf("token")),
            // 08k-card-dropoff.js
            "foxy-dropoff-grants" to kind("foxy-dropoff-grants", setOf("1"), mapOf(
                "card" to key, "refundKey" to key, "index" to Field.Count, "ownerC" to Field.Count, "at" to Field.Count,
                "grants" to Field.Many(256, Field.Obj(mapOf("id" to id, "j" to Field.Count, "gen" to Field.Count, "name" to name,
                    "state" to Field.Word(16), "seq" to Field.Count, "lastWeek" to Field.Count, "deletedAt" to Field.Count,
                    "at" to Field.Count), emptySet())))),
            "foxy-dropoff-batch" to kind("foxy-dropoff-batch", setOf("1"), mapOf(
                "tag" to id, "seq" to Field.Count, "issued" to Field.Count, "state" to Field.Word(16), "j" to Field.Count,
                "mint" to Field.Mint, "unit" to Field.CurrencyUnit, "maxPiece" to Field.Count,
                "dates" to Field.Rows(64, listOf(Field.Count, key, key)), "weeks" to Field.Rows(16, listOf(Field.Count, key, Field.Hex(64))),
                "sig" to sig)),
            "foxy-dropoff-got" to kind("foxy-dropoff-got", setOf("1"), mapOf("C" to Field.Count, "tag" to id,
                "ids" to Field.Many(128, id), "hs" to Field.Many(128, id), "sig" to sig)),
            "foxy-dropoff-again" to kind("foxy-dropoff-again", setOf("1"), mapOf("C" to Field.Count, "id" to id, "tag" to id,
                "drop" to cardDrop, "sig" to sig, "pad" to Field.Pad), required = setOf("drop")),
        )
    }

    // MARK: relays

    /**
     * Whether a Nostr send is held to the relays Foxy ships or the person allowed ([relaysAllowed]). Off for build 3, the
     * keeper's safe default (iOS review of b40/delivery-rules F4): every relay a request names is tried and nothing is asked,
     * as in 2.1. The rule and its tests stay, to be switched on once the keeper decides.
     */
    const val GATE_RELAYS = false

    /** Which relays a Nostr send goes to, and the relay to ask about first where none may be sent to yet. */
    data class Relays(val send: List<String>, val ask: String?)

    /** The relays a Nostr send goes to: every one the request names while [GATE_RELAYS] is off (none named: NostrDelivery's own), else [relaysAllowed]'s. */
    fun relaysToTry(listed: List<String>, shipped: List<String>, isApproved: (String) -> Boolean): Relays =
        if (GATE_RELAYS) relaysAllowed(listed, shipped, isApproved) else Relays(listed, null)

    /**
     * The request's relays that Foxy ships (`shipped`) or the person allowed (HostApprovals), with the others left out; when
     * the request names none of those, `ask` is the first relay it names, to be asked about as a website is. A request that
     * names no relay goes to Foxy's own (`shipped`, nothing asked); one that names only addresses that are not wss relays goes
     * nowhere (both empty).
     */
    fun relaysAllowed(listed: List<String>, shipped: List<String>, isApproved: (String) -> Boolean): Relays {
        if (listed.isEmpty()) return Relays(shipped, null)
        val shippedHosts = shipped.mapNotNull { relayHost(it) }.toSet()
        val known = listed.filter { relay ->
            val host = relayHost(relay) ?: return@filter false
            host in shippedHosts || isApproved(host)
        }
        if (known.isNotEmpty()) return Relays(known, null)
        return Relays(emptyList(), listed.firstNotNullOfOrNull { relayHost(it) })
    }

    /** A relay's host, lower case, for a wss address, else null. */
    fun relayHost(relay: String): String? {
        val url = relay.trim(' ', '\t', '\n', '\r')
        if (!url.lowercase(Locale.ROOT).startsWith("wss://")) return null
        /* The host is the one the connection goes to: OkHttp's own reading (RouteSocket hands it the address as https), not a
         * split of the text. `wss://evil.com\@relay.damus.io/` split at the last `@` read relay.damus.io, and OkHttp, as a
         * browser, ends the host at the `\` and connects to evil.com (RT-X1). A `\` is no relay address at all. */
        if (url.contains('\\')) return null
        val authority = url.substring("wss://".length).substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.any { it.code <= 0x20 || it.code >= 0x7f }) return null
        val host = ("https://" + url.substring("wss://".length)).toHttpUrlOrNull()?.host ?: return null
        return host.lowercase(Locale.ROOT).trim('.', ' ').ifEmpty { null }
    }

    // MARK: httpsPost

    /** The words when the person did not allow the website, as `mintRequest` says them. */
    fun notAllowed(host: String): String = "You did not allow Foxy to contact $host."

    /**
     * A payment to a website, asked about first where Foxy has not contacted it, exactly as `mintRequest`: [send] runs at
     * once for a host already approved, after an Allow for a new one, and never after a Don't Allow, which is [refuse] with
     * [notAllowed]. [shown] is the host as the dialog names it (HostApprovals.normal).
     */
    fun askBeforePosting(
        host: String,
        shown: String,
        isApproved: (String) -> Boolean,
        ask: (String, (Boolean) -> Unit) -> Unit,
        send: () -> Unit,
        refuse: (String) -> Unit,
    ) {
        if (isApproved(host)) return send()
        ask(host) { allowed -> if (allowed) send() else refuse(notAllowed(shown)) }
    }
}
