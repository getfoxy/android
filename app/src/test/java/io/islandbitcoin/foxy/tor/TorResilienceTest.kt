package io.islandbitcoin.foxy.tor

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.network.NetworkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Build 4's Tor resilience items on Android: a relaunch that is not killed by the old service's STOPPING and OFF
 * (REL-CONN-06), a move between networks and a captive portal (REL-CONN-08), no pluggable transport left running
 * (REL-CONN-19), a set-up's first command on its own deadline and Tor's circuit events (REL-CONN-21), new circuits from
 * launch and idle pools let go with them (REL-CONN-23), directory info only on a "1" (REL-CONN-53), and the quicker
 * polling and `alreadyOff` (PERF-APP-07). Each against the fakes of TorFakes.kt and a clock the test moves.
 */
class TorResilienceTest {
    private val sched = FakeScheduler()
    private val dir = TestSupport.tempDir("tor-b4")
    private val daemon = FakeDaemon(dir)
    private val log = mutableListOf<String>()
    private val transports = object : PluggableTransports {
        override fun start(transport: TorTransport): Int {
            log.add("start ${transport.wire}")
            return 41001
        }
        override fun stopAll() {
            log.add("stop")
        }
    }
    private val memory = TransportMemory(File(dir, "foxy-tor-transport")) { 1_790_000_000_000L }
    private var network = true
    private var newCircuits = 0
    private var newnyms = 0
    private val control = FakeControl(sched)

    private fun machine() = TorMachine(
        sched, daemon, transports, memory, false, { network },
        onNewCircuits = { newCircuits++ },
        onNewnym = { newnyms++ },
    )

    private fun up(m: TorMachine = machine()): TorMachine {
        m.start()
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        assertTrue(m.isRunning)
        return m
    }

    private fun networkValues() = control.setConfs.mapNotNull { s -> s.firstOrNull { it.first == "DisableNetwork" }?.second }

    // MARK: REL-CONN-06

    @Test
    fun aRelaunchWaitsForTheOldServicesOffAndIsNotKilledByIt() {
        val gate = DaemonGate(sched)
        val bound = mutableListOf<Int>()
        gate.bind = { bound.add(it) }
        // the first launch: nothing bound before, bound as soon as its torrc is written
        val g1 = gate.launch(hadBound = false)
        gate.torrcWritten(g1)
        assertEquals(listOf(g1), bound)
        assertFalse("the new Tor has said nothing yet: a STOPPING is not its own", gate.status(DaemonGate.STOPPING))
        assertFalse(gate.status(DaemonGate.STARTING))
        assertFalse("STARTING names no instance: an OFF after it is not yet taken as its own (review L4)", gate.status(DaemonGate.OFF))
        gate.ownLink(g1)
        assertTrue("its own OFF, once it handed over its link, ends it", gate.status(DaemonGate.OFF))
        // a relaunch with the old service still bound: not bound again until the old one has said OFF
        val g2 = gate.launch(hadBound = true)
        gate.torrcWritten(g2)
        assertEquals("waits for the old service", listOf(g1), bound)
        assertTrue(gate.waitingForOld)
        assertFalse("the old one stopping is not this launch's end", gate.status(DaemonGate.STOPPING))
        assertFalse(gate.status(DaemonGate.OFF))
        assertEquals("the old one's OFF lets the new one bind", listOf(g1, g2), bound)
        // and the old one's late OFF after that, before the new Tor said STARTING: not the new one's
        assertFalse(gate.status(DaemonGate.OFF))
        assertFalse(gate.status(DaemonGate.STOPPING))
        gate.ownLink(g2)
        assertTrue("once the new Tor handed over its link, an OFF is its own", gate.status(DaemonGate.OFF))
    }

