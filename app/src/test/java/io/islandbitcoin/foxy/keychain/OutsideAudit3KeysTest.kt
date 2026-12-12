package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.CardKept
import io.islandbitcoin.foxy.bridge.CardOwnerGate
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.tap.TapCrypto
import io.islandbitcoin.foxy.tap.TapSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import javax.crypto.Cipher

/**
 * Outside audit #3, Part B (Android at 4fd3538), the keys and seed findings: AND-H2, M2, M3, M4 and two LOWs. The first
 * six are ver-keys's probes (r3-probes/R3VerKeysProbeTest.kt), each failing at 4fd3538; AND-H1 is docs only (iOS 829266a9)
 * and M5 is not real, so neither is here.
 */
class OutsideAudit3KeysTest {
    private val folder = TestSupport.tempDir("r3-keys")

    @After
    fun tearDown() {
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    // ---- AND-H2: the vault behind the screen lock ---------------------------------------------------------------------

    class Gate : SeedGate {
        val fresh = ArrayList<String>()
        val asked = ArrayList<String>()
        var dieOn: String? = null
        override fun open(reason: String, credential: Boolean, fresh: Boolean, cipher: () -> Cipher): SeedGate.Answer {
            if (reason == dieOn) throw Died()
            asked.add(reason)
            if (fresh) this.fresh.add(reason)
            return SeedGate.Answer.Opened(cipher())
        }
    }

    class Died : Error("the process died under the prompt")

    private val plainKeys = FakeKeys()
    private val deviceKeys = FakeKeys()
    private val gate = Gate()
    private fun vault() = SeedVault(folder, plainKeys, deviceKeys = deviceKeys, gate = gate, passcodeSet = { true })

    @Test
    fun andH2_theWordsScreenAlwaysAsksFresh() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        assertNull(v.setProtection(SeedVault.DEVICE))
        gate.fresh.clear()
        assertEquals(SeedVault.Answer.Found(TestSupport.SAVED), v.wordsForScreen())
        // on API 28-29 fresh=false lets a confirmation (or the phone's own unlock) in the last 10 s show the words
        assertEquals(listOf(SeedVault.SHOW_REASON), gate.fresh)
    }

