package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.debug.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A payment posted to another phone's onion address (OnionInbox), through Tor
 * (Foxy/Network/OnionPost.swift).
 *
 * Not OkHttp: this is one exchange of iOS's own shape, byte for byte, so the
 * receiving phone (an iPhone or another Android) reads exactly what an iPhone
 * payer sends. SOCKS5 to Tor's port through [Socks5SocketFactory] (a login
 * that names the circuit, a CONNECT to the onion name, nothing looked up
 * here), then one HTTP/1.1 POST, and one answer read to the close.
 *
 * Only an onion host is accepted, and only through Tor: never the open
 * connection, where an onion name would be looked up by the phone's DNS. A
 * person who chose to continue without Tor still cannot post here, as on iOS.
 */
object OnionPost {
    /** An answer longer than this is cut off: the inbox says a few words. */
    const val LARGEST_ANSWER = 64 * 1024

    /** Left to itself an attempt waits this long, which is also Tor's SocksTimeout. */
    const val DEFAULT_TIMEOUT_MS = 120_000L

    /**
     * How long a payment that went has for its answer: the receiver's inbox gives itself 100 s to take it
     * ([OnionInbox] `answerPatience`) and five more for the answer to come back (OnionPost.swift `answerPatience`). It was
     * the same budget reaching their phone had, so a receiver whose mint took 32 s had the payment while the payer, out of
     * time, sent the same proofs to public relays as well (neon audit REL-CONN-29).
     */
    const val ANSWER_MS = 105_000L

    /** The page's words for a payment that went and was not answered (07-request-delivery.js `ONION_MAYBE`). */
    const val ANSWER_LOST_TEXT = "Their phone has the payment and did not say whether it took it."

    /**
     * Whether a SOCKS5 reply code says the address will not be reached however often it is asked: Tor's own for a
     * descriptor that does not read (0xF1), an address that needs a key Foxy has none of (0xF4, 0xF5) or is no address
     * (0xF6), and SOCKS's not allowed, refused and not supported. The rest (a descriptor not found yet, 0xF0, an
     * introduction or rendezvous that failed or timed out, 0xF2, 0xF3, 0xF7, and the network's own) are asked again
     * (OnionPost.swift `permanent`, REL-CONN-29).
     */
    fun permanent(code: Int): Boolean = code in setOf(0xF1, 0xF4, 0xF5, 0xF6, 0x02, 0x05, 0x07, 0x08)

    /** What went wrong, and what the page is told (OnionPost.swift `Failure.text`). */
    sealed class Failure(val text: String) {
        object NotOnion : Failure("That is not an onion address.")
        object NoTor : Failure(Route.REFUSAL)

        /** Tor could not reach the address: not published yet, or gone; its reply code says which kind ([permanent]). */
        data class Unreachable(val code: Int) : Failure(
            if (permanent(code)) "Their phone's address cannot be reached over Tor." else "Their phone could not be reached over Tor.",
        )
        object RefusedBySocks : Failure("Tor refused the connection.")
        object TimedOut : Failure("Their phone did not answer in time.")
        object Broken : Failure("The connection to their phone broke.")

        /** The connection to Tor broke before the payment went: tried again as an address not yet found is (REL-CONN-29). */
        object LostBeforeSending : Failure("Their phone could not be reached over Tor (the connection broke before the payment went).")

        /** The payment went and no whole answer came in [ANSWER_MS]: their phone may have it (REL-CONN-29). */
        object AnswerLost : Failure(ANSWER_LOST_TEXT)

        /** The same for an onion that is a service, not a phone (OnionPost.swift `serviceText`): the problem reports' collector. */
        val serviceText: String
            get() = when (this) {
                NotOnion -> "That is not an onion address."
                NoTor -> Route.REFUSAL
                is Unreachable, LostBeforeSending -> "It could not be reached over Tor."
                RefusedBySocks -> "Tor refused the connection."
                TimedOut, AnswerLost -> "It did not answer in time."
                Broken -> "The connection broke."
            }

        override fun toString(): String = javaClass.simpleName + (if (this is Unreachable) "($code)" else "")
    }

    /**
     * (iOS Build 34) A post that can be stopped: [stop] closes its connection to Tor's port, sends nothing more, and its
     * `done` is never told (the caller answers for it). A reply's lookup whose screen went (the problem bridge's `replyEnd`).
     */
    class Handle internal constructor(private val stopping: () -> Unit) {
        fun stop() = stopping()
    }