    @Test
    fun aRelaunchBindsAfterTwoAndAHalfSecondsWhenNoOffComes() {
        val gate = DaemonGate(sched)
        val bound = mutableListOf<Int>()
        gate.bind = { bound.add(it) }
        val g = gate.launch(hadBound = true)
        gate.torrcWritten(g)
        sched.advance(DaemonGate.STOP_WAIT_MS - 1)
        assertTrue(bound.isEmpty())
        sched.advance(1)
        assertEquals(listOf(g), bound)
        // review L4: the old service's OFF later than the fallback, after the new one said STARTING, does not end it
        assertFalse(gate.status(DaemonGate.STARTING))
        assertFalse("a late OFF after STARTING", gate.status(DaemonGate.OFF))
        assertFalse(gate.status(DaemonGate.STOPPING))
        gate.ownLink(g)
        assertTrue(gate.status(DaemonGate.OFF))
        // a launch superseded before its fallback: the old fallback binds nothing
        val g3 = gate.launch(hadBound = true)
        val g4 = gate.launch(hadBound = true)
        gate.torrcWritten(g3)
        sched.advance(DaemonGate.STOP_WAIT_MS)
        assertEquals("only the newest launch binds", listOf(g), bound)
        gate.torrcWritten(g4)
        assertEquals(listOf(g, g4), bound)
    }

    // MARK: REL-CONN-21

    /** A control link whose SETCONF answers after `delayMs`, or with no answer at its own deadline. */
    private class SlowControl(private val sched: FakeScheduler, var delayMs: Long) : TorControl {
        val setConfs = mutableListOf<List<Pair<String, String>>>()
        val info = mutableMapOf("net/listeners/socks" to "\"127.0.0.1:9150\"", "status/enough-dir-info" to "1", "traffic/read" to "0")
        var events = 0
        override fun setConf(settings: List<Pair<String, String>>, timeoutMs: Long, done: (Boolean, String) -> Unit) {
            setConfs.add(settings)
            val d = delayMs
            if (d < timeoutMs) sched.after(d) { done(true, "OK") } else sched.after(timeoutMs) { done(false, TorMachine.NO_ANSWER) }
        }
        override fun getInfo(key: String, timeoutMs: Long, done: (String?) -> Unit) {
            val v = info[key]
            sched.post { done(v) }
        }
        override fun extendCircuit(timeoutMs: Long, done: (Boolean) -> Unit) = sched.post { done(true) }
        override fun watchCircuits(timeoutMs: Long, done: (Boolean) -> Unit) {
            events++
            sched.post { done(true) }
        }
    }

    @Test
    fun aSetUpWhoseFirstAnswerTakesThreePointTwoSecondsGoesOn() {
        val link = SlowControl(sched, delayMs = 0)
        // Snowflake's patience: no deadline of the ladder's comes into these seconds
        val m = machine().also { it.forced = TorTransport.SNOWFLAKE }
        m.start()
        m.controlReady(link)
        sched.drain()
        link.delayMs = 3_200                      // a cold start's load
        m.restart("the person asked")
        sched.advance(3_000)
        assertEquals("not failed at three seconds", "connecting", m.state)
        sched.advance(1_000)
        assertTrue("the settings followed its answer", link.setConfs.any { s -> s.any { it.first == "UseBridges" } })
        sched.advance(5_000)
        assertFalse(m.state == "failed")
    }

    @Test
    fun aFirstCommandUnansweredIsAskedOnceMoreThenTheLinkIsGivenUp() {
        val link = SlowControl(sched, delayMs = 0)
        val m = machine().also { it.forced = TorTransport.SNOWFLAKE }
        m.start()
        m.controlReady(link)
        sched.drain()
        link.delayMs = Long.MAX_VALUE
        val before = link.setConfs.size
        m.restart("the person asked")
        sched.advance(TorMachine.CONTROL_ANSWER_MS + TorMachine.CONTROL_RETRY_MS / 2)
        assertEquals("asked once, no answer yet", before + 1, link.setConfs.size)
        assertEquals("not failed at the first silence", "connecting", m.state)
        // the second asking is answered: the set-up goes on to its settings
        link.delayMs = 0
        sched.advance(TorMachine.CONTROL_RETRY_MS)
        assertEquals("DisableNetwork", link.setConfs[before + 1].first().first)
        assertTrue("its settings followed", link.setConfs.drop(before + 2).any { s -> s.any { it.first == "UseBridges" } })
        assertEquals("connecting", m.state)
        // and with no answer either time: failed, and RETRY launches Tor again
        sched.advance(TorMachine.SET_UP_JOIN_MS)
        link.delayMs = Long.MAX_VALUE
        m.restart("again")
        sched.advance(TorMachine.CONTROL_WAIT_MS)
        assertEquals("failed", m.state)
        val launches = daemon.torrcs.size
        m.start()
        assertEquals(launches + 1, daemon.torrcs.size)
    }

