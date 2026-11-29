package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.debug.Log
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** What a relay's socket tells its holder. Called from OkHttp's threads, each at most once but [text]. */
interface RelayListener {
    /** The socket is up (the WebSocket upgrade answered 101). */
    fun opened()

    /** One message from the relay: a text frame, or a binary one read as UTF-8 (URLSessionWebSocketTask's `.data`). */
    fun text(message: String)

    /** The socket ended, and why, in words; nothing more comes after. Not called after [RelaySocket.close]. */
    fun ended(why: String)
}

/** One WebSocket to a relay, over Tor: what the Nostr code holds instead of OkHttp's. */
interface RelaySocket {
    /** Queue one text message; false when the socket is closing or gone. */
    fun send(text: String): Boolean

    /** Close it now (1001, going away), and hear nothing more from it. */
    fun close()
}

/**
 * A WebSocket to a Nostr relay, over Tor and nowhere else (Route.swift
 * `startSocket` at 8df0bb1; docs/ROUTE.md §5).
 *
 * The only WebSocket of the app's own. `wss` only, a host that passes
 * [Route.hostProblem], Tor running, and Route's door open: anything else is
 * null with nothing sent. Never the open connection, even with CONTINUE WITHOUT
 * TOR on (S11 "never for onion or Nostr"), as on iOS.
 *
 * OkHttp's WebSocket on a Tor client of its own ([RouteHttp.socketClient]): the SOCKS
 * factory with the circuit label as the login, the relay's name handed to Tor
 * (ATYP 3, [TorDns] never looks anything up), TLS end to end with the relay,
 * the generic headers on the upgrade. The relay sees a Tor exit.
 * tools/check-no-network.sh allows a WebSocket in this file and nowhere else.
 */
object RouteSocket {
    /**
     * A socket to `url` on circuit `circuit`, or null when Foxy will not open
     * one (not wss, a host it will not ask for, no Tor, or being put away).
     * `largest`: the longest message read from it, [LARGEST_MESSAGE] for a relay,
     * less for a mint's quote socket ([MintPush.LARGEST_FRAME]).
     */
    fun start(url: String, circuit: String, listener: RelayListener, largest: Int = LARGEST_MESSAGE): RelaySocket? {
        if (Route.shut()) {
            Log.line("[foxy] route: a relay socket not opened; Foxy is being put away")
            return null
        }
        if (problem(url) != null) return null
        if (!Route.tor.isRunning) return null
        // a client of its own, pinged, and kept out of the labels' pools (REL-CONN-02)
        return open(RouteHttp.socketClient(circuit), url, listener, largest)
    }

    /** Why `url` is not a relay Foxy will open a socket to, or null when it is one. */
    fun problem(url: String, torRunning: Boolean = Route.tor.isRunning): String? {
        // OkHttp's parser takes http(s) only; a wss URL is read as its https twin, which is what goes on the wire
        if (!url.startsWith("wss://")) return Route.NOT_A_MINT
        val parsed = Route.parse("https://" + url.removePrefix("wss://")) ?: return Route.NOT_A_MINT
        if (parsed.host.isEmpty()) return Route.NOT_A_MINT
        return Route.hostProblem(parsed.host, torRunning)
    }

