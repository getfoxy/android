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

    private val shapes: List<List<String?>> by lazy {
        val wallet = File(core, "web/foxy-wallet.js").readText()
        val html = File(core, "web/index.html").readText()
        val template = Regex("<script type=\"__bundler/template\">\\s*(\".*?\")\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)!!.groupValues[1]
        pageShapes(wallet) + pageShapes(Json.parse(template) as String)
    }

    @Test
    fun noPageLineKeptInAReleaseCarriesAnAmountOrAMint() {
        assertTrue("every shape of the page's tap and request-payment lines (found ${shapes.size})", shapes.size >= 120)
        for (sample in samples) {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).delete()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
            val written = shapes.map { fill(it, sample) }
            written.forEach { FieldLog.write("[foxy-js] +12ms [log] $it") }
            FieldLog.saveForNextRun()
            val saved = File(dir, FieldLog.LAST_RUN_FILE).readText().split("\n")
            assertEquals("each line is still kept, with what it says", written.size + 1, saved.size)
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
        for (keep in listOf("-61 dBm", "-48 dBm", "1180 bytes in 3 parts", "after 1.4 s", "error 2", "status 133", "version 2",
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
                "1002\t[foxy] tor: bootstrapped 100%")
        FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, false, "16"), false)
        val back = FieldLog.lines().joinToString("\n") { it.text }
        assertFalse(back, back.contains("21009"))
        assertFalse(back, back.contains("mint.example"))
        assertTrue(back, back.contains("[foxy] tor: bootstrapped 100%"))
        FieldLog.saveForNextRun()
        val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
        assertFalse(saved.contains("21009"))
        assertTrue(saved.contains("they offer # sats"))
    }

    // ---- the page's lines, as it writes them

    private val starts = Regex("console\\.(?:log|warn|error|info)\\(\\s*(?=['\"`](?:\\[foxy\\] tap:|\\[tap\\] |\\[foxy\\] a payment for a request))")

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
