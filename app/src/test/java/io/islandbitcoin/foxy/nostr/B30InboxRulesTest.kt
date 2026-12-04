package io.islandbitcoin.foxy.nostr

import io.islandbitcoin.foxy.bridge.CardMailBridge
import io.islandbitcoin.foxy.bridge.CashuIdBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * iOS Build 30's inbox rules with no relay behind them (B4ConnNostrTests, NostrInboxTests at ab276d8b): the Ecash ID's
 * `skip`, the relays its day inbox listens on, and a card's two kinds of box kept apart.
 */
class B30InboxRulesTest {
    private val a = "ab".repeat(32)
    private val b = "CD".repeat(32)

    @Test
    fun skipTakesOnlyWrapIdsLowercasedAndAtMostItsCap() {
        assertEquals(setOf(a, b.lowercase()), CashuIdBridge.skipIds(listOf(a, b, a, "xyz", 7, null, "ab".repeat(31), "gg".repeat(32))))
        assertEquals(emptySet<String>(), CashuIdBridge.skipIds("not a list"))
        assertEquals(emptySet<String>(), CashuIdBridge.skipIds(null))
        val many = (0 until 2_000).map { "%064x".format(it) }
        assertEquals(CashuIdBridge.MOST_SKIP, CashuIdBridge.skipIds(many).size)
    }

    @Test
    fun theDayInboxNeverListensOnDamusButEveryOtherInboxDoes() {
        assertTrue("wss://relay.damus.io" in NostrInbox.RELAYS)
        assertTrue(NostrInbox.LISTEN_RELAYS.none { it.contains("damus") })
        assertEquals(NostrInbox.RELAYS.size - 1, NostrInbox.LISTEN_RELAYS.size)
    }

    @Test
    fun aLookKeepsApartFromTheOtherKindOfBoxsRelaysForTenMinutes() {
        var record = CardMailBridge.noted("hand", setOf("relay.primal.net"), emptyMap(), now = 1_000)
        assertEquals(setOf("relay.primal.net"), CardMailBridge.avoid("zero", record, now = 1_100))
        assertEquals("its own kind is not kept apart from", emptySet<String>(), CardMailBridge.avoid("hand", record, now = 1_100))
        assertEquals("a look that names no box keeps apart from nothing", emptySet<String>(), CardMailBridge.avoid(null, record, now = 1_100))
        assertEquals("ten minutes on, nothing", emptySet<String>(), CardMailBridge.avoid("zero", record, now = 1_000 + CardMailBridge.APART_FOR_S))
        // added to its own kind's within the ten minutes, in their place after
        record = CardMailBridge.noted("hand", setOf("relay.damus.io"), record, now = 1_200)
        assertEquals(setOf("relay.primal.net", "relay.damus.io"), record.getValue("hand").hosts)
        record = CardMailBridge.noted("hand", setOf("relay.minibits.cash"), record, now = 1_200 + CardMailBridge.APART_FOR_S)
        assertEquals(setOf("relay.minibits.cash"), record.getValue("hand").hosts)
        assertEquals("no relay tried: nothing noted", record, CardMailBridge.noted("zero", emptySet(), record, now = 5_000))
    }

    @Test
    fun theAvoidedRelaysGoLastWhateverTheShuffle() {
        val urls = listOf("wss://relay.damus.io", "wss://relay.primal.net", "wss://relay.minibits.cash")
        repeat(50) { seed ->
            val order = IdInbox.ordered(urls, setOf("relay.primal.net"), Random(seed.toLong()))
            assertEquals(urls.toSet(), order.toSet())
            assertEquals("wss://relay.primal.net", order.last())
        }
        assertEquals("relay.damus.io", IdInbox.relayKey("wss://Relay.Damus.IO./"))
    }
}
