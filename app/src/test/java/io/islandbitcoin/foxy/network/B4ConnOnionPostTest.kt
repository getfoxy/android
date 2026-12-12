package io.islandbitcoin.foxy.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Build 4, connections that drop: the onion post (REL-CONN-55, REL-CONN-29), through a SOCKS server of the test's own
 * (FakeSocks) to a server on loopback. Nothing leaves the machine. iOS: B4ConnOnionTests.swift.
 */
class B4ConnOnionPostTest {
    private val host = "a".repeat(55) + "d.onion"
    private val closers = CopyOnWriteArrayList<AutoCloseable>()

    @After
    fun tearDown() {
        closers.forEach { runCatching { it.close() } }
    }

    /** A server on loopback that answers each connection with `answer` once it has read the request, and then holds the connection open, unclosed, for `holdMs`. */
    private fun holdingServer(answer: String, holdMs: Long): Int {
        val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        closers.add(server)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s: Socket = try { server.accept() } catch (e: Exception) { break }
                closers.add(s)
                thread(isDaemon = true) {
                    runCatching {
                        s.getInputStream().read(ByteArray(8192))
                        s.getOutputStream().write(answer.toByteArray())
                        s.getOutputStream().flush()
                        Thread.sleep(holdMs)
                        s.close()
                    }
                }
            }
        }
        return server.localPort
    }

    private fun tor(socks: FakeSocks) = object : TorRoute {
        override val isRunning = true
        override val socksPort get() = socks.port
    }

    private fun post(socks: FakeSocks, timeoutMs: Long, answerMs: Long? = null): Pair<OnionPost.Result?, Long> {
        val got = AtomicReference<OnionPost.Result?>()
        val latch = CountDownLatch(1)
        val started = System.nanoTime()
        OnionPost.send("http://$host/pay", "{}".toByteArray(), "c".repeat(32), timeoutMs = timeoutMs, answerMs = answerMs,
            tor = tor(socks), doorShut = { false }) {
            got.set(it)
            latch.countDown()
        }
        latch.await(timeoutMs + (answerMs ?: 0) + 5_000, TimeUnit.MILLISECONDS)
        return got.get() to (System.nanoTime() - started) / 1_000_000
    }

    /** REL-CONN-55: an answer whole by its Content-Length is the answer at once, though the other side has not closed. */
    @Test
    fun anAnswerWholeByItsLengthEndsBeforeTheClose() {
        val port = holdingServer("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\n{\"ok\":true}", holdMs = 10_000)
        val socks = FakeSocks(port).also { closers.add(it) }
        val (result, ms) = post(socks, timeoutMs = 6_000)
        assertEquals(OnionPost.Result.Done(200, "{\"ok\":true}"), result)
        assertTrue("the post waited ${ms} ms for a close that was not coming", ms < 2_000)
    }

    /** And one short of its length is read on, and at the clock it is no answer. */
    @Test
    fun anAnswerShortOfItsLengthIsNotTakenEarly() {
        val port = holdingServer("HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\n{\"ok\":true}", holdMs = 10_000)
        val socks = FakeSocks(port).also { closers.add(it) }
        val (result, _) = post(socks, timeoutMs = 1_500)
        assertEquals(OnionPost.Result.Failed(OnionPost.Failure.TimedOut), result)
    }

    /** REL-CONN-29: once the payment went, the answer has its own clock, and running out of it is an answer lost, never a
     *  road to try another way. */
    @Test
    fun aPaymentThatWentHasItsOwnClockAndIsAnAnswerLost() {
        val port = holdingServer("", holdMs = 10_000)
        val socks = FakeSocks(port).also { closers.add(it) }
        val (result, ms) = post(socks, timeoutMs = 1_000, answerMs = 2_000)
        assertEquals(OnionPost.Result.Failed(OnionPost.Failure.AnswerLost), result)
        assertTrue("the answer was cut at the clock for reaching their phone ($ms ms)", ms >= 1_900)
        assertEquals(OnionPost.ANSWER_LOST_TEXT, OnionPost.Failure.AnswerLost.text)
    }

    /**
     * (iOS Build 34, OnionPost.Handle.stop) A post stopped by its caller (a reply's lookup whose screen went): its `done` is
     * never told, not even by its clock, and nothing more is read. Fails at 31e766e (send returned nothing to stop).
     */
    @Test
    fun aStoppedPostIsNeverAnswered() {
        val port = holdingServer("", holdMs = 10_000)
        val socks = FakeSocks(port).also { closers.add(it) }
        val got = AtomicReference<OnionPost.Result?>()
        val handle = OnionPost.send("http://$host/q", "{}".toByteArray(), "reply-w-0123456789abcdef", timeoutMs = 1_000, answerMs = 1_000,
            tor = tor(socks), doorShut = { false }) { got.set(it) }
        assertTrue("a post that went to Tor can be stopped", handle != null)
        Thread.sleep(300)
        handle!!.stop()
        handle.stop()
        Thread.sleep(2_500)
        assertEquals("stopped: told nothing, its clock silenced", null, got.get())
        // and one answered at once (no Tor) has nothing to stop
        assertEquals(null, OnionPost.send("http://$host/q", "{}".toByteArray(), "c", tor = object : TorRoute {
            override val isRunning = false
            override val socksPort = 0
        }, doorShut = { false }) {})
    }

    /** Before the payment went, the clock is the one for reaching their phone, and running out of it is a timeout. */
    @Test
    fun beforeThePaymentWentItIsATimeout() {
        val socks = FakeSocks(0).also { closers.add(it) }
        socks.holdConnects = true
        val (result, _) = post(socks, timeoutMs = 1_000, answerMs = 60_000)
        assertEquals(OnionPost.Result.Failed(OnionPost.Failure.TimedOut), result)
    }

    /** An address Tor says will never be reached is told from one not found yet, by its words. */
    @Test
    fun anAddressThatWillNeverBeReachedIsToldApart() {
        val socks = FakeSocks(0).also { closers.add(it) }
        socks.refuseNext = 1
        socks.refuseWith = 0xF6
        val (result, _) = post(socks, timeoutMs = 3_000, answerMs = 60_000)
        assertEquals(OnionPost.Result.Failed(OnionPost.Failure.Unreachable(0xF6)), result)
        val f = (result as OnionPost.Result.Failed).failure
        assertTrue(f.text, f.text.contains("cannot be reached") && !f.text.contains("could not be reached"))
        for (code in listOf(0xF0, 0xF2, 0xF3, 0xF7, 0x01, 0x04)) {
            assertTrue(OnionPost.Failure.Unreachable(code).text.contains("could not be reached"))
        }
        assertTrue(OnionPost.Failure.LostBeforeSending.text.contains("could not be reached"))
    }

    @Test
    fun aFailureIsToldByWhetherThePaymentWent() {
        assertEquals(OnionPost.Failure.LostBeforeSending, OnionPost.failure(OnionPost.Failure.Broken, sent = false, paying = true))
        assertEquals(OnionPost.Failure.TimedOut, OnionPost.failure(OnionPost.Failure.TimedOut, sent = false, paying = true))
        assertEquals(OnionPost.Failure.AnswerLost, OnionPost.failure(OnionPost.Failure.Broken, sent = true, paying = true))
        assertEquals(OnionPost.Failure.AnswerLost, OnionPost.failure(OnionPost.Failure.TimedOut, sent = true, paying = true))
        assertEquals(OnionPost.Failure.Broken, OnionPost.failure(OnionPost.Failure.Broken, sent = true, paying = false))
        // L1: Tor's side failing after the payment went may have reached them
        assertEquals(OnionPost.Failure.AnswerLost, OnionPost.failure(OnionPost.Failure.NoTor, sent = true, paying = true))
        assertEquals(OnionPost.Failure.NoTor, OnionPost.failure(OnionPost.Failure.NoTor, sent = false, paying = true))
        assertTrue(OnionPost.ANSWER_MS > OnionInbox.ANSWER_PATIENCE_MS)
    }
}
