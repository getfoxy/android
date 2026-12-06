package io.islandbitcoin.foxy.tor

import io.islandbitcoin.foxy.TestSupport
import net.freehaven.tor.control.TorControlConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Audit 2026-11-23 (NET validation, TorValTest made real): tor-android's control link that never
 * came (30 s, `noControl`) left the service bound and the machine waiting for a link nobody would
 * hand it again; RETRY and RESTART only re-armed the deadline, so Tor stayed down until Foxy was
 * force-quit. Now the link is given up, and the next RETRY or RESTART launches Tor again. The same
 * for a link whose one worker is stuck in a call that never returns (jtorctl's reads have no
 * timeout); the old worker is shut down at the relaunch.
 */
class TorControlGaveUpTest {
    @get:org.junit.Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(20)

    private val sched = FakeScheduler()
    private val dir = TestSupport.tempDir("torgaveup")
    private val daemon = FakeDaemon(dir)
    private val transports = FakeTransports()
    private val memory = TransportMemory(File(dir, "foxy-tor-transport")) { 1_790_000_000_000L }
    private fun machine() = TorMachine(sched, daemon, transports, memory, false, { true })

    @Test
    fun noControlThenRetryLaunchesTorAgain() {
        val m = machine()
        m.start()
        sched.advance(30_000)
        m.noControl("no control link 30s after Tor started")
        assertEquals("failed", m.state)
        m.start() // RETRY
        assertEquals("a second daemon", 2, daemon.torrcs.size)
        assertEquals("connecting", m.state)
        // its link comes up this time
        val control = FakeControl(sched)
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        assertEquals("up", m.state)
    }

    @Test
    fun noControlThenRestartLaunchesTorAgainOnce() {
        val m = machine()
        m.start()
        sched.advance(30_000)
        m.noControl("no control link 30s after Tor started")
        repeat(3) { m.restart("RESTART TOR"); sched.advance(1_000) }
        assertEquals("one relaunch; the new daemon's own wait follows", 2, daemon.torrcs.size)
    }

    @Test
    fun aWedgedLinkIsGivenUpAndClosedAtTheRelaunch() {
        val m = machine()
        m.start()
        var closed = 0
        val wedged = object : TorControl by FakeControl(sched) {
            override fun close() {
                closed++
            }
        }
        m.controlReady(wedged)
        sched.drain()
        m.controlWedged(FakeControl(sched)) // another link's: not this one's
        assertEquals("connecting", m.state)
        m.controlWedged(wedged)
        assertEquals("failed", m.state)
        m.start()
        assertEquals(2, daemon.torrcs.size)
        assertEquals("the old link let go", 1, closed)
    }

    /** Review of 2026-11-23: a link that hangs while Tor is up is given up too, and Tor launched again once no money is out. */
    @Test
    fun aLinkWedgedWhileUpIsRelaunchedOnceNoMoneyIsOut() {
        val m = machine()
        val control = FakeControl(sched)
        m.start()
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        assertEquals("up", m.state)
        var money = true
        m.moneyOut = { money }
        m.controlWedged(control)
        assertTrue("not up any more", m.state != "up")
        sched.advance(3_000)
        assertEquals("waits while money is out", 1, daemon.torrcs.size)
        money = false
        sched.advance(1_000)
        assertEquals("then launched again", 2, daemon.torrcs.size)
        // and never waits past the ceiling
        val m2 = TorMachine(sched, daemon, transports, memory, false, { true })
        val c2 = FakeControl(sched)
        m2.start(); m2.controlReady(c2); sched.drain(); m2.statusEvent("NOTICE CIRCUIT_ESTABLISHED"); sched.drain()
        m2.moneyOut = { true }
        val before = daemon.torrcs.size
        m2.controlWedged(c2)
        sched.advance(TorMachine.WEDGED_MONEY_WAIT_MS + 1_000)
        assertEquals(before + 1, daemon.torrcs.size)
    }

    /**
     * RT-AND4: a relaunch for a wedged link (the old daemon still alive) forgets the old SOCKS port, so nothing is marked
     * up on it before the new daemon names its own, and pooled connections to it go; the old pluggable transports stop.
     */
    @Test
    fun aRelaunchForgetsTheOldPortAndStopsTheOldTransports() {
        var forgotten = 0
        val m = TorMachine(sched, daemon, transports, memory, false, { true }, onPortForgotten = { forgotten++ })
        m.forced = TorTransport.OBFS4
        val control = FakeControl(sched)
        m.start()
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        assertEquals("up", m.state)
        assertEquals(9150, m.socksPort)
        val stopsBefore = transports.stops
        val forgottenBefore = forgotten
        m.controlWedged(control)
        sched.advance(1_000)
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertEquals("the old daemon's port is not the new one's", 0, m.socksPort)
        assertTrue("pooled connections to the old port go", forgotten > forgottenBefore)
        assertTrue("the old transports stopped", transports.stops > stopsBefore)
    }

    /** A control link that takes the command and never answers it (Tor hung, or the socket half-dead). */
    private fun silentLink(written: CountDownLatch = CountDownLatch(1)): TorControlConnection {
        val answers = PipedOutputStream()
        val input = PipedInputStream(answers, 4096)
        val out = object : OutputStream() {
            // the worker is inside the call (past "started", about to block on the read) once its command is written
            override fun write(b: Int) {
                written.countDown()
            }
        }
        return TorControlConnection(input, out)
    }

    @Test
    fun aCallStuckPastItsDeadlineSaysTheLinkIsWedgedAndCloseLetsItGo() {
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
        var said = 0
        val written = CountDownLatch(1)
        val control = JtorctlControl(silentLink(written), sched, worker, wedged = { said++ })
        val got = mutableListOf<String?>()
        control.getInfo("status/bootstrap-phase", 5_000) { got.add(it) }
        // a second call waits behind the stuck one: it is not the stuck one
        control.getInfo("traffic/read", 5_000) { got.add(it) }
        // no sleep: wait until the worker is truly inside the stuck call, however slow the machine is
        assertTrue("the worker took the first call", written.await(20, TimeUnit.SECONDS))
        sched.advance(5_000)
        assertEquals("both answered empty at their deadline", listOf<String?>(null, null), got)
        assertEquals(0, said)
        sched.advance(JtorctlControl.WEDGED_AFTER_MS)
        assertEquals("said once, for the call that is running", 1, said)
        control.close()
        assertTrue(worker.isShutdown)
        // the interrupted worker posts its late answer to the scheduler (FakeScheduler is not thread-safe): let it finish first
        assertTrue("the stuck worker let go", worker.awaitTermination(20, TimeUnit.SECONDS))
        control.getInfo("x", 5_000) { got.add(it) }
        sched.drain()
        assertEquals("a call after close answers empty at once", 3, got.size)
    }
}
