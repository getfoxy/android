package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The store's gate (StoreGate) against fixtures/native-store.json, the vectors
 * the iOS app's gate and its JavaScript stand-in run too, so the three cannot
 * drift (Foxy/WebStore/StoreGate.swift, FoxyTests/StoreGateTests.swift).
 */
@Suppress("UNCHECKED_CAST")
class StoreGateTest {
    private val vectors = TestSupport.fixture("native-store.json") as Map<String, Any?>

    @Test
    fun theFreeListIsTheVectorsAndTheBridgeDocument() {
        assertEquals(vectors["free"], StoreGate.FREE)
        assertEquals((vectors["neverWait"] as List<String>).toSet(), StoreGate.NEVER_WAIT)
        assertEquals(vectors["refusal"], StoreGate.REFUSAL)
        assertEquals(vectors["deadlineMarginMs"], StoreGate.DEADLINE_MARGIN_MS.toDouble())
        // docs/BRIDGE.md, "The native store": the table of free actions, each with its reason
        val doc = File("../docs/BRIDGE.md").readText()
        val start = doc.indexOf("Free at the store's door")
        assertTrue("docs/BRIDGE.md has the free table", start >= 0)
        val end = doc.indexOf("Every other action is gated", start)
        assertTrue(end > start)
        val documented = LinkedHashMap<String, String>()
        for (line in doc.substring(start, end).lines()) {
            val cells = line.split("|").map { it.trim() }
            if (cells.size < 4 || !cells[1].startsWith("`") || !cells[1].endsWith("`")) continue
            documented[cells[1].trim('`')] = cells[2]
        }
        assertEquals("docs/BRIDGE.md's free actions and StoreGate.FREE differ", StoreGate.FREE, documented)
    }

    @Test
    fun everyFreeActionIsAnActionAndEveryOtherActionIsGated() {
        val bridge = FoxyBridge(FakeHost(), { error("no seed here") as SeedEnvironment }, { it.run() }, false)
        for (name in StoreGate.FREE.keys) assertTrue("$name is free and is not an action", name in bridge.handlers)
        val gated = bridge.handlers.keys.filter { !StoreGate.isFree(it) }.toSet()
        // the 97 actions of the contract, storePut among them (Build 27: cardOwnerC, cardSecretKeep and cardSecretRead, all gated;
        // d7a00a41: betaStep and betaReports, gated as iOS's StoreGate.swift leaves them; b19: cardMailLook, not among iOS's
        // free actions either; 2dd2b216: cardTimes, gated, as iOS's StoreGate.swift does not free it; build 3: cardAuthNonce gated,
        // nameFieldStart and nameFieldStop free, as iOS's; iOS cc1c88a7: cardOwnerNeedsProof gated, as iOS's StoreGate.swift
        // leaves it; PERF-CARD-13: cardTapReady, gated; iOS a09bf299: onionOpen and onionDrop, and iOS 439258b6, instant pay:
        // mintQuoteSubscribe and mintQuoteUnsubscribe, all gated, as iOS's StoreGate.swift leaves them; iOS 36b8a82b: pasteStart
        // and pasteStop gone, both free): 84 gated, 22 free
        // iOS Build 29: mintStop, gated; Build 31: qrBoxAsk, qrNotePost, cardViewKey; Build 34: problemReport (served, P3) and
        // somethingNew (a stub here), each gated as iOS's StoreGate.swift leaves them
        // iOS Build 35: reqKeyKeep, reqKeyDrop, reqInboxOpen, reqInboxClose, all gated as iOS's StoreGate.swift leaves them
        assertEquals(116, bridge.handlers.size)
        assertEquals(94, gated.size)
        for (name in listOf("mintRequest", "nostrSend", "onionPost", "onionOpen", "onionDrop", "cardSend", "tapSend", "seedWipe", "httpsPost", "share", "copy",
            "mintQuoteSubscribe", "mintQuoteUnsubscribe")) {
            assertTrue("$name is gated", name in gated)
        }
    }

    @Test
    fun theVectors() {
        val scenarios = vectors["gate"] as List<Map<String, Any?>>
        assertTrue(scenarios.size > 20)
        for (s in scenarios) {
            val name = s["name"] as String
            val gate = StoreGate(StoreGate.Mode.of((s["mode"] as Double).toInt()))
            val events = ArrayList<String>()
            var now = 0.0
            for (step in s["steps"] as List<Map<String, Any?>>) {
                (step["at"] as? Double)?.let { now = it }
                fun n(k: String) = (step[k] as Double).toInt()
                when (step["do"]) {
                    "page" -> gate.newPage()
                    "gone" -> gate.pageGone()
                    "put" -> {
                        val word = when (gate.put(n("gen"), n("seq"))) {
                            BatchOrder.Put.Accept -> "accept"
                            BatchOrder.Put.Stale -> "stale"
                            BatchOrder.Put.Ignored -> "ignored"
                            is BatchOrder.Put.Broken -> "broken"
                        }
                        assertEquals("$name: put $step", step["expect"], word)
                    }
                    "msg", "haptic" -> {
                        val id = step["id"] as String
                        val m = StoreGate.Message(if (step["do"] == "haptic") null else step["action"] as String, id,
                            (step["w"] as? Double)?.toInt(), step["dl"] as? Double, (step["wg"] as? Double)?.toInt())
                        gate.arrive(m, now, { events.add("run $id") }, { events.add("refuse $id") })
                    }
                    "durable" -> gate.durable(n("gen"), n("seq"), now)
                    "tick" -> gate.tick(now)
                    "landed" -> gate.landed()
                    "stall" -> gate.stall("test")
                    "broke" -> gate.broke("test")
                    else -> error("$name: a step this test does not know: $step")
                }
            }
            assertEquals(name, s["events"], events)
            if (s.containsKey("down")) {
                val got = when (gate.down) { is StoreGate.Down.Stalled -> "stalled"; is StoreGate.Down.Broken -> "broken"; null -> null }
                assertEquals("$name: down", s["down"], got)
            }
            (s["held"] as? Double)?.let { assertEquals(name, it.toInt(), gate.heldCount) }
            if (s["copying"] == "stopped") assertNotNull(name, gate.copyingStopped)
            (s["stats"] as? Map<String, Map<String, Double>>)?.let { stats ->
                val want = stats.mapValues { (_, o) ->
                    StoreGate.Stat(o.getValue("count").toInt(), o.getValue("longestMs"), o.getValue("over50").toInt(), o.getValue("over250").toInt())
                }
                assertEquals("$name: stats", want, gate.stats)
            }
        }
    }
}
