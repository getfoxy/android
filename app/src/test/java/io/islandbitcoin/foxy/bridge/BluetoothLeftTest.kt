package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.tap.FakeBluetooth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * The system's Bluetooth question is put only by a person's step (the keeper's rule of 2026-12-12, notify/QuestionLeft.kt;
 * review of ask-left, M1): APPROVE on Foxy's own question and the receive screen's TAP. Nothing that starts by itself puts
 * it up: home's listen and a receiver made again when Foxy is back say `denied` and ask nothing, whether the question was
 * never answered (left up when Foxy went, or come back empty) or the permissions went missing with no question at all
 * (Android's unused-app auto-revoke, a revoke in Settings, an older build's APPROVE that asked only the receiver's). Tap
 * never starts without Bluetooth meanwhile. Fails at fa7fd57, where home's listen asked at every launch (seen on foxy1).
 */
class BluetoothLeftTest {
    private val dir = TestSupport.tempDir("bt-left")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )

    /** API 33, APPROVE pressed on Foxy's own question, the system's permissions not granted. */
    private val bt = FakeBluetooth().apply {
        approved = true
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

    private val payTaps: List<String> get() = host.evaluated.filter { it.contains("._tap(") && it.contains("\"side\":\"pay\"") }

    private fun receive(id: String = "r1") {
        send("""{"action":"tapReceiveStart","id":"$id","payload":${Json.quote(Json.write(mapOf("v" to 2, "req" to "creqAabcdefghijklmnopqrstuv")))},"early":false}""")
        settle()
    }

    private fun listen() {
        send("""{"action":"tapPayStart","id":"p1"}""")
        settle()
    }

    @Test
    fun homesListenNeverAsksAtLaunchOrOnTheWayBack() {
        listen()
        assertEquals("no question by itself", 0, bt.asks)
        assertEquals("and no scan without Bluetooth", 0, bt.centralsMade)
        assertTrue(payTaps.toString(), payTaps.last().contains("\"stage\":\"denied\""))
        bridge.tapAway()
        bridge.tapBack()
        settle()
        assertEquals(0, bt.asks)
    }

    /** Permissions gone with no question behind them: the receiver's still granted, the payer's missing (an older APPROVE, a revoke). */
    @Test
    fun aListenMissingOnlyThePayersPermissionsDoesNotAskEither() {
        bt.granted = true
        listen()
        assertEquals(0, bt.asks)
        assertTrue(payTaps.last().contains("\"stage\":\"denied\""))
    }

    @Test
    fun theReceiveScreensTapAsksAndTheListenGoesOn() {
        listen()
        receive()
        assertEquals("asked: the step that needs it", 1, bt.asks)
        assertFalse("granted, on the air", bt.opened.isEmpty())
        assertFalse("the listen looked again: no longer denied", payTaps.last().contains("\"stage\":\"denied\""))
    }

    @Test
    fun approveAsksAndTheListenGoesOn() {
        listen()
        send("""{"action":"bluetoothAsk","id":"b1"}""")
        settle()
        assertEquals(1, bt.asks)
        assertFalse(payTaps.last().contains("\"stage\":\"denied\""))
    }

    @Test
    fun aReceiverMadeAgainByItselfDoesNotAskThePressAfterDoes() {
        bt.grantOnAsk = null // the question stays up
        receive()
        assertEquals(1, bt.asks)
        // Foxy put away with the question up, which the system finishes unanswered
        bridge.tapAway()
        bt.unanswered()
        bridge.tapBack()
        settle()
        assertEquals("not put again by Foxy coming back", 1, bt.asks)
        assertTrue("nothing on the air without Bluetooth", bt.opened.isEmpty())
        assertFalse("an unanswered question is not kept as a refusal", bt.refused())
        // TAP pressed over the denied card: the page stops the receiver and starts a fresh one, which asks
        bt.grantOnAsk = true
        send("""{"action":"tapReceiveStop","id":"s1"}""")
        settle()
        receive("r2")
        assertEquals("asked again at the press", 2, bt.asks)
        assertFalse(bt.opened.isEmpty())
    }
}
