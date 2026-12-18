package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket

/**
 * The Ecash ID's inboxes: the Nostr keys the ID's words give, listened on
 * (the `init(asks:…)` and `init(secret:…)` halves of Foxy/Nostr/NostrInbox.swift;
 * a request's own throwaway key stays [NostrInbox]).
 *
 * Unlike a request's key, these are derived from the words on purpose: an ID is
 * a name the person gives out, and lasts as long as it. So the relays are never
 * asked for the delivery key itself, but for the keys the day moves it to
 * (CashuID `dropTweak`), in REQs of exactly [ASK_KEYS] keys each, the real ones
 * and fresh keys made for that REQ alone (real points, so nothing tells them
 * apart), shuffled; at one relay picked at random, moving to the next only when
 * that one fails, drops the socket, refuses a REQ, sends a NOTICE before every
 * REQ has ended or goes quiet past [RELAY_DEADLINE_MS]. `open` answers true only
 * once that relay has ended every REQ (EOSE). At most `mostOpen` REQs are open at
 * once on the socket; each that ends is closed for the next while any wait.
 *
 * An inbox at every relay ([make] with `everyRelay`) is the ANY WALLET keys':
 * `onEnded` once every relay it opened has ended every REQ or failed, and at
 * least one ended them. [single] is the recovery key's: one key, unpadded, at
 * every relay.
 *
 * Each REQ is read back page by page to its own `since`: a relay answers at most
 * [LIMIT] wraps to one REQ, so a full page asks for the next, up to before its
 * oldest wrap, at most `pages` in all.
 *
 * Made, opened, fed and closed on the main thread; the sockets' callbacks are
 * posted there through `main`. The secrets are copies, wiped on [close].
 *
 * Only the REQs that go at once (`mostOpen`) are built when the inbox is made;
 * each other one's keys are worked out when it is about to go ([built]): the
 * week after a restore one listen is 2,816 REQs of 48 keys, and every public key
 * a multiplication on the curve, which built at once on the main thread froze
 * Foxy (iOS NostrInbox.swift `init(asks:)`, review of 2026-11-20).
 */
