package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.AtomicWrite
import io.islandbitcoin.foxy.keychain.Bytes
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Diagnostics (formerly beta reports, iOS Foxy/Debug/Diagnostics.swift at a7753ee3; docs/DIAGNOSTICS.md):
 * how long Foxy's steps take and whether they worked, sent home over Tor only, and nothing else.
 *
 * Keeper D5 override (2026-12-12): Android sends diagnostics like iOS — on after the one-time notice
 * (`foxy.beta.told`), one tap off, WHAT'S SENT / DIAGNOSTICS screen, with top-level `"platform": "android"`.
 * Persisted directory (`foxy-beta`), wire names (`betaStep`, `betaReports`), PoW prefix (`foxy-beta-1:`),
 * and collector schema stay identical so existing installs and the collector work seamlessly.
 */
object DiagnosticsSchema {
    const val VERSION = 1

    val STEPS: Set<String> = setOf(
        "app.launch.home", "app.page.reload",
        "tor.bootstrap", "tor.return",
        "mint.info", "mint.keys", "mint.keysets", "mint.swap", "mint.checkstate", "mint.restore",
        "mint.quote.mint", "mint.mint", "mint.quote.melt", "mint.melt", "mint.other",
        "clock.header", "price.fetch",
        "card.setup", "card.load.write", "card.pay.sign", "card.read",
        "tap.ble.deliver",
        "pay.tap", "receive.ln", "card.pay", "card.pickup", "deliver.id", "deliver.qr",
        "mint.race", "store.write",
        "screen.view", "pay.offline", "restore.scan", "help.find", "help.report", "pin.wrong",
        "notify.check",
    )

    val OUTCOMES: Set<String> = setOf("ok", "refused", "failed", "cut")

    val CODES: Set<String> = setOf(
        "http.200", "http.201", "http.204", "http.400", "http.401", "http.403", "http.404", "http.408",
        "http.409", "http.413", "http.422", "http.429", "http.500", "http.502", "http.503", "http.504",
        "http.other",
        "sw.9000", "sw.6300", "sw.6700", "sw.6982", "sw.6983", "sw.6984", "sw.6985", "sw.6986",
        "sw.6A80", "sw.6A82", "sw.6A84", "sw.6A86", "sw.6A88", "sw.6D00", "sw.6E00", "sw.6F00", "sw.other",
        "timeout", "cancelled", "no_stream", "connection_lost", "offline", "no_connection", "no_such_host",
        "tls", "bad_answer", "too_large", "no_route", "put_away",
        "nfc.session_ended", "nfc.lost", "nfc.refused", "ble.none", "ble.lost",
        "via.direct", "via.bridge", "via.orbot",
        "race.first", "race.twin", "race.second",
        "nav.back", "nav.on", "offline.locked", "offline.trusted", "restore.all", "restore.part", "restore.none",
        "recovered",
        "new.found", "new.none", "new.peek.found", "new.peek.none",
        "new.collected.prepared", "new.prefetch.wraps", "new.prefetch.quotes",
        "other",
    )

    val MINTS: Set<String> = setOf("forge", "minibits", "macadamia", "other")
    val SHIPPED_MINT_HOSTS: Map<String, String> = mapOf(
        "forge.flashapp.me" to "forge",
        "mint.minibits.cash" to "minibits",
        "mint.macadamia.cash" to "macadamia",
    )

    val CARDS: Set<String> = setOf("3.3", "3.2", "3.1", "3.0", "2.3", "2.2", "2.1", "2.0", "1.x", "other")
    val NETS: Set<String> = setOf("wifi", "cellular", "wired", "other", "none", "unknown")
    val COUNT_NAMES: Set<String> = setOf(
        "pieces", "outputs", "inputs", "retries", "tries", "taps",
        "checks", "sheets", "relays", "writes", "nudges", "days",
        "collected", "wraps", "quotes",
    )
    val EVENT_FIELDS: Set<String> = setOf(
        "step", "ms", "outcome", "code", "counts", "mint", "card", "saved",
        "screen", "path", "answer",
    )
    val SCREENS: Set<String> = setOf(
        "home", "amount", "currency", "confirm", "paid", "history", "txDetail", "contacts", "change", "walletPick", "payFrom",
        "sendHow", "sendType", "sendScan", "sendConfirm", "sendDone", "sendFail", "feeTooLow", "tokenOut", "reqOffer",
        "depConfirm", "trConfirm", "ocConfirm", "priceConfirm", "crossConfirm", "cidConfirm", "qrpConfirm", "swap", "swapConfirm",
        "swapDone", "switchMint", "newMint", "holdChoice", "importSeed", "rsConfirm", "fieldLog", "bankAsk", "bkStart",
        "spAmount", "spWays", "spShares", "spPayer", "spAssign", "spWaiting", "spAllPaid", "tillTips",
        "flashcard", "fcWelcome", "fcName", "fcLimits", "fcLimitConfirm", "fcMoveConfirm", "fcOuConfirm", "fcXlConfirm",
        "fcXmConfirm", "fcRestore", "fcSpeed", "1a", "1b", "1d", "1e", "1f",
        "findLost", "proofPay", "reportProblem", "betaCode", "saConfirm", "saExact", "saDone", "other",
    )
    val FIND_PATHS: Set<String> = setOf(
        "history", "sent.ln", "sent.ecash", "sent.onchain", "sent.unknown",
        "receive.ln", "receive.ecash", "receive.onchain", "receive.unknown", "low",
    )
    val FIND_ANSWERS: Set<String> = setOf(
        "settled", "fixed", "fixable", "waiting", "spent_elsewhere", "explained", "report", "left",
    )
    val HEATS: Set<String> = setOf("nominal", "fair", "serious", "critical")
    val GENS: Set<String> = setOf("2g", "3g", "4g", "5g", "unknown")
    const val LONGEST_SINCE = 86_400

