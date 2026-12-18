package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.DeliveryRules
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.network.RouteSocket

/** The Nostr key a payment request is also paid to: what the bridge holds (a [NostrInbox], or a test's stand-in). */
interface NostrAddress {
    /** What the request names: the key and the relays it is listened on; null once closed. */
    val nprofile: String?

    /** The primary x-only public key as 64 lowercase hex characters, or empty if unavailable. */
    val pubkeyHex: String get() = ""

    /** The primary key's secret as 64 lowercase hex while this inbox is open, or null once closed. */
    fun primarySecretHex(): String? = null

    /**
     * Worth naming again: listening on at least one relay, or still waiting to
     * hear whether one will (as iOS's `!sockets.isEmpty`).
     */
    val isOpen: Boolean

    /**
     * Its open answered true (a relay listened, so its nprofile was handed out), it asks a relay that goes again, and it is
     * not closed: every relay in its wait to be asked again is no reason to wipe its key, which a code on screen still
     * names (iOS 3da10900, outside audit B4-H04). Its wraps wait at the relays until one is back.
     */
    val waitsForARelay: Boolean get() = false

    /** Every relay waiting to be asked again is asked now, its tries from the first. Main thread. */
    fun routeCameBack() {}

    /** Ask the relays; `done(true)` once at least one listens, `done(false)` when none will. Main thread. */
    fun open(done: (Boolean) -> Unit)

    /** End the key and the sockets. Main thread. */
    fun close()
}

/**
 * The second address a Cashu payment request is paid to: a Nostr key, for the
 * wallets that cannot reach the onion (Foxy/Nostr/NostrInbox.swift at 8df0bb1).
 *
 * A browser cannot resolve `.onion`, so a wallet like cashu.me cannot pay an
 * onion address, and was found swapping the ecash at the mint first and only
 * then finding it had nowhere to deliver it. So a request names a Nostr
 * transport as well, and this listens on it: NIP-17 over NIP-59, the payer
 * wraps the payment for this key and publishes it to the relays the request
 * names, over Tor here on a circuit of its own per relay.
 *
 * **The key is made for one request and thrown away with it.** It is never
 * derived from the twelve words: a key that outlived the screen would name the
 * person holding the phone, and every request they showed would be linkable.
 * What is left behind is the relays' copy of a ciphertext addressed to that key;
 * the onion leaves nothing, which is why the page prefers it.
 *
 * Made, opened, fed and closed on the main thread; the sockets' callbacks are
 * posted there through `main`.
 */
