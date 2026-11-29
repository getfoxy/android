package io.islandbitcoin.foxy.network

import io.islandbitcoin.foxy.bridge.Json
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Instant pay on the wire: a mint's quote socket is a relay socket's kind
 * (RouteSocket), over the fake Tor's SOCKS port with the quote's circuit label
 * as the login and the mint's name handed to Tor (ATYP 3); its frames capped at
 * 16 KB before they are read (iOS's `maximumMessageSize` for it); a mint with no
 * NUT-17 (the upgrade answered 404) is an end told as CLOSED; and with no Tor or
 * the door shut, nothing is dialled at all.
 */
class MintPushWireTest {
    private val mint = MockWebServer()
    private lateinit var socks: FakeSocks
    private val before = Route.tor
    private val beforeUnprotected = Route.unprotected
    private var torUp = true

    @Before
    fun up() {
        mint.start()
        socks = FakeSocks(mint.port)
        Route.tor = object : TorRoute {
            override val isRunning get() = torUp
            override val socksPort get() = if (torUp) socks.port else 0
        }
        Route.openDoor()
        RouteHttp.forgetTorConnections()
    }

    @After
    fun down() {
        Route.tor = before
        Route.unprotected = beforeUnprotected
        Route.openDoor()
        RouteHttp.forgetTorConnections()
        socks.close()
        mint.shutdown()
    }

    /** The real path below `RouteSocket.start`, on a ws:// name for the mock mint, which speaks no TLS. */
    private fun overFakeTor(): MintPushes = MintPushes(
        opener = { _, circuit, listener ->
            RouteSocket.open(RouteHttp.socketClient(circuit), "ws://mintmint.example:${mint.port}/v1/ws", listener, MintPush.LARGEST_FRAME)
        },
    )

    /** A mint that answers the subscribe, then says what `then` makes of its subId. */
    private fun mintThatSays(seen: LinkedBlockingQueue<String>, then: (subId: String) -> List<String>) {
        mint.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                seen.add(text)
                val subId = ((Json.parse(text) as Map<*, *>)["params"] as Map<*, *>)["subId"] as String
                webSocket.send("""{"jsonrpc":"2.0","result":{"status":"OK","subId":"$subId"},"id":0}""")
                for (line in then(subId)) webSocket.send(line)
            }
        }))
    }

    @Test
    fun aPaidNoticeOverTorOnTheQuotesCircuitThenTheSocketEnds() {
        val seen = LinkedBlockingQueue<String>()
        mintThatSays(seen) { subId ->
            listOf("""{"jsonrpc":"2.0","method":"subscribe","params":{"subId":"$subId","payload":{"quote":"q1","state":"PAID"}}}""")
        }
        val said = LinkedBlockingQueue<String>()
        val done = LinkedBlockingQueue<Boolean>()
        val label = "00112233445566778899aabbccddeeff"
        overFakeTor().open("wss://mintmint.example/v1/ws", "q1", label, { said.add(it) }) { done.add(it) }
        assertEquals(true, done.poll(20, TimeUnit.SECONDS))
        assertEquals("PAID", said.poll(20, TimeUnit.SECONDS))
        assertEquals("CLOSED", said.poll(20, TimeUnit.SECONDS))
        val subscribe = Json.parse(seen.poll(5, TimeUnit.SECONDS)!!) as Map<*, *>
        assertEquals("subscribe", subscribe["method"])
        val hs = socks.handshakes.single()
        assertEquals("the mint's name goes to Tor (ATYP 3)", 3, hs.atyp)
        assertEquals("mintmint.example", hs.host)
        assertEquals("the quote's circuit label is the login", label, hs.user)
        assertEquals(label, hs.pass)
        val upgrade = mint.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/ws", upgrade.path)
        assertEquals(Route.GENERIC_HEADERS["User-Agent"], upgrade.getHeader("User-Agent"))
        assertNull("no compression offered", upgrade.getHeader("Sec-WebSocket-Extensions"))
    }

    /** What a raw listener on the mint's socket hears, in order. */
    private class Heard : RelayListener {
        val events = LinkedBlockingQueue<String>()
        override fun opened() {
            events.add("opened")
        }

        override fun text(message: String) {
            events.add("text:${message.length}")
        }

        override fun ended(why: String) {
            events.add("ended:$why")
        }

        fun next(): String = events.poll(20, TimeUnit.SECONDS) ?: error("nothing within 20 s")
    }

    /** A frame of 16 KB is read; one byte more ends the socket before a byte of it is handed on (RouteSocket's FrameCap). */
    @Test
    fun aMintsFrameOver16KBEndsTheSocketUnread() {
        mint.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("x".repeat(MintPush.LARGEST_FRAME))
                webSocket.send("y".repeat(MintPush.LARGEST_FRAME + 1))
            }
        }))
        val heard = Heard()
        RouteSocket.open(RouteHttp.socketClient("0123456789abcdef"), "ws://mintmint.example:${mint.port}/v1/ws", heard, MintPush.LARGEST_FRAME)
        assertEquals("opened", heard.next())
        assertEquals("text:${MintPush.LARGEST_FRAME}", heard.next())
        val then = heard.next()
        assertTrue("the frame over 16 KB is refused, not handed on: $then", then.startsWith("ended:"))
        assertNull(heard.events.poll(300, TimeUnit.MILLISECONDS))
    }

    /** A relay's socket keeps its own 1 MiB: the mint's cap is the mint's alone. */
    @Test
    fun aRelaysSocketStillTakesItsLargerFrames() {
        mint.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("x".repeat(MintPush.LARGEST_FRAME + 1))
            }
        }))
        val heard = Heard()
        RouteSocket.open(RouteHttp.socketClient("0123456789abcdef"), "ws://relayrelay.example:${mint.port}/", heard)
        assertEquals("opened", heard.next())
        assertEquals("text:${MintPush.LARGEST_FRAME + 1}", heard.next())
    }

    /** A mint with no NUT-17 socket answers the upgrade 404: an end, told as CLOSED, and nothing open. */
    @Test
    fun aMintWithNoSocketIsAnEndToldAsClosed() {
        mint.enqueue(MockResponse().setResponseCode(404).setBody("""{"detail":"Not Found"}"""))
        val said = LinkedBlockingQueue<String>()
        val done = LinkedBlockingQueue<Boolean>()
        val pushes = overFakeTor()
        pushes.open("wss://mintmint.example/v1/ws", "q1", "0123456789abcdef", { said.add(it) }) { done.add(it) }
        assertEquals(true, done.poll(20, TimeUnit.SECONDS))
        assertEquals("CLOSED", said.poll(20, TimeUnit.SECONDS))
        assertNull(said.poll(300, TimeUnit.MILLISECONDS))
        assertEquals(0, pushes.count)
    }

    /** No Tor (even with CONTINUE WITHOUT TOR on), or Route's door shut: the real opener dials nothing. */
    @Test
    fun noTorOrTheDoorShutDialsNothing() {
        val nobody = Heard()
        torUp = false
        Route.unprotected = true
        assertNull(MintPushes.overTor("wss://mint.minibits.cash/Bitcoin/v1/ws", "0123456789abcdef", nobody))
        torUp = true
        Route.unprotected = false
        Route.shutDoor()
        assertNull(MintPushes.overTor("wss://mint.minibits.cash/Bitcoin/v1/ws", "0123456789abcdef", nobody))
        Route.openDoor()
        // and only a host Route would ask for: an onion only while Tor runs, never a LAN name or an address
        assertNull(RouteSocket.problem("wss://mintmintmintmint.onion/v1/ws", torRunning = true))
        assertEquals(Route.ONION_NEEDS_TOR, RouteSocket.problem("wss://mintmintmintmint.onion/v1/ws", torRunning = false))
        for (bad in listOf("wss://localhost/v1/ws", "wss://192.168.1.10/v1/ws", "wss://printer.local/v1/ws", "ws://mint.example/v1/ws")) {
            assertNull(bad, MintPushes.overTor(bad, "0123456789abcdef", nobody))
        }
        assertEquals("nothing reached Tor", 0, socks.connections.get())
    }
}
