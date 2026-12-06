package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.FoxyServices
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.keychain.TextStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `cardViewKey` (iOS Foxy/Keychain/CardViewKeys.swift and FoxyBridge+QrBox.swift at ab276d8b, QrBoxTests): a 3.3 card's
 * viewing key kept, read and wiped beside its card, every request held to its shape, and every key wiped with the seed.
 */
class CardViewKeysTest {
    private val card = "02" + "ab".repeat(32)
    private val other = "03" + "cd".repeat(32)
    private val big = "11".repeat(32)
    private val small = "22".repeat(32)
    private val dir = TestSupport.tempDir("card-view-keys")

    @After
    fun down() {
        dir.deleteRecursively()
    }

    private fun keys(store: Pair<(String) -> TextStore, (String) -> Boolean> = CardViewKeys.memory()): Pair<CardViewKeys, MutableList<Triple<String, String?, String?>>> {
        val answers = mutableListOf<Triple<String, String?, String?>>()
        return CardViewKeys(store.first, store.second, Executor { it.run() }) { id, text, error -> answers.add(Triple(id, text, error)) } to answers
    }

    @Test
    fun keepReadAndWipeOneCard() {
        val (k, _) = keys()
        assertEquals("{}" to null, k.reply(mapOf("op" to "read", "key" to card)))
        assertEquals("{\"kept\":true}" to null, k.reply(mapOf("op" to "keep", "key" to card, "V" to big, "v" to small)))
        assertEquals("{\"V\":\"$big\",\"v\":\"$small\"}" to null, k.reply(mapOf("op" to "read", "key" to card)))
        assertEquals("another card has none", "{}" to null, k.reply(mapOf("op" to "read", "key" to other)))
        // one v a card: a newer one replaces it
        val newer = "33".repeat(32)
        k.reply(mapOf("op" to "keep", "key" to card, "V" to big, "v" to newer))
        assertEquals("{\"V\":\"$big\",\"v\":\"$newer\"}" to null, k.reply(mapOf("op" to "read", "key" to card)))
        assertEquals("{\"wiped\":true}" to null, k.reply(mapOf("op" to "wipe", "key" to card)))
        assertEquals("{}" to null, k.reply(mapOf("op" to "read", "key" to card)))
        assertEquals("a wipe of nothing is a wipe", "{\"wiped\":true}" to null, k.reply(mapOf("op" to "wipe", "key" to card)))
    }

    @Test
    fun everyRequestIsHeldToItsShape() {
        val (k, _) = keys()
        val bad = listOf(
            mapOf("op" to "read"),
            mapOf("op" to "read", "key" to "04" + "ab".repeat(32)),
            mapOf("op" to "read", "key" to card.uppercase()),
            mapOf("op" to "read", "key" to card.dropLast(2)),
            mapOf("op" to "look", "key" to card),
            mapOf("key" to card),
            mapOf("op" to "keep", "key" to card, "V" to big),
            mapOf("op" to "keep", "key" to card, "v" to small),
            mapOf("op" to "keep", "key" to card, "V" to big, "v" to "00".repeat(32)),
            mapOf("op" to "keep", "key" to card, "V" to "ab".repeat(32).uppercase(), "v" to small),
            mapOf("op" to "keep", "key" to card, "V" to big + "00", "v" to small),
            mapOf("op" to "keep", "key" to card, "V" to big, "v" to 7),
        )
        for (body in bad) assertEquals(body.toString(), null to CardViewKeys.BAD_REQUEST, k.reply(body))
        assertEquals("nothing kept by any of them", "{}" to null, k.reply(mapOf("op" to "read", "key" to card)))
    }

    @Test
    fun aStoreThatFailsIsSaidSoAndWhatDoesNotReadIsNothingKept() {
        val failing = TextStore.Memory(failRead = true, failWrite = true)
        val (k, _) = keys(Pair({ _: String -> failing }, { _: String -> false }))
        assertEquals(null to "the keychain did not keep it", k.reply(mapOf("op" to "keep", "key" to card, "V" to big, "v" to small)))
        assertEquals(null to "the keychain did not answer", k.reply(mapOf("op" to "read", "key" to card)))
        assertEquals(null to "the keychain did not wipe it", k.reply(mapOf("op" to "wipe", "key" to card)))
        val odd = TextStore.Memory("{\"V\":\"x\"}")
        val (k2, _) = keys(Pair({ _: String -> odd }, { _: String -> true }))
        assertEquals("{}" to null, k2.reply(mapOf("op" to "read", "key" to card)))
        assertNull(CardViewKeys.decode("not json"))
    }

    /** Through the bridge, as the page asks it (nativeJson 'cardViewKey'), on the card secrets' thread. */
    @Test
    fun theBridgeServesIt() {
        val host = FakeHost()
        val seeds = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { null }, generate = { "" },
            migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        )
        val bridge = FoxyBridge(host, { seeds }, Executor { it.run() }, false)
        bridge.onMessage("""{"action":"cardViewKey","id":"k1","op":"keep","key":"$card","V":"$big","v":"$small"}""", true, FoxyBridge.ORIGIN)
        bridge.onMessage("""{"action":"cardViewKey","id":"k2","op":"read","key":"$card"}""", true, FoxyBridge.ORIGIN)
        val replies = host.evaluated.filter { it.contains("._scanResult(") }
        assertTrue(replies[0], replies[0].contains("\"k1\"") && replies[0].contains("kept"))
        assertTrue(replies[1], replies[1].contains("\"k2\"") && replies[1].contains(small))
        assertTrue(CardViewKeys.ACTION in FoxyBridge.P3_ACTIONS)
    }

    /** A seed made, replaced or deleted takes every card's viewing key with it, and nothing else in the folder. */
    @Test
    fun theSeedChangeWipesEveryViewingKeyFileAndNothingElse() {
        val keep = listOf("foxy-card-secret-$card.bin", "foxy-counters.json", "foxy-card-view-notes.txt")
        val gone = listOf("foxy-card-view-$card.bin", "foxy-card-view-$other.bin")
        for (name in keep + gone) dir.resolve(name).writeText("x")
        assertEquals(2, FoxyServices.wipeCardViewFiles(dir))
        for (name in gone) assertFalse(name, dir.resolve(name).exists())
        for (name in keep) assertTrue(name, dir.resolve(name).exists())
        assertEquals(0, FoxyServices.wipeCardViewFiles(dir))
    }
}
