package io.islandbitcoin.foxy.tor

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tor's state machine (a port of TorService.swift) against a fake control link,
 * a fake daemon and a clock the test moves: ready only on a circuit with
 * directory info and a port read from Tor; the port forgotten before anything
 * that can move the listener; the ladder direct (three goes) → obfs4 →
 * Snowflake with each one's patience, then the failure; the bridge remembered;
 * off the network when put away and when the phone has none; a fresh set-up on
 * every return; RETRY bringing a stopped Tor back; stuck; the seed's marker.
 */
class TorMachineTest {
    private val sched = FakeScheduler()
    private val dir = TestSupport.tempDir("tor")
    private val daemon = FakeDaemon(dir)
    private val transports = FakeTransports()
    private var wall = 1_790_000_000_000L
    private val memory = TransportMemory(File(dir, "foxy-tor-transport")) { wall }
    private var network = true
    private var established = 0
    private var forgotten = 0
    private var changes = 0
    private val control = FakeControl(sched)

    private fun machine(release: Boolean = false) = TorMachine(
        sched, daemon, transports, memory, release, { network },
        onEstablished = { established++ }, onPortForgotten = { forgotten++ },
    ).also { it.onChange = { changes++ } }

    /** Launched, its control link up, its port read. */
    private fun connected(m: TorMachine = machine()): TorMachine {
        m.start()
        m.controlReady(control)
        sched.drain()
        return m
    }

    private fun circuit(m: TorMachine) {
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
    }

    @Test
    fun launchWritesTheTorrcAndReadyNeedsACircuitDirectoryInfoAndAPort() {
        val m = machine()
        m.start()
        val torrc = daemon.torrcs.single()
        assertTrue(torrc.contains("SocksPort auto IsolateDestAddr ExtendedErrors\n"))
        assertTrue(torrc.contains("SafeSocks 1\n"))
        assertEquals("connecting", m.state)
        assertFalse(m.isRunning)
        // the circuit before the control link answered the port: not ready
        control.info.remove("net/listeners/socks")
        m.controlReady(control)
        sched.drain()
        assertEquals(0, m.socksPort)
        circuit(m)
        assertFalse("a circuit without a port is not ready", m.isRunning)
        // the port arrives on the next read, a second later
        control.info["net/listeners/socks"] = "\"127.0.0.1:9150\""
        sched.advance(1_000)
        assertEquals(9150, m.socksPort)
        assertTrue(m.isRunning)
        assertEquals("up", m.state)
        assertEquals(100, m.progress)
        assertTrue(m.everUp)
        assertEquals("Tor up clears the open connection", 1, established)
        assertEquals(TorTransport.DIRECT, memory.remembered)
    }

    /**
     * (iOS Build 34, TorService.swift `closeCircuits`) A case screen's watch that went: Tor's circuit list is read and every
     * circuit made for its login, and only those, is closed; with no control link, nothing is asked. Fails at 31e766e
     * (no closeCircuits on Android).
     */
    @Test
    fun aWatchsCircuitsAndOnlyThoseAreClosed() {
        val m = machine()
        m.closeCircuits("reply-w-0123456789abcdef")
        assertTrue("no control link: nothing asked", control.asked.none { it == "circuit-status" })
        connected(m)
        control.info["circuit-status"] = "7 BUILT \$A~a,\$B~b,\$C~c BUILD_FLAGS=IS_INTERNAL,NEED_CAPACITY PURPOSE=HS_CLIENT_REND " +
            "SOCKS_USERNAME=\"reply-w-0123456789abcdef\" TIME_CREATED=2026-12-11T10:00:00\n" +
            "8 BUILT \$D~d PURPOSE=GENERAL SOCKS_USERNAME=\"0123456789abcdef0123456789abcdef\"\n" +
            "9 EXTENDED \$E~e PURPOSE=HS_CLIENT_INTRO SOCKS_USERNAME=\"reply-w-0123456789abcdef\" SOCKS_PASSWORD=\"x\""
        m.closeCircuits("reply-w-0123456789abcdef")
        sched.drain()
        assertEquals(listOf("7", "9"), control.circuitsClosed)
        // a Tor that does not answer: nothing closed, nothing broken
        control.info.remove("circuit-status")
        m.closeCircuits("reply-w-0123456789abcdef")
        sched.drain()
        assertEquals(2, control.circuitsClosed.size)
    }

    /**
     * (Outside audit #3, LOW) Only a watch's login of its one shape is looked for, and only circuit ids of digits are closed.
     * Fails at 4fd3538 (any login was looked for).
     */
    @Test
    fun onlyAWatchsLoginIsClosed() {
        val m = machine()
        connected(m)
        control.info["circuit-status"] = "7 BUILT \$A~a PURPOSE=GENERAL SOCKS_USERNAME=\"problem-0123456789abcdef\""
        for (login in listOf("problem-0123456789abcdef", "reply-w-0123456789ABCDEF", "reply-w-0123", "")) m.closeCircuits(login)
        sched.drain()
        assertTrue("no other login's circuits looked for", control.asked.none { it == "circuit-status" })
        assertTrue(control.circuitsClosed.isEmpty())
    }

    @Test
    fun withoutDirectoryInfoACircuitIsNotReady() {
        control.info["status/enough-dir-info"] = "0"
        val m = connected()
        circuit(m)
        assertFalse(m.isRunning)
        m.statusEvent("NOTICE ENOUGH_DIR_INFO")
        assertTrue(m.isRunning)
        m.statusEvent("NOTICE NOT_ENOUGH_DIR_INFO")
        assertFalse("lost directory info: new circuits wait", m.isRunning)
    }

