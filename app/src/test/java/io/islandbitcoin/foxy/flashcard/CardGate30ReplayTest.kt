package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CardOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The card program's software 3.0 and 3.1 recordings through the phone's gate (flashcard/CardGate.kt) and its tag's
 * reading (RotatingTag.kt), from fixtures copied from getfoxy/iOS (fixtures/README.md):
 *
 * - `flashcard-transcript-30.json` and `flashcard-transcript-31.json`, the 3.0 and 3.1 applets' own recordings: every
 *   SELECT is the Cashu Card's and its answer (03 00 or 03 01, 9000) is chosen; every other command the gate carries is
 *   one of its 36, and the only ones it refuses are the card repository's own test commands, none of which the page
 *   sends.
 * - `cashucard-vectors-30.json`, the card libraries' shared vectors: every command a receiver sends or reads is carried
 *   once the card is chosen, and the rotating tag's three addresses are this phone's to the byte.
 * - `flashcard-counts-23.json`, what the page says to a 2.3 card in its common flows (pinned in iOS's
 *   tests/flashcard-counts.js): every command of every flow is one the gate carries.
 */
@Suppress("UNCHECKED_CAST")
class CardGate30ReplayTest {
    private fun bytes(hex: String): ByteArray = CardGate.bytes(hex)!!

    /** What the card repository's own applet tests send that no phone does: the gate refuses each. */
    private val testOnly = setOf(0x12, 0x20, 0x21, 0x35, 0x50, 0x52)

    private fun recordingIsChosenAndCarried(file: String, minor: Int) {
        val transcript = TestSupport.fixture(file) as List<Map<String, Any?>>
        var selects = 0
        val carried = HashSet<Int>()
        val refused = HashSet<Int>()
        for (e in transcript) {
            val apdu = e["apdu"] as String
            if (apdu.isEmpty()) continue // a reset of the simulated card, not a command
            val command = bytes(apdu)
            if (apdu.startsWith("00a4")) {
                selects++
                assertEquals(apdu, CardGate.Command.Select, CardGate.read(command))
                val answer = bytes((e["data"] as String) + (e["sw"] as String))
                assertEquals("$file: the card says 03 0$minor", "030${minor}9000", CardGate.hex(answer))
                assertTrue("a 3.$minor card's answer to its choosing, ${CardGate.hex(answer)}, is chosen", CardGate.chosen(answer))
                continue
            }
            val ins = command[1].toInt() and 0xff
            if (CardGate.allows(command, selected = true)) carried.add(ins) else refused.add(ins)
        }
        assertEquals(30, selects)
        assertEquals("the gate refuses only the card repository's test commands", testOnly, refused)
        assertTrue("everything carried is one of the 36", CardGate.INSTRUCTIONS.containsAll(carried))
        // 3.0's REFRESH, LOAD_CHANGE and KEYSET_KEYS are in the recording, and carried
        assertTrue(carried.containsAll(listOf(0x53, 0x27, 0x38)))
    }

    @Test
    fun theThreeZeroRecordingIsChosenAndCarried() = recordingIsChosenAndCarried("flashcard-transcript-30.json", 0)

    /** 3.1 (the card program's D228 to D232: the wait a second a limit, the shorter holds) is the 3.0 wire answering 03 01. */
    @Test
    fun theThreeOneRecordingIsChosenAndCarried() = recordingIsChosenAndCarried("flashcard-transcript-31.json", 1)

    /**
     * The owner key's rule reads a card's GET_INFO by its length (CardOwner.limitsSeen): every answer of the 3.0 and
     * 3.1 recordings is one of the lengths it knows, the limits read from each long one, and a short one (the day's
     * alone, for a card before 1.3) read as nothing, since 3.x says 03 in its first byte (NEXT-PIN.md, b20 item 5).
     */
    @Test
    fun theThreeZeroCardsInfoIsReadAsTwoThreesIs() {
        for (file in listOf("flashcard-transcript-30.json", "flashcard-transcript-31.json")) {
            val transcript = TestSupport.fixture(file) as List<Map<String, Any?>>
            val infos = transcript.filter { (it["apdu"] as String).startsWith("b001") && it["sw"] == "9000" }.map { bytes(it["data"] as String) }
            assertTrue(file, infos.size > 50)
            for (info in infos) {
                assertTrue("$file: a GET_INFO of ${info.size} bytes", info.size in setOf(30, 42, 43, 51, 55, 59))
                assertEquals("its version", 0x03, info[0].toInt() and 0xff)
                if (info.size == 30) assertNull(CardOwner.limitsSeen(info, granted = true)) else assertNotNull(CardOwner.limitsSeen(info, granted = true))
            }
        }
    }

    @Test
    fun everyCommandAReceiverSendsIsCarried() {
        val v = TestSupport.fixture("cashucard-vectors-30.json") as Map<String, Any?>
        val exchanges = v["receiver_transcript"] as List<Map<String, Any?>>
        var chosen = 0
        for (e in exchanges) {
            val apdu = e["apdu"] as String
            if (apdu.isEmpty()) continue
            val command = bytes(apdu)
            assertTrue("$apdu is carried to a chosen card", CardGate.allows(command, selected = true))
            if (apdu.startsWith("00a4") && e["sw"] == "9000") {
                assertTrue("a 2.3 card's answer is chosen", CardGate.chosen(bytes((e["data"] as String) + "9000")))
                chosen++
            }
        }
        assertTrue(chosen > 0)
        val counts = v["receiver_transcript_counts"] as Map<String, Any?>
        for (ins in counts.keys.filter { it != "select" }) {
            assertTrue("$ins is one of the gate's", ins.toInt(16) in CardGate.INSTRUCTIONS)
        }
    }

    @Test
    fun theRotatingTagsAddressesAreThisPhones() {
        val v = TestSupport.fixture("cashucard-vectors-30.json") as Map<String, Any?>
        val tags = v["tag_address"] as List<Map<String, Any?>>
        assertEquals(3, tags.size)
        for (t in tags) {
            val c = bytes(t["c"] as String)
            assertEquals(t["K"], CardGate.hex(RotatingTag.key(c)))
            assertEquals(t["fragment"], RotatingTag.fragment(c, bytes(t["R"] as String)))
        }
    }

    @Test
    fun everyCommandOfThePagesTwoThreeFlowsIsCarried() {
        val flows = TestSupport.fixture("flashcard-counts-23.json") as Map<String, Any?>
        assertEquals(9, flows.size)
        for ((flow, list) in flows) {
            val said = (list as String).split(" ")
            assertNotNull(flow, said.firstOrNull())
            assertEquals("$flow begins with the choosing", "a4", said.first())
            for (one in said.filter { it != "a4" }) {
                assertTrue("$flow: $one is carried", one.substringBefore(".").toInt(16) in CardGate.INSTRUCTIONS)
            }
        }
    }
}
