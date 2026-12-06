package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.debug.Log
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** How a quote socket is opened for a mint's address, on the circuit named: over Tor ([MintPushes.overTor]), or a test's stand-in. */
typealias MintPushOpener = (url: String, circuit: String, listener: RelayListener) -> RelaySocket?

/**
 * The quote sockets open (PERF-APP-06; Foxy/Network/MintPushes.swift at iOS
 * 439258b6), by mint and quote: at most [MintPush.MOST_OPEN], each for
 * [MintPush.LONGEST_MS] at most, every one of their moves on [queue] (a thread
 * of its own in the app, so no socket's opening ever waits in front of the
 * page's polls on the main thread).
 *
 * A socket is a relay socket's kind: [RouteSocket.start], over Tor and nowhere
 * else, never while Route's door is shut, on the circuit the page named for the
 * quote (its polls' and its claim's), on its own pinged client
 * ([RouteHttp.socketClient], REL-CONN-02), every frame counted before it is read
 * and none over [MintPush.LARGEST_FRAME].
 *
 * What a socket says reaches the page (`said`) only as a state of the one quote
 * it was opened for, each state once, and as `CLOSED` when it ends for any
 * reason but the page's own unsubscribe, a fresh socket for the same mint and
 * quote, or the page gone: its error, the mint's close, the keepalive's, the
 * frame caps', the mint refusing the subscribe, the fifteen minutes', or Foxy
 * being put away ([endAll]). A socket that stays quiet is kept (a mint may not
 * say the state until it changes): it costs a ping every half minute, as the
 * poll keeps its own pace beside it. A mint that sends more than
 * [MintPush.MOST_FRAMES_A_SECOND] frames in a second is let go too, and so is one
 * that has sent more than [MintPush.MOST_FRAMES] frames or [MintPush.MOST_BYTES]
 * bytes in all.
 *
 * Nothing is left running: each socket's clock (the fifteen minutes) is called
 * off with it, and its keepalive ends with the socket ([clocks] counts what is
 * still armed, for a test).
 */
