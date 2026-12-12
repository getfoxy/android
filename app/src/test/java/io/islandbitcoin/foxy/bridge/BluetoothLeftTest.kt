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
import java.io.File
import java.util.concurrent.Executor

/**
 * The system's Bluetooth question left unanswered (notify/QuestionLeft.kt, the keeper's rule of 2026-12-12): Foxy put
 * away, force-stopped or killed with it up, or it came back empty. It counts as not answered (no refusal is kept), it is
 * not put again at the next launch nor by anything that starts by itself (home's listen, a receiver made again when Foxy
 * is back), and it is put again at the next step that needs it: the receive screen's TAP. Tap never starts without
 * Bluetooth meanwhile. Fails at fa7fd57, where home's listen asked it again at every launch (seen on foxy1).
 */
class BluetoothLeftTest {
    private val dir = TestSupport.tempDir("bt-left")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )

    /** API 33, APPROVE pressed on Foxy's own question, the system's never answered. */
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

    private val taps: List<String> get() = host.evaluated.filter { it.contains("._tap(") }

    private fun receive(id: String = "r1") {
        send("""{"action":"tapReceiveStart","id":"$id","payload":${Json.quote(Json.write(mapOf("v" to 2, "req" to "creqAabcdefghijklmnopqrstuv")))},"early":false}""")
        settle()
    }

    @Test
    fun homesListenAtLaunchDoesNotPutALeftQuestionAgain() {
        bt.left = true
        send("""{"action":"tapPayStart","id":"p1"}""")
        settle()
        assertEquals("no question by itself", 0, bt.scanAsks)
        assertEquals(0, bt.asks)
        assertEquals("and no scan without Bluetooth", 0, bt.centralsMade)
        assertTrue(taps.toString(), taps.any { it.contains("\"side\":\"pay\"") && it.contains("\"stage\":\"denied\"") })
        // Foxy back in front: still nothing asked
        bridge.tapAway()
        bridge.tapBack()
        settle()
        assertEquals(0, bt.scanAsks + bt.asks)
    }

    @Test
    fun theReceiveScreensTapIsTheStepThatAsksAgain() {
        bt.left = true
        receive()
        assertEquals("asked: the step that needs it", 1, bt.asks)
        assertFalse("granted, on the air", bt.opened.isEmpty())
    }

    @Test
    fun aReceiverMadeAgainByItselfDoesNotPutItAgain() {
        bt.grantOnAsk = null // the question stays up
        receive()
        assertEquals(1, bt.asks)
        // Foxy put away with the question up, which the system finishes unanswered
        bridge.tapAway()
        bt.left = true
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

    @Test
    fun withNoQuestionLeftEverythingAsksAsBefore() {
        send("""{"action":"tapPayStart","id":"p1"}""")
        settle()
        assertEquals("a listen with no answer yet asks, as now", 1, bt.scanAsks)
    }

    /** The record is read by AndroidTapBluetooth, and a receiver made again by itself (Foxy back in front) is marked so. */
    @Test
    fun tapReadsTheRecordAndKnowsWhatStartsByItself() {
        val android = File("src/main/java/io/islandbitcoin/foxy/tap/AndroidTapBluetooth.kt").readText()
        assertTrue("AndroidTapBluetooth reads the record", "QuestionLeft.record(context)" in android && "override fun leftUnanswered()" in android)
        val tap = File("src/main/java/io/islandbitcoin/foxy/bridge/TapBridge.kt").readText()
        val back = tap.substringAfter("fun back()").substringBefore("fun pageGone()")
        assertTrue("back() makes its receiver by itself", "make(w.first, w.second, byItself = true)" in back)
    }
}