    /**
     * The socket on `client`, the URL already checked. Internal for the wire
     * test, which hands it a `ws://` name behind a fake Tor.
     */
    internal fun open(client: OkHttpClient, url: String, listener: RelayListener, largest: Int = LARGEST_MESSAGE): RelaySocket {
        val ended = AtomicBoolean(false)
        val request = Request.Builder().url(url).build()
        val socket = capped(client, url.startsWith("wss://"), largest).newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!ended.get()) listener.opened()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!ended.get()) listener.text(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!ended.get()) listener.text(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (ended.compareAndSet(false, true)) listener.ended("the relay closed the connection")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (ended.compareAndSet(false, true)) listener.ended("the relay closed the connection")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!ended.compareAndSet(false, true)) return
                val words = when {
                    response != null -> "the relay answered ${response.code}"
                    t is IOException -> RouteHttp.failureWords(t, beforeRequest = isSocks(t))
                    else -> "The network connection was lost."
                }
                listener.ended(words)
            }
        })
        return object : RelaySocket {
            override fun send(text: String): Boolean = !ended.get() && socket.send(text)

            override fun close() {
                if (!ended.compareAndSet(false, true)) return
                // a close frame if the socket is up; cancel either way, so nothing lingers on the circuit
                socket.close(1001, null)
                socket.cancel()
            }
        }
    }

    private fun isSocks(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.any { it is Socks5Failure } || t.suppressed.any { it is Socks5Failure }

    /**
     * The longest message a relay may send: iOS's (URLSessionWebSocketTask's
     * `maximumMessageSize`, 1 MiB). OkHttp has no limit of its own: it reads a
     * frame whole, however long its header says it is, so one frame announced
     * at 700 MiB from any relay ended the process (red team A2, 2026-11-12).
     */
    const val LARGEST_MESSAGE = 1 shl 20

    /**
     * `client` with every relay frame counted before OkHttp reads it
     * ([FrameCap]), and no compression: a deflated frame could grow to any
     * size after the count, so the offer is taken off the upgrade and an
     * answer that names an extension anyway is read as naming none (OkHttp then
     * refuses a compressed frame). `secure` is wss, where the count sits on the
     * plain side of TLS; a ws URL (only the wire tests, [problem] refuses it)
     * counts on the socket itself. `largest` is the limit the count holds a
     * frame and a message to: a relay's 1 MiB, a mint quote socket's 16 KB.
     */
    internal fun capped(client: OkHttpClient, secure: Boolean, largest: Int = LARGEST_MESSAGE): OkHttpClient {
        val b = client.newBuilder().addInterceptor(NoCompression)
        if (secure) {
            val trust = client.x509TrustManager ?: throw IllegalStateException("no trust manager")
            b.sslSocketFactory(CappedTls(client.sslSocketFactory).also { it.largest = largest }, trust)
        } else {
            b.socketFactory(CappedPlain(client.socketFactory).also { it.largest = largest })
        }
        return b.build()
    }

    private const val EXTENSIONS = "Sec-WebSocket-Extensions"

    private object NoCompression : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val answer = chain.proceed(chain.request().newBuilder().removeHeader(EXTENSIONS).build())
            return if (answer.header(EXTENSIONS) == null) answer else answer.newBuilder().removeHeader(EXTENSIONS).build()
        }
    }
}

/**
 * What a relay sends, counted as it arrives, under OkHttp's reader: the HTTP
 * answer to the upgrade, then frames (RFC 6455 §5.2). A frame whose header
 * says it is longer than `limit`, or a message whose frames add up to more,
 * ends the connection (an IOException, so OkHttp's onFailure) before a byte of
 * it is handed on. An answer other than 101 has `limit` bytes after its head,
 * so the relay's status still reaches [RouteSocket]'s words.
 */
internal class FrameCap(input: InputStream, private val limit: Int = RouteSocket.LARGEST_MESSAGE) : FilterInputStream(input) {
    private enum class At { HEAD, B0, B1, LENGTH, MASK, PAYLOAD, OTHER }

    private var at = At.HEAD
    private var tail = 0 // the last bytes of the head, to find its end
    private var headBytes = 0
    private val status = StringBuilder()
    private var opcode = 0
    private var lengthBytes = 0
    private var length = 0L
    private var masked = false
    private var maskLeft = 0
    private var payloadLeft = 0L
    private var message = 0L
    private var otherLeft = 0L

    /** The refusal, once a read found it: every later read throws it. */
    private var refused: IOException? = null

    /** Where in the read being counted the frame now being read began, or -1 when it began in an earlier read. */
    private var frameStart = -1