class NostrInbox(
    /** The payment JSON a payer sent, on the main thread, once per distinct wrap that opens and checks out. */
    private val onPayment: (body: String) -> Unit,
    private val connect: RelayConnect = RouteSocket::start,
    /** Posts to the main thread. */
    private val main: (Runnable) -> Unit,
    /**
     * Runs on the main thread after `ms`: given, a relay that goes (its socket ended, or it closed the REQ) is asked
     * again ([reconnectLater], NostrInbox.swift `reconnects`, neon audit REL-CONN-03); not given, it stays gone.
     */
    private val after: ((Long, () -> Unit) -> Unit)? = null,
    private val random: java.util.Random = java.security.SecureRandom(),
    private val now: () -> Long = { NostrEvent.now() },
) : NostrAddress {
    companion object {
        /** The relays this inbox listens on, and its `nprofile` names: the ones NostrDelivery falls back to. */
        val RELAYS: List<String> get() = NostrDelivery.FALLBACK_RELAYS

        /**
         * Relays the Ecash ID's day inbox never listens on, by host, though they stay in [RELAYS], in every nprofile and in
         * what a payment is sent to (iOS Build 30, the keeper): relay.damus.io took no REQ of two phones' 79 Ecash ID listens
         * (2026-11-28). Only that inbox (CashuIdBridge); every other inbox listens on every relay of its nprofile. A payment
         * to an Ecash ID is not counted as sent on these alone ([NostrDelivery.verdict]).
         */
        val NOT_LISTENED: Set<String> = setOf("relay.damus.io")

        /** Whether the Ecash ID's day inbox listens on `relay` (not one of [NOT_LISTENED]), its host read as every relay's is. */
        fun listened(relay: String): Boolean = (DeliveryRules.relayHost(relay) ?: relay.lowercase()) !in NOT_LISTENED

        /** A relay's host for a log line, or "?". */
        fun hostOf(relay: String): String = DeliveryRules.relayHost(relay) ?: "?"

        /** The relays the Ecash ID's day inbox listens on: [RELAYS] less [NOT_LISTENED]. */
        val LISTEN_RELAYS: List<String> get() = RELAYS.filter { listened(it) }

        /** At most this many sockets for one request. */
        const val MOST_RELAYS = 4

        /** A relay's message larger than this is dropped unread: the onion inbox's cap. */
        const val LARGEST_PAYMENT = 256 * 1024

        /** How many opened wraps are remembered, to take each once. */
        private const val MOST_SEEN = 128

        /** The first wait's base before a relay is asked again, doubled each try (six at most), and the longest. */
        const val RECONNECT_BASE_MS = 2_000L
        const val RECONNECT_MOST_MS = 60_000L
        const val LONG_AFTER = 5
        val LONG_WAIT_MS = 300_000L..600_000L

        /**
         * How long a relay's socket must have stayed up for its tries to start again when it goes (NostrInbox.swift
         * `healthyFor`): every EOSE reset them, so a relay that answered EOSE and then CLOSED was redialled every one to
         * two seconds (review of b4/connections, M3).
         */
        const val HEALTHY_FOR_MS = 60_000L

        /** The inboxes that reconnect, while open: told when the route opens ([routeOpened]). */
        private val listening = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<NostrInbox, Boolean>()))

        /**
         * The route opened (Tor up, or the network back with Tor up: TorMachine): every listening inbox asks the relays
         * waiting to be asked again at once, their tries from the first (NostrInbox.swift `routeCameBack`, review R2-L1:
         * after a long outage a receive screen sat deaf in the five-to-ten-minute wait). Any thread.
         */
        fun routeOpened() {
            val all = synchronized(listening) { listening.toList() }
            all.forEach { inbox -> inbox.main(Runnable { inbox.routeCameBack() }) }
            IdInbox.routeOpened()
        }

        /**
         * The wait before asking a relay again after `tries` tries: at random up to [RECONNECT_BASE_MS] doubled each try, at
         * least a second, at most [RECONNECT_MOST_MS] (full jitter: relays let go together are not asked again together).
         */
        fun reconnectWaitMs(tries: Int, random: java.util.Random, baseMs: Long = RECONNECT_BASE_MS, mostMs: Long = RECONNECT_MOST_MS): Long {
            // past five tries in a row, five to ten minutes: a till open all day redialled a dead relay a thousand times (L3)
            if (tries >= LONG_AFTER) return LONG_WAIT_MS.first + (random.nextDouble() * (LONG_WAIT_MS.last - LONG_WAIT_MS.first)).toLong()
            val cap = minOf(mostMs, baseMs shl minOf(maxOf(tries, 0), 6))
            return maxOf(1_000L, (random.nextDouble() * cap).toLong())
        }
    }

    /** Each relay's socket now, by its place, and how often it was asked again in a row. */
    private val current = HashMap<Int, RelaySocket>()
    private val tries = HashMap<Int, Int>()
    /** The relays waiting to be asked again, by place: their address and REQ, to ask now when the route opens. */
    private val pending = HashMap<Int, Pair<String, String>>()
    /** Bumped when the route opens: a wait from before is no longer the one that asks. */
    private val waitGen = HashMap<Int, Int>()
    /** When each relay's socket came up (`now()`, seconds), for [HEALTHY_FOR_MS]. */
    private val upSince = HashMap<Int, Long>()
    private val waiting = HashSet<Int>()

    /** How many times a relay was asked again: a test reads it. */
    var reconnected = 0
        private set

    private val secret: ByteArray = NostrCrypto.newKey()

    /** Internal, so that a test can wrap a payment for this inbox. */
    internal val pubkey: ByteArray = NostrCrypto.publicKey(secret)

    override val pubkeyHex: String get() = NostrEvent.hex(pubkey).lowercase()

    override fun primarySecretHex(): String? = if (closed) null else NostrEvent.hex(secret)

    /** A name for this subscription, unrelated to the key; internal, so a test can hand [took] a relay's line. */
    internal val subscription: String = NostrEvent.hex(NostrCrypto.newKey().copyOf(8))

    private val sockets = mutableListOf<RelaySocket>()

    /** The sockets still up: a relay that ended is no longer listening. */
    private var live = 0
    private val seen = HashSet<String>()
    /** [seen] in the order it was filled: a full one lets its oldest go, never all at once (iOS `seenOrder`, b19/till C1). */
    private val seenOrder = ArrayDeque<String>()
    private var closed = false

    /** The relays with a socket listening now (opened, not ended), by address: [hintRelay]'s first choice. Main thread. */
    private val listeningOn = HashSet<String>()

    /**
     * The one relay a request names (iOS Build 30, 8fc89c62, e7f7d2b2: to make its code short enough for one still QR): the
     * first of this inbox's relays that is listening now, else the first. The inbox itself still listens on every relay, so
     * a payer holding an older request that names three still reaches it. Android keeps no relay skip list yet (iOS
     * RelayHealth), so "else the first" is the first of [RELAYS].
     */
    val hintRelay: String
        get() {
            val urls = NostrDelivery.relays(RELAYS.take(MOST_RELAYS))
            return urls.firstOrNull { it in listeningOn } ?: urls.firstOrNull() ?: RELAYS.firstOrNull() ?: ""
        }

    /** What the payment request names: this inbox's key and one relay ([hintRelay]). */
    override val nprofile: String?
        get() = if (closed) null else Bech32.nprofile(pubkey, hintRelay.let { if (it.isEmpty()) emptyList() else listOf(it) })

    /**
     * A relay is listening: live sockets alone. An open still waiting on its relays is not open: the bridge holds a
     * second request for that open's answer instead (DeliveryBridge.openNostrInbox), so a key no relay has taken yet is
     * never named to a payer (neon audit 2026-11-25, FOXY-HIGH-21, REL-CONN-26). A key whose relays all dropped after
     * listening is not open, but one that asks them again is named again, never replaced ([waitsForARelay], B4-H04).
     */
    override val isOpen: Boolean get() = !closed && live > 0

    override val waitsForARelay: Boolean get() = !closed && after != null && answeredOpen

    /** Its open answered true: a relay listened, and the bridge handed its nprofile out (B4-H04). */
    private var answeredOpen = false

    /** The open still waiting on its relays, answered no by a [close]. */
    private var waitingOpen: (() -> Unit)? = null

    /** The subscription: gift wraps addressed to this key, as far back as NIP-59's backdating reaches. */
    internal fun ask(): String {
        /* `since` has to cover the whole of NIP-59's backdating, not the moment
         * this inbox opened. A wrap's created_at is random up to two days in the
         * past on purpose (NostrEvent.backdated), so a relay asked for the last
         * minute quite correctly returns nothing: on iOS a real 50 sat payment
         * from cashu.me was never delivered that way. It stays bounded, because
         * this key is minutes old and published nowhere else: within the window
         * there is nothing to replay at us but the payment we are waiting for. */
        val backdating = NostrEvent.BACKDATING_S
        val since = now() - backdating - 3600
        val filter = "{\"kinds\":[1059],\"#p\":[\"${NostrEvent.hex(pubkey)}\"],\"since\":$since,\"limit\":64}"
        return "[\"REQ\",\"$subscription\",$filter]"
    }

    override fun open(done: (Boolean) -> Unit) {
        if (closed) return done(false)
        val urls = NostrDelivery.relays(RELAYS.take(MOST_RELAYS))
        if (urls.isEmpty()) return done(false)
        val ask = ask()
        if (after != null) listening.add(this)
        var answered = false
        var left = urls.size
        // a close while this open waits answers it no, once (audit 2026-11-23; iOS NostrInbox close): the page no longer waits out its own 25 s
        waitingOpen = {
            if (!answered) {
                answered = true
                done(false)
            }
        }
        fun report(ok: Boolean) {
            if (closed) return
            if (ok && !answered) {
                answered = true
                answeredOpen = true
                waitingOpen = null
                return done(true)
            }
            if (ok) return
            left--
            if (left == 0 && !answered) {
                answered = true
                waitingOpen = null
                done(false)
            }
        }
        for ((place, relay) in urls.withIndex()) startRelay(place, relay, ask, ::report)
    }

    /**
     * One relay's socket, and the REQ on it. `report` hears whether it listened, for the open still waiting; a relay asked
     * again reports to nobody. A socket that ends, listening or not, is asked again where this inbox reconnects.
     */
    private fun startRelay(place: Int, relay: String, ask: String, report: ((Boolean) -> Unit)?) {
        var up = false
        var socket: RelaySocket? = null
        val listener = object : RelayListener {
            override fun opened() {
                main(Runnable {
                    if (closed || current[place] !== socket) return@Runnable
                    up = true
                    upSince[place] = now()
                    live++
                    listeningOn.add(relay)
                    report?.invoke(true)
                })
            }

            override fun text(message: String) {
                main(Runnable { if (current[place] === socket) took(message, place) })
            }

            override fun ended(why: String) {
                main(Runnable {
                    if (closed || current[place] !== socket) return@Runnable
                    if (up) {
                        // a socket that had been listening is done; asked again where this inbox reconnects
                        up = false
                        live--
                        listeningOn.remove(relay)
                        Log.line("[foxy] nostr inbox: a relay stopped listening ($why)")
                    } else {
                        Log.line("[foxy] nostr inbox: a relay would not take the ask ($why)")
                        report?.invoke(false)
                    }
                    current.remove(place)
                    reconnectLater(place, relay, ask)
                })
            }
        }
        val made = connect(relay, MintCircuit.label(null), listener)
        if (made == null) {
            main(Runnable {
                report?.invoke(false)
                reconnectLater(place, relay, ask)
            })
            return
        }
        socket = made
        current[place] = made
        sockets.add(made)
        // queued until the socket is up, then sent first
        made.send(ask)
        // a relay that closes the REQ is let go, its socket closed (and asked again): it was listening for nothing
        closedBy[place] = {
            if (current[place] === made) {
                if (up) {
                    up = false
                    live--
                    listeningOn.remove(relay)
                }
                current.remove(place)
                made.close()
                reconnectLater(place, relay, ask)
            }
        }
    }

    /** What a relay's CLOSED for this inbox's REQ does, by its place. */
    private val closedBy = HashMap<Int, () -> Unit>()

    /** The relay at `place` asked again, a while on ([reconnectWaitMs]), on a circuit of its own. Main thread. */
    private fun reconnectLater(place: Int, relay: String, ask: String) {
        val later = after ?: return
        if (closed || !waiting.add(place)) return
        pending[place] = relay to ask
        val gen = waitGen[place] ?: 0
        val since = upSince.remove(place)
        if (since != null && (now() - since) * 1000 >= HEALTHY_FOR_MS) tries[place] = 0
        val n = tries[place] ?: 0
        tries[place] = n + 1
        val ms = reconnectWaitMs(n, random)
        Log.line("[foxy] nostr inbox: a relay is asked again in ${ms / 1000}s")
        later(ms) {
            if ((waitGen[place] ?: 0) != gen) return@later
            waiting.remove(place)
            pending.remove(place)
            if (closed || current[place] != null) return@later
            reconnected++
            startRelay(place, relay, ask, null)
        }
    }

    /**
     * The route opened, or a new request names this key again while every relay waits ([waitsForARelay]): each relay
     * waiting to be asked again is asked now, its tries from the first. Main thread.
     */
    override fun routeCameBack() {
        if (closed || after == null) return
        for ((place, target) in pending.toList()) {
            waitGen[place] = (waitGen[place] ?: 0) + 1
            waiting.remove(place)
            pending.remove(place)
            tries[place] = 0
            if (current[place] != null) continue
            reconnected++
            startRelay(place, target.first, target.second, null)
        }
    }

    /** The per-second EVENT cap, each relay's own (iOS 5838785b, 532ddcd7). Internal for a test. */
    internal val eventCap = EventCap("nostr inbox")

    /**
     * One line from a relay. `["EVENT", <sub>, <event>]` is the only kind that
     * carries anything; a CLOSED for its REQ lets that relay go (and asks it again), an EOSE starts its waits again,
     * NOTICE and the rest are ignored. An EVENT
     * line over the second's allowance from its relay is dropped ([EventCap]).
     * `relay`: the relay's place in `open`'s list. Main thread.
     */
    fun took(text: String, relay: Int = -1) {
        if (closed) return
        if (EventCap.isEventLine(text) && !eventCap.within(relay)) return
        if (text.length > LARGEST_PAYMENT || text.toByteArray(Charsets.UTF_8).size > LARGEST_PAYMENT) return
        val parts = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return
        // an EVENT whose name was written escaped got past the cap, which reads the raw text: dropped (RT-X2)
        if (parts.firstOrNull() == "EVENT" && !EventCap.isEventLine(text)) return
        // a CLOSED for the REQ: that relay is listening for nothing on it, and is let go (and asked again) (REL-CONN-03)
        if (parts.size >= 2 && parts[0] == "CLOSED" && parts[1] == subscription && relay >= 0) {
            Log.line("[foxy] nostr inbox: a relay closed the REQ (${parts.getOrNull(2) ?: ""}); let go")
            closedBy[relay]?.invoke()
            return
        }
        if (parts.size < 3 || parts[0] != "EVENT" || parts[1] != subscription) return
        val wrap = NostrEvent.fromJson(parts[2]) ?: return
        /* Every relay sends the same wrap, and the payer sent it to them all: one
         * that has opened is not opened again. An id is remembered only once its
         * wrap has opened and checked out, so a relay sending a wrap that only
         * claims the id (not checked until unwrap) cannot make the genuine one,
         * from every other relay, drop as a copy. */
        if (wrap.id.isEmpty() || wrap.id in seen) return
        val rumor = NostrEvent.unwrap(wrap, secret) ?: run {
            Log.line("[foxy] nostr inbox: a wrap did not open, or did not check out")
            return
        }
        seen.add(wrap.id)
        seenOrder.addLast(wrap.id)
        if (seenOrder.size > MOST_SEEN) seen.remove(seenOrder.removeFirst())
        Log.line("[foxy] nostr inbox: a payment arrived")
        onPayment(rumor.content)
    }

    /**
     * End the key and the sockets. The relays keep whatever they were given;
     * nothing here can take that back, which is the part of this transport the
     * onion does not have.
     */
    override fun close() {
        if (closed) return
        closed = true
        // answered on a later turn of the main thread, as IdInbox.close does: whoever is closing finishes first (RT-AND3)
        waitingOpen?.let { waitingOpen = null; main(Runnable { it() }) }
        listening.remove(this)
        pending.clear()
        sockets.forEach { it.close() }
        sockets.clear()
        listeningOn.clear()
        current.clear()
        closedBy.clear()
        live = 0
        seen.clear()
        seenOrder.clear()
        secret.fill(0)
        Log.line("[foxy] nostr inbox closed")
    }
}
