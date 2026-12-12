package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REPORT A PROBLEM's phone check (debug/ProblemReports.kt; the port of iOS FoxyTests/ProblemReportsTests.swift at
 * fe25a351): only a report of the page's shape goes, to the beta collector's onion at /p, and never one holding a token,
 * a key or an invoice, as written or behind an escape (M1); the lookups' work; the two minutes kept from a beta batch; a
 * screen's watch. And the collector's own vectors (fixtures/problem-vectors.json): what the collector takes, the phone
 * takes too. Fails at 31e766e (no ProblemReports on Android).
 */
class ProblemReportsTest {
    companion object {
        private val pows = HashMap<String, String>()
    }

    private fun pow(code: String): String = pows.getOrPut(code) {
        var n = 0
        while (!ProblemReports.powHolds(code, n.toString())) n++
        n.toString()
    }

    private fun body(change: (MutableMap<String, Any?>) -> Unit = {}): ByteArray {
        val code = "FX-7K3Q9M"
        val o = linkedMapOf<String, Any?>(
            "v" to 1, "case" to code, "pow" to pow(code), "from" to "menu", "text" to "my payment is stuck", "rk" to "e3".repeat(32),
            "app" to mapOf("build" to "33", "ios" to "26", "lang" to "en", "page" to "be2bd8de", "phone" to "iPhone17,1"),
            "path" to emptyList<String>(), "answers" to emptyMap<String, Any?>(), "notes" to emptyList<String>(), "pasted" to null,
            "payment" to null, "journal" to null,
        )
        change(o)
        return Json.write(o).toByteArray()
    }

    @Test
    fun aReportOfThePagesShapeGoes() = assertNull(ProblemReports.check(body()))

    @Test
    fun theAddressIsTheBetaCollectorsOnionAtP() {
        val host = "x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion"
        assertEquals("http://$host/p", ProblemReports.destinationURL(ProblemReports.BETA_DESTINATION))
        assertEquals("http://$host/q", ProblemReports.replyURL(ProblemReports.BETA_DESTINATION))
        assertEquals("http://$host/a", HelpTeam.answerURL(ProblemReports.BETA_DESTINATION))
        assertNull("no beta address, no report address", ProblemReports.destinationURL(""))
        assertNull("never a clear-net address", ProblemReports.destinationURL("https://example.com/r"))
        assertNull("never another path", ProblemReports.destinationURL("http://$host/x"))
        assertNull("never a user", ProblemReports.destinationURL("http://u@$host/r"))
        assertNull("never another port", ProblemReports.destinationURL("http://$host:81/r"))
        assertEquals("http://$host/p", ProblemReports.destinationURL("http://$host:80/r"))
        assertNull("no beta address, no lookup", ProblemReports.replyURL(""))
        assertNull(ProblemReports.replyURL("https://example.com/r"))
        // D9: only a Debug build may name a test collector; this build names none unless asked at build time
        assertTrue(BuildConfig.PROBLEM_TEST_DESTINATION.isEmpty() || BuildConfig.DEBUG)
        if (BuildConfig.PROBLEM_TEST_DESTINATION.isEmpty()) assertEquals(ProblemReports.BETA_DESTINATION, ProblemReports.destination)
    }

    @Test
    fun anExtraFieldIsRefused() {
        assertEquals("field balance", ProblemReports.check(body { it["balance"] = 50000 }))
        assertEquals("field words", ProblemReports.check(body { it["words"] = "abandon ability" }))
    }

    @Test
    fun theShapesOfSecretsAreRefusedAnywhere() {
        val token = "cashuBo2FteBtodHRwczovL21pbnQubWluaWJpdHMuY2FzaGFhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEBYXN4QDdj"
        assertEquals("secret", ProblemReports.check(body { it["text"] = "here $token" }))
        assertEquals("secret", ProblemReports.check(body { it["answers"] = mapOf("pasted" to "lnbc2500u1pvjluezpp5qqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqypq") }))
        assertEquals("secret", ProblemReports.check(body { it["text"] = "nsec1" + "q".repeat(58) }))
        // ICU's (?i) as NSRegularExpression has it: an invoice in capitals too
        assertEquals("secret", ProblemReports.check(body { it["text"] = "LNBC2500U1PVJLUEZPP5QQQSYQCYQ5RQWZQFQQQSYQCYQ5RQWZQFQQ" }))
    }

