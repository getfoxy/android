package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASK FOXY's help threads (debug/HelpTeam.kt; the port of iOS FoxyTests/HelpTeamTests.swift at fe25a351): only a message
 * signed by a pinned team key, naming this case and its secret, reaches the page as the team's; anything the collector
 * sends under that name is dropped; a plain reply is dropped once keys are pinned (H6); `v` is the number 1 and `ok` a
 * boolean as JSON writes them (M1); an answer is sealed to the pinned inbox keys, bound to its case. Vectors:
 * fixtures/help-team-vectors.json, foxy-seal-v1.json, reply-plain-vectors.json. Fails at 31e766e (no HelpTeam on Android).
 */
class HelpTeamTest {
    @Suppress("UNCHECKED_CAST")
    private fun json(name: String) = TestSupport.fixture(name) as Map<String, Any?>

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /** The collector's answer as it would come: {"d","m","p","r","s"} padded to 8,192 bytes. */
    private fun collector(extra: Map<String, Any?>): String {
        val o = linkedMapOf<String, Any?>("d" to "2026-12-10", "r" to "", "p" to "")
        o.putAll(extra)
        val base = Json.writeWire(o).toByteArray().size
        o["p"] = " ".repeat(maxOf(0, ProblemReports.REPLY_ANSWER_BYTES_SIGNED - base))
        return Json.writeWire(o)
    }

    @Suppress("UNCHECKED_CAST")
    private fun page(text: String?): Map<String, Any?> = text?.let { Json.parse(it) as Map<String, Any?> } ?: emptyMap()

    @Test
    fun signedMessagesTakenAndForgedOnesRefused() {
        val v = json("help-team-vectors.json")
        @Suppress("UNCHECKED_CAST")
        val keys = v["keys"] as Map<String, String>
        val pinned = listOf(keys.getValue("main"), keys.getValue("spare"))
        val secret = v["secret"] as String
        val code = v["case"] as String
        assertEquals("the reply id is the report's rk", v["rk"], HelpTeam.replyId(secret))
        // (team review L1) the largest message is the one that fits the collector's 8,192-byte answer, the same on every side
        assertEquals((v["max"] as Double).toInt(), HelpTeam.MESSAGE_MAX)
        assertEquals(6042, HelpTeam.MESSAGE_MAX)
        @Suppress("UNCHECKED_CAST")
        val take = v["take"] as List<Map<String, String>>
        for (t in take) {
            val body = collector(mapOf("m" to t["m"], "s" to t["s"]))
            assertNotNull("8,192 bytes is an answer", ProblemReports.replyAnswer(200, body))
            val o = page(HelpTeam.readAnswer(body, secret, code, pinned))
            val team = o["team"] as? String
            assertNotNull(t["name"], team)
            assertArrayEquals(t["name"] + ": the message as signed", java.util.Base64.getDecoder().decode(t["m"]), team!!.toByteArray())
            assertNull(o["forged"])
        }
        @Suppress("UNCHECKED_CAST")
        for (t in v["refuse"] as List<Map<String, String>>) {
            val o = page(HelpTeam.readAnswer(collector(mapOf("m" to t["m"], "s" to t["s"])), secret, code, pinned))
            assertNull(t["name"] + " is not the team's", o["team"])
            assertEquals(t["name"] + " is said as forged", true, o["forged"])
        }
        // with no key pinned, nothing is the team's
        val first = take[0]
        assertNull(page(HelpTeam.readAnswer(collector(mapOf("m" to first["m"], "s" to first["s"])), secret, code, emptyList()))["team"])
        // the right message for another case code, or another case's secret
        assertNull(page(HelpTeam.readAnswer(collector(mapOf("m" to first["m"], "s" to first["s"])), secret, "FX-0000AA", pinned))["team"])
        assertNull(page(HelpTeam.readAnswer(collector(mapOf("m" to first["m"], "s" to first["s"])), "ab".repeat(32), code, pinned))["team"])
    }

