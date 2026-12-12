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

    /**
     * (Build 34) SOMETHING NEW through the inbox (FoxyBridge+CashuID.swift at fe25a351): a wrap the background look kept is
     * opened first, before any relay is asked, handed to the page once and let go from the file; a full listen keeps today's
     * REQs of today's group as sent and the next day's as the inbox will send them, with their plans (H10); every wrap read
     * is never news again; a listen with another plan of the day drops a look kept for the old one. Off, none of it.
     */
    @Test
    fun somethingNewsLookIsKeptAtAFullListenAndItsKeptWrapsOpenFirst() {
        val newDir = TestSupport.tempDir("cashu-id-new")
        io.islandbitcoin.foxy.notify.SomethingNew.store = object : io.islandbitcoin.foxy.notify.SomethingNew.Store { override var on = true }
        io.islandbitcoin.foxy.notify.SomethingNew.kept = io.islandbitcoin.foxy.notify.SomethingNewRules.KeptFile(java.io.File(newDir, "kept.json"))
        // the kept file's work runs on SomethingNew's own thread in the app; in place here, the test being both threads
        val worker = io.islandbitcoin.foxy.notify.SomethingNew.worker
        io.islandbitcoin.foxy.notify.SomethingNew.worker = { it.run() }
        // (outside audit #3 AND-H4) the seed's tag, a test's own: the look is sent only under the seed it was kept under
        io.islandbitcoin.foxy.notify.SomethingNew.seedTag = { "test-seed" }
        try {
            val sn = io.islandbitcoin.foxy.notify.SomethingNew
            val to = CashuID.dropKey(Bytes.fromHex(foxy["nostr"] as String)!!, today.toLong(), 3)
            val wrap = NostrEvent.giftWrapped("{\"kept\":1}", to)
            assertEquals(1, sn.keepHeld(listOf(io.islandbitcoin.foxy.notify.SomethingNewRules.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(wrap) + "]")!!)))
            send("""{"action":"cashuIdInboxOpen","id":"o","ids":[[0,$today]],"next":[[0,${today + 1}]],"any":[]}""")
            // opened before the relay has answered anything
            assertEquals("the kept wrap, before any relay", 1, pushes("_cashuIdArrived").size)
            assertTrue(pushes("_cashuIdArrived")[0].contains("_cashuIdArrived(\"{\\\"kept\\\":1}\", 0, \"${wrap.id}\")"))
            assertTrue("taken: let go from the file", sn.heldNow().isEmpty())
            assertEquals("and never news again", setOf(wrap.id), sn.wrapsRead)
            relays.sockets[0].listener.opened()
            // the relay's copy is not handed on a second time
            val reqs = relays.sockets[0].sent.map { Json.parse(it) as List<Any?> }
            relays.sockets[0].listener.text("[\"EVENT\",\"${reqs.first()[1]}\"," + NostrEvent.json(wrap) + "]")
            assertEquals(1, pushes("_cashuIdArrived").size)
            eoseAll(0)
            relays.sockets[1].listener.opened()
            eoseAll(1)
            assertEquals(Triple("o", "1", null), reply("o"))
            // today's group is sent first (outside audit #3 M6, iOS 2fa3039a): one REQ for one ID, kept as sent
            val todayKeys = (reqs.first()[2] as Map<String, Any?>)["#p"] as List<*>
            val look = sn.lookAsks(today)
            assertEquals(1, look.size)
            assertEquals(todayKeys, look[0].keys.map { Bytes.hex(it) })
            val tomorrow = sn.lookAsks(today + 1)
            assertEquals("the next day's, made with the seed in hand", 1, tomorrow.size)
            assertEquals(48, tomorrow[0].keys.size)
            assertTrue("none the day after", sn.lookAsks(today + 2).isEmpty())
            // a listen of today with another plan (two IDs) drops the look kept for one
            send("""{"action":"cashuIdInboxOpen","id":"p","ids":[[0,$today],[7,$today]],"any":[]}""")
            assertTrue(sn.lookAsks(today).isEmpty())
        } finally {
            io.islandbitcoin.foxy.notify.SomethingNew.worker = worker
            io.islandbitcoin.foxy.notify.SomethingNew.seedTag = { null }
            io.islandbitcoin.foxy.notify.SomethingNew.store = object : io.islandbitcoin.foxy.notify.SomethingNew.Store { override var on = false }
            io.islandbitcoin.foxy.notify.SomethingNew.kept = null
            newDir.deleteRecursively()
        }
    }

    /** Review of P4, L4: an inbox's open hands every kept-file read and write to SomethingNew's own thread, none on the caller's. */
    @Test
    fun theKeptFileIsNeverTouchedOnTheMainThreadAtAnOpen() {
        val newDir = TestSupport.tempDir("cashu-id-new-thread")
        val sn = io.islandbitcoin.foxy.notify.SomethingNew
        sn.store = object : io.islandbitcoin.foxy.notify.SomethingNew.Store { override var on = true }
        val file = java.io.File(newDir, "kept.json")
        sn.kept = io.islandbitcoin.foxy.notify.SomethingNewRules.KeptFile(file)
        val worker = sn.worker
        val queued = ArrayList<Runnable>()
        sn.worker = { queued.add(it) }
        sn.seedTag = { "test-seed" }
        try {
            val to = CashuID.dropKey(Bytes.fromHex(foxy["nostr"] as String)!!, today.toLong(), 3)
            sn.worker = { it.run() }
            sn.keepHeld(listOf(io.islandbitcoin.foxy.notify.SomethingNewRules.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(NostrEvent.giftWrapped("{}", to)) + "]")!!))
            sn.worker = { queued.add(it) }
            val before = file.lastModified() to file.readText()
            send("""{"action":"cashuIdInboxOpen","id":"o","ids":[[0,$today]],"next":[[0,${today + 1}]],"any":[]}""")
            relays.sockets[0].listener.opened()
            eoseAll(0)
            relays.sockets[1].listener.opened()
            eoseAll(1)
            assertEquals(Triple("o", "1", null), reply("o"))
            assertEquals("nothing read into the inbox yet: the kept wrap waits for the worker", 0, pushes("_cashuIdArrived").size)
            assertEquals("the file untouched by the open itself", before, file.lastModified() to file.readText())
            assertEquals("planSeen, the kept wraps' read and keepLook queued for SomethingNew's thread", 3, queued.size)
            val first = queued.toList()
            queued.clear()
            first.forEach { it.run() }
            assertEquals("the kept wrap opened once handed back", 1, pushes("_cashuIdArrived").size)
            queued.toList().forEach { it.run() }
            assertTrue(sn.lookAsks(today).isNotEmpty())
            assertTrue(sn.heldNow().isEmpty())
        } finally {
            sn.worker = worker
            sn.seedTag = { null }
            sn.store = object : io.islandbitcoin.foxy.notify.SomethingNew.Store { override var on = false }
            sn.kept = null
            newDir.deleteRecursively()
        }
    }

    @Test
    fun withSomethingNewOffNothingIsKeptAndNextIsIgnored() {
        val newDir = TestSupport.tempDir("cashu-id-new-off")
        io.islandbitcoin.foxy.notify.SomethingNew.kept = io.islandbitcoin.foxy.notify.SomethingNewRules.KeptFile(java.io.File(newDir, "kept.json"))
        try {
            send("""{"action":"cashuIdInboxOpen","id":"o","ids":[[0,$today]],"next":[[0,${today + 1}]],"any":[]}""")
            relays.sockets[0].listener.opened()
            eoseAll(0)
            relays.sockets[1].listener.opened()
            eoseAll(1)
            assertEquals(Triple("o", "1", null), reply("o"))
            assertFalse(java.io.File(newDir, "kept.json").exists())
        } finally {
            io.islandbitcoin.foxy.notify.SomethingNew.kept = null
            newDir.deleteRecursively()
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
        // with the wrap's id third (iOS Build 30), which the page keeps and names in the next open's `skip`
        assertTrue(pushes("_cashuIdArrived")[0].endsWith("_cashuIdArrived(\"{\\\"to\\\":\\\"seven\\\"}\", 7, \"${wrap.id}\")"))
        eoseAll(0)
        // two relays must each end every REQ (iOS 1f3a3cd2, EID-S3): the first let go, the second asked the same
        assertTrue("one relay of the two wanted: not answered yet", replies().none { it.first == "o" })
        assertTrue("and nobody heard yet", pushes("_cashuIdHeard").isEmpty())
        assertTrue(relay.closed)
        assertEquals(2, relays.sockets.size)
        assertEquals("the same REQs, fillers and all", relay.sent, relays.sockets[1].sent)
        eoseAll(1)
        assertEquals(Triple("o", "1", null), reply("o"))
        // each ID handed back as heard today, once all its REQs ended
        val heard = pushes("_cashuIdHeard")
        assertEquals(heard.joinToString(), "0,7", heard.flatMap { Regex("\"([0-9,]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList() }
            .flatMap { it.split(",") }.sortedBy { it.toInt() }.joinToString(","))
        assertTrue(heard.all { it.contains("_cashuIdHeard($today, ") })
        // closed: the socket goes, and nothing more is heard
        send("""{"action":"cashuIdInboxClose","id":"x"}""")
        assertEquals(Triple("x", "ok", null), reply("x"))
        assertTrue(relays.sockets.all { it.closed })
        relays.sockets[1].listener.text("[\"EVENT\",\"${reqs.last()[1]}\"," + NostrEvent.json(NostrEvent.giftWrapped("{}", to)) + "]")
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
        eoseAll(1)
        assertEquals("1", reply("o").second)
        assertEquals("two relays, one after the other", 2, relays.sockets.size)
        // the random few seconds pass: a REQ of its own at every relay
        val wait = relays.timers.single { it.first in 3_000L until IdInbox.RELAY_DEADLINE_MS }
        relays.timers.remove(wait)
        wait.second()
        assertEquals(2 + NostrInbox.RELAYS.size, relays.sockets.size)
        val any = relays.sockets.drop(2)
        any.forEach { it.listener.opened() }
        // the request's key, from ID 0's delivery key and its id alone, is among the 48 asked
        val key = NostrEvent.hex(CashuID.anyKey(Bytes.fromHex(foxy["nostr"] as String)!!, Bytes.fromHex("8c0e1f22")!!))
        assertTrue(any.all { s -> s.sent.single().contains(key) })
        assertTrue(pushes("_cashuIdAnyHeard").isEmpty())
        for (place in 2..1 + NostrInbox.RELAYS.size) eoseAll(place)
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

    /** REL-CONN-56: the page is told when every relay has ended the copies read (or failed), and how many REQs were cut. */
    @Test
    fun theCopiesReadSaysWhenEveryRelayHasEndedIt() {
        val now = System.currentTimeMillis() / 1000
        send("""{"action":"cashuIdCopiesOpen","id":"c","since":${now - 86_400}}""")
        relays.sockets.forEach { it.listener.opened() }
        assertEquals(Triple("c", "1", null), reply("c"))
        assertTrue("told before any relay ended the read", pushes("_cashuIdCopiesHeard").isEmpty())
        for (place in relays.sockets.indices) eoseAll(place)
        assertEquals(listOf("window.FoxyWallet && window.FoxyWallet._cashuIdCopiesHeard && window.FoxyWallet._cashuIdCopiesHeard(0)"),
            pushes("_cashuIdCopiesHeard"))
    }

    // MARK: iOS build 3: heard only whole, at two relays, with the same fillers all day (1f3a3cd2, c2944757, a6b6405a)

    /** A listen opened twice the same day asks the same REQs, fillers and all; another seed's are others. */
    @Test
    fun aListenAskedAgainIsTheSameReqsFillersAndAll() {
        fun open(id: String): List<List<String>> {
            send("""{"action":"cashuIdInboxOpen","id":"$id","ids":[[0,$today]],"any":[]}""")
            val socket = relays.sockets.last()
            return socket.sent.map { ((Json.parse(it) as List<Any?>)[2] as Map<String, Any?>)["#p"] as List<String> }
        }
        val one = open("o1")
        val two = open("o2")
        assertEquals("laid side by side, a relay could tell the real keys from the fillers", one, two)
        assertTrue(one.all { it.size == IdInbox.ASK_KEYS && it == it.sorted() })
        seed = "legal winner thank year wave sausage worth useful legal winner thank yellow"
        val other = open("o3")
        assertTrue("another seed, the same fillers", one.flatten().toSet().intersect(other.flatten().toSet()).isEmpty())
        assertEquals(CashuIdBridge.padSalt(ByteArray(32) { 1 }).toList(), CashuIdBridge.padSalt(ByteArray(32) { 1 }).toList())
        assertEquals(32, CashuIdBridge.padSalt(ByteArray(32)).size)
    }

    /** A REQ a relay cut short (here a full page that reached its own `since`) is not heard, and the listen answers "0". */
    @Test
    fun aListenARelayCutShortAnswersZeroAndHearsOnlyWhatEndedWhole() {
        send("""{"action":"cashuIdInboxOpen","id":"o","ids":[[0,$today]],"any":[]}""")
        val first = relays.sockets[0]
        first.listener.opened()
        val reqs = first.sent.map { Json.parse(it) as List<Any?> }
        // today's REQ, the one that holds ID 0's keys, sent first (outside audit #3 M6, iOS 2fa3039a; the others are filler alone)
        val sub = reqs.first()[1] as String
        val since = (((reqs.first()[2] as Map<String, Any?>)["since"]) as Double).toLong()
        for (k in 0 until IdInbox.LIMIT) {
            val fake = "{\"id\":\"${"%064x".format(k + 1)}\",\"pubkey\":\"${"a".repeat(64)}\",\"created_at\":$since," +
                "\"kind\":1059,\"tags\":[],\"content\":\"x\",\"sig\":\"${"b".repeat(128)}\"}"
            first.listener.text("[\"EVENT\",\"$sub\",$fake]")
        }
        eoseAll(0)
        eoseAll(1)
        assertEquals("a cut REQ: the page asks those days again", Triple("o", "0", null), reply("o"))
        assertTrue("the ID of the cut REQ is not heard", pushes("_cashuIdHeard").isEmpty())
    }

    @Test
    fun heardAllNeedsEveryReqWholeAtEveryRelayWanted() {
        assertTrue(CashuIdBridge.heardAll(ok = true, everyAskAsked = true, cutShort = false, relaysEnded = 2, relaysWanted = 2))
        assertFalse(CashuIdBridge.heardAll(ok = false, everyAskAsked = true, cutShort = false, relaysEnded = 2, relaysWanted = 2))
        assertFalse(CashuIdBridge.heardAll(ok = true, everyAskAsked = false, cutShort = false, relaysEnded = 2, relaysWanted = 2))
        assertFalse(CashuIdBridge.heardAll(ok = true, everyAskAsked = true, cutShort = true, relaysEnded = 2, relaysWanted = 2))
        assertFalse("one relay of the two wanted", CashuIdBridge.heardAll(ok = true, everyAskAsked = true, cutShort = false, relaysEnded = 1, relaysWanted = 2))
        assertEquals(2, CashuIdBridge.RELAYS_WANTED)
    }

    /** The ANY WALLET ids handed back as asked leave out those whose REQ (48 to a REQ) a relay cut short or dropped lines from. */
    @Test
    fun anyAskedLeavesOutTheCutReqsIds() {
        val any = (0 until 100).map { "%08x".format(it) }
        assertEquals(any, CashuIdBridge.anyAsked(any, emptySet()))
        assertEquals(any.drop(48), CashuIdBridge.anyAsked(any, setOf(0)))
        assertEquals(any.take(48), CashuIdBridge.anyAsked(any, setOf(1, 2)))
        assertEquals(emptyList<String>(), CashuIdBridge.anyAsked(any, setOf(0, 1, 2)))
    }
}