    /** Audit M1: a secret behind a \u escape, in a key, or nested past 32 levels is still refused. */
    @Test
    fun aSecretBehindAnEscapeOrInAKeyOrTooDeepIsRefused() {
        val token = "cashuBo2FteBtodHRwczovL21pbnQubWluaWJpdHMuY2FzaGFhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEBYXN4QDdj"
        val plain = String(body { it["text"] = "here XTOKEN" })
        assertEquals("secret", ProblemReports.check(plain.replace("XTOKEN", "\\u0063" + token.drop(1)).toByteArray()))
        assertEquals("secret", ProblemReports.check(body { it["answers"] = mapOf(token to true) }))
        var deep: Any? = "x"
        repeat(33) { deep = listOf(deep) }
        assertEquals("secret", ProblemReports.check(body { it["journal"] = deep }))
        var fine: Any? = "x"
        repeat(30) { fine = listOf(fine) }
        assertNull(ProblemReports.check(body { it["journal"] = fine }))
        // no pattern runs across two strings joined
        assertNull(ProblemReports.check(body { it["notes"] = listOf("cashuB", "o2FteBtodHRwczovL21pbnQubWluaWJpdHMuY2FzaGFh") }))
    }

    /**
     * Review M1 (p3): a key named twice, in either order and at any depth, is refused whole: Apple's JSONSerialization keeps
     * the first copy, a reader that kept the last let an escaped token through beside a harmless copy.
     */
    @Test
    fun aKeyNamedTwiceIsRefusedAtAnyDepth() {
        val token = "\\u0063ashuBo2FteBtodHRwczovL21pbnQubWluaWJpdHMuY2FzaGFh"
        val plain = String(body())
        val first = plain.replace("\"text\":\"my payment is stuck\"", "\"text\":\"$token\",\"text\":\"ok\"")
        val last = plain.replace("\"text\":\"my payment is stuck\"", "\"text\":\"ok\",\"text\":\"$token\"")
        assertTrue(first != plain && last != plain)
        assertEquals("not an object", ProblemReports.check(first.toByteArray()))
        assertEquals("not an object", ProblemReports.check(last.toByteArray()))
        val deep = String(body { it["answers"] = mapOf("q1" to "a") }).replace("\"q1\":\"a\"", "\"q1\":\"a\",\"q1\":\"b\"")
        assertEquals("not an object", ProblemReports.check(deep.toByteArray()))
        assertNull(ReportJson.parseObject("{\"a\":{\"b\":1,\"b\":2}}"))
        assertNull(ReportJson.parseObject("[{\"b\":1,\"b\":2}]".let { "{\"x\":$it}" }))
    }

    @Test
    fun theReplyKeysIdIsNeededAndOfItsShape() {
        assertEquals("rk", ProblemReports.check(body { it.remove("rk") }))
        assertEquals("rk", ProblemReports.check(body { it["rk"] = "E3".repeat(32) }))
        assertEquals("rk", ProblemReports.check(body { it["rk"] = "e3".repeat(31) }))
    }

    /** The reply's lookup carries the case's secret and its proof of work alone, in a body of one size, to /q. */
    @Test
    fun theReplyLookupCarriesTheSecretAndItsWorkAloneToQ() {
        val key = "ab".repeat(32)
        val lookup = ProblemReports.replyLookup(key, 493_000, isBeta = true, start = 0)
        // the shared vector: FoxyBeta server/test/reply.test.js holds the same work for the same secret and hour
        assertEquals("{\"k\":\"$key\",\"w\":\"000000000004bd3b\"}", lookup?.let { String(it) })
        assertEquals(95, lookup?.size)
        assertNull("never another shape", ProblemReports.replyLookup("AB".repeat(32), isBeta = true))
        assertNull("never anything beside it", ProblemReports.replyLookup("$key\",\"x\":\"1", isBeta = true))
        assertNull(ProblemReports.replyLookup("", isBeta = true))
        val full = " ".repeat(4096)
        assertEquals(full, ProblemReports.replyAnswer(200, full))
        assertNull("only the collector's one size", ProblemReports.replyAnswer(200, "{}"))
        assertNull(ProblemReports.replyAnswer(400, full))
        assertEquals(" ".repeat(8192), ProblemReports.replyAnswer(200, " ".repeat(8192)))
        // bytes, not characters
        assertNull(ProblemReports.replyAnswer(200, "é".repeat(3000)))
    }

    @Test
    fun everyPlaceAReportComesFromGoesTheChatIncluded() {
        for (from in listOf("menu", "payment", "findlost", "chat")) assertNull(from, ProblemReports.check(body { it["from"] = from }))
    }

