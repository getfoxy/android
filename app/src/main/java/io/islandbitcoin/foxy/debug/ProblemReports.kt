package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.BuildConfig
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.regex.Pattern

/**
 * REPORT A PROBLEM (iOS Builds 33 and 34, docs/PROBLEM-REPORTS.md): the phone's own check of a report the page built and
 * the person saw on WHAT'S SENT, before it goes to the beta collector's onion (path /p, beside beta reports' /r). The port
 * of iOS Foxy/Debug/ProblemReports.swift at fe25a351.
 *
 * The page makes the report from allowlists (08q-problem.js) and sends the exact text it showed. This holds it again, so a
 * page that went wrong cannot send more: one JSON object, at most [LARGEST] bytes, only the listed fields at the top,
 * version 1, a case code of its one shape with a proof of work that holds over it, and none of the shapes of a token, a
 * key, an invoice or a request anywhere in it ([NEVER]), in the text as written and in every key and string as it reads
 * once decoded (audit M1). The collector holds every field again.
 *
 * Sent only when the person presses SEND ([maySend]: every build, as iOS's `allowOnAppStore` is true), only to an onion
 * address and only through Tor (OnionPost). The address is the beta collector's own ([BETA_DESTINATION], iOS
 * BetaReports.destination), with its path made /p; a Debug build may be pointed at a test collector instead
 * (BuildConfig.PROBLEM_TEST_DESTINATION, keeper's D9), a release build never.
 *
 * Replies: the report carries `rk`, the hash of a secret the page made and keeps with the case code. The page asks for a
 * reply with that secret (op `reply`): it goes only to the same onion, path /q, alone in a body of fixed size
 * ([replyLookup]), on a circuit of its own, and is never logged.
 */
object ProblemReports {
    /** The largest report, in bytes (the collector refuses more). */
    const val LARGEST = 65_536

    /** The proof of work's leading zero bits over "foxy-problem-1:<case>:<pow>" (the page's `PROBLEM_POW_BITS`). */
    const val POW_BITS = 20

    /**
     * Whether an App Store (here: a release, not a beta) install may send a report when the person presses SEND: iOS's
     * one line, true (the keeper's choice). [maySend] is asked before anything goes.
     */
    const val ALLOW_ON_APP_STORE = true

    /** The beta collector's address, as iOS has it (BetaReports.destination); its path is made /p, /q and /a here. */
    const val BETA_DESTINATION = "http://x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion/r"

    /**
     * Where reports go on this build: [BETA_DESTINATION], or on a Debug build only, a test collector's onion given at build
     * time (`-Pfoxy.problemTestOnion=<56>.onion`, BuildConfig.PROBLEM_TEST_DESTINATION, keeper's D9). A release build's
     * field is always empty.
     */
    val destination: String
        get() = if (BuildConfig.DEBUG && BuildConfig.PROBLEM_TEST_DESTINATION.isNotEmpty()) BuildConfig.PROBLEM_TEST_DESTINATION else BETA_DESTINATION

    /** Whether this build may send a report: a beta build always, any other only while [ALLOW_ON_APP_STORE]. */
    fun maySend(isBeta: Boolean, allowOnAppStore: Boolean = ALLOW_ON_APP_STORE): Boolean = isBeta || allowOnAppStore

    /** The only fields a report has, at its top. */
    val TOP_FIELDS = setOf("answers", "app", "case", "from", "journal", "notes", "pasted", "path", "payment", "pow", "rk", "text", "v")

    /** Where it may come from. */
    val FROMS = setOf("menu", "payment", "findlost", "chat")

    /**
     * What never leaves, anywhere in a report: a token, a payment request, a Nostr secret, an extended private key, an
     * invoice, an LNURL, an offer (the page's `PROBLEM_NEVER`), as iOS writes them.
     */
    val NEVER = listOf(
        "cashu[AB][A-Za-z0-9_\\-+/=]{20,}", "(?i)creq[AB][A-Za-z0-9_\\-+/=]{20,}", "(?i)nsec1[02-9ac-hj-np-z]{20,}",
        "(?i)ncryptsec1[02-9ac-hj-np-z]{20,}", "(?i)[xyztuv]prv[1-9A-HJ-NP-Za-km-z]{50,}", "(?i)ln(bc|tb|bcrt)[0-9a-z]{30,}",
        "(?i)lnurl1[02-9ac-hj-np-z]{20,}", "(?i)lno1[02-9ac-hj-np-z]{20,}",
    )

