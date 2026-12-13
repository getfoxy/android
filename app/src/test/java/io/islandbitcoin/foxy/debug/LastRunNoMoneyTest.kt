package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The record kept for the next launch (`foxy-lastrun.log`) holds no amount, no mint's address and no token in a release
 * build: its header says so, and so does docs/PRIVACY.md. Its tap lines and a request's payment lines are kept in every
 * build, and the page writes amounts and mints into them (`'[foxy] tap: they offer ' + q.sats + ' sats'`, `'… carried
 * from ' + body.mint`). Every one of the page's own lines of those shapes, read from core/web as it ships, is written
 * here with an amount, a mint's address or a host in each place the page puts a value, and none of them may come back
 * from the file. Fails at 0296d03.
 */
class LastRunNoMoneyTest {
    private val dir = TestSupport.tempDir("lastrun")
    private val core = File(System.getProperty("foxy.core") ?: "../core")

    @Before
    fun reset() = FieldLog.resetForTests()

    @After
    fun clean() {
        FieldLog.resetForTests()
        dir.deleteRecursively()
    }

    /** The values a line may carry in a place the page fills: amounts in its shapes, a mint's address, a host. */
    private val samples = listOf("21009", "21,009", "$210.09", "210.09", "https://mint.example.com/Bitcoin", "mint.example.com:3338",
        "testnut.cashu.space", "http://192.168.7.21:3338")

    /** What must not come back: each sample's figures and names. */
    private val never = listOf("21009", "21,009", "210.09", "mint.example", "testnut", "cashu.space", "192.168")

    /** A duration the page wrote (`within 21009s`, `21009ms`) is a time, and a share (`1.2% from the one this phone last saw`) a
     * difference between two prices: neither is an amount. */
    private val duration = Regex("(?:21009|21,009|210\\.09)(?=\\s?(?:ms|s)\\b|%)")

    private companion object {
        const val OWN = "7777ms"
    }

    private val shapes: List<List<String?>> by lazy {
        val wallet = File(core, "web/foxy-wallet.js").readText()
        val html = File(core, "web/index.html").readText()
        val template = Regex("<script type=\"__bundler/template\">\\s*(\".*?\")\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)!!.groupValues[1]
        val page = Json.parse(template) as String
        pageShapes(wallet) + pageShapes(page) + conditionalShapes(wallet) + conditionalShapes(page)
    }

    @Test
    fun noPageLineKeptInAReleaseCarriesAnAmountOrAMint() {
        assertTrue("every shape of the page's tap and request-payment lines (found ${shapes.size})", shapes.size >= 128)
        for (sample in samples) {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).delete()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
            val written = shapes.map { fill(it, sample) }
            /* The log is one for the whole test run: this test's lines carry a time of their own, and only they are counted.
             * GitHub's failure of 2026-12-13 gave no numbers; a late save that FieldLog read back, every line twice, was
             * proved able to cause one (FieldLogTest, aSaveGoingWhileTheLogIsCleared…). */
            written.forEach { FieldLog.write("[foxy-js] +$OWN [log] $it") }
            FieldLog.saveForNextRun()
            val saved = File(dir, FieldLog.LAST_RUN_FILE).readText().split("\n")
            assertEquals("each line is still kept, with what it says; read back: ${saved.count { it.contains("last run · ") }}; " +
                "lines of others: ${saved.drop(1).filterNot { it.contains(OWN) }}",
                written.size, saved.count { it.contains(OWN) })
            for (line in saved) {
                val checked = duration.replace(line, "")
                for (bad in never) assertFalse("$sample: $line", checked.contains(bad))
            }
        }
    }

    @Test
    fun whatATapLineSaysAboutTheTapStays() {
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        val lines = listOf(
            "[tap] pay: something at -61 dBm, not close enough (far)",
            "[tap] pay: TAP TO PAY pressed; taking a receiver from -48 dBm",
            "[tap] receive: handing the payment over, 1180 bytes in 3 parts",
            "[tap] pay: the link to that phone opened after 1.4 s",
            "[tap] pay: Android says this phone cannot scan (error 2)",
            "[tap] receive: a notification was not sent (status 133)",
            "[tap] receive: handshake: the payer speaks version 2, this phone 2",
            "[foxy-js] +12ms [log] [foxy] tap: no change arrived within 30s; letting the link go",
            "[foxy-js] +12ms [log] [foxy] tap: the wallet is free after 420ms; crossing now",
            "[foxy-js] +12ms [log] [foxy] tap: their bitcoin price is $ 97,000; 1.2% from the one this phone last saw",
            "[foxy-js] +12ms [log] [foxy] tap: TAP pressed; going on the air again, with a new number and new keys",
        )
        lines.forEach { FieldLog.write(it) }
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        for (keep in listOf("-61 dBm", "-48 dBm", "1180 bytes in # parts", "after 1.4 s", "error 2", "status 133", "version 2",
            "within 30s", "after 420ms", "1.2%", "+12ms", "going on the air again"))
            assertTrue("$keep in\n$saved", saved.contains(keep))
        assertFalse("a price in dollars is an amount", saved.contains("97,000"))
    }