    @Test
    fun caseCodeProofOfWorkSizeAndVersion() {
        assertEquals("no I in a case code", "case", ProblemReports.check(body { it["case"] = "FX-7K3Q9I" }))
        assertEquals("pow", ProblemReports.check(body { it["pow"] = "x" }))
        assertEquals("version", ProblemReports.check(body { it["v"] = 2 }))
        assertEquals("version", ProblemReports.check(body { it["v"] = true }))
        assertEquals("version", ProblemReports.check(body { it["v"] = "1" }))
        assertEquals("version", ProblemReports.check(String(body()).replace("\"v\":1", "\"v\":1.0").toByteArray()))
        assertEquals("from", ProblemReports.check(body { it["from"] = "elsewhere" }))
        assertEquals("text", ProblemReports.check(body { it["text"] = "a".repeat(601) }))
        assertNull(ProblemReports.check(body { it["text"] = "a".repeat(600) }))
        // characters a person sees, as Swift counts them: 600 accented letters written in two code points each go
        assertNull(ProblemReports.check(body { it["text"] = "é".repeat(600) }))
        assertEquals("too large", ProblemReports.check(body { it["path"] = List(70_000) { "x" } }))
        assertEquals("not an object", ProblemReports.check("[1]".toByteArray()))
        assertEquals("empty", ProblemReports.check(ByteArray(0)))
        assertEquals("not text", ProblemReports.check(byteArrayOf(0x7b, 0xff.toByte(), 0x7d)))
    }

    @Test
    fun theProofOfWorkIsTwentyBits() {
        assertEquals(20, ProblemReports.POW_BITS)
        val code = "FX-7K3Q9M"
        var n = 0
        while (true) {
            val bits = ProblemReports.leadingZeroBits(ProblemReports.sha256("foxy-problem-1:$code:$n".toByteArray()))
            if (bits in 16..19) break
            n++
        }
        assertFalse(ProblemReports.powHolds(code, n.toString()))
    }

    @Test
    fun theAppStoreSwitchIsOneNamedLine() {
        assertTrue(ProblemReports.ALLOW_ON_APP_STORE)
        assertTrue(ProblemReports.maySend(isBeta = true, allowOnAppStore = false))
        assertTrue(ProblemReports.maySend(isBeta = false, allowOnAppStore = true))
        assertFalse(ProblemReports.maySend(isBeta = false, allowOnAppStore = false))
    }

    /** Two lookups of one case in one hour carry different work, each holding (the collector refuses work it has seen). */
    @Test
    fun twoLookupsOfOneCaseInOneHourCarryDifferentWork() {
        val key = "ab".repeat(32)
        val works = (0 until 4).map {
            val d = ProblemReports.replyLookup(key, 493_000, isBeta = true)!!
            assertEquals(95, d.size)
            @Suppress("UNCHECKED_CAST")
            val o = Json.parse(String(d)) as Map<String, String>
            assertEquals(setOf("k", "w"), o.keys)
            o.getValue("w")
        }
        assertEquals("each lookup its own work: $works", 4, works.toSet().size)
        for (w in works) assertTrue(ProblemReports.lookupWorkHolds(key, 493_000, w))
    }

    @Test
    fun theReplyLookupFollowsTheAppStoreSwitch() {
        val key = "cd".repeat(32)
        assertNull(ProblemReports.replyLookup(key, 1, isBeta = false, allowOnAppStore = false))
        assertNotNull(ProblemReports.replyLookup(key, 1, isBeta = false, allowOnAppStore = true))
        assertNotNull(ProblemReports.replyLookup(key, 1, isBeta = true, allowOnAppStore = false))
    }

    @Test
    fun theLookupsWorkIsEighteenBitsAndQuick() {
        assertEquals(18, ProblemReports.LOOKUP_POW_BITS)
        val key = "ab".repeat(32)
        assertTrue(ProblemReports.lookupWorkHolds(key, 493_000, "000000000004bd3b"))
        assertFalse("another hour, another work", ProblemReports.lookupWorkHolds(key, 493_001, "000000000004bd3b"))
        assertFalse(ProblemReports.lookupWorkHolds(key, 493_000, "000000000004BD3B"))
        val runs = 12
        val started = System.nanoTime()
        for (i in 0 until runs) {
            val k = "%02x".format(i + 16).repeat(32)
            val w = ProblemReports.lookupWork(k, 493_000L + i)
            assertTrue(ProblemReports.lookupWorkHolds(k, 493_000L + i, w))
        }
        val ms = (System.nanoTime() - started) / 1_000_000 / runs
        println("lookup work: $ms ms on average over $runs")
        assertTrue("$ms ms", ms < 500)
        assertEquals(493_000L, ProblemReports.lookupHour(493_000L * 3_600_000 + 3_599_999))
    }