    val RETIRED_FIELDS = listOf("\"tester\"", "\"pair\"", "\"minute\"", "\"testerAt\"", "\"pairAt\"")
    fun holdsRetired(text: String): Boolean = RETIRED_FIELDS.any { text.contains(it) }

    val CARRIER_FIELDS: Set<String> = setOf("action", "id", "w", "wg", "dl")
    const val LONGEST_MS = 3_600_000

    fun band(name: String, n: Int): String {
        if (name == "pieces") {
            return when {
                n < 1 -> "0"
                n <= 4 -> "1-4"
                n <= 12 -> "5-12"
                n <= 24 -> "13-24"
                else -> "25+"
            }
        }
        if (name == "writes") {
            return when {
                n < 1 -> "0"
                n <= 3 -> n.toString()
                n <= 6 -> "4-6"
                n <= 9 -> "7-9"
                n <= 14 -> "10-14"
                else -> "15+"
            }
        }
        return when {
            n < 1 -> "0"
            n <= 3 -> n.toString()
            n <= 6 -> "4-6"
            else -> "7+"
        }
    }

    fun savedBand(ms: Int): String = when {
        ms < 1 -> "0"
        ms < 500 -> "1-499"
        ms < 2000 -> "500-1999"
        ms < 5000 -> "2000-4999"
        else -> "5000+"
    }

    fun roundMs(ms: Int): Int {
        val m = ms.coerceIn(0, LONGEST_MS)
        if (m < 100) return m
        var scale = 1
        while (m / scale >= 100) scale *= 10
        return (m.toDouble() / scale.toDouble()).roundToInt() * scale
    }

    val LONG_STEPS: Set<String> = setOf(
        "pay.tap", "receive.ln", "card.pay", "card.pickup", "deliver.id", "deliver.qr",
        "pay.offline", "help.find",
    )
    const val LONG_STEPS_IN_BANDS = true
    val LOG_BAND_FLOORS_MS = intArrayOf(10_000, 20_000, 40_000, 80_000, 160_000, 320_000, 640_000, 1_300_000, 2_600_000, 3_600_000)

    fun logBandMs(ms: Int): Int {
        val m = ms.coerceIn(0, LONGEST_MS)
        if (m < LOG_BAND_FLOORS_MS[0]) return roundMs(m)
        var floorVal = LOG_BAND_FLOORS_MS[0]
        for (f in LOG_BAND_FLOORS_MS) if (f <= m) floorVal = f
        return floorVal
    }

    fun msFor(step: String, ms: Int, inBands: Boolean = LONG_STEPS_IN_BANDS): Int =
        if (inBands && step in LONG_STEPS) logBandMs(ms) else roundMs(ms)

    fun hourText(epochHour: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH':00Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(epochHour * 3_600_000L))
    }

    fun mintName(host: String?): String = host?.lowercase(Locale.ROOT)?.let { SHIPPED_MINT_HOSTS[it] } ?: "other"

    fun mintStep(path: String): String {
        val p = path.lowercase(Locale.ROOT)
        return when {
            p.endsWith("/v1/info") -> "mint.info"
            p.endsWith("/v1/keysets") -> "mint.keysets"
            p.contains("/v1/keys") -> "mint.keys"
            p.endsWith("/v1/swap") -> "mint.swap"
            p.endsWith("/v1/checkstate") -> "mint.checkstate"
            p.endsWith("/v1/restore") -> "mint.restore"
            p.contains("/v1/mint/quote/") -> "mint.quote.mint"
            p.contains("/v1/mint/") -> "mint.mint"
            p.contains("/v1/melt/quote/") -> "mint.quote.melt"
            p.contains("/v1/melt/") -> "mint.melt"
            else -> "mint.other"
        }
    }

    fun httpCode(status: Int): String {
        val c = "http.$status"
        return if (c in CODES) c else "http.other"
    }

    fun buildField(s: String): String =
        if (s.length in 1..6 && s.all { it in '0'..'9' }) s else "other"

    /** Major OS version (1 or 2 ASCII digits), carried in the wire key `"ios"` per collector schema. */
    fun iosField(s: String): String =
        if (s.length in 1..2 && s.all { it in '0'..'9' }) s else "other"

    private val IOS_PHONE_RE = Regex("^(iPhone|iPad|iPod)[0-9]{1,2},[0-9]{1,2}$")

    /** `"simulator"` on emulator, iOS identifier on iOS, or `"other"` (keeps collector schema strict). */
    fun phoneField(s: String): String = when {
        s == "simulator" -> s
        IOS_PHONE_RE.matches(s) -> s
        else -> "other"
    }

    val PLATFORMS: Set<String> = setOf("ios", "android")

    fun platformField(s: String): String = if (s in PLATFORMS) s else "other"
}

data class DiagnosticsContext(
    val heat: String? = null,
    val gen: String? = null,
    val lowData: Boolean = false,
    val since: Int? = null,
) {
    companion object {
        val NONE = DiagnosticsContext()
    }
}

