package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.keychain.TextStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * A Cashu Card's secrets c, kept for each card (CardSecrets, the port of Foxy/Keychain/CardSecrets.swift at Build 27):
 * the shapes the page may send, the newest last, one already kept moved to the end and never kept twice, sixty-four
 * at the most, a store that does not answer refused, and both actions through the bridge.
 */
class CardSecretsTest {
    private val card = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val refund = "03" + "22".repeat(32)
    private val c1 = "11".repeat(32)
    private val c2 = "22".repeat(32)
    private val answers = ArrayList<Triple<String, String?, String?>>()

    private fun secrets(store: (String) -> TextStore = CardSecrets.memory()) =
        CardSecrets(store, Executor { it.run() }) { id, t, e -> answers.add(Triple(id, t, e)) }

    @Test
    fun keptTheNewestLastAndNeverTwice() {
        val s = secrets()
        assertEquals("{\"secrets\":[]}" to null, s.readReply(mapOf("key" to card)))
        assertEquals("{\"kept\":true}" to null, s.keepReply(mapOf("key" to card, "refundKey" to refund, "c" to c1)))
        assertEquals("{\"kept\":true}" to null, s.keepReply(mapOf("key" to card, "refundKey" to "", "c" to c2)))
        assertEquals("""{"secrets":[{"c":"$c1","refundKey":"$refund"},{"c":"$c2","refundKey":""}]}""" to null, s.readReply(mapOf("key" to card)))
        // the same c again moves to the end, once
        s.keepReply(mapOf("key" to card, "refundKey" to refund, "c" to c1))
        assertEquals("""{"secrets":[{"c":"$c2","refundKey":""},{"c":"$c1","refundKey":"$refund"}]}""" to null, s.readReply(mapOf("key" to card)))
        // another card's are its own
        assertEquals("{\"secrets\":[]}" to null, s.readReply(mapOf("key" to "03" + card.drop(2))))
    }

    @Test
    fun sixtyFourAtTheMost() {
        val s = secrets()
        for (i in 1..CardSecrets.MOST) assertEquals("{\"kept\":true}" to null, s.keepReply(mapOf("key" to card, "refundKey" to "", "c" to "%064x".format(i))))
        assertEquals(null to "too many secrets kept for that card", s.keepReply(mapOf("key" to card, "refundKey" to "", "c" to "%064x".format(65))))
        assertEquals("one kept already is still moved", "{\"kept\":true}" to null, s.keepReply(mapOf("key" to card, "refundKey" to "", "c" to "%064x".format(1))))
    }

    @Test
    fun onlyTheShapesThePageSends() {
        val s = secrets()
        for (bad in listOf(
            mapOf("key" to card.uppercase(), "refundKey" to "", "c" to c1),
            mapOf("key" to "04" + card.drop(2), "refundKey" to "", "c" to c1),
            mapOf("key" to card, "refundKey" to "", "c" to "00".repeat(32)),
            mapOf("key" to card, "refundKey" to "", "c" to c1.take(62)),
            mapOf("key" to card, "refundKey" to "", "c" to "AB".repeat(32)),
            mapOf("key" to card, "refundKey" to "04" + refund.drop(2), "c" to c1),
            mapOf("key" to card, "c" to c1),
            mapOf("key" to card, "refundKey" to null, "c" to c1),
            mapOf("key" to card, "refundKey" to "", "c" to 5.0),
        )) {
            assertEquals("$bad", null to "bad request", s.keepReply(bad))
        }
        assertEquals(null to "bad request", s.readReply(mapOf("key" to "nope")))
        assertEquals(null to "bad request", s.readReply(emptyMap()))
    }

    @Test
    fun aStoreThatDoesNotAnswerOrKeepIsRefused() {
        val failing = TextStore.Memory(failRead = true)
        assertEquals(null to "the keychain did not answer", secrets { failing }.readReply(mapOf("key" to card)))
        assertEquals(null to "the keychain did not answer", secrets { failing }.keepReply(mapOf("key" to card, "refundKey" to "", "c" to c1)))
        val noWrite = TextStore.Memory(failWrite = true)
        assertEquals(null to "the keychain did not keep it", secrets { noWrite }.keepReply(mapOf("key" to card, "refundKey" to "", "c" to c1)))
        val garbled = TextStore.Memory(text = "[{\"c\":5}]")
        assertEquals(null to "the card's secrets could not be read", secrets { garbled }.readReply(mapOf("key" to card)))
        assertNull(CardSecrets.decode("not json"))
        assertEquals(listOf(CardSecrets.Entry(c1, "")), CardSecrets.decode("[{\"c\":\"$c1\"}]"))
    }

    @Test
    fun bothActionsThroughTheBridge() {
        val host = FakeHost()
        val dir = TestSupport.tempDir("card-secrets")
        val env = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null }, counters = CounterStore(dir),
            candidates = SeedCandidates(), wordlist = { TestSupport.wordlist }, generate = { TestSupport.MADE },
            migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        )
        val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
        assertTrue("cardSecretKeep" in FoxyBridge.P3_ACTIONS && "cardSecretRead" in FoxyBridge.P3_ACTIONS)
        bridge.onMessage(Json.write(mapOf("action" to "cardSecretKeep", "id" to "k", "key" to card, "refundKey" to refund, "c" to c1)), true, FoxyBridge.ORIGIN)
        bridge.onMessage(Json.write(mapOf("action" to "cardSecretRead", "id" to "r", "key" to card)), true, FoxyBridge.ORIGIN)
        val replies = host.evaluated.filter { it.contains("_scanResult(") }
        assertTrue(replies.any { it.contains("\"k\"") && it.contains("kept") })
        assertTrue(replies.any { it.contains("\"r\"") && it.contains(c1) })
    }
}
