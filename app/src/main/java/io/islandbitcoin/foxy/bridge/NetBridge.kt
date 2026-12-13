package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.network.RouteHttp
import io.islandbitcoin.foxy.network.RouteRequest
import io.islandbitcoin.foxy.network.RouteUrl
import io.islandbitcoin.foxy.tor.Snapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What the P2 actions need from the rest of the app, passed in so the JVM
 * tests run them with a fake Tor, a fake route and a queue that answers.
 */
class NetEnvironment(
    /** Tor carries requests now. */
    val torRunning: () -> Boolean,
    /** Tor is up over a bridge (obfs4 or Snowflake): the price sources get longer. */
    val bridged: () -> Boolean,
    /** What the page is told: Route.snapshot. */
    val snapshot: () -> String,
    /** RESTART TOR (TorService.restart). */
    val restartTor: (String) -> Unit,
    /** The person's choice for this session (Route.unprotected). */
    val unprotected: () -> Boolean,
    val setUnprotected: (Boolean) -> Unit,
    /** Tor or the person's yes: a request would go somewhere (Route.available). */
    val available: () -> Boolean,
    val approvals: HostApprovals,
    val prompts: PromptQueue,
    /**
     * One request on the route as it is now (Route.start): how to call it off,
     * or null with nothing sent when there is no route.
     */
    val send: (RouteRequest, String, (RouteAnswer) -> Unit) -> (() -> Unit)?,
    /** A run on the main thread after `ms`. */
    val after: (Long, () -> Unit) -> Unit,
    /** Wall-clock seconds, for the chart's range. */
    val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    /**
     * A mint request's whole time, its one retry included (iOS's 60 s request
     * timeout, TorService.swift:1831-1832), counted from when it is sent, after
     * any host-approval alert: within the page's 65 s wait (foxy-wallet.js
     * `bridgeAsk('mintRequest', ..., 65000)`, counted from when the page asked)
     * only when that alert took under 5 s, as on iOS. Tests shorten it.
     */
    val mintRequestMs: Long = 60_000,
    /**
     * `torRebuild`: the page's count of askings unanswered since a return, and
     * whether money is out; `done` with the words of what Tor was asked
     * (Tor.silentAskings). With no Tor, the answer iOS gives with no control link.
     */
    val silentAskings: (count: Int, moneyOut: Boolean, done: (String) -> Unit) -> Unit = { _, _, done -> done("no control link") },
    /** Tor is on its way up (Tor.onItsWay): an .onion waits for it (TorReturn.onionWhenTorIsBack). */
    val torComing: () -> Boolean = { false },
    /** `then` once Tor is up, or after `ms` (Tor.whenUp). */
    val whenTorUp: (ms: Long, then: () -> Unit) -> Unit = { _, then -> then() },
    /** A mint quote's NUT-17 sockets (instant pay, [MintPushBridge]): Tor's on the phone, stand-ins in the tests. */
    val mintPushes: io.islandbitcoin.foxy.network.MintPushes = io.islandbitcoin.foxy.network.MintPushes.shared,
) {
    companion object {
        private val timers = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "foxy-net-timer").apply { isDaemon = true }
        }

        /**
         * No Tor and no route: the no-Tor snapshot, every request refused before
         * anything is sent, no dialog to ask in (a no). What a host with nothing
         * wired answers; the JVM tests start from it.
         */
        fun noRoute(prompts: PromptQueue = PromptQueue { _, _ -> null }): NetEnvironment = NetEnvironment(
            torRunning = { false },
            bridged = { false },
            snapshot = { Snapshot.noTor() },
            restartTor = {},
            unprotected = { false },
            setUnprotected = {},
            available = { false },
            approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts),
            prompts = prompts,
            send = { _, _, _ -> null },
            after = { ms, r -> timers.schedule(r, ms, java.util.concurrent.TimeUnit.MILLISECONDS) },
        )
    }
}

/**
 * The seven P2 actions (docs/BRIDGE.md, phase P2): `privacy`, `torRetry`,
 * `unprotected`, `mintRequest`, `price`, `candles`, `hostsKnown`. Ports of
 * Foxy/Bridge/FoxyBridge.swift's handlers, with its rules:
 *
 * - `mintRequest`, in this order: the URL parses; [Route.urlProblem]; GET or
 *   POST; [Route.available] or the refusal; [HostApprovals] (an unknown host is
 *   asked about in a native dialog first); then sent on the circuit the page
 *   labelled. Only `content-type` and `accept` are passed. A request whose
 *   SOCKS handshake failed (no byte of it left) is sent once more after 0.4 s;
 *   nothing else is, so a POST whose bytes left is never sent twice.
 * - a swap, melt, mint or restore POST is counted in [moneyInFlight] until it
 *   is answered, so putting Foxy away waits for it.
 *
 * And Build 26's two network doors, served from P3 ([P3_ACTIONS]): `torRebuild`
 * (the page's unanswered askings since a return, handed to Tor) and `httpsPost`
 * (a payment posted to a website, Tor only).
 *
 * Every handler is called on the main thread (the message listener's) and
 * answers through `resolve`, from any thread.
 */