class MintPushes(
    private val opener: MintPushOpener = { url, circuit, listener -> MintPushes.overTor(url, circuit, listener) },
    private val allowed: () -> Boolean = { MintPush.ENABLED },
    private val queue: Queue = Queue.own(),
    private val longestMs: Long = MintPush.LONGEST_MS,
    /** A clock in ms that only moves forward: the frames-a-second count's. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** One line of work at a time, in order: every read and write of the sockets runs on it. */
    interface Queue {
        fun post(work: () -> Unit)

        /** `work` after `ms`; what calls it off. */
        fun later(ms: Long, work: () -> Unit): () -> Unit

        companion object {
            /** A daemon thread of the sockets' own, made with the first work. */
            fun own(): Queue = Serial()
        }
    }

    private class Serial : Queue {
        private val runner: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "foxy-mint-push").apply { isDaemon = true } }
        }

        override fun post(work: () -> Unit) = runner.execute { guarded(work) }

        override fun later(ms: Long, work: () -> Unit): () -> Unit {
            val f = runner.schedule(Runnable { guarded(work) }, ms, TimeUnit.MILLISECONDS)
            return { f.cancel(false) }
        }

        private fun guarded(work: () -> Unit) {
            try {
                work()
            } catch (e: Exception) {
                Log.line("[foxy] mint push: ${e.javaClass.simpleName}")
            }
        }
    }

    private class Open(val said: (String) -> Unit, val kind: MintPush.Kind = MintPush.Kind.MINT) {
        var socket: RelaySocket? = null
        /** When each frame of the last second came. */
        val frames = ArrayList<Long>()
        /** Every frame and byte it has sent in its life ([MintPush.MOST_FRAMES], [MintPush.MOST_BYTES]). */
        var framesInAll = 0
        var bytesInAll = 0L
        var told: String? = null
        /** What calls off its fifteen minutes; null once called off. */
        var clock: (() -> Unit)? = null
    }

    private val open = HashMap<String, Open>()

    /** How many are open (a test reads it, once the queue is still). */
    val count: Int get() = open.size

    /** How many of the sockets' clocks are still armed (a test reads it): one a socket, none once it has ended. */
    val clocks: Int get() = open.values.count { it.clock != null }

    companion object {
        /** The phone's: Tor's sockets on a thread of their own. */
        val shared: MintPushes by lazy { MintPushes() }

        /** The real socket: Tor or nothing, the relay sockets' own client with its pings, and no frame over 16 KB. */
        fun overTor(url: String, circuit: String, listener: RelayListener): RelaySocket? =
            RouteSocket.start(url, circuit, listener, MintPush.LARGEST_FRAME)

        /**
         * A socket's key: its mint (scheme, host in lower case, port, path) and the
         * quote. A quote id is the mint's to choose, so the same id at two mints is
         * two sockets, and one mint's end never closes the other's.
         */
        /**
         * A melt quote's socket is keyed apart (`melt:` before the quote, which no quote id holds): a melt never ends a mint
         * quote's socket, nor `close(quote)` a melt's (iOS MintPushes.key).
         */
        fun key(url: String, quote: String, kind: MintPush.Kind = MintPush.Kind.MINT): String {
            val parsed = if (url.startsWith("wss://", ignoreCase = true)) Route.parse("https://" + url.substring(6)) else null
            val mint = if (parsed == null) url.lowercase() else "wss://${parsed.host}:${parsed.port}${parsed.encodedPath}"
            return "$mint\n" + (if (kind == MintPush.Kind.MELT) "melt:" else "") + quote
        }
    }

    /**
     * A socket for `quote` at the mint whose socket address is `url`, on `circuit`:
     * `done(true)` once it is dialled and its subscribe queued, `done(false)` with
     * nothing dialled when it is off, four are open, the quote is not one a mint
     * makes, or no socket can be opened (no Tor, the door shut). `done` once, on
     * the queue, before anything the socket says.
     */
    fun open(
        url: String, quote: String, circuit: String, said: (String) -> Unit, kind: MintPush.Kind = MintPush.Kind.MINT,
        done: (Boolean) -> Unit,
    ) {
        queue.post {
            val key = key(url, quote, kind)
            end(key, tell = false)
            val subId = UUID.randomUUID().toString().lowercase()
            val request = MintPush.subscribe(quote, subId, kind)
            val melts = open.values.count { it.kind == MintPush.Kind.MELT }
            if (!allowed() || open.size >= MintPush.MOST_OPEN || request == null) return@post done(false)
            if (kind == MintPush.Kind.MELT && melts >= MintPush.MOST_MELT_OPEN) return@post done(false)
            val entry = Open(said, kind)
            val listener = object : RelayListener {
                override fun opened() {}

                override fun text(message: String) = queue.post { heard(key, entry, message, quote, subId) }

                override fun ended(why: String) = queue.post { if (open[key] === entry) end(key, tell = true) }
            }
            val socket = try {
                opener(url, circuit, listener)
            } catch (e: Exception) {
                Log.line("[foxy] mint push: the socket could not be made (${e.javaClass.simpleName})")
                null
            } ?: return@post done(false)
            entry.socket = socket
            open[key] = entry
            // queued until the socket is up; a socket already gone takes nothing, and is let go unsaid
            if (!socket.send(request)) {
                end(key, tell = false)
                return@post done(false)
            }
            // the fifteen minutes, called off when the socket ends
            val keptMs = if (kind == MintPush.Kind.MELT) minOf(longestMs, MintPush.LONGEST_MELT_MS) else longestMs
            entry.clock = queue.later(keptMs) { if (open[key] === entry) end(key, tell = true) }
            done(true)
        }
    }

    private fun heard(key: String, entry: Open, text: String, quote: String, subId: String) {
        if (open[key] !== entry) return
        val t = now()
        entry.frames.removeAll { t - it >= 1000 }
        entry.frames.add(t)
        entry.framesInAll += 1
        val bytes = MintPush.utf8Length(text)
        entry.bytesInAll += bytes
        if (entry.frames.size > MintPush.MOST_FRAMES_A_SECOND || bytes > MintPush.LARGEST_FRAME ||
            entry.framesInAll > MintPush.MOST_FRAMES || entry.bytesInAll > MintPush.MOST_BYTES
        ) {
            return end(key, tell = true)
        }
        // the subscribe refused (a mint with no NUT-17 for it): nothing will come of this socket
        if (MintPush.refused(text)) return end(key, tell = true)
        val state = MintPush.state(text, subId, quote, entry.kind) ?: return
        if (entry.told != state) {
            entry.told = state
            entry.said(state)
        }
        // its last word told, the socket goes (a mint quote waits through UNPAID, a melt through PENDING)
        if (state != entry.kind.waiting) end(key, tell = true)
    }

    /** The page let the quote go: that mint's socket for it, told nothing. */
    fun close(url: String, quote: String, kind: MintPush.Kind = MintPush.Kind.MINT) = queue.post { end(key(url, quote, kind), tell = false) }

    /** The page let the quote go and named no mint (a page from before the sockets were keyed by mint): every socket for it. */
    fun close(quote: String) = queue.post {
        for (key in open.keys.filter { it.endsWith("\n" + quote) }) end(key, tell = false)
    }

    /**
     * Foxy is being put away: every socket goes, each told to its page as
     * `CLOSED` (the page polls on, and may try a socket again once it is back,
     * by its own rule).
     */
    fun endAll() = queue.post {
        for (key in open.keys.toList()) end(key, tell = true)
    }

    /**
     * The page is gone (its process ended, or it is loaded again): every socket
     * goes, told nothing, as the page that opened them is not there to hear it.
     * Left open, they lived up to fifteen minutes and held the four places
     * against the new page's invoices.
     */
    fun endAllSilently() = queue.post {
        for (key in open.keys.toList()) end(key, tell = false)
    }

    private fun end(key: String, tell: Boolean) {
        val entry = open.remove(key) ?: return
        entry.clock?.invoke()
        entry.clock = null
        entry.socket?.close()
        if (tell) entry.said("CLOSED")
    }
}
