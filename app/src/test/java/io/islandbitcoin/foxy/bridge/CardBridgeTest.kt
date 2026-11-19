package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P256
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * ENG-666: `cardOwnerKey` and `cardOwnerSign` through the bridge as the
 * page posts them (JSON, main frame, the asset origin), answered through
 * `_scanResult` as iOS answers them: the owner key of the iOS vectors for the
 * same words, a signature that verifies against it, "bad request" for anything
 * else before the seed is read. The two seed actions run on the seed executor.
 * `cardTime` (the phone's clock signed by an interim key) went with Build 26, as
 * on iOS: it is an unknown action now.
 */
class CardBridgeTest {
    private val host = FakeHost()
    private val dir = TestSupport.tempDir("card-bridge")
    private var words: String? = TestSupport.ABANDON_ABOUT
    private var reads = 0
    private val queued = ArrayList<Runnable>()
    private val env = SeedEnvironment(
        savedSeed = {
            reads++
            words?.let { SeedVault.SecretsSeed.Found(NUT13.seed(it)) } ?: SeedVault.SecretsSeed.Absent
        },
        seedPresent = { words != null },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    /** The seed executor: held, so a test can see what ran on it and what did not. */
    private val bridge = FoxyBridge(host, { env }, Executor { queued.add(it) }, isDebug = false)

    private val cardKey = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val nonce = "000102030405060708090a0b0c0d0e0f"

    @Suppress("UNCHECKED_CAST")
    private val vectors: List<Map<String, Any?>> by lazy {
        (TestSupport.fixture("card-owner-vectors.json") as Map<String, Any?>)["cases"] as List<Map<String, Any?>>
    }

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    private fun drain() {
        while (queued.isNotEmpty()) queued.removeAt(0).run()
    }

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    @Suppress("UNCHECKED_CAST")
    private fun parsed(text: String?): Map<String, Any?> = Json.parse(text!!) as Map<String, Any?>

    @Test
    fun theOwnerKeyIsTheIPhonesForTheSameWords() {
        for (c in vectors) {
            val phrase = c["mnemonic"] as? String ?: continue
            words = phrase
            host.evaluated.clear()
            send("""{"action":"cardOwnerKey","id":"k","key":"${(c["cardKey"] as String).uppercase()}"}""")
            assertEquals("on the seed executor", emptyList<Any>(), replies())
            drain()
            val r = replies().single()
            assertEquals("k", r.first)
            assertNull(r.third)
            assertEquals("{\"pub\":\"${c["pub"]}\"}", r.second)
        }
    }

    @Test
    fun aSignatureVerifiesAgainstThatKeyAndAnythingElseIsABadRequestBeforeTheSeedIsRead() {
        val case = vectors[0]
        val pub = Bytes.fromHex(case["pub"] as String)!!
        // a top-up signs unasked, as it always has
        host.evaluated.clear()
        send("""{"action":"cardOwnerSign","id":"s","key":"$cardKey","label":"load","nonce":"$nonce","value":""}""")
        drain()
        val r = replies().single()
        assertNull(r.third)
        val sig = parsed(r.second)["sig"] as String
        assertTrue(P256.verify(pub, "CashuCard/load".toByteArray(Charsets.UTF_8) + Bytes.fromHex(nonce)!!, Bytes.fromHex(sig)!!))
        // Build 26: every other label signs only against the keeper's yes, in a session, for the card that gave its key in it
        // (this test pinned ENG-666's rule, which signed them all unasked; CardOwnerApproveTest signs them with the yes)
        for ((label, value) in listOf("change-pin" to "31323334", "set-limit" to "000186a0", "reset" to "")) {
            host.evaluated.clear()
            val readsBefore = reads
            send("""{"action":"cardOwnerSign","id":"s","key":"$cardKey","label":"$label","nonce":"$nonce","value":"$value"}""")
            drain()
            assertEquals(label, listOf(Triple("s", null, "Nothing was changed on the card.")), replies())
            assertEquals("$label: the seed was not read", readsBefore, reads)
        }
        val before = reads
        val refused = listOf(
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"lock","nonce":"$nonce","value":""}""",
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"tag","nonce":"$nonce","value":"01"}""",
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"time","nonce":"$nonce","value":"6b49d200"}""",
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"load","nonce":"$nonce","value":"00"}""",
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"load","nonce":"0001","value":""}""",
            """{"action":"cardOwnerSign","id":"b","key":"$cardKey","label":"load","nonce":"$nonce"}""",
            """{"action":"cardOwnerKey","id":"b","key":"04${cardKey.drop(2)}"}""",
            """{"action":"cardOwnerKey","id":"b"}""",
        )
        for (json in refused) {
            host.evaluated.clear()
            send(json)
            assertEquals("refused at once, on the bridge's thread: $json", 0, queued.size)
            assertEquals(json, listOf(Triple("b", null, "bad request")), replies())
        }
        assertEquals("the seed was not read", before, reads)
    }

    @Test
    fun withNoSeedBothAreRefused() {
        words = null
        send("""{"action":"cardOwnerKey","id":"1","key":"$cardKey"}""")
        send("""{"action":"cardOwnerSign","id":"2","key":"$cardKey","label":"load","nonce":"$nonce","value":""}""")
        drain()
        assertEquals(listOf(Triple("1", null, "no seed"), Triple("2", null, "no seed")), replies())
    }

    @Test
    fun cardTimeIsGoneAsOnIOS() {
        // Build 26 took the signed time out (no SET_TIME at the gate, no time key in the page): the bridge's unknown action
        send("""{"action":"cardTime","id":"t"}""")
        drain()
        assertEquals(listOf(Triple("t", null, "Unknown action: cardTime")), replies())
        assertEquals("the seed was not read", 0, reads)
    }

    @Test
    fun aSubframeOrAnotherOriginIsNotAnswered() {
        bridge.onMessage("""{"action":"cardOwnerKey","id":"x","key":"$cardKey"}""", false, FoxyBridge.ORIGIN)
        bridge.onMessage("""{"action":"cardOwnerKey","id":"y","key":"$cardKey"}""", true, "https://evil.example")
        drain()
        assertEquals(emptyList<Any>(), replies())
        assertEquals(0, reads)
    }
}
