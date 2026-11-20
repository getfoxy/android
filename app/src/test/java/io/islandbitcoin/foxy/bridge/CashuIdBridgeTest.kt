package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CashuID
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.nostr.NostrInbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * The Ecash ID through the bridge's own `onMessage` (FoxyBridge+CashuID.swift and
 * NativeSeedBridge.swift's ID actions): the public half and the signatures on the
 * seed executor, the inbox on every ID the page names at one relay, a delivery
 * pushed as `_cashuIdArrived(body, index)` and each ID heard as `_cashuIdHeard`,
 * the ANY WALLET keys asked later at every relay and handed back as
 * `_cashuIdAnyHeard`, the recovery key's copies as `_cashuIdCopy`, and every
 * inbox ended by `cashuIdInboxClose` and by Foxy being put away. No key reaches
 * the page or the log.
 */
@Suppress("UNCHECKED_CAST")
class CashuIdBridgeTest {
    private val phone = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    private val vectors = TestSupport.fixture("cashu-id-vectors.json") as Map<String, Any?>
    private val several = vectors["several"] as List<Map<String, Any?>>
    private val foxy = vectors["foxy"] as Map<String, Any?>
    private val host = FakeHost()
    private val relays = FakeRelays()
    private var seed: String? = phone
    private val dir = TestSupport.tempDir("cashu-id-bridge")
    private val env = SeedEnvironment(
        savedSeed = { seed?.let { SeedVault.SecretsSeed.Found(NUT13.seed(it)) } ?: SeedVault.SecretsSeed.Absent },
        seedPresent = { seed != null },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    private val delivery = DeliveryEnvironment.none(after = relays.after).let {
        DeliveryEnvironment(torRunning = it.torRunning, newInbox = it.newInbox, post = it.post, after = relays.after, relays = relays.connect)
    }
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, deliveryEnvironment = delivery)
    private val today = (System.currentTimeMillis() / 1000 / 86_400).toInt()

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    private fun reply(id: String) = replies().single { it.first == id }
    private fun pushes(name: String) = host.evaluated.filter { it.contains("FoxyWallet.$name(") }

    private fun eoseAll(place: Int, from: Int = 0) {
        for (line in relays.sockets[place].sent.drop(from)) {
            val parsed = Json.parse(line) as List<Any?>
            if (parsed[0] == "REQ") relays.sockets[place].listener.text("[\"EOSE\",\"${parsed[1]}\"]")
        }
    }

    @Test
    fun theKeysAndSignaturesAreServedFromTheSeedExecutor() {
        send("""{"action":"cashuIdPublic","id":"a"}""")
        send("""{"action":"cashuIdPublic","id":"b","index":7}""")
        send("""{"action":"cashuIdPublic","id":"c","index":2147483648}""")
        assertEquals(Triple("a", "{\"id\":\"${foxy["id"]}\",\"nostr\":\"${foxy["nostr"]}\",\"sig\":\"${foxy["bindSig"]}\",\"recovery\":\"${foxy["recovery"]}\"}", null), reply("a"))
        assertEquals(several[2]["id"], (Json.parse(reply("b").second!!) as Map<String, Any?>)["id"])
        assertEquals(Triple("c", null, "bad request"), reply("c"))
        send("""{"action":"cashuIdTag","id":"t","peer":"${foxy["peer"]}","e":"${foxy["E"]}"}""")
        assertEquals("{\"tag\":\"${foxy["tag"]}\"}", reply("t").second)
        send("""{"action":"cashuIdEphemeral","id":"e","to":"${foxy["peer"]}","index":7,"locktime":1900000000}""")
        assertEquals("{\"base\":\"${foxy["base"]}\"}", reply("e").second)
        val secret = "[\"P2PK\",{\"nonce\":\"00\",\"data\":\"${foxy["L"]}\",\"tags\":[]}]"
        send(TestSupport.write(mapOf("action" to "cashuIdSign", "id" to "s", "pieces" to listOf(mapOf("secret" to secret, "e" to foxy["E"])))))
        assertEquals(1, ((Json.parse(reply("s").second!!) as Map<String, Any?>)["sigs"] as List<*>).size)
        val bare = "[\"P2PK\",{\"nonce\":\"00\",\"data\":\"${foxy["id"]}\",\"tags\":[]}]"
        send(TestSupport.write(mapOf("action" to "cashuIdSignUnblinded", "id" to "u", "secrets" to listOf(bare))))
        assertEquals(1, ((Json.parse(reply("u").second!!) as Map<String, Any?>)["sigs"] as List<*>).size)
        send(TestSupport.write(mapOf("action" to "cashuIdSignUnblinded", "id" to "v", "secrets" to listOf(secret))))
        assertEquals(Triple("v", null, "That ecash is not locked to this Ecash ID."), reply("v"))
        seed = null
        send("""{"action":"cashuIdPublic","id":"n"}""")
        assertEquals(Triple("n", null, "no seed"), reply("n"))
        for (key in listOf(foxy["d"], foxy["pay"], foxy["recoverySecret"], foxy["k"])) {
            assertTrue(host.evaluated.none { it.contains(key as String) })
            assertTrue(FieldLog.lines().none { it.text.contains(key as String) })
        }
    }