    override fun read(): Int {
        refused?.let { throw it }
        val b = super.read()
        if (b >= 0) {
            val kept = count(byteArrayOf(b.toByte()), 0, 1)
            if (kept == 0) throw refused!!
        }
        return b
    }

    /* The bytes before a refused frame are handed on (the messages a relay
     * sent ahead of it reach the page), the refusal comes with the next read;
     * none of the refused frame's own bytes are. */
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        refused?.let { throw it }
        val n = super.read(b, off, len)
        if (n <= 0) return n
        val kept = count(b, off, n)
        if (kept == 0) throw refused!!
        return kept
    }

    override fun skip(n: Long): Long = throw IOException("a relay's frames are not skipped")

    private class Refused(why: String) : IOException("the relay sent $why")

    private fun refuse(why: String): Nothing = throw Refused(why)

    /** Counts `n` bytes at `off`; how many of them may be handed on (all, unless a refusal was found). */
    private fun count(b: ByteArray, off: Int, n: Int): Int {
        frameStart = if (at == At.B0) off else -1
        return try {
            walk(b, off, n)
            n
        } catch (e: Refused) {
            refused = e
            if (frameStart > off) frameStart - off else 0
        }
    }

    private fun walk(b: ByteArray, off: Int, n: Int) {
        var i = off
        val end = off + n
        while (i < end) {
            if (at == At.B0) frameStart = i
            when (at) {
                At.HEAD -> {
                    val c = b[i].toInt() and 0xFF
                    i++
                    headBytes++
                    if (headBytes > HEAD_LIMIT) refuse("an answer head over ${HEAD_LIMIT / 1024} KiB")
                    if (status.length < 16 && headBytes <= 16) status.append(c.toChar())
                    tail = (tail shl 8) or c
                    // the head ends where OkHttp's reader ends it (Okio's readUtf8LineStrict): at an empty line,
                    // "\r\n" or a bare "\n" alike, so a relay ending its 101 with "\n\n" cannot move the frames out
                    // from under the count (audit 2026-11-23, AND-H13)
                    if (c == 0x0A && ((tail and 0xFFFF) == 0x0A0A || (tail and 0xFFFFFF) == 0x0A0D0A)) {
                        val upgraded = status.startsWith("HTTP/1.1 101") || status.startsWith("HTTP/1.0 101")
                        at = if (upgraded) At.B0 else At.OTHER
                        otherLeft = limit.toLong()
                    }
                }
                At.OTHER -> {
                    val take = minOf((end - i).toLong(), otherLeft + 1)
                    otherLeft -= take
                    i += take.toInt()
                    if (otherLeft < 0) refuse("an answer body over ${limit / 1024} KiB")
                }
                At.B0 -> {
                    opcode = b[i].toInt() and 0x0F
                    i++
                    at = At.B1
                }
                At.B1 -> {
                    val c = b[i].toInt() and 0xFF
                    i++
                    masked = c and 0x80 != 0
                    when (val l = c and 0x7F) {
                        126 -> { lengthBytes = 2; length = 0; at = At.LENGTH }
                        127 -> { lengthBytes = 8; length = 0; at = At.LENGTH }
                        else -> { length = l.toLong(); header() }
                    }
                }
                At.LENGTH -> {
                    val c = b[i].toInt() and 0xFF
                    i++
                    // the top byte of an 8-byte length over 0x7F is a length no relay may send: refused below as negative
                    length = (length shl 8) or c.toLong()
                    if (--lengthBytes == 0) header()
                }
                At.MASK -> {
                    i++
                    if (--maskLeft == 0) at = if (payloadLeft == 0L) At.B0 else At.PAYLOAD
                }
                At.PAYLOAD -> {
                    val take = minOf((end - i).toLong(), payloadLeft)
                    payloadLeft -= take
                    i += take.toInt()
                    if (payloadLeft == 0L) at = At.B0
                }
            }
        }
    }

    /** A frame's header is complete: its length and its message's are within the limit, or the connection ends. */
    private fun header() {
        if (length < 0 || length > limit) refuse("a frame of ${if (length < 0) "over 8 EiB" else "$length bytes"} (most ${limit})")
        when (opcode) {
            0 -> message += length // a continuation adds to its message
            1, 2 -> message = length // a new text or binary message
            else -> {} // a control frame (ping, pong, close) belongs to no message; OkHttp holds it to 125 bytes
        }
        if (message > limit) refuse("a message of over $limit bytes in pieces")
        payloadLeft = length
        if (masked) {
            maskLeft = 4
            at = At.MASK
        } else {
            at = if (length == 0L) At.B0 else At.PAYLOAD
        }
    }

    private companion object {
        /** OkHttp's own limit on an answer's head (HeadersReader). */
        const val HEAD_LIMIT = 256 * 1024
    }
}