    /**
     * [NEVER], compiled once (iOS review R5). UNICODE_CASE: ICU's `(?i)`, which iOS's NSRegularExpression is, folds case
     * beyond ASCII; Java's folds ASCII alone unless asked.
     */
    private val neverCompiled: List<Pattern> = NEVER.map { Pattern.compile(it, Pattern.UNICODE_CASE) }

    /** An address of the beta collector's one shape: http, an onion of 56, port 80, path /r, nothing else (BetaReports.destinationURL). */
    fun destinationHost(text: String): String? {
        if (!text.startsWith("http://")) return null
        val rest = text.substring("http://".length)
        val slash = rest.indexOf('/')
        if (slash < 0) return null
        var authority = rest.substring(0, slash)
        if (rest.substring(slash) != "/r") return null
        if ('@' in authority) return null
        if (authority.endsWith(":80")) authority = authority.dropLast(3)
        val name = authority.lowercase(java.util.Locale.ROOT)
        if (!name.endsWith(".onion")) return null
        val label = name.dropLast(".onion".length)
        if (label.length != 56 || !label.all { it in 'a'..'z' || it in '2'..'7' }) return null
        return name
    }

    /** The collector's address for reports: the beta collector's onion, path /p. Null where it has none. */
    fun destinationURL(beta: String = destination): String? = destinationHost(beta)?.let { "http://$it/p" }

    /** The collector's address for replies: the same onion, path /q. */
    fun replyURL(beta: String = destination): String? = destinationHost(beta)?.let { "http://$it/q" }

    /** Null where the report may go; else why not, in a word (iOS `check`). Off the main thread: tens of ms on a large one. */
    fun check(body: ByteArray): String? {
        if (body.isEmpty()) return "empty"
        if (body.size > LARGEST) return "too large"
        val text = utf8(body) ?: return "not text"
        val o = ReportJson.parseObject(text) ?: return "not an object"
        o.keys.firstOrNull { it !in TOP_FIELDS }?.let { return "field $it" }
        if (!ReportJson.isOne(o["v"])) return "version"
        val code = o["case"] as? String
        if (code == null || !isCaseCode(code)) return "case"
        val pow = o["pow"] as? String
        if (pow == null || !powHolds(code, pow)) return "pow"
        val from = o["from"] as? String
        if (from == null || from !in FROMS) return "from"
        val words = o["text"] as? String
        if (words == null || characters(words) > 600) return "text"
        val rk = o["rk"] as? String
        if (rk == null || !isKey(rk)) return "rk"
        if (holdsNever(text)) return "secret"
        // (iOS audit M1) and every key and string as it reads once decoded: a \u escape hides nothing
        if (neverIn(o)) return "secret"
        return null
    }