    @Test
    fun circuitEventsKeepTheOpenRelayConnectionsAndDirectsPatienceAsksForAnotherCircuit() {
        val e = TorReturn.parse("ORCONN \$AAAA~guard CONNECTED ID=7")
        assertEquals(TorReturn.Event(TorReturn.Event.Kind.RELAY_LINK, "7", "CONNECTED", 0, ""), e)
        assertEquals(2, TorReturn.parse("CIRC 12 EXTENDED \$A~a,\$B~b BUILD_FLAGS=NEED_CAPACITY PURPOSE=GENERAL")?.hops)
        assertNull(TorReturn.parse("STATUS_CLIENT NOTICE CIRCUIT_ESTABLISHED"))
        assertEquals(TorReturn.OnDeadline.ANOTHER_CIRCUIT, TorReturn.onDirectDeadline(1, 0))
        assertEquals(TorReturn.OnDeadline.RESTART, TorReturn.onDirectDeadline(1, 2))
        assertEquals(TorReturn.OnDeadline.RESTART, TorReturn.onDirectDeadline(0, 0))
        // the machine: a set-up's network on, then a relay connection opens and no circuit comes in direct's patience
        val m = machine()
        m.start()
        m.controlReady(control)
        sched.drain()
        sched.advance(1_000)                      // its events asked for, a moment after the link came
        m.restart("the person asked")
        sched.drain()
        m.circuitEvent("ORCONN \$AAAA~guard CONNECTED ID=7")
        assertEquals(1, m.relayLinksOpen)
        val offs = networkValues().count { it == "1" }
        // the launch's deadline (the progress moved: longer), then the next (a relay connection open: another circuit)
        sched.advance(9_500)
        assertEquals("no restart while a relay connection is open", offs, networkValues().count { it == "1" })
        // the connection closes: the next deadline restarts direct, as before
        m.circuitEvent("ORCONN \$AAAA~guard CLOSED ID=7 REASON=DONE")
        assertEquals(0, m.relayLinksOpen)
        sched.advance(TorTransport.DIRECT.patienceMs)
        assertEquals("with none open, the restart", offs + 1, networkValues().count { it == "1" })
    }

    // MARK: REL-CONN-53

    @Test
    fun aTimeoutIsNotEnoughDirectoryInfo() {
        assertEquals(true, TorReturn.dirInfoAnswer("1"))
        assertEquals(false, TorReturn.dirInfoAnswer("0"))
        assertNull(TorReturn.dirInfoAnswer(null))
        assertNull(TorReturn.dirInfoAnswer(""))
        control.info.remove("status/enough-dir-info")
        val m = machine()
        m.start()
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        assertFalse("no answer is not enough: not ready", m.isRunning)
        control.info["status/enough-dir-info"] = "1"
        sched.advance(1_000)
        assertTrue("asked again a second later, and a 1 is", m.isRunning)
        assertTrue(control.asked.count { it == "status/enough-dir-info" } >= 2)
    }

    // MARK: REL-CONN-19

    @Test
    fun aSwitchStopsTheTransportBeforeStartingTheNextAndABlackoutStopsIt() {
        val m = machine()
        m.start()
        m.controlReady(control)
        sched.drain()
        // direct three times out of patience, then obfs4
        repeat(3) { sched.advance(TorTransport.DIRECT.patienceMs) }
        assertEquals(TorTransport.OBFS4, m.transport)
        val i = log.indexOf("start obfs4")
        assertTrue("stopped before obfs4 started: $log", i > 0 && log[i - 1] == "stop")
        // the phone loses its network: the transport stops with it
        log.clear()
        network = false
        m.networkWent(false)
        sched.advance(1_500)
        assertTrue("stopped for the blackout: $log", log.contains("stop"))
    }

