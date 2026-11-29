package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.nostr.FakeRelays
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * A card's box being looked in (`cardMailLook`) ends with the page that asked: [FoxyBridge.pageGone] closes it as
 * [FoxyBridge.letGo] does (review 2026-11-20 (c)). Left open, a reloaded page's look and the gone page's both held a
 * relay, and the gone page's answer was owed to no one.
 */
class CardMailPageGoneTest {
    private val host = FakeHost()
    private val relays = FakeRelays()
    private val dir = TestSupport.tempDir("card-mail-page-gone")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val delivery = DeliveryEnvironment.none(after = relays.after).let {
        DeliveryEnvironment(torRunning = it.torRunning, newInbox = it.newInbox, post = it.post, after = relays.after, relays = relays.connect)
    }
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, deliveryEnvironment = delivery)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun thePageGoingClosesACardsBox() {
        val since = System.currentTimeMillis() / 1000 - 3600
        bridge.onMessage("""{"action":"cardMailLook","id":"m1","asks":[{"secrets":["${"11".repeat(32)}"],"since":$since}]}""", true, FoxyBridge.ORIGIN)
        assertEquals("a relay is asked", 1, relays.sockets.size)
        bridge.pageGone()
        assertTrue("and closed with the page", relays.sockets.all { it.closed })
    }
}
