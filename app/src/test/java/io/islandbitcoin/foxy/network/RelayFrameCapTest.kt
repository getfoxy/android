package io.islandbitcoin.foxy.network

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.net.Socket
import java.security.Principal
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * Red team A2 (2026-11-12, again 2026-11-19): a relay's frame was read whole,
 * however long its header said it was. A 15 MiB frame reached the page; one
 * announced at 700 MiB ended the process. Now a frame or a message over 1 MiB
 * (iOS's limit) ends the socket before it is read, compression is never
 * agreed, and the same holds over TLS (wss, what the app uses).
 */
class RelayFrameCapTest {
    private val relay = MockWebServer()
    private lateinit var socks: FakeSocks
    private val before = Route.tor
    private val lo: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val cap = RouteSocket.LARGEST_MESSAGE

    @Before
    fun up() {
        relay.start()
        socks = FakeSocks(relay.port)
        Route.tor = object : TorRoute {
            override val isRunning = true
            override val socksPort get() = socks.port
        }
        Route.openDoor()
        RouteHttp.forgetTorConnections()
    }

    @After
    fun down() {
        Route.tor = before
        RouteHttp.forgetTorConnections()
        socks.close()
        relay.shutdown()
    }

    private class Heard : RelayListener {
        val events = LinkedBlockingQueue<String>()
        override fun opened() {
            events.add("opened")
        }

        override fun text(message: String) {
            events.add("text:" + if (message.length > 64) "${message.length} chars" else message)
        }

        override fun ended(why: String) {
            events.add("ended:$why")
        }

        fun next(s: Long = 30): String = events.poll(s, TimeUnit.SECONDS) ?: error("nothing within $s s")
    }

    private fun event(chars: Int) = "[\"EVENT\",\"s\",{\"content\":\"" + "A".repeat(chars) + "\"}]"

    private fun sendOnOpen(vararg messages: String) {
        relay.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                messages.forEach { webSocket.send(it) }
            }
        }))
    }

    @Test
    fun aFrameOverOneMiBEndsTheSocketUnread() {
        sendOnOpen(event(15 * 1024 * 1024))
        val heard = Heard()
        RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${relay.port}/", heard)
        assertEquals("opened", heard.next())
        val then = heard.next()
        assertTrue("the 15 MiB frame is refused, not handed on: $then", then.startsWith("ended:"))
        assertNull(heard.events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aMessageOfExactlyOneMiBIsTakenAndOneByteMoreIsNot() {
        val exactly = event(cap - event(0).length)
        assertEquals(cap, exactly.length)
        sendOnOpen(exactly, "[\"EOSE\",\"s\"]", event(cap - event(0).length + 1))
        val heard = Heard()
        RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${relay.port}/", heard)
        assertEquals("opened", heard.next())
        assertEquals("text:$cap chars", heard.next())
        assertEquals("text:[\"EOSE\",\"s\"]", heard.next())
        assertTrue(heard.next().startsWith("ended:"))
    }

    @Test
    fun noCompressionIsOfferedAndAnAnswerClaimingItIsReadAsNone() {
        // the relay says it agreed to permessage-deflate, unasked, and sends a compressed (RSV1) frame
        val got = LinkedBlockingQueue<String>()
        val server = rawRelay(extra = "Sec-WebSocket-Extensions: permessage-deflate\r\n", headers = got) { out ->
            // a deflated "hello" with RSV1 set: what a 1 KiB frame inflating to 1 GiB would look like to the reader
            out.write(byteArrayOf(0xC1.toByte(), 7, 0xF2.toByte(), 0x48, 0xCD.toByte(), 0xC9.toByte(), 0xC9.toByte(), 0x07, 0x00))
            out.flush()
        }
        val heard = Heard()
        RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${server.localPort}/", heard)
        assertEquals("opened", heard.next())
        assertTrue(heard.next().startsWith("ended:"))
        val head = got.poll(5, TimeUnit.SECONDS)!!
        assertTrue("no extension offered: $head", !head.contains("Sec-WebSocket-Extensions", ignoreCase = true))
        server.close()
    }

    @Test
    fun aMessageOverOneMiBInPiecesIsRefused() {
        val piece = ByteArray(700 * 1024) { 'A'.code.toByte() }
        val server = rawRelay { out ->
            out.write(frameHead(fin = false, opcode = 1, length = piece.size.toLong()))
            out.write(piece)
            out.write(frameHead(fin = true, opcode = 0, length = piece.size.toLong()))
            out.write(piece)
            out.flush()
        }
        val heard = Heard()
        RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${server.localPort}/", heard)
        assertEquals("opened", heard.next())
        assertTrue(heard.next().startsWith("ended:"))
        server.close()
    }

    @Test
    fun aFrameAnnouncedAt700MiBEndsTheSocketAtItsHeader() {
        val streamed = AtomicLong(0)
        val server = rawRelay { out ->
            out.write(frameHead(fin = true, opcode = 1, length = 700L * 1024 * 1024))
            val chunk = ByteArray(1 shl 20) { 'A'.code.toByte() }
            repeat(700) {
                out.write(chunk)
                streamed.addAndGet(chunk.size.toLong())
            }
        }
        val crashed = LinkedBlockingQueue<String>()
        val was = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> crashed.add("${t.name}: $e") }
        try {
            val heard = Heard()
            RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${server.localPort}/", heard)
            assertEquals("opened", heard.next())
            assertTrue(heard.next(20).startsWith("ended:"))
            assertTrue("refused at the header, not after reading it: ${streamed.get() / 1048576} MiB sent", streamed.get() < 64L * 1024 * 1024)
            assertNull(crashed.poll(200, TimeUnit.MILLISECONDS))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(was)
            server.close()
        }
    }

    @Test
    fun overTlsTheSameCapAndTheRelayIsNamedInTheHandshake() {
        val tls = TestTls.make("relayrelay.example")
        relay.useHttps(tls.server.socketFactory, false)
        sendOnOpen("[\"EOSE\",\"s\"]", event(2 * 1024 * 1024))
        val client = RouteHttp.torClient("0123456789abcdef").newBuilder().sslSocketFactory(tls.client.socketFactory, tls.trust).build()
        val heard = Heard()
        RouteSocket.open(client, "wss://relayrelay.example:${relay.port}/", heard)
        assertEquals("opened", heard.next())
        assertEquals("text:[\"EOSE\",\"s\"]", heard.next())
        assertTrue(heard.next().startsWith("ended:"))
        val upgrade = relay.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("relayrelay.example", tls.names.poll(5, TimeUnit.SECONDS))
        assertNull(upgrade.getHeader("Sec-WebSocket-Extensions"))
    }

    @Test
    fun theCounterRefusesAtTheHeaderBeforeAnyPayload() {
        val head = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n".toByteArray()
        val small = frameHead(fin = true, opcode = 1, length = 5) + "hello".toByteArray()
        val ping = frameHead(fin = true, opcode = 9, length = 0)
        val big = frameHead(fin = true, opcode = 2, length = cap + 1L)
        val all = head + small + ping + big + ByteArray(16)
        val read = FrameCap(ByteArrayInputStream(all))
        val into = ByteArray(all.size)
        var n = 0
        val failure = try {
            // one byte at a time: a header split across reads is counted as one
            while (true) {
                val b = read.read()
                if (b < 0) break
                into[n++] = b.toByte()
            }
            null
        } catch (e: IOException) {
            e
        }
        assertTrue(failure != null)
        assertEquals("everything before the big frame's last header byte", head.size + small.size + ping.size + big.size - 1, n)

        // a masked frame from a relay is counted with its mask; an 8-byte length with the top bit set is refused
        val masked = frameHead(fin = true, opcode = 1, length = 3, masked = true) + byteArrayOf(1, 2, 3, 4) + "abc".toByteArray()
        val huge = byteArrayOf(0x81.toByte(), 127, 0x80.toByte(), 0, 0, 0, 0, 0, 0, 1)
        val r2 = FrameCap(ByteArrayInputStream(head + masked + huge))
        val buf = ByteArray(4096)
        val e2 = try {
            while (r2.read(buf) >= 0) Unit
            null
        } catch (e: IOException) {
            e
        }
        assertTrue(e2 != null)

        // an answer that is not 101 passes through, up to the limit
        val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 2\r\n\r\nno".toByteArray()
        val r3 = FrameCap(ByteArrayInputStream(notFound))
        assertEquals(notFound.size, r3.readBytes().size)
    }

    /**
     * Audit 2026-11-23, AND-H13: OkHttp reads the 101 head with Okio's readUtf8LineStrict, which takes a bare
     * line feed as a line's end. A relay ending its head with "\n\n" left the counter in the head, so a frame
     * announced at 3 MiB whose payload began with "\r\n\r\n" was counted as small frames and reached the page.
     * End to end, as the validation found it (its scratch test, made real): the socket ends, nothing is read.
     */
    @Test
    fun andH13_aBareLineFeedHeadDoesNotMoveTheFramesOutFromUnderTheCount() {
        val k = (3 * 1024 * 1024) / 127
        val chunk = byteArrayOf(0x01, 0x7D) + ByteArray(125) { 'A'.code.toByte() }
        val payloadLen = 4L + 127L * k
        val server = ServerSocket(0, 1, lo)
        socks.forwardTo = server.localPort
        thread(isDaemon = true) {
            try {
                server.accept().use { c ->
                    val inp = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    var key = ""
                    while (true) {
                        val line = inp.readLine() ?: return@thread
                        if (line.isEmpty()) break
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(":").trim()
                    }
                    val accept = java.util.Base64.getEncoder().encodeToString(
                        java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                    )
                    val out = java.io.BufferedOutputStream(c.getOutputStream())
                    out.write("HTTP/1.1 101 Switching Protocols\nUpgrade: websocket\nConnection: Upgrade\nSec-WebSocket-Accept: $accept\n\n".toByteArray())
                    out.write(frameHead(fin = true, opcode = 1, length = payloadLen))
                    out.write("\r\n\r\n".toByteArray())
                    repeat(k) { out.write(chunk) }
                    out.flush()
                    Thread.sleep(10_000)
                }
            } catch (_: Exception) {
            }
        }
        val heard = Heard()
        RouteSocket.open(RouteHttp.torClient("0123456789abcdef"), "ws://relayrelay.example:${server.localPort}/", heard)
        assertEquals("opened", heard.next())
        val then = heard.next()
        assertTrue("the over-cap frame ends the socket unread, got $then", then.startsWith("ended:"))
        server.close()
    }

    /** The same at the counter: a head ended "\n\n" or "\r\n\n" is a head ended, as it is to OkHttp. */
    @Test
    fun theCounterEndsTheHeadWhereOkHttpDoes() {
        for (head in listOf(
            "HTTP/1.1 101 Switching Protocols\nUpgrade: websocket\n\n",
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\n",
            "HTTP/1.1 101 Switching Protocols\nUpgrade: websocket\r\n\r\n",
        )) {
            val all = head.toByteArray() + frameHead(fin = true, opcode = 2, length = cap + 1L) + "\r\n\r\n".toByteArray()
            val r = FrameCap(ByteArrayInputStream(all))
            val buf = ByteArray(4096)
            val failure = try {
                while (r.read(buf) >= 0) Unit
                null
            } catch (e: IOException) {
                e
            }
            assertTrue("refused after ${head.replace("\r", "\\r").replace("\n", "\\n")}", failure != null)
        }
    }

    private fun frameHead(fin: Boolean, opcode: Int, length: Long, masked: Boolean = false): ByteArray {
        val b0 = (if (fin) 0x80 else 0) or opcode
        val m = if (masked) 0x80 else 0
        return when {
            length < 126 -> byteArrayOf(b0.toByte(), (m or length.toInt()).toByte())
            length < 65536 -> byteArrayOf(b0.toByte(), (m or 126).toByte(), (length shr 8).toByte(), length.toByte())
            else -> java.nio.ByteBuffer.allocate(10).put(b0.toByte()).put((m or 127).toByte()).putLong(length).array()
        }
    }

    /** A relay that answers the upgrade by hand (adding `extra` headers) and then runs `then` on its output. */
    private fun rawRelay(extra: String = "", headers: LinkedBlockingQueue<String>? = null, then: (OutputStream) -> Unit): ServerSocket {
        val server = ServerSocket(0, 1, lo)
        socks.forwardTo = server.localPort
        thread(isDaemon = true) {
            try {
                server.accept().use { c ->
                    val inp = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    var key = ""
                    val head = StringBuilder()
                    while (true) {
                        val line = inp.readLine() ?: return@thread
                        if (line.isEmpty()) break
                        head.append(line).append("\n")
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(":").trim()
                    }
                    headers?.add(head.toString())
                    val accept = java.util.Base64.getEncoder().encodeToString(
                        java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                    )
                    val out = c.getOutputStream()
                    out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n$extra\r\n".toByteArray())
                    then(out)
                    Thread.sleep(5_000)
                }
            } catch (_: Exception) {
            }
        }
        return server
    }
}