data class DiagnosticsEvent(
    val id: String,
    val step: String,
    val ms: Int,
    val outcome: String,
    val code: String? = null,
    val counts: Map<String, String>? = null,
    val mint: String? = null,
    val card: String? = null,
    val saved: String? = null,
    val screen: String? = null,
    val path: String? = null,
    val answer: String? = null,
    val heat: String? = null,
    val gen: String? = null,
    val low: String? = null,
    val since: Int? = null,
    val hour: String,
    val net: String,
    val sendAfter: Long,
) {
    val wire: Map<String, Any>
        get() = buildMap {
            put("step", step)
            put("ms", ms.toLong())
            put("outcome", outcome)
            put("hour", hour)
            put("net", net)
            code?.let { put("code", it) }
            counts?.let { put("counts", it) }
            mint?.let { put("mint", it) }
            card?.let { put("card", it) }
            saved?.let { put("saved", it) }
            screen?.let { put("screen", it) }
            path?.let { put("path", it) }
            answer?.let { put("answer", it) }
            heat?.let { put("heat", it) }
            gen?.let { put("gen", it) }
            low?.let { put("low", it) }
            since?.let { put("since", it.toLong()) }
        }

    val wireText: String get() = Json.writeWire(wire)

    fun toStoredMap(): Map<String, Any?> = buildMap {
        put("id", id)
        put("step", step)
        put("ms", ms.toLong())
        put("outcome", outcome)
        code?.let { put("code", it) }
        counts?.let { put("counts", it) }
        mint?.let { put("mint", it) }
        card?.let { put("card", it) }
        saved?.let { put("saved", it) }
        screen?.let { put("screen", it) }
        path?.let { put("path", it) }
        answer?.let { put("answer", it) }
        heat?.let { put("heat", it) }
        gen?.let { put("gen", it) }
        low?.let { put("low", it) }
        since?.let { put("since", it.toLong()) }
        put("hour", hour)
        put("net", net)
        put("sendAfter", sendAfter)
    }

    companion object {
        fun whole(v: Any?): Int? {
            if (v == null || v is Boolean) return null
            val n = v as? Number ?: return null
            val d = n.toDouble()
            if (!d.isFinite() || d < -1e9 || d > 1e9) return null
            return d.roundToInt()
        }

        fun make(
            given: Map<String, Any?>,
            net: String,
            nowMs: Long,
            delayHours: Int,
            id: String,
            context: DiagnosticsContext = DiagnosticsContext.NONE,
        ): DiagnosticsEvent? {
            val fields = given.filterKeys { it !in DiagnosticsSchema.CARRIER_FIELDS }
            if (!fields.keys.all { it in DiagnosticsSchema.EVENT_FIELDS }) return null
            val step = (fields["step"] as? String)?.takeIf { it in DiagnosticsSchema.STEPS } ?: return null
            val outcome = (fields["outcome"] as? String)?.takeIf { it in DiagnosticsSchema.OUTCOMES } ?: return null
            val ms = whole(fields["ms"])?.takeIf { it in 0..DiagnosticsSchema.LONGEST_MS } ?: return null
            val code = if ("code" in fields) {
                (fields["code"] as? String)?.takeIf { it in DiagnosticsSchema.CODES } ?: return null
            } else null
            val mint = if ("mint" in fields) {
                (fields["mint"] as? String)?.takeIf { it in DiagnosticsSchema.MINTS } ?: return null
            } else null
            val card = if ("card" in fields) {
                (fields["card"] as? String)?.takeIf { it in DiagnosticsSchema.CARDS } ?: return null
            } else null
            val saved = if ("saved" in fields) {
                val n = whole(fields["saved"])?.takeIf { it in 0..DiagnosticsSchema.LONGEST_MS } ?: return null
                DiagnosticsSchema.savedBand(n)
            } else null
            val counts = if ("counts" in fields) {
                val dict = fields["counts"] as? Map<*, *> ?: return null
                if (dict.size > DiagnosticsSchema.COUNT_NAMES.size) return null
                val banded = LinkedHashMap<String, String>()
                for ((k, v) in dict) {
                    val name = k as? String ?: return null
                    if (name !in DiagnosticsSchema.COUNT_NAMES) return null
                    val n = whole(v)?.takeIf { it in 0..1_000_000 } ?: return null
                    banded[name] = DiagnosticsSchema.band(name, n)
                }
                banded.ifEmpty { null }
            } else null
            if (net !in DiagnosticsSchema.NETS) return null
            fun listed(key: String, allow: Set<String>): Pair<Boolean, String?> {
                if (key !in fields) return true to null
                val v = fields[key] as? String ?: return false to null
                return if (v in allow) true to v else false to null
            }
            val (sOk, screen) = listed("screen", DiagnosticsSchema.SCREENS)
            val (pOk, path) = listed("path", DiagnosticsSchema.FIND_PATHS)
            val (aOk, answer) = listed("answer", DiagnosticsSchema.FIND_ANSWERS)
            if (!sOk || !pOk || !aOk) return null

            val nowSec = nowMs / 1000.0
            val hourNow = floor(nowSec / 3600.0).toLong()
            val delay = delayHours.coerceIn(1, 6)
            var hour = DiagnosticsSchema.hourText(hourNow)
            var since: Int? = null
            if (context.since != null) {
                val s = maxOf(context.since, 0)
                if (s < DiagnosticsSchema.LONGEST_SINCE) {
                    since = s
                    hour = DiagnosticsSchema.hourText(floor((nowSec - s) / 3600.0).toLong())
                } else {
                    since = DiagnosticsSchema.LONGEST_SINCE
                }
            }
            return DiagnosticsEvent(
                id = id,
                step = step,
                ms = DiagnosticsSchema.msFor(step, ms),
                outcome = outcome,
                code = code,
                counts = counts,
                mint = mint,
                card = card,
                saved = saved,
                screen = screen,
                path = path,
                answer = answer,
                heat = context.heat?.takeIf { it in DiagnosticsSchema.HEATS },
                gen = if (net == "cellular" && context.gen != null) {
                    if (context.gen in DiagnosticsSchema.GENS) context.gen else "unknown"
                } else null,
                low = if (context.lowData) "on" else null,
                since = since,
                hour = hour,
                net = net,
                sendAfter = hourNow + delay,
            )
        }

        fun fromStoredMap(m: Map<*, *>): DiagnosticsEvent? {
            val id = m["id"] as? String ?: return null
            val step = m["step"] as? String ?: return null
            val ms = whole(m["ms"]) ?: return null
            val outcome = m["outcome"] as? String ?: return null
            val hour = m["hour"] as? String ?: return null
            val net = m["net"] as? String ?: return null
            val sendAfter = (m["sendAfter"] as? Number)?.toLong() ?: return null
            val counts = (m["counts"] as? Map<*, *>)?.entries?.associate { (k, v) ->
                (k as? String ?: return null) to (v as? String ?: return null)
            }
            return DiagnosticsEvent(
                id = id,
                step = step,
                ms = ms,
                outcome = outcome,
                code = m["code"] as? String,
                counts = counts,
                mint = m["mint"] as? String,
                card = m["card"] as? String,
                saved = m["saved"] as? String,
                screen = m["screen"] as? String,
                path = m["path"] as? String,
                answer = m["answer"] as? String,
                heat = m["heat"] as? String,
                gen = m["gen"] as? String,
                low = m["low"] as? String,
                since = whole(m["since"]),
                hour = hour,
                net = net,
                sendAfter = sendAfter,
            )
        }
    }
}

