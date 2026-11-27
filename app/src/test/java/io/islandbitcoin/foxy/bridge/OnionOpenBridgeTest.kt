package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.network.OnionPost
import io.islandbitcoin.foxy.webstore.StoreGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * `onionOpen` and `onionDrop`, and `onionPost`'s `warm`, as FoxyBridge+Delivery.swift answers them (iOS a09bf299,
 * THREAT-MODEL §1): the way to a request's onion opened ahead of its payment by a name the page picks (8 to 64 hex
 * characters), on a fresh circuit, two at most (the oldest let go first), each let go after its life, all of them as Foxy
 * leaves the foreground, and handed to the payment by that name once. On the delivery bridge, with stand-in ways (and
 * FoxyBridge's table for the two names); OnionWarmTest holds the connection itself.
 */
class OnionOpenBridgeTest {
    /** A way opened ahead, as the bridge holds one: what it was asked, and whether it was let go. */
    private class StubWay(val url: String, val circuit: String, override val openedAtMs: Long) : OnionPost.Ahead {
        val drops = mutableListOf<String>()
        override val ended: Boolean get() = drops.isNotEmpty()
        override fun drop(why: String) {
            drops.add(why)
        }
    }

    private class NoAddress(override var note: String) : io.islandbitcoin.foxy.network.Inbox {
        override val url: String? = null
        override val isOpen = false
        override fun open(done: (String?) -> Unit) = done(null)
        override fun close() {}
    }

    private val ways = mutableListOf<StubWay>()
    private val told = mutableListOf<(OnionPost.Failure?) -> Unit>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    /** Each post: (url, circuit, the way it was handed, or null). */
    private val posts = mutableListOf<Triple<String, String, StubWay?>>()
    private var clock = 1_000L

    private val env = DeliveryEnvironment(
        torRunning = { true },
        // the spare Foxy warms on its way back: an inbox that never opens
        newInbox = { note, _ -> NoAddress(note) },
        post = { url, _, circuit, _, done ->
            posts.add(Triple(url, circuit, null))
            done(OnionPost.Result.Done(200, "{}"))
        },
        after = { ms, r -> timers.add(ms to r) },
        open = { url, circuit, opened ->
            told.add(opened)
            StubWay(url, circuit, clock++).also { ways.add(it) }
        },
        postOn = { url, _, circuit, _, warm, done ->
            posts.add(Triple(url, circuit, warm as StubWay))
            done(OnionPost.Result.Done(200, "{}"))
        },
    )

    private val host = FakeHost()
    private val dir = TestSupport.tempDir("onion-open")
    private val seeds = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val bridge = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false, deliveryEnvironment = env)
    private val said = mutableListOf<Triple<String?, String?, String?>>()
    private val delivery = DeliveryBridge(env, host, { id, text, error -> said.add(Triple(id, text, error)) }, InboxAnswers(host) { _, _, _ -> })

    private val url = "http://" + "a".repeat(55) + "d.onion/" + "0123456789abcdef".repeat(2)
    private val payment = """{"proofs":[{"C":"02${"b".repeat(64)}","amount":1,"id":"00ad268c4d1f5826","secret":"${"a".repeat(64)}"}]}"""

    @Suppress("UNCHECKED_CAST")
    private fun send(json: String) {
        val m = Json.parse(json) as Map<String, Any?>
        delivery.handle(m["action"] as String, m["id"] as String, m)
    }

    private fun reply(id: String) = said.last { it.first == id }

    private fun pageReply(id: String): Triple<String?, String?, String?> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }.last { it.first == id }

    private fun open(id: String, name: String, to: String = url) = send("""{"action":"onionOpen","id":"$id","url":"$to","warm":"$name"}""")

    private fun pay(id: String, warm: String? = null) {
        val w = if (warm == null) "" else ""","warm":"$warm""""
        send("""{"action":"onionPost","id":"$id","url":"$url","body":${Json.quote(payment)},"timeout":30000$w}""")
    }

    @Test
    fun theTwoActionsAreTheDeliveryBridgesAndGatedAsOnIos() {
        assertTrue(DeliveryBridge.ACTIONS.containsAll(setOf("onionOpen", "onionDrop")))
        assertTrue("onionOpen" in bridge.handlers && "onionDrop" in bridge.handlers)
        // StoreGate.swift frees neither: each waits for the writes before it, as onionPost does
        assertFalse(StoreGate.isFree("onionOpen"))
        assertFalse(StoreGate.isFree("onionDrop"))
    }

    @Test
    fun anOpenIsAnsweredConnectedOrWithWhyNot() {
        open("o1", "00112233aabbccdd")
        assertEquals(1, ways.size)
        assertEquals(url, ways[0].url)
        assertTrue("a fresh circuit of its own", Regex("^[0-9a-f]{32}$").matches(ways[0].circuit))
        told[0](null)
        assertEquals(Triple("o1", "connected", null), reply("o1"))
        open("o2", "00112233aabbccde")
        assertTrue("each way on a circuit of its own", ways[0].circuit != ways[1].circuit)
        told[1](OnionPost.Failure.Unreachable(0xF0))
        assertEquals(Triple("o2", null, OnionPost.Failure.Unreachable(0xF0).text), reply("o2"))
    }

    @Test
    fun aWayHasANameOf8To64LowerCaseHexAndAnAddressOfAt512Characters() {
        for ((n, name) in listOf("", "0011223", "a".repeat(65), "00112233AABBCCDD", "0011223g", "00112233 ").withIndex()) {
            open("n$n", name)
            assertEquals(name, Triple("n$n", null, DeliveryBridge.NO_WAY_NAME), reply("n$n"))
        }
        send("""{"action":"onionOpen","id":"n9","url":"$url"}""")
        assertEquals(Triple("n9", null, DeliveryBridge.NO_WAY_NAME), reply("n9"))
        send("""{"action":"onionOpen","id":"u1","warm":"00112233"}""")
        assertEquals(Triple("u1", null, OnionPost.Failure.NotOnion.text), reply("u1"))
        open("u2", "00112233", to = url + "a".repeat(513 - url.length))
        assertEquals(Triple("u2", null, OnionPost.Failure.NotOnion.text), reply("u2"))
        assertEquals("nothing was opened for any of them", 0, ways.size)
        open("ok8", "00112233")
        open("ok64", "f".repeat(64))
        assertEquals(2, ways.size)
    }

    @Test
    fun twoAtMostTheOldestLetGoFirstAndANameOpenedAgainLetsTheFirstGo() {
        open("a", "aaaaaaaa")
        open("b", "bbbbbbbb")
        open("c", "cccccccc")
        assertEquals("the oldest is let go for the third", listOf("too many opened ahead"), ways[0].drops)
        assertTrue(ways[1].drops.isEmpty() && ways[2].drops.isEmpty())
        assertEquals(setOf("bbbbbbbb", "cccccccc"), delivery.waysAhead.keys)
        open("c2", "cccccccc")
        assertEquals(listOf("opened again under its name"), ways[2].drops)
        assertEquals(setOf("bbbbbbbb", "cccccccc"), delivery.waysAhead.keys)
        assertTrue("the other is kept", ways[1].drops.isEmpty())
    }

    @Test
    fun thePaymentIsHandedItsWayOnceByName() {
        open("o", "0011223344556677")
        pay("p1", warm = "0011223344556677")
        assertEquals(Triple("p1", "200\n{}", null), reply("p1"))
        assertEquals(ways[0], posts.single().third)
        // handed over once: a second payment by that name goes as ever, on a stream of its own
        pay("p2", warm = "0011223344556677")
        assertEquals(null, posts[1].third)
        // and a name nothing was opened under
        pay("p3", warm = "ffffffffffffffff")
        assertEquals(null, posts[2].third)
        assertTrue(delivery.waysAhead.isEmpty())
    }

    @Test
    fun aPaymentRefusedBeforeItGoesLeavesItsWayToBeLetGo() {
        open("o", "0011223344556677")
        send("""{"action":"onionPost","id":"p","url":"$url","body":"{}","warm":"0011223344556677"}""")
        assertEquals(Triple("p", null, DeliveryRules.NOT_A_PAYMENT), reply("p"))
        assertTrue(posts.isEmpty())
        // the page lets it go (onionCool), with nothing sent
        send("""{"action":"onionDrop","id":"d","warm":"0011223344556677"}""")
        assertEquals(Triple("d", "ok", null), reply("d"))
        assertEquals(listOf("the payment did not come to it"), ways[0].drops)
        // a drop of a name nothing holds is answered the same
        send("""{"action":"onionDrop","id":"d2","warm":"0011223344556677"}""")
        assertEquals(Triple("d2", "ok", null), reply("d2"))
        send("""{"action":"onionDrop","id":"d3"}""")
        assertEquals(Triple("d3", "ok", null), reply("d3"))
        assertEquals(1, ways[0].drops.size)
    }

    @Test
    fun aWayNoPaymentCameForIsLetGoAfterItsLife() {
        open("o", "0011223344556677")
        open("q", "8899aabbccddeeff")
        pay("p", warm = "8899aabbccddeeff")
        assertEquals(listOf(OnionPost.WARM_LIFE_MS + 5_000, OnionPost.WARM_LIFE_MS + 5_000), timers.map { it.first })
        timers.forEach { it.second() }
        assertEquals(listOf("no payment came for it"), ways[0].drops)
        assertTrue("one handed to its payment is not let go by the bridge", ways[1].drops.isEmpty())
        assertTrue(delivery.waysAhead.isEmpty())
        // and an entry opened again under the same name is not the old one's clock's to end
        open("o2", "0011223344556677")
        timers.clear()
        open("o3", "0011223344556677")
        assertEquals(listOf("opened again under its name"), ways[2].drops)
        assertTrue(ways[3].drops.isEmpty())
    }

    @Test
    fun puttingFoxyAwayLetsEveryWayGoAndOpensNoneUntilItIsBack() {
        open("a", "aaaaaaaa")
        open("b", "bbbbbbbb")
        delivery.closeForBackground()
        assertEquals(listOf("Foxy is leaving the foreground"), ways[0].drops)
        assertEquals(listOf("Foxy is leaving the foreground"), ways[1].drops)
        assertTrue(delivery.waysAhead.isEmpty())
        open("c", "cccccccc")
        assertEquals(Triple("c", null, OnionPost.Failure.NoTor.text), reply("c"))
        assertEquals("nothing opened while away", 2, ways.size)
        delivery.cameBack()
        open("d", "dddddddd")
        assertEquals(3, ways.size)
    }

    @Test
    fun withNothingWiredNoWayIsOpenedAndThePaymentGoesAsEver() {
        val plain = FoxyBridge(host, { seeds }, Executor { it.run() }, isDebug = false)
        host.evaluated.clear()
        plain.onMessage("""{"action":"onionOpen","id":"x","url":"$url","warm":"00112233"}""", true, FoxyBridge.ORIGIN)
        assertEquals(Triple("x", null, OnionPost.Failure.NoTor.text), pageReply("x"))
        // and through the page's own door on a host that has the ways: the same answer the delivery bridge gives
        host.evaluated.clear()
        bridge.onMessage("""{"action":"onionOpen","id":"y","url":"$url","warm":"00112233"}""", true, FoxyBridge.ORIGIN)
        told.last()(null)
        assertEquals(Triple("y", "connected", null), pageReply("y"))
        bridge.onMessage("""{"action":"onionDrop","id":"z","warm":"00112233"}""", true, FoxyBridge.ORIGIN)
        assertEquals(Triple("z", "ok", null), pageReply("z"))
        assertEquals(listOf("the payment did not come to it"), ways.last().drops)
    }
}
