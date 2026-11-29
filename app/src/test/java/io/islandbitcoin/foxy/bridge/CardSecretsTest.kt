package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.RotatingTag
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

    // ---- the rotating tag's check (CardSecrets.forTag, RotatingTag.routeOf), iOS d7a00a41 CardSecretsTests ----

    /** Stores for the tag's check that fail the test on any write, and note each card read by name. */
    private class StrictStores {
        val items = HashMap<String, String>()
        val reads = ArrayList<String>()
        val broken = HashSet<String>()
        fun store(card: String): TextStore = object : TextStore {
            override fun read(): TextStore.Read {
                reads.add(card)
                if (card in broken) return TextStore.Read.Failed("broken")
                val v = items[card] ?: return TextStore.Read.Absent
                return TextStore.Read.Found(v)
            }
            override fun write(text: String): Boolean = throw AssertionError("the check writes nothing")
        }
    }

    private fun key(i: Int, first: String = "02") = first + "%064x".format(i + 1)
    private fun cHex(i: Int) = "%064x".format(0x5000 + i)
    private fun keepFor(stores: StrictStores, card: String, cs: List<String>) {
        stores.items[card] = CardSecrets.encode(cs.map { CardSecrets.Entry(it, "") })
    }
    private fun route(stores: StrictStores, c: String, listed: List<String>): RotatingTag.Route {
        val fragment = RotatingTag.fragment(RotatingTag.hexBytes(c)!!, ByteArray(16) { 0x11 })
        return RotatingTag.routeOf("https://getfoxy.io/card#$fragment") {
            val found = CardSecrets.forTag(stores::store, listed, RotatingTag.MOST_CARDS)
            RotatingTag.Mine(found.owned.map { RotatingTag.Owned(it.first, it.second) }, found.unsure)
        }
    }

    /** Each listed card's newest c, read by its own name, in the order listed; never another card's. */
    @Test
    fun theTagsCheckReadsEachListedCardByName() {
        val k = StrictStores()
        val other = "03" + "ef".repeat(32)
        keepFor(k, card, listOf(c1, c2))
        keepFor(k, other, listOf(c1))
        val found = CardSecrets.forTag(k::store, listOf(other, card, "nope", other), 32)
        assertEquals("in the order listed, a key that is not one passed over, none twice", listOf(other, card), found.owned.map { it.first })
        assertEquals("the newest c", c2, found.owned.last().second.joinToString("") { "%02x".format(it.toInt() and 0xff) })
        assertTrue(!found.unsure)
        assertEquals("one read a card, by name", listOf(other, card), k.reads)
    }

    /** The owner's card is found however many old cards' lists are kept, since only the cards listed now are tried. */
    @Test
    fun oldListsNeverHideTheOwnersCard() {
        for (kept in listOf(33, 100)) {
            val k = StrictStores()
            for (i in 0 until kept) keepFor(k, key(i), listOf(cHex(i)))
            val owners = "03" + "ff".repeat(32)
            keepFor(k, owners, listOf("5c".repeat(32)))
            assertEquals("$kept old lists", RotatingTag.Route.Mine(owners), route(k, "5c".repeat(32), listOf(owners)))
            assertEquals("only the listed card is read", listOf(owners), k.reads)
            assertEquals(RotatingTag.Route.Other, route(k, "77".repeat(32), listOf(owners)))
        }
    }

    /** Newest seen first, and capped: of 100 listed, 32 read; one past the cap is not tried, and the address is plain. */
    @Test
    fun newestFirstAndCapped() {
        val k = StrictStores()
        val listed = (0 until 100).map { key(it, if (it % 2 == 0) "02" else "03") }
        listed.forEachIndexed { i, c -> keepFor(k, c, listOf(cHex(i))) }
        assertEquals(RotatingTag.Route.Mine(listed[0]), route(k, cHex(0), listed))
        assertEquals("the work is bounded before any of it is done", RotatingTag.MOST_CARDS, k.reads.size)
        assertEquals(RotatingTag.Route.Mine(listed[31]), route(k, cHex(31), listed))
        assertEquals("past the cap: not tried, so not taken for somebody else's", RotatingTag.Route.Plain, route(k, cHex(32), listed))
        assertEquals("seen last, tried first", RotatingTag.Route.Mine(listed[32]), route(k, cHex(32), listed.drop(32) + listed.take(32)))
    }

    /** A phone restored from its words keeps no c until it reads its card again: its own card's tag is plain, never SET AMOUNT. */
    @Test
    fun noKeptSecretIsThePlainAddress() {
        val k = StrictStores()
        val restored = "5c".repeat(32)
        assertEquals("no c kept for the card", RotatingTag.Route.Plain, route(k, restored, listOf(card)))
        assertTrue(CardSecrets.forTag(k::store, listOf(card), 32).unsure)
        assertEquals("a phone with no cards: somebody else's", RotatingTag.Route.Other, route(k, restored, emptyList()))
        k.items[card] = "not a list"
        assertEquals("a list that does not read", RotatingTag.Route.Plain, route(k, restored, listOf(card)))
        keepFor(k, card, listOf(c1))
        k.broken.add(card)
        assertEquals("a store that does not answer", RotatingTag.Route.Plain, route(k, restored, listOf(card)))
        k.broken.clear()
        assertEquals(RotatingTag.Route.Other, route(k, restored, listOf(card)))
    }
}