/**
 * The diagnostics queue, notice/switch state, batching, proof of work, and sending rules.
 */
class Diagnostics(
    private val dir: File,
    private val env: Env,
    private val destination: String = DESTINATION,
    private val transport: Transport,
) {
    companion object {
        const val DESTINATION = "http://x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion/r"
        const val NOTICE_VERSION = 33
        const val CAPACITY = 2000
        const val TRIM_SLACK = 100
        const val BATCH_MOST = 400
        const val SMALL_BLOCK = 4096
        const val LARGE_BLOCK = 16384
        const val HUGE_BLOCK = 65536
        const val POW_BITS = 16
        const val SPACING_MS = 300_000L
        const val PER_CLOCK_HOUR = 2
        const val FRONT_TIMEOUT_MS = 90_000L
        const val BACKGROUND_GIVE_UP_MS = 23_000L

        fun destinationURL(text: String): String? {
            val uri = try { URI(text) } catch (_: Exception) { return null }
            if (uri.scheme != "http" || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            if (uri.port != -1 && uri.port != 80) return null
            if (uri.path != "/r") return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (!host.endsWith(".onion")) return null
            val label = host.removeSuffix(".onion")
            if (label.length != 56 || !label.all { it in 'a'..'z' || it in '2'..'7' }) return null
            return text
        }

        fun week(nowMs: Long): Long = floor(nowMs / 1000.0 / 604_800.0).toLong()

        fun hex(bytes: ByteArray): String = Bytes.hex(bytes)

        fun proofOfWork(batchId: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            while (true) {
                val digest = md.digest("foxy-beta-1:$batchId:$n".toByteArray(Charsets.UTF_8))
                if (leadingZeroBits(digest) >= POW_BITS) return n.toString()
                n++
            }
        }

        fun leadingZeroBits(digest: ByteArray): Int {
            var bits = 0
            for (b in digest) {
                val u = b.toInt() and 0xFF
                if (u == 0) {
                    bits += 8
                } else {
                    bits += Integer.numberOfLeadingZeros(u) - 24
                    break
                }
            }
            return bits
        }

        fun batch(
            events: List<DiagnosticsEvent>,
            tag: String,
            batchId: String,
            build: String,
            ios: String,
            phone: String,
            platform: String = "android",
        ): Pair<ByteArray, List<DiagnosticsEvent>> {
            val carried = events.sortedWith(
                compareBy<DiagnosticsEvent> { it.hour }
                    .thenBy { it.step }
                    .thenBy { it.ms }
                    .thenBy { it.outcome }
            ).toMutableList()
            val pow = proofOfWork(batchId)
            while (true) {
                val base = LinkedHashMap<String, Any>()
                base["v"] = DiagnosticsSchema.VERSION.toLong()
                base["batch"] = batchId
                base["tag"] = tag
                base["build"] = DiagnosticsSchema.buildField(build)
                base["ios"] = DiagnosticsSchema.iosField(ios)
                base["phone"] = DiagnosticsSchema.phoneField(phone)
                base["platform"] = DiagnosticsSchema.platformField(platform)
                base["pow"] = pow
                base["events"] = carried.map { it.wire }
                base["pad"] = ""
                val bare = Json.writeWire(base).toByteArray(Charsets.UTF_8)
                val size = when {
                    bare.size <= SMALL_BLOCK -> SMALL_BLOCK
                    bare.size <= LARGE_BLOCK -> LARGE_BLOCK
                    else -> HUGE_BLOCK
                }
                if (bare.size <= size) {
                    base["pad"] = "0".repeat(size - bare.size)
                    val body = Json.writeWire(base).toByteArray(Charsets.UTF_8)
                    return body to carried.toList()
                }
                if (carried.isEmpty()) return ByteArray(0) to emptyList()
                val drop = maxOf(1, carried.size / 8)
                repeat(drop) { if (carried.isNotEmpty()) carried.removeAt(carried.size - 1) }
            }
        }
    }

    data class Env(
        val enabled: Boolean,
        val build: String,
        val ios: String,
        val phone: String,
        val network: () -> String,
        val torUp: () -> Boolean,
        val nowMs: () -> Long = System::currentTimeMillis,
        val random: (Int) -> ByteArray = { n -> ByteArray(n).also { SecureRandom().nextBytes(it) } },
        val heat: () -> String? = { null },
        val gen: () -> String? = { null },
        val lowData: () -> Boolean = { false },
        val sessionBeganMs: () -> Long? = { null },
        val platform: String = "android",
    )

    enum class Outcome { TOOK, REFUSED, REFUSED_OTHER, ANSWER_LOST, UNREACHABLE }

    fun interface Transport {
        fun send(url: String, body: ByteArray, circuit: String, timeoutMs: Long, done: (Outcome) -> Unit)
    }

    data class State(
        val enabled: Boolean,
        val on: Boolean,
        val seen: Boolean,
        val count: Int,
        val destination: String,
    )

    private data class Saved(
        var off: Boolean = false,
        var seen: Boolean = false,
        var tag: String? = null,
        var week: Long? = null,
        var lastTryMs: Long? = null,
        var tookHour: Long? = null,
        var tookInHour: Int? = null,
        var notBeforeHour: Long? = null,
        var seenVersion: Int? = null,
    )

    private data class Prepared(
        val body: ByteArray,
        val ids: List<String>,
        val from: List<String>,
        val week: Long,
        val tag: String,
        var mayBeKept: Boolean = false,
        var out: Boolean = false,
        var refusedOnce: Boolean? = null,
    ) {
        val sentBefore: Boolean get() = mayBeKept || out
    }

    private val lock = Any()
    var spacing: OnionSpacing = OnionSpacing.shared
    private val queue = ArrayList<DiagnosticsEvent>()
    private var queueRead = false
    private var saved = Saved()
    private var sending = false
    private var prepared: Prepared? = null
    private var preparedGeneration = 0
    private var failedThisStretch = false
    private var stretch = 0
    private val waiters = ArrayList<(Outcome?) -> Unit>()

    private val queueFile: File get() = File(dir, "queue.json")
    private val linesFile: File get() = File(dir, "queue.jsonl")
    private val savedFile: File get() = File(dir, "state.json")
    private val batchFile: File get() = File(dir, "batch.json")

    init {
        if (!env.enabled) {
            dir.deleteRecursively()
        } else {
            load()
        }
    }

    val isEnabled: Boolean get() = env.enabled

    private val noticeSeen: Boolean get() = saved.seen && (saved.seenVersion ?: 0) >= NOTICE_VERSION

    val state: State
        get() = synchronized(lock) {
            if (env.enabled) readQueue()
            State(
                enabled = env.enabled,
                on = env.enabled && !saved.off,
                seen = noticeSeen,
                count = if (env.enabled) queue.size else 0,
                destination = if (env.enabled) destination else "",
            )
        }

    val notice: Pair<Boolean, Boolean>
        get() = synchronized(lock) { env.enabled to (env.enabled && noticeSeen) }

    fun warm() = synchronized(lock) {
        if (env.enabled) readQueue()
    }

    val waiting: List<DiagnosticsEvent>
        get() = synchronized(lock) {
            if (!env.enabled) return emptyList()
            readQueue()
            queue.toList()
        }

    val envelopeText: String
        get() {
            val tag = synchronized(lock) { saved.tag }
            if (!env.enabled) return ""
            val o = LinkedHashMap<String, Any>()
            o["v"] = DiagnosticsSchema.VERSION.toLong()
            o["build"] = DiagnosticsSchema.buildField(env.build)
            o["ios"] = DiagnosticsSchema.iosField(env.ios)
            o["phone"] = DiagnosticsSchema.phoneField(env.phone)
            o["platform"] = DiagnosticsSchema.platformField(env.platform)
            if (tag != null) o["tag"] = tag
            return Json.writeWire(o)
        }

    fun pageState(): String {
        val s = state
        val out = LinkedHashMap<String, Any>()
        out["beta"] = s.enabled
        out["on"] = s.on
        out["seen"] = s.seen
        out["count"] = s.count.toLong()
        out["addressed"] = s.destination.isNotEmpty()
        out["envelope"] = envelopeText
        out["waiting"] = waiting.map { mapOf("hour" to it.hour, "text" to it.wireText) }
        return Json.writeWire(out)
    }

    fun markSeen() = synchronized(lock) {
        if (!env.enabled) return
        saved.seen = true
        saved.seenVersion = NOTICE_VERSION
        writeSaved()
    }

    fun setOn(on: Boolean) = synchronized(lock) {
        if (!env.enabled) return
        saved.off = !on
        saved.seen = true
        saved.seenVersion = NOTICE_VERSION
        if (!on) {
            queue.clear()
            queueRead = true
            saved.tag = null
            saved.week = null
            dropPrepared()
            removeQueueFiles()
        }
        writeSaved()
    }

    fun clear() = synchronized(lock) {
        queue.clear()
        queueRead = true
        dropPrepared()
        removeQueueFiles()
    }

    fun recent(most: Int = 200): List<Map<String, Any>> = synchronized(lock) {
        if (!env.enabled || saved.off) return emptyList()
        readQueue()
        val take = most.coerceIn(0, CAPACITY)
        queue.takeLast(take).map { e ->
            buildMap {
                put("step", e.step)
                put("ms", e.ms.toLong())
                put("outcome", e.outcome)
                put("net", e.net)
                put("hour", e.hour)
                e.code?.let { put("code", it) }
                e.mint?.let { put("mint", it) }
            }
        }
    }

    fun record(given: Map<String, Any?>): Boolean = synchronized(lock) {
        if (!env.enabled || !noticeSeen || saved.off) return false
        readQueue()
        val nowMs = env.nowMs()
        val rByte = env.random(1).firstOrNull()?.toInt()?.and(0xFF) ?: 0
        val delay = 1 + (rByte % 6)
        val began = env.sessionBeganMs()
        val since = began?.let { floor((nowMs - it) / 1000.0).toInt() }
        val context = DiagnosticsContext(
            heat = env.heat(),
            gen = env.gen(),
            lowData = env.lowData(),
            since = since,
        )
        val event = DiagnosticsEvent.make(
            given = given,
            net = env.network(),
            nowMs = nowMs,
            delayHours = delay,
            id = hex(env.random(8)),
            context = context,
        ) ?: return false
        queue.add(event)
        if (queue.size > CAPACITY) {
            val drop = queue.size - (CAPACITY - TRIM_SLACK)
            queue.subList(0, drop).clear()
            writeQueue()
        } else {
            appendQueue(event)
        }
        true
    }

    fun newStretch() = synchronized(lock) {
        failedThisStretch = false
        stretch++
    }

    private fun dueNow(nowMs: Long): List<DiagnosticsEvent> {
        readQueue()
        val hourNow = floor(nowMs / 1000.0 / 3600.0).toLong()
        return queue.filter { it.sendAfter <= hourNow }.take(BATCH_MOST)
    }

    private fun mayTry(nowMs: Long): String? {
        if (!env.enabled || !noticeSeen || saved.off || sending || failedThisStretch) return null
        val url = destinationURL(destination) ?: return null
        if (!env.torUp()) return null
        val last = saved.lastTryMs ?: 0L
        if (nowMs - last < SPACING_MS) return null
        val hourNow = floor(nowMs / 1000.0 / 3600.0).toLong()
        if (saved.tookHour == hourNow && (saved.tookInHour ?: 0) >= PER_CLOCK_HOUR) return null
        val nbh = saved.notBeforeHour
        if (nbh != null && hourNow < nbh) return null
        return url
    }

    private fun somethingToSend(nowMs: Long): Boolean {
        val p = prepared
        if (p != null && (p.mayBeKept || p.out)) return true
        return dueNow(nowMs).isNotEmpty()
    }

    fun prepare() {
        val due: List<DiagnosticsEvent>
        val weekNow: Long
        val tag: String
        val batchId: String
        val generation: Int
        synchronized(lock) {
            val nowMs = env.nowMs()
            if (!env.enabled || !noticeSeen || saved.off || destinationURL(destination) == null) return
            if (preparedStillGood(nowMs)?.sentBefore == true) return
            due = dueNow(nowMs)
            weekNow = week(nowMs)
            if (due.isEmpty()) {
                dropPrepared()
                return
            }
            val cur = prepared
            if (cur != null && cur.week == weekNow && cur.tag == saved.tag && cur.from == due.map { it.id }) return
            tag = weeklyTag(nowMs)
            batchId = hex(env.random(8))
            preparedGeneration++
            generation = preparedGeneration
        }
        val (body, sent) = batch(due, tag, batchId, env.build, env.ios, env.phone, env.platform)
        synchronized(lock) {
            if (generation != preparedGeneration || sent.isEmpty() || saved.tag != tag) return
            readQueue()
            val waitingIds = queue.map { it.id }.toSet()
            if (!sent.all { it.id in waitingIds }) return
            prepared = Prepared(body, sent.map { it.id }, due.map { it.id }, weekNow, tag)
        }
    }

    private fun preparedStillGood(nowMs: Long): Prepared? {
        val p = prepared ?: return null
        if (p.mayBeKept) return p
        if (p.week != week(nowMs) || p.tag != saved.tag) return null
        readQueue()
        val waitingIds = queue.map { it.id }.toSet()
        return if (p.ids.all { it in waitingIds }) p else null
    }

    private fun dropPrepared() {
        prepared = null
        preparedGeneration++
        batchFile.delete()
    }

    fun frontTryWanted(): Boolean = synchronized(lock) {
        val nowMs = env.nowMs()
        mayTry(nowMs) != null && somethingToSend(nowMs)
    }

    fun wantsBackgroundSend(): Boolean = synchronized(lock) {
        val nowMs = env.nowMs()
        if (sending) env.torUp() else mayTry(nowMs) != null && somethingToSend(nowMs)
    }

    fun flushIfDue(done: ((Boolean) -> Unit)? = null) {
        attempt(FRONT_TIMEOUT_MS) { done?.invoke(it == Outcome.TOOK) }
    }

    fun flushInBackground(timeoutMs: Long = BACKGROUND_GIVE_UP_MS, done: (Outcome?) -> Unit) {
        synchronized(lock) {
            if (sending) {
                waiters.add(done)
                return
            }
        }
        attempt(timeoutMs, done)
    }

    private fun attempt(timeoutMs: Long, done: (Outcome?) -> Unit) {
        val ready = synchronized(lock) {
            val first = env.nowMs()
            if (mayTry(first) == null || !somethingToSend(first)) return done(null)
            preparedStillGood(first) != null
        }
        if (!ready) prepare()
        val url: String
        val body: ByteArray
        val ids: Set<String>
        val mayBeKeptBefore: Boolean
        val refusedOnceBefore: Boolean?
        val triedBefore: Long?
        val nowMs: Long
        val myStretch: Int
        synchronized(lock) {
            nowMs = env.nowMs()
            val u = mayTry(nowMs)
            val p = preparedStillGood(nowMs)
            if (u == null || p == null) return done(null)
            if (spacing.betaWait(nowMs) > 0.0) return done(null)
            spacing.betaTried(nowMs)
            url = u
            body = p.body
            ids = p.ids.toSet()
            mayBeKeptBefore = p.mayBeKept
            refusedOnceBefore = p.refusedOnce
            triedBefore = saved.lastTryMs
            saved.lastTryMs = nowMs
            writeSaved()
            p.out = true
            prepared = p
            writeBatch()
            sending = true
            myStretch = stretch
        }
        val circuit = "diag-" + hex(env.random(8))
        transport.send(url, body, circuit, timeoutMs) { outcome ->
            val others: List<(Outcome?) -> Unit>
            synchronized(lock) {
                sending = false
                val hourNow = floor(env.nowMs() / 1000.0 / 3600.0).toLong()
                fun countForTheHour() {
                    val h = floor(nowMs / 1000.0 / 3600.0).toLong()
                    saved.tookInHour = if (saved.tookHour == h) (saved.tookInHour ?: 0) + 1 else 1
                    saved.tookHour = h
                }
                fun taken() {
                    readQueue()
                    queue.removeAll { it.id in ids }
                    dropPrepared()
                    if (!saved.off) writeQueue()
                }
                fun failed() {
                    if (stretch == myStretch) failedThisStretch = true
                }
                fun keep(mayBeKept: Boolean, refusedOnce: Boolean? = null) {
                    val q = prepared ?: return
                    if (!q.body.contentEquals(body)) return
                    q.out = false
                    q.mayBeKept = mayBeKept
                    if (refusedOnce != null) q.refusedOnce = refusedOnce
                    if (!saved.off) writeBatch()
                }
                when (outcome) {
                    Outcome.TOOK -> {
                        if (!mayBeKeptBefore) countForTheHour()
                        taken()
                    }
                    Outcome.REFUSED -> when {
                        mayBeKeptBefore && refusedOnceBefore == true -> taken()
                        mayBeKeptBefore -> {
                            saved.notBeforeHour = hourNow + 1
                            keep(mayBeKept = true, refusedOnce = true)
                            failed()
                        }
                        else -> {
                            saved.notBeforeHour = hourNow + 1
                            keep(mayBeKept = false)
                            failed()
                        }
                    }
                    Outcome.REFUSED_OTHER -> {
                        saved.notBeforeHour = hourNow + 1
                        keep(mayBeKept = mayBeKeptBefore)
                        failed()
                    }
                    Outcome.ANSWER_LOST -> {
                        if (!mayBeKeptBefore) countForTheHour()
                        keep(mayBeKept = true)
                        failed()
                    }
                    Outcome.UNREACHABLE -> {
                        saved.lastTryMs = triedBefore
                        keep(mayBeKept = mayBeKeptBefore)
                        failed()
                    }
                }
                if (!saved.off) writeSaved()
                others = waiters.toList()
                waiters.clear()
            }
            done(outcome)
            others.forEach { it(outcome) }
        }
    }

    private fun weeklyTag(nowMs: Long): String {
        val w = week(nowMs)
        val cur = saved.tag
        if (cur != null && saved.week == w) return cur
        val tag = hex(env.random(8))
        saved.tag = tag
        saved.week = w
        writeSaved()
        return tag
    }

    private fun load() {
        if (savedFile.exists()) {
            val text = try { savedFile.readText(Charsets.UTF_8) } catch (_: Exception) { null }
            val m = text?.let { try { Json.parse(it) as? Map<*, *> } catch (_: Exception) { null } }
            if (m != null) {
                saved = Saved(
                    off = m["off"] as? Boolean ?: false,
                    seen = m["seen"] as? Boolean ?: false,
                    tag = m["tag"] as? String,
                    week = (m["week"] as? Number)?.toLong(),
                    lastTryMs = (m["lastTryMs"] as? Number)?.toLong(),
                    tookHour = (m["tookHour"] as? Number)?.toLong(),
                    tookInHour = (m["tookInHour"] as? Number)?.toInt(),
                    notBeforeHour = (m["notBeforeHour"] as? Number)?.toLong(),
                    seenVersion = (m["seenVersion"] as? Number)?.toInt(),
                )
                if (DiagnosticsSchema.holdsRetired(text)) writeSaved()
            }
        }
        if (!saved.off && batchFile.exists()) {
            val text = try { batchFile.readText(Charsets.UTF_8) } catch (_: Exception) { null }
            val m = text?.let { try { Json.parse(it) as? Map<*, *> } catch (_: Exception) { null } }
            if (m != null) {
                val b64 = m["body"] as? String
                val bodyBytes = b64?.let { try { Base64.getDecoder().decode(it) } catch (_: Exception) { null } }
                val ids = (m["ids"] as? List<*>)?.filterIsInstance<String>()
                val from = (m["from"] as? List<*>)?.filterIsInstance<String>()
                val week = (m["week"] as? Number)?.toLong()
                val tag = m["tag"] as? String
                if (bodyBytes != null && ids != null && from != null && week != null && tag != null) {
                    if (DiagnosticsSchema.holdsRetired(String(bodyBytes, Charsets.UTF_8))) {
                        batchFile.delete()
                    } else {
                        val wasOut = m["out"] as? Boolean ?: false
                        val mayBeKept = (m["mayBeKept"] as? Boolean ?: false) || wasOut
                        prepared = Prepared(
                            body = bodyBytes,
                            ids = ids,
                            from = from,
                            week = week,
                            tag = tag,
                            mayBeKept = mayBeKept,
                            out = false,
                            refusedOnce = m["refusedOnce"] as? Boolean,
                        )
                    }
                }
            }
        }
    }

    private fun readQueue() {
        if (queueRead) return
        queueRead = true
        if (!env.enabled || saved.off) return
        if (linesFile.exists()) {
            val text = try { linesFile.readText(Charsets.UTF_8) } catch (_: Exception) { return }
            val loaded = text.split('\n').mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@mapNotNull null
                val m = try { Json.parse(trimmed) as? Map<*, *> } catch (_: Exception) { null } ?: return@mapNotNull null
                DiagnosticsEvent.fromStoredMap(m)
            }
            queue.clear()
            queue.addAll(if (loaded.size > CAPACITY) loaded.takeLast(CAPACITY) else loaded)
            if (DiagnosticsSchema.holdsRetired(text)) writeQueue()
        } else if (queueFile.exists()) {
            val text = try { queueFile.readText(Charsets.UTF_8) } catch (_: Exception) { return }
            val list = try { Json.parse(text) as? List<*> } catch (_: Exception) { null } ?: return
            val loaded = list.mapNotNull { (it as? Map<*, *>)?.let { m -> DiagnosticsEvent.fromStoredMap(m) } }
            queue.clear()
            queue.addAll(if (loaded.size > CAPACITY) loaded.takeLast(CAPACITY) else loaded)
            writeQueue()
        }
    }

    private fun ensureDir() {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun writeQueue() {
        ensureDir()
        val sb = StringBuilder()
        for (e in queue) {
            sb.append(Json.writeWire(e.toStoredMap())).append('\n')
        }
        try {
            AtomicWrite.write(linesFile, sb.toString().toByteArray(Charsets.UTF_8))
            queueFile.delete()
        } catch (_: Exception) {}
    }

    private fun appendQueue(e: DiagnosticsEvent) {
        if (!linesFile.exists()) return writeQueue()
        val lineBytes = (Json.writeWire(e.toStoredMap()) + "\n").toByteArray(Charsets.UTF_8)
        try {
            val needsNewline = RandomAccessFile(linesFile, "r").use { raf ->
                val len = raf.length()
                if (len == 0L) false else {
                    raf.seek(len - 1)
                    raf.read() != '\n'.code
                }
            }
            FileOutputStream(linesFile, true).use { out ->
                if (needsNewline) out.write('\n'.code)
                out.write(lineBytes)
            }
        } catch (_: Exception) {
            writeQueue()
        }
    }

    private fun removeQueueFiles() {
        queueFile.delete()
        linesFile.delete()
    }

    private fun writeBatch() {
        val p = prepared ?: return
        ensureDir()
        val m = LinkedHashMap<String, Any>()
        m["body"] = Base64.getEncoder().encodeToString(p.body)
        m["ids"] = p.ids
        m["from"] = p.from
        m["week"] = p.week
        m["tag"] = p.tag
        m["mayBeKept"] = p.mayBeKept
        m["out"] = p.out
        p.refusedOnce?.let { m["refusedOnce"] = it }
        try {
            AtomicWrite.write(batchFile, Json.writeWire(m).toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {}
    }

    private fun writeSaved() {
        ensureDir()
        val m = LinkedHashMap<String, Any>()
        m["off"] = saved.off
        m["seen"] = saved.seen
        saved.tag?.let { m["tag"] = it }
        saved.week?.let { m["week"] = it }
        saved.lastTryMs?.let { m["lastTryMs"] = it }
        saved.tookHour?.let { m["tookHour"] = it }
        saved.tookInHour?.let { m["tookInHour"] = it }
        saved.notBeforeHour?.let { m["notBeforeHour"] = it }
        saved.seenVersion?.let { m["seenVersion"] = it.toLong() }
        try {
            AtomicWrite.write(savedFile, Json.writeWire(m).toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {}
    }
}