    @Test
    fun aLaunchWhileParkedStartsNoTransport() {
        memory.remembered = TorTransport.SNOWFLAKE
        val m = machine()
        m.backgrounded { }                        // nothing launched yet: nothing parked
        m.start()
        m.controlReady(control)
        sched.drain()
        m.backgrounded { }
        sched.drain()
        assertTrue(m.parked)
        // the daemon ends while away, and RETRY in the background launches it again off the network
        log.clear()
        daemon.ended = true
        m.daemonFinished("test")
        m.start()
        assertFalse("no transport started while parked: $log", log.any { it.startsWith("start") })
        assertTrue(daemon.torrcs.last().contains("DisableNetwork 1"))
    }

    // MARK: REL-CONN-23

    @Test
    fun newCircuitsFromLaunchLetIdlePoolsGo() {
        val m = up()
        assertEquals("counted", m.silentAskings(2, moneyOut = false))
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        sched.drain()
        assertEquals(listOf("NEWNYM"), control.signals)
        assertEquals("idle pooled connections go with the old circuits", 1, newCircuits)
        assertEquals("the page lets its spare go (_newCircuits, iOS Build 34)", 1, newnyms)
    }

    @Test
    fun aMoveBetweenNetworksIsNoNewnymForThePage() {
        val m = up()
        m.networkWent(true, handoff = true)
        sched.advance(TorReturn.HANDOFF_SETTLE_MS)
        sched.drain()
        assertTrue("idle pools go on a move", newCircuits >= 1)
        assertEquals("but the page hears _newCircuits only after NEWNYM, as iOS (TorService `rebuild`)", 0, newnyms)
        assertTrue(control.signals.none { it == "NEWNYM" })
    }

    // MARK: REL-CONN-08

    @Test
    fun aMoveBetweenNetworksStartsTorsConnectionsAgainButNotWithMoneyOut() {
        val m = up()
        val offs = networkValues().count { it == "1" }
        m.networkWent(true, handoff = true)
        sched.advance(TorReturn.HANDOFF_SETTLE_MS - 1)
        assertEquals("not before the move settles", offs, networkValues().count { it == "1" })
        sched.advance(1)
        assertEquals("the network off and on", offs + 1, networkValues().count { it == "1" })
        assertEquals("0", control.last("DisableNetwork"))
        assertTrue(newCircuits >= 1)
        // with money out: waited for, never cut
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        var money = true
        m.moneyOut = { money }
        val offs2 = networkValues().count { it == "1" }
        m.networkWent(true, handoff = true)
        sched.advance(5_000)
        assertEquals("money out: nothing switched", offs2, networkValues().count { it == "1" })
        money = false
        sched.advance(1_000)
        assertEquals("the money back: now", offs2 + 1, networkValues().count { it == "1" })
        // two moves in a row are one
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        val offs3 = networkValues().count { it == "1" }
        m.networkWent(true, handoff = true)
        sched.advance(200)
        m.networkWent(true, handoff = true)
        sched.advance(2_000)
        assertEquals(offs3 + 1, networkValues().count { it == "1" })
        assertEquals(TorReturn.OnHandoff.NOTHING, TorReturn.onHandoff(true, false, true, true, TorReturn.HANDOFF_MONEY_WAIT_MS))
        // review L1: past 20 s with money still out it keeps waiting, as long as the money request itself may take
        assertEquals(TorReturn.OnHandoff.WAIT, TorReturn.onHandoff(true, false, true, true, 60_000))
        assertTrue(TorReturn.HANDOFF_MONEY_WAIT_MS >= 100_000)
        assertEquals(TorReturn.OnHandoff.NOTHING, TorReturn.onHandoff(true, true, true, false, 0))
    }

