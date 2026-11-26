package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteSocket

/** How a relay socket is opened: [RouteSocket.start] on the phone, a stand-in relay in the tests. */
typealias RelayConnect = (url: String, circuit: String, listener: RelayListener) -> RelaySocket?

/**
 * Handing a Cashu payment to a wallet that asked for it over Nostr (NUT-18;
 * Foxy/Nostr/NostrDelivery.swift at 8df0bb1).
 *
 * The payment is wrapped for the receiver ([NostrEvent.giftWrapped]) and
 * published to the relays their request names, each over Tor on a circuit of
 * its own (a fresh [MintCircuit] label per relay). What a relay sees is an
 * encrypted message addressed to the receiver's key, signed by a key made for
 * this payment and thrown away after. It never learns who sent it, what it
 * holds, or where this phone is.
 *
 * `done` once, on the main thread (through `main`), once [QUORUM] relays have
 * taken it, or one has and the rest have answered or [GRACE_AFTER_FIRST_MS] has
 * passed ([verdict]), or every relay has refused or timed out.
 */
class NostrDelivery(
    private val connect: RelayConnect = RouteSocket::start,
    /** Posts to the main thread. */
    private val main: (Runnable) -> Unit,
    /** Runs on the main thread after `ms`. */
    private val after: (Long, () -> Unit) -> Unit,
    private val patienceMs: Long = PATIENCE_MS,
    /** What counts the relays still being asked as out ([Route.hold]); a test's own counter in the tests. */
    private val hold: () -> () -> Unit = Route::hold,
) {
    companion object {
        /**
         * Relays Foxy falls back to when a request names none: the ones cashu.me
         * and Minibits publish to and listen on by default, so a payment still
         * reaches them. Not nos.lol, though cashu.me names it: through Tor its host
         * could not be reached at all, so an inbox listening there heard nothing
         * (NostrDelivery.swift `fallbackRelays` at Build 26).
         */
        val FALLBACK_RELAYS = listOf("wss://relay.damus.io", "wss://relay.primal.net", "wss://relay.minibits.cash")

        /** At most this many relays for one payment, and this long on each. */
        const val MOST_RELAYS = 5
        const val PATIENCE_MS = 25_000L

        /**
         * How many relays must take a payment before it is answered as sent: two, as an Ecash ID's listen reads two
         * relays (CashuIdBridge `relaysWanted`), or every relay where fewer were asked (REL-CONN-28).
         */
        const val QUORUM = 2

        /** With fewer than [QUORUM] taken, how long after the first relay took it the rest are waited for. */
        const val GRACE_AFTER_FIRST_MS = 3_000L

        enum class Verdict { TAKEN, REFUSED }

        /**
         * `accepted` relays have taken it and `answered` of `total` have answered; `graceOver`: [GRACE_AFTER_FIRST_MS]
         * has passed since the first took it. Null: not settled yet (NostrDelivery.swift `verdict`).
         *
         * Waiting for every relay held each send to the slowest's patience: one dead relay made every payment 25 s. iOS
         * answered at the first that took it, and a payment on one relay of three was missed by a receiver whose listen
         * reads two (neon audit REL-CONN-28). So: [QUORUM] relays, or one and then every answer or the grace.
         */
        fun verdict(accepted: Int, answered: Int, total: Int, graceOver: Boolean): Verdict? = when {
            accepted >= minOf(QUORUM, maxOf(1, total)) -> Verdict.TAKEN
            accepted >= 1 && (answered >= total || graceOver) -> Verdict.TAKEN
            answered >= total -> Verdict.REFUSED
            else -> null
        }

        /**
         * Whether a NOTICE's words are a refusal: the prefixes NIP-01 gives a refusal its reason by, and the words relays
         * use beside them (NostrDelivery.swift `noticeRefuses`). Anything else a relay says in a NOTICE is not.
         */
        fun noticeRefuses(said: String): Boolean {
            val text = said.lowercase(java.util.Locale.ROOT)
            return listOf("rate-limit", "rate limit", "ratelimit", "blocked", "error", "invalid", "pow:", "proof of work",
                "restricted", "too large", "too big", "auth-required").any { it in text }
        }

        /**
         * The relays to try: the request's own, then Foxy's fallbacks when it
         * named none. Only wss with a host, each once, at most [MOST_RELAYS]
         * (NostrDelivery.swift `relays`).
         */
        fun relays(listed: List<String>): List<String> {
            val names = listed.ifEmpty { FALLBACK_RELAYS }
            val out = mutableListOf<String>()
            for (name in names) {
                if (out.size >= MOST_RELAYS) break
                val url = name.trim(' ', '\t')
                // a URL as Foundation reads one: no space or control character, nothing outside ASCII
                if (!url.startsWith("wss://") || !url.all { it.code in 0x21..0x7e }) continue
                val host = url.removePrefix("wss://").substringBefore('/').substringBefore('?').substringBefore('#')
                if (host.isEmpty() || host.substringBefore(':').isEmpty()) continue
                if (url in out) continue
                out.add(url)
            }
            return out
        }

        /**
         * A relay's answer about this event: null when it is about something else,
         * "" when the event was taken, and the reason when it was not. NIP-01:
         * `["OK", <id>, <true|false>, <message>]`; a "duplicate:" refusal means the
         * relay already has it, which is as good as taking it.
         */
        fun reading(text: String, id: String): String? {
            val parts = try {
                Json.parse(text) as? List<*>
            } catch (e: Json.Malformed) {
                null
            } ?: return null
            // a NOTICE that says no is that relay's refusal: relays send one in place of an OK (REL-CONN-28)
            if (parts.size >= 2 && parts[0] == "NOTICE") {
                val said = parts[1] as? String ?: return null
                return if (noticeRefuses(said)) "the relay said: " + said.take(120) else null
            }
            if (parts.size < 3 || parts[0] != "OK" || parts[1] != id) return null
            val took = when (val t = parts[2]) {
                is Boolean -> t
                is Double -> t != 0.0
                else -> false
            }
            val said = if (parts.size > 3) parts[3] as? String ?: "" else ""
            if (took || said.startsWith("duplicate:")) return ""
            return if (said.isEmpty()) "the relay refused it" else said.take(120)
        }
    }

    /** How a payment went: which relays took it, and why the others did not. */
    data class Outcome(val accepted: List<String>, val refused: Map<String, String>)

    sealed class Result {
        data class Sent(val outcome: Outcome) : Result()

        /** Nothing was published: the request's address did not read, or the payment would not wrap. */
        data class Failed(val failure: NostrCrypto.Failure) : Result()
    }

    /**
     * Wrap `payload` for the `nprofile` a payment request names and publish it to `listed` (the bridge's pick,
     * DeliveryRules.relaysToTry; null: the ones the request names). Main thread.
     */
    fun send(payload: String, nprofile: String, listed: List<String>?, done: (Result) -> Unit) {
        val profile = Bech32.nprofile(nprofile) ?: return done(Result.Failed(NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_PEER)))
        val urls = relays(listed ?: profile.relays)
        if (urls.isEmpty()) return done(Result.Failed(NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_PEER)))
        val wrap = try {
            NostrEvent.giftWrapped(payload, profile.pubkey)
        } catch (e: NostrCrypto.Failure) {
            return done(Result.Failed(e))
        }
        val message = "[\"EVENT\"," + NostrEvent.json(wrap) + "]"
        val accepted = mutableListOf<String>()
        val refused = linkedMapOf<String, String>()
        var left = urls.size
        var answered = false
        var graceArmed = false
        /* Every relay's publish is counted as out ([Route.hold]) until it answers or runs out of patience, after the
         * payment is answered too: Foxy put away waits a few seconds for it, as for any request out (REL-CONN-28). */
        val release = hold()
        fun settle(graceOver: Boolean) {
            // main thread; taken or refused, the outcome says which (none accepted: refused)
            if (answered || verdict(accepted.size, urls.size - left, urls.size, graceOver) == null) return
            answered = true
            done(Result.Sent(Outcome(accepted.toList(), refused.toMap())))
        }
        Log.line("[foxy] nostr: a wrap to ${urls.size} relay(s)")
        for (relay in urls) {
            publish(message, wrap.id, relay) { refusal ->
                // main thread
                if (refusal == null) accepted.add(relay) else refused[relay] = refusal
                left--
                if (left == 0) {
                    release()
                    Log.line("[foxy] nostr: in all, ${accepted.size} relay(s) took the payment, ${refused.size} did not")
                }
                if (refusal == null && !graceArmed && !answered && left > 0) {
                    graceArmed = true
                    after(GRACE_AFTER_FIRST_MS) { settle(true) }
                }
                settle(false)
            }
        }
    }

    /**
     * One relay: send the event, wait for its OK. `done` once, on the main thread,
     * with null when the relay took it or why it did not. One step, never two:
     * the timeout and the socket's answer race, and a relay finished twice would
     * skip `left` past 0 (NostrDelivery.swift `publish`).
     */
    private fun publish(message: String, id: String, relay: String, done: (String?) -> Unit) {
        var finished = false
        var socket: RelaySocket? = null
        fun finish(refusal: String?) {
            // main thread only
            if (finished) return
            finished = true
            socket?.close()
            done(refusal)
        }
        val listener = object : RelayListener {
            override fun opened() {}

            override fun text(message: String) {
                val answer = reading(message, id) ?: return // something else the relay said
                main(Runnable { finish(answer.ifEmpty { null }) })
            }

            override fun ended(why: String) {
                main(Runnable { finish(why) })
            }
        }
        val s = connect(relay, MintCircuit.label(null), listener)
        if (s == null) {
            main(Runnable { finish(Route.REFUSAL) })
            return
        }
        socket = s
        if (!s.send(message)) {
            main(Runnable { finish("the relay connection closed") })
            return
        }
        after(patienceMs) { finish("no answer in time") }
    }
}