    /** Bytes as UTF-8 text, or null where they are not (Swift's String(data:encoding:.utf8)). */
    internal fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        null
    }

    /** What Swift's `String.count` says: the characters a person sees (grapheme clusters). */
    internal fun characters(s: String): Int {
        val it = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        it.setText(s)
        var n = 0
        while (it.next() != java.text.BreakIterator.DONE) n++
        return n
    }

    /**
     * (iOS ad68611d, outside audit #2 M1-M3) The characters a person does not see, taken out before [NEVER] is read: the
     * page's own list (26x-help-chat.js `hcRefuse`), as iOS has it.
     */
    private val invisible = Regex(
        // (review of r3-problem, L-2) and every format character (\p{Cf}: tag characters, U+FFF9-FFFB, U+1BCA0-3, ...)
        "[\\p{Cf}\\u00ad\\u034f\\u061c\\u115f\\u1160\\u17b4\\u17b5\\u180b-\\u180f\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u206f\\u3164\\ufe00-\\ufe0f\\ufeff\\uffa0]",
    )

    /*
     * (Outside audit #3, M11; review of r3-problem, M-1) and a WIF private key (beyond iOS), only a real one (its checksum,
     * version and length: FieldLog.isWif), so a payment's hash of that shape still goes. 64 hex is not refused: a report's
     * own `rk` is 64 hex.
     */
    private fun holdsAsWritten(s: String): Boolean = neverCompiled.any { it.matcher(s).find() } || FieldLog.holdsWif(s)

    /**
     * Whether a text holds one of [NEVER]'s shapes: as it is, and (iOS ad68611d) as a person reads it, NFKC (fullwidth
     * letters are letters) with invisible characters taken out, as the page's `hcRefuse` reads it.
     */
    fun holdsNever(s: String): Boolean {
        if (holdsAsWritten(s)) return true
        val seen = invisible.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC), "")
        return seen != s && holdsAsWritten(seen)
    }

    /**
     * (iOS audit M1) Whether any key or string anywhere in a decoded JSON value holds one of [NEVER]'s shapes. Deeper than
     * 32 is taken as holding one: nothing the page makes nests so far. Every key and string is gathered first, one to a
     * line, and the list read once: no pattern of [NEVER] takes a line break, so none runs across two of them (review R5).
     */
    fun neverIn(v: Any?): Boolean {
        val parts = ArrayList<String>()
        var tooDeep = false
        fun gather(x: Any?, depth: Int) {
            if (tooDeep) return
            if (depth > 32) {
                tooDeep = true
                return
            }
            when (x) {
                is String -> parts.add(x)
                is List<*> -> for (y in x) gather(y, depth + 1)
                is Map<*, *> -> for ((k, y) in x) {
                    parts.add(k as String)
                    gather(y, depth + 1)
                }
            }
        }
        gather(v, 0)
        return tooDeep || holdsNever(parts.joinToString("\n"))
    }

    // replies (the page's 08r-problem-reply.js)

    /** The answer to a reply's lookup is always exactly this many bytes (the collector's `ANSWER_BYTES`), a reply or none. */
    const val REPLY_ANSWER_BYTES = 4096

    /**
     * A collector that carries the team's signed messages answers every lookup with exactly this many bytes
     * (docs/HELP-CHAT.md); one that does not yet, with [REPLY_ANSWER_BYTES]. Either is taken, nothing else.
     */
    const val REPLY_ANSWER_BYTES_SIGNED = 8192

    /** A report's reply secret, or the hash of one: 64 lowercase hex. */
    fun isKey(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * The proof of work on a reply's lookup (review M2): SHA-256 of "foxy-q-1:<secret>:<hour>:<w>" starts with this many
     * zero bits (the collector's `LOOKUP_POW_BITS`). `hour` is the Unix hour; `w` is 16 hex.
     */
    const val LOOKUP_POW_BITS = 18

    /** The Unix hour a lookup's work is made over. */
    fun lookupHour(nowMs: Long = System.currentTimeMillis()): Long = Math.floorDiv(nowMs, 3_600_000L)

    private val random = SecureRandom()

    /** A random place to start a work's search (iOS `UInt64.random`). */
    fun randomStart(): Long = random.nextLong()

    /** The leading zero bits of a digest (BetaReports.leadingZeroBits). */
    fun leadingZeroBits(digest: ByteArray): Int {
        var bits = 0
        for (b in digest) {
            val v = b.toInt() and 0xff
            if (v == 0) {
                bits += 8
                continue
            }
            bits += Integer.numberOfLeadingZeros(v) - 24
            break
        }
        return bits
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /**
     * The work for one lookup: the first `w` (16 hex, counted up from `start`, wrapping past the top) whose hash holds. One
     * buffer, rewritten in place. `start`: 0 in the vectors; a random one in use, so two lookups in one hour never carry the
     * same work (the collector refuses work it has seen).
     */
    fun lookupWork(key: String, hour: Long, bits: Int = LOOKUP_POW_BITS, label: String = "foxy-q-1", start: Long = 0): String {
        val head = "$label:$key:$hour:".toByteArray(Charsets.UTF_8)
        val buf = head.copyOf(head.size + 16)
        val at = head.size
        val digits = "0123456789abcdef".toByteArray(Charsets.US_ASCII)
        val md = MessageDigest.getInstance("SHA-256")
        var n = start
        while (true) {
            var v = n
            for (i in 15 downTo 0) {
                buf[at + i] = digits[(v and 15).toInt()]
                v = v ushr 4
            }
            if (leadingZeroBits(md.digest(buf)) >= bits) return String(buf, at, 16, Charsets.US_ASCII)
            n += 1
        }
    }

    fun lookupWorkHolds(key: String, hour: Long, work: String, bits: Int = LOOKUP_POW_BITS, label: String = "foxy-q-1"): Boolean {
        if (work.length != 16 || !work.all { it in '0'..'9' || it in 'a'..'f' }) return false
        return leadingZeroBits(sha256("$label:$key:$hour:$work".toByteArray(Charsets.UTF_8))) >= bits
    }

    /**
     * The lookup's body, the secret and its work and nothing else: {"k":"<64 hex>","w":"<16 hex>"} (95 bytes). Null for
     * anything not a secret's shape, and on a build that may not send a report (review L3). The work's search starts at a
     * random number (Build 34): a screen that asks about one case every few seconds never sends the same work twice.
     */
    fun replyLookup(
        key: String,
        hour: Long = lookupHour(),
        isBeta: Boolean,
        allowOnAppStore: Boolean = ALLOW_ON_APP_STORE,
        start: Long = randomStart(),
    ): ByteArray? {
        if (!maySend(isBeta, allowOnAppStore) || !isKey(key)) return null
        return "{\"k\":\"$key\",\"w\":\"${lookupWork(key, hour, start = start)}\"}".toByteArray(Charsets.UTF_8)
    }

    /** The bridge's answer when a lookup would come within [OnionSpacing.GAP_MS] of a beta batch (PROBLEM_REPLY_SPACING). */
    const val REPLY_NOT_NOW = "Not now: asked again later."

    /**
     * (Build 34) The bridge's answer to a watch's lookup not sent: its screen went, money started moving or a card sheet
     * came up before it went, or its name was not one the watch may use ([ReplyWatches]). The page's
     * PROBLEM_REPLY_WATCH_ENDED: nothing went, the hour given back.
     */
    const val REPLY_WATCH_ENDED = "Not sent: the screen's watch stopped."

    /**
     * (iOS audit review R1) The bridge's answer to a report while a beta batch left under [OnionSpacing.GAP_MS] ago:
     * "Not yet: <seconds> s", read by the page (PROBLEM_NOT_YET), which waits that long, says so, and sends again.
     */
    fun reportNotYet(waitS: Double): String = "Not yet: ${maxOf(1, Math.ceil(waitS).toInt())} s"

    /** (iOS audit review R1) The bridge's answer to a report while Foxy is not in front: nothing went. */
    const val REPORT_AWAY = "Foxy was put away before the report went. Nothing was sent."

    /** The collector's answer, as the page reads it, where it is one: 200 and exactly 4,096 or 8,192 bytes. */
    fun replyAnswer(status: Int, body: String): String? {
        val n = body.toByteArray(Charsets.UTF_8).size
        return if (status == 200 && (n == REPLY_ANSWER_BYTES || n == REPLY_ANSWER_BYTES_SIGNED)) body else null
    }

    private val CASE_CODE = Regex("^FX-[0-9A-HJKMNP-TV-Z]{6}$")

    /** "FX-" and six of Crockford's base32 (no I, L, O or U). */
    fun isCaseCode(s: String): Boolean = CASE_CODE.matches(s)

    fun powHolds(code: String, pow: String): Boolean {
        if (pow.length !in 1..10 || !pow.all { it in '0'..'9' }) return false
        return leadingZeroBits(sha256("foxy-problem-1:$code:$pow".toByteArray(Charsets.UTF_8))) >= POW_BITS
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** A circuit's name: `prefix` and 16 random hex (iOS's `"problem-" + hex(8 random bytes)`). */
    fun circuitName(prefix: String): String = prefix + hex(ByteArray(8).also { random.nextBytes(it) })
}

/**
 * The JSON a report, an answer and a team message are read with: iOS's JSONSerialization as these checks use it. Unlike
 * the bridge's [io.islandbitcoin.foxy.bridge.Json], a number keeps how it was written ([Num]), so "1" is told from 1.0, 1e0
 * and true (iOS audit M1, `isOne`); a key named twice, at any depth, is refused whole (review M1 of p3: Apple's
 * JSONSerialization keeps the first copy, so keeping either would let a second copy hide from a check); and nesting is
 * allowed to 512, past which the text is not read at all ([neverIn][ProblemReports.neverIn] refuses past 32 on its own).
 */
internal object ReportJson {
    class Num(val literal: String)

    private const val MOST_DEPTH = 512

    /** One JSON object, or null for anything else (or nothing). */
    fun parseObject(text: String): Map<String, Any?>? = try {
        val p = Parser(text)
        p.space()
        val v = p.value(0)
        p.space()
        if (p.i != text.length) null else v as? Map<String, Any?>
    } catch (e: IllegalArgumentException) {
        null
    }

    /** (iOS audit M1) The number 1 as JSON writes it: not true, not 1.9, not 1.0, not "1". */
    fun isOne(v: Any?): Boolean = v is Num && v.literal == "1"

    /** (iOS audit M1) true or false as JSON writes them: not 0 or 1. */
    fun isBool(v: Any?): Boolean = v is Boolean

    private class Parser(val s: String) {
        var i = 0

        fun fail(why: String): Nothing = throw IllegalArgumentException(why)

        fun space() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > MOST_DEPTH) fail("too deep")
            if (i >= s.length) fail("end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected")
            }
        }

        fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("literal")
            i += w.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            space()
            if (i < s.length && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                space()
                if (i >= s.length || s[i] != '"') fail("key")
                val k = str()
                space()
                if (i >= s.length || s[i] != ':') fail("colon")
                i++
                space()
                // a key named twice: no copy is taken, the text is not read
                if (out.containsKey(k)) fail("a key named twice")
                out[k] = value(depth + 1)
                space()
                if (i >= s.length) fail("end")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return out
                    }
                    else -> fail("object")
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            space()
            if (i < s.length && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                space()
                out.add(value(depth + 1))
                space()
                if (i >= s.length) fail("end")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return out
                    }
                    else -> fail("array")
                }
            }
        }

        fun str(): String {
            i++
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) fail("end")
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("end")
                        when (s[i++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("escape")
                                val hex = s.substring(i, i + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("escape")
                                out.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("escape")
                        }
                    }
                    c.code < 0x20 -> fail("control")
                    else -> out.append(c)
                }
            }
        }

        fun num(): Num {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) fail("number")
            if (s[i] == '0') {
                i++
            } else if (s[i] in '1'..'9') {
                while (i < s.length && s[i] in '0'..'9') i++
            } else {
                fail("number")
            }
            if (i < s.length && s[i] == '.') {
                i++
                val d = i
                while (i < s.length && s[i] in '0'..'9') i++
                if (i == d) fail("number")
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                val d = i
                while (i < s.length && s[i] in '0'..'9') i++
                if (i == d) fail("number")
            }
            return Num(s.substring(start, i))
        }
    }
}

