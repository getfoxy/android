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

    /**
     * Review of ab34/r3-keys, L1 (the keeper's D3, copy iOS): every reason the page may give still opens the seed with its
     * own prompt and keeps it for the visit, as iOS's M6 does (judged by design): SEND ALL with no lock, and the till's
     * close and codes, ask once.
     */
    @Test
    fun andH2_everyBiometricReasonStillKeepsTheSeedAsOnIos() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        assertNull(v.setProtection(SeedVault.DEVICE))
        for (reason in listOf("Send everything", "To close the till", "To show the cashier codes", "Unlock Foxy")) {
            v.forgetNativeSeed()
            assertEquals(reason, "yes", v.unlock(reason, true))
            assertNotNull("$reason keeps the seed for the visit", v.kept())
        }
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

    @Test
    fun m4_aDeathAfterTheSealBeforeTheDeleteLeavesProtectionNoneAndOneSeed() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        v.afterWriteBeforeDelete = { throw Died() }
        try {
            v.setProtection(SeedVault.DEVICE)
            fail("killed after the seal")
        } catch (d: Died) {
        }
        val relaunched = vault()
        assertEquals("not recorded before the move finished", SeedVault.NONE, relaunched.protection())
        assertTrue(File(folder, SeedVault.FILE_NAME).exists())
        assertTrue(File(folder, SeedVault.DEVICE_FILE_NAME).exists())
        // both copies hold the same words; the move again finishes it, and a write under none never leaves two seeds
        assertEquals(SeedVault.Answer.Found(TestSupport.SAVED), relaunched.read())
        assertNull(relaunched.setProtection(SeedVault.DEVICE))
        assertEquals(SeedVault.DEVICE, relaunched.protection())
        assertFalse(File(folder, SeedVault.FILE_NAME).exists())
    }

    @Test
    fun m4_aRecordThatFailsAfterTheMoveSaysNoneAndTheNextMoveFinishesIt() {
        val v = vault()
        assertNull(v.write(TestSupport.SAVED))
        val protection = File(folder, SeedVault.PROTECTION_NAME)
        protection.delete()
        assertTrue("the record cannot be written", protection.mkdirs())
        assertEquals("the choice could not be saved", v.setProtection(SeedVault.DEVICE))
        assertEquals(SeedVault.NONE, v.protection())
        assertFalse("the seed went behind the lock", File(folder, SeedVault.FILE_NAME).exists())
        assertEquals(SeedVault.Answer.Found(TestSupport.SAVED), v.read())
        // a write under none takes it out again: never two seeds
        assertTrue(protection.delete())
        assertNull(v.write(TestSupport.SAVED))
        assertFalse(File(folder, SeedVault.DEVICE_FILE_NAME).exists())
        assertTrue(File(folder, SeedVault.FILE_NAME).exists())
        // and the move, asked again, is recorded
        assertNull(v.setProtection(SeedVault.DEVICE))
        assertEquals(SeedVault.DEVICE, v.protection())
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
        // a peek and the walks' window read the lock keys' next as a hint (review of ab34/r3-keys: FIND LOST MONEY)
        assertEquals(3L, store.p2pkQuoteNext())
        assertEquals(3L, store.p2pkQuoteReserve(0))
        // a walk served past 10, and still nothing written past a key it found: that would make a guess the index
        store.noteQuoteServed(100)
        assertFalse("not confirmed past", store.p2pkQuoteConfirm(10))
        assertEquals("\"5000\"", Regex("\"quote\":([^,}]*)").find(File(File(folder, "q"), CounterStore.P2PK_FILE_NAME).readText())!!.groupValues[1])
        // the lock keys go on as before
        assertEquals(3L, store.p2pkReserve(1))
        try {
            store.p2pkQuoteReserve(1)
            fail("still refused after a lock-key write")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
    }

    private fun walkEnv(counters: CounterStore): SeedEnvironment {
        val v = SeedActionsTest.StubVault()
        return SeedEnvironment(
            savedSeed = { v.savedSeed() },
            seedPresent = { v.words != null },
            write = { null },
            counters = counters,
            candidates = SeedCandidates(),
            wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE },
            migrationWindowOpen = { false },
            closeMigrationWindow = { },
            flags = Flags(folder),
        )
    }

    /** Review of ab34/r3-keys, MEDIUM: an unreadable quote index still lets FIND LOST MONEY walk and open quote keys. */
    @Test
    fun m3_anUnreadableQuoteIndexStillWalksAndOpensWhatAWalkServed() {
        val e = walkEnv(quoteStore("{\"next\":3,\"quote\":\"5000\"}"))
        val peek = SeedActions.p2pkReserve(0, e, P2PK.Use.QUOTE)
        assertNull(peek.error)
        assertEquals("the peek answers, as a quote peek", "quote", (Json.parse(peek.text!!) as Map<*, *>)["use"])
        assertNull(SeedActions.p2pkPubkeys(SeedActions.P2PKRange(0, 10), e, P2PK.Use.QUOTE).error)
        val key = SeedActions.p2pkKey(5, e, P2PK.Use.QUOTE)
        assertNull("a key inside what the walk served", key.error)
        assertEquals(5L, ((Json.parse(key.text!!) as Map<*, *>)["index"] as Number).toLong())
        assertNotNull("but no reservation", SeedActions.p2pkReserve(1, e, P2PK.Use.QUOTE).error)
    }

    private val tagA = "aaaaaaaaaaaaaaaa"

    @Test
    fun m3_aSetAsideUnreadableQuoteComesBackUnreadable() {
        val dir = File(folder, "b").apply { mkdirs() }
        File(dir, "foxy-p2pk.replaced.1800000000.$tagA.json").writeText("{\"next\":5,\"quote\":\"x\"}")
        val s = CounterStore(dir) { 1_800_000_100 }
        s.markSeed(tagA)
        assertEquals("the lock keys come back", 5L, s.p2pkNext())
        try {
            s.p2pkQuoteReserve(1)
            fail("a quote index that would not read came back as a guess")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
        val written = Json.parse(File(dir, CounterStore.P2PK_FILE_NAME).readText()) as Map<*, *>
        assertEquals(CounterStore.QUOTE_UNREADABLE, written["quote"])
        try {
            CounterStore(dir) { 1_800_000_100 }.p2pkQuoteReserve(1)
            fail("nor after a relaunch")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
    }

    /** Review of ab34/r3-keys, L2: the flag is said in memory only once the file says it. */
    @Test
    fun m3_aBringBackWhoseWriteFailsLeavesMemoryAsTheFile() {
        val dir = File(folder, "l2").apply { mkdirs() }
        File(dir, CounterStore.P2PK_FILE_NAME).writeText("{\"next\":0,\"quote\":50}")
        File(dir, "foxy-p2pk.replaced.1800000000.$tagA.json").writeText("{\"next\":5,\"quote\":\"x\"}")
        val s = CounterStore(dir) { 1_800_000_100 }
        var writes = 0
        s.fileOp = { op -> if (op == "write ${CounterStore.P2PK_FILE_NAME}" && ++writes == 2) throw java.io.IOException("full") }
        try {
            s.markSeed(tagA)
            fail("the write failed")
        } catch (e: CounterStore.Failure.Unwritable) {
        }
        s.fileOp = {}
        assertEquals("memory as the file says", CounterStore(dir) { 1_800_000_100 }.p2pkQuoteNext(), s.p2pkQuoteNext())
        // the next use brings it back again, and this time it lands
        s.belongTo(tagA)
        try {
            s.p2pkQuoteReserve(1)
            fail("refused once it landed")
        } catch (e: CounterStore.Failure.Unreadable) {
        }
    }

    @Test
    fun m3_anIndexCopiedAsideKeepsItsQuoteUnreadable() {
        val dir = File(folder, "c2").apply { mkdirs() }
        File(dir, CounterStore.P2PK_FILE_NAME).writeText("{\"next\":3,\"quote\":\"5000\"}")
        val s = CounterStore(dir) { 1_800_000_200 }
        s.renameFile = { _, _ -> false }
        s.moveAside()
        val aside = Json.parse(File(dir, "foxy-p2pk.replaced.1800000200.unknown.json").readText()) as Map<*, *>
        assertEquals(3L, (aside["next"] as Number).toLong())
        assertEquals("never copied as no quote at all", CounterStore.QUOTE_UNREADABLE, aside["quote"])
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
