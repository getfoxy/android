package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Build35NotifyTest {
    private val p1 = "a".repeat(64)
    private val p2 = "b".repeat(64)

    @Test
    fun copyMarksMergePruneAndClearOnSeedChange() {
        val today = 20_000
        var kept = SomethingNewRules.Kept(salt = "0".repeat(64), seed = "seedA")
        kept = SomethingNewRules.addMarks(
            kept,
            listOf(
                SomethingNewRules.Mark(p1, today + 5),
                SomethingNewRules.Mark(p2, today - 1), // expired -> ignored
                SomethingNewRules.Mark("not-hex", today + 2), // invalid -> ignored
                SomethingNewRules.Mark("c".repeat(64), today + 41), // past +40 -> ignored
            ),
            today = today,
        )
        assertEquals(setOf(p1), SomethingNewRules.activeMarks(kept, today))

        // Encode/decode roundtrip preserves marks
        val round = SomethingNewRules.decode(SomethingNewRules.encode(kept))!!
        assertEquals(setOf(p1), SomethingNewRules.activeMarks(round, today))

        // Prune once day passes
        val pruned = SomethingNewRules.pruneMarks(round, today + 6)
        assertTrue(SomethingNewRules.activeMarks(pruned, today + 6).isEmpty())

        // underSeed clears marks on seed change
        val changed = SomethingNewRules.underSeed(round, "seedB")
        assertTrue(changed.marks == null)
    }

    @Test
    fun unreadFiltersReadWraps() {
        val id1 = "1".repeat(64)
        val id2 = "2".repeat(64)
        val out = SomethingNewRules.unread(listOf("w:$id1", "w:$id2", "q:abc"), listOf(id1))
        assertEquals(listOf("w:$id2", "q:abc"), out)
    }

    @Test
    fun parkGateSerializesConcurrentParksAndNeverDoubleParks() {
        val gate = SomethingNewRules.ParkGate()
        var parkCalls = 0
        var finishPark: (() -> Unit)? = null
        var doneA = 0
        var doneB = 0
        var doneWait = 0

        gate.park({ done -> parkCalls++; finishPark = done }) { doneA++ }
        assertTrue(gate.parking)
        assertEquals(1, parkCalls)

        // Second caller joins the active park without invoking run a second time
        gate.park({ _ -> parkCalls++ }) { doneB++ }
        gate.wait { doneWait++ }
        assertEquals(1, parkCalls)
        assertEquals(0, doneA)
        assertEquals(0, doneB)
        assertEquals(0, doneWait)

        finishPark!!.invoke()
        assertFalse(gate.parking)
        assertEquals(1, doneA)
        assertEquals(1, doneB)
        assertEquals(1, doneWait)
    }

    @Test
    fun somethingNewMarksOpInFrontGuardAndClearDelivered() {
        val tmp = File.createTempFile("sn-test-", ".json").apply { delete() }
        try {
            var posted = 0
            var cleared = 0
            var inFrontNow = false
            SomethingNew.store = object : SomethingNew.Store { override var on = true }
            SomethingNew.kept = SomethingNewRules.KeptFile(tmp)
            SomethingNew.seedTag = { "seed1" }
            SomethingNew.worker = { it.run() }
            SomethingNew.inFront = { inFrontNow }
            SomethingNew.center = object : SomethingNew.Center {
                override fun status() = SomethingNew.Center.Status.AUTHORIZED
                override fun request(done: (Boolean) -> Unit) = done(true)
                override fun post() { posted++ }
                override fun removeDelivered() { cleared++ }
            }

            var reply = ""
            SomethingNew.handle(
                "marks",
                mapOf("today" to 20_000, "marks" to listOf(listOf(p1, 20_005), mapOf("p" to p2, "d" to 20_003))),
            ) { reply = it }
            assertEquals("ok", reply)
            assertEquals(setOf(p1, p2), SomethingNew.activeMarks(20_000))

            // In front: never posts
            inFrontNow = true
            assertFalse(SomethingNew.tell(listOf("q:123")))
            assertEquals(0, posted)

            // Background: posts once
            inFrontNow = false
            assertTrue(SomethingNew.tell(listOf("q:123")))
            assertEquals(1, posted)

            SomethingNew.clearDelivered()
            assertEquals(1, cleared)
        } finally {
            tmp.delete()
            SomethingNew.inFront = { false }
        }
    }

    @Test
    fun newPeekLineExtractsOuterPubkey() {
        val sec = NostrCrypto.newKey()
        val pub = NostrCrypto.publicKey(sec)
        val wrap = NostrEvent.giftWrapped("{\"ok\":true}", pub, customWrapKey = sec)
        val raw = "[\"EVENT\",\"sub1\",${NostrEvent.json(wrap)}]"
        val parsed = NewPeek.line(raw)
        assertTrue(parsed is NewPeek.Line.Event)
        val ev = parsed as NewPeek.Line.Event
        assertEquals(wrap.pubkey.lowercase(), ev.pub)
        assertEquals(wrap.id.lowercase(), ev.id)
    }
}