/**
 * iOS review M1: a reply's lookup and a beta batch never reach the onion within [GAP_MS] of each other, either side, so a
 * collector that logs arrival times cannot pair a case with the beta weekly tag. The bridge claims a lookup
 * ([replyClaim]) and a report ([reportClaim]); a batch would ask [betaWait] and say when it goes ([betaTried]) and when the
 * next is planned ([betaPlanned]). Beta reports are not built on Android (keeper's D5), so no batch is ever noted and every
 * claim goes; the rules are kept whole for when they are. In memory only. Times in ms, any clock the caller keeps.
 */
class OnionSpacing {
    companion object {
        val shared = OnionSpacing()
        const val GAP_MS = 120_000L
    }

    private val lock = Any()
    private var betaAt: Long? = null
    private var betaNext: Long? = null
    private var replyAt: Long? = null

    fun betaPlanned(at: Long?) = synchronized(lock) { betaNext = at }

    fun betaTried(at: Long = System.currentTimeMillis()) = synchronized(lock) {
        betaAt = at
        betaNext = null
    }

    /** Seconds a beta batch must still wait for the last lookup (or report) to be [GAP_MS] behind it; 0 when it may go. */
    fun betaWait(now: Long = System.currentTimeMillis()): Double = synchronized(lock) {
        val r = replyAt ?: return 0.0
        val since = now - r
        if (since < 0) return (minOf(-since, 2 * GAP_MS) + GAP_MS) / 1000.0
        if (since < GAP_MS) (GAP_MS - since) / 1000.0 else 0.0
    }

