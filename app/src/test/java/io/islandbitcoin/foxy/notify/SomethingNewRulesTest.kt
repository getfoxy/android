package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.nostr.FakeRelays
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SOMETHING NEW's rules (notify/SomethingNewRules.kt), iOS's own tests at fe25a351 ported: SomethingNewRulesTests (what a
 * run may do, its clock, a finding told once and kept only as a salted hash, the look's REQs of its day, the kept file),
 * AuditPrivacyNotifyTests (H7, H9, R2, H10, M11) and WakeCollectTests (the wraps kept sealed as they came, their caps, the
 * inbox opening them first and once, only what it took leaving the file, a wrap never opened going after three opens).
 * The relay's half (token, bodies, ledger, slots) and the beta step are not ported: Android has no relay (D8) and no beta
 * reports (D5).
 */
class SomethingNewRulesTest {
    private val r = SomethingNewRules

    private fun hex(n: Int, c: Char) = c.toString().repeat(n)

    @Test
    fun whatARunMayDo() {
        // it only looks (and, with a page, collects a prepared invoice): with no page, the ID's inbox only (D2)
        assertEquals(SomethingNewRules.Plan.PEEK, r.plan(storeOpen = false, page = true))
        assertEquals(SomethingNewRules.Plan.PEEK, r.plan(storeOpen = true, page = false))
        assertEquals(SomethingNewRules.Plan.LOOK, r.plan(storeOpen = true, page = true))
    }

    @Test
    fun theRunEndsBy28SecondsTorParkedIncluded() {
        assertTrue(r.DEADLINE_S <= 28)
        assertTrue(r.PARK_NEEDS_S >= 4 + 0.5)
        assertTrue(r.WORK_ENDS_S + r.PARK_NEEDS_S <= r.DEADLINE_S)
        assertTrue("Tor's wait leaves time to look", r.TOR_WAIT_S < r.WORK_ENDS_S)
        assertEquals(15.0, r.TOR_WAIT_S, 0.0)
        assertEquals(r.WORK_ENDS_S - r.MARGIN_S, r.stepWait(0.0), 0.0)
        assertEquals(r.WORK_ENDS_S - 15 - r.MARGIN_S, r.stepWait(15.0), 0.0)
        assertEquals(0.0, r.stepWait(40.0), 0.0)
    }

    @Test
    fun aFindingIsToldOnceAndKeptOnlyAsASaltedHash() {
        val salt = "5a".repeat(32)
        var told = emptyList<String>()
        val a = r.fresh(listOf("q:1", "w:2", "q:1", ""), told, salt)
        assertEquals(2, a.size)
        assertFalse("never the key itself (review M3)", a.joinToString().contains("q:1"))
        assertEquals(r.toldHash("q:1", salt), a.first())
        assertNotEquals("salted per install", r.toldHash("q:1", salt), r.toldHash("q:1", "5b".repeat(32)))
        told = r.remember(a, told)
        assertEquals("nothing new since the last notification", emptyList<String>(), r.fresh(listOf("q:1", "w:2"), told, salt))
        assertEquals(listOf(r.toldHash("c:FX:3", salt)), r.fresh(listOf("w:2", "c:FX:3"), told, salt))
        val big = (0 until 600).map { r.toldHash("k$it", salt) }
        assertEquals(r.TOLD_MOST, r.remember(big, emptyList()).size)
        assertEquals("a key past 200 characters is no finding", emptyList<String>(), r.fresh(listOf("q:" + "x".repeat(200)), emptyList(), salt))
    }

    @Test
    fun theKeptFileIsReadBackAndHoldsNoQuoteId() {
        val dir = TestSupport.tempDir("foxy-new")
        val file = SomethingNewRules.KeptFile(File(File(dir, "SomethingNew"), "kept.json"))
        var k = file.load()!!
        assertEquals("a fresh salt", 64, k.salt.length)
        val told = r.remember(r.fresh(listOf("q:quote-xyz", "r:deposit-wvu"), k.told, k.salt), k.told)
        val look = SomethingNewRules.Look(100, listOf(SomethingNewRules.Req(1, listOf("ab".repeat(32)))), emptyList(), "p1", "p2")
        k = k.copy(told = told, wraps = listOf(hex(64, 'e')), look = look, heldTries = mapOf(hex(64, 'f') to 2))
        file.save(k)
        val text = file.file.readText()
        // (ids with letters past f: hex, every hash and the salt, may hold "abc" by chance, and did once)
        assertFalse("no quote id in what is kept", text.contains("xyz") || text.contains("wvu"))
        assertEquals(k, file.load())
        // a broken file is started again
        file.file.writeText("not json")
        assertEquals(emptyList<String>(), file.load()!!.told)
        // and a salt that is not one: a new salt, nothing told
        file.save(k.copy(salt = "short"))
        assertEquals(64, file.load()!!.salt.length)
        assertEquals(emptyList<String>(), file.load()!!.told)
        file.remove()
        assertFalse(file.file.exists())
    }

    @Test
    fun aKeptFileFromBeforeTheWakeCollectStillReads() {
        val old = """{"salt":"${hex(64, '0')}","told":[],"wraps":[]}"""
        val k = SomethingNewRules.decode(old)!!
        assertNull(k.held)
        assertNull(k.look)
    }

    @Test
    fun theLookSendsOnlyTheInboxsREQsOfItsDay() {
        val req = SomethingNewRules.Req(1, listOf("ab".repeat(32)))
        val look = SomethingNewRules.Look(100, listOf(req), listOf(SomethingNewRules.Req(2, req.keys)))
        assertEquals(look.today, r.lookReqs(look, 100))
        assertEquals(look.tomorrow, r.lookReqs(look, 101))
        assertEquals("two days after the last full listen: nothing", emptyList<SomethingNewRules.Req>(), r.lookReqs(look, 102))
        assertEquals(emptyList<SomethingNewRules.Req>(), r.lookReqs(look, 99))
        assertEquals(emptyList<SomethingNewRules.Req>(), r.lookReqs(null, 100))
    }

    // MARK: AuditPrivacyNotifyTests

    /** H7: the run's beta batch goes only with no reply lookup within two minutes before it (and on Android never: D5). */
    @Test
    fun theRunsBetaBatchKeepsItsDistanceFromTheLookup() {
        assertTrue(r.wakeSendsBeta(isBeta = true, timeLeft = 10.0, wants = true, spacingWait = 0.0))
        assertFalse("a lookup just went: not now", r.wakeSendsBeta(true, 10.0, true, 119.0))
        assertFalse(r.wakeSendsBeta(false, 10.0, true, 0.0))
        assertFalse(r.wakeSendsBeta(true, r.BETA_NEEDS_S - 0.1, true, 0.0))
        assertFalse(r.wakeSendsBeta(true, 10.0, false, 0.0))
    }

    /** H9: a run that comes while Foxy's own putting-away still works waits for it, and does nothing past the wait. */
    @Test
    fun aRunWaitsForThePuttingAway() {
        assertEquals(SomethingNewRules.Start.GO, r.start(putAwayWorking = false, waited = 0.0))
        assertEquals(SomethingNewRules.Start.WAIT, r.start(true, 0.0))
        assertEquals("review R3: the whole putting-away while there is time to look", SomethingNewRules.Start.WAIT, r.start(true, 15.0))
        assertEquals("the moment it is over, the run goes", SomethingNewRules.Start.GO, r.start(false, 15.0))
        assertEquals(SomethingNewRules.Start.SKIP, r.start(true, r.putAwayWaitMost))
        assertEquals(r.WORK_ENDS_S - r.LOOK_NEEDS_S, r.putAwayWaitMost, 0.0)
    }

    /** Review R2: the deadline parks Tor only in the background, with no money in flight and no newer putting-away. */
    @Test
    fun theDeadlineNeverParksUnderAPaymentOrANewerPuttingAway() {
        assertTrue(r.deadlinePark(background = true, moneyOut = false, putAwayWorking = false, newerPutAway = false))
        assertFalse(r.deadlinePark(false, false, false, false))
        assertFalse("never under a payment", r.deadlinePark(true, true, false, false))
        assertFalse(r.deadlinePark(true, false, true, false))
        assertFalse("a newer putting-away parks it", r.deadlinePark(true, false, false, true))
    }

    /** H10: a look kept for one plan of the IDs goes when a listen of that day has another; a look from before (no plan) too. */
    @Test
    fun aLookKeptForAnotherPlanGoes() {
        val p1 = r.planHash("1700000000:0.100,1.100")
        val p2 = r.planHash("1700000000:0.100,1.101")
        assertNotEquals(p1, p2)
        val req = SomethingNewRules.Req(1, listOf(hex(64, 'a')))
        val look = SomethingNewRules.Look(100, listOf(req), listOf(req), p1, p2)
        assertFalse("the same plan: kept", r.lookStale(look, 100, p1))
        assertTrue("another plan of that day: gone", r.lookStale(look, 100, p2))
        assertFalse("the next day's plan as it was made: kept", r.lookStale(look, 101, p2))
        assertTrue("another next day's plan: gone", r.lookStale(look, 101, p1))
        assertFalse("a day it does not cover: left alone", r.lookStale(look, 103, p1))
        assertTrue("one kept with no plan: gone", r.lookStale(SomethingNewRules.Look(100, listOf(req), emptyList()), 100, p1))
        // iOS's own hash, byte for byte (SHA-256 of "foxy-look-plan-1\n" + the text)
        assertEquals(
            io.islandbitcoin.foxy.keychain.Bytes.hex(java.security.MessageDigest.getInstance("SHA-256").digest("foxy-look-plan-1\nx".toByteArray())),
            r.planHash("x"),
        )
    }

    /** M11: an event that claims a genuine wrap's id, p-tagged to the inbox's key, does not mark that wrap read. */
    @Test
    fun aWrapIsMarkedReadOnlyWhenItIsTheEventItsIdNames() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "test inbox", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val read = ArrayList<String>()
        inbox.onWrapRead = { read.add(it) }
        val genuine = NostrEvent.giftWrapped("{\"n\":1}", NostrCrypto.publicKey(mine))
        val fake = genuine.copy(content = "not the wrap")
        val sub = inbox.asks[0].subscription
        inbox.took("[\"EVENT\",\"$sub\"," + NostrEvent.json(fake) + "]")
        assertTrue("a made-up event under the genuine id is not taken as read", read.isEmpty())
        inbox.took("[\"EVENT\",\"$sub\"," + NostrEvent.json(genuine) + "]")
        assertEquals(listOf(genuine.id), read)
        // one to a key the inbox does not hold is not its own
        val other = NostrEvent.giftWrapped("{\"n\":2}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        inbox.took("[\"EVENT\",\"$sub\"," + NostrEvent.json(other) + "]")
        assertEquals(listOf(genuine.id), read)
        inbox.close()
    }

    // MARK: WakeCollectTests

    private fun wrapObject(id: String, kind: Int = 1059, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val o = linkedMapOf<String, Any?>(
            "id" to id, "pubkey" to hex(64, 'b'), "sig" to hex(128, 'c'), "created_at" to 1_800_000_000.0,
            "kind" to kind.toDouble(), "content" to "sealed", "tags" to listOf(listOf("p", hex(64, 'd'))),
        )
        o.putAll(extra)
        return o
    }

    @Test
    fun aWrapIsKeptAsItCameAndNothingElse() {
        val kept = r.heldEvent(wrapObject(hex(64, 'a'), extra = mapOf("relay_note" to "x", "secret" to hex(64, 'e'))))!!
        assertEquals(hex(64, 'a'), kept.id)
        val back = Json.parse(kept.json) as Map<*, *>
        assertEquals("the seven fields of an event, nothing more", setOf("id", "pubkey", "sig", "created_at", "kind", "content", "tags"), back.keys)
        assertNull("only a gift wrap", r.heldEvent(wrapObject(hex(64, 'a'), kind = 1)))
        assertNull(r.heldEvent(wrapObject("short")))
        assertNull("one too large is not kept", r.heldEvent(wrapObject(hex(64, 'a'), extra = mapOf("content" to "z".repeat(r.HELD_ONE_MOST)))))
        assertNull("a tag that is not all strings", r.heldEvent(wrapObject(hex(64, 'a'), extra = mapOf("tags" to listOf(listOf("p", 1.0))))))
        val line = "[\"EVENT\",\"sub\"," + kept.json + "]"
        assertEquals(kept.id, r.heldEvent(line)?.id)
        assertNull(r.heldEvent("[\"EOSE\",\"sub\"]"))
    }

    @Test
    fun aKeptWrapStillChecksAgainstItsId() {
        // written again with its keys sorted, the wrap is the same event: its id is still the hash of its fields
        val wrap = NostrEvent.giftWrapped("{\"to\":\"a/b\\u00e9\"}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        val kept = r.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(wrap) + "]")!!
        val back = NostrEvent.parse(kept.json)!!
        assertEquals(wrap.id, NostrEvent.withId(back).id)
        assertTrue(NostrEvent.verified(back))
    }

    @Test
    fun heldWrapsAreCappedNeverTwiceAndNeverOnesTheInboxRead() {
        var k = SomethingNewRules.Kept(salt = hex(64, '0'), wraps = listOf(hex(64, '1')))
        val e = (1..40).map { i -> r.heldEvent(wrapObject(String.format("%064x", i)))!! }
        val read = r.heldEvent(wrapObject(hex(64, '1')))!!
        k = r.hold(k, listOf(read) + e + listOf(e[39]))
        assertEquals(r.HELD_MOST, k.held?.size)
        assertFalse("never one the inbox has read", k.held!!.contains(read.json))
        assertEquals("the newest kept, once", e[39].json, k.held!!.last())
        assertEquals(k.held!!.size, k.held!!.toSet().size)
        val (t, taken) = r.takeHeld(k)
        assertEquals(r.HELD_MOST, taken.size)
        assertNull("taken, the file keeps none", t.held)
        val big = (1..10).map { i -> r.heldEvent(wrapObject(String.format("%064x", 100 + i), extra = mapOf("content" to "q".repeat(40_000))))!! }
        val b = r.hold(SomethingNewRules.Kept(salt = hex(64, '0')), big)
        assertTrue(b.held!!.sumOf { it.toByteArray().size } <= r.HELD_BYTES_MOST)
        assertEquals(big.last().json, b.held!!.last())
    }

    /** Review of P4, L3: a wrap the inbox has already read is never kept for the open, whether it comes alone or among others. */
    @Test
    fun holdDropsWrapsTheInboxAlreadyRead() {
        val read = r.heldEvent(wrapObject(String.format("%064x", 21)))!!
        val fresh = r.heldEvent(wrapObject(String.format("%064x", 22)))!!
        val k = SomethingNewRules.Kept(salt = hex(64, '0'), wraps = listOf(read.id))
        assertNull("alone: nothing kept", r.hold(k, listOf(read)).held)
        assertEquals("among others: only the unread one", listOf(fresh.json), r.hold(k, listOf(read, fresh, read)).held)
        // and one read after it was kept goes at the next drop
        val kept = r.hold(SomethingNewRules.Kept(salt = hex(64, '0')), listOf(read, fresh))
        assertEquals(listOf(fresh.json), r.dropHeld(kept.copy(wraps = listOf(read.id)), emptySet()).held)
    }

    /** The wrap is kept sealed: the kept file names neither the key it is for (the secret) nor what it carries. */
    @Test
    fun noSecretInTheKeptFile() {
        val secret = NostrCrypto.newKey()
        val wrap = NostrEvent.giftWrapped("{\"proofs\":\"the payment itself\"}", NostrCrypto.publicKey(secret))
        val kept = r.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(wrap) + "]")!!
        val file = SomethingNewRules.encode(r.hold(SomethingNewRules.Kept(salt = SomethingNewRules.KeptFile.newSalt()), listOf(kept)))
        assertTrue(file.contains(wrap.id))
        assertFalse("the day key's secret is never there", file.contains(io.islandbitcoin.foxy.keychain.Bytes.hex(secret)))
        assertFalse("nor what the wrap carries: it is not opened", file.contains("the payment itself"))
    }

    /** At the open the inbox opens the kept wraps first, with no relay: one it holds the key of is handed on once, another passed over. */
    @Test
    fun theInboxOpensKeptWrapsFirstAndOnce() {
        val relays = FakeRelays()
        val mine = NostrCrypto.newKey()
        val got = ArrayList<String>()
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(mine), 1_700_000_000)), "test inbox", onPayment = { got.add(it) },
            connect = relays.connect, main = relays.main, after = relays.after)!!
        val paid = NostrEvent.giftWrapped("{\"n\":1}", NostrCrypto.publicKey(mine))
        val stranger = NostrEvent.giftWrapped("{\"n\":2}", NostrCrypto.publicKey(NostrCrypto.newKey()))
        val held = listOf(paid, stranger, paid).map { r.heldEvent("[\"EVENT\",\"s\"," + NostrEvent.json(it) + "]")!!.json }
        var taken: Set<String>? = null
        val began = System.nanoTime()
        assertEquals(3, inbox.takeKept(held) { taken = it })
        println("MEASURE  three kept wraps opened by the inbox in ${(System.nanoTime() - began) / 1_000_000} ms, before any relay")
        assertEquals("only the wrap it opened is taken; the stranger's stays (review L2)", setOf(paid.id), taken)
        assertEquals("the payment handed on once, the stranger's passed over", listOf("{\"n\":1}"), got)
        // the relay's copy of the same wrap later is not handed on again
        inbox.took("[\"EVENT\",\"${inbox.asks[0].subscription}\"," + NostrEvent.json(paid) + "]")
        assertEquals(1, got.size)
        inbox.close()
    }

    /** Review L2: the file lets go only of what the inbox took, and of any wrap the inbox has read since; a closed inbox takes none. */
    @Test
    fun onlyWhatTheInboxTookLeavesTheFile() {
        val a = r.heldEvent(wrapObject(String.format("%064x", 1)))!!
        val b = r.heldEvent(wrapObject(String.format("%064x", 2)))!!
        val c = r.heldEvent(wrapObject(String.format("%064x", 3)))!!
        var k = r.hold(SomethingNewRules.Kept(salt = hex(64, '0')), listOf(a, b, c))
        assertEquals("read, not taken", 3, r.heldNow(k).size)
        k = k.copy(wraps = k.wraps + c.id)
        k = r.dropHeld(k, setOf(a.id))
        assertEquals(listOf(b.json), k.held)
        val relays = FakeRelays()
        val inbox = IdInbox.make(listOf(IdInbox.Wanted(listOf(NostrCrypto.newKey()), 1_700_000_000)), "test inbox", onPayment = {},
            connect = relays.connect, main = relays.main, after = relays.after)!!
        inbox.close()
        var taken: Set<String>? = null
        assertEquals(0, inbox.takeKept(listOf(b.json)) { taken = it })
        assertEquals("a closed inbox takes nothing", emptySet<String>(), taken)
        assertTrue(inbox.isClosed)
    }

    /** Review L-c: a kept wrap handed to the inbox at HELD_TRIES_MOST opens and never taken goes; one taken goes at once. */
    @Test
    fun aWrapTheInboxNeverOpensGoesAfterAFewOpens() {
        val a = r.heldEvent(wrapObject(String.format("%064x", 7)))!!
        val b = r.heldEvent(wrapObject(String.format("%064x", 8)))!!
        var k = r.hold(SomethingNewRules.Kept(salt = hex(64, '0')), listOf(a, b))
        for (open in 1 until r.HELD_TRIES_MOST) {
            k = r.dropHeld(k, emptySet(), setOf(a.id, b.id))
            assertEquals("still kept after $open open(s)", 2, k.held?.size)
        }
        k = r.dropHeld(k, emptySet(), setOf(a.id))
        assertEquals(listOf(b.json), k.held)
        assertEquals(mapOf(b.id to r.HELD_TRIES_MOST - 1), k.heldTries)
        k = r.dropHeld(k, setOf(b.id), setOf(b.id))
        assertNull(k.held)
        assertNull(k.heldTries)
        assertNotNull(k)
    }
}