    @Test
    fun onlyALoopbackPortIsTaken() {
        val m = machine()
        assertEquals(53211, m.loopbackPort("\"127.0.0.1:53211\""))
        assertEquals(53211, m.loopbackPort("\"127.0.0.1:53211\" \"127.0.0.1:9050\""))
        for (no in listOf("\"0.0.0.0:9050\"", "\"[::1]:9050\"", "\"192.168.1.5:9050\"", "\"127.0.0.1:0\"", "\"127.0.0.1:70000\"", "", "\"unix:/x\"")) {
            assertEquals(no, null, m.loopbackPort(no))
        }
    }

    @Test
    fun aListenerThatNeverAnswersIsAskedTwentyTimesThenLeft() {
        control.info["net/listeners/socks"] = ""
        // Snowflake's patience, so no set-up starts a read of its own inside the half minute
        connected(machine().also { it.forced = TorTransport.SNOWFLAKE })
        sched.advance(30_000)
        assertEquals(1 + TorMachine.SOCKS_READS, control.asked.count { it == "net/listeners/socks" })
    }

    @Test
    fun thePortIsForgottenBeforeASetUpAndAnAnswerAboutTheOldListenerIsNotUsed() {
        val m = connected()
        circuit(m)
        assertTrue(m.isRunning)
        val before = forgotten
        m.restart("the person asked") // ready: nothing to do
        assertTrue(m.isRunning)
        m.statusEvent("NOTICE CIRCUIT_NOT_ESTABLISHED REASON=CLOCK_JUMPED")
        assertFalse("a lost circuit closes the route at once", m.isRunning)
        m.restart("the person asked")
        assertEquals("forgotten before the set-up touched the listener", 0, m.socksPort)
        assertTrue(forgotten > before)
        sched.drain()
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs[control.setConfs.size - 3])
        assertEquals(listOf("UseBridges" to "0"), control.setConfs[control.setConfs.size - 2])
        assertEquals(listOf("DisableNetwork" to "0"), control.setConfs.last())
        assertEquals(9150, m.socksPort)
    }

    @Test
    fun theLadderIsDirectThreeTimesThenObfs4ThenSnowflakeThenTheFailure() {
        val m = connected()
        assertEquals(TorTransport.DIRECT, m.transport)
        // three goes of five seconds on direct: launch, then two set-ups
        sched.advance(5_000)
        sched.advance(5_000)
        assertEquals(TorTransport.DIRECT, m.transport)
        assertEquals(2, control.setConfs.count { it == listOf("UseBridges" to "0") })
        sched.advance(5_000)
        assertEquals(TorTransport.OBFS4, m.transport)
        val obfs4 = control.setConfs.last()
        assertEquals("UseBridges" to "1", obfs4[0])
        assertEquals("ClientTransportPlugin" to "obfs4 socks5 127.0.0.1:41001", obfs4[1])
        assertEquals(Bridges.OBFS4_LINES, obfs4.drop(2).map { it.second })
        assertTrue(obfs4.drop(2).all { it.first == "Bridge" })
        // obfs4's patience is a minute
        sched.advance(59_000)
        assertEquals(TorTransport.OBFS4, m.transport)
        sched.advance(1_000)
        assertEquals(TorTransport.SNOWFLAKE, m.transport)
        assertEquals("ClientTransportPlugin" to "snowflake socks5 127.0.0.1:41002", control.setConfs.last()[1])
        assertEquals(Bridges.SNOWFLAKE_LINES, control.setConfs.last().drop(2).map { it.second })
        // Snowflake's, ninety seconds; then nothing is left to try
        sched.advance(89_000)
        assertEquals("connecting or stuck, not failed", false, m.state == "failed")
        sched.advance(1_000)
        assertEquals("failed", m.state)
        assertEquals(listOf(TorTransport.OBFS4, TorTransport.SNOWFLAKE), transports.started)
    }

    @Test
    fun aFirstSetupGivesDirectTwentySeconds() {
        daemon.relayList = false
        val m = connected()
        assertTrue(m.firstSetup)
        sched.advance(19_000)
        assertEquals("no restart yet", 0, control.setConfs.size)
        sched.advance(1_000)
        assertTrue(control.setConfs.isNotEmpty())
    }

    @Test
    fun aBootstrapStillMovingIsGivenLonger() {
        val m = connected()
        sched.advance(4_000)
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=15 TAG=handshake_dir SUMMARY=\"Finishing handshake with directory server\"")
        assertEquals(15, m.progress)
        sched.advance(1_000)
        assertEquals("a step a moment ago: not restarted", 0, control.setConfs.size)
        // and a direct download past 15% is not restarted inside a minute of its last step
        sched.advance(20_000)
        assertTrue(control.setConfs.none { it == listOf("UseBridges" to "0") })
        assertEquals(TorTransport.DIRECT, m.transport)
    }

    @Test
    fun aBridgeThatGotThroughIsUsedFirstNextLaunchForADay() {
        val m = connected()
        sched.advance(15_000)
        assertEquals(TorTransport.OBFS4, m.transport)
        circuit(m)
        assertTrue(m.isRunning)
        assertEquals(TorTransport.OBFS4, memory.remembered)
        // the next launch starts on obfs4, its settings in the torrc
        val next = machine()
        next.start()
        assertEquals(TorTransport.OBFS4, next.transport)
        assertTrue(daemon.torrcs.last().contains("ClientTransportPlugin obfs4 socks5 127.0.0.1:41001\n"))
        assertTrue(daemon.torrcs.last().contains("Bridge " + Bridges.OBFS4_LINES[0] + "\n"))
        wall += TransportMemory.BRIDGE_MEMORY_MS
        assertEquals("a day on, direct again", TorTransport.DIRECT, memory.remembered)
    }

    @Test
    fun aBridgeReachedAfterABlackoutIsNotRemembered() {
        network = false
        val m = connected()
        network = true
        sched.advance(15_000)
        assertEquals(TorTransport.OBFS4, m.transport)
        circuit(m)
        assertEquals(TorTransport.DIRECT, memory.remembered)
    }

    @Test
    fun aForcedTransportIsUsedAndNotRemembered() {
        val m = machine()
        m.forced = TorTransport.SNOWFLAKE
        m.start()
        assertTrue(daemon.torrcs.single().contains("ClientTransportPlugin snowflake socks5"))
        m.controlReady(control)
        sched.drain()
        circuit(m)
        assertTrue(m.isRunning)
        assertEquals(TorTransport.DIRECT, memory.remembered)
    }

    @Test
    fun aTransportThatWillNotStartFallsBackToDirect() {
        memory.remembered = TorTransport.OBFS4
        transports.refuse = TorTransport.OBFS4
        val m = machine()
        m.start()
        assertEquals(TorTransport.DIRECT, m.transport)
        assertFalse(daemon.torrcs.single().contains("UseBridges"))
    }

    /** REL-CONN-18: a nudge takes the circuit down with the network and arms the deadline, so the ladder goes on. */
    @Test
    fun aNudgeForgetsTheCircuitAndArmsTheDeadline() {
        val m = connected()
        circuit(m)
        assertTrue(m.isRunning)
        assertTrue(m.circuitSaidUp)
        assertFalse("none armed once up", m.deadlineArmed)
        m.nudge()
        assertFalse("the circuit went with the network", m.circuitSaidUp)
        assertTrue("armed for the circuit to come back", m.deadlineArmed)
        sched.drain()
        assertEquals(listOf("DisableNetwork" to "0"), control.setConfs.last())
        circuit(m)
        assertTrue(m.circuitSaidUp)
        assertTrue(m.isRunning)
    }

    @Test
    fun putAwayTorLeavesTheNetworkAndComesBackWithAFreshSetUp() {
        val m = connected()
        circuit(m)
        var done = false
        m.backgrounded { done = true }
        assertFalse(m.isRunning)
        assertTrue(m.parked)
        assertEquals(0, m.socksPort)
        sched.drain()
        assertTrue(done)
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs.last())
        // a circuit event while away does not make it ready
        circuit(m)
        assertFalse(m.isRunning)
        val n = control.setConfs.size
        m.resumed(12)
        sched.drain()
        assertFalse(m.parked)
        // off on this very link since it was put away: straight to the settings (PERF-APP-07, alreadyOff)
        assertEquals(listOf("UseBridges" to "0"), control.setConfs[n])
        assertEquals(listOf("DisableNetwork" to "0"), control.setConfs.last())
        circuit(m)
        assertTrue(m.isRunning)
    }

    /**
     * Put away while Tor is still starting, before its control link is up
     * (Back within the first second on API 28-30). iOS suspends the process so a
     * late bootstrap never runs; Android keeps it, so the park must hold until
     * the link arrives and take Tor off the network then.
     */
    @Test
    fun putAwayBeforeTheControlLinkTakesTorOffTheNetworkWhenTheLinkArrives() {
        val m = machine()
        m.start()
        var done = false
        m.backgrounded { done = true }
        assertTrue("done at once: there is no link to ask", done)
        assertTrue(m.parked)
        assertTrue("nothing sent yet: no link", control.setConfs.isEmpty())
        m.controlReady(control)
        sched.drain()
        assertEquals("off the network the moment the link came up", listOf(listOf("DisableNetwork" to "1")), control.setConfs)
        assertFalse("no set-up turned the network back on", control.setConfs.any { s -> s.contains("DisableNetwork" to "0") })
        circuit(m)
        assertFalse("a late circuit while parked is not ready", m.isRunning)
        sched.advance(120_000)
        assertFalse(m.isRunning)
        assertEquals("still only the park: no ladder step ran while away", 1, control.setConfs.size)
        // back: a fresh set-up, network on, ready on the next circuit
        m.resumed(30)
        sched.drain()
        assertFalse(m.parked)
        assertEquals(listOf("DisableNetwork" to "0"), control.setConfs.last())
        circuit(m)
        assertTrue(m.isRunning)
    }

    @Test
    fun aQuickReturnToACircuitThatNeverWentDownChangesNothing() {
        val m = connected()
        circuit(m)
        val n = control.setConfs.size
        m.resumed(3)
        sched.drain()
        assertEquals(n, control.setConfs.size)
        assertTrue(m.isRunning)
    }

    @Test
    fun withNoNetworkTorIsTakenOffItAndComesBackWhenThereIsOne() {
        val m = connected()
        circuit(m)
        network = false
        m.networkWent(false)
        sched.advance(1_000)
        assertTrue("a brief gap is not acted on", m.isRunning)
        sched.advance(500)
        assertFalse(m.isRunning)
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs.last())
        assertFalse("not stuck: off the network on purpose", m.stuck)
        sched.advance(120_000)
        assertFalse(m.stuck)
        network = true
        m.networkWent(true)
        sched.drain()
        assertEquals(listOf("DisableNetwork" to "0"), control.setConfs.last())
        circuit(m)
        assertTrue(m.isRunning)
    }

    /** iOS 4b94612b: a set-up with the network there is no longer off for a blackout, so the next loss is acted on. */
    @Test
    fun aSetUpWithTheNetworkThereLeavesTheBlackoutSoTheNextLossIsActedOn() {
        val m = connected()
        // a RETRY with no network: Tor goes off it, for a blackout
        network = false
        m.restart("retry")
        sched.drain()
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs.last())
        // the network comes back but the monitor has not said so yet; RETRY sets up on it
        network = true
        m.restart("retry")
        sched.drain()
        circuit(m)
        assertTrue(m.isRunning)
        // the next loss takes Tor off the network
        network = false
        m.networkWent(false)
        sched.advance(1_500)
        assertFalse("the second blackout is acted on", m.isRunning)
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs.last())
    }

    @Test
    fun theLadderLearnsNothingWithoutANetwork() {
        network = false
        val m = connected()
        sched.advance(5_000)
        assertEquals(listOf("DisableNetwork" to "1"), control.setConfs.last())
        sched.advance(300_000)
        assertEquals("no bridge was tried in the dark", TorTransport.DIRECT, m.transport)
        assertTrue(transports.started.isEmpty())
    }

    @Test
    fun aStoppedTorIsStartedAgainByRetry() {
        val m = connected()
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        assertEquals("stopped", m.state)
        m.restart("the person asked")
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertEquals("connecting", m.state)
    }

    /**
     * A Tor whose thread ended is marked away when Foxy goes to the background,
     * with no DisableNetwork (there is no daemon to send it to); coming back
     * launches it again.
     */
    private fun stoppedThenPutAway(): TorMachine {
        val m = connected()
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        assertEquals("stopped", m.state)
        val sent = control.setConfs.size
        var done = 0
        m.backgrounded { done++ }
        assertEquals("backgrounded answers at once", 1, done)
        assertTrue("a stopped Tor is marked away", m.parked)
        assertEquals("nothing sent to a daemon that is gone", sent, control.setConfs.size)
        return m
    }

    /** The new Tor's control link comes up while Foxy is away: off the network, nothing set up, not ready. */
    private fun assertHeldOffTheNetwork(m: TorMachine, link: FakeControl) {
        m.controlReady(link)
        sched.drain()
        assertEquals("off the network the moment the link came up", listOf(listOf("DisableNetwork" to "1")), link.setConfs)
        circuit(m)
        assertFalse("a circuit while away is not ready", m.isRunning)
        sched.advance(120_000)
        assertFalse(m.isRunning)
        assertTrue("still away", m.parked)
        assertEquals("no set-up ran while away", 1, link.setConfs.size)
        assertFalse("nothing turned the network back on", link.setConfs.any { it.contains("DisableNetwork" to "0") })
    }

    @Test
    fun aStoppedTorPutAwayIsLaunchedAgainWhenFoxyComesBack() {
        val m = stoppedThenPutAway()
        m.resumed(0)
        assertEquals("launched again on resume", 2, daemon.torrcs.size)
        assertFalse("launched on the network", daemon.torrcs.last().contains("DisableNetwork 1"))
        assertFalse("the new Tor is not parked", m.parked)
        assertEquals("connecting", m.state)
        val link = FakeControl(sched)
        m.controlReady(link)
        sched.drain()
        assertFalse("the new Tor is not taken off the network", link.setConfs.any { it.contains("DisableNetwork" to "1") })
        circuit(m)
        assertTrue(m.isRunning)
    }

    /** The next activity (MainActivity: `if (Tor.parked) Tor.resumed(0) else Tor.start()`). */
    @Test
    fun aStoppedTorPutAwayIsLaunchedAgainByTheNextActivity() {
        val m = stoppedThenPutAway()
        if (m.parked) m.resumed(0) else m.start()
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertFalse("launched on the network", daemon.torrcs.last().contains("DisableNetwork 1"))
        assertFalse("the new Tor is not parked", m.parked)
        assertEquals("connecting", m.state)
    }

    /** The page's automatic torRetry while away (a network change pushes `_privacy`): launched off the network. */
    @Test
    fun aRetryWhileAwayLaunchesAStoppedTorOffTheNetwork() {
        val m = stoppedThenPutAway()
        m.restart("network")
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertTrue("launched off the network", daemon.torrcs.last().contains("\nDisableNetwork 1\n"))
        assertTrue("the new Tor is still away", m.parked)
        assertHeldOffTheNetwork(m, FakeControl(sched))
        // back: a fresh set-up turns the network on
        m.resumed(40)
        sched.drain()
        assertFalse(m.parked)
        circuit(m)
        assertTrue(m.isRunning)
    }

    @Test
    fun aStartWhileAwayLaunchesAStoppedTorOffTheNetwork() {
        val m = stoppedThenPutAway()
        m.start()
        assertEquals("launched again on start", 2, daemon.torrcs.size)
        assertTrue("launched off the network", daemon.torrcs.last().contains("\nDisableNetwork 1\n"))
        assertTrue("the new Tor is still away", m.parked)
        assertHeldOffTheNetwork(m, FakeControl(sched))
    }

    /** A Tor that stops after the park, then a RETRY while still away: the new Tor stays off the network. */
    @Test
    fun aRetryWhileAwayLaunchesATorThatStoppedWhileParkedOffTheNetwork() {
        val m = connected()
        circuit(m)
        m.backgrounded { }
        sched.drain()
        assertTrue(m.parked)
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        m.restart("network")
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertTrue("launched off the network", daemon.torrcs.last().contains("\nDisableNetwork 1\n"))
        assertTrue("the new Tor is still away", m.parked)
        assertHeldOffTheNetwork(m, FakeControl(sched))
    }

    @Test
    fun aTorThatStopsWhileParkedIsLaunchedAgainWhenFoxyComesBack() {
        val m = connected()
        circuit(m)
        m.backgrounded { }
        sched.drain()
        assertTrue(m.parked)
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        m.resumed(0)
        assertEquals("launched again on resume", 2, daemon.torrcs.size)
        assertFalse("launched on the network", daemon.torrcs.last().contains("DisableNetwork 1"))
        assertFalse("the new Tor is not parked", m.parked)
        assertEquals("connecting", m.state)
    }

    @Test
    fun noControlLinkIsStuckAfterTenSecondsAndAFailureAfterThat() {
        val m = machine()
        m.start()
        sched.advance(9_000)
        assertEquals("connecting", m.state)
        sched.advance(1_000)
        assertEquals("stuck", m.state)
        m.noControl("no control link 30s after Tor started")
        assertEquals("failed", m.state)
    }

    @Test
    fun aControlLinkThatDoesNotAnswerASetUpIsAFailure() {
        val m = connected()
        control.answerSetConf = false
        m.restart("the person asked")
        // asked twice on its own deadline (REL-CONN-21); direct's patience running out meanwhile starts one more set-up
        sched.advance(TorMachine.CONTROL_WAIT_MS + TorTransport.DIRECT.patienceMs)
        assertEquals("failed", m.state)
    }

    @Test
    fun bootstrapEventsMoveTheProgressOnlyUpAndAWarningIsNotAStep() {
        val m = connected()
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=50 TAG=loading_descriptors SUMMARY=\"Loading relay descriptors\"")
        assertEquals(50, m.progress)
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=45 TAG=x SUMMARY=\"x\"")
        assertEquals(50, m.progress)
        m.statusEvent("WARN BOOTSTRAP PROGRESS=75 TAG=x SUMMARY=\"Problem\" WARNING=\"Connection refused\" REASON=CONNECTREFUSED COUNT=3 RECOMMENDATION=ignore")
        assertEquals(50, m.progress)
        assertEquals(listOf("NOTICE", "BOOTSTRAP", "SUMMARY=\"Loading relay descriptors\""), m.splitEvent("NOTICE BOOTSTRAP SUMMARY=\"Loading relay descriptors\""))
    }

    @Test
    fun theSeedsMarkerTurnsUsedAt40AndGoesWithTheFirstCircuit() {
        val marker = File(dir, TorSeed.MARKER_NAME)
        marker.writeBytes(ByteArray(0))
        val m = connected()
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=39 TAG=x SUMMARY=\"x\"")
        assertEquals(0L, marker.length())
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=40 TAG=x SUMMARY=\"x\"")
        assertEquals("used", marker.readText())
        circuit(m)
        assertFalse(marker.exists())
    }

    @Test
    fun releaseBuildsLogErrorsOnly() {
        machine(release = true).start()
        assertTrue(daemon.torrcs.single().contains("Log err stderr\n"))
    }

    // MARK: Set-ups that overlap (ENG-652)

    private fun networkOffs() = control.setConfs.count { s -> s.any { it == ("DisableNetwork" to "1") } }

    /**
     * The instrumented suite's stack: a return, the next activity's start
     * ("retrying") and a restart inside about a second. Each set-up switches the
     * network off under the circuits the one before was building, and Tor
     * blamed their guards for it; a retry or a restart this soon joins the
     * set-up that is running instead.
     */
    @Test
    fun aRetryAndARestartJoinASetUpThatJustBegan() {
        val m = connected()
        circuit(m)
        m.backgrounded { }
        sched.drain()
        m.resumed(0)
        sched.drain()
        val offs = networkOffs()
        val forgottenBefore = forgotten
        val port = m.socksPort
        sched.advance(90)
        m.start()
        sched.drain()
        sched.advance(1_060)
        m.restart("the test asked")
        sched.drain()
        assertEquals("neither switched the network off again", offs, networkOffs())
        assertEquals("nor forgot the port the return's set-up read", forgottenBefore, forgotten)
        assertEquals(port, m.socksPort)
        circuit(m)
        assertTrue("the set-up they joined comes up", m.isRunning)
    }

    @Test
    fun aRetryOrRestartAfterTheJoinWindowIsANewSetUp() {
        val m = connected()
        m.start() // a set-up, not ready
        sched.drain()
        val offs = networkOffs()
        sched.advance(TorMachine.SET_UP_JOIN_MS)
        m.start()
        sched.drain()
        assertEquals("a set-up 4 s old that has not come up: RETRY sets up again", offs + 1, networkOffs())
        sched.advance(TorMachine.SET_UP_JOIN_MS)
        m.restart("the person asked")
        sched.drain()
        assertEquals(offs + 2, networkOffs())
    }

    @Test
    fun aRestartAfterAFailedSetUpIsANewSetUpHoweverSoon() {
        val m = connected()
        control.answerSetConf = false
        m.start()
        sched.advance(TorMachine.CONTROL_WAIT_MS)
        assertEquals("failed", m.state)
        control.answerSetConf = true
        // a link that said nothing twice is given up: RESTART launches Tor again rather than join or reuse it (REL-CONN-21)
        val launches = daemon.torrcs.size
        m.restart("the person asked")
        sched.drain()
        assertEquals(launches + 1, daemon.torrcs.size)
    }

    @Test
    fun aRetryAfterAFailedSetUpIsANewSetUpHoweverSoon() {
        val m = connected()
        control.answerSetConf = false
        m.start()
        sched.advance(TorMachine.CONTROL_WAIT_MS)
        assertEquals("failed", m.state)
        control.answerSetConf = true
        val launches = daemon.torrcs.size
        m.start()
        sched.drain()
        assertEquals("RETRY within 4 s of a failed set-up does not join it: Tor is launched again (REL-CONN-21)", launches + 1, daemon.torrcs.size)
    }

    @Test
    fun aReturnFromBeingPutAwayIsAlwaysASetUp() {
        val m = connected()
        m.start()
        sched.drain()
        m.backgrounded { }
        sched.drain()
        val offs = networkOffs()
        val confs = control.setConfs.size
        m.resumed(0)
        sched.drain()
        assertEquals("parked Tor is off the network: the return turns it on, however soon", "0", control.last("DisableNetwork"))
        // off on this very link since it was put away: nothing to switch off first (PERF-APP-07, alreadyOff)
        assertEquals(offs, networkOffs())
        assertTrue("a set-up all the same: its settings, then the network on", control.setConfs.size >= confs + 2)
    }

    /**
     * Nothing a superseded set-up does reaches Tor: its settings answered after
     * Foxy was put away must not switch the network back on (S21).
     */
    @Test
    fun aSupersededSetUpNeverSwitchesTheNetworkBackOn() {
        val link = HeldControl(sched)
        val m = machine()
        m.start()
        m.controlReady(link)
        sched.drain()
        m.resumed(60) // a set-up: DisableNetwork 1 waits for Tor's reply
        link.release() // its network is off: the settings go out
        assertEquals(listOf("1"), link.network())
        m.backgrounded { } // put away while the settings are unanswered
        link.releaseAll()
        assertEquals("the network went off and stayed off", listOf("1", "1"), link.network())
        assertTrue(m.parked)
        assertFalse(m.isRunning)
    }

    @Test
    fun aSupersededTransportSwitchReadsNoPortAndAsksForNoCircuit() {
        val link = HeldControl(sched)
        val m = machine()
        m.start()
        m.controlReady(link)
        link.releaseAll()
        sched.drain()
        // direct out of time three times, then obfs4: its settings wait for Tor
        sched.advance(TorTransport.DIRECT.patienceMs)
        link.releaseAll()
        sched.advance(TorTransport.DIRECT.patienceMs)
        link.releaseAll()
        sched.advance(TorTransport.DIRECT.patienceMs)
        assertEquals(TorTransport.OBFS4, m.transport)
        assertTrue("obfs4's settings are out, unanswered", link.waiting > 0)
        m.backgrounded { }
        val asked = link.circuitsAsked
        link.releaseAll()
        sched.advance(10_000)
        assertEquals("no circuit asked for while away", asked, link.circuitsAsked)
        assertEquals(0, m.socksPort)
        assertEquals("1", link.network().last())
    }

    /**
     * Tor writes an event before its reply to a later command: a
     * CIRCUIT_ESTABLISHED heard after a set-up began, before its
     * `DisableNetwork 1` was answered, is about a circuit that switch closed.
     */
    @Test
    fun aCircuitFromBeforeASetUpSwitchedTheNetworkOffIsNotReady() {
        val m = connected()
        sched.advance(TorMachine.SET_UP_JOIN_MS)
        m.start() // RETRY: DisableNetwork 1 is out
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED") // the old network's circuit, heard before the reply
        sched.drain() // the reply, the settings, the network on, the port
        assertTrue(m.socksPort != 0)
        assertFalse("a circuit the set-up closed is not ready", m.isRunning)
        assertTrue("a circuit is asked for", control.circuitsAsked > 0)
        circuit(m)
        assertTrue("the set-up's own circuit is", m.isRunning)
    }

    @Test
    fun aCircuitHeardWhileParkedDoesNotMakeTheReturnReady() {
        val m = connected()
        circuit(m)
        m.backgrounded { }
        m.statusEvent("NOTICE CIRCUIT_ESTABLISHED")
        sched.drain()
        m.resumed(60)
        sched.drain()
        assertFalse("the return waits for a circuit of its own", m.isRunning)
        circuit(m)
        assertTrue(m.isRunning)
    }

    // MARK: Onion services (ENG-672)

    private fun added(m: TorMachine, port: Int): List<String?> = added(m, TorOnion.target(port))

    private fun added(m: TorMachine, target: String): List<String?> {
        val got = mutableListOf<String?>()
        m.addOnion(target) { got.add(it) }
        sched.drain()
        return got
    }

    @Test
    fun anOnionAddressIsMadeOnlyWhileTorIsUpAndOnlyAV3IdIsTaken() {
        val m = connected()
        // connecting: no address, and Tor is not asked
        assertEquals(listOf<String?>(null), added(m, 40001))
        assertTrue(control.onionsAdded.isEmpty())
        circuit(m)
        assertTrue(m.isRunning)
        assertEquals(listOf<String?>("abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"), added(m, 40001))
        assertEquals(listOf(40001), control.onionsAdded)
        // a port that is no port is never asked for
        assertEquals(listOf<String?>(null), added(m, 0))
        assertEquals(listOf<String?>(null), added(m, 70000))
        // Tor's error, or an answer that is not a v3 service id, is no address
        control.onionAnswer = null
        assertEquals(listOf<String?>(null), added(m, 40002))
        control.onionAnswer = "not-an-onion"
        assertEquals(listOf<String?>(null), added(m, 40003))
        control.onionAnswer = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567ABCDEFGHIJKLMNOPQRSTUVWD"
        assertEquals(listOf<String?>(null), added(m, 40004))
        assertEquals(listOf(40001, 40002, 40003, 40004), control.onionsAdded)
    }

    /** Red team A5: the inbox's own unix socket is a target Tor is asked for; anything Tor would read as more is not. */
    @Test
    fun aUnixSocketIsATargetAndNothingElseIs() {
        val m = connected()
        circuit(m)
        val path = "/data/user/0/io.islandbitcoin.foxy/no_backup/inbox/0123456789abcdef.s"
        assertEquals(listOf<String?>("abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"), added(m, "unix:$path"))
        assertEquals(listOf("unix:$path"), control.onionTargets)
        for (bad in listOf("unix:relative/x.s", "unix:/a b.s", "unix:/a,b.s", "unix:/a\"b.s", "unix:/" + "x".repeat(120),
            "10.0.0.1:80", "127.0.0.1:080", "127.0.0.1:80 Flags=x", "127.0.0.1:", "localhost:80", "")) {
            assertEquals(bad, listOf<String?>(null), added(m, bad))
        }
        assertEquals("only the good one was asked for", 1, control.onionTargets.size)
        assertEquals("ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,unix:$path", TorOnion.command("unix:$path"))
    }

    @Test
    fun putAwayNoAddressIsMadeAndRemovingOneIsOnlyEverAV3Id() {
        val m = connected()
        circuit(m)
        m.backgrounded {}
        sched.drain()
        assertFalse(m.isRunning)
        assertEquals(listOf<String?>(null), added(m, 40001))
        assertTrue("Tor is not asked while Foxy is put away", control.onionsAdded.isEmpty())
        m.removeOnion("abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd")
        m.removeOnion("abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd 0\r\nSETCONF DisableNetwork=0")
        m.removeOnion("")
        assertEquals(listOf("abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"), control.onionsDeleted)
    }

    /** REL-CONN-31: an end Tor did not answer is sent again before the next address is made, and an address Tor still
     *  lists that nobody here holds is ended too. */
    @Test
    fun anOnionEndNotAnsweredIsSentAgainAndOnesNobodyHoldsAreEnded() {
        val m = connected()
        circuit(m)
        val id = "abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"
        val stray = "zyxwvutsrqponmlkjihgfedcba765432zyxwvutsrqponmlkjihgfedd"
        assertEquals(listOf<String?>(id), added(m, 40001))
        control.delOnionAnswers = false
        m.removeOnion(id)
        sched.drain()
        assertEquals(setOf(id), m.onions.pending)
        control.delOnionAnswers = true
        control.info["onions/detached"] = "$id\n$stray"
        control.onionAnswer = "bbcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"
        added(m, 40002)
        assertEquals(listOf(id, id, stray), control.onionsDeleted)
        assertTrue(m.onions.pending.isEmpty())
        assertEquals(setOf("bbcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd"), m.onions.held)
    }

    @Test
    fun theOnionLedgerReadsTorsListAndNeverEndsAHeldAddressOrOneBeingMade() {
        val a = "a".repeat(55) + "d"
        val b = "b".repeat(55) + "d"
        assertEquals(listOf(a, b), OnionLedger.detachedIds("onions/detached=\n$a\n$b"))
        assertEquals(emptyList<String>(), OnionLedger.detachedIds("onions/detached="))
        val l = OnionLedger()
        l.addAsked()
        assertEquals(1, l.adding)
        l.addAnswered(a)
        assertEquals(0, l.adding)
        assertEquals(listOf(b), l.toEnd(listOf(a, b)))
        l.endNotTaken(a)
        assertEquals("an address still held is never ended", emptyList<String>(), l.toEnd(null))
    }

    /** Every relaunch, and every end of Tor's thread, is a new daemon generation: the old one's addresses are gone. */
    @Test
    fun aDaemonThatEndedOrWasLaunchedAgainIsANewGeneration() {
        val m = connected()
        val first = m.daemonGeneration
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        val stopped = m.daemonGeneration
        assertTrue("its thread ended", stopped > first)
        m.restart("the person asked")
        assertEquals("launched again", 2, daemon.torrcs.size)
        assertTrue("relaunched", m.daemonGeneration > stopped)
    }

    /** An address Tor answers after its daemon ended is no address: it went with that daemon. */
    @Test
    fun anOnionAnsweredAfterTheDaemonEndedIsNone() {
        val m = connected()
        circuit(m)
        val got = mutableListOf<String?>()
        m.addOnion(TorOnion.target(40001)) { got.add(it) }
        // the answer is posted; the daemon ends before it is run
        daemon.ended = true
        m.daemonFinished("tor-android said STOPPING")
        sched.drain()
        assertEquals(listOf<String?>(null), got)
    }

    @Test
    fun theAddOnionLineIsIos() {
        // TorService.swift `addOnion`: ["NEW:ED25519-V3", "Flags=DiscardPK,Detach", "Port=80,127.0.0.1:<port>"]
        assertEquals("ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,Detach Port=80,127.0.0.1:40123", TorOnion.command(40123))
        assertEquals("NEW:ED25519-V3", TorOnion.KEY)
        assertEquals(listOf("DiscardPK", "Detach"), TorOnion.FLAGS)
        assertEquals("127.0.0.1:40123", TorOnion.target(40123))
    }

    // MARK: Build 26's return: torRebuild, the young set-up, the onion that waits

    /** Up, put away, back: the return that arms the page's count (TorService.swift:531). */
    private fun upAgainAfterAReturn(m: TorMachine = connected()): TorMachine {
        circuit(m)
        m.backgrounded { }
        sched.drain()
        m.resumed(40)
        sched.drain()
        circuit(m)
        assertTrue(m.isRunning)
        return m
    }

    @Test
    fun threeUnansweredAfterAReturnAskTorForNewCircuitsOnceAndTouchNothingElse() {
        val m = connected()
        circuit(m)
        // counted from launch, not only after a return (REL-CONN-23): two in a row are counted, nothing sent
        assertEquals("counted", m.silentAskings(2, moneyOut = false))
        assertTrue(control.signals.isEmpty())
        upAgainAfterAReturn(m)
        val confs = control.setConfs.size
        val port = m.socksPort
        assertEquals("counted", m.silentAskings(2, moneyOut = false))
        assertTrue(control.signals.isEmpty())
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        sched.drain()
        assertEquals("SIGNAL NEWNYM, once", listOf("NEWNYM"), control.signals)
        assertEquals("no restart: the network was not switched, no setting changed", confs, control.setConfs.size)
        assertTrue("still up, on the same listener", m.isRunning)
        assertEquals(port, m.socksPort)
        // once asked on this return, the second stage answers: one more counted, not yet three
        assertEquals("counted after new circuits", m.silentAskings(1, moneyOut = false))
        assertEquals("NEWNYM once per return", 1, control.signals.size)
    }

    @Test
    fun aSecondReturnWithinAMinuteIsNotAskedAgainAndAfterAMinuteIs() {
        val m = upAgainAfterAReturn()
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        sched.advance(10_000)
        upAgainAfterAReturn(m)
        // inside the minute the askings go to the second stage, which this return has no new circuits for
        assertEquals("no new circuits asked for on this return", m.silentAskings(3, moneyOut = false))
        sched.advance(TorReturn.REBUILD_COOL_DOWN_MS)
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        sched.drain()
        assertEquals(listOf("NEWNYM", "NEWNYM"), control.signals)
    }

    @Test
    fun notUpOrParkedThereIsNoLinkToAskOnAndNothingIsUsedUp() {
        val m = upAgainAfterAReturn()
        m.statusEvent("NOTICE CIRCUIT_NOT_ESTABLISHED REASON=CLOCK_JUMPED")
        assertFalse(m.isRunning)
        assertEquals("no control link", m.silentAskings(3, moneyOut = false))
        assertTrue(control.signals.isEmpty())
        circuit(m)
        assertEquals("the asking was not used up", "rebuilding", m.silentAskings(3, moneyOut = false))
    }

    @Test
    fun afterNewCircuitsThreeMoreWithinTwentySecondsSwitchTheNetworkOffAndOnOnce() {
        val m = upAgainAfterAReturn()
        sched.advance(TorReturn.RESTART_COOL_DOWN_MS)
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        sched.drain()
        val offs = networkOffs()
        assertEquals("counted after new circuits", m.silentAskings(4, moneyOut = false))
        assertEquals("counted after new circuits", m.silentAskings(5, moneyOut = false))
        assertEquals("a swap is out: not cut", "money in flight", m.silentAskings(6, moneyOut = true))
        assertEquals(offs, networkOffs())
        assertEquals("restarting", m.silentAskings(7, moneyOut = false))
        sched.drain()
        assertEquals("the network off and on, once", offs + 1, networkOffs())
        assertEquals("0", control.last("DisableNetwork"))
        assertEquals("already restarted on this return", m.silentAskings(8, moneyOut = false))
        sched.drain()
        assertEquals(offs + 1, networkOffs())
    }

    @Test
    fun aHostAnsweringSinceTheReturnKeepsTheNetworkOn() {
        val m = upAgainAfterAReturn()
        sched.advance(TorReturn.RESTART_COOL_DOWN_MS)
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        m.hostAnswered()
        val offs = networkOffs()
        repeat(4) { assertEquals("a host answered since the return", m.silentAskings(4 + it, moneyOut = false)) }
        sched.drain()
        assertEquals(offs, networkOffs())
    }

    @Test
    fun aRecentNetworkOffAndOnOfAnyCauseHoldsTheSecondStageBack() {
        val m = upAgainAfterAReturn()
        sched.advance(TorReturn.RESTART_COOL_DOWN_MS)
        assertEquals("rebuilding", m.silentAskings(3, moneyOut = false))
        m.silentAskings(4, false)
        m.silentAskings(5, false)
        assertEquals("restarting", m.silentAskings(6, false))
        sched.drain()
        // the next return, a minute on: new circuits again, but the network was switched a moment ago
        sched.advance(TorReturn.REBUILD_COOL_DOWN_MS)
        upAgainAfterAReturn(m)
        assertEquals("rebuilding", m.silentAskings(3, false))
        m.silentAskings(4, false)
        m.silentAskings(5, false)
        assertEquals("Tor's connections started again a moment ago", m.silentAskings(6, false))
    }

    @Test
    fun aReturnLeavesASetUpBegunMomentsAgoThatIsStillMovingAlone() {
        val m = connected()
        m.start() // a set-up, not ready, not parked
        sched.drain()
        val offs = networkOffs()
        // away five seconds, Tor reporting steps all the while: left to finish
        sched.advance(2_000)
        m.statusEvent("NOTICE BOOTSTRAP PROGRESS=40 TAG=loading_descriptors SUMMARY=\"Loading\"")
        m.resumed(5)
        sched.drain()
        assertEquals("not started over", offs, networkOffs())
        // quiet for three seconds: set up again
        sched.advance(TorReturn.MOVING_WITHIN_MS)
        m.resumed(5)
        sched.drain()
        assertEquals(offs + 1, networkOffs())
    }

    @Test
    fun anUpRouteBroughtBackMomentsAgoIsLeftAloneHoweverLongTheTimeAway() {
        val m = upAgainAfterAReturn()
        val n = control.setConfs.size
        // not parked this time (Foxy came back while it waited for money), away 45 s, brought back 10 s ago
        sched.advance(10_000)
        m.resumed(45)
        sched.drain()
        assertEquals(n, control.setConfs.size)
        assertTrue(m.isRunning)
        // brought back long ago: set up again
        sched.advance(TorReturn.UP_LEFT_ALONE_MS)
        m.resumed(45)
        sched.drain()
        assertTrue(control.setConfs.size > n)
    }

    @Test
    fun torOnItsWayIsWaitedForAndOneThatIsNotIsNot() {
        val m = machine()
        m.start()
        assertTrue("launched, not up: on its way", m.onItsWay)
        var then = 0
        m.whenUp(TorReturn.ONION_WAITS_FOR_TOR_MS) { then++ }
        assertEquals(0, then)
        m.controlReady(control)
        sched.drain()
        circuit(m)
        sched.advance(250)
        assertEquals("called once Tor is up", 1, then)
        assertFalse(m.onItsWay)
        // parked: not on its way, so at once
        m.backgrounded { }
        sched.drain()
        assertFalse(m.onItsWay)
        m.whenUp(TorReturn.ONION_WAITS_FOR_TOR_MS) { then++ }
        assertEquals(2, then)
    }

    @Test
    fun torThatNeverComesUpIsWaitedForTenSecondsAndNoLonger() {
        val m = machine()
        m.start()
        var then = 0
        m.whenUp(TorReturn.ONION_WAITS_FOR_TOR_MS) { then++ }
        sched.advance(TorReturn.ONION_WAITS_FOR_TOR_MS - 250)
        assertEquals(0, then)
        sched.advance(250)
        assertEquals(1, then)
        sched.advance(5_000)
        assertEquals("once", 1, then)
    }
}