    /**
     * (iOS audit H7, review R1) A report (/p) the person sent. 0, and the report noted as going now, where no batch left
     * within [GAP_MS] before now; else the seconds until it is, and nothing noted (the page waits and sends again).
     */
    fun reportClaim(now: Long = System.currentTimeMillis()): Double = synchronized(lock) {
        betaAt?.let { b ->
            val since = now - b
            // (outside audit #3, M11) the clock gone back past the batch: it waits, as betaWait does, never goes at once
            if (since < 0) return (minOf(-since, 2 * GAP_MS) + GAP_MS) / 1000.0
            if (since < GAP_MS) return (GAP_MS - since) / 1000.0
        }
        replyAt = now
        0.0
    }

    /**
     * (Outside audit #3, M11) A claim about to be made at `at`, with what it notes over: given to [giveBack] when the post
     * never went (Tor did not take it), so the claim holds no beta batch back. The bridge claims on the main thread alone.
     */
    class Mark internal constructor(val at: Long, internal val before: Long?)

    fun claimMark(at: Long): Mark = synchronized(lock) { Mark(at, replyAt) }

    /** The claim of `mark` taken back, where nothing was noted after it. */
    fun giveBack(mark: Mark) = synchronized(lock) { if (replyAt == mark.at) replyAt = mark.before }