    /**
     * What a failure is, told where the exchange was (OnionPost.swift `failure`): a break before the payment went is
     * [Failure.LostBeforeSending]; a timeout or a break after a payment went (`paying`: an answer clock given) is
     * [Failure.AnswerLost].
     */
    fun failure(failure: Failure, sent: Boolean, paying: Boolean): Failure = when {
        failure == Failure.Broken && !sent -> Failure.LostBeforeSending
        failure == Failure.Broken && paying -> Failure.AnswerLost
        failure == Failure.TimedOut && sent && paying -> Failure.AnswerLost
        // (and Tor's side failing after it went: L1)
        failure == Failure.NoTor && sent && paying -> Failure.AnswerLost
        else -> failure
    }

    sealed class Result {
        data class Done(val status: Int, val body: String) : Result()

        data class Failed(val failure: Failure) : Result()
    }

    /** Where a post may go: the host (lowercased), the port and the request target. */
    data class Target(val host: String, val port: Int, val path: String)

    /* At most sixteen posts at once, the rest queued (sixty-four), each thread let go after thirty seconds idle: an
     * unbounded pool made a thread for every post a page could start (neon audit REL-CONN-55). */
    private val workers = ThreadPoolExecutor(16, 16, 30, TimeUnit.SECONDS, LinkedBlockingQueue(64)) { r ->
        Thread(r, "foxy-onion-post").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val timers: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "foxy-onion-post-timer").apply { isDaemon = true }
    }

    /**
     * `http://<56>.onion[:port][/path]` and nothing else: no user or password,
     * no query, no fragment, the path as written (percent-encoded, never
     * decoded) and printable ASCII with no space, so no URL the page was handed
     * can add a header line or a second request (OnionPost.swift `send`,
     * `requestTarget`, `portOf`). Null for anything else.
     */
    fun target(url: String): Target? {
        // the scheme as Foundation keeps it: "HTTP://" is not "http"
        if (!url.startsWith("http://")) return null
        val rest = url.substring("http://".length)
        val cut = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (cut < 0) rest else rest.substring(0, cut)
        val after = if (cut < 0) "" else rest.substring(cut)
        // a user or a password, even an empty one
        if ('@' in authority) return null
        val colon = authority.lastIndexOf(':')
        val name = if (colon < 0) authority else authority.substring(0, colon)
        val port = if (colon < 0) {
            80
        } else {
            val digits = authority.substring(colon + 1)
            if (digits.isEmpty() || digits.length > 5 || !digits.all { it in '0'..'9' }) return null
            // nor port 0, which no service listens on (iOS 69521d2c, red team TAP-M9)
            digits.toInt().takeIf { it in 1..65535 } ?: return null
        }
        if (!OnionAddress.isHost(name)) return null
        // no query and no fragment, not even an empty one
        if ('?' in after || '#' in after) return null
        val path = after.ifEmpty { "/" }
        if (!path.all { it.code in 0x21..0x7e }) return null
        return Target(name.lowercase(java.util.Locale.ROOT), port, path)
    }

    /** The bytes iOS writes: the head (OnionPost.swift `send`), then the body. */
    fun request(target: Target, body: ByteArray): ByteArray {
        val head = "POST ${target.path} HTTP/1.1\r\nHost: ${target.host}\r\n" +
            "Content-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        return head.toByteArray(Charsets.UTF_8) + body
    }

    /**
     * POST `body` to `url` on the circuit `circuit`. `done` once, from any
     * thread, with the HTTP status and body or the failure. `tor`: Tor as Route
     * sees it (running, and its SOCKS port). `timeoutMs` bounds reaching their
     * phone and sending the payment; `answerMs`, where given, the answer once it
     * went ([ANSWER_MS] for a payment); without one, `timeoutMs` bounds it all.
     *
     * `warm`: the way to the same address opened ahead of the payment ([open], when the pay screen offered PAY or PAY was
     * pressed). The payment goes on it where it is still good; where it is not (it failed, their phone let it go, it was
     * connected longer than [WARM_FRESH_MS] ago) it goes on a new stream with the same circuit name, which finds the
     * rendezvous with their phone already made. Either way everything else is as it was: the timeouts, the failures and
     * what they mean (OnionPost.swift `send(warm:)`).
     */
    fun send(
        url: String,
        body: ByteArray,
        circuit: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        tor: TorRoute = Route.tor,
        doorShut: () -> Boolean = { Route.shut() },
        answerMs: Long? = null,
        warm: Warm? = null,
        done: (Result) -> Unit,
    ): Handle? {
        val target = target(url) ?: run {
            warm?.drop("the payment's address is not an onion")
            done(Result.Failed(Failure.NotOnion))
            return null
        }
        /* Tor or nowhere: an onion name is never handed to the open connection.
         * And, as every request on Android, nothing new leaves while Foxy is
         * being put away (Route's door), a way opened ahead included. */
        if (!tor.isRunning || tor.socksPort <= 0 || doorShut()) {
            warm?.drop("no Tor")
            done(Result.Failed(Failure.NoTor))
            return null
        }
        val request = request(target, body)
        var label = circuit
        if (warm != null) {
            if (warm.host == target.host && warm.port == target.port) {
                val age = now() - warm.openedAtMs
                if (warm.take(request, timeoutMs, answerMs, done)) {
                    Log.line("[foxy] onion post: the payment goes on the way opened ahead $age ms ago")
                    return null
                }
                // not good any more: a new stream on its circuit, where Tor has the rendezvous with their phone already
                Log.line("[foxy] onion post: the way opened ahead $age ms ago is no longer good; a new stream on its circuit")
                label = warm.circuit
            } else {
                // opened to another address than the payment's: let go with nothing sent, and the payment goes as ever
                warm.drop("it was opened to another address")
            }
        }
        // the login is the circuit label (IsolateSOCKSAuth); the bridge's labels are 16-64 hex (MintCircuit)
        if (label.toByteArray(Charsets.UTF_8).size !in 1..255) {
            done(Result.Failed(Failure.RefusedBySocks))
            return null
        }
        val exchange = Exchange(done, answerMs, request, tag = label.take(6))
        exchange.arm(timeoutMs) { exchange.finish(Result.Failed(Failure.TimedOut)) }
        return if (start(exchange, label, tor, target, timeoutMs)) Handle { exchange.drop() } else null
    }

    /**
     * How long a way opened ahead may have been connected and still carry the payment: while it is still connecting (the
     * payment goes the moment Tor says connected, as a payment's own stream does), or for this long after. Older, it is
     * let go and the payment takes a new stream under the same circuit name (the rendezvous is made: about one round trip
     * more).
     *
     * Why half a second: their inbox lets a connection that sends no whole request go five seconds after their Tor handed
     * it over ([OnionInbox.HEAD_PATIENCE_MS]), which is before this phone hears connected, and the payment's bytes still
     * have to cross the rendezvous after it is sent. A cut there comes after the payment went: the payer reads it as
     * "answer lost", with no retry and no Nostr. At half a second it takes a round trip over four and a half seconds,
     * beyond what a payment's own stream, sent at once, already lives with (OnionPost.swift `warmFresh`, review F1).
     */
    const val WARM_FRESH_MS = 500L

    /** How long a way opened ahead is kept for a payment that has not come to it: then it is let go, nothing sent. */
    const val WARM_LIFE_MS = 90_000L

    /** How long [open] waits for Tor to reach their phone (FoxyBridge+Delivery.swift `handleOnionOpen`, 35 s). */
    const val OPEN_TIMEOUT_MS = 35_000L

    /** The way to an onion opened ahead of its payment, as the bridge holds it: [Warm] on the phone, a stand-in in tests. */
    interface Ahead {
        /** When it was opened ([now]): the oldest is the one let go where too many are open. */
        val openedAtMs: Long

        /** Whether it has ended (failed, let go, or handed on). */
        val ended: Boolean

        /** Let go with nothing sent: the payment failed or was stopped before it was made. */
        fun drop(why: String)
    }

    /**
     * The way to an onion opened ahead of its payment ([open]): Tor's SOCKS CONNECT done, or under way, and nothing sent.
     * Handed to [send] once ([take]), or let go with nothing sent ([drop]) (OnionPost.swift `Warm`).
     */
    class Warm internal constructor(
        val host: String,
        val port: Int,
        /** The circuit name it was opened under: a payment that cannot use it goes on a new stream under the same name. */
        val circuit: String,
        internal val exchange: Exchange,
    ) : Ahead {
        override val openedAtMs: Long = now()

        /**
         * The payment, on this connection where it is still good: true where it went to it (connected, or sent the moment
         * it connects), false where it is no good and was let go, nothing sent.
         */
        fun take(request: ByteArray, timeoutMs: Long, answerMs: Long?, done: (Result) -> Unit): Boolean =
            exchange.attach(request, timeoutMs, answerMs, done)

        override fun drop(why: String) = exchange.endIdle(Failure.Broken, why)

        override val ended: Boolean get() = exchange.idleEnded
    }

    /**
     * Open the way to `url` ahead of its payment: Tor's SOCKS CONNECT to the onion, and nothing else. `opened` once, from
     * any thread, once Tor has answered (null: connected) or the attempt ended. Only an onion host, only through Tor and
     * not while Route's door is shut, as [send]. Null where nothing was opened (`opened` has been told why).
     */
    fun open(
        url: String,
        circuit: String,
        timeoutMs: Long = OPEN_TIMEOUT_MS,
        life: Long = WARM_LIFE_MS,
        tor: TorRoute = Route.tor,
        doorShut: () -> Boolean = { Route.shut() },
        opened: (Failure?) -> Unit,
    ): Warm? {
        val target = target(url) ?: run {
            opened(Failure.NotOnion)
            return null
        }
        if (!tor.isRunning || tor.socksPort <= 0 || doorShut()) {
            opened(Failure.NoTor)
            return null
        }
        if (circuit.toByteArray(Charsets.UTF_8).size !in 1..255) {
            opened(Failure.RefusedBySocks)
            return null
        }
        val exchange = Exchange(null, null, null, life = life, opened = opened, tag = circuit.take(6))
        exchange.arm(timeoutMs) { exchange.finish(Result.Failed(Failure.TimedOut)) }
        /* The socket waits as long as a payment handed to it while it is still connecting may (its own budget from then,
         * at most DEFAULT_TIMEOUT_MS), as iOS's connection has no timeout of its own: the open's budget alone cut a
         * payment's CONNECT at 36 s as lost before sending (review A-L1). The clock above still ends a way nobody takes. */
        if (!start(exchange, circuit, tor, target, timeoutMs + DEFAULT_TIMEOUT_MS)) return null
        return Warm(target.host, target.port, circuit, exchange)
    }

    /**
     * `exchange` on the workers; false where it could not start (sixty-four already waiting), and it was ended. `socketMs`:
     * the longest its socket may wait, a second under its own timeouts; the exchange's clocks end it sooner.
     */
    private fun start(exchange: Exchange, circuit: String, tor: TorRoute, target: Target, socketMs: Long): Boolean {
        /* The socket's own timeouts sit a second past the attempt's ceiling, so the
         * ceiling is what ends a slow attempt (TimedOut, as iOS), never a read
         * timing out a moment earlier; and the handshake may take as long as the
         * attempt, an onion's descriptor and rendezvous taking their time. */
        val ms = (socketMs + 1_000).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        return try {
            workers.execute { exchange.run(Socks5SocketFactory(circuit, { tor.socksPort }, handshakeTimeoutMs = ms), target, ms) }
            true
        } catch (e: RejectedExecutionException) {
            // sixty-four posts already waiting: this one is not sent at all
            exchange.finish(Result.Failed(Failure.NoTor))
            false
        }
    }

    /** Whether an exchange's diary is written ([Exchange] `note`): a Debug build's, as iOS's `#if DEBUG`. */
    @Volatile internal var diary: Boolean = io.islandbitcoin.foxy.BuildConfig.DEBUG

    /** A clock that only goes forward, in milliseconds. */
    internal fun now(): Long = System.nanoTime() / 1_000_000

    /** The exchanges still waiting for Tor to reach an onion, and since when: Tor's own onion lines are said against it. */
    private val reaching = java.util.concurrent.ConcurrentHashMap<Exchange, Long>()

    /** When the oldest exchange still waiting for Tor to reach an onion began ([now]), null for none (OnionPost.swift `reachingSince`). */
    val reachingSince: Long? get() = reaching.values.minOrNull()

    /**
     * One connection's steps: SOCKS5 to Tor's port, then the request, then one answer. With no request ([open]) it stops
     * once connected and waits for one ([attach]), at most `life`, a read watching for their side letting it go. The
     * first ending wins and closes the socket (OnionPost.swift `Exchange`).
     */
    internal class Exchange(
        done: ((Result) -> Unit)?,
        answerMs: Long?,
        request: ByteArray?,
        private val life: Long = WARM_LIFE_MS,
        opened: ((Failure?) -> Unit)? = null,
        /** The first six of the circuit's name, which ties the lines of one exchange together, and nothing else. */
        private val tag: String = "",
    ) {
        private val lock = Any()
        /** Who hears the answer; null for a way opened ahead until its payment is handed to it. Under [lock]. */
        private var done = done
        /** The answer's clock once the request went; null: the first clock bounds the whole exchange. Under [lock]. */
        private var answerMs = answerMs
        /** What goes once connected: null for a way opened ahead, until its payment is handed to it. Under [lock]. */
        private var request = request
        /** The way opened ahead: told once how Tor answered its CONNECT. Under [lock]. */
        private var opened = opened
        /** A result was handed to [done]. Under [lock]. */
        private var over = false
        /** A way opened ahead that ended before a payment was handed to it, and why. Under [lock]. */
        private var ended: Failure? = null
        /** A payment was handed to this way opened ahead. Under [lock]. */
        private var taken = false
        /** The request started going: from here a read is the answer's, not a watch on an idle connection. Under [lock]. */
        private var sending = false
        /** When Tor said connected ([now]). Under [lock]. */
        private var connectedAt: Long? = null
        /** The clock running now, and its number: a clock that fires after it was replaced does nothing. Under [lock]. */
        private var clock: ScheduledFuture<*>? = null
        private var clockNumber = 0
        @Volatile private var socket: Socket? = null
        /** Every byte of the request went. */
        @Volatile private var sent = false
        private val began = now()

        init {
            reaching[this] = began
        }

        /** Ended without a payment, or handed one: a way opened ahead that cannot be handed another. */
        val idleEnded: Boolean get() = synchronized(lock) { ended != null || taken || over }

        /**
         * One line of this exchange's diary, with the milliseconds since it began: where an onion delivery's seconds go. A
         * Debug build's only, as iOS's (`#if DEBUG`).
         */
        private fun note(what: String) {
            if (diary) Log.line("[foxy] onion http $tag: +${now() - began} ms $what")
        }

        /** `work` in `ms`, in place of the clock running now. */
        fun arm(ms: Long, work: () -> Unit) {
            synchronized(lock) { armLocked(ms, work) }
        }

        private fun armLocked(ms: Long, work: () -> Unit) {
            if (over || ended != null) return
            clock?.cancel(false)
            val number = ++clockNumber
            clock = timers.schedule({
                if (synchronized(lock) { clockNumber == number }) work()
            }, ms, TimeUnit.MILLISECONDS)
        }

        private fun stopClockLocked() {
            clock?.cancel(false)
            clock = null
            clockNumber++
        }

        private fun closeSocket() {
            try {
                socket?.close()
            } catch (_: IOException) {
            }
        }

        fun finish(result: Result) {
            var d: ((Result) -> Unit)? = null
            var told: ((Failure?) -> Unit)? = null
            var paying = false
            synchronized(lock) {
                val waiting = done
                if (waiting == null) {
                    if (over) return
                } else {
                    done = null
                    over = true
                    stopClockLocked()
                    d = waiting
                    told = opened
                    opened = null
                    paying = answerMs != null
                }
            }
            val tell = d ?: run {
                // a way opened ahead, with no payment handed to it yet: it ends here, nothing sent
                if (result is Result.Failed) endIdle(result.failure, "it ended before its payment came: ${result.failure}")
                return
            }
            reaching.remove(this)
            closeSocket()
            val out = if (result is Result.Failed) Result.Failed(failure(result.failure, sent, paying)) else result
            if (out is Result.Failed) {
                Log.line("[foxy] onion post: ${out.failure}")
                note("failed: ${out.failure}" + if (sent) " (the payment had gone)" else " (nothing of the payment went)")
                told?.invoke(out.failure)
            } else if (out is Result.Done) {
                note("answered ${out.status}")
            }
            tell(out)
        }

        /** A way opened ahead, let go with nothing sent: `why` for the log. Nothing once its payment was handed to it. */
        fun endIdle(failure: Failure, why: String) {
            var told: ((Failure?) -> Unit)? = null
            synchronized(lock) {
                if (done != null || request != null || ended != null || taken || over) return
                ended = failure
                stopClockLocked()
                told = opened
                opened = null
            }
            reaching.remove(this)
            closeSocket()
            note("the way opened ahead is let go, nothing sent: $why")
            told?.invoke(failure)
        }

        /**
         * (iOS Build 34, `Handle.stop`) Stopped by its caller: nothing more is sent, its socket is closed, and `done` is never
         * told. Nothing once it has ended.
         */
        fun drop() {
            synchronized(lock) {
                if (over || ended != null) return
                done = null
                over = true
                stopClockLocked()
            }
            reaching.remove(this)
            closeSocket()
            note("stopped by its caller")
        }

        /** Over, or let go: nothing more is done on the socket. */
        private val gone: Boolean get() = synchronized(lock) { over || ended != null }

        fun run(factory: Socks5SocketFactory, target: Target, timeoutMs: Int) {
            val s = factory.createSocket()
            socket = s
            if (gone) {
                s.close()
                return
            }
            try {
                s.connect(InetSocketAddress.createUnresolved(target.host, target.port), timeoutMs)
            } catch (e: Socks5Failure) {
                if (e.kind == Socks5Failure.Kind.UNREACHABLE) {
                    note("Tor answered CONNECT: 0x" + Integer.toHexString(e.code).uppercase(java.util.Locale.ROOT).padStart(2, '0') + " " + Socks5SocketFactory.replyWords(e.code))
                }
                return finish(Result.Failed(when (e.kind) {
                    Socks5Failure.Kind.DIAL -> Failure.NoTor
                    Socks5Failure.Kind.UNREACHABLE -> Failure.Unreachable(e.code)
                    Socks5Failure.Kind.BROKEN -> Failure.Broken
                    Socks5Failure.Kind.REFUSED -> Failure.RefusedBySocks
                }))
            } catch (e: IOException) {
                return finish(Result.Failed(Failure.Broken))
            }
            connectedNow(s)
        }

        /** Tor said connected: the request goes, or for a way opened ahead, it waits for one. */
        private fun connectedNow(s: Socket) {
            reaching.remove(this)
            var req: ByteArray? = null
            var told: ((Failure?) -> Unit)? = null
            synchronized(lock) {
                if (over || ended != null) return
                connectedAt = now()
                told = opened
                opened = null
                req = request
                if (req != null) {
                    sending = true
                } else {
                    // waiting for its payment: no longer than `life` (in the lock: a payment handed to it now keeps its own clock)
                    armLocked(life) { endIdle(Failure.TimedOut, "no payment came to it in ${life / 1000} s") }
                }
            }
            note("connected to their phone")
            told?.invoke(null)
            if (req != null) {
                if (write(s, req)) readAnswer(s, ByteArrayOutputStream(), 0)
                return
            }
            // and listening for their side letting it go
            watchIdle(s)
        }

        /**
         * A read on the idle connection. Their side says nothing before a request comes, so anything that ends this read
         * first is the connection going (their inbox letting go of a connection that sent no request in its five seconds,
         * [OnionInbox.HEAD_PATIENCE_MS]): it is let go, nothing sent, and a payment handed to it after takes a new stream.
         * Once a payment is going on it, what this read brings is the answer's first part.
         */
        private fun watchIdle(s: Socket) {
            val chunk = ByteArray(16 * 1024)
            val n = try {
                s.soTimeout = 0
                s.getInputStream().read(chunk)
            } catch (e: IOException) {
                -2
            }
            val going = synchronized(lock) { sending }
            if (!going) {
                if (gone) return
                note("their side ended the connection opened ahead (" + (if (n > 0) "$n bytes" else if (n == -1) "closed" else "broken") + ")")
                if (synchronized(lock) { done == null }) endIdle(Failure.Broken, "their side let it go") else finish(Result.Failed(Failure.Broken))
                return
            }
            val answer = ByteArrayOutputStream()
            if (n > 0) answer.write(chunk, 0, n)
            readAnswer(s, answer, if (n > 0) 0 else n)
        }

        /**
         * The payment, handed to a way opened ahead: sent now where it is connected and still good, or the moment it
         * connects. False where it is no good any more (it failed, their side let it go, or it was connected longer ago than
         * [WARM_FRESH_MS]), when it is let go, nothing sent, and the payment takes a new stream.
         */
        fun attach(req: ByteArray, timeoutMs: Long, answerMs: Long?, done: (Result) -> Unit): Boolean {
            var stale = -1L
            var connected = false
            var hadEnded: Failure? = null
            synchronized(lock) {
                if (taken || request != null || over) return false
                hadEnded = ended
                val at = connectedAt
                if (hadEnded != null) {
                    // below, outside the lock
                } else if (at != null && now() - at > WARM_FRESH_MS) {
                    stale = now() - at
                } else {
                    taken = true
                    request = req
                    this.done = done
                    this.answerMs = answerMs
                    connected = at != null
                    if (connected) sending = true
                    // reaching their phone and sending it: the payment's own budget, from now, as for a payment with no way
                    // ahead (in the lock: a connect heard now writes it and starts the answer's clock after this one)
                    armLocked(timeoutMs) { finish(Result.Failed(Failure.TimedOut)) }
                }
            }
            hadEnded?.let { why ->
                note("the payment came; the way opened ahead had ended ($why), so a new stream on its circuit")
                return false
            }
            if (stale >= 0) {
                endIdle(Failure.Broken, "connected $stale ms ago, longer than their phone waits for a request; a new stream on its circuit")
                return false
            }
            if (!connected) {
                note("the payment is handed the way opened ahead, still connecting")
                return true
            }
            note("the payment is handed the way opened ahead, connected")
            // the read already waiting on the connection (`watchIdle`) brings the answer; the write goes on a worker
            val s = socket
            try {
                workers.execute { if (s != null) write(s, req) else finish(Result.Failed(Failure.Broken)) }
            } catch (e: RejectedExecutionException) {
                finish(Result.Failed(Failure.Broken))
            }
            return true
        }

        /** The request, every byte: then the answer's own clock (REL-CONN-29). False where it would not go (finished). */
        private fun write(s: Socket, req: ByteArray): Boolean {
            try {
                // the deadline bounds the rest; nothing here waits on a read timeout of its own
                s.soTimeout = 0
                val out = s.getOutputStream()
                out.write(req)
                out.flush()
            } catch (e: IOException) {
                note("the request would not send")
                finish(Result.Failed(Failure.Broken))
                return false
            }
            sent = true
            note("sent ${req.size} bytes; waiting for their answer")
            // the payment went: from here the answer's own clock, not the one for reaching their phone (REL-CONN-29)
            val answer = synchronized(lock) { answerMs }
            if (answer != null) arm(answer) { finish(Result.Failed(Failure.TimedOut)) }
            return true
        }

        /**
         * Read to the close, or until what came is whole by its own Content-Length: that is the answer at once, whatever
         * the connection does next. It waited for the close, and a phone or Tor slow to send its end held a payment already
         * answered to the attempt's clock (OnionPost.swift `readStep`, neon audit REL-CONN-55). An error is a broken answer,
         * unless what had come by then is whole by that length: a connection cut half way through a body was taken for what
         * the other side said (OnionPost.swift `collect`, iOS 69521d2c, red team TAP-M9). A clean close reads what came, to
         * its length. `start`: what the read before this one said (0: go on reading, -1: closed, -2: broken).
         */
        private fun readAnswer(s: Socket, answer: ByteArrayOutputStream, start: Int) {
            var broke = start == -2
            if (start == 0) {
                if (answer.size() > LARGEST_ANSWER) return finish(Result.Failed(Failure.Broken))
                if (answer.size() > 0) {
                    HttpAnswer.parse(answer.toByteArray(), lengthNeeded = true)?.let { return finish(Result.Done(it.status, it.body)) }
                }
                try {
                    val input = s.getInputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        answer.write(chunk, 0, n)
                        if (answer.size() > LARGEST_ANSWER) return finish(Result.Failed(Failure.Broken))
                        val whole = HttpAnswer.parse(answer.toByteArray(), lengthNeeded = true)
                        if (whole != null) return finish(Result.Done(whole.status, whole.body))
                    }
                } catch (e: IOException) {
                    if (gone) return
                    broke = true
                }
            }
            val parsed = HttpAnswer.parse(answer.toByteArray(), lengthNeeded = broke) ?: run {
                Log.line("[foxy] onion post: the answer was ${answer.size()} bytes, " + if (broke) "broken off" else "closed")
                return finish(Result.Failed(Failure.Broken))
            }
            finish(Result.Done(parsed.status, parsed.body))
        }
    }
}
