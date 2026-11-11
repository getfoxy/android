package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.Route
import io.islandbitcoin.foxy.network.RouteAnswer
import io.islandbitcoin.foxy.network.RouteRequest
import io.islandbitcoin.foxy.tor.Snapshot
import io.islandbitcoin.foxy.tor.TorReturn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge's half of Build 26's return (FoxyBridge.swift `handleTorRebuild`,
 * `handleMintRequest`): `torRebuild` hands Tor the page's count as iOS reads it
 * and whether money is out, and answers Tor's words; a mint request to an
 * .onion refused only because Tor is not up yet waits for Tor on its way
 * (TorReturn.onionWhenTorIsBack), and only then.
 */
class TorRebuildTest {
    private val host = FakeHost()
    private val prompts = PromptQueue(PromptQueueTest.Screen().show)
    private val asked = mutableListOf<Pair<Int, Boolean>>()
    private var words = "counted"
    private var tor = false
    private var coming = false
    private val waits = mutableListOf<Pair<Long, () -> Unit>>()
    private val sent = mutableListOf<Pair<RouteRequest, (RouteAnswer) -> Unit>>()
    private val env = NetEnvironment(
        torRunning = { tor },
        bridged = { false },
        snapshot = { Snapshot.noTor() },
        restartTor = {},
        unprotected = { false },
        setUnprotected = {},
        available = { tor },
        approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts).also { it.carryOver(listOf(ONION)) },
        prompts = prompts,
        send = { r, _, d ->
            sent.add(r to d)
            val cancel: () -> Unit = {}
            cancel
        },
        after = { _, _ -> },
        silentAskings = { count, moneyOut, done ->
            asked.add(count to moneyOut)
            done(words)
        },
        torComing = { coming },
        whenTorUp = { ms, then -> waits.add(ms to then) },
    )
    private val replies = mutableListOf<Triple<String, String?, String?>>()
    private val net = NetBridge(env, host) { id, text, error -> replies.add(Triple(id, text, error)) }

    private fun rebuild(id: String, json: String) = net.handle("torRebuild", id, io.islandbitcoin.foxy.TestSupport.body(json))

    companion object {
        const val ONION = "explorerzydxu5ecjrkwceayqybizmpjjznk5izmitf2modhcusuqlid.onion"
    }

    @Test
    fun theCountIsAWholeNumberClampedAndTorsWordsAreTheAnswer() {
        for ((given, want) in listOf("3" to 3, "0" to 0, "1000" to 1000, "5000" to 1000, "-2" to 0, "3.5" to 0, "\"3\"" to 0, "true" to 0, "null" to 0)) {
            rebuild("r", """{"silent":$given}""")
            assertEquals(given, want, asked.last().first)
        }
        rebuild("none", "{}")
        assertEquals(0, asked.last().first)
        assertTrue(replies.all { it == Triple(it.first, "counted", null) })
        words = "rebuilding"
        replies.clear()
        rebuild("go", """{"silent":3}""")
        assertEquals(listOf(Triple("go", "rebuilding", null)), replies)
    }

    @Test
    fun aSwapOutIsMoneyInFlightForTheSecondStage() {
        rebuild("a", """{"silent":3}""")
        assertEquals(false, asked.last().second)
        net.moneyInFlight.add("swap-1")
        rebuild("b", """{"silent":4}""")
        assertEquals(true, asked.last().second)
    }

    @Test
    fun withNoTorItIsTheAnswerOfNoControlLink() {
        val bare = NetBridge(NetEnvironment.noRoute(), host) { id, text, error -> replies.add(Triple(id, text, error)) }
        bare.handle("torRebuild", "n", mapOf("silent" to 3.0))
        assertEquals(listOf(Triple("n", "no control link", null)), replies)
    }

    @Test
    fun anOnionAskedForWhileTorIsOnItsWayWaitsTenSecondsForIt() {
        coming = true
        net.handle("mintRequest", "m", mapOf("url" to "http://$ONION/api/blocks/tip/hash"))
        assertTrue("not answered while it waits", replies.isEmpty())
        assertEquals(TorReturn.ONION_WAITS_FOR_TOR_MS, waits.single().first)
        // Tor came up: checked once more, and sent
        tor = true
        waits.single().second()
        assertEquals(1, sent.size)
        assertEquals(ONION, sent[0].first.url.host)
    }

    @Test
    fun anOnionWhoseTorDidNotComeIsRefusedAfterItsWait() {
        coming = true
        net.handle("mintRequest", "m", mapOf("url" to "http://$ONION/api/blocks/tip/hash"))
        waits.single().second()
        assertEquals(listOf(Triple("m", null, Route.ONION_NEEDS_TOR)), replies)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun withTorNotOnItsWayOrAnotherRefusalNothingWaits() {
        net.handle("mintRequest", "a", mapOf("url" to "http://$ONION/api/blocks/tip/hash"))
        coming = true
        net.handle("mintRequest", "b", mapOf("url" to "https://192.168.1.1/v1/keys"))
        net.handle("mintRequest", "c", mapOf("url" to "https://mint.minibits.cash/v1/keys"))
        assertTrue(waits.isEmpty())
        assertEquals(
            listOf(Triple("a", null, Route.ONION_NEEDS_TOR), Triple("b", null, Route.NOT_A_MINT), Triple("c", null, Route.REFUSAL)),
            replies,
        )
    }
}
