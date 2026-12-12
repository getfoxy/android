package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.tap.TapSession.Role
import io.islandbitcoin.foxy.tap.TapSession.Step
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Executor

/** Outside audit #3, Part B: fail-first probes for MEDIUM 10 (tap part) and the tap LOWs (ver-ui, at 4fd3538). */
class R3TapProbeTest {
    // MEDIUM 10: TapPayer.seen grows with every forged receiver-shaped advertisement in one listen
    @Test
    fun m10_seenIsBoundedUnderAFloodOfForgedReceivers() {
        val air = PayerAir()
        air.payer.start()
        air.settle()
        repeat(20_000) { i ->
            air.payer.discovered(TapAdvert("F0:%06X".format(i), true, false, listOf(UUID.randomUUID()), listOf(true), -95))
        }
        val f = TapPayer::class.java.getDeclaredField("seen").apply { isAccessible = true }
        val n = (f.get(air.payer) as Map<*, *>).size
        assertTrue("seen holds $n forged receivers", n <= 1024)
    }

    // MEDIUM 10 (builder): the phone's central keeps a device only for an advertisement the rules take, and at most so many
    @Test
    fun m10_theCentralKeepsOnlyFoxysDevicesAndBoundedly() {
        val c = java.io.File("src/main/java/io/islandbitcoin/foxy/tap/AndroidTapCentral.kt").readText()
        assertTrue("devices kept for any advert", "if (TapScanRules.service(ad) != null) devices[device.address] = device" in c)
        assertTrue("devices unbounded", "private val devices = Recent<String, BluetoothDevice>()" in c)
        val r = Recent<String, Int>()
        repeat(10_000) { r["d$it"] = it }
        assertTrue(r.size == Recent.MOST_PHONES)
        assertTrue("the most recent kept", r.containsKey("d9999"))
    }

    // LOW: the final Kind.PAYMENT frame is not held to MOST_PAYMENT_TOTAL
    @Test
    fun low_theLastPartIsHeldToTheCapToo() {
        val service = TapCrypto.newService()
        val p = TapSession(Role.PAYER, service, diary = {})
        val r = TapSession(Role.RECEIVER, service, diary = {})
        fun hand(s: Step, to: TapSession): Step = if (s is Step.Send) to.received(s.bytes) else Step.Waiting
        assertTrue(hand(hand(hand(p.begin(), r), p), r) is Step.Linked)
        assertTrue(p.received(r.sealOffer("{\"v\":2,\"req\":\"creqAabcdefghijklmnop\"}")!!) is Step.Offer)
        val sealed = TapSession::class.java.declaredMethods.single { it.name == "sealed" }.apply { isAccessible = true }
        val keys = TapSession::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(p) as TapCrypto.Keys
        fun frame(kind: TapSession.Kind, n: Int) = sealed.invoke(p, kind, TapCrypto.padPayment(ByteArray(n) { 'x'.code.toByte() })!!, keys.payerToReceiver) as ByteArray
        // three parts that stay under the cap, then a last part that takes the whole past it
        repeat(2) { assertTrue(r.received(frame(TapSession.Kind.PAYMENT_PART, TapCrypto.PART_BODY)) is Step.Waiting) }
        assertTrue(r.received(frame(TapSession.Kind.PAYMENT_PART, 40_000)) is Step.Waiting)
        val last = r.received(frame(TapSession.Kind.PAYMENT, 40_000))
        assertTrue("a ${2 * TapCrypto.PART_BODY + 80_000}-byte payment (cap ${TapCrypto.MOST_PAYMENT_TOTAL}) was taken: $last", last is Step.Stop)
    }

    // LOW: a receiver Foxy made by itself (TapBridge.back) and held for consent swallows OPEN SETTINGS
    @Test
    fun low_openSettingsOverAReceiverMadeByItselfAsksTheQuestionOrOpensSettings() {
        val dir = TestSupport.tempDir("r3tap")
        val env = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        )
        val bt = FakeBluetooth().apply { approved = false; granted = false; scanGranted = false }
        val host = FakeHost().apply { tapBluetooth = bt }
        val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
        fun settle() { while (true) { if (bt.pending.isNotEmpty()) { bt.pending.removeFirst()(); continue }; if (!bt.clock.runDue()) return } }
        bridge.onMessage("""{"action":"tapReceiveStart","id":"r1","payload":${Json.quote(Json.write(mapOf("v" to 2, "req" to "creqAabcdefghijklmnopqrstuv")))},"early":false}""", true, FoxyBridge.ORIGIN)
        settle()
        bridge.tapAway()
        bridge.tapBack() // made again by itself, still held for Foxy's own yes
        settle()
        bt.grantOnAsk = true
        bridge.onMessage("""{"action":"openSettings","id":"s1"}""", true, FoxyBridge.ORIGIN)
        settle()
        assertTrue("the press did nothing: asks=${bt.asks}, settings=${host.settingsOpened}", bt.asks == 1 || host.settingsOpened == 1)
    }
}
