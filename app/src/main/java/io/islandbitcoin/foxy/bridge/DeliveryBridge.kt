package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.RequestKeys
import io.islandbitcoin.foxy.network.Inbox
import io.islandbitcoin.foxy.network.InboxAnswer
import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.OnionInbox
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.nostr.Bech32
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrAddress
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrDelivery
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.nostr.RelayConnect

/**
 * What the onion actions need from the rest of the app, passed in so the JVM
 * tests run them with stand-in inboxes and a stand-in post.
 */
class DeliveryEnvironment(
    /** Tor carries requests now (an onion address can be made). */
    val torRunning: () -> Boolean,
    /** A new, unopened inbox: an [OnionInbox] on the phone. */
    val newInbox: (note: String, onPayment: (body: String, answer: InboxAnswer) -> Unit) -> Inbox,
    /** One [OnionPost.send]; `done` from any thread. */
    val post: (url: String, body: ByteArray, circuit: String, timeoutMs: Long, done: (OnionPost.Result) -> Unit) -> Unit,
    /** A run on the main thread after `ms`. */
    val after: (Long, () -> Unit) -> Unit,
    /**
     * Which Tor daemon is running ([io.islandbitcoin.foxy.tor.TorMachine.daemonGeneration]):
     * an address made under an older one died with that daemon, though its
     * listener is still up and the inbox still says it is open.
     */
    val daemonGeneration: () -> Int = { 0 },
    /**
     * A new, unopened Nostr key for the request on screen ([io.islandbitcoin.foxy.nostr.NostrInbox]
     * on the phone), or null when none can be made. Unset, there is none, and
     * `inboxOpen` answers the onion alone, as iOS does when no relay would listen.
     */
    val newNostrInbox: (onPayment: (body: String) -> Unit) -> NostrAddress? = { null },
    /**
     * One [NostrDelivery.send]: `done` on the main thread. Unset, no relay is
     * reached ([NostrDelivery] with no way out), as on a phone without Tor.
     */
    val nostrSend: (payload: String, target: String, relays: List<String>, toEcashId: Boolean, done: (NostrDelivery.Result) -> Unit) -> Unit = NO_RELAY,
    /**
     * A socket to one relay, for the Ecash ID's inboxes (CashuIdBridge): a WebSocket
     * over Tor on the phone (RouteSocket), null when none can be opened. Unset,
     * none can, as on a phone without Tor.
     */
    val relays: RelayConnect = { _, _, _ -> null },
    /**
     * One [OnionPost.open]: the way to a request's onion opened ahead of its payment (`onionOpen`); `opened` on the main
     * thread, once. Null where nothing was opened (`opened` has been told why). Unset, nothing is, as on a phone without Tor.
     */
    val open: (url: String, circuit: String, opened: (OnionPost.Failure?) -> Unit) -> OnionPost.Ahead? = { _, _, opened ->
        opened(OnionPost.Failure.NoTor)
        null
    },
    /**
     * One [OnionPost.send] handed the way opened ahead for it (`onionPost`'s `warm`); `done` from any thread. Unset, the
     * way is let go and the payment goes as [post] sends it.
     */
    val postOn: (url: String, body: ByteArray, circuit: String, timeoutMs: Long, warm: OnionPost.Ahead, done: (OnionPost.Result) -> Unit) -> Unit =
        { url, body, circuit, timeoutMs, warm, done ->
            warm.drop("no way ahead on this host")
            post(url, body, circuit, timeoutMs, done)
        },
    /** 24-hour saved request Nostr inbox keys (RequestKeys, Build 35). */
    val requestKeys: RequestKeys = RequestKeys.memory(),
    /** Optional Nostr send accepting a custom outer wrap key (later copies of an Ecash ID payment). */
    val nostrSendWrap: ((payload: String, target: String, relays: List<String>, toEcashId: Boolean, wrapKey: ByteArray?, done: (NostrDelivery.Result) -> Unit) -> Unit)? = null,
    /** Posts to the main thread (used by the combined saved-request inbox). */
    val main: (Runnable) -> Unit = { it.run() },
) {
    companion object {
        /** No Tor: no address is made and no post leaves. What a host with nothing wired answers. */
        fun none(after: (Long, () -> Unit) -> Unit = { _, _ -> }): DeliveryEnvironment = DeliveryEnvironment(
            torRunning = { false },
            newInbox = { note, _ -> NoInbox(note) },
            post = { _, _, _, _, done -> done(OnionPost.Result.Failed(OnionPost.Failure.NoTor)) },
            after = after,
        )

        /** A delivery that reaches no relay: every socket refused, as Route refuses one without Tor. */
        private val NO_RELAY: (String, String, List<String>, Boolean, (NostrDelivery.Result) -> Unit) -> Unit = { payload, target, relays, ecash, done ->
            NostrDelivery(connect = { _, _, _ -> null }, main = { it.run() }, after = { _, _ -> }).send(payload, target, relays, ecash, done)
        }
    }

    /** An inbox that never opens. */
    private class NoInbox(override var note: String) : Inbox {
        override val url: String? = null
        override val isOpen = false
        override fun open(done: (String?) -> Unit) = done(null)
        override fun close() {}
    }
}

