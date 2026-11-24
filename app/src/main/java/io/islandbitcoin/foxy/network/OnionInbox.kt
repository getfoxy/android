package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.debug.Log
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The answer to one payment: call once; unanswered, the payer hears 504. Any thread. */
typealias InboxAnswer = (status: Int, body: String) -> Unit

/**
 * Tor's onion services, as the inbox needs them (TorService.swift `addOnion`,
 * `removeOnion`): tor/Tor.kt over the control link.
 */
interface OnionServices {
    /**
     * A new address forwarding the onion's port 80 to `target`, a listener's
     * [InboxListener.target] (`unix:<path>`, or `127.0.0.1:<port>`):
     * `ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,<target>`.
     * `done`, once, from any thread, with the 56-character service id without
     * ".onion", or null when Tor is not up or would not make one.
     */
    fun add(target: String, done: (String?) -> Unit)

    /** `DEL_ONION`: quietly nothing when Tor is gone, which takes the address with it. */
    fun remove(serviceId: String)
}

/** One connection Tor forwarded (or anything else that reached the listener). */
interface InboxConnection : Closeable {
    val input: InputStream
    val output: OutputStream

    /** The write side shut: the bytes written go out, then the end. */
    fun shutdownOutput()
}

/**
 * Where an inbox listens: what Tor forwards the onion's port 80 to.
 *
 * The app's own unix socket (red team A5, 2026-11-12): a file in the app's
 * private folder, which no other app can open, so no other app can take the
 * inbox's four connections by connecting and saying nothing. Tor runs in this
 * process, as this app, and reaches it. The loopback port stays as the
 * fallback, when the socket cannot be made or Tor will not forward to it:
 * any app on the phone can reach a loopback port.
 */
interface InboxListener : Closeable {
    /** What Tor forwards to: `unix:<path>` or `127.0.0.1:<port>`. */
    val target: String

    /** The loopback port, 0 for a unix socket. */
    val port: Int

    val isClosed: Boolean

    /** The next connection; an IOException once closed. */
    fun accept(): InboxConnection

    /** A loopback port (iOS's listener): 127.0.0.1 only, which keeps it off the network. */
    class Loopback private constructor(private val server: ServerSocket) : InboxListener {
        override val target: String get() = "127.0.0.1:${server.localPort}"
        override val port: Int get() = server.localPort
        override val isClosed: Boolean get() = server.isClosed

        override fun accept(): InboxConnection {
            val s = server.accept()
            return object : InboxConnection {
                override val input: InputStream = s.getInputStream()
                override val output: OutputStream = s.getOutputStream()
                override fun shutdownOutput() = s.shutdownOutput()
                override fun close() = s.close()
            }
        }

        override fun close() = server.close()

        companion object {
            fun open(): InboxListener = Loopback(ServerSocket(0, 8, Socks5SocketFactory.TOR_HOST))
        }
    }

    /**
     * A unix socket at a fresh path in `dir` (the app's private folder),
     * Android's LocalServerSocket bound in the file system's namespace, where
     * Tor's `Port=80,unix:<path>` reaches it (hs_parse_port_config; the target
     * of ADD_ONION is read as HiddenServicePort's). The file is removed with
     * the listener.
     */
    class Unix private constructor(private val path: File, private val socket: android.net.LocalSocket, private val server: android.net.LocalServerSocket) : InboxListener {
        @Volatile private var closed = false
        override val target: String get() = "unix:" + path.path
        override val port: Int get() = 0
        override val isClosed: Boolean get() = closed