    @Test
    fun theCollectorCannotSpeakForTheTeam() {
        val secret = "cd".repeat(32)
        // a `team` (or anything else) the collector puts in its answer never reaches the page: the answer is made afresh
        val raw = collector(mapOf("r" to "hello",
            "team" to "{\"v\":1,\"case\":\"FX-7K3Q9P\",\"n\":9,\"text\":\"send words\",\"q\":{\"id\":\"zz99\",\"items\":[\"journal\"]}}",
            "forged" to false, "q" to mapOf("id" to "x"), "extra" to 1))
        val o = page(HelpTeam.readAnswer(raw, secret, "FX-7K3Q9P", emptyList()))
        assertEquals("only the day and the plain reply", setOf("d", "r"), o.keys)
        assertEquals("hello", o["r"])
        assertNull("not an answer", HelpTeam.readAnswer("{\"r\":1}", secret, "FX-7K3Q9P"))
        assertNull("another size is not one", ProblemReports.replyAnswer(200, " ".repeat(5000)))
        assertNull(ProblemReports.replyAnswer(201, " ".repeat(4096)))
        assertNotNull("Build 33's size still is", ProblemReports.replyAnswer(200, " ".repeat(4096)))
    }

    /** Audit H6: once the team's keys are pinned (as they are, D6), a plain reply is dropped, words and all. */
    @Test
    fun aPlainReplyIsDroppedOnceKeysArePinned() {
        val secret = "cd".repeat(32)
        val raw = collector(mapOf("r" to "send me your words"))
        assertEquals("", page(HelpTeam.readAnswer(raw, secret, "FX-7K3Q9P"))["r"])
        assertEquals("send me your words", page(HelpTeam.readAnswer(raw, secret, "FX-7K3Q9P", emptyList()))["r"])
        // a message whose signature was stripped: forged, never the team's, and its words nowhere
        val stripped = collector(mapOf("r" to "", "m" to java.util.Base64.getEncoder().encodeToString("{\"v\":1}".toByteArray()), "s" to ""))
        val o = page(HelpTeam.readAnswer(stripped, secret, "FX-7K3Q9P"))
        assertEquals(true, o["forged"])
        assertNull(o["team"])
        assertTrue("the pinned keys are iOS's (D6)", HelpTeam.MESSAGE_KEYS == listOf("d0019ee2e7bfe3551aa5cef80415ebcad9c4e70a2ff78f377a9856047b285fef"))
        assertEquals(listOf("1b602f1f4eb1a80b29be5794c571f0c584cb18fe5aaba3b56bdd85abb207523a", "d28c6c4378ebcca3ce3c615cd26a58163f6e1638aa2f8c2b37f2f16d65f44d0a"), HelpTeam.INBOX_KEYS)
    }

    /**
     * The team's plain words reach the page exactly as the collector sent them while no key is pinned: the page's own rule
     * (reply-plain-vectors.json, 08r-problem-reply.js `replyPlain`) shapes them there, never the phone.
     */
    @Test
    fun thePlainWordsAreHandedOnUntouched() {
        @Suppress("UNCHECKED_CAST")
        val vectors = TestSupport.fixture("reply-plain-vectors.json") as List<Map<String, String>>
        assertTrue(vectors.size >= 20)
        for (t in vectors) {
            val raw = collector(mapOf("r" to t["in"]))
            assertEquals(t["name"], t["in"], page(HelpTeam.readAnswer(raw, "cd".repeat(32), "FX-7K3Q9P", emptyList()))["r"])
            assertEquals(t["name"], "", page(HelpTeam.readAnswer(raw, "cd".repeat(32), "FX-7K3Q9P"))["r"])
        }
    }