/** A throwaway certificate for one name, made with the JDK's keytool, and the contexts that serve and trust it. */
internal class TestTls(val server: SSLContext, val client: SSLContext, val trust: X509TrustManager, val names: LinkedBlockingQueue<String>) {
    /** The server's key chooser, noting the name (SNI) each client asked for. */
    private class Noting(private val inner: X509ExtendedKeyManager, private val names: LinkedBlockingQueue<String>) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = inner.getClientAliases(keyType, issuers)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = inner.chooseClientAlias(keyType, issuers, socket)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = inner.getServerAliases(keyType, issuers)
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? {
            val session = (socket as? SSLSocket)?.handshakeSession as? ExtendedSSLSession
            session?.requestedServerNames?.filterIsInstance<SNIHostName>()?.forEach { names.add(it.asciiName) }
            return inner.chooseServerAlias(keyType, issuers, socket)
        }
        override fun getCertificateChain(alias: String?) = inner.getCertificateChain(alias)
        override fun getPrivateKey(alias: String?) = inner.getPrivateKey(alias)
    }

    companion object {
        fun make(name: String): TestTls {
            val dir = kotlin.io.path.createTempDirectory("foxy-tls").toFile()
            try {
                val store = File(dir, "k.p12")
                val keytool = File(System.getProperty("java.home"), "bin/keytool").path
                val p = ProcessBuilder(
                    keytool, "-genkeypair", "-noprompt", "-keystore", store.path, "-storetype", "PKCS12",
                    "-storepass", "changeit", "-keypass", "changeit", "-alias", "relay", "-keyalg", "EC",
                    "-groupname", "secp256r1", "-validity", "2", "-dname", "CN=$name", "-ext", "SAN=dns:$name",
                ).redirectErrorStream(true).start()
                val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
                check(p.waitFor() == 0) { "keytool: $out" }
                val ks = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "changeit".toCharArray()) } }
                val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "changeit".toCharArray()) }
                val names = LinkedBlockingQueue<String>()
                val km = Noting(kmf.keyManagers.filterIsInstance<X509ExtendedKeyManager>().first(), names)
                val serverCtx = SSLContext.getInstance("TLS").apply { init(arrayOf(km), null, null) }
                val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, null)
                    setCertificateEntry("relay", ks.getCertificate("relay"))
                }
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
                val tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
                val clientCtx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
                return TestTls(serverCtx, clientCtx, tm, names)
            } finally {
                dir.deleteRecursively()
            }
        }
    }
}