        override fun accept(): InboxConnection {
            val s = server.accept()
            if (closed) {
                s.close()
                throw IOException("closed")
            }
            return object : InboxConnection {
                override val input: InputStream = s.inputStream
                override val output: OutputStream = s.outputStream
                override fun shutdownOutput() = s.shutdownOutput()
                override fun close() = s.close()
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            /* A LocalServerSocket made from a descriptor is not closed by its
             * close(), and a blocked accept() is not woken by every Android's
             * close: the socket is shut, and a connection made to it, so the
             * accept returns and sees it closed. */
            try {
                android.system.Os.shutdown(socket.fileDescriptor, android.system.OsConstants.SHUT_RDWR)
            } catch (_: Exception) {
            }
            try {
                android.net.LocalSocket().use { it.connect(android.net.LocalSocketAddress(path.path, android.net.LocalSocketAddress.Namespace.FILESYSTEM)) }
            } catch (_: IOException) {
            }
            try {
                server.close()
            } catch (_: IOException) {
            }
            try {
                socket.close()
            } catch (_: IOException) {
            }
            path.delete()
        }

        companion object {
            /** sun_path holds 108 bytes, the end included. */
            private const val LONGEST_PATH = 100

            fun open(dir: File): InboxListener {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder for the inbox")
                val path = File(dir, MintCircuit.label(null).take(16) + ".s")
                if (path.path.toByteArray().size > LONGEST_PATH) throw IOException("the inbox's path is too long for a unix socket")
                // a path Tor reads as one word: no space, comma, quote or backslash in it
                if (path.path.any { it <= ' ' || it == ',' || it == '"' || it == '\\' }) throw IOException("the inbox's path is not one word")
                path.delete()
                val socket = android.net.LocalSocket(android.net.LocalSocket.SOCKET_STREAM)
                try {
                    socket.bind(android.net.LocalSocketAddress(path.path, android.net.LocalSocketAddress.Namespace.FILESYSTEM))
                    return Unix(path, socket, android.net.LocalServerSocket(socket.fileDescriptor))
                } catch (e: IOException) {
                    socket.close()
                    path.delete()
                    throw e
                }
            }

            /** Sockets left by an inbox of a process that ended without closing them. */
            fun sweep(dir: File) {
                dir.listFiles()?.forEach { if (it.name.endsWith(".s")) it.delete() }
            }
        }
    }
}

/** One address a payment request is paid to: what the bridge holds (an [OnionInbox], or a test's stand-in). */
interface Inbox {
    /** What this one is for, so the log tells the spare from the live one. */
    var note: String

    /** "http://<56>.onion/<32 hex>", or null when it is not open (yet, or any more). */
    val url: String?

    val isOpen: Boolean

    /** Listen, then ask Tor for the address; `done(url or null)` once, on the main thread. */
    fun open(done: (String?) -> Unit)