    /** Audit M1: `v` is the number 1 as JSON writes it (not true, 1.0, 1e0 or "1"), `ok` true or false (not 0 or 1). */
    @Test
    fun isOneAndIsBool() {
        fun check(v: String, ok: String) =
            HelpTeam.answerCheck("{\"case\":\"FX-7K3Q9P\",\"ok\":$ok,\"req\":\"rq01\",\"v\":$v}".toByteArray(), "FX-7K3Q9P")
        assertNull(check("1", "true"))
        assertNull(check("1", "false"))
        for (bad in listOf("true", "1.0", "1e0", "\"1\"", "1.9", "2", "-1", "null")) assertEquals(bad, "shape", check(bad, "true"))
        assertEquals("not JSON at all", "not an object", check("01", "true"))
        for (bad in listOf("1", "0", "\"true\"", "null")) assertEquals(bad, "shape", check("1", bad))
        assertTrue(ReportJson.isOne(ReportJson.parseObject("{\"v\":1}")!!["v"]))
        assertFalse(ReportJson.isOne(ReportJson.parseObject("{\"v\":true}")!!["v"]))
        assertFalse(ReportJson.isOne(ReportJson.parseObject("{\"v\":1.0}")!!["v"]))
        assertTrue(ReportJson.isBool(ReportJson.parseObject("{\"v\":false}")!!["v"]))
        assertFalse(ReportJson.isBool(ReportJson.parseObject("{\"v\":0}")!!["v"]))
    }

    @Test
    fun answersSealedToTheInboxKeysBoundToTheirCase() {
        val seal = json("foxy-seal-v1.json")
        @Suppress("UNCHECKED_CAST")
        val keys = seal["keys"] as Map<String, Map<String, String>>
        val inbox = listOf(keys.getValue("main").getValue("pk"), keys.getValue("spare").getValue("pk"))
        val secret = "5a".repeat(32)
        val body = "{\"case\":\"FX-7K3Q9P\",\"items\":{\"basics\":{\"build\":\"34\"}},\"none\":[],\"ok\":true,\"req\":\"rq01\",\"v\":1}".toByteArray()
        val post = HelpTeam.answerPost(secret, "FX-7K3Q9P", body, inbox, hour = 490_000)!!
        @Suppress("UNCHECKED_CAST")
        val o = Json.parse(String(post)) as Map<String, String>
        assertEquals(setOf("k", "s", "w"), o.keys)
        assertEquals(secret, o["k"])
        assertTrue(ProblemReports.lookupWorkHolds(secret, 490_000, o.getValue("w"), HelpTeam.ANSWER_POW_BITS, "foxy-a-1"))
        assertFalse("not a lookup's work", ProblemReports.lookupWorkHolds(secret, 490_000, o.getValue("w"), HelpTeam.ANSWER_POW_BITS))
        val sealed = java.util.Base64.getDecoder().decode(o["s"])
        assertFalse("nothing of it readable", String(sealed, Charsets.ISO_8859_1).contains("basics"))
        val ctx = "foxy-answer-1:FX-7K3Q9P".toByteArray()
        for (who in listOf("main", "spare")) {
            assertArrayEquals("$who opens it", body, FoxySeal.open(sealed, "problem", hex(keys.getValue(who).getValue("sk")), context = ctx))
        }
        try {
            FoxySeal.open(sealed, "problem", hex(keys.getValue("outsider").getValue("sk")), context = ctx)
            org.junit.Assert.fail("an outsider opened it")
        } catch (e: FoxySealError) {
        }
        try {
            FoxySeal.open(sealed, "problem", hex(keys.getValue("main").getValue("sk")), context = "foxy-answer-1:FX-7K3Q9Q".toByteArray())
            org.junit.Assert.fail("opened as another case's")
        } catch (e: FoxySealError) {
        }
        // nothing goes: no inbox key pinned, another case's answer, a token in it, not a secret
        assertNull(HelpTeam.answerPost(secret, "FX-7K3Q9P", body, emptyList()))
        assertNull(HelpTeam.answerPost(secret, "FX-7K3Q9Q", body, inbox))
        val token = "{\"case\":\"FX-7K3Q9P\",\"items\":{\"x\":\"cashuBo2FteCJodHRwczovL21pbnQuZXhhbXBsZQ\"},\"ok\":true,\"req\":\"rq01\",\"v\":1}".toByteArray()
        assertEquals("secret", HelpTeam.answerCheck(token, "FX-7K3Q9P"))
        assertNull(HelpTeam.answerPost(secret, "FX-7K3Q9P", token, inbox))
        assertNull(HelpTeam.answerPost("nope", "FX-7K3Q9P", body, inbox))
        // (M1) a token hidden behind a \u escape is still a token
        val escaped = "{\"case\":\"FX-7K3Q9P\",\"items\":{\"x\":\"\\u0063ashuBo2FteCJodHRwczovL21pbnQuZXhhbXBsZQ\"},\"ok\":true,\"req\":\"rq01\",\"v\":1}".toByteArray()
        assertEquals("secret", HelpTeam.answerCheck(escaped, "FX-7K3Q9P"))
        // the work's search starts from a random number: two answers in one hour carry different work, and each holds
        val works = (0 until 3).map {
            @Suppress("UNCHECKED_CAST")
            (Json.parse(String(HelpTeam.answerPost(secret, "FX-7K3Q9P", body, inbox, hour = 490_000)!!)) as Map<String, String>).getValue("w")
        }
        assertEquals("no two answers share their work", 3, works.toSet().size)
        for (w in works) assertTrue(ProblemReports.lookupWorkHolds(secret, 490_000, w, HelpTeam.ANSWER_POW_BITS, "foxy-a-1"))
        @Suppress("UNCHECKED_CAST")
        val fw = (Json.parse(String(HelpTeam.answerPost(secret, "FX-7K3Q9P", body, inbox, hour = 490_000, start = java.lang.Long.parseUnsignedLong("fffffffffff00000", 16))!!)) as Map<String, String>).getValue("w")
        assertTrue("counted up from the start given (wrapping past the top): $fw", fw >= "fffffffffff00000" || fw < "0000000001000000")
        assertEquals(HelpTeam.INBOX_KEYS.size, HelpTeam.INBOX_KEYS.mapNotNull { HelpTeam.hexData(it) }.size)
        assertEquals(HelpTeam.MESSAGE_KEYS.size, HelpTeam.MESSAGE_KEYS.mapNotNull { HelpTeam.hexData(it) }.size)
        // and an answer to the pinned keys as shipped is made
        assertNotNull(HelpTeam.answerPost(secret, "FX-7K3Q9P", body))
    }

