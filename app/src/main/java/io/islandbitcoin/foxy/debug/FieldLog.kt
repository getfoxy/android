package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.AtomicWrite
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What Foxy has been doing, kept on the phone so it can be handed over: a port
 * of the iOS FieldLog (Foxy/Debug/FieldLog.swift).
 *
 * In every build. Memory only, redacted on the way in, readable by the page
 * for the ERRORS and LOGS screens (`fieldLog`), and out of the phone only when
 * the person taps COPY. Nothing here reaches logcat: in a release build Foxy's
 * only log is this ([Log]).
 *
 * One small part is kept across one relaunch: the connection diary (Tor, the
 * gate, Orbot, tap, the screens), written to `noBackupFilesDir` and read back and
 * deleted at the next launch, so a person who kills Foxy to get off a stuck
 * screen can still say what it was doing. In a release build it never holds a
 * mint, an amount or a token: tokens are redacted on the way in, and the tap and
 * request-payment lines, which the page writes with amounts and mints in them,
 * are kept with every figure that is not a time, a size, a signal or a code
 * turned to `#` and every address and host to `<host>` ([forLastRun]). A test
 * build keeps them whole, and keeps more ([keepInTesting]).
 */
object FieldLog {
    class Line(val at: Long, val text: String, val bad: Boolean)

    const val CAPACITY = 10_000
    const val KEEP_CAPACITY = 3_000
    const val LAST_RUN_FILE = "foxy-lastrun.log"