class IdInbox private constructor(
    /** The REQs, in the order sent. Internal for a test. */
    internal val asks: List<Ask>,
    private val secrets: HashMap<String, ByteArray>,
    private val whose: HashMap<String, Int>,
    /** The REQs not built yet, by their place in [asks], with copies of their secrets (wiped once built, or at [close]). */
    private val unbuilt: HashMap<Int, Wanted>,
    private val pad: Boolean,
    /** Fillers worked out ([stablePad]) rather than made fresh, for the REQs built later. */
    private val stablePads: Boolean,
    /** The salt the stable fillers are worked out from, a copy, for the REQs built later; wiped at [close]. */
    private val padSalt: ByteArray,
    private val label: String,
    private val pages: Int,
    private val oneRelay: Boolean,
    private val mostOpen: Int,
    private val onPayment: (body: String) -> Unit,
    private val connect: RelayConnect,
    private val main: (Runnable) -> Unit,
    private val after: (Long, () -> Unit) -> Unit,
) {
    /** Each REQ's place in [asks] by its subscription (PERF-APP-05): a line named its REQ by a walk of up to 2,816 of them. */
    private val askAt: Map<String, Int> = HashMap<String, Int>().also { m -> asks.forEachIndexed { i, a -> m[a.subscription] = i } }

    companion object {
        /** A relay's host, as every relay's is read (DeliveryRules.relayHost: any case, a trailing dot), or its text. */
        fun relayKey(relay: String): String = io.islandbitcoin.foxy.bridge.DeliveryRules.relayHost(relay) ?: relay.lowercase()

        /** `urls` in a random order, the ones `avoiding` names (by host) last (iOS NostrInbox.ordered). */
        fun ordered(urls: List<String>, avoiding: Set<String>, random: java.util.Random): List<String> {
            val mixed = urls.shuffled(random)
            return mixed.filter { relayKey(it) !in avoiding } + mixed.filter { relayKey(it) in avoiding }
        }

        /** How many of a wrap's `p` tags are read for the key it names (FOXY-MED-89): NIP-59 wraps carry one. */
        const val MOST_P_TAGS = 4
        /** Every REQ of an ID's inbox names exactly this many keys: three days of sixteen. */
        const val ASK_KEYS = 48

        /**
         * Where a relay's wraps are opened (PERF-APP-05): two signature checks, two shared secrets and two decryptions a
         * wrap, on the main thread a hundred milliseconds and more for a page of them. Set once by the app
         * ([io.islandbitcoin.foxy.FoxyServices]) to a thread of its own; null (the tests) opens a wrap on the thread that
         * read its line, before [took] returns, as before.
         */
        @Volatile
        var opening: ((Runnable) -> Unit)? = null

        /** How a wrap is opened on [opening]: [NostrEvent.unwrap]; a test's own where it needs one that throws. */
        @Volatile
        internal var unwrapping: (NostrEvent.Event, ByteArray) -> NostrEvent.Event? = { w, s -> NostrEvent.unwrap(w, s) }

        /** The most REQs an ID's inbox holds open at once at its one relay. */
        const val MOST_OPEN_ASKS = 16

        /** (outside audit #3 M10) The most lines, and characters, a relay may queue while one of its wraps opens. */
        const val MOST_WAITING_LINES = 4_096
        const val MOST_WAITING_BYTES = 16L * 1024 * 1024

        /** How many stored wraps one page asks a relay for. */
        const val LIMIT = 500

        /** The inboxes that reconnect on every relay, while open: told when the route opens ([routeOpened]). */
        private val reconnecting = java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(java.util.WeakHashMap<IdInbox, Boolean>()),
        )

        /** Route opened: every reconnecting every-relay inbox redials relays waiting in backoff. Any thread. */
        fun routeOpened() {
            val all = synchronized(reconnecting) { reconnecting.toList() }
            all.forEach { inbox -> inbox.main(Runnable { inbox.routeCameBack() }) }
        }

        /** How many opened wraps are remembered; past it the oldest is let go, one at a time. */
        private const val SEEN_CAP = 4096

        /** How long the one relay has to end its next REQ, or send the next wrap, before it is let go. */
        const val RELAY_DEADLINE_MS = 30_000L

        /**
         * The most the one relay is given from its socket coming up, or from the last page it ended, however it streams
         * (RT-AND5): a relay that sends something every 29 s and never ends its REQs would otherwise hold the listen for good.
         * The circuit and the handshake are not counted (as iOS, NostrInbox.swift:570), and an honest relay paging through a
         * large catch-up, ending a page within each [RELAY_DEADLINE_MS], is never cut (L1, REVIEW-rt2).
         */
        const val RELAY_OVERALL_MS = 120_000L

        /**
         * The overall clock grows with what the relay really delivers: [BYTES_GRACE_MS] more for every [BYTES_PER_GRACE]
         * bytes of real wraps read (kind 1059, its own id, naming one of the REQ's keys), a floor rate of about 33 KB a
         * second (1 s per ~33 KB). A relay paging slowly through a flood of large wraps a stranger posted is let go only
         * below that rate, and resumes where it got to at the next listen ([resumes]); junk gives no time.
         */
        const val BYTES_GRACE_MS = 60_000L
        const val BYTES_PER_GRACE = 2_000_000L

        /**
         * The most one page may take, however many bytes of real wraps it delivers (iOS round 4): wraps a relay hashes itself
         * are cheap, and the byte grace has no cap of its own.
         */
        const val PAGE_CEILING_MS = 600_000L

        /**
         * The most one relay is given in one listen, from its socket coming up, however many pages it ends (review r2, LOW 1):
         * pages of junk ended every 29 s held a listen past the page's own 15 minute wait.
         */
        const val RELAY_LISTEN_CEILING_MS = 600_000L

        /** How many wrap ids each relay's read remembers to tell a page of new wraps from one sent again; past it none is new. */
        const val MOST_IDS_READ = 50_000

        /** How many resume points are kept, the least recently used let go first. */
        const val MOST_RESUMES = 1_024

        /**
         * Per relay and REQ: the oldest second of real wraps that relay sent before it was let go with the REQ not ended
         * (iOS 1d2fc802). The next listen asks that same relay `until` it, so a flood of newer wraps read once is not read
         * from its top again and an older payment is reached within a few listens; cleared when that relay ends the REQ.
         * Never handed to another relay: a hostile one could send one old-dated wrap, be let go, and have honest relays
         * skip everything newer. A REQ asked so is never heard whole (newer wraps may have come since): the page asks it
         * again. In memory only; keyed by the relay's address and a hash of the REQ's keys, `since` and `until`.
         */
        private val resumes = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > MOST_RESUMES
        }

        /** How many resume points are held (a test). */
        internal val resumesHeld: Int get() = synchronized(resumes) { resumes.size }

        /** How long after its own CLOSE a NOTICE from that relay is taken for the CLOSE's answer. */
        const val CLOSE_ANSWER_MS = 10_000L

        /** One REQ for gift wraps addressed to `pubkeys`, from `since`, and up to `until` for a page after the first. */
        fun ask(subscription: String, pubkeys: List<ByteArray>, since: Long, until: Long?, limit: Int): String {
            val keys = pubkeys.joinToString(",") { "\"" + Bytes.hex(it) + "\"" }
            val upTo = if (until == null) "" else ",\"until\":$until"
            return "[\"REQ\",\"$subscription\",{\"kinds\":[1059],\"#p\":[$keys],\"since\":$since$upTo,\"limit\":$limit}]"
        }

        /* A subscription's name: 16 hex characters, fresh for each REQ and unrelated to any key. Never one fixed name for every
         * subscription (iOS 33298144, NOSTR-L2): `newKey` throws rather than hand back a fixed one. */
        private fun newSubscription(): String = Bytes.hex(NostrCrypto.newKey().copyOf(8))

        /**
         * A filler key for a REQ whose real keys' secrets are `material` (concatenated, in their keys' order, after the salt
         * and the REQ's day where there is a salt): the `n`th, as a secret, worked out from them (SHA-256 of a fixed label,
         * the material and `n`), so the same set always has the same fillers, and nobody without those secrets can work them
         * out (iOS NostrInbox.swift `stablePad`). Null for the rare hash that is not a key.
         */
        internal fun stablePad(material: ByteArray, n: Int): ByteArray? {
            val secret = stableSecret(material, n)
            return try {
                NostrCrypto.publicKey(secret)
                secret
            } catch (e: NostrCrypto.Failure) {
                Bytes.wipe(secret)
                null
            }
        }

        /**
         * The `n`th stable filler's x-only public key ([stablePad]'s secret, the same key), its secret wiped before this
         * returns: the key its check works out is the one kept, so a filler costs one multiplication on the curve, not two
         * (PERF-APP-05, iOS `stablePadKey`), and its secret never leaves here. Null for the rare hash that is not a key.
         */
        internal fun stablePadKey(material: ByteArray, n: Int): ByteArray? {
            val secret = stableSecret(material, n)
            return try {
                NostrCrypto.publicKey(secret)
            } catch (e: NostrCrypto.Failure) {
                null
            } finally {
                Bytes.wipe(secret)
            }
        }

        private fun stableSecret(material: ByteArray, n: Int): ByteArray {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update("foxy-inbox-pad-v2".toByteArray(Charsets.UTF_8))
            digest.update(material)
            digest.update(u32(n.toLong()))
            return digest.digest()
        }

        private fun u32(n: Long): ByteArray = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())

        /**
         * An inbox of one REQ per [Wanted]: each names exactly [ASK_KEYS] keys, the
         * real ones and then filler, shuffled; a REQ with no real key is all filler.
         * At one relay picked at random, or at every relay with `everyRelay`. Null for
         * no REQ, no real key at all, more than [ASK_KEYS] in one, or a secret that is
         * not a key. The secrets are copied; the caller wipes its own.
         */
        fun make(
            wanted: List<Wanted>,
            label: String,
            pages: Int = 1,
            everyRelay: Boolean = false,
            mostOpen: Int = Int.MAX_VALUE,
            /**
             * The filler keys worked out ([stablePad]) rather than made fresh: from `padSalt` (secret bytes, copied: the
             * Ecash ID's, from its seed), the REQ's own day and its own secrets, so a REQ asked again is the same REQ, fillers
             * and all, and nobody without the seed can work them out (iOS 1f3a3cd2, c2944757, red team EID-P3). Without a salt,
             * a REQ with no real key gets fresh fillers: from nothing secret they would be the same for everyone.
             */
            stablePads: Boolean = false,
            padSalt: ByteArray? = null,
            onPayment: (String) -> Unit,
            connect: RelayConnect,
            main: (Runnable) -> Unit,
            after: (Long, () -> Unit) -> Unit,
        ): IdInbox? = build(wanted, true, label, pages, !everyRelay, mostOpen, stablePads, padSalt, onPayment, connect, main, after)

        /** The recovery key's inbox: one key, at every relay, from `since`. Null for a secret that is not a key. */
        fun single(
            secret: ByteArray,
            since: Long,
            label: String,
            pages: Int = 1,
            onPayment: (String) -> Unit,
            connect: RelayConnect,
            main: (Runnable) -> Unit,
            after: (Long, () -> Unit) -> Unit,
        ): IdInbox? = build(listOf(Wanted(listOf(secret), since)), false, label, pages, false, Int.MAX_VALUE, false, null, onPayment, connect, main, after)

        private fun build(
            wanted: List<Wanted>, pad: Boolean, label: String, pages: Int, oneRelay: Boolean, mostOpen: Int,
            stablePads: Boolean, padSalt: ByteArray?,
            onPayment: (String) -> Unit, connect: RelayConnect, main: (Runnable) -> Unit, after: (Long, () -> Unit) -> Unit,
        ): IdInbox? {
            if (wanted.isEmpty() || wanted.none { it.secrets.isNotEmpty() } || wanted.any { it.secrets.size > ASK_KEYS } ||
                wanted.any { w -> w.secrets.any { it.size != 32 } }) return null
            /* Only the REQs that go at once are built now (`mostOpen` of them); the rest when each is about to go
             * ([built]), from copies of their secrets held until then. */
            val now = minOf(wanted.size, maxOf(1, mostOpen))
            val held = HashMap<String, ByteArray>()
            val byKey = HashMap<String, Int>()
            val later = HashMap<Int, Wanted>()
            val made = ArrayList<Ask>()
            // (a copy of its own, not a second name for the caller's bytes: each side's wipe reaches its own)
            val salt = padSalt?.copyOf() ?: ByteArray(0)
            for ((at, one) in wanted.withIndex()) {
                if (at < now) {
                    val b = reqKeys(one, pad, stablePads, salt, at)
                    if (b == null) {
                        held.values.forEach { Bytes.wipe(it) }
                        Bytes.wipe(salt)
                        return null
                    }
                    held.putAll(b.held)
                    byKey.putAll(b.byKey)
                    made.add(Ask(newSubscription(), b.keys, one.since, one.until).also { it.realKeys = b.held.keys.sorted() })
                } else {
                    later[at] = Wanted(one.secrets.map { it.copyOf() }, one.since, one.whose, one.until)
                    made.add(Ask(newSubscription(), emptyList(), one.since, one.until))
                }
            }
            return IdInbox(made, held, byKey, later, pad, stablePads, salt, label, maxOf(1, pages), oneRelay, maxOf(1, mostOpen), onPayment,
                connect, main, after)
        }

        /**
         * (Build 34) The REQs at `places` of an inbox made with `make(wanted, stablePads = true, padSalt = salt)`, as that inbox
         * will send them: each one's `since` and its keys in the order sent, worked out by the same [reqKeys] the inbox runs at
         * the same place (iOS NostrInbox.swift `stableREQs`). SOMETHING NEW's look keeps the next day's this way, made while the
         * seed is in hand (CashuIdBridge, review M1). Null if one cannot be made; the copies of the secrets made here are wiped,
         * the caller wipes its own.
         */
        fun stableReqs(wanted: List<Wanted>, salt: ByteArray, places: List<Int>): List<Pair<Long, List<ByteArray>>>? {
            val out = ArrayList<Pair<Long, List<ByteArray>>>()
            for (at in places) {
                if (at !in wanted.indices || wanted[at].secrets.size > ASK_KEYS) return null
                out.add(wanted[at].since to (stableKeys(wanted[at], salt, at) ?: return null))
            }
            return out
        }

        /** One REQ's keys as an inbox with stable fillers and `salt` builds it at place `at` ([Stable.reqs]); its secrets' copies wiped. */
        internal fun stableKeys(one: Wanted, salt: ByteArray, at: Int): List<ByteArray>? {
            val b = reqKeys(one, true, true, salt, at) ?: return null
            b.held.values.forEach { Bytes.wipe(it) }
            return b.keys
        }

        /** One REQ's keys, with copies of its secrets by key and whose each is. */
        private class Built(val keys: List<ByteArray>, val held: HashMap<String, ByteArray>, val byKey: HashMap<String, Int>)

        /**
         * One REQ's keys from its secrets: the real ones' public halves, in order, then (with `pad`) filler to [ASK_KEYS]
         * ([stablePad] where `stablePads`, or fresh), sorted or shuffled; with copies of the secrets by key, and whose each
         * is. Null for a secret that is not a key. `salt` and `at` (the REQ's place) go into stable fillers' material, `salt`
         * first and then the REQ's own day: a REQ with no real key gets stable fillers only with a salt to make them from
         * (iOS NostrInbox.swift `build`, red team EID-P3), and fresh ones without.
         */
        private fun reqKeys(one: Wanted, pad: Boolean, stablePads: Boolean = false, salt: ByteArray = ByteArray(0), at: Int = 0): Built? {
            val keys = ArrayList<ByteArray>()
            val held = HashMap<String, ByteArray>()
            val byKey = HashMap<String, Int>()
            val stable = stablePads && !(one.secrets.isEmpty() && salt.isEmpty())
            var material = ByteArray(0)
            try {
                for ((i, secret) in one.secrets.withIndex()) {
                    if (secret.size != 32) throw NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_KEY)
                    val p = NostrCrypto.publicKey(secret)
                    held[Bytes.hex(p)] = secret.copyOf()
                    one.whose.getOrNull(i)?.let { byKey[Bytes.hex(p)] = it }
                    keys.add(p)
                }
                if (pad) {
                    if (stable) {
                        /* The salt, then the REQ's own day (never the day it is asked on: a REQ for an earlier day asked again
                         * the next day took other fillers, and the two laid side by side showed a relay which keys were real,
                         * iOS c2944757), then its secrets in their keys' order, then its place where it has no real key. */
                        val m = java.io.ByteArrayOutputStream()
                        m.write(salt)
                        if (salt.isNotEmpty()) m.write(u32(if (one.since >= 0) one.since / 86_400 else 0))
                        for (i in keys.indices.sortedBy { Bytes.hex(keys[it]) }) m.write(one.secrets[i])
                        if (one.secrets.isEmpty()) m.write(u32(at.toLong()))
                        material = m.toByteArray()
                    }
                    var n = 0
                    while (keys.size < ASK_KEYS) {
                        /* the filler's public key, its secret wiped where it was made: a stable one's is the key its check
                         * worked out, not worked out a second time (PERF-APP-05: forty-seven multiplications on the curve a REQ) */
                        val key = if (stable) {
                            stablePadKey(material, n)
                        } else {
                            val fresh = NostrCrypto.newKey()
                            try { NostrCrypto.publicKey(fresh) } finally { Bytes.wipe(fresh) }
                        }
                        n++
                        if (key == null) {
                            if (n < ASK_KEYS * 4) continue
                            throw NostrCrypto.Failure(NostrCrypto.Failure.Kind.BAD_KEY)
                        }
                        keys.add(key)
                    }
                    if (stable) keys.sortBy { Bytes.hex(it) } else keys.shuffle(java.security.SecureRandom())
                }
            } catch (e: NostrCrypto.Failure) {
                held.values.forEach { Bytes.wipe(it) }
                return null
            } finally {
                Bytes.wipe(material)
            }
            return Built(keys, held, byKey)
        }
    }

    /**
     * What [make] is handed for one REQ: the real keys' secrets, its `since`, whose each secret is (an Ecash ID's
     * index), and its `until` where given (a card box's look that reads past a flood of newer wraps, iOS b18/delivery).
     */
    class Wanted(val secrets: List<ByteArray>, val since: Long, val whose: List<Int> = emptyList(), val until: Long? = null)

    /** One REQ: its subscription, the keys it names in the order sent, how far back it reaches, and the newest second it asks for. */
    class Ask(val subscription: String, pubkeys: List<ByteArray>, val since: Long, val until: Long? = null) {
        /** Empty for a REQ not built yet: its keys are worked out when it is about to go ([built]). */
        var pubkeys: List<ByteArray> = pubkeys
            internal set

        /**
         * The real keys' hex, sorted, without the fillers: what a resume point is keyed on ([resumes]), as fillers made
         * fresh each listen (a card box's) would make every key new (review r2, MEDIUM 1; iOS `progressKey(realKeys:)`).
         */
        var realKeys: List<String> = emptyList()
            internal set
    }

    /** A delivery and the index of the ID whose key its wrap opened with, in place of `onPayment`. */
    var onPaymentFrom: ((body: String, index: Int) -> Unit)? = null

    /** For a one-relay inbox: each REQ, by its place in [asks], once the relay listening has ended it. */
    var onAskEnded: ((ask: Int) -> Unit)? = null

    /**
     * Wraps whose payment the page has handled already, by id (the Ecash ID's, CashuIdBridge: handed over at each open from
     * the page's memory, 08e-cashu-id.js `cidWraps`): neither opened nor handed on again. Set before [open]. A relay could
     * name a new wrap with one of these ids (an id is checked only as a wrap opens), and then that wrap is not read: only a
     * relay's own forgery, since the genuine wrap of that id was handled already (iOS NostrInbox `skipWraps`, Build 30).
     */
    var skipWraps: Set<String> = emptySet()

    /**
     * Where an inbox of several IDs' keys says the wrap's id too (the Ecash ID's): the payment, the index of the ID whose key
     * it opened with, and the wrap's id, in place of [onPaymentFrom] (iOS NostrInbox `onPaymentWrap`, Build 30).
     */
    var onPaymentWrap: ((body: String, index: Int, wrap: String) -> Unit)? = null

    /**
     * (Build 34) Every wrap addressed to one of this inbox's real keys, by its id, as it is read: opened or not, handled before
     * or not (the Ecash ID's: SOMETHING NEW's look takes only wraps this never saw as new, SomethingNew.wrapRead). (Build 34
     * audit M11) Only a wrap that is the event its id names: a relay could send a made-up event under a genuine wrap's id,
     * p-tagged to one of these keys, and the genuine one would then never be told as new. The id is the hash of the event's
     * own fields, so checking it (one SHA-256, no signature) is enough (iOS NostrInbox.swift `onWrapRead`).
     */
    var onWrapRead: ((wrap: String) -> Unit)? = null

    /** Whether [close] has run. */
    val isClosed: Boolean get() = closed

    /**
     * The relays this inbox listens on: every one of [NostrInbox.RELAYS], or the Ecash ID's day inbox's
     * [NostrInbox.LISTEN_RELAYS] (never relay.damus.io, iOS Build 30), or a test's own list. Set before [open].
     */
    var listenOn: List<String> = NostrInbox.RELAYS

    /**
     * For a one-relay inbox: relays (by host) tried only after every other one, so a card's box-0 look is not made at the
     * relay its hand-off look was just made at, where another relay is there (iOS NostrInbox `avoid`, review of b30
     * mailbox-fix L-c). Set before [open].
     */
    var avoid: Set<String> = emptySet()

    /** The relays (by host) this listen has opened so far, for a look after it to keep apart from ([avoid]). */
    val hostsTried: Set<String> get() = order.take(tried).map { relayKey(it) }.toSet()

    /**
     * Opened wrap IDs remembered across opens of a long-lived every-relay inbox (e.g. saved 24-hour request keys,
     * cap 5,000, matching iOS `requestSavedRemembered`). Main thread.
     */
    class Remembered(private val cap: Int = 5000) {
        private val ids = HashSet<String>()
        private val order = ArrayDeque<String>()

        fun contains(id: String): Boolean = id in ids

        fun remember(id: String) {
            if (id.isEmpty() || !ids.add(id)) return
            order.addLast(id)
            while (order.size > cap) ids.remove(order.removeFirst())
        }

        fun clear() {
            ids.clear()
            order.clear()
        }

        val size: Int get() = ids.size
    }

    /** Optional cross-open remembered wrap IDs (set before [open]). */
    var remembered: Remembered? = null

    /**
     * The most EVENTs one relay may send this inbox in one open, every REQ's pages together; past it, no further history
     * page is asked on that relay (live events and other relays are never dropped, matching iOS NostrInbox.swift `eventBudget`).
     * Null: no limit. Set before [open].
     */
    var eventBudget: Int? = null

    /** Whether an every-relay inbox reconnects dropped/failed relays with backoff and on route return. Set before [open]. */
    var reconnects: Boolean = false

    /** Random source for jittered reconnect backoff (overridable in tests). */
    internal var random: java.util.Random = java.security.SecureRandom()

    /** How many times a relay was reconnected (for tests). */
    var reconnected: Int = 0
        private set

    /** True when this reconnecting every-relay inbox answered open and is not closed, even while all relays wait to redial. */
    val waitsForARelay: Boolean get() = !closed && !oneRelay && reconnects && answeredManyOpen

    /** Called once: for an every-relay inbox when every relay it opened has ended every REQ or failed; for a one-relay inbox when its relay has. */
    var onEnded: (() -> Unit)? = null

    private var closed = false
    private var answeredManyOpen = false
    private val reconnectTries = HashMap<Int, Int>()
    private val pendingReconnect = HashMap<Int, String>()
    private val waitingReconnect = HashSet<Int>()
    private val waitGen = HashMap<Int, Int>()
    private val upSince = HashMap<Int, Long>()
    private val seen = HashSet<String>()

    /** REQs that went as filler alone because their keys could not be made: their ends hear nobody. */
    private val unasked = HashSet<Int>()

    /**
     * Whether every REQ went with its own keys: false once one went as filler alone, so a listen that ended is not taken
     * for every ID in it heard (CashuIdBridge answers the page 0, and the page asks those days again).
     */
    val everyAskAsked: Boolean get() = unasked.isEmpty()

    /**
     * The REQs this inbox closed itself at each relay place ([sendNextAsk]), and when it last sent a CLOSE there: a relay's
     * CLOSED for one of them, or a NOTICE just after one, is that relay answering the CLOSE, not refusing (iOS review of
     * 2026-11-20: every phone with two IDs or more sends CLOSE, and the answer dropped the relay).
     */
    private val closedByUs = HashMap<Int, HashSet<String>>()
    private val closeSentAt = HashMap<Int, Long>()

    /** The clock a NOTICE's nearness to a CLOSE is read by, in milliseconds (monotonic). Internal for a test. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /**
     * [seen] in the order it was filled, so a full one lets its oldest go rather than all at once: under a flood of
     * wraps it was emptied, and every relay's copy of a payment was handed on again (iOS NostrInbox.swift `seenOrder`,
     * review 2 of b19/till, round 2, C1).
     */
    private val seenOrder = ArrayDeque<String>()

    /**
     * For a one-relay inbox: how many relays must answer every REQ to its end before `open` answers true (a card box's
     * look that lets go of a Drop Off ID held after a restore asks two: one relay may have lost what the other kept).
     * Each is asked in turn, as the next is when one fails. Set before `open`.
     */
    var relaysWanted = 1

    /** How many relays have answered every REQ to its end so far. */
    var relaysEnded = 0
        private set

    /** The REQs a relay cut short (a full last page with more before it, [pageEnded]), by the relay's place and the REQ's. */
    private val cutBy = HashMap<Int, HashMap<Int, Long>>()

    /**
     * The REQs a relay's lines were dropped from ([EventCap]), by the relay's place: their own set, never merged with
     * [cutBy]'s seconds, so they stay cut whatever a later cut says. Asked again from their `since` (iOS a6b6405a).
     */
    private val droppedBy = HashMap<Int, HashSet<Int>>()

    /** For each REQ, by its place in [asks]: how many relays have ended it with nothing cut (`onAskEnded` once [relaysWanted]). */
    private val endedWhole = HashMap<Int, Int>()

    /** The relays that answered every REQ to its end, by place: only their cuts count. */
    private val endedPlaces = HashSet<Int>()

    /** The per-second EVENT cap, each relay's own. Internal for a test. */
    internal val eventCap = EventCap(label)

    /** How many EVENTs each relay sent that were handled (read, and counted for their page). Internal for a test. */
    internal val eventsBy = HashMap<Int, Int>()

    /**
     * The REQs cut short by a relay that is counted, each with the oldest second its last full page reached (the newest
     * of them across counted relays): a look asks again `until` just before it to read past what filled the pages.
     */
    val cutOldest: Map<Int, Long>
        get() {
            val all = HashMap<Int, Long>()
            for (place in endedPlaces) for ((ask, oldest) in cutBy[place] ?: emptyMap<Int, Long>()) all[ask] = maxOf(all[ask] ?: Long.MIN_VALUE, oldest)
            // a drop wins over any later cut: the REQ is asked again from its start
            for (place in endedPlaces) for (ask in droppedBy[place] ?: emptySet<Int>()) all[ask] = asks[ask].since
            for (place in endedPlaces) for (ask in resumedAt[place] ?: emptySet<Int>()) all[ask] = asks[ask].since
            return all
        }

    /** The REQs cut short by a counted relay, in order. */
    val cutAsks: List<Int> get() = cutOldest.keys.sorted()

    /** Whether what came back was cut short at any counted relay. */
    val cutShort: Boolean get() = cutAsks.isNotEmpty()

    /**
     * The relays of an every-relay inbox let go before they ended every REQ (a deadline, a CLOSED, a socket that failed or
     * never opened): nothing they hold was read, so a look that ended without them is not whole (NostrInbox.swift `letGo`,
     * review of b4/connections, M2).
     */
    private val letGo = HashSet<Int>()

    /** Whether an every-relay look ended without every relay it opened: some relay was let go before its end. */
    val endedShort: Boolean get() = letGo.isNotEmpty()

    /** The sockets, by the relay's place in this listen's list. */
    private val sockets = HashMap<Int, RelaySocket>()

    /** How many relays this inbox still has a socket to (a test). */
    val relaysListening: Int get() = sockets.size

    private var order: List<String> = emptyList()
    private var tried = 0
    private var answer: ((Boolean) -> Unit)? = null

    /** `open`'s answer while no relay of every one asked has listened yet (not `oneRelay`); answered no by a [close]. */
    private var manyAnswer: ((Boolean) -> Unit)? = null
    private val finished = HashMap<Int, HashSet<Int>>()
    private val sentAsks = HashMap<Int, Int>()
    private var opened = 0
    private val settled = HashSet<Int>()
    private var endedAll = false

    /** Which deadline is the live one: an older one that fires does nothing. */
    private var deadline = 0

    /** The clock the overall deadline is read on, in milliseconds (a test sets its own). */
    internal var now: () -> Long = { System.nanoTime() / 1_000_000 }

    /** When each relay tried came up, or last ended a page: [RELAY_OVERALL_MS] from here, whatever it streams. */
    private val triedAt = HashMap<Int, Long>()

    /** When each relay's socket came up in this listen: [RELAY_LISTEN_CEILING_MS] from here, whatever it ends. */
    private val upAt = HashMap<Int, Long>()

    /**
     * The ids of real wraps each relay sent in this listen, by its place, at most [MOST_IDS_READ] each: a page restarts that
     * relay's clock only with one not among them. Each relay's own, as iOS (review r3, R3-2): another relay sending the
     * same wraps is still sending new ones to this read.
     */
    private val idsRead = HashMap<Int, HashSet<String>>()

    /** Real wraps not read before in this listen, in each REQ's open page at each relay. */
    private val freshInPage = HashMap<Pair<Int, Int>, Int>()

    /** Bytes of real wraps each relay delivered since [triedAt]: each [BYTES_PER_GRACE] gives [BYTES_GRACE_MS] more. */
    private val realBytes = HashMap<Int, Long>()

    /** The oldest `created_at` of a real wrap read, by the relay's place and the REQ's. */
    private val readOldest = HashMap<Pair<Int, Int>, Long>()

    /** REQs asked `until` a resume point, by the relay's place: never heard whole there, asked again from `since`. */
    private val resumedAt = HashMap<Int, HashSet<Int>>()

    /** EVENTs for each REQ's page still open at each relay: past [LIMIT] the relay is overfilling it, and let go. */
    private val pageEvents = HashMap<Pair<Int, Int>, Int>()

    /**
     * One more EVENT for REQ `index`'s open page at `relay`; true, and the relay let go with the REQ not read whole, where
     * that is [LIMIT] + 1 (iOS round 4): an honest relay ends a page at its limit, and one that streams on would hold the
     * read for as long as its bytes buy.
     */
    private fun overfilled(relay: Int, index: Int): Boolean {
        if (relay < 0 || finished[relay]?.contains(index) == true) return false
        val n = (pageEvents[relay to index] ?: 0) + 1
        pageEvents[relay to index] = n
        if (n <= LIMIT) return false
        Log.line("[foxy] $label: a relay sent more than a page without ending it; let go")
        droppedBy.getOrPut(relay) { HashSet() }.add(index)
        val socket = sockets[relay] ?: return true
        if (oneRelay) relayLost(relay) else drop(socket, relay)
        return true
    }

    /** Each relay's address, by its place in this listen. */
    private val urlAt = HashMap<Int, String>()

    /**
     * The [resumes] key of REQ `index` at the relay at `place`: its address and a hash of the REQ's real keys (never its
     * fillers), since and until. None for an every-relay inbox (iOS guards on the one relay too).
     */
    private fun resumeKey(place: Int, index: Int): String? {
        if (!oneRelay) return null
        val url = urlAt[place] ?: return null
        val a = asks[index]
        if (a.realKeys.isEmpty()) return null
        val d = java.security.MessageDigest.getInstance("SHA-256")
        for (k in a.realKeys) d.update(k.toByteArray(Charsets.UTF_8))
        d.update("|${a.since}|${a.until}".toByteArray(Charsets.UTF_8))
        return url + "|" + Bytes.hex(d.digest())
    }

    /** `newest`: the newest `created_at` in the page being read: where it is the oldest too, the whole page sat in one second. */
    private class Paging(var count: Int = 0, var oldest: Long = Long.MAX_VALUE, var newest: Long = Long.MIN_VALUE, var until: Long? = null, var asked: Int = 1)

    private val paging = HashMap<Pair<Int, Int>, Paging>()

    /**
     * Ask the relays; `done(true)` once listening (for a one-relay inbox: once its
     * relay has ended every REQ), `done(false)` when none will. An open still
     * waiting when the inbox closes is answered no, once, on the next turn. Main thread.
     */
    fun open(done: (Boolean) -> Unit) {
        if (closed) return done(false)
        val urls = NostrDelivery.relays(listenOn.take(NostrInbox.MOST_RELAYS))
        if (urls.isEmpty()) return done(false)
        if (oneRelay) {
            // in a random order, the ones [avoid] names last
            order = ordered(urls, avoid, java.security.SecureRandom())
            tried = 0
            answer = done
            tryNextRelay()
            return
        }
        var left = urls.size
        manyAnswer = done
        if (reconnects) reconnecting.add(this)
        val report: (Boolean) -> Unit = { ok ->
            val waiting = manyAnswer
            if (!closed && waiting != null) {
                if (ok) {
                    manyAnswer = null
                    answeredManyOpen = true
                    waiting(true)
                } else {
                    left--
                    if (left == 0) {
                        manyAnswer = null
                        waiting(false)
                    }
                }
            }
        }
        opened = urls.size
        for ((place, url) in urls.withIndex()) start(url, place, report)
    }

    /** The next relay of this listen's random order, on a circuit of its own; with none left, a listen still waiting hears none would. */
    private fun tryNextRelay() {
        if (closed) return
        if (tried >= order.size) {
            Log.line("[foxy] $label: no relay left to ask")
            val waiting = answer
            answer = null
            // (a look that wanted more relays than would answer: true where one did, and `relaysEnded` says how many)
            waiting?.invoke(relaysEnded > 0)
            return
        }
        val place = tried
        tried++
        finished.remove(place)
        deadline++
        triedAt.remove(place)
        realBytes.remove(place)
        start(order[place], place) { ok -> if (!closed && !ok) tryNextRelay() }
    }

    /** From now, [RELAY_DEADLINE_MS] for the relay at `place` to end its next REQ or send the next wrap, while the listen waits. */
    private fun armDeadline(place: Int) {
        val mine = ++deadline
        // never past the relay's overall deadline (RT-AND5)
        val grace = BYTES_GRACE_MS * (realBytes[place] ?: 0L) / BYTES_PER_GRACE
        val t = now()
        val page = triedAt[place]?.let { minOf(RELAY_OVERALL_MS + grace, PAGE_CEILING_MS) - (t - it) } ?: RELAY_DEADLINE_MS
        // and never past its ceiling for the whole listen (review r2, LOW 1)
        val left = upAt[place]?.let { minOf(page, RELAY_LISTEN_CEILING_MS - (t - it)) } ?: page
        after(left.coerceIn(0L, RELAY_DEADLINE_MS)) {
            main(Runnable {
                if (closed || mine != deadline || answer == null || sockets[place] == null) return@Runnable
                Log.line("[foxy] $label: the relay did not end every REQ in time")
                relayLost(place)
            })
        }
    }

    /* Each relay of an every-relay look that reports its end (the ANY WALLET keys', the copies'), a clock: [RELAY_DEADLINE_MS]
     * from its socket coming up, and again from each end or real wrap, and [RELAY_OVERALL_MS] in all, to end every REQ, or it is
     * let go (settled, its cuts not counted). One relay that never ended held the look's end for ever (NostrInbox.swift
     * `armManyDeadline`, neon audit REL-CONN-03). */
    private val manyGen = HashMap<Int, Int>()
    /** When each relay's page began: its socket coming up, then each end (the overall clock starts again per page, M2). */
    private val manyPageAt = HashMap<Int, Long>()

    /** `page`: a page has ended there, so its overall clock starts again too. */
    private fun armMany(place: Int, page: Boolean = false) {
        if (oneRelay || onEnded == null) return
        val mine = (manyGen[place] ?: 0) + 1
        manyGen[place] = mine
        if (page || manyPageAt[place] == null) manyPageAt[place] = now()
        val began = manyPageAt[place] ?: now()
        val left = minOf(RELAY_DEADLINE_MS, RELAY_OVERALL_MS - (now() - began)).coerceAtLeast(0L)
        after(left) {
            main(Runnable {
                if (closed || manyGen[place] != mine) return@Runnable
                val socket = sockets[place] ?: return@Runnable
                Log.line("[foxy] $label: a relay did not end its REQs in time; let go")
                drop(socket, place)
            })
        }
    }

    private fun endMany(place: Int) {
        manyGen[place] = (manyGen[place] ?: 0) + 1
    }

    /** One relay: its socket, and every REQ on it (queued until the socket is up). `report` once, with whether it came up. */
    private fun start(url: String, place: Int, report: (Boolean) -> Unit) {
        var socket: RelaySocket? = null
        var up = false
        var reported = false
        fun once(ok: Boolean) {
            if (reported) return
            reported = true
            report(ok)
        }
        val listener = object : RelayListener {
            override fun opened() {
                main(Runnable {
                    val s = socket
                    if (closed || s == null || sockets[place] !== s) return@Runnable
                    up = true
                    // the overall clock starts here, once the circuit and the handshake are done (L1, REVIEW-rt2)
                    val t = now()
                    triedAt[place] = t
                    upAt[place] = t
                    upSince[place] = t
                    realBytes.remove(place)
                    if (oneRelay && answer != null) armDeadline(place)
                    armMany(place)
                    once(true)
                })
            }

            override fun text(message: String) {
                main(Runnable { if (sockets[place] === socket) line(message, place) })
            }

            override fun ended(why: String) {
                main(Runnable {
                    val s = socket
                    if (closed || s == null || sockets[place] !== s) return@Runnable
                    if (!up) {
                        if (!oneRelay && reconnects) {
                            Log.line("[foxy] $label: a relay would not take the ask ($why); will retry")
                            releaseSocketForReconnect(s, place, url)
                            once(false)
                        } else {
                            // given up for this listen, at once and once; the other relays go on
                            Log.line("[foxy] $label: a relay would not take the ask ($why); left for this listen")
                            drop(s, place)
                            once(false)
                        }
                    } else if (oneRelay) {
                        relayLost(place)
                    } else if (reconnects) {
                        Log.line("[foxy] $label: a relay stopped listening ($why); will retry")
                        releaseSocketForReconnect(s, place, url)
                    } else {
                        drop(s, place)
                    }
                })
            }
        }
        val made = connect(url, MintCircuit.label(null), listener)
        if (made == null) {
            if (!oneRelay && reconnects) {
                main(Runnable {
                    once(false)
                    reconnectLater(place, url)
                })
            } else {
                if (!oneRelay) {
                    settled.add(place)
                    if (place !in endedPlaces) letGo.add(place)
                }
                main(Runnable {
                    endedCheck()
                    once(false)
                })
            }
            return
        }
        socket = made
        sockets[place] = made
        urlAt[place] = url
        eventsBy.remove(place)
        for (i in asks.indices) paging[place to i] = Paging(until = asks[i].until)
        val first = minOf(asks.size, mostOpen)
        sentAsks[place] = first
        for (i in 0 until first) {
            val a = built(i)
            made.send(ask(a.subscription, a.pubkeys, a.since, untilAt(place, i), LIMIT))
        }
    }

    /**
     * REQ `index`, built now if it was left for later: its keys worked out, its secrets held from here on. One whose
     * secret is not a key (it never is: they are the seed's) goes as filler alone, its IDs not heard, and the log says so.
     */
    private fun built(index: Int): Ask {
        val one = unbuilt.remove(index) ?: return asks[index]
        try {
            val b = reqKeys(one, pad, stablePads, padSalt, index)
            if (b == null) {
                // its keys were not asked: its end is no end for the IDs it was to carry (`onAskEnded` is not called)
                unasked.add(index)
                Log.line("[foxy] $label: a REQ's keys could not be made; sent as filler, its IDs not heard")
            }
            val made = b ?: reqKeys(Wanted(emptyList(), one.since, until = one.until), pad)
            if (made != null) {
                secrets.putAll(made.held)
                whose.putAll(made.byKey)
                asks[index].pubkeys = made.keys
                asks[index].realKeys = b?.held?.keys?.sorted() ?: emptyList()
            }
        } finally {
            one.secrets.forEach { Bytes.wipe(it) }
        }
        return asks[index]
    }

    /** Let go of one relay's socket for the rest of this listen. */
    private fun drop(socket: RelaySocket, place: Int) {
        socket.close()
        if (sockets[place] === socket) sockets.remove(place)
        endMany(place)
        if (!oneRelay && place !in endedPlaces) letGo.add(place)
        paging.keys.removeAll { it.first == place }
        if (!oneRelay) {
            settled.add(place)
            endedCheck()
        }
    }

    /** Close a relay's socket and schedule a backoff redial (every-relay [reconnects] mode). Main thread. */
    private fun releaseSocketForReconnect(socket: RelaySocket, place: Int, url: String) {
        socket.close()
        if (sockets[place] === socket) sockets.remove(place)
        endMany(place)
        paging.keys.removeAll { it.first == place }
        finished.remove(place)
        eventsBy.remove(place)
        reconnectLater(place, url)
    }

    /** Schedule a jittered backoff redial for `place` (matching [NostrInbox.reconnectLater]). Main thread. */
    private fun reconnectLater(place: Int, url: String) {
        if (closed || oneRelay || !reconnects || !waitingReconnect.add(place)) return
        pendingReconnect[place] = url
        val gen = waitGen[place] ?: 0
        val since = upSince.remove(place)
        if (since != null && now() - since >= NostrInbox.HEALTHY_FOR_MS) reconnectTries[place] = 0
        val n = reconnectTries[place] ?: 0
        reconnectTries[place] = n + 1
        val ms = NostrInbox.reconnectWaitMs(n, random)
        Log.line("[foxy] $label: a relay is asked again in ${ms / 1000}s")
        after(ms) {
            main(Runnable {
                if ((waitGen[place] ?: 0) != gen) return@Runnable
                waitingReconnect.remove(place)
                pendingReconnect.remove(place)
                if (closed || sockets[place] != null) return@Runnable
                reconnected++
                start(url, place) {}
            })
        }
    }

    /** Route opened: redial every relay waiting in backoff immediately with fresh tries. Main thread. */
    fun routeCameBack() {
        if (closed || oneRelay || !reconnects) return
        for ((place, url) in pendingReconnect.toList()) {
            waitGen[place] = (waitGen[place] ?: 0) + 1
            waitingReconnect.remove(place)
            pendingReconnect.remove(place)
            reconnectTries[place] = 0
            if (sockets[place] != null) continue
            reconnected++
            start(url, place) {}
        }
    }

    /** An every-relay inbox's `onEnded`, once every relay it opened has ended or failed and one has ended. */
    private fun endedCheck() {
        if (oneRelay || !endedAll || opened == 0 || settled.size < opened) return
        val ended = onEnded ?: return
        onEnded = null
        ended()
    }

    /** The one relay was listening and is no longer (its socket ended, or it refused): let go, and the next one tried. */
    private fun relayLost(place: Int) {
        if (!oneRelay || closed) return
        val socket = sockets[place] ?: return
        // how far back it read each REQ it had not ended: this relay resumes there at the next listen (never another relay)
        for (i in asks.indices) {
            if (finished[place]?.contains(i) == true) continue
            // a REQ dropped or cut here is asked again from its start, not resumed, and an older point for it goes (iOS round 4)
            if (droppedBy[place]?.contains(i) == true || cutBy[place]?.containsKey(i) == true) {
                resumeKey(place, i)?.let { k -> synchronized(resumes) { resumes.remove(k) } }
                continue
            }
            val oldest = readOldest[place to i] ?: continue
            val key = resumeKey(place, i) ?: continue
            synchronized(resumes) { resumes[key] = minOf(resumes[key] ?: Long.MAX_VALUE, oldest) }
        }
        Log.line("[foxy] $label: the relay stopped answering; trying another")
        drop(socket, place)
        tryNextRelay()
    }

    /**
     * The `until` REQ `index` goes with at `place` (built, about to be sent): its own, or where this same relay was let go
     * of it part read at an earlier listen, the oldest second it had sent ([resumes]). A REQ asked so is dropped at this
     * relay, so it is never heard whole. Noted on its page, which pages on from there.
     */
    private fun untilAt(place: Int, index: Int): Long? {
        val own = asks[index].until
        val key = resumeKey(place, index)
        val resume = key?.let { synchronized(resumes) { resumes[it] } }
        val until = if (resume == null) own else {
            resumedAt.getOrPut(place) { HashSet() }.add(index)
            Log.line("[foxy] $label: a relay resumes a REQ where it was let go")
            if (own == null) resume else minOf(own, resume)
        }
        paging[place to index]?.until = until
        return until
    }

    private fun send(place: Int, text: String) {
        if (!closed) sockets[place]?.send(text)
    }

    /**
     * The relay at `relay` said EOSE to the REQ at `index`: when the page it just
     * sent was full and reached back no further than that REQ's `since`, the next
     * page is asked for, up to before its oldest wrap (the same second once more,
     * if a whole page sat in it), at most `pages` in all. True when one was asked.
     */
    private fun pageEnded(relay: Int, index: Int): Boolean {
        val p = paging[relay to index] ?: return false
        val full = p.count >= LIMIT
        val oldest = p.oldest
        val newest = p.newest
        val since = asks[index].since
        p.count = 0
        p.oldest = Long.MAX_VALUE
        p.newest = Long.MIN_VALUE
        if (!full) return false
        /* A full page that is not read to its end is a cut answer, and the look says so (`cutBy`): with no page left to ask,
         * and also where the relay's ceiling was filled by wraps too large to read ([took] counts them, but they say no
         * second), by a page whose wraps all sat in one second (stepped past below: what else sat in it is not read), or by one
         * that reached `since` itself. Each was taken for the whole answer, and the Ecash ID's listen marked every ID of that
         * REQ heard (iOS 1f3a3cd2, red team M9.1, EID-S4). Where several cut one REQ, the newest second counts. */
        val cut = { at: Long -> cutBy.getOrPut(relay) { HashMap() }.merge(index, at) { a, b -> maxOf(a, b) } }
        if (oldest == Long.MAX_VALUE || oldest <= since) {
            cut(if (oldest == Long.MAX_VALUE) since else oldest)
            return false
        }
        val sameSecond = newest == oldest || p.until?.let { oldest >= it } == true
        if (sameSecond) cut(oldest)
        if (p.asked >= pages) {
            cut(oldest)
            return false
        }
        // and no more than the budget from one relay in one open (`eventBudget`, iOS NostrInbox.swift:1255-1258)
        val budget = eventBudget
        if (budget != null && (eventsBy[relay] ?: 0) >= budget) {
            Log.line("[foxy] $label: $budget wraps from one relay this open; not asking further back")
            return false
        }
        /* a page whose wraps all sat in one second, the first page's too, is asked past that second: asked again `until` it,
         * the same page would come back, as a relay can be asked no finer than a second (iOS b18/delivery 85017621) */
        val until = if (sameSecond) oldest - 1 else oldest
        if (until <= since) return false
        p.until = until
        p.asked++
        send(relay, ask(asks[index].subscription, asks[index].pubkeys, since, until, LIMIT))
        return true
    }

    /**
     * (outside audit #3 M6; iOS 2fa3039a `stayOpen`) The first this many REQs stay open once they end, whatever waits (the
     * Ecash ID's today's keys, sent first: CashuID.listenAsks): they listen on for a payment made while Foxy is in front. At
     * most half of `mostOpen`, so the REQs that wait still go, the rest of the slots in turn. Set before [open].
     */
    var stayOpen = 0

    /** [stayOpen], held to half of `mostOpen` (none where only one REQ may be open). */
    private val keptOpen: Int get() = if (mostOpen >= 2) minOf(maxOf(0, stayOpen), mostOpen / 2) else 0

    /**
     * While REQs wait their turn at `relay`, the one that just ended is closed and the next goes; the last ones sent stay open,
     * and so does one of the first [keptOpen], which frees no slot.
     */
    private fun sendNextAsk(after: Int, relay: Int) {
        val sent = sentAsks[relay] ?: asks.size
        if (sent >= asks.size || sockets[relay] == null) return
        if (after < keptOpen) return
        sentAsks[relay] = sent + 1
        val next = built(sent)
        closedByUs.getOrPut(relay) { HashSet() }.add(asks[after].subscription)
        closeSentAt[relay] = clock()
        send(relay, "[\"CLOSE\",\"${asks[after].subscription}\"]")
        send(relay, ask(next.subscription, next.pubkeys, next.since, untilAt(relay, sent), LIMIT))
    }

    /**
     * Whether a NOTICE from `relay` is its answer to a CLOSE this inbox sent there: it names one of the REQs this inbox
     * closed, or it came within [CLOSE_ANSWER_MS] of the last CLOSE. Relays word these as they like ("subscription
     * closed", "CLOSE: no such subscription"), so the words are not read beyond a subscription's name.
     */
    private fun noticeAnswersClose(parts: List<*>, relay: Int): Boolean {
        val at = closeSentAt[relay] ?: return false
        val text = parts.getOrNull(1)?.toString() ?: ""
        if (closedByUs[relay]?.any { text.contains(it) } == true) return true
        return clock() - at < CLOSE_ANSWER_MS
    }

    /**
     * One line from a relay. An EVENT for one of this inbox's subscriptions may be
     * a delivery; an EOSE may ask for the next page, end a REQ and send the next;
     * a CLOSED moves a one-relay inbox on, as a NOTICE does while it still waits
     * for its REQs' ends; everything else is ignored. `relay`: the relay's place,
     * -1 where no page is followed. Main thread.
     */
    fun took(text: String, relay: Int = -1) {
        if (closed) return
        if (EventCap.isEventLine(text) && !eventCap.within(relay)) {
            // over the second's allowance: dropped, and its REQ at this relay (every REQ, where that cannot be told) not read whole
            if (relay >= 0) {
                val named = EventCap.eventSubscription(text)?.let { sub -> askAt[sub] }
                droppedBy.getOrPut(relay) { HashSet() }.addAll(named?.let { listOf(it) } ?: asks.indices)
            }
            return
        }
        if (text.length > NostrInbox.LARGEST_PAYMENT || text.toByteArray(Charsets.UTF_8).size > NostrInbox.LARGEST_PAYMENT) {
            /* one that is not a plain `["EVENT"` was neither counted by the cap nor for its page: an honest relay never
             * escapes a message's name, so every REQ at that relay is taken as not read whole (RT-X2) */
            if (relay >= 0 && !EventCap.isEventLine(text)) {
                droppedBy.getOrPut(relay) { HashSet() }.addAll(asks.indices)
                return
            }
            /* Too large to read, but the relay's limit counted it: so does its page. One such wrap and the limit less one of
             * small ones read as a page not full, and the answer as whole (iOS 1f3a3cd2, red team EID-S4). */
            if (relay >= 0 && pages > 1) {
                val sub = EventCap.eventSubscription(text)
                val index = sub?.let { askAt[it] } ?: -1
                if (sub != null && index >= 0) {
                    if (overfilled(relay, index)) return
                    paging.getOrPut(relay to index) { Paging() }.count++
                    eventsBy[relay] = (eventsBy[relay] ?: 0) + 1
                }
            }
            return
        }
        val parts = try {
            Json.parse(text) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return
        /* An EVENT whose name was written escaped (`"\u0045VENT"`) got past the cap, which reads the raw text: dropped, and
         * every REQ at its relay taken as not read whole, as a line over the cap is (RT-X2). Honest relays never escape it. */
        if (parts.firstOrNull() == "EVENT" && !EventCap.isEventLine(text)) {
            if (relay >= 0) droppedBy.getOrPut(relay) { HashSet() }.addAll(asks.indices)
            return
        }
        // a NOTICE answering this inbox's own CLOSE is no refusal
        if (parts.firstOrNull() == "NOTICE" && relay >= 0 && noticeAnswersClose(parts, relay)) return
        // a NOTICE while an ID's listen waits for its REQs' ends is a refusal (a relay over its limits says so)
        if (parts.firstOrNull() == "NOTICE" && oneRelay && relay >= 0 && answer != null && sockets[relay] != null) {
            Log.line("[foxy] $label: the relay sent a notice before ending every REQ; trying another")
            relayLost(relay)
            return
        }
        if (parts.size < 2) return
        val sub = parts[1] as? String ?: return
        val index = askAt[sub] ?: return
        when (parts[0]) {
            "EOSE" -> {
                // an end for a REQ this relay was not sent yet is no end
                if (relay >= 0 && index >= (sentAsks[relay] ?: asks.size)) return
                // the page ended: the next one, if asked, is counted from nothing
                if (relay >= 0) pageEvents.remove(relay to index)
                val fresh = if (relay >= 0) freshInPage.remove(relay to index) ?: 0 else 0
                val more = pages > 1 && relay >= 0 && pageEnded(relay, index)
                if (relay < 0 || sockets[relay] == null) return
                if (oneRelay && answer != null) {
                    /* The relay's overall clock starts again (iOS's rule, review r3, R3-1) at a REQ's first end, empty or not
                     * (most end empty: one clock for them all cut an honest relay at 120 s), and at a page end that asks
                     * the next page only where the page held real wraps not read before at this relay (review r2, LOW 1).
                     * An EOSE again for a REQ already ended never does. The listen ceiling bounds the rest. */
                    if ((fresh > 0 && more) || (!more && finished[relay]?.contains(index) != true)) {
                        triedAt[relay] = now()
                        realBytes.remove(relay)
                    }
                    armDeadline(relay)
                }
                // an every-relay look's relay that ends a REQ is answering: its clock starts again
                if (!oneRelay && manyGen.containsKey(relay)) armMany(relay, page = true)
                if (more) return
                if (!finished.getOrPut(relay) { HashSet() }.add(index)) return
                // this relay ended the REQ: nothing of it left to resume there
                resumeKey(relay, index)?.let { k -> synchronized(resumes) { resumes.remove(k) } }
                /* A REQ is heard once [relaysWanted] relays have each ended it whole: never where this relay cut it short (its
                 * day is asked again), and not at the first relay where more are wanted (iOS 1f3a3cd2, red team M9.1, EID-S3, EID-S4). */
                if (oneRelay && index !in unasked && cutBy[relay]?.containsKey(index) != true && droppedBy[relay]?.contains(index) != true &&
                    resumedAt[relay]?.contains(index) != true) {
                    val n = (endedWhole[index] ?: 0) + 1
                    endedWhole[index] = n
                    if (n == relaysWanted) onAskEnded?.invoke(index)
                }
                sendNextAsk(index, relay)
                if (finished[relay]?.size != asks.size) return
                if (oneRelay) {
                    relaysEnded++
                    endedPlaces.add(relay)
                    // (more relays wanted, and one left to ask: this one is let go and the next asked the same)
                    val socket = sockets[relay]
                    if (answer != null && relaysEnded < relaysWanted && tried < order.size && socket != null) {
                        deadline++
                        drop(socket, relay)
                        tryNextRelay()
                        return
                    }
                    onEnded?.let {
                        onEnded = null
                        it()
                    }
                    answer?.let { waiting ->
                        deadline++
                        answer = null
                        waiting(true)
                    }
                } else {
                    endedAll = true
                    endedPlaces.add(relay)
                    settled.add(relay)
                    endMany(relay)
                    endedCheck()
                }
                return
            }
            "CLOSED" -> {
                // the answer to this inbox's own CLOSE, or a CLOSED for a REQ this relay was not sent: nothing refused
                if (relay >= 0 && (closedByUs[relay]?.contains(sub) == true || index >= (sentAsks[relay] ?: asks.size))) return
                /* An every-relay inbox's relay that closed a REQ is listening for nothing on it: let go (settled), as iOS. It kept
                 * the socket, and the look never heard that relay's end (NostrInbox.swift, neon audit REL-CONN-03). */
                if (relay >= 0) {
                    if (oneRelay) {
                        relayLost(relay)
                    } else if (reconnects) {
                        sockets[relay]?.let { s ->
                            Log.line("[foxy] $label: a relay closed a REQ; will retry")
                            val url = urlAt[relay]
                            if (url != null) releaseSocketForReconnect(s, relay, url) else drop(s, relay)
                        }
                    } else {
                        sockets[relay]?.let { Log.line("[foxy] $label: a relay closed a REQ; let go"); drop(it, relay) }
                    }
                }
                return
            }
            "EVENT" -> {}
            else -> return
        }
        if (parts.size < 3) return
        val wrap = NostrEvent.fromJson(parts[2]) ?: return
        /* a wrap streaming in is the relay answering: the deadline starts again, but only for one that is a wrap, kind 1059
         * with its own id; an EVENT of nothing every 29 s held the listen for good (RT-AND5, iOS NostrInbox.swift:803) */
        val wrapShaped = wrap.kind == 1059 && NostrEvent.withId(wrap).id == wrap.id
        /* a real wrap for this REQ (one of its keys named): its bytes give the relay more time, and its second is how far
         * back this relay has read the REQ ([resumes]) */
        /* The keys the wrap names: NIP-59 wraps carry one, another wallet's may carry more, and any of this inbox's counts,
         * the first few only (FOXY-MED-89; iOS reads the first alone, NostrInbox.swift `took`). */
        val named = namedKey(wrap)
        if (relay >= 0 && wrapShaped) {
            if (named != null && asks[index].pubkeys.any { Bytes.hex(it) == named }) {
                realBytes[relay] = (realBytes[relay] ?: 0L) + text.length
                val ids = idsRead.getOrPut(relay) { HashSet() }
                if (ids.size < MOST_IDS_READ && ids.add(wrap.id)) freshInPage.merge(relay to index, 1, Int::plus)
                readOldest[relay to index] = minOf(readOldest[relay to index] ?: Long.MAX_VALUE, wrap.createdAt)
            }
        }
        if (overfilled(relay, index)) return
        if (oneRelay && relay >= 0 && answer != null && sockets[relay] != null && wrapShaped) armDeadline(relay)
        if (!oneRelay && relay >= 0 && sockets[relay] != null && wrapShaped && manyGen.containsKey(relay)) armMany(relay)
        // counted for the page whether or not it opens: the relay's limit counts every wrap it sends
        if (relay >= 0 && pages > 1) {
            val p = paging.getOrPut(relay to index) { Paging() }
            p.count++
            p.oldest = minOf(p.oldest, wrap.createdAt)
            p.newest = maxOf(p.newest, wrap.createdAt)
        }
        if (relay >= 0) eventsBy[relay] = (eventsBy[relay] ?: 0) + 1
        wrapRead(wrap, named)
        /* Every relay sends the same wrap: one that has opened is not opened again. An id
         * is remembered only once its wrap has opened and checked out, so a relay sending
         * a wrap that only claims the id cannot make the genuine one drop as a copy. */
        if (wrap.id.isEmpty() || wrap.id in seen || remembered?.contains(wrap.id) == true) return
        // and one the page has handled already, on an earlier open ([skipWraps]): counted for its page above, not read again
        if (wrap.id.lowercase() in skipWraps) return
        // the key the wrap names; an inbox of one key tries that key whatever it names
        val key = named?.takeIf { secrets[it] != null } ?: secrets.keys.singleOrNull() ?: return
        val secret = secrets[key] ?: return
        if (opening != null) {
            startOpening(wrap, key, named, relay)
            return
        }
        val rumor = NostrEvent.unwrap(wrap, secret) ?: return
        opened(rumor, wrap, named)
    }

    /**
     * A relay's lines in the order it sent them, while one of its wraps is being opened ([opening]): the next line, an EOSE
     * or a CLOSED included, is read only once that wrap has been handed on (iOS `took`'s `then`, RT-X2c). Without this a
     * card's look answered and closed at the EOSE before its wrap had opened, and the wrap was dropped (review of b4/pay,
     * H1); an Ecash ID's day was said heard with its wrap still opening. Main thread.
     */
    private val relayHeld = HashSet<Int>()
    private val relayWaiting = HashMap<Int, ArrayDeque<String>>()
    private val relayWaitingBytes = HashMap<Int, Long>()

    /** One line from relay `relay`'s socket: read now, or after the wrap that relay is waiting on. Main thread. */
    internal fun line(text: String, relay: Int) {
        if (closed) return
        if (relay in relayHeld) {
            val q = relayWaiting.getOrPut(relay) { ArrayDeque() }
            val bytes = (relayWaitingBytes[relay] ?: 0L) + text.length
            /* (outside audit #3 M10) a relay that streams while one of its wraps opens is held to [MOST_WAITING_LINES] lines and
             * [MOST_WAITING_BYTES]: past them it is let go for this listen, as a relay whose socket ended (its REQs not
             * ended there: never heard on it), and what it queued goes with it */
            if (q.size >= MOST_WAITING_LINES || bytes > MOST_WAITING_BYTES) return overflowed(relay)
            q.addLast(text)
            relayWaitingBytes[relay] = bytes
            return
        }
        took(text, relay)
    }

    /** (outside audit #3 M10) Relay `relay` queued too much behind an opening wrap: let go, its lines with it. Main thread. */
    private fun overflowed(relay: Int) {
        relayWaiting.remove(relay)
        relayWaitingBytes.remove(relay)
        val s = sockets[relay]
        Log.line("[foxy] $label: a relay sent too much while a wrap opened; left for this listen")
        if (s == null) return
        if (oneRelay) relayLost(relay) else drop(s, relay)
    }

    /** Relay `relay`'s wrap is handed on: its next lines are read, until another wrap holds it. Main thread. */
    private fun release(relay: Int) {
        relayHeld.remove(relay)
        while (!closed && relay !in relayHeld) {
            val next = relayWaiting[relay]?.removeFirstOrNull() ?: break
            relayWaitingBytes[relay] = maxOf(0L, (relayWaitingBytes[relay] ?: 0L) - next.length)
            took(next, relay)
        }
        if (relayWaiting[relay]?.isEmpty() == true) {
            relayWaiting.remove(relay)
            relayWaitingBytes.remove(relay)
        }
    }

    /**
     * Wrap ids being opened, with the copies of each from other relays that came meanwhile (review of b4/pay, M1): a copy
     * is not opened beside the first. Once the first is handed on, a copy whose id has opened is dropped; one whose id did
     * not open (a wrap that only claimed it) is opened in turn, so a relay sending a false copy first cannot make the
     * genuine one drop.
     */
    private val beingOpened = HashMap<String, ArrayList<Parked>>()

    private class Parked(val wrap: NostrEvent.Event, val key: String, val named: String?, val relay: Int)

    /** A wrap to open on [opening], its relay held until it is handed on. Main thread. */
    private fun startOpening(wrap: NostrEvent.Event, key: String, named: String?, relay: Int) {
        val off = opening ?: return
        if (relay >= 0) relayHeld.add(relay)
        val copies = beingOpened[wrap.id]
        if (copies != null) {
            copies.add(Parked(wrap, key, named, relay))
            return
        }
        beingOpened[wrap.id] = ArrayList()
        val secret = secrets[key]
        if (secret == null) {
            finishOpening(null, wrap, key, named, relay)
            return
        }
        /* Opened on [opening], with a copy of the key's secret wiped there once used; then, on main, handed on only if the
         * inbox is still open, the key still held, and no relay's copy of the same wrap opened first. */
        val copy = secret.copyOf()
        off(Runnable {
            /* anything it throws is a wrap that did not open: its relay is always released (review of b4/pay, R2-2) */
            val rumor = try { unwrapping(wrap, copy) } catch (e: Throwable) { null } finally { Bytes.wipe(copy) }
            main(Runnable { finishOpening(rumor, wrap, key, named, relay) })
        })
    }

    private fun finishOpening(rumor: NostrEvent.Event?, wrap: NostrEvent.Event, key: String, named: String?, relay: Int) {
        val copies = beingOpened.remove(wrap.id) ?: ArrayList()
        if (!closed && rumor != null && secrets[key] != null && wrap.id !in seen && remembered?.contains(wrap.id) != true) opened(rumor, wrap, named)
        /* The parked copies first, then this relay's next lines: released first, a relay streaming fakes with the id put
         * its next fake in front of a real copy parked from another relay, and held that relay, its EOSE too, while it
         * streamed (review of b4/pay, R2-1). */
        for (c in copies) {
            if (closed || wrap.id in seen) {
                if (c.relay >= 0) release(c.relay)
            } else {
                if (c.relay >= 0) relayHeld.remove(c.relay)
                startOpening(c.wrap, c.key, c.named, c.relay)
                if (c.relay >= 0 && c.relay !in relayHeld) release(c.relay)
            }
        }
        // (a relay's own lines wait while it is held, so no copy parked here is from it)
        if (relay >= 0) release(relay)
    }

    /**
     * [onWrapRead] for a wrap to one of this inbox's keys that is the event its id names (audit M11), and (outside audit #3
     * AND-H5, beyond iOS) a kind 1059 signed by its own key (BIP-340): a relay holding a genuine wrap's fields could otherwise
     * send them under a signature of its own making and have the genuine wrap marked read, never news. Each id is checked once
     * ([wrapsTold]: every relay sends the same wrap). Main thread.
     */
    private fun wrapRead(wrap: NostrEvent.Event, named: String?) {
        val told = onWrapRead ?: return
        if (wrap.id.isEmpty() || wrap.kind != 1059 || named == null || secrets[named] == null) return
        val id = wrap.id.lowercase(java.util.Locale.ROOT)
        if (id in wrapsTold) return
        if (!NostrEvent.verified(wrap)) return
        wrapsTold.add(id)
        told(id)
    }

    /** The wrap ids [wrapRead] has told, checked (a genuine wrap's id, once it is told, needs no second check), oldest first. */
    private val wrapsTold = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val added = super.add(element)
            if (size > SEEN_CAP) remove(first())
            return added
        }
    }

    /**
     * (Build 34, wake-collect) Wraps SOMETHING NEW's look was sent in the background and kept sealed (SomethingNew.heldNow),
     * opened now, before any relay is asked (iOS NostrInbox.swift `takeKept`): each is read as a line of this inbox's first
     * REQ with no relay and no page, so it is opened, checked and handed on exactly as a relay's would be, once ([seen]);
     * one to a key this inbox does not hold is passed over, and a relay sends it again later as always. Opened on [opening]
     * where there is one, one after another. `done(taken)` on the main thread: the ids of the wraps this inbox opened, or
     * had handled before ([skipWraps]); only those may be let go of by the caller (review L2). None where the inbox is
     * closed. How many were given to it. Main thread.
     */
    fun takeKept(events: List<String>, done: ((Set<String>) -> Unit)? = null): Int {
        if (closed || asks.isEmpty()) {
            done?.invoke(emptySet())
            return 0
        }
        val list = events.take(64).filter { it.toByteArray(Charsets.UTF_8).size <= NostrInbox.LARGEST_PAYMENT }
        val taken = HashSet<String>()
        fun next(i: Int) {
            if (i >= list.size || closed) {
                done?.invoke(taken)
                return
            }
            val wrap = NostrEvent.parse(list[i])
            keptOne(wrap) {
                if (wrap != null && (wrap.id in seen || wrap.id.lowercase(java.util.Locale.ROOT) in skipWraps)) taken.add(wrap.id)
                next(i + 1)
            }
        }
        next(0)
        return list.size
    }

    /** One kept wrap, read as [took] reads a relay's with no relay: told read, opened unless seen or skipped, handed on; then `then`. */
    private fun keptOne(wrap: NostrEvent.Event?, then: () -> Unit) {
        if (wrap == null || closed) return then()
        /* (outside audit #3 M6) a wrap to a key of a REQ not built yet (past the first `mostOpen`): that REQ is built now, as it
         * would be when it goes, so the kept wrap opens at once and not only once the relay sends it again */
        buildFor(wrap)
        val named = namedKey(wrap)
        wrapRead(wrap, named)
        if (wrap.id.isEmpty() || wrap.id in seen || remembered?.contains(wrap.id) == true || wrap.id.lowercase(java.util.Locale.ROOT) in skipWraps) return then()
        val key = named?.takeIf { secrets[it] != null } ?: secrets.keys.singleOrNull() ?: return then()
        val secret = secrets[key] ?: return then()
        val off = opening
        if (off == null) {
            NostrEvent.unwrap(wrap, secret)?.let { opened(it, wrap, named) }
            return then()
        }
        val copy = secret.copyOf()
        off(Runnable {
            val rumor = try { unwrapping(wrap, copy) } catch (e: Throwable) { null } finally { Bytes.wipe(copy) }
            main(Runnable {
                if (!closed && rumor != null && secrets[key] != null && wrap.id !in seen && remembered?.contains(wrap.id) != true) opened(rumor, wrap, named)
                then()
            })
        })
    }

    /**
     * (outside audit #3 M6) The places of the REQs a kept wrap can be to ([takeKept]): the Ecash ID's today's group, which is
     * all the background look asks; null: any. Set before [takeKept].
     */
    var keptPlaces: Set<Int>? = null

    /**
     * (outside audit #3 M6) The REQ not built yet whose keys hold one `wrap` names, built ([built]), where this inbox holds none
     * of them yet. Only for a wrap that is a kind 1059 with its own id, and only the REQs left to build, last first: the Ecash
     * ID's today's REQs past the first eight go last (CashuID.listenAsks). Each REQ is built once, whatever comes; a REQ built
     * here is the one sent later. Main thread.
     */
    private fun buildFor(wrap: NostrEvent.Event) {
        if (unbuilt.isEmpty() || wrap.kind != 1059) return
        val ps = wrap.tags.asSequence().filter { it.size >= 2 && it[0] == "p" }.take(MOST_P_TAGS).map { it[1].lowercase() }.toList()
        if (ps.isEmpty() || ps.any { secrets[it] != null }) return
        if (NostrEvent.withId(wrap).id != wrap.id) return
        val names = ps.toSet()
        val places = keptPlaces
        for (index in unbuilt.keys.sortedDescending()) {
            if (places != null && index !in places) continue
            built(index)
            if (asks[index].realKeys.any { it in names }) return
        }
    }

    /** The key a wrap names: the first of its first [MOST_P_TAGS] `p` tags that is one of this inbox's, else its first. */
    private fun namedKey(wrap: NostrEvent.Event): String? {
        val ps = wrap.tags.asSequence().filter { it.size >= 2 && it[0] == "p" }.take(MOST_P_TAGS).map { it[1].lowercase() }.toList()
        return ps.firstOrNull { secrets[it] != null } ?: ps.firstOrNull()
    }

    /** A wrap opened: remembered, and its payment handed on. Main thread. */
    private fun opened(rumor: NostrEvent.Event, wrap: NostrEvent.Event, named: String?) {
        seen.add(wrap.id)
        seenOrder.addLast(wrap.id)
        if (seenOrder.size > SEEN_CAP) seen.remove(seenOrder.removeFirst())
        remembered?.remember(wrap.id)
        Log.line("[foxy] $label: a payment arrived")
        val from = onPaymentFrom
        val withWrap = onPaymentWrap
        val who = named?.let { whose[it] }
        when {
            withWrap != null && who != null -> withWrap(rumor.content, who, wrap.id)
            from != null && who != null -> from(rumor.content, who)
            else -> onPayment(rumor.content)
        }
    }

    /** Listening on at least one relay and not closed. */
    val isOpen: Boolean get() = !closed && sockets.isNotEmpty()

    /**
     * Drop one public key's secret from this inbox (used when a saved request key is paid or dropped
     * while a combined request inbox is still open). Main thread.
     */
    fun forget(pubHex: String) {
        val k = pubHex.lowercase()
        secrets.remove(k)?.let { Bytes.wipe(it) }
        whose.remove(k)
    }

    /**
     * End the keys and the sockets. The relays keep whatever they were given;
     * nothing here can take that back. Main thread.
     */
    fun close() {
        if (closed) return
        closed = true
        reconnecting.remove(this)
        pendingReconnect.clear()
        waitingReconnect.clear()
        upSince.clear()
        reconnectTries.clear()
        sockets.values.forEach { it.close() }
        sockets.clear()
        /* an open still waiting is answered no, once, and on the next turn, when its caller has let go of this inbox (iOS
         * NostrInbox close, 9274f963, red team 2026-11-23) */
        val waiting = answer ?: manyAnswer
        answer = null
        manyAnswer = null
        if (waiting != null) main(Runnable { waiting(false) })
        onEnded = null
        onAskEnded = null
        onPaymentFrom = null
        onPaymentWrap = null
        onWrapRead = null
        relayWaiting.clear()
        relayWaitingBytes.clear()
        relayHeld.clear()
        beingOpened.clear()
        deadline++
        seen.clear()
        seenOrder.clear()
        whose.clear()
        secrets.values.forEach { Bytes.wipe(it) }
        secrets.clear()
        for (one in unbuilt.values) one.secrets.forEach { Bytes.wipe(it) }
        unbuilt.clear()
        Bytes.wipe(padSalt)
        Log.line("[foxy] $label closed")
    }
}
