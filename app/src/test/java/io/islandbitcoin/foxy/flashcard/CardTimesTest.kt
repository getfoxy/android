package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A test build's time for each command of a card's tap (CardTimes.kt; iOS FoxyTests/CardTimesTests.swift, ported case for
 * case): what is kept of a command and its answer, and that it is never their data.
 */
class CardTimesTest {
    private fun data(hex: String) = CardGate.bytes(hex) ?: ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    @Test
    fun whatIsKeptOfACommand() {
        val t = CardTimes()
        // SELECT, VERIFY_PIN sealed (its data is the PIN under the seal), a signature, a "not yet", a "keep holding", a card gone
        t.note(data("00a404000bf04341534855434152440100"), data("02039000"), 0.0171)
        t.note(data("b040010052" + "ab".repeat(82)), data("9000"), 0.1329)
        t.note(data("b024000040"), data("cd".repeat(64) + "9000"), 0.6101)
        t.note(data("b024000040"), data("00059000"), 0.488)
        t.note(data("b04300004d" + "ef".repeat(77)), data("6a98"), 0.8)
        t.note(data("b022020003010203"), null, 0.05)
        assertEquals(listOf(
            CardTimes.Entry(0xa4, 0x04, 0x9000, 17.1, CardTimes.Kind.WORK),
            CardTimes.Entry(0x40, 0x01, 0x9000, 132.9, CardTimes.Kind.WORK),
            CardTimes.Entry(0x24, 0x00, 0x9000, 610.1, CardTimes.Kind.WORK),
            CardTimes.Entry(0x24, 0x00, 0x9000, 488.0, CardTimes.Kind.NOT_YET),
            CardTimes.Entry(0x43, 0x00, 0x6a98, 800.0, CardTimes.Kind.HOLD),
            CardTimes.Entry(0x22, 0x02, null, 50.0, CardTimes.Kind.WORK),
        ), t.list)
        t.lookedAgain()
        val json = t.json()
        // the page's form: numbers, the status word, the time and the kind, and nothing of either side's data
        val read = Json.parse(json) as Map<*, *>
        assertEquals(1.0, read["looks"])
        val rows = read["c"] as List<*>
        assertEquals(6, rows.size)
        assertEquals(0x40.toDouble(), (rows[1] as List<*>)[0])
        assertEquals("9000", (rows[1] as List<*>)[2])
        assertEquals("not-yet", (rows[3] as List<*>)[4])
        assertEquals("", (rows[5] as List<*>)[2])
        assertEquals(17.1, (rows[0] as List<*>)[3])
        for (secret in listOf("abab", "cdcd", "efef", "0005", "f04341")) assertFalse(secret, json.contains(secret))
    }

    @Test
    fun atMostSoMany() {
        val t = CardTimes()
        repeat(CardTimes.MOST + 10) { t.note(data("b001040000"), data("9000"), 0.01) }
        assertEquals(CardTimes.MOST, t.list.size)
        // a command too short to name is not kept
        val u = CardTimes()
        u.note(data("b001"), data("9000"), 0.01)
        assertTrue(u.list.isEmpty())
        assertEquals("{\"c\":[],\"looks\":0}", u.json())
    }
}