    private val lock = Any()
    private val ring = ArrayDeque<Line>()
    private val keep = ArrayDeque<Line>()
    private var saveDue = false
    private val fileLock = Any()
    @Volatile private var dir: File? = null
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    @Volatile private var logThread: Thread? = null
    private val saver = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "foxy-fieldlog").apply { isDaemon = true; logThread = this }
    }

    /**
     * The word list is on its way (PERF-APP-15): the app reads it off the main thread at start, and lines written
     * before it is here wait on the log's thread, unredacted only in memory and only there, until it is ([useWords]),
     * so no line is ever kept without the phrase check. At most [WORDS_WAIT_MS]: then they are taken as with none.
     */
    @Volatile private var wordsComing: java.util.concurrent.CountDownLatch? = null
    const val WORDS_WAIT_MS = 5_000L

    /** At start, before the first line: the word list will be given ([useWords]); lines wait for it. */
    fun expectWords() {
        if (wordSet.isEmpty()) wordsComing = java.util.concurrent.CountDownLatch(1)
    }

    /** Every line written so far stored (redacted), unless asked from the log's own thread. */
    fun drain() {
        if (Thread.currentThread() === logThread) return
        try { saver.submit {}.get(WORDS_WAIT_MS + 2_000, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
    }

    private val troubles = listOf(
        "error", "failed", "refused", "could not", "cannot",
        "no answer", "timed out", "gave up", "stopped asking",
        "not connected", "unavailable", "invalid", "rejected",
    )

    private val keepPrefixes = listOf(
        "[foxy] tor:", "[foxy] tor gate:", "[foxy] orbot:",
        "[foxy] tunnel:", "[foxy] tor guards",
        // what the phone was on, and when Foxy was put away (FieldLog.swift `keepPrefixes`): no mint is in either
        "[foxy] network:", "[foxy] app:",
        // tap to pay and a request's payment: kept in every build, but in a release without their amounts and mints
        // ([scrubbed], [forLastRun])
        "[tap] ", "[foxy] tap:",
        "[foxy] a payment for a request",
        // which screen was up (the paste control's line went with it, iOS 36b8a82b)
        "[foxy] screen ",
        "[foxy] Foxy ",
        // and which page ran: every test build says the same build number (iOS d7a00a41)
        "[foxy] page hash",
    )

    /*
     * More, in a test build only (a debug build; never a release): what a card held, which
     * request went where and how long it took, and why the seed could not be read: what a
     * tester's report about money rests on (iOS d7a00a41 `keepInTesting`, kept there in Debug
     * and TestFlight builds). A card load or payment that went wrong is usually followed by a
     * restart, and the buffer that held its lines went with it.
     */
    private val keepInTesting = listOf(
        // the card's taps: matches "card:", "card tap:", "card clock" and "card sheet:" (SheetClock)
        "[foxy] card",
        // each request: where, how long, and the answer
        "[foxy] net:",
        // a payment's steps and a request paid: they name a mint and an amount, which FieldLog keeps on disk only in a
        // test build (audit 2026-11-23, AND-H15c; its header says never a mint, an amount or a token)
        "[foxy] pay steps:", "[foxy] a request was paid",
        // the seed and the keystore
        "[foxy] keychain", "[foxy] seed:",
    )

    /** Whether this run is a test build (BuildConfig.DEBUG), whose card, request and seed lines are kept across a restart too. */
    @Volatile internal var testing = false

    private fun kept(text: String): Boolean =
        keepPrefixes.any { text.contains(it) } || (testing && keepInTesting.any { text.contains(it) })

    /*
     * The kept lines that may name a mint or an amount: the page writes them into its tap and request-payment lines
     * (`'[foxy] tap: they offer ' + q.sats + ' sats'`, `'… carried from ' + body.mint`), and a receiver's answer quoted in
     * a `[tap] ` line is the other phone's words. Moving them to [keepInTesting] would leave a release with no record of a
     * tap that went wrong, the thing this diary was widened for; so in a release they are kept, scrubbed (outside audit #3,
     * the last-run record's promise): what the tap did, how near, how big, how long and which code stay; how much and at
     * which mint go.
     */
    private val scrubbed = listOf("[tap] ", "[foxy] tap:", "[foxy] a payment for a request")

    /** An address with a scheme: a mint's URL, path and all. */
    private val addressShape = Regex("\\b[A-Za-z][A-Za-z0-9+.-]*://[^\\s'\"<>),;]+")
    /** A host named bare (`mint.example.com`, `my_mint.example.com:3338`): labels and a top-level name of letters. */
    private val hostShape = Regex("(?<![A-Za-z0-9@._-])(?:[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?\\.)+[A-Za-z]{2,63}(?::[0-9]{1,5})?(?:/[^\\s'\"<>),;]*)?(?![A-Za-z0-9_-])")
    /** A host with no dot but a port (`localhost:3338`, `mintserver:3338`); not a JSON key (`"code":402`). */
    private val portHostShape = Regex("(?<![A-Za-z0-9@._\"-])[A-Za-z][A-Za-z0-9_-]*:[0-9]{1,5}(?![0-9])")
    /** An IPv6 address, bracketed or not, with its port: two colons or more, and taken only with `::` or a hex letter in it. */
    private val ipv6Shape = Regex("\\[?(?<![A-Za-z0-9:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![A-Za-z0-9:])\\]?(?::[0-9]{1,5})?")
    /** A digit of any script but ASCII's (`٢`, `２`): a figure all the same. */
    private val otherDigits = Regex("[\\p{Nd}&&[^0-9]]+")
    /** A figure: `21009`, `21,009`, `210.09`, `192.168.1.5`, and one written straight after a word (`air21009`). */
    private val figureShape = Regex("(?<![0-9_.,])[0-9]+(?:[.,][0-9]+)*")
    /** Money's words, after a figure: a figure followed by one is an amount whatever comes before it. */
    private const val MONEY = "(?:m?sats?\\b|m?sat\\b|btc\\b|bitcoin|\\$|cents?\\b|usd\\b|dollars?\\b|eur\\b|euros?\\b|₿|¢)"
    /** What a figure kept is followed by: a time, a size, a signal or a share, and not then money (`21009 bytes sats`). */
    private val figureKeptBefore = Regex("^\\s?(?:ms\\b|s\\b|seconds?\\b|minutes?\\b|dBm\\b|bytes?\\b|%)(?!\\s*(?:of\\s+)?$MONEY)", RegexOption.IGNORE_CASE)
    /** ... or preceded by an error, a status, a code or a version, and not followed by money (`error 21009 sats`). */
    private val figureKeptAfter = Regex("(?:error|status|code|\"code\":|answered|version|API)\\s?$")
    private val moneyNext = Regex("^\\s*$MONEY", RegexOption.IGNORE_CASE)

    /**
     * A kept tap or request-payment line as a release keeps it across a restart: every address and host `<host>`, and
     * every figure `#` that is not a time, a size, a signal strength, a share or a code. Fail closed: a figure the rules do
     * not know is taken out, and so is any figure money's words follow. Free text reaches these lines (an error's message,
     * a reason, the other phone's words), so the rules read it as text, not as the app's own phrasing. Any other line as it is.
     */
    internal fun forLastRun(text: String): String {
        if (scrubbed.none { text.contains(it) }) return text
        var out = addressShape.replace(text, "<host>")
        out = hostShape.replace(out, "<host>")
        out = ipv6Shape.replace(out) { m -> if (m.value.contains("::") || m.value.any { it in 'a'..'f' || it in 'A'..'F' }) "<host>" else m.value }
        out = portHostShape.replace(out, "<host>")
        out = otherDigits.replace(out, "#")
        val line = out
        return figureShape.replace(line) { m ->
            val after = line.substring(m.range.last + 1, minOf(line.length, m.range.last + 24))
            val before = line.substring(maxOf(0, m.range.first - 12), m.range.first)
            val kept = figureKeptBefore.containsMatchIn(after) ||
                (figureKeptAfter.containsMatchIn(before) && !moneyNext.containsMatchIn(after))
            if (kept) m.value else "#"
        }
    }

    /**
     * The first line of every report, and where the last-run diary lives. `testing`: a debug build, which keeps more
     * across a restart ([keepInTesting]).
     */
    fun begin(directory: File, banner: String, testing: Boolean = false) {
        dir = directory
        this.testing = testing
        // read back on the log's thread, before this run's first line (begin runs on the main thread at launch, and a full
        // record scrubbed cost 40-49 ms there: review of r3-lastrun, 2); every reader drains first
        try { saver.execute { takeLastRun() } } catch (_: java.util.concurrent.RejectedExecutionException) {}
        write(banner)
    }

    /**
     * The banner: the version, the kind of build, the system and the date (a diary's times carry no date, and a kept
     * run read the next day said 13:28 after 19:13; iOS d7a00a41).
     */
    fun banner(version: String, build: Int, debug: Boolean, android: String, day: java.util.Date = java.util.Date()): String {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(day)
        return "[foxy] Foxy $version ($build) ${if (debug) "Debug" else "Release"} on Android $android, $date"
    }

    private fun isBad(text: String): Boolean {
        val low = text.lowercase()
        return troubles.any { low.contains(it) }
    }

    /**
     * A line, stored on the log's thread (PERF-APP-04/15): the redaction (fifteen expressions and the word list) ran on
     * the caller's, the main thread for most lines. The time is the caller's.
     */
    fun write(raw: String) {
        val at = clock()
        // written while the word list is still on its way: held for it, and kept only if it comes
        val held = wordsComing != null
        try { saver.execute { take(raw, at, held) } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** Lines held for the word list that never came, not kept; said once, in the next line kept. */
    private var droppedEarly = 0

    /**
     * One line, on the log's thread: redacted first, and only the redacted text is kept. A line held for the word list
     * waits for it at most [WORDS_WAIT_MS], once: after a wait that ran out no later line waits (`wordsComing` let go).
     * Fail-closed: a held line whose list never came (the read failed, or the wait ran out) is dropped, never kept
     * without the phrase check.
     */
    private fun take(raw: String, at: Long, held: Boolean = false) {
        wordsComing?.let {
            val came = try { it.await(WORDS_WAIT_MS, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
            if (!came) wordsComing = null
        }
        if (held && wordSet.isEmpty()) { droppedEarly++; return }
        if (droppedEarly > 0) {
            val n = droppedEarly
            droppedEarly = 0
            take("[foxy] app: $n early line(s) not kept: the recovery-word list did not load, so they could not be checked for a recovery phrase", at)
        }
        val text = redact(raw)
        val line = Line(at, text, isBad(text))
        synchronized(lock) {
            ring.addLast(line)
            while (ring.size > CAPACITY) ring.removeFirst()
            if (kept(text)) {
                keep.addLast(if (testing) line else Line(at, forLastRun(text), line.bad))
                while (keep.size > KEEP_CAPACITY) keep.removeFirst()
                saveSoon()
            }
        }
    }

    /** Lock held. */
    private fun saveSoon() {
        if (saveDue || dir == null) return
        saveDue = true
        saver.schedule({
            synchronized(lock) { saveDue = false }
            saveForNextRun()
        }, 5, TimeUnit.SECONDS)
    }

    /** The diary written out on the log's thread, after every line already written (PutAway: never on the main thread). */
    fun saveInBackground() {
        try { saver.execute { saveForNextRun() } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** The diary, written out: on the way to the background, and a few seconds after a kept line. */
    fun saveForNextRun() {
        val d = dir ?: return
        drain()
        synchronized(fileLock) { writeKept(d) }
    }

    private fun writeKept(d: File) {
        val held = synchronized(lock) { keep.toList() }
        if (held.isEmpty()) return
        // one line each: a break inside a line would come back as a line of its own, with a time of its own (FOXY-MED-95)
        val text = held.joinToString("\n") { "${it.at}\t${it.text.replace('\r', ' ').replace('\n', ' ')}" }
        try {
            AtomicWrite.write(File(d, LAST_RUN_FILE), text.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            // a diary that could not be saved is a lost diary, not a failure of anything else
        }
    }

    /** Last run's diary into this run's buffer, then deleted. On the log's thread ([begin]). */
    fun takeLastRun() {
        val d = dir ?: return
        val f = File(d, LAST_RUN_FILE)
        val text = try {
            if (!f.exists()) return
            f.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return
        } finally {
            f.delete()
        }
        val lines = text.split("\n").mapNotNull { row ->
            val tab = row.indexOf('\t')
            if (tab <= 0) return@mapNotNull null
            val ms = row.substring(0, tab).toLongOrNull() ?: return@mapNotNull null
            // a record an earlier release saved, amounts and all, is read back as this one keeps it: a row this build would
            // not keep is dropped (v0.1.1 kept a payment's steps and a request paid in a release), the rest scrubbed
            val raw = row.substring(tab + 1)
            if (!testing && !kept(raw)) return@mapNotNull null
            val was = if (testing) raw else forLastRun(raw)
            val body = if (was.startsWith("last run · ")) was else "last run · $was"
            Line(ms, body, isBad(body))
        }
        if (lines.isEmpty()) return
        synchronized(lock) {
            lines.asReversed().forEach { ring.addFirst(it) }
            while (ring.size > CAPACITY) ring.removeFirst()
            lines.asReversed().forEach { keep.addFirst(it) }
            while (keep.size > KEEP_CAPACITY) keep.removeFirst()
        }
    }

    fun lines(onlyBad: Boolean = false): List<Line> {
        drain()
        val all = synchronized(lock) { ring.toList() }
        return if (onlyBad) all.filter { it.bad } else all
    }

    fun clear() {
        drain()
        synchronized(fileLock) {
            synchronized(lock) {
                ring.clear()
                keep.clear()
            }
            dir?.let { File(it, LAST_RUN_FILE).delete() }
        }
    }

    /** The page's shape: [{at, text, bad}], newest last. */
    fun json(onlyBad: Boolean = false): String =
        Json.write(lines(onlyBad).map { mapOf("at" to it.at, "text" to it.text, "bad" to it.bad) })

    // Redaction: the shapes that carry money or a payee (an Ecash ID, the nprofile
    // it is delivered to and a Lightning address among them, as LogRedaction.swift),
    // an onion address, a nostr key and long hex. Mint hosts and sat amounts stay.
    /**
     * The shape of a WIF private key: 5 or 9 and 50 base58 (uncompressed), K, L or c and 51 (compressed), standing alone. A
     * run of this shape is a key only where [isWif] holds: hex between zeros has it about once in 840 hashes (review of
     * r3-problem, M-1).
     */
    internal const val WIF = "(?<![1-9A-HJ-NP-Za-km-z])(?:[59][1-9A-HJ-NP-Za-km-z]{50}|[KLc][1-9A-HJ-NP-Za-km-z]{51})(?![1-9A-HJ-NP-Za-km-z])"
    private val wifShape = Regex(WIF)
    private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    /**
     * Whether `s` is a real WIF private key: Base58Check (the double SHA-256 checksum holds), version 0x80 (mainnet) or 0xEF
     * (testnet), and a 32-byte key, or 33 bytes ending 0x01 (compressed).
     */
    fun isWif(s: String): Boolean {
        var n = java.math.BigInteger.ZERO
        val b58 = java.math.BigInteger.valueOf(58)
        for (c in s) {
            val d = BASE58.indexOf(c)
            if (d < 0) return false
            n = n.multiply(b58).add(java.math.BigInteger.valueOf(d.toLong()))
        }
        var bytes = n.toByteArray()
        if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes = bytes.copyOfRange(1, bytes.size)
        if (bytes.size != 37 && bytes.size != 38) return false
        val payload = bytes.copyOfRange(0, bytes.size - 4)
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val check = md.digest(md.digest(payload))
        for (i in 0 until 4) if (check[i] != bytes[payload.size + i]) return false
        val version = payload[0].toInt() and 0xff
        if (version != 0x80 && version != 0xef) return false
        return payload.size == 33 || (payload.size == 34 && payload[33] == 1.toByte())
    }

    /** Whether a text holds a real WIF private key anywhere ([WIF]'s shape, then [isWif]). */
    fun holdsWif(text: String): Boolean = wifShape.findAll(text).any { isWif(it.value) }

    private val secrets: List<Pair<Regex, String>> = listOf(
        // standard base64 as well as URL-safe: a token cut at its first + or / left the rest readable (AND-H15a)
        Regex("cashu[AB][A-Za-z0-9_=+/-]{20,}", RegexOption.IGNORE_CASE) to "cashu token",
        Regex("ln(bc|tb|bcrt)[0-9][a-z0-9]{30,}", RegexOption.IGNORE_CASE) to "lightning invoice",
        Regex("creq[A-Za-z0-9_=+/-]{20,}", RegexOption.IGNORE_CASE) to "payment request",
        // an LNURL names the payee's server (AND-H15b)
        Regex("\\blnurl1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "lnurl",
        // an Ecash ID in either spelling: `ecashid1…` (shown since the rename) and `foxyid1…` (Build 27 and before, still read)
        Regex("(?:ecash|foxy)id1[A-Za-z0-9_-]{20,}", RegexOption.IGNORE_CASE) to "ecash id",
        Regex("\\bnprofile1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "nostr profile",
        Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+") to "lightning address",
        Regex("\\b[a-z2-7]{55,56}\\.onion\\b", RegexOption.IGNORE_CASE) to "onion address",
        Regex("\\bnsec1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "nostr key",
        // (outside audit #3, M11) and a key in its other shapes: an encrypted Nostr key (NIP-49), an extended private key of
        // any version, and a WIF private key (51 or 52 base58, matched last and only where its checksum holds: isWif)
        Regex("\\bncryptsec1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "nostr key",
        Regex("\\b[xyztuv]prv[1-9A-HJ-NP-Za-km-z]{50,}", RegexOption.IGNORE_CASE) to "extended key",
        // and the other shapes that name a payee or a person (iOS 2a76e127, 81adc3db; red team NET-M2, P2-M10): a Nostr public
        // key, a bitcoin address and a BOLT12 offer (an LNURL is taken above)
        Regex("\\bnpub1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "nostr public key",
        Regex("\\b(?:bc|tb|bcrt)1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "bitcoin address",
        Regex("\\b[13][1-9A-HJ-NP-Za-km-z]{25,34}\\b", RegexOption.IGNORE_CASE) to "bitcoin address",
        Regex("\\blno1[02-9ac-hj-np-z]{20,}", RegexOption.IGNORE_CASE) to "bolt12 offer",
        Regex("\\b[0-9a-f]{64,}\\b", RegexOption.IGNORE_CASE) to "hex",
    )

    /*
     * A recovery phrase never reaches a log (iOS 3ad0335e, 76f8f396, 1d76ae27): a run of twelve or more BIP-39 English
     * words, in a row with only spaces, punctuation, quotes, braces, slashes, list numbers or escaped line breaks between
     * them, goes whole, whatever the line calls it. The list is the one the app bundles (assets/bip39-english.txt), set at
     * start ([wordSet]); with none set, nothing is taken out this way.
     */
    const val PHRASE_LEAST = 12
    @Volatile var wordSet: Set<String> = emptySet()

    private val letters = Regex("[A-Za-z]+")
    // (and + and %20 of a URL, |, a bullet and a no-break space: review 2026-11-24, L1)
    private const val BETWEEN = " \t\n\r,.;:-()[]{}0123456789\"'\\/_+|\u2022\u00a0"

    /** Said once at start where the bundled word list did not load: the phrase check is off, and the log says so. */
    const val NO_WORD_LIST = "[foxy] app: the recovery-word list did not load, so the field log cannot take a recovery phrase out"

    /** The word list for the phrase check; null or empty turns it off and answers the line to log ([NO_WORD_LIST]). */
    fun useWords(list: List<String>?): String? {
        wordSet = list?.toSet() ?: emptySet()
        // the lines waiting for it go on now, with it (or with none, which the line below says)
        wordsComing?.countDown()
        wordsComing = null
        return if (wordSet.isEmpty()) NO_WORD_LIST else null
    }

    /*
     * The density rule (L3, REVIEW-rt2; iOS LogRedaction.swift `redactDenseLine`, a38b8627, case for case): the run rule
     * below had been widened three times for one more separator, and a phrase can be written in shapes no list of gaps
     * foresees (`{"pos":1,"value":"abandon"}`, idx or num keys, `abandon=ability&able=…`). So after the runs are taken out,
     * a line is also judged by what it holds: [PHRASE_LEAST] or more listed words, with at least [DENSE_TIMES] times as many
     * different listed words as different other words, and the stretch from its first listed word to its last goes whole.
     * A word is a run of letters and digits: digits alone count as nothing, a name with a number before or after it (`w0`,
     * `pos12`) counts as its name, and any other mix (an id, hex) as a word of its own. No real line checked is changed: the
     * 50,521 lines of the two-phone tap logs iOS checked, and 135,847 lines of phone field logs and Android's own log lines.
     */
    const val DENSE_TIMES = 2

    private val tokens = Regex("[A-Za-z0-9]+")
    private val placeholder = Regex("<recovery phrase, [0-9]+ words, not logged>")

    fun redactPhrases(original: String): String {
        val words = wordSet
        if (words.isEmpty()) return original
        return redactDenseLine(redactRuns(original, words), words)
    }

    /** `w0`, `pos12`, `3rd`: the name; anything else as it is. */
    private fun keyName(word: String): String {
        val letters = word.filter { it.isLetter() }
        val digits = word.filter { it.isDigit() }
        if (letters.isEmpty() || digits.isEmpty()) return word
        return if (word.startsWith(letters) || word.endsWith(letters)) letters else word
    }

    private fun redactDenseLine(original: String, words: Set<String>): String {
        // the same rewrites as the run (each keeps the original's length), and a phrase already taken out is blanked, so its
        // own words are not counted
        val rewritten = original.replace("\\n", " \n").replace("\\r", " \r").replace("\\t", " \t").replace("%20", "   ")
        val line = placeholder.replace(rewritten) { m -> " ".repeat(m.value.length) }
        var listedCount = 0
        val listed = HashSet<String>()
        val other = HashSet<String>()
        var first: IntRange? = null
        var last: IntRange? = null
        for (m in tokens.findAll(line)) {
            val word = m.value.lowercase(java.util.Locale.ROOT)
            if (word.all { it in '0'..'9' }) continue
            if (word in words) {
                listedCount++
                listed.add(word)
                if (first == null) first = m.range
                last = m.range
            } else {
                other.add(keyName(word))
            }
        }
        if (listedCount < PHRASE_LEAST || listed.size < DENSE_TIMES * other.size || first == null || last == null) return original
        return original.substring(0, first.first) + "<recovery phrase, $listedCount words, not logged>" + original.substring(last.last + 1)
    }

    private fun redactRuns(original: String, words: Set<String>): String {
        // an escaped newline or tab (a JSON string, a printed one) is a gap, not the first letter of the next word; so is a
        // URL's %20 (three spaces for three characters, so the ranges stay the original's)
        // (and an escaped carriage return, which broke a JSON-escaped `\r\n` list in two: RT, IOS-PASTE-KEYS)
        val line = original.replace("\\n", " \n").replace("\\r", " \r").replace("\\t", " \t").replace("%20", "   ")
        val found = letters.findAll(line).map { it.range }.toList()
        /* runs of listed words: first and last match index, and how many words. A gap of up to twelve marks joins two words (as iOS b31), so
         * a numbered object's `","10":"` does; one or two short words not on the list (an object's `i` and `w` keys) are
         * passed over inside a run, with a gap of up to sixteen marks, rather than ending it (RT, IOS-PASTE-KEYS) */
        val runs = ArrayList<Triple<Int, Int, Int>>()
        var start: Int? = null
        var last = -1
        var count = 0
        var passedOver = 0
        fun end() {
            start?.let { st -> if (count >= PHRASE_LEAST) runs.add(Triple(st, last, count)) }
            start = null
            count = 0
            passedOver = 0
        }
        for ((i, m) in found.withIndex()) {
            val word = line.substring(m.first, m.last + 1)
            if (word.lowercase(java.util.Locale.ROOT) !in words) {
                if (start != null && word.length <= 2 && passedOver < 2) passedOver++ else end()
                continue
            }
            if (start != null) {
                val gap = line.substring(found[last].last + 1, m.first)
                val marks = gap.count { it !in 'A'..'Z' && it !in 'a'..'z' }
                val joined = marks <= (if (passedOver > 0) 16 else 12) && gap.all { it in BETWEEN || it in 'A'..'Z' || it in 'a'..'z' }
                if (!joined) end()
            }
            if (start == null) start = i
            last = i
            count++
            passedOver = 0
        }
        end()
        if (runs.isEmpty()) return original
        // found on the rewritten line, whose ranges are the original's ("\\n" and " \n" are as long): replaced in the
        // original, so its other escapes stay escaped
        val out = StringBuilder(original)
        for ((a, b, n) in runs.asReversed()) {
            out.replace(found[a].first, found[b].last + 1, "<recovery phrase, $n words, not logged>")
        }
        return out.toString()
    }

    /**
     * (iOS 3a4b785b, LogRedaction.swift `plainForm`) A line as it reads: compatibility letters as their plain ones (NFKC: a
     * fullwidth ｌｅｇａｌ is legal) and no invisible format characters (\p{Cf}: a zero-width space inside each word), so a
     * phrase or a key written to slip past the shapes below is read as it shows, and kept so. ASCII, nearly every line, is
     * returned as it is: it has no format character and NFKC leaves it alone.
     */
    internal fun plainForm(line: String): String {
        if (line.all { it.code < 0x80 }) return line
        val folded = java.text.Normalizer.normalize(line, java.text.Normalizer.Form.NFKC)
        if (folded.codePoints().noneMatch { Character.getType(it) == Character.FORMAT.toInt() }) return folded
        val out = StringBuilder(folded.length)
        folded.codePoints().forEach { if (Character.getType(it) != Character.FORMAT.toInt()) out.appendCodePoint(it) }
        return out.toString()
    }

    fun redact(line: String): String {
        var out = redactPhrases(plainForm(line))
        for ((pattern, what) in secrets) {
            out = pattern.replace(out) { m -> "<$what, ${m.value.length} chars, not logged>" }
        }
        // (review of r3-problem, L-1) a WIF key last, after long hex, and only a real one: no part of a hash is left behind
        out = wifShape.replace(out) { m -> if (isWif(m.value)) "<private key, ${m.value.length} chars, not logged>" else m.value }
        return out
    }

    /** For tests: everything forgotten, and no directory. */
    internal fun resetForTests() {
        wordsComing?.countDown()
        wordsComing = null
        drain()
        droppedEarly = 0
        synchronized(fileLock) {
            synchronized(lock) {
                ring.clear()
                keep.clear()
                saveDue = false
            }
            dir = null
        }
        testing = false
        clock = System::currentTimeMillis
    }
}