    @Test
    fun andH2_onlyUnlockFoxyKeepsTheSeedForTheVisit() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        assertNull(v.setProtection(SeedVault.DEVICE))
        v.forgetNativeSeed()
        gate.asked.clear()
        for (reason in listOf("To open the till", "To see your Ecash IDs", "Send everything", "To set a PIN", "Leave POS mode")) {
            assertNull("$reason: the bridge asks a prompt of its own", v.unlock(reason, true))
            assertNull("$reason keeps no seed", v.kept())
        }
        assertTrue("and the seed's own prompt was never put up for them", gate.asked.isEmpty())
        assertEquals("yes", v.unlock(SeedVault.UNLOCK_REASON, true))
        assertNotNull("Unlock Foxy keeps it, as before", v.kept())
    }

    // ---- M4: protection said only once the seed is behind the lock ----------------------------------------------------

    @Test
    fun m4_aDeathUnderTheGuardOnPromptLeavesProtectionNone() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        gate.dieOn = SeedVault.GUARD_ON_REASON
        try {
            v.setProtection(SeedVault.DEVICE)
            fail("the gate died")
        } catch (d: Died) {
            // the process is gone here
        }
        gate.dieOn = null
        val relaunched = vault()
        assertTrue("the seed is still only outside the lock", File(folder, SeedVault.FILE_NAME).exists())
        assertEquals("so protection must not say device", SeedVault.NONE, relaunched.protection())
        // and the move still works after it
        assertNull(relaunched.setProtection(SeedVault.DEVICE))
        assertEquals(SeedVault.DEVICE, relaunched.protection())
        assertFalse(File(folder, SeedVault.FILE_NAME).exists())
    }

    // ---- M2: a keeper's yes for wallet A outlives a seed change -------------------------------------------------------

    @Test
    fun m2_aSeedChangeDropsTheKeepersYesesAndWhatTheCardSaid() {
        val g = CardOwnerGate(CardKept.Memory()) { 0L }
        assertTrue(g.approved(CardOwner.approval(mapOf("label" to "reset", "value" to ""), g.now())!!))
        assertEquals(1, g.approvals.size)
        g.seen.key = ByteArray(33) { 2 }
        g.seedChanged()
        assertTrue("a yes given under the old words is not the new words'", g.approvals.isEmpty())
        assertNull("nor what a card said under them", g.seen.key)
    }

    // ---- M3: a "quote" that will not read never stands as the lock keys' next -----------------------------------------

    private fun quoteStore(body: String): CounterStore {
        val dir = File(folder, "q").apply { mkdirs() }
        File(dir, CounterStore.P2PK_FILE_NAME).writeText(body)
        return CounterStore(dir)
    }

    @Test
    fun m3_anUnreadableQuoteIndexRefusesQuoteKeys() {
        val store = quoteStore("{\"next\":3,\"quote\":\"5000\"}")
        try {
            val start = store.p2pkQuoteReserve(1)
            fail("a quote index that will not read handed out $start (the lock keys' next): quote keys 3..4999 used again")
        } catch (e: CounterStore.Failure.Unreadable) {
            // refused: the page makes a random quote key
        }
        try {
            store.p2pkQuoteNext()
            fail("nor is it peeked at")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
        assertFalse("nor confirmed past", store.p2pkQuoteConfirm(10))
        // the lock keys go on as before
        assertEquals(3L, store.p2pkReserve(1))
    }

    @Test
    fun m3_aLockKeyWriteKeepsTheQuoteUnreadable() {
        val store = quoteStore("{\"next\":3,\"quote\":-1}")
        assertEquals(3L, store.p2pkReserve(2))
        val written = Json.parse(File(File(folder, "q"), CounterStore.P2PK_FILE_NAME).readText()) as Map<*, *>
        assertEquals(5L, (written["next"] as Number).toLong())
        assertEquals("a write of the lock keys never makes it none", CounterStore.QUOTE_UNREADABLE, written["quote"])
        val relaunched = CounterStore(File(folder, "q"))
        try {
            relaunched.p2pkQuoteReserve(1)
            fail("still refused after a relaunch")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
    }

    @Test
    fun m3_noQuoteAtAllIsStillTheLockKeysNext() {
        val store = quoteStore("{\"next\":7}")
        assertEquals(7L, store.p2pkQuoteReserve(1))
        assertEquals(8L, store.p2pkQuoteNext())
        assertEquals(7L, store.p2pkReserve(1))
    }

    // ---- LOW: API 29's owner yes takes no Class 2 biometric -----------------------------------------------------------

    @Test
    fun low_theOwnersYesIsAPromptOnlyFromApi30() {
        assertFalse("API 28: the screen-lock confirmation", DeviceAuth.ownerYesByPrompt(28))
        assertFalse("API 29: a prompt there takes a Class 2 face; the screen-lock confirmation instead", DeviceAuth.ownerYesByPrompt(29))
        assertTrue(DeviceAuth.ownerYesByPrompt(30))
        assertTrue(DeviceAuth.ownerYesByPrompt(36))
    }

    // ---- LOW zeroising: a tap session's keys go with it ---------------------------------------------------------------

    private fun field(o: Any, name: String): Any? = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)

    @Test
    fun low_anEndedTapSessionHoldsNoKeyAndSealsNothing() {
        val service = TapCrypto.newService()
        val payer = TapSession(TapSession.Role.PAYER, service, diary = {})
        val receiver = TapSession(TapSession.Role.RECEIVER, service, diary = {})
        fun hand(step: TapSession.Step, to: TapSession) = if (step is TapSession.Step.Send) to.received(step.bytes) else TapSession.Step.Waiting
        assertTrue(hand(hand(hand(payer.begin(), receiver), payer), receiver) is TapSession.Step.Linked)
        val keys = field(receiver, "keys") as TapCrypto.Keys
        assertNotNull(receiver.sealOffer("{\"v\":2}"))
        receiver.end()
        assertTrue("the private key is wiped", (field(receiver, "priv") as ByteArray).all { it == 0.toByte() })
        assertTrue("both keys are wiped", keys.receiverToPayer.all { it == 0.toByte() } && keys.payerToReceiver.all { it == 0.toByte() })
        assertNull(receiver.code)
        assertNull("and nothing more is sealed with it", receiver.sealOffer("{\"v\":2}"))
        receiver.end()
    }
}