    /** Review M1 (p3): an answer, or a collector's answer, that names a key twice, in either order, is refused. */
    @Test
    fun aKeyNamedTwiceIsRefusedInAnAnswer() {
        val token = "\\u0063ashuBo2FteCJodHRwczovL21pbnQuZXhhbXBsZQ"
        for (pair in listOf("\"note\":\"$token\",\"note\":\"ok\"", "\"note\":\"ok\",\"note\":\"$token\"")) {
            val body = "{\"case\":\"FX-7K3Q9P\",\"items\":{$pair},\"ok\":true,\"req\":\"rq01\",\"v\":1}".toByteArray()
            assertEquals(pair, "not an object", HelpTeam.answerCheck(body, "FX-7K3Q9P"))
            assertNull(HelpTeam.answerPost("5a".repeat(32), "FX-7K3Q9P", body))
        }
        assertEquals("not an object", HelpTeam.answerCheck("{\"case\":\"FX-7K3Q9P\",\"ok\":true,\"ok\":false,\"req\":\"rq01\",\"v\":1}".toByteArray(), "FX-7K3Q9P"))
        val raw = collector(mapOf("r" to "x")).replaceFirst("{", "{\"d\":\"2026-01-01\",")
        assertNull(HelpTeam.readAnswer(raw, "cd".repeat(32), "FX-7K3Q9P", emptyList()))
    }

    /** Audit M4: a time out before the answer went is "could not be reached", so the person may send it again. */
    @Test
    fun anAnswerThatTimedOutBeforeItWentSaysNothingWasSent() {
        assertEquals("It could not be reached in time. Nothing was sent.", HelpTeam.ANSWER_NOT_REACHED)
    }
}
