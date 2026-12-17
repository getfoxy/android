package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.tap.FakeBluetooth
import io.islandbitcoin.foxy.tap.TapBluetooth
import io.islandbitcoin.foxy.web.LaunchFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * Foxy's Bluetooth question on Android after the first-run pin (iOS b19/first-run): the system's permissions are asked
 * only once Foxy's own question was answered APPROVE (`bluetoothAsk`), never at launch and never by a screen that starts
 * by itself; an existing grant counts as answered; after REJECT nothing goes on the air and no system question comes up
 * until the person presses through (TAP, then OPEN SETTINGS on the page's BLUETOOTH NOT ALLOWED card), and a grant made
 * in Android's settings starts what waited when Foxy is back. And `window.__foxyLaunch` as the opening screen reads it.
 */
class BluetoothConsentTest {
    private val dir = TestSupport.tempDir("bt-consent")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )

    /** A phone of API 33 that has never been asked: no grant, no yes. */
    private val bt = FakeBluetooth().apply {
        approved = false
        granted = false
        scanGranted = false
    }
    private val host = FakeHost().apply { tapBluetooth = bt }
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    private fun settle() {
        while (true) {
            if (bt.pending.isNotEmpty()) {
                bt.pending.removeFirst()()
                continue
            }
            if (!bt.clock.runDue()) return
        }
    }

    private val taps: List<String> get() = host.evaluated.filter { it.contains("._tap(") }

    private fun receive() {
        send("""{"action":"tapReceiveStart","id":"r1","payload":${Json.quote(Json.write(mapOf("v" to 2, "req" to "creqAabcdefghijklmnopqrstuv")))},"early":false}""")
        settle()
    }

    @Test
    fun afterRejectAReceiveScreenGoesOnTheAirWithNoQuestionAndNoRadio() {
        receive()
        assertEquals("no system question", 0, bt.asks)
        assertTrue("nothing on the air", bt.opened.isEmpty())
        assertTrue("the page is told denied: ${taps}", taps.any { it.contains("\"stage\":\"denied\"") })
    }

    @Test
    fun afterRejectAListenScansNothingAndAsksNothing() {
        send("""{"action":"tapPayStart","id":"p1"}""")
        settle()
        assertEquals(0, bt.asks)
        assertEquals("no central made", 0, bt.centralsMade)
        assertTrue(taps.toString(), taps.any { it.contains("\"side\":\"pay\"") && it.contains("\"stage\":\"denied\"") })
    }

    @Test
    fun approveIsTheYesAndThenTheSystemIsAsked() {
        send("""{"action":"bluetoothAsk","id":"b1"}""")
        settle()
        assertEquals("APPROVE kept as Foxy's yes", 1, bt.consents)
        assertTrue(bt.consented())
        assertEquals("and the system's question put up once", 1, bt.asks)
        receive()
        assertFalse("on the air", bt.opened.isEmpty())
    }

    @Test
    fun anExistingGrantCountsAsAnsweredFromApi31AndNotBefore() {
        bt.granted = true
        assertTrue(bt.consented())
        bt.sdk = 30
        assertFalse("API 28-30: the permissions are install-time, so only Foxy's own yes counts", bt.consented())
        receive()
        assertTrue("nothing on the air on API 30 with no yes", bt.opened.isEmpty())
    }

    @Test
    fun openSettingsFromTheDeniedCardIsThePressRejectWaitedFor() {
        receive()
        assertEquals(0, bt.asks)
        bt.grantOnAsk = true
        send("""{"action":"openSettings","id":"s1"}""")
        settle()
        assertEquals("taken as APPROVE", 1, bt.consents)
        assertEquals("the system's question, not Android's settings page", 1, bt.asks)
        assertEquals("no settings page opened", 0, host.settingsOpened)
        assertFalse("and on the air", bt.opened.isEmpty())
        assertTrue(host.evaluated.contains(FoxyBridge.replyScript("s1", "ok", null)))
    }

    @Test
    fun openSettingsWithNothingHeldOpensSettings() {
        send("""{"action":"openSettings","id":"s1"}""")
        settle()
        assertEquals(0, bt.consents)
        assertEquals(1, host.settingsOpened)
    }

    @Test
    fun aGrantMadeInSettingsStartsWhatWaitedWhenFoxyIsBack() {
        receive()
        bridge.tapAway()
        bt.granted = true // the person allowed Nearby devices in Android's settings
        bridge.tapBack()
        settle()
        assertEquals("no question: the grant is the answer", 0, bt.asks)
        assertFalse("on the air", bt.opened.isEmpty())
    }

    @Test
    fun theLaunchFactsSayWhatTheOpeningScreenReads() {
        assertEquals(LaunchFacts.NOT_DETERMINED, LaunchFacts.bluetooth(bt))
        assertEquals(LaunchFacts.RESTRICTED, LaunchFacts.bluetooth(null))
        assertEquals(LaunchFacts.RESTRICTED, LaunchFacts.bluetooth(TapBluetooth.None(bt.clock)))
        bt.consent()
        assertEquals("approved", LaunchFacts.ALLOWED, LaunchFacts.bluetooth(bt))
        bt.grantOnAsk = false
        bt.ask {}
        assertEquals("approved, then the system's question refused", LaunchFacts.DENIED, LaunchFacts.bluetooth(bt))
        val withGrant = FakeBluetooth().apply { approved = false; this.granted = true }
        assertEquals("an existing grant", LaunchFacts.ALLOWED, LaunchFacts.bluetooth(withGrant))
        val old = FakeBluetooth().apply { approved = false; granted = false; grantOnAsk = false }
        old.ask {}
        old.approved = false
        assertEquals("a refusal kept from an older build", LaunchFacts.DENIED, LaunchFacts.bluetooth(old))
    }

    @Test
    fun theLaunchScriptIsFrozenTopFrameOnlyAndHonoursDiagnosticsFlag() {
        val s = LaunchFacts.script(false, true, LaunchFacts.NOT_DETERMINED)
        assertEquals("if (window.top === window) Object.defineProperty(window, '__foxyLaunch', {value: Object.freeze({beta: false, " +
            "betaSeen: false, bluetooth: 'notDetermined'}), writable: false, configurable: false, enumerable: true});", s)
        val diagOn = LaunchFacts.script(true, true, LaunchFacts.NOT_DETERMINED)
        assertEquals("if (window.top === window) Object.defineProperty(window, '__foxyLaunch', {value: Object.freeze({beta: true, " +
            "betaSeen: true, bluetooth: 'notDetermined'}), writable: false, configurable: false, enumerable: true});", diagOn)
        assertTrue("an unknown word is said as unknown, never put in the script", LaunchFacts.script(false, false, "x'); alert(1); ('").contains("bluetooth: 'unknown'"))
        assertFalse("betaReports is live in FoxyBridge (not a P1 stub) since Android ships Diagnostics", ContractStubs.p1.containsKey("betaReports"))
        assertFalse("betaStep is live in FoxyBridge (not a P1 stub) since Android ships Diagnostics", ContractStubs.p1.containsKey("betaStep"))
    }
}