    /** A screen's watch: one circuit for the visit, bound to its first case, ended with the screen, never while money moves. */
    @Test
    fun aWatchKeepsOneCircuitToOneCaseAndEndsWithTheScreen() {
        val w = ReplyWatches()
        assertTrue(ReplyWatches.isLabel("0123456789abcdef"))
        for (bad in listOf("", "0123456789ABCDEF", "0123456789abcde", "0123456789abcdef0", "reply-0123456789")) assertFalse(bad, ReplyWatches.isLabel(bad))
        assertEquals("reply-w-0123456789abcdef", w.circuit("0123456789abcdef", "FX-AB12CD"))
        assertEquals("reply-w-0123456789abcdef", w.circuit("0123456789abcdef", "FX-AB12CD"))
        assertNull("never a second case on one circuit", w.circuit("0123456789abcdef", "FX-7K3Q9M"))
        assertNull(w.circuit("0123456789ABCDEF", "FX-AB12CD"))
        assertNull(w.circuit("1123456789abcdef", "not a code"))
        assertTrue(w.mayPost("0123456789abcdef", moneyOut = false, cardUp = false))
        assertFalse(w.mayPost("0123456789abcdef", moneyOut = true, cardUp = false))
        assertFalse(w.mayPost("0123456789abcdef", moneyOut = false, cardUp = true))
        assertEquals("reply-w-0123456789abcdef", w.end("0123456789abcdef"))
        assertFalse(w.mayPost("0123456789abcdef", moneyOut = false, cardUp = false))
        assertNull("an ended watch is never asked on again", w.circuit("0123456789abcdef", "FX-AB12CD"))
        assertNull("a watch never begun: nothing to close", w.end("fedcba9876543210"))
        for (i in 0 until 1000) w.circuit("%016x".format(i + 1_000_000), "FX-AB12CD")
        assertTrue(w.count <= ReplyWatches.MOST)
    }

    /** Review M1: a lookup and a beta batch never within two minutes of each other, either side; a report noted as it goes. */
    @Test
    fun lookupsReportsAndBetaBatchesKeepTwoMinutesApart() {
        val t0 = 2_000_000_000_000L
        val a = OnionSpacing()
        assertTrue(a.replyClaim(t0))
        assertEquals(90.0, a.betaWait(t0 + 30_000), 0.001)
        assertEquals(0.0, a.betaWait(t0 + 120_000), 0.0)
        val b = OnionSpacing()
        b.betaTried(t0)
        assertFalse(b.replyClaim(t0 + 119_000))
        assertTrue(b.replyClaim(t0 + 121_000))
        val c = OnionSpacing()
        c.betaPlanned(t0 + 100_000)
        assertFalse(c.replyClaim(t0))
        c.betaPlanned(null)
        assertTrue(c.replyClaim(t0))
        val d = OnionSpacing()
        d.betaPlanned(t0 + 200_000)
        assertTrue(d.replyClaim(t0))
        assertEquals(0.0, d.betaWait(t0 + 200_000), 0.0)
        // a report (H7, R1): within two minutes after a batch it waits, noted only once it may go
        val e = OnionSpacing()
        e.betaTried(t0)
        assertEquals(70.0, e.reportClaim(t0 + 50_000), 0.001)
        assertEquals("Not yet: 70 s", ProblemReports.reportNotYet(e.reportClaim(t0 + 50_000)))
        assertEquals("Not yet: 1 s", ProblemReports.reportNotYet(0.2))
        assertEquals(0.0, e.reportClaim(t0 + 130_000), 0.0)
        assertEquals("a batch after it waits", 110.0, e.betaWait(t0 + 140_000), 0.001)
        // with no beta batch ever (Android, D5), a report always goes
        assertEquals(0.0, OnionSpacing().reportClaim(t0), 0.0)
        assertEquals("Not now: asked again later.", ProblemReports.REPLY_NOT_NOW)
    }

    /**
     * The collector's vectors (FoxyBeta test/fixtures/problem-vectors.json, made by the app's own page): every body the
     * collector takes, the phone takes too; one it refuses for a secret, a proof of work or its size, the phone refuses
     * for the same; a field off the list at the top, or no reply key, likewise. The rest (a value off a list deeper down)
     * are the collector's and the page's to hold.
     */
    @Test
    fun theCollectorsVectors() {
        @Suppress("UNCHECKED_CAST")
        val vectors = TestSupport.fixture("problem-vectors.json") as List<Map<String, String>>
        assertTrue(vectors.size >= 30)
        val started = System.nanoTime()
        for (t in vectors) {
            val name = t.getValue("name")
            val got = ProblemReports.check(t.getValue("body").toByteArray())
            when (t.getValue("reason")) {
                "" -> assertNull("$name: the collector takes it", got)
                "secret" -> assertEquals(name, "secret", got)
                "pow" -> assertEquals(name, "pow", got)
                "size" -> assertEquals(name, "too large", got)
                "keys" -> assertTrue("$name: $got", got == "rk" || got?.startsWith("field ") == true)
            }
        }
        println("problem vectors: ${vectors.size} checked in ${(System.nanoTime() - started) / 1_000_000} ms")
    }
}
