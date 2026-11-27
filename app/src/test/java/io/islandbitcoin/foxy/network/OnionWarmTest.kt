package io.islandbitcoin.foxy.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The way to a receiver's onion opened ahead of its payment ([OnionPost.open]) and handed to the payment
 * ([OnionPost.send]'s `warm`): measured on two phones, Tor took 6 to 10 s to reach the receiver's phone, and that wait
 * began only once the token was made (iOS a09bf299, FoxyTests/OnionWarmTests.swift, test for test). A SOCKS server of
 * the test's own ([FakeSocks]) answers CONNECT after a delay of the test's choosing and joins the stream to a stand-in
 * receiver on loopback, which reads one request and answers it, or lets a connection that sends nothing go, as a
 * receiver's inbox does after its five seconds ([OnionInbox.HEAD_PATIENCE_MS]). Nothing leaves the machine.
 */
class OnionWarmTest {
    private val url = "http://" + "a".repeat(55) + "d.onion/" + "ab".repeat(8)
    private val body = "{\"id\":\"x\",\"mint\":\"https://m.test\",\"unit\":\"sat\",\"proofs\":[]}".toByteArray()
    private val closers = CopyOnWriteArrayList<AutoCloseable>()

    @After
    fun tearDown() {
        closers.forEach { runCatching { it.close() } }
    }

    /** The receiver's side: each request it read whole, and how long it lets a connection that sent nothing stay. */
    private inner class Receiver {
        val requests = CopyOnWriteArrayList<String>()
        @Volatile var idleCloseMs: Int = 0
        private val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).also { closers.add(it) }
        val port: Int get() = server.localPort

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s: Socket = try { server.accept() } catch (e: IOException) { break }
                    closers.add(s)
                    thread(isDaemon = true) { serve(s) }
                }
            }
        }

        private fun serve(s: Socket) {
            try {
                s.soTimeout = idleCloseMs
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                val input = s.getInputStream()
                while (true) {
                    val n = try { input.read(chunk) } catch (e: SocketTimeoutException) { -1 }
                    // nothing came in time, or the payer went: let go
                    if (n < 0) return s.close()
                    buffer.write(chunk, 0, n)
                    val text = buffer.toString(Charsets.UTF_8.name())
                    val end = text.indexOf("\r\n\r\n")
                    if (end < 0) continue
                    val length = text.substring(0, end).split("\r\n").firstNotNullOfOrNull { line ->
                        val p = line.split(":", limit = 2)
                        if (p.size == 2 && p[0].lowercase() == "content-length") p[1].trim().toIntOrNull() else null
                    } ?: 0
                    if (buffer.size() - (end + 4) >= length) break
                }
                requests.add(buffer.toString(Charsets.UTF_8.name()))
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\n{\"ok\":true}".toByteArray())
                s.getOutputStream().flush()
                s.close()
            } catch (_: IOException) {
            }
        }
    }

    private class Rig(val tor: FakeSocks, val receiver: Receiver) {
        val logins: List<String> get() = tor.handshakes.map { it.user }
        val connects: Int get() = tor.handshakes.size
        val route = object : TorRoute {
            override val isRunning = true
            override val socksPort get() = tor.port
        }
    }

    private fun rig(connectDelayMs: Long = 800): Rig {
        val receiver = Receiver()
        val tor = FakeSocks(receiver.port).also { closers.add(it) }
        tor.grantAfterMs = connectDelayMs
        return Rig(tor, receiver)
    }

    /** Opened as PAY or the pay screen opens it; `opened` heard on the latch. */
    private fun open(
        r: Rig,
        target: String = url,
        circuit: String = "feedfacefeedface",
        life: Long = OnionPost.WARM_LIFE_MS,
        timeoutMs: Long = 10_000,
    ): Pair<OnionPost.Warm?, Opened> {
        val heard = Opened()
        val warm = OnionPost.open(target, circuit, timeoutMs = timeoutMs, life = life, tor = r.route, doorShut = { false }) { heard.tell(it) }
        return warm to heard
    }

    private class Opened {
        private val latch = CountDownLatch(1)
        private val said = AtomicReference<OnionPost.Failure?>()
        fun tell(f: OnionPost.Failure?) {
            said.set(f)
            latch.countDown()
        }
        fun await(): OnionPost.Failure? {
            assertTrue("Tor's answer to the CONNECT ahead was never told", latch.await(5, TimeUnit.SECONDS))
            return said.get()
        }
    }

    /** Sent with or without a way opened ahead: the answer, and how long from `send` to it, in ms. */
    private fun post(r: Rig, warm: OnionPost.Warm?, circuit: String = "c0ffee00c0ffee00"): Pair<OnionPost.Result?, Long> {
        val came = CountDownLatch(1)
        val got = AtomicReference<OnionPost.Result?>()
        val started = System.nanoTime()
        OnionPost.send(url, body, circuit, timeoutMs = 10_000, tor = r.route, doorShut = { false }, answerMs = 10_000, warm = warm) {
            got.set(it)
            came.countDown()
        }
        assertTrue("no answer", came.await(15, TimeUnit.SECONDS))
        return got.get() to (System.nanoTime() - started) / 1_000_000
    }

    private fun status(r: OnionPost.Result?): Int? = (r as? OnionPost.Result.Done)?.status

    /** Opened at PAY and connected while the token is made: the payment goes on that connection the moment it is handed over. */
    @Test
    fun thePaymentGoesOnTheWayOpenedAheadWithoutWaitingForTor() {
        val r = rig(connectDelayMs = 1_500)
        val (warm, opened) = open(r)
        assertTrue(warm != null)
        assertNull(opened.await())
        val (result, took) = post(r, warm)
        assertEquals(200, status(result))
        assertTrue("the payment waited ${took} ms for a CONNECT the way opened ahead had already made", took < 1_000)
        assertEquals("one CONNECT, the one made ahead", 1, r.connects)
        assertEquals(1, r.receiver.requests.size)
        assertEquals(listOf("feedfacefeedface"), r.logins)
    }

    /** Handed over while Tor is still reaching their phone: it goes the moment Tor says connected, once. */
    @Test
    fun aPaymentHandedOverWhileStillConnectingGoesOnceItConnects() {
        val r = rig(connectDelayMs = 1_200)
        val (warm, _) = open(r)
        val (result, took) = post(r, warm)
        assertEquals(200, status(result))
        assertTrue("$took ms", took < 2_500)
        assertEquals(1, r.connects)
        assertEquals(1, r.receiver.requests.size)
    }

    /** The payment failed or was stopped before it was made: the way opened ahead is let go with nothing sent. */
    @Test
    fun aWayLetGoSendsNothing() {
        val r = rig(connectDelayMs = 200)
        val (warm, opened) = open(r)
        opened.await()
        warm!!.drop("the payment was stopped")
        Thread.sleep(500)
        assertEquals("something was sent on a way that was let go", 0, r.receiver.requests.size)
        assertTrue(warm.ended)
        // and once let go it carries nothing: a payment after takes a new stream on its circuit
        val (result, _) = post(r, warm)
        assertEquals(200, status(result))
        assertEquals(2, r.connects)
        assertEquals("the new stream is on the same circuit's name", listOf("feedfacefeedface", "feedfacefeedface"), r.logins)
    }

    /**
     * Their inbox lets a connection that sends nothing go (five seconds on a phone, half a second here): the payment takes
     * a new stream on the same circuit, before anything of it went, and is answered; never "answer lost".
     */
    @Test
    fun aWayTheirSideLetGoIsNotUsedAndThePaymentStillGoes() {
        val r = rig(connectDelayMs = 200)
        r.receiver.idleCloseMs = 500
        val (warm, opened) = open(r)
        opened.await()
        Thread.sleep(1_200)
        assertTrue("their side's close was not heard", warm!!.ended)
        r.receiver.idleCloseMs = 0
        val (result, _) = post(r, warm)
        assertEquals(200, status(result))
        assertEquals(1, r.receiver.requests.size)
        assertEquals(listOf("feedfacefeedface", "feedfacefeedface"), r.logins)
    }

    /** Connected longer ago than their inbox can be trusted to wait: not used, a new stream on its circuit instead. */
    @Test
    fun aWayConnectedTooLongAgoIsNotUsed() {
        val r = rig(connectDelayMs = 100)
        val (warm, opened) = open(r)
        opened.await()
        Thread.sleep(OnionPost.WARM_FRESH_MS + 300)
        val (result, _) = post(r, warm)
        assertEquals(200, status(result))
        assertEquals(2, r.connects)
        assertEquals(1, r.receiver.requests.size)
        assertEquals("the new stream is under the same circuit name", listOf("feedfacefeedface", "feedfacefeedface"), r.logins)
        assertTrue("the old connection is let go, nothing sent on it", warm!!.ended)
    }

    /**
     * Used only while still connecting or within half a second of connected (review F1): their inbox's five seconds began
     * before this phone heard connected, so a payment sent later on that connection could be cut after it went ("answer
     * lost", no Nostr). One second after connected, which the first limit of two seconds took, is a new stream under the
     * same circuit name; at once after connected, the way opened ahead.
     */
    @Test
    fun aWayIsUsedOnlyWithinHalfASecondOfConnecting() {
        assertTrue("${OnionPost.WARM_FRESH_MS} ms", OnionPost.WARM_FRESH_MS <= 500)
        val r = rig(connectDelayMs = 100)
        val (warm, opened) = open(r)
        opened.await()
        Thread.sleep(1_000)
        val (result, _) = post(r, warm)
        assertEquals(200, status(result))
        assertEquals("a way connected a second ago carried the payment", 2, r.connects)
        assertEquals(1, r.receiver.requests.size)
        assertEquals(listOf("feedfacefeedface", "feedfacefeedface"), r.logins)
        // fresh: posted the moment connected is heard, it goes on the way opened ahead, no second CONNECT
        val r2 = rig(connectDelayMs = 100)
        val (fresh, opened2) = open(r2, circuit = "0123456789abcdef")
        opened2.await()
        val (result2, _) = post(r2, fresh)
        assertEquals(200, status(result2))
        assertEquals("a fresh way was not used", 1, r2.connects)
        assertEquals(1, r2.receiver.requests.size)
    }

    /**
     * A payment handed to a way still connecting has its own budget from then, not what is left of the open's (iOS: `attach`
     * swaps the clock, and NWConnection has no socket timeout of its own; review A-L1 of ab4/requests). Scaled: the open's
     * budget 1 s, Tor answers the CONNECT after 3 s, the payment's own budget 10 s. The socket's read timeout was the
     * open's budget and a second, which cut the CONNECT at 2 s as "lost before sending", and the page then asked again with
     * no way, a full rendezvous more.
     */
    @Test
    fun aPaymentHandedToAWayStillConnectingHasItsOwnBudget() {
        val r = rig(connectDelayMs = 3_000)
        val (warm, opened) = open(r, timeoutMs = 1_000)
        val (result, _) = post(r, warm)
        assertEquals("the payment, handed over while connecting, waits its own 10 s", 200, status(result))
        assertNull("the way was told it connected", opened.await())
        assertEquals("one CONNECT, the one made ahead", 1, r.connects)
        assertEquals(1, r.receiver.requests.size)
    }

    /** And a way nobody takes is still ended at the open's own budget, by its clock, with nothing sent. */
    @Test
    fun aWayNobodyTakesEndsAtTheOpensOwnBudget() {
        val r = rig(connectDelayMs = 3_000)
        val started = System.nanoTime()
        val (warm, opened) = open(r, timeoutMs = 1_000)
        assertEquals(OnionPost.Failure.TimedOut, opened.await())
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("ended at $ms ms, not at its 1 s", ms in 900..2_500)
        assertTrue(warm!!.ended)
        Thread.sleep(2_500)
        assertEquals("nothing sent", 0, r.receiver.requests.size)
    }

    /** Tor could not find their address on the way ahead: the payment is asked as it always was, on a new stream, and its failure means what it always meant. */
    @Test
    fun aWayThatFailedLeavesThePaymentAsItWas() {
        val r = rig(connectDelayMs = 100)
        r.tor.refuseNext = 2
        r.tor.refuseWith = 0xF0
        val (warm, opened) = open(r)
        assertEquals(OnionPost.Failure.Unreachable(0xF0), opened.await())
        val (result, _) = post(r, warm)
        assertEquals(OnionPost.Result.Failed(OnionPost.Failure.Unreachable(0xF0)), result)
        assertEquals(2, r.connects)
        assertEquals(0, r.receiver.requests.size)
    }

    /** A way opened to another address is never used for this payment, and is let go. */
    @Test
    fun aWayToAnotherAddressIsNotUsed() {
        val r = rig(connectDelayMs = 100)
        val (warm, opened) = open(r, target = "http://" + "b".repeat(55) + "d.onion/x")
        opened.await()
        val (result, _) = post(r, warm, circuit = "0123456789abcdef")
        assertEquals(200, status(result))
        assertEquals(listOf("feedfacefeedface", "0123456789abcdef"), r.logins)
        assertTrue(warm!!.ended)
    }

    /** No payment comes to it: let go at the end of its life, nothing sent (OnionPost.swift `warmLife`). */
    @Test
    fun aWayNoPaymentComesToIsLetGoAtTheEndOfItsLife() {
        val r = rig(connectDelayMs = 100)
        val (warm, opened) = open(r, life = 300)
        opened.await()
        Thread.sleep(800)
        assertTrue(warm!!.ended)
        assertEquals(0, r.receiver.requests.size)
        assertEquals(90_000L, OnionPost.WARM_LIFE_MS)
    }

    /** Only an onion, only through Tor, and not while Route's door is shut, as a payment's own post. */
    @Test
    fun onlyAnOnionIsOpenedAndOnlyThroughTor() {
        val said = AtomicReference<OnionPost.Failure?>()
        val up = object : TorRoute {
            override val isRunning = true
            override val socksPort = 9
        }
        assertNull(OnionPost.open("http://example.com/x", "feedfacefeedface", tor = up, doorShut = { false }) { said.set(it) })
        assertEquals(OnionPost.Failure.NotOnion, said.get())
        // a user, a query, a fragment, https: none is an onion's address as a payment's is
        for (bad in listOf("http://u@" + "a".repeat(55) + "d.onion/x", "$url?q", "$url#f", url.replace("http://", "https://"))) {
            said.set(null)
            assertNull(OnionPost.open(bad, "feedfacefeedface", tor = up, doorShut = { false }) { said.set(it) })
            assertEquals(bad, OnionPost.Failure.NotOnion, said.get())
        }
        val down = object : TorRoute {
            override val isRunning = false
            override val socksPort = 0
        }
        assertNull(OnionPost.open(url, "feedfacefeedface", tor = down, doorShut = { false }) { said.set(it) })
        assertEquals(OnionPost.Failure.NoTor, said.get())
        said.set(null)
        assertNull(OnionPost.open(url, "feedfacefeedface", tor = up, doorShut = { true }) { said.set(it) })
        assertEquals("not while Foxy is being put away", OnionPost.Failure.NoTor, said.get())
    }
}