    /** True, and the lookup noted, when no batch went within [GAP_MS] before now and none is planned within it after. */
    fun replyClaim(now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        betaAt?.let { b -> if (Math.abs(now - b) < GAP_MS) return false }
        betaNext?.let { n -> if (n - now > -GAP_MS && n - now < GAP_MS) return false }
        replyAt = now
        true
    }
}

/**
 * (iOS Build 34 review of reply-fast, M1 and M2) A screen's watch of one case (26x-report-replies.js `rpWatch`): the page
 * names the visit (16 hex, made per visit), and every lookup of that visit goes on one circuit, "reply-w-<name>". The name
 * is bound to the first case asked on it and never carries another. When the screen goes the page ends it ([end]):
 * nothing more is posted on it, and the bridge stops the lookup in flight and asks Tor to close its circuits. Nothing is
 * posted on it while money moves or a card sheet is up ([mayPost]). In memory only, at most [MOST] names.
 */
class ReplyWatches {
    companion object {
        const val MOST = 256

        /** 16 lowercase hex: the page's name for one visit. */
        fun isLabel(s: String): Boolean = s.length == 16 && s.all { it in '0'..'9' || it in 'a'..'f' }

        fun circuitName(label: String): String = "reply-w-$label"
    }

    private val lock = Any()
    private val bound = HashMap<String, String>()
    private val order = ArrayList<String>()
    private val ended = LinkedHashSet<String>()

    val count: Int get() = synchronized(lock) { bound.size + ended.size }

    /**
     * The visit's circuit for this case, or null: a name of another shape, a case code of another shape, a name already
     * bound to another case, or a watch that has ended.
     */
    fun circuit(label: String, caseCode: String): String? {
        if (!isLabel(label) || !ProblemReports.isCaseCode(caseCode)) return null
        synchronized(lock) {
            if (label in ended) return null
            bound[label]?.let { c -> return if (c == caseCode) circuitName(label) else null }
            bound[label] = caseCode
            order.add(label)
            while (order.size > MOST / 2) bound.remove(order.removeAt(0))
            return circuitName(label)
        }
    }

    /** Whether a lookup of this watch may be posted now: not ended, no money moving, no card sheet up. */
    fun mayPost(label: String, moneyOut: Boolean, cardUp: Boolean): Boolean = synchronized(lock) {
        !moneyOut && !cardUp && bound[label] != null && label !in ended
    }

    /**
     * (iOS dd1cdc61, outside audit #2 NEW-H3) The page went or Foxy was put away: every watch ends (never asked on again).
     * The circuit names to close.
     */
    fun endAll(): List<String> = synchronized(lock) {
        val labels = bound.keys.toList()
        for (label in labels) {
            bound.remove(label)
            ended.add(label)
            if (ended.size > MOST / 2) ended.remove(ended.first())
        }
        order.clear()
        labels.map(::circuitName)
    }

    /** The screen went: the watch ends (never asked on again). The circuit name to close, or null for a watch never begun. */
    fun end(label: String): String? {
        if (!isLabel(label)) return null
        synchronized(lock) {
            if (bound[label] == null) return null
            bound.remove(label)
            order.remove(label)
            ended.add(label)
            if (ended.size > MOST / 2) ended.remove(ended.first())
            return circuitName(label)
        }
    }
}