/** wss: the platform's TLS sockets, each read through a [FrameCap] on the plain side. */
private class CappedTls(private val inner: SSLSocketFactory) : SSLSocketFactory() {
    /** The longest frame or message its sockets' counts let through ([FrameCap]). */
    var largest = RouteSocket.LARGEST_MESSAGE

    override fun getDefaultCipherSuites(): Array<String> = inner.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = inner.supportedCipherSuites

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
        val tls = inner.createSocket(s, host, port, autoClose) as SSLSocket
        /* OkHttp names the server (SNI) through the platform's own socket
         * class, which this wrapper is not: so it is named here, as OkHttp
         * would. No ALPN is offered, which leaves HTTP/1.1, all a WebSocket uses. */
        try {
            val p = tls.sslParameters
            p.serverNames = listOf(SNIHostName(host))
            tls.sslParameters = p
        } catch (_: IllegalArgumentException) {
            // not a name a server can be asked for by (an address): none named
        }
        return CappedTlsSocket(tls).also { it.largest = largest }
    }

    override fun createSocket(host: String, port: Int): Socket = throw IOException("not used")

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw IOException("not used")

    override fun createSocket(host: InetAddress, port: Int): Socket = throw IOException("not used")

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw IOException("not used")
}

/** One relay's TLS socket, everything handed to the platform's but what is read, which goes through a [FrameCap]. */
private class CappedTlsSocket(private val tls: SSLSocket) : SSLSocket() {
    /** Set as it is made, before OkHttp reads a byte. */
    var largest = RouteSocket.LARGEST_MESSAGE
    private val capped: InputStream by lazy { FrameCap(tls.inputStream, largest) }

    override fun getInputStream(): InputStream = capped

    override fun getOutputStream(): OutputStream = tls.outputStream

    override fun startHandshake() = tls.startHandshake()

    override fun getSession(): SSLSession = tls.session

    override fun getHandshakeSession(): SSLSession? = tls.handshakeSession

    override fun getSupportedCipherSuites(): Array<String> = tls.supportedCipherSuites

    override fun getEnabledCipherSuites(): Array<String> = tls.enabledCipherSuites

    override fun setEnabledCipherSuites(suites: Array<String>) {
        tls.enabledCipherSuites = suites
    }

    override fun getSupportedProtocols(): Array<String> = tls.supportedProtocols

    override fun getEnabledProtocols(): Array<String> = tls.enabledProtocols

    override fun setEnabledProtocols(protocols: Array<String>) {
        tls.enabledProtocols = protocols
    }

    override fun getSSLParameters(): SSLParameters = tls.sslParameters

    override fun setSSLParameters(params: SSLParameters) {
        tls.sslParameters = params
    }

