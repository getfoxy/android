package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.DeliveryRules
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteSocket
import java.util.Locale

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
         * At most this many of a payment's relays may be ones Foxy does not ship ([FALLBACK_RELAYS]), an onion among them. A
         * request is another wallet's, and each relay it names is sent to with nothing asked (keeper, 2026-11-26), so a
         * request cannot make one payment open more than this many sockets to hosts of its choosing. They are counted by
         * host: one host in three spellings takes one place, once (NostrDelivery.swift `mostStrangers`).
         */
        const val MOST_STRANGERS = 3

        /** The longest relay address a request may name, in UTF-8 bytes (NostrDelivery.swift `longestRelay`). */
        const val LONGEST_RELAY = 256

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
        fun verdict(
            accepted: Int, answered: Int, total: Int, graceOver: Boolean, counted: Int? = null, countable: Int? = null,
        ): Verdict? = when {
            /* `counted` of `countable` (a payment to an Ecash ID only, iOS Build 30): the relays among those that its day
             * inbox listens on ([NostrInbox.listened]). They alone settle it: the quorum, the one before the grace, and taken at
             * all. Taken by none of them, it is refused though another relay took it (relay.damus.io alone: the receiver never
             * reads it), and the payer keeps the money and tries again (review 2 of b30/return-speed, M2). null, or none of the
             * relays asked listened on: every relay counts, as before. */
            countable != null && countable > 0 -> when {
                (counted ?: 0) >= minOf(QUORUM, countable) -> Verdict.TAKEN
                (counted ?: 0) >= 1 && (answered >= total || graceOver) -> Verdict.TAKEN
                answered >= total -> Verdict.REFUSED
                else -> null
            }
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
         * named none. Only wss with a public name or a v3 onion ([relayProblem]),
         * in printable ASCII, no longer than [LONGEST_RELAY], each once, at most
         * [MOST_RELAYS], and of those at most [MOST_STRANGERS] hosts that Foxy does
         * not ship, one address each (NostrDelivery.swift `relays`).
         */
        fun relays(listed: List<String>): List<String> {
            val names = listed.ifEmpty { FALLBACK_RELAYS }
            val shipped = FALLBACK_RELAYS.mapNotNull { DeliveryRules.relayHost(it) }.toSet()
            val out = mutableListOf<String>()
            val strangers = mutableSetOf<String>()
            for (name in names) {
                if (out.size >= MOST_RELAYS) break
                val url = name.trim(' ', '\t')
                // a URL as Foundation reads one: no space or control character, nothing outside ASCII
                if (!url.startsWith("wss://") || !url.all { it.code in 0x21..0x7e }) continue
                if (url.toByteArray(Charsets.UTF_8).size > LONGEST_RELAY) continue
                val host = url.removePrefix("wss://").substringBefore('/').substringBefore('?').substringBefore('#')
                if (host.isEmpty() || host.substringBefore(':').isEmpty()) continue
                if (relayProblem(url) != null) continue
                if (url in out) continue
                val name = DeliveryRules.relayHost(url) ?: continue
                if (name !in shipped) {
                    // by host, not by the text (review of relay-open, LOW-3): `evil.example`, `evil.example/` and `EVIL.example` are one place
                    if (name in strangers || strangers.size >= MOST_STRANGERS) continue
                    strangers.add(name)
                }
                out.add(url)
            }
            return out
        }

        /**
         * Why a relay a request names is not one Foxy will open a socket to, or null. A request is another wallet's and is
         * sent to with nothing asked, so it must not steer the phone into its own network: the names Route refuses for a
         * mint ([Route.hostProblem]: an IP literal in any form, localhost, a one-label or local-network name), a user or
         * password in the address, a `\` (RT-X1), and an .onion that is not a v3 address ([isOnionV3]). Letters, digits,
         * dots and hyphens only, and the host as written must be the host the parser read: no bracket, percent sign or empty
         * label, and a port, if any, of digits from 1 to 65535 (review of relay-open, round 2, LOW-2: both platforms answer
         * alike). An onion relay is taken as it was before 2026-11-26 (keeper, "Yes allow them"): wss, as every relay, and
         * only over Tor, the one way to it: [RouteSocket.start] refuses an .onion while Tor is not running, and checks the
         * address again as it opens the socket, over Tor (NostrDelivery.swift `relayProblem`).
         */
        fun relayProblem(url: String): String? {
            val refuse = "That is not a relay Foxy will use."
            if (!url.startsWith("wss://")) return refuse
            val authority = url.removePrefix("wss://").substringBefore('/').substringBefore('?').substringBefore('#')
            if ('@' in authority || '\\' in url || authority.any { it == '[' || it == ']' || it == '%' }) return refuse
            val host = DeliveryRules.relayHost(url) ?: return refuse
            if (host.length > 253 || ".." in host || !host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) {
                return refuse
            }
            // the host and port as written, split at the last `:` (NostrDelivery.swift `writtenAuthority`)
            val written = authority.substringBeforeLast(':').lowercase(Locale.ROOT)
            val port = if (':' in authority) authority.substringAfterLast(':') else ""
            if (port.isNotEmpty()) {
                val number = if (port.all { it in '0'..'9' }) port.toIntOrNull() else null
                if (number == null || number !in 1..65535) return refuse
            }
            if (host.endsWith(".onion")) {
                /* An onion exactly as written: no trailing dot either (round 2, LOW-1). Tor reads `….onion.` as an ordinary
                 * name, so an exit would look the requester's onion up in DNS, and the payment would not arrive. */
                if (!isOnionV3(written) || written != host) return refuse
                // Route's other rules, as they will be read once Tor runs; RouteSocket.start refuses it while Tor does not
                return if (RouteSocket.problem(url, torRunning = true) == null) null else refuse
            }
            // any other name as written, one trailing dot (the root) aside
            if (written.removeSuffix(".") != host) return refuse
            if (RouteSocket.problem(url, torRunning = false) != null) return refuse
            return null
        }

        /**
         * Whether `host` (lower case, no trailing dot) is a v3 onion address: 56 base32 characters (a to z, 2 to 7), then
         * `.onion`, with nothing before them but a subdomain, whose labels are none of them empty, as Route took one before
         * 2026-11-26 (Tor reaches the address and ignores the subdomain). Tor checks the address's own checksum and version
         * (NostrDelivery.swift `isOnionV3`).
         */
        fun isOnionV3(host: String): Boolean {
            val labels = host.split('.')
            if (labels.size < 2 || labels.last() != "onion") return false
            val address = labels[labels.size - 2]
            if (address.length != 56 || !address.all { it in 'a'..'z' || it in '2'..'7' }) return false
            return labels.dropLast(2).all { it.isNotEmpty() && it.length <= 63 }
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
    data class Outcome(val accepted: List<String>, val refused: Map<String, String>, val verdict: Verdict = if (accepted.isEmpty()) Verdict.REFUSED else Verdict.TAKEN)

    sealed class Result {
        data class Sent(val outcome: Outcome) : Result()

        /** Nothing was published: the request's address did not read, or the payment would not wrap. */
        data class Failed(val failure: NostrCrypto.Failure) : Result()
    }

    /**
     * Wrap `payload` for the `nprofile` a payment request names and publish it to `listed` (the relays the request names, as
     * [relays] keeps them; null: read from the nprofile here). Main thread.
     */
    fun send(payload: String, nprofile: String, listed: List<String>?, done: (Result) -> Unit) = send(payload, nprofile, listed, false, done)

    /**
     * The same; `toEcashId`: a payment to one of an Ecash ID's day keys (the page says so, `nostrSend`'s `ecashId`), which
     * only the relays its day inbox listens on settle ([verdict]); false for every other, which keeps the old verdict and
     * timing (iOS NostrDelivery.send `toEcashID`, review 2 of b30/return-speed, M1).
     */
    fun send(payload: String, nprofile: String, listed: List<String>?, toEcashId: Boolean, done: (Result) -> Unit) =
        send(payload, nprofile, listed, toEcashId, null, done)

    /**
     * The same; `wrapKey`, when given (32 bytes, later copies of an Ecash ID payment), signs only the outer wrap.
     */
    fun send(payload: String, nprofile: String, listed: List<String>?, toEcashId: Boolean, wrapKey: ByteArray?, done: (Result) -> Unit) {
        val profile = Bech32.nprofile(nprofile) ?: return done(Result.Failed(NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_PEER)))
        val urls = relays(listed ?: profile.relays)
        if (urls.isEmpty()) return done(Result.Failed(NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_PEER)))
        val wrap = try {
            NostrEvent.giftWrapped(payload, profile.pubkey, customWrapKey = wrapKey)
        } catch (e: NostrCrypto.Failure) {
            return done(Result.Failed(e))
        }
        val message = "[\"EVENT\"," + NostrEvent.json(wrap) + "]"
        val accepted = mutableListOf<String>()
        val refused = linkedMapOf<String, String>()
        var left = urls.size
        var answered = false
        var graceArmed = false
        // to an Ecash ID: the relays its day inbox listens on, which alone settle it; all where none is. To anyone else: null.
        val countable: Int? = if (toEcashId) urls.count { NostrInbox.listened(it) } else null
        val counts: (String) -> Boolean = { relay -> (countable ?: 0) == 0 || NostrInbox.listened(relay) }
        var counted = 0
        /* Every relay's publish is counted as out ([Route.hold]) until it answers or runs out of patience, after the
         * payment is answered too: Foxy put away waits a few seconds for it, as for any request out (REL-CONN-28). */
        val release = hold()
        fun settle(graceOver: Boolean) {
            // main thread; taken or refused, the outcome says which (none accepted: refused)
            if (answered) return
            val said = verdict(accepted.size, urls.size - left, urls.size, graceOver, counted, countable) ?: return
            answered = true
            done(Result.Sent(Outcome(accepted.toList(), refused.toMap(), said)))
        }
        Log.line("[foxy] nostr: a wrap to ${urls.size} relay(s)")
        for (relay in urls) {
            publish(message, wrap.id, relay) { refusal ->
                // main thread
                if (refusal == null) {
                    accepted.add(relay)
                    if (counts(relay)) counted++
                } else {
                    refused[relay] = refusal
                }
                left--
                if (left == 0) {
                    release()
                    Log.line("[foxy] nostr: in all, ${accepted.size} relay(s) took the payment, ${refused.size} did not")
                }
                // the grace from the first counted relay that took it: one not counted alone holds it to every answer
                if (refusal == null && counts(relay) && !graceArmed && !answered && left > 0) {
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
    fun publish(message: String, id: String, relay: String, done: (String?) -> Unit) {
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