/**
 * Cashu payment requests (NUT-18) paid straight to whoever asked, over an
 * onion address or a Nostr key: a port of Foxy/Bridge/FoxyBridge+Delivery.swift
 * (the onion in ENG-672, Nostr in ENG-677).
 *
 * Receiving: `inboxOpen` hands out an onion address for the request on screen
 * ([OnionInbox]); a payment posted there reaches the page as
 * `FoxyWallet._requestPaid(body, answerId)`, the page redeems it and says how
 * that went with `inboxAnswer` (answered from the one registry tap payments
 * wait in too, [InboxAnswers]); `inboxClose` ends the address, after `hold`
 * seconds if a payment may be on its way. One spare address is kept warm and
 * handed to nobody until a request asks, so a payer finds it published.
 *
 * The same request is also paid to a Nostr key made for it alone
 * ([io.islandbitcoin.foxy.nostr.NostrInbox], ENG-677): `inboxOpen` answers
 * `{"onion", "nostr"}`, the `nostr` an nprofile naming the key and its relays,
 * or the onion alone when no relay would listen. A payment that arrives over
 * Nostr reaches the page as `_requestPaid(body, "")`: nobody waits on an
 * answer (the payer published and walked away), so no key is put in
 * [InboxAnswers] and the page's `inboxAnswer("")` is told nothing is waiting.
 * The key ends with the request (`inboxClose`) and when Foxy is put away.
 *
 * Paying: `onionPost` sends a payment to another phone's onion address
 * ([OnionPost]), `nostrSend` to the relays a request's nprofile names
 * ([NostrDelivery]). Everything here is Tor only. Since iOS a09bf299 the way
 * to the receiver's onion is opened ahead of the payment (`onionOpen`, Tor's
 * CONNECT alone), handed to it by name (`onionPost`'s `warm`) or let go with
 * nothing sent (`onionDrop`, Foxy put away, or its life over).
 *
 * Put away, every address of this phone's ends, the spare, the retiring ones
 * and the Nostr key too ([closeForBackground]), before Tor comes off the
 * network, and none is made again until Foxy is back ([cameBack]). The page
 * forgets its side when it comes back (`inboxWake`) and opens a fresh one.
 *
 * Every handler runs on the main thread and answers through `resolve`.
 */