    // only asked on API 29+ (OkHttp's Android 10 platform), where the platform's socket has it
    override fun getApplicationProtocol(): String? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) tls.applicationProtocol else null

    override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener) = tls.addHandshakeCompletedListener(listener)

    override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener) = tls.removeHandshakeCompletedListener(listener)

    override fun setUseClientMode(mode: Boolean) {
        tls.useClientMode = mode
    }

    override fun getUseClientMode(): Boolean = tls.useClientMode

    override fun setNeedClientAuth(need: Boolean) {
        tls.needClientAuth = need
    }

    override fun getNeedClientAuth(): Boolean = tls.needClientAuth

    override fun setWantClientAuth(want: Boolean) {
        tls.wantClientAuth = want
    }

    override fun getWantClientAuth(): Boolean = tls.wantClientAuth

    override fun setEnableSessionCreation(flag: Boolean) {
        tls.enableSessionCreation = flag
    }

    override fun getEnableSessionCreation(): Boolean = tls.enableSessionCreation

    override fun connect(endpoint: SocketAddress?, timeout: Int) = throw IOException("already connected")

    override fun close() = tls.close()

    override fun isClosed(): Boolean = tls.isClosed

    override fun isConnected(): Boolean = tls.isConnected

    override fun isBound(): Boolean = tls.isBound

    override fun isInputShutdown(): Boolean = tls.isInputShutdown

    override fun isOutputShutdown(): Boolean = tls.isOutputShutdown

    override fun shutdownInput() = tls.shutdownInput()

    override fun shutdownOutput() = tls.shutdownOutput()

    override fun setSoTimeout(timeout: Int) {
        tls.soTimeout = timeout
    }

    override fun getSoTimeout(): Int = tls.soTimeout

    override fun getInetAddress(): InetAddress? = tls.inetAddress

    override fun getPort(): Int = tls.port

    override fun getLocalAddress(): InetAddress = tls.localAddress

    override fun getLocalPort(): Int = tls.localPort

    override fun getRemoteSocketAddress(): SocketAddress? = tls.remoteSocketAddress

    override fun getLocalSocketAddress(): SocketAddress? = tls.localSocketAddress

    override fun toString(): String = "capped $tls"
}

/** ws (the wire tests only): the circuit's own sockets, each read through a [FrameCap]. */
private class CappedPlain(private val inner: SocketFactory) : SocketFactory() {
    var largest = RouteSocket.LARGEST_MESSAGE

    override fun createSocket(): Socket = CappedPlainSocket(inner.createSocket()).also { it.largest = largest }

    override fun createSocket(host: String, port: Int): Socket = throw IOException("not used")

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw IOException("not used")

    override fun createSocket(host: InetAddress, port: Int): Socket = throw IOException("not used")

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw IOException("not used")
}

private class CappedPlainSocket(private val s: Socket) : Socket() {
    var largest = RouteSocket.LARGEST_MESSAGE
    private val capped: InputStream by lazy { FrameCap(s.getInputStream(), largest) }

    override fun connect(endpoint: SocketAddress) = s.connect(endpoint)

    override fun connect(endpoint: SocketAddress, timeout: Int) = s.connect(endpoint, timeout)

    override fun getInputStream(): InputStream = capped

    override fun getOutputStream(): OutputStream = s.getOutputStream()

    override fun close() = s.close()

    override fun isClosed(): Boolean = s.isClosed

    override fun isConnected(): Boolean = s.isConnected

    override fun isBound(): Boolean = s.isBound

    override fun isInputShutdown(): Boolean = s.isInputShutdown

    override fun isOutputShutdown(): Boolean = s.isOutputShutdown

    override fun shutdownInput() = s.shutdownInput()

    override fun shutdownOutput() = s.shutdownOutput()

    override fun setSoTimeout(timeout: Int) {
        s.soTimeout = timeout
    }

    override fun getSoTimeout(): Int = s.soTimeout

    override fun setTcpNoDelay(on: Boolean) {
        s.tcpNoDelay = on
    }

    override fun getInetAddress(): InetAddress? = s.inetAddress

    override fun getPort(): Int = s.port

    override fun getLocalAddress(): InetAddress = s.localAddress

    override fun getLocalPort(): Int = s.localPort

    override fun getRemoteSocketAddress(): SocketAddress? = s.remoteSocketAddress

    override fun getLocalSocketAddress(): SocketAddress? = s.localSocketAddress

    override fun toString(): String = "capped $s"
}