    @Test
    fun aCaptivePortalIsNoNetworkAndAMoveOrAVpnIsTold() {
        assertEquals("none", NetworkKind.of(true, true, wifi = true, cellular = false, wired = false, vpn = false, other = false, captive = true))
        assertEquals("wifi", NetworkKind.of(true, true, wifi = true, cellular = false, wired = false, vpn = false, other = false, captive = false))
        assertTrue(TorReturn.isHandoff("wifi", "cellular", "a", "b"))
        assertTrue(TorReturn.isHandoff("wifi", "wifi", "wifi|100|false", "wifi|101|false"))
        assertFalse(TorReturn.isHandoff("none", "wifi", "", "wifi|100|false"))
        assertFalse(TorReturn.isHandoff("unknown", "wifi", "", "wifi|100|false"))
        val told = mutableListOf<String>()
        var moves = 0
        NetworkKind.onChange = { told.add(it) }
        NetworkKind.onHandoff = { moves++ }
        try {
            NetworkKind.became("wifi", NetworkKind.fingerprint("wifi", "100", false))
            NetworkKind.became("wifi", NetworkKind.fingerprint("wifi", "100", false))
            assertEquals(0, moves)
            NetworkKind.became("wifi", NetworkKind.fingerprint("wifi", "101", false))
            assertEquals("another Wi-Fi", 1, moves)
            NetworkKind.became("cellular", NetworkKind.fingerprint("cellular", "102", false))
            assertEquals("Wi-Fi to cellular", 2, moves)
            NetworkKind.became("none", atMs = 1_000_000)
            NetworkKind.became("wifi", NetworkKind.fingerprint("wifi", "103", false), atMs = 1_000_000 + TorReturn.HANDOFF_GAP_MS)
            assertEquals("through none for 1.5 s: the network back, not a move", 2, moves)
            // review L5: Wi-Fi to none to cellular inside 1.5 s is a move
            NetworkKind.became("none", atMs = 2_000_000)
            NetworkKind.became("cellular", NetworkKind.fingerprint("cellular", "104", false), atMs = 2_000_000 + 800)
            assertEquals("a short gap between two networks", 3, moves)
            // and the same network back after a short gap is not
            NetworkKind.became("none", atMs = 3_000_000)
            NetworkKind.became("cellular", NetworkKind.fingerprint("cellular", "104", false), atMs = 3_000_000 + 300)
            assertEquals(3, moves)
            assertEquals(listOf("wifi", "cellular", "none", "wifi", "none", "cellular", "none", "cellular"), told)
        } finally {
            NetworkKind.onChange = null
            NetworkKind.onHandoff = null
            NetworkKind.became("unknown")
        }
    }

    // MARK: PERF-APP-07

    @Test
    fun thePollRampsAndTheListenerIsStillAskedForAboutTwentySeconds() {
        assertEquals(0, TorReturn.pollDelayMs(0, 250))
        assertEquals(25, TorReturn.pollDelayMs(1, 250))
        assertEquals(50, TorReturn.pollDelayMs(2, 250))
        assertEquals(100, TorReturn.pollDelayMs(3, 250))
        assertEquals(250, TorReturn.pollDelayMs(5, 250))
        assertEquals(1_000, TorReturn.pollDelayMs(400, 1_000))
        val total = (1..TorMachine.SOCKS_READS).sumOf { TorReturn.pollDelayMs(it, 1_000) }
        assertTrue("$total ms", total in 19_000..25_000)
    }

    @Test
    fun aReturnOnTheLinkThatWentOffGoesStraightToTheSettings() {
        val m = up()
        m.backgrounded { }
        sched.drain()
        val before = control.setConfs.size
        m.resumed(60)
        sched.drain()
        val after = control.setConfs.drop(before).map { s -> s.first().first }
        assertEquals("the settings, then the network on: no DisableNetwork 1 first", listOf("UseBridges", "DisableNetwork"), after)
        assertEquals("0", control.last("DisableNetwork"))
        // a link given up while away: the return launches Tor again
        m.backgrounded { }
        sched.drain()
        m.controlWedged(control)
        val launches = daemon.torrcs.size
        m.resumed(60)
        assertEquals(launches + 1, daemon.torrcs.size)
    }

    // MARK: review M3

    @Test
    fun theDeadlineAsksForDirectoryInfoAgainSoItCannotStayFalse() {
        control.info.remove("status/enough-dir-info")
        val m = machine()
        m.start()
        m.controlReady(control)
        sched.drain()
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        // the asks of askDirInfo all go unanswered
        sched.advance(TorReturn.DIR_INFO_ASKS * 1_000L + 1_000)
        val asked = control.asked.count { it == "status/enough-dir-info" }
        assertFalse(m.isRunning)
        // Tor now has it, and says nothing (no ENOUGH_DIR_INFO on no change): the deadline asks again
        control.info["status/enough-dir-info"] = "1"
        sched.advance(TorTransport.DIRECT.patienceMs * 2)
        assertTrue("asked again from the deadline", control.asked.count { it == "status/enough-dir-info" } > asked)
        assertTrue(m.isRunning)
    }
}
