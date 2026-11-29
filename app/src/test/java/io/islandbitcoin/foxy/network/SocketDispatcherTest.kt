package io.islandbitcoin.foxy.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Review r2 of instant pay, S-L1: a socket (a relay's, a mint quote's) is a
 * running OkHttp call for its whole life, a socket that hangs at open
 * included, and every socket shared the requests' dispatcher (64 running calls
 * at most). With 64 sockets open a mint poll waited in OkHttp's queue until one
 * ended: a payment seen later than with no socket. The sockets now have a
 * dispatcher of their own, with no limit of OkHttp's (iOS's sockets each have a
 * URLSession of their own), so no socket ever takes a request's place. OkHttp
 * never counted a socket against its host's five (a WebSocket's call keeps a
 * count of its own), and the sockets' own dispatcher keeps it so: a sixth
 * socket to one host opens as iOS's would.
 */
class SocketDispatcherTest {
    private val mint = MockWebServer()
    private lateinit var socks: FakeSocks
    private val before = Route.tor
    private val upgrades = AtomicInteger(0)
    private val opened = ArrayList<RelaySocket>()
    private var pushes: MintPushes? = null

    @Before
    fun up() {
        mint.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/ws", "/" -> {
                    upgrades.incrementAndGet()
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {}
                    })
                }
                // a slow mint: its answer comes after four seconds
                "/v1/mint/quote/bolt11/slow" -> MockResponse().setHeadersDelay(4, TimeUnit.SECONDS).setBody("""{"state":"UNPAID"}""")
                else -> MockResponse().setBody("""{"state":"PAID"}""")
            }
        }
        mint.start()
        socks = FakeSocks(mint.port)
        Route.tor = object : TorRoute {
            override val isRunning get() = true
            override val socksPort get() = socks.port
        }
        Route.openDoor()
        RouteHttp.forgetTorConnections()
    }

    @After
    fun down() {
        pushes?.endAllSilently()
        opened.forEach { it.close() }
        Route.tor = before
        Route.openDoor()
        RouteHttp.forgetTorConnections()
        socks.close()
        // a server shut down while a slow runner still closes its sixty-four sockets may throw: cleanup only, the test is decided
        try { mint.shutdown() } catch (_: java.io.IOException) {}
    }

    private val quiet = object : RelayListener {
        override fun opened() {}

        override fun text(message: String) {}

        override fun ended(why: String) {}
    }

    private fun waitFor(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
        while (!ok()) {
            assertTrue(what, System.nanoTime() < until)
            Thread.sleep(20)
        }
    }

    private fun poll(path: String, label: String, answers: LinkedBlockingQueue<String>) {
        val request = RouteRequest("http://mintmint.example:${mint.port}$path".toHttpUrl())
        RouteHttp.torCall(request, label).start { answer ->
            answers.add("$path " + ((answer as? RouteAnswer.Done)?.status ?: answer.javaClass.simpleName))
        }
    }

    /**
     * The keeper's rule at OkHttp's door: four quote sockets open at a mint and sixty relay sockets (64, the requests'
     * limit), a slow poll out, and the poll and its hedge still leave at once, the hedge answered first.
     */
    @Test
    fun aPollAndItsHedgeLeaveAtOnceBesideSixtyFourSockets() {
        val p = MintPushes(opener = { _, circuit, listener ->
            RouteSocket.open(RouteHttp.socketClient(circuit), "ws://mintmint.example:${mint.port}/v1/ws", listener, MintPush.LARGEST_FRAME)
        })
        pushes = p
        val done = LinkedBlockingQueue<Boolean>()
        for (i in 1..MintPush.MOST_OPEN) p.open("wss://mintmint.example/v1/ws", "q$i", "00112233445566778899aabbccdd00f$i", {}) { done.add(it) }
        repeat(MintPush.MOST_OPEN) { assertEquals(true, done.poll(20, TimeUnit.SECONDS)) }
        waitFor("the four sockets are up") { upgrades.get() == MintPush.MOST_OPEN }
        for (i in 1..60) opened.add(RouteSocket.open(RouteHttp.socketClient("%032x".format(i)), "ws://relayrelay.example:${mint.port}/", quiet))
        waitFor("the sixty relay sockets are up") { upgrades.get() == MintPush.MOST_OPEN + 60 }
        val answers = LinkedBlockingQueue<String>()
        val began = System.nanoTime()
        poll("/v1/mint/quote/bolt11/slow", "0123456789abcdef0123456789abcdef", answers)
        Thread.sleep(200)
        // the hedge, on another circuit, as the watch asks a mint that has said nothing
        poll("/v1/mint/quote/bolt11/q1", "fedcba9876543210fedcba9876543210", answers)
        val first = answers.poll(20, TimeUnit.SECONDS)
        val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertEquals("the hedge answered first, not after the slow poll", "/v1/mint/quote/bolt11/q1 200", first)
        assertTrue("the hedge answered at once ($ms ms), not in OkHttp's queue", ms < 2_500)
        assertEquals("/v1/mint/quote/bolt11/slow 200", answers.poll(20, TimeUnit.SECONDS))
    }

    /** iOS opens as many sockets as Foxy asks for (a URLSession each): a sixth, an eighth, to one host is not held back. */
    @Test
    fun aSixthSocketToOneHostOpensAsOnIOS() {
        val heard = LinkedBlockingQueue<String>()
        for (i in 1..8) {
            opened.add(RouteSocket.open(RouteHttp.socketClient("%032x".format(i)), "ws://relayrelay.example:${mint.port}/", object : RelayListener {
                override fun opened() {
                    heard.add("opened")
                }

                override fun text(message: String) {}

                override fun ended(why: String) {
                    heard.add("ended:$why")
                }
            }))
        }
        repeat(8) { assertEquals("socket ${it + 1} of 8 opened", "opened", heard.poll(10, TimeUnit.SECONDS)) }
        assertEquals(8, upgrades.get())
    }

    /** One dispatcher for every socket, never the requests'; no limit of OkHttp's on it; nothing of a socket's in the requests' count. */
    @Test
    fun theSocketsHaveADispatcherOfTheirOwn() {
        val sockets = RouteHttp.socketClient("aa".repeat(16)).dispatcher
        assertSame("every socket's, relay or quote", sockets, RouteHttp.socketClient("bb".repeat(16)).dispatcher)
        val requests = RouteHttp.torClient("cc".repeat(16)).dispatcher
        assertNotSame("never the requests'", requests, sockets)
        assertEquals(Int.MAX_VALUE, sockets.maxRequests)
        assertEquals(Int.MAX_VALUE, sockets.maxRequestsPerHost)
        // and RouteSocket's capped client (the frame count's) keeps it
        val heard = LinkedBlockingQueue<String>()
        val running = requests.runningCallsCount()
        opened.add(RouteSocket.open(RouteHttp.socketClient("dd".repeat(16)), "ws://relayrelay.example:${mint.port}/", object : RelayListener {
            override fun opened() {
                heard.add("opened")
            }

            override fun text(message: String) {}

            override fun ended(why: String) {}
        }))
        assertNotNull(heard.poll(10, TimeUnit.SECONDS))
        waitFor("the socket is a running call of the sockets'") { sockets.runningCallsCount() >= 1 }
        assertEquals("and none of the requests'", running, requests.runningCallsCount())
    }
}
