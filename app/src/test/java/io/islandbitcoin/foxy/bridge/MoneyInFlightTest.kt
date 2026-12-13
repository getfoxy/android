package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.tor.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * S21 with money: a melt POST out when Foxy is put away is waited for (up to
 * 20 s), and once it is answered the rule lets Foxy leave and the door shuts.
 * The bridge's count is what PutAway hands Route.leaving.
 */
class MoneyInFlightTest {
    private val answers = mutableListOf<(RouteAnswer) -> Unit>()
    private val prompts = PromptQueue { _, _ -> null }
    private val net = NetEnvironment(
        torRunning = { true }, bridged = { false }, snapshot = { Snapshot.noTor() }, restartTor = {},
        unprotected = { false }, setUnprotected = {}, available = { true },
        approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts), prompts = prompts,
        send = { _, _, done -> answers.add(done); {} },
        after = { _, r -> r() },
    )
    private val dir = TestSupport.tempDir("money")
    private val host = FakeHost()
    private val bridge = FoxyBridge(host, {
        SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { null }, generate = { "" },
            migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
        )
    }, Executor { it.run() }, false, net)

    private fun ask(id: String, path: String, method: String = "POST") = bridge.onMessage(
        """{"action":"mintRequest","id":"$id","url":"https://testnut.cashu.space$path","method":"$method","body":"{}"}""", true, FoxyBridge.ORIGIN,
    )

    @Test
    fun putAwayWaitsForAMeltAndThenLeaves() {
        ask("melt", "/v1/melt/bolt11")
        ask("quote", "/v1/melt/quote/bolt11")
        ask("keys", "/v1/keys", "GET")
        assertEquals("only the melt is money", 1, bridge.moneyInFlight)
        val money = bridge.moneyInFlight
        assertEquals(Route.Leaving.Wait, Route.leaving(money, false, 3, 400, 0))
        assertEquals(Route.Leaving.Wait, Route.leaving(money, false, 3, 19_000, 9_000))
        assertEquals("after 20 s whatever is out is left", Route.Leaving.Leave(0), Route.leaving(money, false, 3, 20_100, 0))
        // the melt is answered: no money out, and nothing else out either
        answers[0](RouteAnswer.Failed(java.io.IOException("x"), false, 0))
        assertEquals(0, bridge.moneyInFlight)
        assertEquals(Route.Leaving.Leave(500), Route.leaving(bridge.moneyInFlight, false, 0, 1_000, 0))
    }

    @Test
    fun everyKindOfMoneyIsCountedAndAnsweredOnce() {
        for ((i, p) in listOf("/v1/swap", "/v1/restore", "/v1/mint/bolt11", "/v1/melt/bolt11").withIndex()) ask("m$i", p)
        assertEquals(4, bridge.moneyInFlight)
        answers.forEach { it(RouteAnswer.TooLarge) }
        assertEquals(0, bridge.moneyInFlight)
    }

    /**
     * Audit 2026-11-23: an onion post, a Nostr DM or an https post carries a payment to another wallet.
     * Not counted, PutAway parked Tor 0.4 to 0.9 s after Foxy was put away, under the payment. Each is
     * money in flight until it is answered, whatever the answer.
     */
    @Test
    fun aPaymentSentToAnotherWalletIsMoneyInFlightUntilAnswered() {
        net.approvals.carryOver(listOf("shop.example.com"))
        bridge.onMessage("""{"action":"httpsPost","id":"pay","url":"https://shop.example.com/pay","body":"{\"proofs\":[]}"}""", true, FoxyBridge.ORIGIN)
        assertEquals("the post is out: money in flight", 1, bridge.moneyInFlight)
        assertEquals(Route.Leaving.Wait, Route.leaving(bridge.moneyInFlight, false, 1, 900, 0))
        answers.single()(RouteAnswer.Failed(java.io.IOException("x"), false, 0))
        assertEquals(0, bridge.moneyInFlight)
        // the onion post and the Nostr DM: counted the same way (a refused body is answered at once, and so let go)
        for (action in FoxyBridge.MONEY_DELIVERIES) {
            bridge.onMessage("""{"action":"$action","id":"d-$action"}""", true, FoxyBridge.ORIGIN)
            assertEquals("$action: answered, no longer in flight", 0, bridge.moneyInFlight)
        }
        // and a printed-code note (iOS Build 31 counts it out over Tor until answered)
        assertEquals(setOf("onionPost", "nostrSend", "httpsPost", "qrNotePost"), FoxyBridge.MONEY_DELIVERIES)
        val src = java.io.File("src/main/java/io/islandbitcoin/foxy/bridge/FoxyBridge.kt").readText()
        val run = src.substringAfter("is Dispatch.Run -> {").substringBefore("handlers.getValue(d.action)")
        assertTrue("counted as the handler runs, past the store's gate", "net.moneyInFlight.add(d.id)" in run.substringAfter("val run = {"))
    }

    /** Review of 2026-11-23: a delivery whose page went before it was answered is not counted for good. */
    @Test
    fun aDeliveryOfAPageThatWentIsNoLongerCounted() {
        net.approvals.carryOver(listOf("shop.example.com"))
        bridge.onMessage("""{"action":"httpsPost","id":"pay","url":"https://shop.example.com/pay","body":"{\"proofs\":[]}"}""", true, FoxyBridge.ORIGIN)
        bridge.onMessage("""{"action":"mintRequest","id":"melt","url":"https://testnut.cashu.space/v1/melt/bolt11","method":"POST","body":"{}"}""", true, FoxyBridge.ORIGIN)
        assertEquals(2, bridge.moneyInFlight)
        bridge.pageGone()
        assertEquals("the delivery goes with its page; the melt is the mint's, still out", 1, bridge.moneyInFlight)
    }

    /**
     * Outside audit #3 AND-H6: an answer is money in flight until it is on its way to the page, on the main thread (inside
     * host.post): removed before, a put-away or a SOMETHING NEW run reading the count on the main thread meanwhile parked Tor
     * with the answer not yet in the page.
     */
    @Test
    fun anAnswerIsMoneyInFlightUntilItIsOnItsWayToThePage() {
        ask("melt", "/v1/melt/bolt11")
        assertEquals(1, bridge.moneyInFlight)
        host.holdPosts = true
        answers[0](RouteAnswer.Failed(java.io.IOException("x"), false, 0))
        assertEquals("answered, but not yet handed to the page: still out", 1, bridge.moneyInFlight)
        host.holdPosts = false
        host.runPosts()
        assertEquals(0, bridge.moneyInFlight)
        assertTrue(host.evaluated.any { it.contains("melt") })
    }
}