    @Test
    fun aReceiversAnswerKeepsItsCodeNotItsAmount() {
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        FieldLog.write("[tap] pay: the receiver said {\"v\":2,\"ok\":false,\"code\":402,\"why\":\"only 21009 sats at mint.examp")
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        assertTrue(saved, saved.contains("\"code\":402"))
        assertFalse(saved, saved.contains("21009"))
        assertFalse(saved, saved.contains("mint.examp"))
    }

    @Test
    fun aTestBuildKeepsThemWhole() {
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, true, "16"), true)
        FieldLog.write("[foxy] tap: they offer 21009 sats at \$97,000 per bitcoin")
        FieldLog.write("[foxy] tap: a payer with no connection asked to be carried from https://mint.example.com; told that both must be online")
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        assertTrue(saved.contains("21009 sats"))
        assertTrue(saved.contains("https://mint.example.com"))
    }

    @Test
    fun aRecordFromBeforeIsReadBackWithoutThem() {
        // a record an earlier release saved, amounts and all: read at the next launch, and kept again, without them
        File(dir, FieldLog.LAST_RUN_FILE).writeText(
            "1000\t[foxy] tap: they offer 21009 sats at \$97,000 per bitcoin\n" +
                "1001\t[foxy] a payment for a request was claimed late: 21009 sats at mint.example.com\n" +
                // kept by v0.1.1 in a release, and no longer kept in one: dropped, not scrubbed (review of r3-lastrun, 1)
                "1001\t[foxy] a request was paid: 21009 sats at mint.example.com\n" +
                "1001\t[foxy] pay steps: crossing to mint.example.com 21009 sats\n" +
                "1001\t[foxy] net: GET https://mint.example.com/v1/keys · 120 ms · 200\n" +
                "1002\t[foxy] tor: bootstrapped 100%")
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        val back = FieldLog.lines().joinToString("\n") { it.text }
        assertFalse(back, back.contains("21009"))
        assertFalse(back, back.contains("mint.example"))
        assertTrue(back, back.contains("[foxy] tor: bootstrapped 100%"))
        for (gone in listOf("a request was paid", "pay steps", "[foxy] net:")) assertFalse(back, back.contains(gone))
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        assertFalse(saved.contains("21009"))
        assertTrue(saved.contains("they offer # sats"))
    }

    /** Free text reaches these lines (an error's message, a reason, the other phone's words): review of r3-lastrun, 3. */
    @Test
    fun freeTextLeavesNoAmountOrHost() {
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        val lines = listOf(
            "[foxy] tap: could not pay across mints: error 21009 sats short",
            "[foxy] tap: cannot carry it home: code 21009 sat",
            "[foxy] tap: bringing the payment home: status 21009 msat",
            "[foxy] tap: the payer could not pay — version 21009 BTC",
            "[foxy] tap: the payer could not pay — answered 21009 \$",
            "[foxy] tap: could not pay across mints: error 21009 cents",
            "[foxy] tap: the payer could not pay — 21009 bytes sats",
            "[foxy] tap: the payer could not pay — 21009 s of sats",
            "[foxy] tap: the payer could not pay — 21009 messages",
            "[foxy] tap: the payer could not pay — 21009 parts",
            "[foxy] tap: cannot carry it home: fetch to localhost:3338 failed",
            "[foxy] tap: cannot carry it home: fetch to mintserver:3338 failed",
            "[foxy] tap: cannot carry it home: fetch to my_mint.example.com failed",
            "[foxy] tap: cannot carry it home: fetch to [2001:db8::1]:3338 failed",
            "[foxy] tap: cannot carry it home: fetch to fe80::abcd failed",
            "[foxy] tap: the payer could not pay — only \u0662\u0661\u0660\u0660\u0669 sats",
            "[foxy] tap: the payer could not pay — only \uFF12\uFF11\uFF10\uFF10\uFF19 sats",
        )
        lines.forEach { FieldLog.write(it) }
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        for (bad in listOf("21009", "3338", "localhost", "mintserver", "my_mint", "db8", "abcd", "\u0662", "\uFF12"))
            assertFalse("$bad in\n$saved", saved.contains(bad))
        assertEquals(saved, lines.size + 1, saved.split("\n").size)
    }

    /**
     * Launch (review of r3-lastrun, 2): begin() runs on the main thread from FoxyApplication.onCreate, and reading the record
     * back (3,000 rows, each scrubbed) cost 40-49 ms there. It is read on the log's thread now: begin() leaves the file for
     * it, and the rows are there for the first reader.
     */
    @Test
    fun theRecordIsReadBackOnTheLogsThread() {
        File(dir, FieldLog.LAST_RUN_FILE).writeText("1000\t[foxy] tap: they offer 21009 sats\n1001\t[foxy] tor: bootstrapped 100%")
        FieldLog.expectWords()
        FieldLog.write("[foxy] app: a line held for the word list")
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        assertTrue("not read on the caller's thread", File(dir, FieldLog.LAST_RUN_FILE).exists())
        FieldLog.useWords(listOf("abandon"))
        val back = FieldLog.lines().map { it.text }
        assertTrue(back.toString(), back.contains("last run · [foxy] tor: bootstrapped 100%"))
        assertTrue(back.toString(), back.contains("last run · [foxy] tap: they offer # sats"))
        assertFalse(File(dir, FieldLog.LAST_RUN_FILE).exists())
    }

    @Test
    fun launchCostOfAFullRecord() {
        val row = "[foxy-js] +12ms [log] [foxy] tap: they offered an invoice and a request for https://mint.example.com; mine is " +
            "https://mint.example.com — paying by ecash, 21009 sats at \$97,000 per bitcoin within 30s"
        val record = (0 until FieldLog.KEEP_CAPACITY).joinToString("\n") { "${1000 + it}\t$row" }
        val times = (0 until 7).map {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).writeText(record)
            val t0 = System.nanoTime()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
            val ms = (System.nanoTime() - t0) / 1e6
            FieldLog.drain()
            ms
        }.sorted()
        println("LAUNCH begin() with ${FieldLog.KEEP_CAPACITY} kept tap rows: median ${"%.2f".format(times[3])} ms, all $times")
        // 0296d03 (no scrub): about 4 ms; 847f7b3 (the scrub on the caller's thread): 40-49 ms
        assertTrue("median ${times[3]} ms", times[3] < 4.0)
        assertEquals(FieldLog.KEEP_CAPACITY + 1, FieldLog.lines().size)
    }

    // ---- the page's lines, as it writes them

    private val starts = Regex("console\\.(?:log|warn|error|info)\\(\\s*(?=['\"`](?:\\[foxy\\] tap:|\\[tap\\] |\\[foxy\\] a payment for a request))")

    private val anyCall = Regex("console\\.(?:log|warn|error|info)\\(")
    private val kinds = Regex("['\"`](\\[foxy\\] tap:|\\[tap\\] |\\[foxy\\] a payment for a request)([^'\"`\\\\]*)['\"`]")

    /**
     * The calls that begin with a condition (`console.log(inv ? '[foxy] tap: …' : '[foxy] tap: …')`, review of r3-lastrun,
     * 4): each branch's text, as a shape of its own.
     */
    private fun conditionalShapes(src: String): List<List<String?>> = anyCall.findAll(src).flatMap { m ->
        var k = m.range.last + 1
        var d = 1
        while (d > 0 && k < src.length) { if (src[k] == '(') d++ else if (src[k] == ')') d--; k++ }
        val body = src.substring(m.range.last + 1, k)
        if (starts.find(src, m.range.first)?.range?.first == m.range.first) emptySequence()
        else kinds.findAll(body).map { listOf<String?>(it.groupValues[1] + it.groupValues[2]) }
    }.toList()

    /** Each console call writing a kept tap or request-payment line: its parts, a string's text or null for a value. */
    private fun pageShapes(src: String): List<List<String?>> = starts.findAll(src).map { m ->
        val parts = ArrayList<String?>()
        var i = m.range.last + 1
        var depth = 0
        var operand = StringBuilder()
        var literal: String? = null
        var onlyLiteral = true
        fun endOperand(sep: Char) {
            val bare = operand.toString().trim()
            if (literal != null && onlyLiteral && bare.isEmpty()) parts.add(literal) else parts.add(null)
            if (sep == ',') parts.add(" ")
            operand = StringBuilder(); literal = null; onlyLiteral = true
        }
        while (i < src.length) {
            val c = src[i]
            if (c == '\'' || c == '"' || c == '`') {
                val sb = StringBuilder()
                var j = i + 1
                while (src[j] != c) {
                    if (src[j] == '\\') {
                        val n = src[j + 1]
                        if (n == 'u') { sb.append(src.substring(j + 2, j + 6).toInt(16).toChar()); j += 6; continue }
                        sb.append(if (n == 'n') ' ' else n); j += 2; continue
                    }
                    sb.append(src[j]); j++
                }
                if (depth == 0) { if (literal != null) onlyLiteral = false; literal = sb.toString() } else onlyLiteral = false
                i = j + 1
                continue
            }
            when {
                c == '(' || c == '[' || c == '{' -> { depth++; onlyLiteral = false }
                (c == ')' || c == ']' || c == '}') && depth > 0 -> depth--
                c == ')' -> { endOperand(')'); break }
                depth == 0 && (c == '+' || c == ',') -> endOperand(c)
                c.isWhitespace() -> {}
                else -> { operand.append(c) }
            }
            i++
        }
        parts
    }.toList()

    private fun fill(parts: List<String?>, value: String) = parts.joinToString("") { it ?: value }
}