    @Test
    fun theInboxListensOnEveryIdNamedAndPushesWhatArrives() {
        val ids = """[[0,$today],[7,${today - 4}]]"""
        send("""{"action":"cashuIdInboxOpen","id":"o","ids":$ids,"any":[]}""")
        assertEquals("one relay", 1, relays.sockets.size)
        assertTrue(replies().isEmpty())
        val relay = relays.sockets[0]
        relay.listener.opened()
        // the eleven REQs of the window for two IDs: today's group holds both, the one before holds ID 7's older days
        val reqs = relay.sent.map { Json.parse(it) as List<Any?> }
        assertEquals(12, reqs.size)
        assertTrue(reqs.all { ((it[2] as Map<String, Any?>)["#p"] as List<*>).size == 48 })
        // a payment to ID 7's day key, worked out from ID 7's string alone, reaches the page with its index
        val to = CashuID.dropKey(Bytes.fromHex(several[2]["nostr"] as String)!!, today.toLong(), 5)
        val wrap = NostrEvent.giftWrapped("{\"to\":\"seven\"}", to)
        relay.listener.text("[\"EVENT\",\"${reqs.last()[1]}\"," + NostrEvent.json(wrap) + "]")
        assertEquals(1, pushes("_cashuIdArrived").size)
        assertTrue(pushes("_cashuIdArrived")[0].endsWith("_cashuIdArrived(\"{\\\"to\\\":\\\"seven\\\"}\", 7)"))
        eoseAll(0)
        assertEquals(Triple("o", "1", null), reply("o"))
        // each ID handed back as heard today, once all its REQs ended
        val heard = pushes("_cashuIdHeard")
        assertEquals(heard.joinToString(), "0,7", heard.flatMap { Regex("\"([0-9,]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList() }
            .flatMap { it.split(",") }.sortedBy { it.toInt() }.joinToString(","))
        assertTrue(heard.all { it.contains("_cashuIdHeard($today, ") })
        // closed: the socket goes, and nothing more is heard
        send("""{"action":"cashuIdInboxClose","id":"x"}""")
        assertEquals(Triple("x", "ok", null), reply("x"))
        assertTrue(relay.closed)
        relay.listener.text("[\"EVENT\",\"${reqs.last()[1]}\"," + NostrEvent.json(NostrEvent.giftWrapped("{}", to)) + "]")
        assertEquals(1, pushes("_cashuIdArrived").size)
    }

    @Test
    fun aPageBeforeSeveralIdsAsksByDaysAndAnOpenIsAnsweredZeroWhenClosedFirst() {
        send("""{"action":"cashuIdInboxOpen","id":"o1","days":[$today, ${today - 1}],"any":[]}""")
        val first = relays.sockets[0]
        first.listener.opened()
        assertEquals(11, first.sent.size)
        // a second open closes the first, which is answered "0"
        send("""{"action":"cashuIdInboxOpen","id":"o2","days":[$today],"any":[]}""")
        assertEquals(Triple("o1", "0", null), reply("o1"))
        assertTrue(first.closed)
        val second = relays.sockets[1]
        second.listener.opened()
        // Foxy put away: every inbox ends, and the open waiting is answered "0"
        bridge.letGo()
        assertTrue(second.closed)
        assertEquals(Triple("o2", "0", null), reply("o2"))
        // and with no relay to be had, an open is "0"
        relays.refuse = true
        send("""{"action":"cashuIdInboxOpen","id":"o3","any":[]}""")
        assertEquals(Triple("o3", "0", null), reply("o3"))
    }

    @Test
    fun theAnyWalletKeysAreAskedLaterAtEveryRelayAndHandedBack() {
        send("""{"action":"cashuIdInboxOpen","id":"o","any":["8c0e1f22","00000001"]}""")
        relays.sockets[0].listener.opened()
        eoseAll(0)
        assertEquals("1", reply("o").second)
        assertEquals(1, relays.sockets.size)
        // the random few seconds pass: a REQ of its own at every relay
        val wait = relays.timers.single { it.first in 3_000L until IdInbox.RELAY_DEADLINE_MS }
        relays.timers.remove(wait)
        wait.second()
        assertEquals(1 + NostrInbox.RELAYS.size, relays.sockets.size)
        val any = relays.sockets.drop(1)
        any.forEach { it.listener.opened() }
        // the request's key, from ID 0's delivery key and its id alone, is among the 48 asked
        val key = NostrEvent.hex(CashuID.anyKey(Bytes.fromHex(foxy["nostr"] as String)!!, Bytes.fromHex("8c0e1f22")!!))
        assertTrue(any.all { s -> s.sent.single().contains(key) })
        assertTrue(pushes("_cashuIdAnyHeard").isEmpty())
        for (place in 1..NostrInbox.RELAYS.size) eoseAll(place)
        assertEquals(listOf("window.FoxyWallet && window.FoxyWallet._cashuIdAnyHeard && window.FoxyWallet._cashuIdAnyHeard(\"8c0e1f22,00000001\")"),
            pushes("_cashuIdAnyHeard"))
        send("""{"action":"cashuIdInboxClose","id":"x"}""")
        assertTrue(relays.sockets.all { it.closed })
    }

    @Test
    fun theCopiesAreReadOnTheRecoveryKey() {
        val now = System.currentTimeMillis() / 1000
        send("""{"action":"cashuIdCopiesOpen","id":"c","since":${now - 86_400}}""")
        assertEquals(NostrInbox.RELAYS.size, relays.sockets.size)
        val req = Json.parse(relays.sockets[0].sent.single()) as List<Any?>
        val filter = req[2] as Map<String, Any?>
        assertEquals(listOf(foxy["recovery"]), filter["#p"])
        assertEquals((now - 86_400).toDouble(), filter["since"])
        relays.sockets[0].listener.opened()
        assertEquals(Triple("c", "1", null), reply("c"))
        val wrap = NostrEvent.giftWrapped("{\"copy\":1}", Bytes.fromHex(foxy["recovery"] as String)!!)
        relays.sockets[1].listener.text("[\"EVENT\",\"${req[1]}\"," + NostrEvent.json(wrap) + "]")
        assertEquals(listOf("window.FoxyWallet && window.FoxyWallet._cashuIdCopy && window.FoxyWallet._cashuIdCopy(\"{\\\"copy\\\":1}\")"), pushes("_cashuIdCopy"))
        // the page goes: so does the copies' inbox
        bridge.pageGone()
        assertTrue(relays.sockets.all { it.closed })
        assertFalse(host.evaluated.any { it.contains(foxy["recoverySecret"] as String) })
    }
}