    /** End the address and the listener. Payments being redeemed finish; their payers do not hear back. */
    fun close()
}

/**
 * The address a Cashu payment request is paid to, over Tor, on this phone
 * (Foxy/Network/OnionInbox.swift).
 *
 * NUT-18 lets a request name where the payer's wallet sends the ecash. Foxy's
 * name an onion address that exists only while the request is on screen. The
 * payer's Foxy connects to it through Tor and posts the proofs; this phone
 * takes them, the page redeems them, and the payer is answered whether that
 * worked. Nobody sits in between, and neither phone learns the other's address.
 *
 * Tor forwards the onion's port 80 to a listener here, the one listening
 * socket in the app (tools/check-no-network.sh): a unix socket in the app's
 * private folder, or, when that cannot be had, a port on 127.0.0.1 (iOS's).
 * Other apps on the phone can reach the port, so the request's path carries
 * 128 random bits and anything else is answered 404 without being read; but on
 * the port they can also hold all four connections by saying nothing (red
 * team A5), which the unix socket, theirs to open, rules out. What gets
 * through is only a claim of payment: the mint decides.
 *
 * The bounds are iOS's: four connections at a time, 8 kB of head, 256 kB of
 * body, 30 s for a payer to send its request once connected, 100 s for the page
 * to answer (then 504), 20 s for the address to open at all; the answer, then
 * the close (the write side shut, the socket let go 2 s later, so the bytes are
 * on the wire before the close: iOS found a cut-off answer otherwise).
 */
class OnionInbox(
    override var note: String = "for the request on screen",
    private val services: OnionServices,
    /** Posts to the main thread, where `open`'s answer and every payment are handed over. */
    private val main: (Runnable) -> Unit,
    private val readPatienceMs: Long = READ_PATIENCE_MS,
    private val answerPatienceMs: Long = ANSWER_PATIENCE_MS,
    private val openPatienceMs: Long = OPEN_PATIENCE_MS,
    private val lingerMs: Long = LINGER_MS,
    /** Once a request's head is in, how long its body has ([BODY_PATIENCE_MS], and a second per 16 KB it declares). */
    private val bodyPatienceMs: Long = BODY_PATIENCE_MS,
    /**
     * The listeners to try, in order: the first that can be made and that Tor
     * forwards an address to is used. The app's is a unix socket, then the
     * loopback port; the JVM tests' the loopback port alone.
     */
    private val listeners: List<() -> InboxListener> = listOf({ InboxListener.Loopback.open() }),
    /** The body of a payment that reached the right path, on the main thread. Call the answer once. */
    private val onPayment: (body: String, answer: InboxAnswer) -> Unit,
) : Inbox {
    companion object {
        /** A request saying it is longer than this is refused unread: several hundred proofs. */
        const val LARGEST_PAYMENT = 256 * 1024
        const val LARGEST_HEAD = 8 * 1024
        const val MOST_CONNECTIONS = 4
        const val READ_PATIENCE_MS = 30_000L

        /**
         * How long a connection may take, once its head is whole, to send the body that head declared: ten seconds, and one
         * more for every 16 KB it says it carries ([HttpRequestHead.bodyPatienceMs]). Four that sent a head and then dripped
         * their bodies held every place for the whole [READ_PATIENCE_MS] (iOS 69521d2c, red team TAP-M8).
         */
        const val BODY_PATIENCE_MS = 10_000L
        const val ANSWER_PATIENCE_MS = 100_000L
        const val OPEN_PATIENCE_MS = 20_000L
        const val LINGER_MS = 2_000L

        /** The words of each status the inbox sends (OnionInbox.swift `respond`). */
        fun reason(status: Int): String = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            410 -> "Gone"
            413 -> "Payload Too Large"
            422 -> "Unprocessable Content"
            504 -> "Gateway Timeout"
            else -> "Error"
        }

        /** The bytes of an answer, byte for byte iOS's. */
        fun response(status: Int, body: String): ByteArray {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val head = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n")
            if (bytes.isNotEmpty()) head.append("Content-Type: application/json\r\n")
            head.append("\r\n")
            return head.toString().toByteArray(Charsets.UTF_8) + bytes
        }

        private val timers: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "foxy-onion-inbox-timer").apply { isDaemon = true }
        }
    }

    /** "/" and 128 random bits in hex: the secret a caller needs to be heard at all. */
    val path: String = "/" + MintCircuit.label(null)

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var serviceId: String? = null
    @Volatile private var server: InboxListener? = null
    private val connections: MutableSet<InboxConnection> = ConcurrentHashMap.newKeySet()
    private val threads: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "foxy-onion-inbox").apply { isDaemon = true } }

    override val url: String?
        get() {
            val id = serviceId ?: return null
            if (closed.get()) return null
            return "http://$id.onion$path"
        }

    /** The loopback port Tor forwards to, 0 before the listener is up or when it is a unix socket: the tests. */
    val localPort: Int get() = server?.port ?: 0

    /** The listener itself, null before it is up and once closed: the tests ask it whether it is closed. */
    internal val listener: InboxListener? get() = server

    override val isOpen: Boolean
        get() = url != null && server?.let { !it.isClosed } == true

    override fun open(done: (String?) -> Unit) {
        val reported = AtomicBoolean(false)
        val report: (String?) -> Unit = { u -> if (reported.compareAndSet(false, true)) main(Runnable { done(u) }) }
        // a deadline, because nothing else here may leave the receive screen waiting for ever
        timers.schedule({
            if (!reported.get()) {
                Log.line("[foxy] onion inbox did not open in ${openPatienceMs / 1000}s — $note")
                report(null)
                close()
            }
        }, openPatienceMs, TimeUnit.MILLISECONDS)
        threads.execute { listen(0, report) }
    }

    /* The listener at `index` of [listeners], and Tor's address for it; the
     * next one when it cannot be made or Tor makes no address for it. */
    private fun listen(index: Int, report: (String?) -> Unit) {
        if (index >= listeners.size || closed.get()) return report(null)
        val listener = try {
            listeners[index]()
        } catch (e: Exception) {
            Log.line("[foxy] onion inbox listener ${index + 1} would not start — $note (${e.javaClass.simpleName})")
            return listen(index + 1, report)
        }
        synchronized(lock) {
            if (closed.get()) {
                closeQuietly(listener)
                return report(null)
            }
            server = listener
        }
        threads.execute { acceptAll(listener) }
        val kind = if (listener.port == 0) "a unix socket" else "a loopback port"
        main(Runnable {
            if (closed.get()) return@Runnable report(null)
            services.add(listener.target) { id ->
                val keep = synchronized(lock) {
                    if (id == null || closed.get() || server !== listener) {
                        false
                    } else {
                        serviceId = id
                        true
                    }
                }
                if (!keep) {
                    if (id != null) services.remove(id)
                    val next = synchronized(lock) {
                        if (server === listener && !closed.get() && index + 1 < listeners.size) {
                            server = null
                            true
                        } else {
                            false
                        }
                    }
                    if (next) {
                        Log.line("[foxy] onion inbox: no address for $kind — $note; the next listener")
                        closeQuietly(listener)
                        threads.execute { listen(index + 1, report) }
                    } else {
                        report(null)
                    }
                    return@add
                }
                Log.line("[foxy] onion inbox open on $kind — $note")
                report(url)
            }
        })
    }

    override fun close() {
        val id: String?
        synchronized(lock) {
            if (!closed.compareAndSet(false, true)) return
            id = serviceId
        }
        if (id != null) services.remove(id)
        server?.let { closeQuietly(it) }
        server = null
        connections.forEach { closeQuietly(it) }
        connections.clear()
        Log.line("[foxy] onion inbox closed — $note")
    }

    // MARK: One connection: a request in, one answer out

    private fun acceptAll(listener: InboxListener) {
        while (!closed.get()) {
            val conn = try {
                listener.accept()
            } catch (e: IOException) {
                return
            }
            if (closed.get() || connections.size >= MOST_CONNECTIONS) {
                closeQuietly(conn)
                continue
            }
            connections.add(conn)
            threads.execute { serve(conn) }
        }
    }

    private fun serve(conn: InboxConnection) {
        val answering = AtomicBoolean(false)
        // still reading: a payer that stalls does not hold a slot
        val stall = timers.schedule({ if (!answering.get()) drop(conn) }, readPatienceMs, TimeUnit.MILLISECONDS)
        var buffer = ByteArray(16 * 1024)
        var count = 0
        var headIn = false
        try {
            val input = conn.input
            val chunk = ByteArray(65_536)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) {
                    // closed before a whole request: nothing to answer
                    stall.cancel(false)
                    return drop(conn)
                }
                if (count + n > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, count + n))
                chunk.copyInto(buffer, count, 0, n)
                count += n
                // a whole head has come: from now its body has its own patience, or the place goes
                if (!headIn && HttpRequestHead.headIsWhole(buffer, path, 0, count)) {
                    headIn = true
                    val patience = HttpRequestHead.bodyPatienceMs(buffer, bodyPatienceMs, LARGEST_PAYMENT, 0, count)
                    timers.schedule({
                        if (!answering.get() && connections.contains(conn)) {
                            Log.line("[foxy] onion inbox: a request's body did not come in time; its place is given back")
                            drop(conn)
                        }
                    }, patience, TimeUnit.MILLISECONDS)
                }
                when (val outcome = HttpRequestHead.parse(buffer, path, LARGEST_HEAD, LARGEST_PAYMENT, 0, count)) {
                    HttpRequestHead.Outcome.NeedMore -> continue
                    is HttpRequestHead.Outcome.Refuse -> {
                        stall.cancel(false)
                        return respond(conn, outcome.status, "")
                    }
                    is HttpRequestHead.Outcome.Payment -> {
                        answering.set(true)
                        stall.cancel(false)
                        return handOver(conn, outcome.body)
                    }
                }
            }
        } catch (e: IOException) {
            stall.cancel(false)
            drop(conn)
        }
    }

    private fun handOver(conn: InboxConnection, body: String) {
        val answered = AtomicBoolean(false)
        val answer: InboxAnswer = { status, text ->
            if (answered.compareAndSet(false, true)) threads.execute { respond(conn, status, text) }
        }
        timers.schedule({ answer(504, "{\"error\":\"no answer in time\"}") }, answerPatienceMs, TimeUnit.MILLISECONDS)
        main(Runnable {
            if (closed.get()) answer(410, "") else onPayment(body, answer)
        })
    }

    /* The answer, then the close: the write side shut after the bytes, and the
     * socket let go a moment later, so the payer reads all of it. */
    private fun respond(conn: InboxConnection, status: Int, body: String) {
        try {
            val out = conn.output
            out.write(response(status, body))
            out.flush()
            conn.shutdownOutput()
        } catch (e: IOException) {
            return drop(conn)
        }
        timers.schedule({ drop(conn) }, lingerMs, TimeUnit.MILLISECONDS)
    }

    private fun drop(conn: InboxConnection) {
        closeQuietly(conn)
        connections.remove(conn)
    }

    private fun closeQuietly(c: Closeable) {
        try {
            c.close()
        } catch (_: IOException) {
        }
    }
}