class DeliveryBridge(
    private val env: DeliveryEnvironment,
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    /** The answers the page owes, the onion's and the tap's in one table (FoxyBridge.swift `inboxAnswers`). */
    private val answers: InboxAnswers,
) {
    companion object {
        /** And `inboxAnswer`, which [InboxAnswers] answers for this bridge and [TapBridge] alike. */
        val ACTIONS = setOf(
            "inboxOpen", "inboxClose", InboxAnswers.ACTION,
            "reqKeyKeep", "reqKeyDrop", "reqInboxOpen", "reqInboxClose",
            "onionPost", "onionOpen", "onionDrop", "nostrSend",
        )

        const val NO_ADDRESS = "No address: Tor is not ready."
        const val NO_ONION = "No onion address: Tor is not ready."
        const val TOO_LARGE = DeliveryRules.TOO_LARGE
        const val NO_NOSTR_ADDRESS = "That request names no Nostr address."
        const val TOO_LARGE_FOR_NOSTR = DeliveryRules.TOO_LARGE_FOR_NOSTR
        const val NOSTR_FAILED = "The payment could not be sent over Nostr."
        const val NO_RELAY_TOOK_IT = "No relay took the payment: "

        /** `onionOpen` with no name, or one that is not 8 to 64 lower-case hex characters (FoxyBridge+Delivery.swift `handleOnionOpen`). */
        const val NO_WAY_NAME = "That way has no name."

        /** The longest address `onionOpen` reads, in characters (FoxyBridge+Delivery.swift `handleOnionOpen`). */
        const val LONGEST_WAY_URL = 512

        /** At most this many ways opened ahead at once: a page that asks for more lets the oldest go first. */
        const val MOST_WAYS = 2

        /** iOS's words where a request names relays but none Foxy will open a socket to (NostrDelivery.relays: ws://, an IP, a LAN name, a malformed .onion). */
        const val NO_RELAY_ALLOWED = "That request names no relay Foxy can reach."

        /** How long a payment's answer key is kept: past the inbox's own 100 s, after which it answered 504. */
        const val ANSWER_KEPT_MS = 110_000L

        /** The longest hold `inboxClose` honours, in seconds. */
        const val MOST_HOLD_S = 180.0

        /** The most Nostr keys kept listening after their request closed (REL-CONN-27): each is up to four Tor sockets. */
        const val MOST_NOSTR_RETIRING = 3

        /** `hold`, in seconds, within 0..180 (FoxyBridge+Delivery.swift `handleInboxClose`). */
        fun holdSeconds(hold: Any?): Double {
            val h = (hold as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
            return h.coerceIn(0.0, MOST_HOLD_S)
        }

        /** The attempt's ceiling from the page's `timeout` (ms): 3..120 s, or 120 s when none is given. */
        fun postCeilingMs(timeout: Any?): Long {
            val ms = (timeout as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
            val seconds = if (ms > 0) (ms / 1000).coerceIn(3.0, 120.0) else 120.0
            return (seconds * 1000).toLong()
        }
    }

    /** The address the request on screen is paid to. */
    private var inbox: Inbox? = null

    /** An address opened ahead of being wanted, and handed to nobody. */
    private var spare: Inbox? = null

    /** The Tor daemon [inbox] and [spare] were made under: an address outlives no daemon. */
    private var inboxGeneration = 0
    private var spareGeneration = 0

    /** Made under the daemon running now: under an older one the address is gone with it. */
    private fun current(generation: Int): Boolean = generation == env.daemonGeneration()

    /** Addresses the screen finished with that still answer, because a payment may be on its way. */
    private val retiring = mutableListOf<Inbox>()

    /** Nostr keys of closed requests, still listening for their hold (REL-CONN-27); at most [MOST_NOSTR_RETIRING]. Main thread. */
    private val retiringNostr = mutableListOf<NostrAddress>()

    /** Put away: no address is made until Foxy is back. */
    private var away = false

    /** The Nostr key the request on screen is also paid to; made and thrown away with it. */
    private var nostr: NostrAddress? = null

    internal val nostrInbox: NostrAddress? get() = nostr

    /** Combined Nostr inbox listening on saved 24-hour request keys (RequestKeys, Build 35). */
    private var requestSavedInbox: IdInbox? = null
    private var requestSavedAnswer: ((Int) -> Unit)? = null
    private val requestSavedKeys = HashSet<String>()
    private val requestSavedRemembered = IdInbox.Remembered(5000)

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "inboxOpen" -> inboxOpen(id)
            "inboxClose" -> inboxClose(id, body)
            InboxAnswers.ACTION -> answers.handle(id, body)
            "reqKeyKeep" -> reqKeyKeep(id, body)
            "reqKeyDrop" -> reqKeyDrop(id, body)
            "reqInboxOpen" -> reqInboxOpen(id, body)
            "reqInboxClose" -> reqInboxClose(id)
            "onionPost" -> onionPost(id, body)
            "onionOpen" -> onionOpen(id, body)
            "onionDrop" -> onionDrop(id, body)
            "nostrSend" -> nostrSend(id, body)
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    /** Whether an answer key is waiting: for the tests. */
    internal fun waiting(key: String): Boolean = answers.waiting(key)

    internal val spareInbox: Inbox? get() = spare
    internal val openInbox: Inbox? get() = inbox
    internal val retiringInboxes: List<Inbox> get() = retiring.toList()
    internal val retiringNostrInboxes: List<NostrAddress> get() = retiringNostr.toList()
    internal val waysAhead: Map<String, OnionPost.Ahead> get() = warms.toMap()

    /**
     * The ways to a receiver's onion opened ahead of its payment, by the page's name for each, waiting for their payment
     * (`onionOpen`; FoxyBridge.swift `warmOnions`). Main thread.
     */
    private val warms = LinkedHashMap<String, OnionPost.Ahead>()

    // MARK: The warm spare

    /**
     * An address opened ahead of being wanted (FoxyBridge+Delivery.swift
     * `warmSpare`). Tor takes about half a minute to publish a new address, so
     * one is kept published and handed over when the page asks, and another
     * started at once. It costs no privacy: every address is a fresh key Tor
     * never gives Foxy, each payer still gets one of their own, and the
     * spare's has been given to nobody, so nobody can probe whether it is up.
     */
    fun warmSpare() {
        if (away) return
        spare?.let { old ->
            if (current(spareGeneration)) return
            // its address died with the Tor daemon it was made under (a relaunch): never handed out
            Log.line("[foxy] onion inbox: the spare's Tor daemon ended; making another")
            spare = null
            old.close()
        }
        if (!env.torRunning()) return
        val made = env.newInbox("the spare", ::paymentArrived)
        val generation = env.daemonGeneration()
        spare = made
        spareGeneration = generation
        made.open { url ->
            if (url == null || spare !== made || !current(generation)) {
                if (spare === made) spare = null
                made.close()
            }
        }
    }

    /** Tor or the network changed: an address is started if Tor is up and there is none. Main thread. */
    fun torChanged() = warmSpare()

    // MARK: Put away and back

    /**
     * Foxy is being put away: every address of this phone's ends now, the
     * spare, the retiring ones and the one on screen, with the answers waiting
     * on them (FoxyBridge+Delivery.swift `closeInboxForBackground`), before
     * Tor comes off the network, and none is made until [cameBack]. Main thread.
     */
    fun closeForBackground() {
        away = true
        // and the ways to other phones opened ahead of a payment: nothing sent on them, nothing of them kept
        dropWays("Foxy is leaving the foreground")
        spare?.close()
        spare = null
        retiring.forEach { it.close() }
        retiring.clear()
        // the onion before the key: closing the key answers an open still waiting, which must find its onion gone (RT-AND3)
        val hadInbox = inbox != null
        inbox?.close()
        inbox = null
        nostr?.close()
        nostr = null
        retiringNostr.forEach { it.close() }
        retiringNostr.clear()
        closeRequestSavedInbox()
        if (!hadInbox) return
        /* The onion's answers go with its address. A tap's does not
         * (FoxyBridge+Delivery.swift `closeInboxForBackground`, `tapAnswerKeys`):
         * the payer deletes its only copy of a tap payment on this answer, and
         * the link is still up, so the page that takes the money must still be
         * able to say so. */
        answers.dropOnion()
        Log.line("[foxy] onion inbox closing: Foxy is leaving the foreground")
    }

    /** Foxy is back: an address may be made again, and the spare starts warming. Main thread. */
    fun cameBack() {
        away = false
        warmSpare()
    }

    /**
     * The page is gone for good (its WebView destroyed): nothing of it is left
     * published. On iOS the bridge lives as long as the app; on Android it
     * lives as long as the activity's page, so its addresses go with it.
     */
    fun pageGone() {
        // the answers owed, the tap's too, go in FoxyBridge.pageGone
        closeForBackground()
    }

    // MARK: inboxOpen

    /**
     * Both addresses the request on screen is paid to, `{"onion": "...",
     * "nostr": "nprofile1..."}` (FoxyBridge+Delivery.swift `answerInboxOpen`):
     * either may be missing, the page leaves out what it did not get.
     */
    private fun answerInboxOpen(id: String, onion: String?, of: Inbox? = null) {
        openNostrInbox { nprofile ->
            /* the onion is still the one the request is paid to: one closed or replaced while Nostr was opened (a second
             * open, Foxy put away) is answered as closed, never handed to the page (iOS 9274f963, red team 2026-11-23) */
            // and none while Foxy is put away: closeForBackground ends the onion a moment after the key (RT-AND3)
            if (away || (of != null && (inbox !== of || !of.isOpen))) return@openNostrInbox resolve(id, null, NO_ONION)
            val parts = mutableListOf<String>()
            if (!onion.isNullOrEmpty()) parts.add("\"onion\":" + FoxyBridge.literal(onion))
            if (nprofile != null) parts.add("\"nostr\":" + FoxyBridge.literal(nprofile))
            if (parts.isEmpty()) return@openNostrInbox resolve(id, null, NO_ADDRESS)
            resolve(id, "{" + parts.joinToString(",") + "}", null)
        }
    }

    /**
     * The Nostr key this request is also paid to, or null when no relay would
     * listen: the open one, or a fresh key (FoxyBridge+Delivery.swift
     * `openNostrInbox`). Never while Foxy is put away.
     */
    private fun openNostrInbox(done: (String?) -> Unit) {
        nostr?.let { open ->
            val nprofile = open.nprofile
            if (open.isOpen && nprofile != null) return done(nprofile)
            /* every relay in its wait to be asked again: the same key, its relays asked again now, never closed here. Closing
             * it wiped the key an earlier code still names, and a payment sent to it in those seconds was stranded at the
             * relays (iOS 3da10900, outside audit B4-H04) */
            if (open.waitsForARelay && nprofile != null) {
                open.routeCameBack()
                return done(nprofile)
            }
            /* still opening: this request waits for that open's answer, never names a key no relay has taken yet (a key
             * every relay then refused is zeroed while its QR is up) and never closes it to start four more sockets
             * (neon audit 2026-11-25, FOXY-HIGH-21, REL-CONN-26) */
            nostrWaiting?.let { waiting ->
                waiting.add(done)
                return
            }
        }
        nostr?.close()
        nostr = null
        if (away) return done(null)
        val made = try {
            env.newNostrInbox(::nostrPaymentArrived)
        } catch (e: NostrCrypto.Failure) {
            null
        } ?: return done(null)
        nostr = made
        val waiting = mutableListOf(done)
        nostrWaiting = waiting
        fun answer(nprofile: String?) {
            if (nostrWaiting === waiting) nostrWaiting = null
            waiting.toList().also { waiting.clear() }.forEach { it(nprofile) }
        }
        made.open { ok ->
            if (nostr !== made || away) {
                made.close()
                return@open answer(null)
            }
            val nprofile = made.nprofile
            if (!ok || nprofile == null) {
                nostr = null
                made.close()
                Log.line("[foxy] nostr inbox: no relay would listen; the request goes without it")
                return@open answer(null)
            }
            Log.line("[foxy] nostr inbox open, a key made for this request only")
            answer(nprofile)
        }
    }

    /** The answers waiting on the Nostr key's open, while [nostr] is still opening (FOXY-HIGH-21). Main thread. */
    private var nostrWaiting: MutableList<(String?) -> Unit>? = null

    /**
     * A payment that came over Nostr. Nobody to answer: the payer published and
     * walked away, so the answer key is empty and the page's `inboxAnswer` is
     * told nothing waits on it ([InboxAnswers]). The claim watch is what tells the
     * payer, as for a token shown rather than delivered. Main thread.
     */
    private fun nostrPaymentArrived(payment: String) {
        Log.line("[foxy] nostr inbox: a payment arrived (${payment.toByteArray(Charsets.UTF_8).size} bytes)")
        val js = "window.FoxyWallet && window.FoxyWallet._requestPaid && window.FoxyWallet._requestPaid(" +
            FoxyBridge.literal(payment) + ", \"\")"
        host.post { host.evaluate(js) }
    }

    /** The address already open, the warm spare, or a new one (FoxyBridge+Delivery.swift `handleInboxOpen`). */
    private fun inboxOpen(id: String) {
        env.requestKeys.purgeExpired()
        // put away: nothing of this phone's is published until it is back
        if (away) return resolve(id, null, NO_ONION)
        inbox?.let { open ->
            val url = open.url
            if (open.isOpen && url != null && current(inboxGeneration)) return answerInboxOpen(id, url, open)
        }
        // a spare made under a Tor daemon that has since ended is no address: replaced, below or by warmSpare
        spare?.let { old ->
            if (!current(spareGeneration)) {
                spare = null
                old.close()
            }
        }
        // the warm one, if it got as far as an address: handed over and replaced in the same breath
        spare?.let { ready ->
            val url = ready.url
            if (ready.isOpen && url != null) {
                inbox?.close()
                ready.note = "for the request on screen"
                inbox = ready
                inboxGeneration = spareGeneration
                spare = null
                // "already published" was said of any spare Tor had given an address; Tor's own word is said now (OnionInbox.publishedWords)
                Log.line("[foxy] onion inbox handed the spare, ${ready.publishedWords}")
                answerInboxOpen(id, url, ready)
                warmSpare()
                return
            }
        }
        inbox?.close()
        val made = env.newInbox("for the request on screen", ::paymentArrived)
        val generation = env.daemonGeneration()
        inbox = made
        inboxGeneration = generation
        made.open { url ->
            if (url == null || inbox !== made || !current(generation)) {
                if (inbox === made) inbox = null
                made.close()
                return@open resolve(id, null, NO_ONION)
            }
            answerInboxOpen(id, url, made)
        }
    }

    // MARK: inboxClose

    /**
     * The screen is done with the address; `hold` seconds keep it answering,
     * because a payment can be on the wire towards it and a DEL_ONION at once
     * leaves the payer's Tor retrying a cached descriptor for two minutes. The
     * screen gets a fresh address from the spare immediately.
     */
    private fun inboxClose(id: String, body: Map<String, Any?>) {
        val hold = holdSeconds(body["hold"])
        val going = inbox
        if (going != null && hold > 0) {
            retiring.add(going)
            Log.line("[foxy] onion inbox kept answering for ${hold.toInt()}s: a payment may be on its way")
            env.after((hold * 1000).toLong()) {
                retiring.remove(going)
                going.close()
            }
        } else {
            inbox?.close()
        }
        inbox = null
        /* The key dies with the request it was made for (NostrInbox), but not before the hold: a payer of another wallet
         * publishes to it and walks away, and a key closed at once lost that payment (neon audit 2026-11-25, REL-CONN-27).
         * At most MOST_NOSTR_RETIRING are kept, the oldest closed first. */
        val key = nostr
        nostr = null
        // and one whose relays are all in their wait: its code is out, and its wraps wait at the relays (B4-H04)
        if (key != null && hold > 0 && (key.isOpen || key.waitsForARelay)) {
            retiringNostr.add(key)
            while (retiringNostr.size > MOST_NOSTR_RETIRING) retiringNostr.removeAt(0).close()
            Log.line("[foxy] nostr inbox kept listening for ${hold.toInt()}s: a payment may be on its way")
            env.after((hold * 1000).toLong()) {
                if (retiringNostr.remove(key)) key.close()
            }
        } else {
            key?.close()
        }
        resolve(id, "ok", null)
        // the next receive should not wait for Tor to publish either
        warmSpare()
    }

    // MARK: reqKeyKeep, reqKeyDrop, reqInboxOpen, reqInboxClose (Build 35)

    private fun reqKeyKeep(id: String, body: Map<String, Any?>) {
        val candidates = (listOfNotNull(nostr) + retiringNostr.asReversed()).map { open ->
            RequestKeys.InboxCandidate(pub = open.pubkeyHex, secret = { open.primarySecretHex() })
        }
        val (text, error) = env.requestKeys.keep(body["reqId"], body["pub"], candidates)
        resolve(id, text, error)
    }

    private fun reqKeyDrop(id: String, body: Map<String, Any?>) {
        val reqId = RequestKeys.validID(body["reqId"])
            ?: return resolve(id, null, RequestKeys.BAD_ID)
        env.requestKeys.drop(reqId)
        val stillLivePubs = env.requestKeys.live().map { it.pub }.toSet()
        val stale = requestSavedKeys - stillLivePubs
        if (stale.isNotEmpty()) {
            requestSavedKeys.removeAll(stale)
            requestSavedInbox?.let { inbox ->
                for (pub in stale) inbox.forget(pub)
            }
            if (requestSavedKeys.isEmpty()) {
                closeRequestSavedInbox()
            }
        }
        resolve(id, "ok", null)
    }

    private fun reqInboxOpen(id: String, body: Map<String, Any?>) {
        if (away) {
            closeRequestSavedInbox()
            return resolve(id, "0", null)
        }
        val listed = body["ids"] as? List<*>
            ?: return resolve(id, null, RequestKeys.NO_REQUESTS)
        val wantedIds = HashSet<String>()
        for (value in listed) {
            val reqId = RequestKeys.validID(value) ?: continue
            wantedIds.add(reqId)
            if (wantedIds.size == RequestKeys.MAX_KEYS) break
        }
        val nowSec = System.currentTimeMillis() / 1000.0
        val entries = env.requestKeys.live(nowSec).filter { it.id in wantedIds }
        if (entries.isEmpty()) {
            closeRequestSavedInbox()
            return resolve(id, "0", null)
        }
        val seenPubs = HashSet<String>()
        val secrets = ArrayList<ByteArray>()
        val pubList = ArrayList<String>()
        for (entry in entries) {
            if (!seenPubs.add(entry.pub)) continue
            val bytes = NostrEvent.bytes(entry.secret)
            if (bytes.size != 32) continue
            secrets.add(bytes)
            pubList.add(entry.pub)
        }
        if (secrets.isEmpty()) {
            closeRequestSavedInbox()
            return resolve(id, "0", null)
        }
        val activePubs = pubList.toSet()
        val existing = requestSavedInbox
        if (existing != null && (existing.isOpen || existing.waitsForARelay) && requestSavedKeys == activePubs) {
            secrets.forEach { Bytes.wipe(it) }
            return resolve(id, activePubs.size.toString(), null)
        }
        closeRequestSavedInbox()
        val since = RequestKeys.listenSince(body["since"], nowSec.toLong())
        val order = secrets.indices.sortedBy { pubList[it] }
        val perAsk = 8
        val wanted = ArrayList<IdInbox.Wanted>()
        var at = 0
        while (at < order.size) {
            val group = order.subList(at, minOf(at + perAsk, order.size)).map { secrets[it] }
            wanted.add(IdInbox.Wanted(secrets = group, since = since))
            at += perAsk
        }
        val keyCount = secrets.size
        val made = IdInbox.make(
            wanted = wanted,
            label = "request inbox",
            pages = 4,
            everyRelay = true,
            stablePads = true,
            onPayment = ::nostrPaymentArrived,
            connect = env.relays,
            main = env.main,
            after = env.after,
        )
        secrets.forEach { Bytes.wipe(it) }
        if (made == null) return resolve(id, "0", null)
        made.remembered = requestSavedRemembered
        made.eventBudget = 2000
        made.reconnects = true
        requestSavedInbox = made
        requestSavedKeys.clear()
        requestSavedKeys.addAll(activePubs)
        requestSavedAnswer = { n -> resolve(id, n.toString(), null) }
        made.open { ok ->
            if (requestSavedInbox !== made || away) {
                made.close()
                if (requestSavedInbox === made) closeRequestSavedInbox()
                return@open
            }
            val answer = requestSavedAnswer
            requestSavedAnswer = null
            if (ok) {
                Log.line("[foxy] request inbox: listening for $keyCount saved key(s)")
                answer?.invoke(keyCount)
            } else {
                closeRequestSavedInbox()
                answer?.invoke(0)
            }
        }
    }

    private fun reqInboxClose(id: String) {
        closeRequestSavedInbox()
        resolve(id, "ok", null)
    }

    fun closeRequestSavedInbox() {
        val waiting = requestSavedAnswer
        requestSavedAnswer = null
        val inbox = requestSavedInbox
        requestSavedInbox = null
        requestSavedKeys.clear()
        inbox?.close()
        waiting?.invoke(0)
    }

    // MARK: _requestPaid

    /** A payment reached an address: the page is handed it and a key to answer by. Main thread. */
    private fun paymentArrived(payment: String, answer: InboxAnswer) {
        val key = MintCircuit.label(null)
        answers.onion(key, answer)
        // unanswered, the inbox answers 504 on its own; the key goes too
        env.after(ANSWER_KEPT_MS) { answers.drop(key) }
        Log.line("[foxy] onion inbox: a payment arrived (${payment.toByteArray(Charsets.UTF_8).size} bytes)")
        val js = "window.FoxyWallet && window.FoxyWallet._requestPaid && window.FoxyWallet._requestPaid(" +
            FoxyBridge.literal(payment) + ", " + FoxyBridge.literal(key) + ")"
        host.post { host.evaluate(js) }
    }

    // MARK: onionPost

    /** {url, body, timeout, circuit}: "status\nbody" from the other phone, or an error the page shows as it is. */
    private fun onionPost(id: String, body: Map<String, Any?>) {
        val url = body["url"] as? String ?: return resolve(id, null, OnionPost.Failure.NotOnion.text)
        val payment = (body["body"] as? String ?: "").toByteArray(Charsets.UTF_8)
        // no dialog (every first payment between two Foxys would have one): one payment, as the receiver reads one, and
        // nothing else, no larger than its inbox takes (DeliveryRules, iOS ecc4d0c3, red team 2026-11-22 NET-H2), each
        // field held to its shape (iOS B3-H11, AND-H12)
        DeliveryRules.onionPaymentProblem(payment)?.let { return resolve(id, null, it) }
        // and only what a payment holds goes: made again from it, anything else the page put in it left out (iOS F9, d86041bf)
        val sent = DeliveryRules.onionPaymentBody(payment) ?: return resolve(id, null, DeliveryRules.NOT_A_PAYMENT)
        val answered: (OnionPost.Result) -> Unit = { result ->
            when (result) {
                is OnionPost.Result.Done -> resolve(id, "${result.status}\n" + result.body, null)
                is OnionPost.Result.Failed -> {
                    Log.line("[foxy] onion post failed: ${result.failure}")
                    resolve(id, null, result.failure.text)
                }
            }
        }
        val circuit = MintCircuit.label(body["circuit"])
        val ceiling = postCeilingMs(body["timeout"])
        // the way to their phone opened at PAY (`onionOpen`), handed over once: where it is no longer good, a new stream on its circuit
        val warm = (body["warm"] as? String)?.let { warms.remove(it) }
        if (warm != null) env.postOn(url, sent, circuit, ceiling, warm, answered) else env.post(url, sent, circuit, ceiling, answered)
    }

    // MARK: onionOpen, onionDrop

    /**
     * {url, warm}: the way to the receiver's onion opened the moment the pay screen offers PAY or PAY is pressed, beside
     * the mint's work, so that the payment finds Tor's rendezvous with their phone made (FoxyBridge+Delivery.swift
     * `handleOnionOpen`). Only the CONNECT: nothing of the payment goes, and the receiver's phone sees a connection that
     * sends nothing until it does. Handed to the payment by its name (`onionPost`'s `warm`), or let go with nothing sent
     * (`onionDrop`), and let go by itself after [OnionPost.WARM_LIFE_MS]. Answers "connected" or why not; the payment goes
     * either way, as it always did. Tor only, an onion only, a fresh circuit; none while Foxy is put away.
     */
    private fun onionOpen(id: String, body: Map<String, Any?>) {
        val url = (body["url"] as? String)?.takeIf { it.length <= LONGEST_WAY_URL } ?: return resolve(id, null, OnionPost.Failure.NotOnion.text)
        val name = (body["warm"] as? String)?.takeIf { n -> n.length in 8..64 && n.all { it in '0'..'9' || it in 'a'..'f' } }
            ?: return resolve(id, null, NO_WAY_NAME)
        // put away: nothing new leaves (Route's door), and the ways that were open have been let go
        if (away) return resolve(id, null, OnionPost.Failure.NoTor.text)
        // one at a time per name, and only a few at all: a page that asked for more lets the oldest go first
        warms.remove(name)?.drop("opened again under its name")
        if (warms.size >= MOST_WAYS) {
            warms.minByOrNull { it.value.openedAtMs }?.key?.let { oldest -> warms.remove(oldest)?.drop("too many opened ahead") }
        }
        val began = OnionPost.now()
        val made = env.open(url, MintCircuit.label(null)) { failure ->
            val ms = OnionPost.now() - began
            if (failure != null) {
                Log.line("[foxy] onion open ahead: not connected after $ms ms ($failure)")
                resolve(id, null, failure.text)
            } else {
                Log.line("[foxy] onion open ahead: connected to their phone in $ms ms, waiting for the payment")
                resolve(id, "connected", null)
            }
        } ?: return
        warms[name] = made
        // let go by itself, nothing sent, if no payment comes for it (its own clock ends the connection; this the entry)
        env.after(OnionPost.WARM_LIFE_MS + 5_000) {
            if (warms[name] === made) warms.remove(name)?.drop("no payment came for it")
        }
    }

    /** {warm}: a way opened ahead let go with nothing sent: the payment failed, or was stopped, before it was made. */
    private fun onionDrop(id: String, body: Map<String, Any?>) {
        (body["warm"] as? String)?.let { warms.remove(it) }?.drop("the payment did not come to it")
        resolve(id, "ok", null)
    }

    /** Every way opened ahead let go, nothing sent: Foxy leaving the foreground, as it ends the addresses. Main thread. */
    private fun dropWays(why: String) {
        val all = warms.values.toList()
        warms.clear()
        all.forEach { it.drop(why) }
    }

    // MARK: nostrSend

    /**
     * {target, body}: a payment handed to the relays a request's nprofile names,
     * over Tor ([NostrDelivery]); answers how many took it
     * (FoxyBridge+Delivery.swift `handleNostrSend`).
     */
    private fun nostrSend(id: String, body: Map<String, Any?>) {
        val target = (body["target"] as? String)?.takeIf { it.isNotEmpty() } ?: return resolve(id, null, NO_NOSTR_ADDRESS)
        val payload = body["body"] as? String ?: ""
        /* No dialog for the body (every first payment between two Foxys would have one): one of the messages the page
         * sends, each held to its shape, no larger than the page ever sends (DeliveryRules, NET-H2; iOS B3-H11, AND-H12).
         * The relays are every one the request names, nothing asked (keeper, 2026-11-26), as on iOS, as NostrDelivery.relays
         * keeps them: wss public names and v3 onions only, at most three hosts Foxy does not ship, each over Tor on its own
         * circuit. */
        DeliveryRules.nostrProblem(payload)?.let { return resolve(id, null, it) }
        // what goes is the page's text as checked: no key twice, its shape held (RT-X1; not rewritten, iOS review of rt2)
        val sent = DeliveryRules.nostrBody(payload) ?: return resolve(id, null, DeliveryRules.NOT_A_NOSTR_MESSAGE)
        // an address that does not read names none here, and NostrDelivery refuses it as before; one that names relays, but
        // none Foxy will open a socket to (ws://, an IP, a LAN name, a malformed .onion), sends nothing
        val listed = Bech32.nprofile(target)?.relays ?: emptyList()
        if (listed.isNotEmpty() && NostrDelivery.relays(listed).isEmpty()) return resolve(id, null, NO_RELAY_ALLOWED)
        // {ecashId: true}: a payment to an Ecash ID's day key, settled only by the relays its day inbox listens on (Build 30)
        val toEcashId = body["ecashId"] == true
        var wrapKey: ByteArray? = null
        val rawWrapKey = body["wrapKey"] as? String
        if (toEcashId && !rawWrapKey.isNullOrEmpty()) {
            val decoded = NostrEvent.bytes(rawWrapKey.lowercase())
            if (rawWrapKey.length != 64 || decoded.size != 32) {
                return resolve(id, null, NOSTR_FAILED)
            }
            wrapKey = decoded
        }
        val onResult: (NostrDelivery.Result) -> Unit = { result ->
            when (result) {
                is NostrDelivery.Result.Sent -> {
                    val o = result.outcome
                    Log.line("[foxy] nostr: ${o.accepted.size} relay(s) took the payment, ${o.refused.size} did not")
                    // refused: no relay took it, or, to an Ecash ID, none its inbox reads (iOS M2): the payer keeps it and tries again
                    if (o.verdict != NostrDelivery.Companion.Verdict.TAKEN || o.accepted.isEmpty()) {
                        resolve(id, null, NO_RELAY_TOOK_IT + (o.refused.values.firstOrNull() ?: "no relay took it"))
                    } else {
                        resolve(id, o.accepted.size.toString(), null)
                    }
                }
                is NostrDelivery.Result.Failed -> {
                    Log.line("[foxy] nostr: the payment could not be wrapped: ${result.failure.kind}")
                    resolve(id, null, NOSTR_FAILED)
                }
            }
        }
        val sendWithWrap = env.nostrSendWrap
        if (sendWithWrap != null) {
            sendWithWrap(sent, target, listed, toEcashId, wrapKey, onResult)
        } else {
            env.nostrSend(sent, target, listed, toEcashId, onResult)
        }
    }
}
