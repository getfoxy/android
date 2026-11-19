package io.islandbitcoin.foxy.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ProtocolFamily
import java.net.SocketAddress
import java.net.StandardProtocolFamily
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The JDK's UnixDomainSocketAddress (Java 16), by name: the unit tests compile against Android's classes, which lack it. */
private fun unixAddress(path: String): SocketAddress =
    Class.forName("java.net.UnixDomainSocketAddress").getMethod("of", String::class.java).invoke(null, path) as SocketAddress

/**
 * Red team A5: any app on the phone could take the onion inbox's four
 * connections on its loopback port. The inbox now listens on a unix socket in
 * the app's private folder first (no other app can open it) and falls back to
 * the loopback port only when the socket cannot be made or Tor makes no
 * address for it. Android's LocalServerSocket cannot run on the JVM: here the
 * JDK's own unix socket stands in for it, behind the same InboxListener.
 */
class InboxListenerTest {
    private val inboxes = mutableListOf<OnionInbox>()
    private val payments = LinkedBlockingQueue<Pair<String, InboxAnswer>>()
    private val dir = kotlin.io.path.createTempDirectory("foxy-inbox").toFile()

    @After
    fun tearDown() {
        inboxes.forEach { it.close() }
        dir.deleteRecursively()
    }

    /** Tor's onion services, answering an id for the targets `takes` accepts and null for the rest. */
    private class Services(val takes: (String) -> Boolean) : OnionServices {
        val added = CopyOnWriteArrayList<String>()
        val removed = CopyOnWriteArrayList<String>()
        override fun add(target: String, done: (String?) -> Unit) {
            added.add(target)
            done(if (takes(target)) FakeOnionServices.ID else null)
        }

        override fun remove(serviceId: String) {
            removed.add(serviceId)
        }
    }

    /** The JDK's unix socket at a path in `dir`, as the app's LocalServerSocket would be. */
    private class JdkUnix(dir: File) : InboxListener {
        val path = File(dir, MintCircuit.label(null).take(16) + ".s")
        private val server = (ServerSocketChannel::class.java.getMethod("open", ProtocolFamily::class.java)
            .invoke(null, StandardProtocolFamily.valueOf("UNIX")) as ServerSocketChannel).apply { bind(unixAddress(path.path)) }
        override val target = "unix:" + path.path
        override val port = 0
        override val isClosed get() = !server.isOpen

        override fun accept(): InboxConnection {
            val c = server.accept()
            return object : InboxConnection {
                override val input: InputStream = Channels.newInputStream(c)
                override val output: OutputStream = Channels.newOutputStream(c)
                override fun shutdownOutput() {
                    c.shutdownOutput()
                }

                override fun close() = c.close()
            }
        }

        override fun close() {
            server.close()
            path.delete()
        }
    }

    private fun inbox(services: OnionServices, listeners: List<() -> InboxListener>) =
        OnionInbox("a test", services, { it.run() }, listeners = listeners) { body, answer -> payments.add(body to answer) }.also { inboxes.add(it) }

    private fun open(inbox: OnionInbox): String? {
        val got = LinkedBlockingQueue<Any>()
        inbox.open { got.add(it ?: "null") }
        return (got.poll(10, TimeUnit.SECONDS) ?: error("open never answered")).takeIf { it != "null" } as String?
    }

    private fun payOverUnix(path: String, request: ByteArray): ByteArray {
        SocketChannel.open(unixAddress(path)).use { c ->
            Channels.newOutputStream(c).apply {
                write(request)
                flush()
            }
            val out = ByteArrayOutputStream()
            val inp = Channels.newInputStream(c)
            val buf = ByteArray(4096)
            while (true) {
                val n = try {
                    inp.read(buf)
                } catch (_: IOException) {
                    -1
                }
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    @Test
    fun theUnixSocketComesFirstAndAPaymentReachesThePageThroughIt() {
        val services = Services { true }
        var unix: JdkUnix? = null
        var loopbackMade = false
        val inbox = inbox(services, listOf({ JdkUnix(dir).also { unix = it } }, { loopbackMade = true; InboxListener.Loopback.open() }))
        assertEquals("http://${FakeOnionServices.ID}.onion${inbox.path}", open(inbox))
        assertEquals(listOf(unix!!.target), services.added)
        assertFalse("no loopback port is opened at all", loopbackMade)
        assertEquals("no port for any app to find", 0, inbox.localPort)
        var reply = ByteArray(0)
        val t = thread { reply = payOverUnix(unix!!.path.path, Fixture.request(path = inbox.path)) }
        val (_, answer) = payments.poll(10, TimeUnit.SECONDS) ?: error("no payment reached the page")
        answer(200, "{\"ok\":true}")
        t.join(10_000)
        assertEquals(200, HttpAnswer.parse(reply)?.status)
        inbox.close()
        assertTrue(unix!!.isClosed)
        assertFalse("the socket's file goes with it", unix!!.path.exists())
    }

    @Test
    fun aUnixSocketThatCannotBeMadeFallsBackToTheLoopbackPort() {
        val services = Services { true }
        val inbox = inbox(services, listOf({ throw IOException("no unix socket here") }, { InboxListener.Loopback.open() }))
        assertEquals("http://${FakeOnionServices.ID}.onion${inbox.path}", open(inbox))
        assertTrue(inbox.localPort > 0)
        assertEquals(listOf("127.0.0.1:${inbox.localPort}"), services.added)
    }

    @Test
    fun aUnixSocketTorMakesNoAddressForIsClosedAndTheLoopbackPortTried() {
        val services = Services { !it.startsWith("unix:") }
        var unix: JdkUnix? = null
        val inbox = inbox(services, listOf({ JdkUnix(dir).also { unix = it } }, { InboxListener.Loopback.open() }))
        assertEquals("http://${FakeOnionServices.ID}.onion${inbox.path}", open(inbox))
        assertEquals(listOf(unix!!.target, "127.0.0.1:${inbox.localPort}"), services.added)
        assertTrue("the refused socket is closed", unix!!.isClosed)
        assertTrue(inbox.isOpen)
    }

    @Test
    fun noAddressForAnyListenerIsNoInbox() {
        val services = Services { false }
        val inbox = inbox(services, listOf({ JdkUnix(dir) }, { InboxListener.Loopback.open() }))
        assertNull(open(inbox))
        assertEquals(2, services.added.size)
        assertFalse(inbox.isOpen)
    }
}