class NetBridge(
    private val env: NetEnvironment,
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
) {
    companion object {
        val ACTIONS = setOf("privacy", "torRetry", "unprotected", "mintRequest", "price", "candles", "hostsKnown")

        /**
         * Build 26's network doors, served from P3 (docs/BRIDGE.md): `torRebuild`,
         * new circuits when the ones Tor has carry nothing after a return, and
         * `httpsPost`, a payment posted to the https address a payment request names.
         */
        val P3_ACTIONS = setOf("torRebuild", "httpsPost", "mintStop")

        /** The most `silent` a page may count (FoxyBridge.swift `handleTorRebuild`). */
        const val MOST_SILENT = 1_000

        /** `httpsPost`: the longest address taken, and the post's own time, 3 to 60 s (FoxyBridge+Delivery.swift:341-410). */
        const val LONGEST_ADDRESS = 2_048
        const val POST_LEAST_MS: Long = 3_000
        const val POST_MOST_MS: Long = 60_000
        /** The largest payment posted: the onion inbox's cap, as iOS's `OnionInbox.largestPayment`. */
        const val LARGEST_PAYMENT = 256 * 1024

        const val NOT_HTTPS = "That is not an https address."
        const val NOT_PAYABLE = "That is not an address Foxy will pay to."
        const val TOO_LARGE_TO_SEND = "That payment is too large to send."
        const val MAY_HAVE_REACHED = "The payment may have reached them; Foxy is checking."
        const val NOT_REACHED = "Their address could not be reached over Tor."

        /**
         * The https address a payment request names, as iOS takes it: https only
         * (written so, as iOS's parser keeps the scheme as written), at most
         * 2048 characters, nothing a URL may not hold, a host, no user, password
         * or fragment, and never an .onion ("x.onion." too), which is
         * `onionPost`'s. Null when it is none of those.
         */
        fun httpsAddress(raw: Any?): RouteUrl? {
            val text = raw as? String ?: return null
            if (text.length > LONGEST_ADDRESS || !text.startsWith("https://")) return null
            if (text.any { it <= ' ' || it.code >= 0x7f }) return null
            val url = Route.parse(text) ?: return null
            if (url.scheme != "https" || url.host.isEmpty()) return null
            if (url.host.lowercase().trim('.').endsWith(".onion")) return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null || '@' in text.substringAfter("://").substringBefore('/')) return null
            return url
        }

        /** The page's `timeout` in ms, as the post's own time: clamped to 3..60 s, 60 s when none (FoxyBridge+Delivery.swift:370-371). */
        fun postTimeoutMs(raw: Any?): Long {
            val ms = (raw as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
            if (ms <= 0) return POST_MOST_MS
            return ms.toLong().coerceIn(POST_LEAST_MS, POST_MOST_MS)
        }

        /** `silent` as iOS reads it (`as? Int`): a whole number, clamped to 0..1000; anything else 0. */
        fun silentCount(raw: Any?): Int {
            val d = (raw as? Number)?.toDouble() ?: return 0
            if (!d.isFinite() || d != Math.floor(d)) return 0
            return d.coerceIn(0.0, MOST_SILENT.toDouble()).toInt()
        }

        const val NOT_A_REQUEST = "That is not a request Foxy will send."
        const val RETRY_AFTER_MS = 400L

        /**
         * A retry with less time than this left is not sent: a handshake that
         * waited out the request's time for Tor is answered, not asked again
         * on a circuit that would have no time to be built (ENG-655).
         */
        const val LEAST_RETRY_MS = 5_000L

        /**
         * An HTTP `Date` header (RFC 9110 IMF-fixdate, "Sun, 06 Nov 1994 08:49:37 GMT") as unix seconds, or null: none,
         * empty, longer than 64 characters, not that form, or not after 1970 (iOS FoxyBridge.httpDate).
         */
        fun httpDate(value: String?): Long? {
            if (value.isNullOrEmpty() || value.length > 64) return null
            val parsed = try {
                java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            } catch (e: java.time.format.DateTimeParseException) {
                return null
            }
            val s = parsed.toEpochSecond()
            return if (s > 0) s else null
        }

        /** The methods a mint, a lightning-address server or an LNURL callback is asked with (FoxyBridge.swift:950-953). */
        fun mintMethod(body: Map<String, Any?>): String? {
            val method = ((body["method"] as? String) ?: "GET").uppercase()
            return if (method == "GET" || method == "POST") method else null
        }

        /** A swap, a melt, a mint of new pieces or a restore: money that is waited for (FoxyBridge.swift:1505-1510). */
        fun movesMoney(method: String, path: String): Boolean {
            if (method != "POST") return false
            if (path.contains("/quote") || path.endsWith("/checkstate")) return false
            return path.endsWith("/v1/swap") || path.endsWith("/v1/restore") || path.contains("/v1/melt/") || path.contains("/v1/mint/")
        }

        /** The page's headers, only `content-type` and `accept` (FoxyBridge.swift:1418-1423), and JSON for a body with no type. */
        fun passedHeaders(given: Any?, hasBody: Boolean): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            (given as? Map<*, *>)?.forEach { (k, v) ->
                // only printable ASCII and tab, as the HTTP client takes a header value: a control or non-ASCII character threw on the main
                // thread and ended Foxy (audit 2026-11-23)
                if (k is String && v is String && k.lowercase() in setOf("content-type", "accept") && v.all { it == '\t' || it in ' '..'~' }) out[k] = v
            }
            if (hasBody && out.keys.none { it.lowercase() == "content-type" }) out["Content-Type"] = "application/json"
            return out
        }

        const val MEMPOOL_ONION = "mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion"

        /**
         * One circuit label for the price's onion, made as the app starts, and
         * one for every request the page did not label (iOS's unlabelled
         * session): within a run the asks ride circuits already built, never a
         * mint's.
         */
        val PRICE_CIRCUIT: String = MintCircuit.label(null)
        val SHARED_CIRCUIT: String = MintCircuit.label(null)

        /** Six operators, in order (FoxyBridge.swift:601-650): mempool's onion leads, Kraken follows, Coinbase is last. */
        val PRICE_SOURCES: List<Pair<String, (Any?) -> Double?>> = listOf(
            "http://$MEMPOOL_ONION/api/v1/prices" to { j -> ((j as? Map<*, *>)?.get("USD") as? Double) },
            "https://api.kraken.com/0/public/Ticker?pair=XBTUSD" to { j ->
                val r = (j as? Map<*, *>)?.get("result") as? Map<*, *>
                val pair = r?.values?.firstOrNull() as? Map<*, *>
                ((pair?.get("c") as? List<*>)?.firstOrNull() as? String)?.toDoubleOrNull()
            },
            "https://www.bitstamp.net/api/v2/ticker/btcusd/" to { j -> ((j as? Map<*, *>)?.get("last") as? String)?.toDoubleOrNull() },
            "https://blockchain.info/ticker" to { j -> (((j as? Map<*, *>)?.get("USD") as? Map<*, *>)?.get("last") as? Double) },
            "https://api.gemini.com/v1/pubticker/btcusd" to { j -> ((j as? Map<*, *>)?.get("last") as? String)?.toDoubleOrNull() },
            "https://api.coinbase.com/v2/prices/BTC-USD/spot" to { j ->
                (((j as? Map<*, *>)?.get("data") as? Map<*, *>)?.get("amount") as? String)?.toDoubleOrNull()
            },
        )

        /** A price as iOS's String(Double) writes it: "65000.5", "65000.0". */
        fun priceText(p: Double): String = if (p < 1e7) p.toString() else java.math.BigDecimal(p).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()

        /** Kraken's intervals, chosen so the range fits 720 candles (FoxyBridge.swift:696-748). */
        fun candleInterval(g: Int, span: Int): Int {
            val allowed = listOf(1, 5, 15, 30, 60, 240, 1440, 10080, 21600)
            var interval = allowed.firstOrNull { it >= maxOf(1, g / 60) } ?: 21600
            while (span / (interval * 60) > 720) interval = allowed.firstOrNull { it > interval } ?: break
            return interval
        }

        /** [[t, close], …], oldest first, from Kraken's OHLC answer; null when it is not one. */
        fun candleRows(text: String): List<Pair<Double, Double>>? {
            val json = try {
                Json.parse(text) as? Map<*, *>
            } catch (e: Json.Malformed) {
                null
            } ?: return null
            val result = json["result"] as? Map<*, *> ?: return null
            // the pair's key varies (XXBTZUSD), so the first array value
            val series = result.values.firstOrNull { it is List<*> } as? List<*> ?: emptyList<Any?>()
            return series.mapNotNull { row ->
                val r = row as? List<*> ?: return@mapNotNull null
                if (r.size <= 4) return@mapNotNull null
                val t = r[0] as? Double
                val c = when (val v = r[4]) {
                    is String -> v.toDoubleOrNull()
                    is Double -> v
                    else -> null
                }
                // a NaN or infinite candle is left out, so the chart's JSON can be written (PriceRules, iOS 2a76e127)
                PriceRules.candle(t, c)
            }
        }

        fun candleJson(rows: List<Pair<Double, Double>>): String =
            rows.joinToString(",", "[", "]") { (t, c) -> "[${number(t)},${number(c)}]" }

        private fun number(d: Double): String =
            if (d == Math.floor(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()
    }

    /** The requests that move money and are not yet answered, by id: putting Foxy away waits for them. */
    val moneyInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** GETs still out, by the page's request id: their circuit, host and how to stop them (FoxyBridge.swift `stoppable`).
     *  Only GETs: nothing that moves money is ever on it. Let go as each is answered. */
    private val stoppable = ConcurrentHashMap<String, Triple<String, String, () -> Unit>>()
    /** Questions [mintStop] answered: what their own late answer, or a retry waiting its turn, must not say again. */
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private var confirming = false

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "privacy" -> resolve(id, env.snapshot(), null)
            "torRetry" -> {
                env.restartTor("the person asked")
                resolve(id, env.snapshot(), null)
            }
            "unprotected" -> unprotected(id, body)
            "hostsKnown" -> {
                val hosts = (body["hosts"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                env.approvals.carryOver(hosts)
                resolve(id, "ok", null)
            }
            "mintRequest" -> mintRequest(id, body)
            "torRebuild" -> env.silentAskings(silentCount(body["silent"]), moneyInFlight.isNotEmpty()) { words -> resolve(id, words, null) }
            "httpsPost" -> httpsPost(id, body)
            "mintStop" -> mintStop(id, body)
            "price" -> price(id, body)
            "candles" -> candles(id, body)
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    /** What has been said to the page: the _privacy push, through the one evaluate path. */
    fun pushPrivacy() {
        // (Build 34) not during SOMETHING NEW's background look, whatever reports the change (review M4): the run's end tells it
        if (io.islandbitcoin.foxy.notify.SomethingNewWake.quietPage) return
        val js = "window.FoxyWallet && window.FoxyWallet._privacy && window.FoxyWallet._privacy(${env.snapshot()})"
        host.post { host.evaluate(js) }
    }

    /** Whether the page up now has taken the route from [tellPageTheRoute], and which page that is. Main thread. */
    private var routeTold = false
    private var routePage = 0

    /**
     * The route as it is now, to a page that may have started after it last
     * changed (FoxyBridge.swift `tellPageTheRoute`). A push goes only on a
     * change, and a page that starts after Tor is up hears none. Every page
     * says "covered" once it has something on screen, and again for every
     * screen it draws, so this goes on those until the page has taken it (its
     * wallet was there to apply it), and then never again for that page.
     */
    fun tellPageTheRoute() {
        host.post {
            // (Build 34) not during SOMETHING NEW's background look (review M4): the run's end tells it (`routeToPageAfterRun`)
            if (routeTold || io.islandbitcoin.foxy.notify.SomethingNewWake.quietPage) return@post
            val page = routePage
            val js = "!!(window.FoxyWallet && window.FoxyWallet._privacy && (window.FoxyWallet._privacy(${env.snapshot()}), true))"
            host.read(js) { taken -> if (taken == "true" && page == routePage) routeTold = true }
        }
    }

    /** A new page, or the page loading again: it has not been given the route yet. Main thread. */
    fun pageStarted() {
        routePage++
        routeTold = false
    }

    // MARK: CONTINUE WITHOUT TOR

    /** Turning it on needs a yes in a native dialog; off needs nothing; ignored while Tor runs (FoxyBridge.swift:878-902). */
    private fun unprotected(id: String, body: Map<String, Any?>) {
        val on = body["on"] as? Boolean ?: false
        if (!on) {
            env.setUnprotected(false)
            pushPrivacy()
            return resolve(id, env.snapshot(), null)
        }
        if (env.torRunning()) return resolve(id, env.snapshot(), null)
        confirmUnprotected { yes ->
            env.setUnprotected(yes && !env.torRunning())
            Log.line("[foxy] unprotected: ${env.unprotected()} ${if (yes) "(confirmed in the dialog)" else "(declined)"}")
            pushPrivacy()
            resolve(id, env.snapshot(), null)
        }
    }

    private fun confirmUnprotected(done: (Boolean) -> Unit) {
        if (confirming) return done(false)
        confirming = true
        env.prompts.ask(
            Prompt(
                title = FoxyLang.string(R.string.tor_unprotected_title, "Continue without Tor?"),
                message = FoxyLang.string(
                    R.string.tor_unprotected_message,
                    "The mint, and anyone you pay, will see this phone's IP address. Foxy keeps trying Tor and switches to it as soon as it connects.",
                ),
                no = FoxyLang.string(R.string.tor_unprotected_no, "Stay protected"),
                yes = FoxyLang.string(R.string.tor_unprotected_yes, "Continue without Tor"),
                destructive = true,
            ),
        ) { yes ->
            confirming = false
            done(yes)
        }
    }

    // MARK: mintRequest

    private fun mintRequest(id: String, body: Map<String, Any?>) {
        val url = (body["url"] as? String)?.let { Route.parse(it) } ?: return resolve(id, null, Route.NOT_A_MINT)
        // an .onion refused only because Tor was not up that moment, while Tor is on its way up, is checked
        // once more when Tor is up, or after ten seconds (TorReturn.onionWhenTorIsBack, FoxyBridge.swift:1000-1004)
        io.islandbitcoin.foxy.tor.TorReturn.onionWhenTorIsBack(
            problem = { Route.urlProblem(url, env.torRunning()) },
            needsTor = Route.ONION_NEEDS_TOR,
            torComing = env.torComing,
            wait = { then ->
                Log.line("[foxy] mint request to ${url.host} waits for Tor, on its way back, before it is asked")
                env.whenTorUp(io.islandbitcoin.foxy.tor.TorReturn.ONION_WAITS_FOR_TOR_MS, then)
            },
        ) { problem ->
            if (problem != null) resolve(id, null, problem) else mintRequestChecked(id, body, url)
        }
    }

    private fun mintRequestChecked(id: String, body: Map<String, Any?>, url: RouteUrl) {
        val method = mintMethod(body) ?: return resolve(id, null, NOT_A_REQUEST)
        if (!env.available()) return resolve(id, null, Route.REFUSAL)
        val host = url.host
        if (!env.approvals.isApproved(host)) {
            env.approvals.ask(host) { allowed ->
                if (allowed) send(id, body, url, method) else resolve(id, null, "You did not allow Foxy to contact ${HostApprovals.normal(host)}.")
            }
            return
        }
        send(id, body, url, method)
    }

    private fun send(id: String, body: Map<String, Any?>, url: RouteUrl, method: String) {
        val payload = (body["body"] as? String)?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
        val headers = passedHeaders(body["headers"], payload != null)
        if (movesMoney(method, url.encodedPath)) moneyInFlight.add(id)
        val circuit = MintCircuit.label(body["circuit"])
        // a label the page gave is a job's, and stays the job's on a retry; one made here is nobody's (REL-CONN-54)
        val job = (body["circuit"] as? String) == circuit
        // the retry shares this time rather than starting its own: answered within it however it went,
        // counted from here, after any host approval (the page's own wait started before the alert)
        val endsBy = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(env.mintRequestMs)
        val request = RouteRequest(url, method, headers, if (method == "POST") payload else null, timeoutMs = env.mintRequestMs, endsBy = endsBy)
        // the page asks for the mint's clock (`clock`, Build 31): its `Date` goes back after the status, as unix seconds
        attempt(id, request, circuit, triesLeft = 1, firstDialled = 0, job = job, clock = body["clock"] == true)
    }

    /**
     * `firstDialled`: the SOCKS port the first try's failed handshake used, 0 on the first try. `job`: the circuit is the
     * page's own label (a job's), kept on a retry; a label made here for a request that came with none is made again for
     * the retry, so it does not ride the circuit Tor just could not open a stream on (FoxyBridge.swift `retryCircuit`,
     * neon audit REL-CONN-54). `clock`: the answer's first line carries the mint's `Date` as unix seconds ([httpDate]).
     */
    private fun attempt(id: String, request: RouteRequest, circuit: String, triesLeft: Int, firstDialled: Int, job: Boolean = true, clock: Boolean = false) {
        // a retry that waited past a mintStop: answered already, so nothing goes
        if (stopped.remove(id)) return
        val host = request.url.host
        val call = env.send(request, circuit) { answer ->
            if (stopped.remove(id)) return@send
            stoppable.remove(id)
            when (answer) {
                is RouteAnswer.Done -> {
                    /* The mint's clock where the page asked for it: "<status> <unix seconds>" on the first line, from the
                     * answer's own `Date` header (the printed-QR payer's dates go by the mint's time, never the phone's
                     * alone: card33-qr SPEC.md 2.2, 3.1); the plain status where it has none or it does not read. */
                    val date = if (clock) httpDate(answer.date) else null
                    resolve(id, "${answer.status}" + (date?.let { " $it" } ?: "") + "\n" + answer.text, null)
                }
                RouteAnswer.TooLarge -> resolve(id, null, "The answer from $host was too large.")
                is RouteAnswer.Failed -> {
                    val left = TimeUnit.NANOSECONDS.toMillis(request.endsBy - System.nanoTime()) - RETRY_AFTER_MS
                    if (answer.beforeRequest && triesLeft > 0 && left >= LEAST_RETRY_MS) {
                        Log.line("[foxy] mint request to $host never left (Tor's SOCKS handshake failed: ${answer.error.message}); asking again")
                        val again = if (job) circuit else MintCircuit.label(null)
                        env.after(RETRY_AFTER_MS) { attempt(id, request, again, triesLeft - 1, answer.dialled, job, clock) }
                        return@send
                    }
                    Log.line("[foxy] mint request to $host failed: ${answer.error.javaClass.simpleName} (${answer.error.message})")
                    // Tor answered the stream with a refusal of its own (host unreachable, an onion not found):
                    // that names a real thing, as iOS's onion path names it; anything else before the request
                    // is Tor's listener moving under it when the retry dialled another port, and Tor not
                    // being there when it dialled the same one
                    val code = RouteHttp.torRefusal(answer.error)
                    val moved = RouteHttp.portMoved(firstDialled, answer.dialled)
                    val words = RouteHttp.failureWords(answer.error, answer.beforeRequest, portMoved = moved)
                    resolve(id, null, when {
                        code != null -> "$host could not be asked over Tor: $code"
                        host.endsWith(".onion") && !answer.beforeRequest -> "$host could not be asked over Tor: $words"
                        else -> words
                    })
                }
            }
        }
        if (call == null) resolve(id, null, Route.REFUSAL)
        else if (request.method == "GET") stoppable[id] = Triple(circuit, host, call)
    }

    /**
     * {circuit}: stop the GETs still out on one circuit, the label the page gave `mintRequest` (a card clock's source
     * beaten by another or past its time, the page's `headerStop`; FoxyBridge.swift `handleMintStop`, iOS Build 29). Each
     * stopped one is answered as stopped, which the page no longer waits for; a POST is never on the list, so nothing
     * that moves money is stopped this way. Answers how many were stopped.
     */
    private fun mintStop(id: String, body: Map<String, Any?>) {
        val raw = body["circuit"] as? String
        if (raw == null || MintCircuit.label(raw) != raw) return resolve(id, null, "That is not a circuit.")
        val taken = stoppable.keys.toList().mapNotNull { q ->
            val one = stoppable[q]?.takeIf { it.first == raw } ?: return@mapNotNull null
            if (stoppable.remove(q, one)) q to one else null
        }
        for ((q, one) in taken) {
            stopped.add(q)
            one.third()
            Log.line("[foxy] mint request to ${one.second} stopped")
            resolve(q, null, "${one.second} was not waited for: it was stopped.")
        }
        resolve(id, "${taken.size}", null)
    }

    // MARK: httpsPost

    /**
     * {url, body, timeout}: a payment posted to the web address a payment request
     * names (NUT-18 `post` with an https address); "status\nbody" from their
     * server, or an error the page shows as it is (FoxyBridge+Delivery.swift
     * `handleHttpsPost`, 341-410).
     *
     * Through Tor as a mint is reached, on a circuit of its own (a fresh label,
     * so their server and the mint never share one), the generic headers, no
     * cookies, no cache. Tor only on Android: never the open connection, even
     * with CONTINUE WITHOUT TOR on, as onionPost and nostrSend. Sent once: no
     * retry, not even of a failed SOCKS handshake. Never redirected: a 3xx is
     * the answer itself, and the page counts only a 2xx on the address asked
     * as taken; should an answer come from another place, "redirected N".
     */
    private fun httpsPost(id: String, body: Map<String, Any?>) {
        val url = httpsAddress(body["url"]) ?: return resolve(id, null, NOT_HTTPS)
        // the checks every mint address meets: no LAN name, no IP literal, no localhost
        if (Route.hostProblem(url.host, torRunning = true) != null) return resolve(id, null, NOT_PAYABLE)
        val payment = ((body["body"] as? String) ?: "").toByteArray(Charsets.UTF_8)
        if (payment.isEmpty() || payment.size > LARGEST_PAYMENT) return resolve(id, null, TOO_LARGE_TO_SEND)
        val host = url.host
        // Tor or nowhere: the route would take the open connection when the person chose it, and this never does
        if (!env.torRunning()) return resolve(id, null, Route.REFUSAL)
        /* A website Foxy has not contacted is asked about first, in a native dialog (HostApprovals), as a mint is in
         * `mintRequest`: a script that ran in the page cannot answer it (DeliveryRules, iOS ecc4d0c3, red team 2026-11-22 NET-H2). */
        DeliveryRules.askBeforePosting(
            host, HostApprovals.normal(host), env.approvals::isApproved, env.approvals::ask,
            send = { postPayment(id, body, url, payment) },
            refuse = { words -> resolve(id, null, words) },
        )
    }

    /** The post itself, once the website is one Foxy may contact ([httpsPost]). */
    private fun postPayment(id: String, body: Map<String, Any?>, url: RouteUrl, payment: ByteArray) {
        val host = url.host
        // checked again after any dialog: Tor may have gone while it was up
        if (!env.torRunning()) return resolve(id, null, Route.REFUSAL)
        val request = RouteRequest(
            url, "POST", mapOf("Content-Type" to "application/json"), payment,
            timeoutMs = postTimeoutMs(body["timeout"]), followRedirects = false, torOnly = true,
        )
        val began = System.nanoTime()
        val call = env.send(request, MintCircuit.label(null)) { answer ->
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            when (answer) {
                RouteAnswer.TooLarge -> resolve(id, null, "The answer from $host was too large.")
                is RouteAnswer.Failed -> {
                    Log.line("[foxy] net: POST $host · $ms ms · ${answer.error.javaClass.simpleName}")
                    resolve(id, null, if (mayHaveReached(answer)) MAY_HAVE_REACHED else NOT_REACHED)
                }
                is RouteAnswer.Done -> {
                    if (place(answer.url) != place(url)) {
                        Log.line("[foxy] net: POST $host · $ms ms · ${answer.status}, redirected: not taken")
                        resolve(id, "redirected ${answer.status}\n" + answer.text, null)
                    } else {
                        Log.line("[foxy] net: POST $host · $ms ms · ${answer.status}")
                        resolve(id, "${answer.status}\n" + answer.text, null)
                    }
                }
            }
        }
        // no route, or Foxy being put away: nothing left
        if (call == null) resolve(id, null, Route.REFUSAL)
    }

    /** The address as asked and as answered: host, path, query (FoxyBridge+Delivery.swift:400). */
    private fun place(u: RouteUrl): String = "${u.host.lowercase()}|${u.encodedPath.ifEmpty { "/" }}|${u.encodedQuery ?: ""}"

    /**
     * Sent, perhaps, with the answer never come: a time out, or the connection
     * lost after Tor's handshake, when bytes of the post may have left (iOS:
     * NSURLErrorTimedOut, NSURLErrorNetworkConnectionLost). The token's claim
     * watch decides. Nothing left: Tor's handshake failed (no byte of the post
     * went), no such host, a TLS failure (before the body), or called off.
     */
    private fun mayHaveReached(answer: RouteAnswer.Failed): Boolean {
        val e = answer.error
        if (answer.beforeRequest) return false
        if (RouteHttp.timedOut(e)) return true
        if (e is java.net.UnknownHostException || e is javax.net.ssl.SSLException || e.message == "Canceled") return false
        return true
    }

    // MARK: price and candles

    private fun price(id: String, body: Map<String, Any?>) {
        if (!env.available()) return resolve(id, "", Route.REFUSAL)
        val bridged = env.bridged()
        /* (iOS Build 34) One source by name, for the one price at Forge (iOS build/wallet/98b-one-price.js): Flash's, the
         * price Forge uses, and the two it is checked against, mempool's onion and Kraken, each asked on its own so the page
         * can weigh them. A `source` that is not text is no source, and the walk answers, as iOS's `as? String` reads it. */
        (body["source"] as? String)?.let { return priceOne(id, it, bridged) }
        val agree = body["agree"] as? Boolean ?: false
        PriceWalk(
            sources = PRICE_SOURCES, together = 2,
            perSourceMs = if (bridged) 20_000 else 4_000, onionMs = if (bridged) 25_000 else 10_000,
            agree = agree, env = env, host = host,
        ) { price, error ->
            resolve(id, price?.let { priceText(it) } ?: "", if (price == null) error else null)
        }.start(limitMs = if (agree) (if (bridged) 45_000 else 25_000) else (if (bridged) 30_000 else 12_000))
    }

    /**
     * (iOS Build 34, FoxyBridge.swift `priceOne`) One price source: "flash" (Flash's public GraphQL, POST, its answer read by
     * [PriceRules.flash] and handed to the page as "<dollars a bitcoin> <Flash's time in seconds>"), or "mempool" or "kraken"
     * (the walk's first two, one at a time, its figure as the walk gives it). Any other name is refused. Flash's request is always the same bytes: no login, no cookie (Route's client keeps none), no
     * header but its Content-Type and the generic User-Agent and Accept-Language Route adds to every request (the same for every Foxy); no redirect is followed (its answer comes from the host asked, and a POST is never turned
     * into a GET); over Tor whenever Tor is up, and on the open connection only once the person chose CONTINUE WITHOUT TOR
     * for this session (Route.unprotected; keeper 2026-12-11, as iOS's Route.start does), never while Tor is merely not up
     * yet; on the circuit every request the page did not label shares ([SHARED_CIRCUIT], iOS's unlabelled session, which is
     * what iOS's Route.start with no circuit rides), so it costs no circuit of its own.
     */
    private fun priceOne(id: String, source: String, bridged: Boolean) {
        when (source) {
            "mempool", "kraken" -> PriceWalk(
                sources = listOf(PRICE_SOURCES[if (source == "mempool") 0 else 1]), together = 1,
                perSourceMs = if (bridged) 20_000 else 8_000, onionMs = if (bridged) 25_000 else 10_000,
                agree = false, env = env, host = host,
            ) { price, error ->
                resolve(id, price?.let { priceText(it) } ?: "", if (price == null) error else null)
            }.start(limitMs = if (bridged) 26_000 else 11_000)
            "flash" -> {
                // Tor, or the open connection the person chose (Route.start picks Tor whenever it runs); else nowhere
                if (!env.available()) return resolve(id, "", Route.REFUSAL)
                val began = System.nanoTime()
                val request = RouteRequest(
                    Route.parse(PriceRules.FLASH_URL)!!, "POST", mapOf("Content-Type" to "application/json"),
                    PriceRules.FLASH_QUERY.toByteArray(Charsets.UTF_8), timeoutMs = if (bridged) 25_000 else 10_000,
                    followRedirects = false,
                )
                val call = env.send(request, SHARED_CIRCUIT) { answer ->
                    host.post {
                        when (answer) {
                            is RouteAnswer.Failed -> {
                                Log.line("[foxy] price source failed: flash (${answer.error.javaClass.simpleName})")
                                resolve(id, "", "Flash's price did not answer.")
                            }
                            RouteAnswer.TooLarge -> {
                                Log.line("[foxy] price source failed: flash answered too much")
                                resolve(id, "", "Flash's price was not usable.")
                            }
                            is RouteAnswer.Done -> {
                                val got = if (answer.status == 200) {
                                    try {
                                        PriceRules.flash(Json.parse(answer.text))
                                    } catch (e: Json.Malformed) {
                                        null
                                    }
                                } else null
                                if (got == null) {
                                    Log.line("[foxy] price source failed: flash answered ${answer.status}, not a usable price")
                                    resolve(id, "", "Flash's price was not usable.")
                                } else {
                                    Log.line("[foxy] price ${got.first} from flash in ${(System.nanoTime() - began) / 100_000_000 / 10.0}s")
                                    resolve(id, PriceRules.flashText(got.first, got.second), null)
                                }
                            }
                        }
                    }
                }
                if (call == null) resolve(id, "", Route.REFUSAL)
            }
            else -> resolve(id, "", "No such price source.")
        }
    }

    private fun candles(id: String, body: Map<String, Any?>) {
        if (!env.available()) return resolve(id, "", Route.REFUSAL)
        // within what the chart offers: a number from the page must not overflow the arithmetic
        val want = ((body["g"] as? Double)?.takeIf { it.isFinite() }?.toLong() ?: 3600L).coerceIn(60, 86_400).toInt()
        val span = ((body["span"] as? Double)?.takeIf { it.isFinite() }?.toLong() ?: 86_400L).coerceIn(3_600, 1_461L * 86_400).toInt()
        val interval = candleInterval(want, span)
        val since = env.nowSeconds() - span
        val url = Route.parse("https://api.kraken.com/0/public/OHLC?pair=XBTUSD&interval=$interval&since=$since")!!
        val call = env.send(RouteRequest(url, timeoutMs = 12_000), SHARED_CIRCUIT) { answer ->
            when (answer) {
                is RouteAnswer.Failed -> resolve(id, "", RouteHttp.failureWords(answer.error, false))
                RouteAnswer.TooLarge -> resolve(id, "", "unreadable candles")
                is RouteAnswer.Done -> {
                    val rows = candleRows(answer.text) ?: return@send resolve(id, "", "unreadable candles")
                    Log.line("[foxy] candles: ${rows.size} at $interval min")
                    resolve(id, candleJson(rows), null)
                }
            }
        }
        if (call == null) resolve(id, "", Route.REFUSAL)
    }
}

/**
 * One `price` request (FoxyBridge.swift:1525-1680): the sources in order, two
 * at a time, each started on the route as it is at that moment, the first
 * usable answer winning; with `agree`, two within 2% of each other. Main thread.
 */
class PriceWalk(
    private val sources: List<Pair<String, (Any?) -> Double?>>,
    together: Int,
    private val perSourceMs: Long,
    private val onionMs: Long,
    private val agree: Boolean,
    private val env: NetEnvironment,
    private val host: PageHost,
    private val finish: (Double?, String) -> Unit,
) {
    private val together = maxOf(1, together)
    private val answers = mutableListOf<Double>()
    /** How to call off each source still asking. */
    private val running = HashMap<Int, () -> Unit>()
    private var next = 0
    private var over = false
    /** A source Route would not send (no Tor for it). */
    private var refused = false

    private val nothing: String
        get() = if (agree && answers.isNotEmpty()) "the price sources did not agree" else "no price source answered"

    fun start(limitMs: Long) {
        env.after(limitMs) { end(null, nothing) }
        fill()
    }

    private fun fill() {
        while (!over && running.size < together && next < sources.size) {
            val i = next
            next += 1
            val url = Route.parse(sources[i].first) ?: continue
            val onion = url.host.endsWith(".onion")
            val circuit = if (onion) NetBridge.PRICE_CIRCUIT else NetBridge.SHARED_CIRCUIT
            // (iOS d149cb04, 9ada0268) no redirect followed, as Flash's ask follows none: a price comes from the host asked
            val call = env.send(RouteRequest(url, timeoutMs = if (onion) onionMs else perSourceMs, followRedirects = false), circuit) { answer ->
                host.post { answered(i, answer) }
            }
            /* a source Route refuses (an .onion with Tor off, in "continue without Tor") is skipped, not the end of the
             * walk: the clear sources after it still answer (neon audit 2026-11-25, FOXY-MED-87, REL-CONN-10) */
            if (call == null) {
                refused = true
                continue
            }
            running[i] = call
        }
        // every source refused and none answered: Route's own words, as before
        if (!over && running.isEmpty()) end(null, if (refused && answers.isEmpty()) Route.REFUSAL else nothing)
    }

    private fun answered(i: Int, answer: RouteAnswer) {
        running.remove(i)
        if (over) return
        val text = (answer as? RouteAnswer.Done)?.takeIf { it.status == 200 }?.text
        if (answer is RouteAnswer.Failed) Log.line("[foxy] price source failed: ${sources[i].first.substringBefore('?')} (${answer.error.javaClass.simpleName})")
        val price = text?.let {
            try {
                sources[i].second(Json.parse(it))
            } catch (e: Json.Malformed) {
                null
            }
        }
        // finite and in the page's range, or the source is taken as not having answered (PriceRules, iOS 2a76e127)
        if (price != null && PriceRules.usable(price)) {
            Log.line("[foxy] price $price from ${sources[i].first.substringBefore('?')}")
            if (!agree) return end(price, "")
            val other = answers.firstOrNull { Math.abs(it - price) / minOf(it, price) <= 0.02 }
            if (other != null) {
                Log.line("[foxy] price: two sources agree")
                return end((other + price) / 2, "")
            }
            answers.add(price)
        }
        fill()
    }

    private fun end(price: Double?, error: String) {
        if (over) return
        over = true
        if (price == null) Log.line("[foxy] price: none answered, $error")
        val others = running.values.toList()
        running.clear()
        others.forEach { it() }
        finish(price, error)
    }
}
