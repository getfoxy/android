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
 * S18: the field log redacts tokens, invoices, payment requests, onion
 * addresses, nostr keys and long hex on the way in; marks trouble; keeps only
 * the connection diary across a relaunch, once; and answers the page's shape.
 * The redaction cases follow FieldLog.swift's patterns.
 */
class FieldLogTest {
    private val dir = TestSupport.tempDir("fieldlog")

    @Before
    fun reset() = FieldLog.resetForTests()

    @After
    fun clean() {
        FieldLog.resetForTests()
        dir.deleteRecursively()
    }

    @Test
    fun secretsAreRedactedOnTheWayIn() {
        val token = "cashuB" + "A1b2C3d4E5f6G7h8K9m0P1q2R3s4".repeat(2)
        val invoice = "lnbc10u1" + "pjq9zqxpp5".repeat(5)
        val request = "creqA" + "pGF0eCJiOWE4ZjQ".repeat(3)
        val onion = "mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion"
        val nsec = "nsec1" + "vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5"
        val hex = "a".repeat(64)
        val cases = listOf(
            "[foxy] got $token from the scanner" to "[foxy] got <cashu token, ${token.length} chars, not logged> from the scanner",
            "pay $invoice now" to "pay <lightning invoice, ${invoice.length} chars, not logged> now",
            "request $request" to "request <payment request, ${request.length} chars, not logged>",
            "inbox at $onion:80" to "inbox at <onion address, ${onion.length} chars, not logged>:80",
            "key $nsec" to "key <nostr key, ${nsec.length} chars, not logged>",
            "secret $hex end" to "secret <hex, 64 chars, not logged> end",
            "CASHUA" + "x".repeat(25) to "<cashu token, 31 chars, not logged>",
        )
        for ((raw, want) in cases) assertEquals(raw, want, FieldLog.redact(raw))
        // what makes a report answerable stays
        for (kept in listOf("[foxy] mint.minibits.cash answered 200", "balance 21000 sats", "keyset 009a1f293253e41e", "hex " + "b".repeat(63))) {
            assertEquals(kept, FieldLog.redact(kept))
        }
        FieldLog.write("[foxy-js] claimed $token")
        assertFalse(FieldLog.json().contains("A1b2"))
    }

    /** An Ecash ID (either prefix) names a person for as long as they keep it, and so does the nprofile it is delivered to, and a Lightning address (LogRedaction.swift). */
    @Test
    fun anEcashIdAndTheAddressesOfAPersonAreRedacted() {
        val id = "foxyid1AgNlIzuO9oM0GjHpzSncvCYSxfTge7XbrS0ufWT-_AvYlmZtyOXIU-UVU9JX7nrzYmsmyeEdPbEa6ASNFPd48g26EPOPUFyYCy9xZzTbsvViIhV2HDzAJDNeGcYIGblEp2iMep1sFKXAuXUXqKl1GLigDLYZscBObqRIv-AtDSG9YJyYCL4"
        val profile = "nprofile1qqsrhuxx8l9ex335q7he0f09aej04zpazpl0ne2cgukyawd24mayt8gpp4mhxue69uhhytnc9e3k7mgpz4mhxue69uhkg6nzv9ejuumpv34kytnrdaksjlyr9p"
        val address = "satoshi@pay.example.com"
        assertEquals("shown <ecash id, ${id.length} chars, not logged>.", FieldLog.redact("shown $id."))
        // the same ID under its new prefix (ecashid1, the keeper's 2026-11-19 rename), and either in any case
        val renamed = "ecashid1" + id.removePrefix("foxyid1")
        assertEquals("shown <ecash id, ${renamed.length} chars, not logged>.", FieldLog.redact("shown $renamed."))
        assertEquals("<ecash id, ${renamed.length} chars, not logged>", FieldLog.redact(renamed.uppercase()))
        assertEquals("to <nostr profile, ${profile.length} chars, not logged>", FieldLog.redact("to $profile"))
        assertEquals("tip <lightning address, ${address.length} chars, not logged>", FieldLog.redact("tip $address"))
    }

    @Test
    fun troubleIsMarkedAndTheShapeIsThePages() {
        FieldLog.clock = { 1_234L }
        FieldLog.write("[foxy] all fine")
        FieldLog.write("[foxy] the mint request FAILED")
        FieldLog.write("[foxy] Foxy is not connected to Tor.")
        assertEquals(3, FieldLog.lines().size)
        assertEquals(listOf("[foxy] the mint request FAILED", "[foxy] Foxy is not connected to Tor."), FieldLog.lines(onlyBad = true).map { it.text })
        @Suppress("UNCHECKED_CAST")
        val json = Json.parse(FieldLog.json()) as List<Map<String, Any?>>
        assertEquals(mapOf("at" to 1234.0, "text" to "[foxy] all fine", "bad" to false), json[0])
        FieldLog.clear()
        assertEquals("[]", FieldLog.json())
    }

    @Test
    fun theRingHoldsTheNewest() {
        repeat(FieldLog.CAPACITY + 5) { FieldLog.write("line $it") }
        val lines = FieldLog.lines()
        assertEquals(FieldLog.CAPACITY, lines.size)
        assertEquals("line 5", lines.first().text)
        assertEquals("line ${FieldLog.CAPACITY + 4}", lines.last().text)
    }

    @Test
    fun onlyTheConnectionDiaryOutlivesARelaunchAndOnlyOnce() {
        FieldLog.begin(dir, "[foxy] Foxy 0.1.0 (1) on Android 16")
        FieldLog.write("[foxy] tor gate: CANNOT CONNECT TO TOR")
        FieldLog.write("[foxy-js] +12ms [log] [foxy] tor gate: offline")
        FieldLog.write("[foxy] counters: reserved 10 for a keyset")
        FieldLog.saveForNextRun()
        val file = File(dir, FieldLog.LAST_RUN_FILE)
        assertTrue(file.exists())
        val saved = file.readText()
        assertTrue(saved.contains("tor gate: CANNOT"))
        assertTrue("matched anywhere in the line, the page's lines too", saved.contains("tor gate: offline"))
        assertTrue("the banner", saved.contains("[foxy] Foxy 0.1.0"))
        assertFalse("nothing about money", saved.contains("counters"))

        // the next launch reads it, marks it, and deletes it
        FieldLog.resetForTests()
        FieldLog.begin(dir, "[foxy] Foxy 0.1.0 (1) on Android 16")
        assertFalse("read once and deleted", file.exists())
        val texts = FieldLog.lines().map { it.text }
        assertTrue(texts.first().startsWith("last run · "))
        assertTrue(texts.contains("last run · [foxy] tor gate: CANNOT CONNECT TO TOR"))
        assertTrue("trouble stays trouble", FieldLog.lines(onlyBad = true).any { it.text.contains("CANNOT CONNECT") })
        assertFalse(texts.any { it.contains("counters") })
        // and kept again, said once however many launches ago
        FieldLog.saveForNextRun()
        assertFalse(file.readText().contains("last run · last run"))
        FieldLog.clear()
        assertFalse("cleared from the LOGS screen, the diary goes too", file.exists())
    }

    /** iOS d7a00a41: a test build keeps a card tap's lines, the requests and the seed's across a restart; a release keeps none of them. */
    @Test
    fun aTestBuildKeepsTheCardsLinesAcrossARestart() {
        val lines = listOf("[foxy] card: set-limit signed unasked", "[foxy] card tap: told the page",
            "[foxy] card sheet: shown 3 ms; card after 1830 ms; held 2104 ms (to its last answer 1950, then 154 to the tick); gone 1220 ms after the tick; 23 commands; looked again 0; ended ok",
            "[foxy] net: POST mint.example · 120 ms · 200",
            "[foxy] seed: the key would not start", "[foxy] page hash 55c09b5a")
        for (testing in listOf(true, false)) {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).delete()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, testing, "16"), testing)
            lines.forEach { FieldLog.write(it) }
            FieldLog.saveForNextRun()
            val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
            for (line in lines.dropLast(1)) assertEquals("$testing: $line", testing, saved.contains(line))
            assertTrue("which page ran, in every build", saved.contains("[foxy] page hash"))
            assertTrue("the kind of build", saved.contains(if (testing) " Debug on Android 16, " else " Release on Android 16, "))
        }
    }

    /**
     * Audit 2026-11-23, AND-H15: a standard-base64 token or request was hidden only up to its first + or /; an LNURL was not
     * hidden; and a release build kept a payment's steps and a request paid (a mint and an amount) on disk.
     */
    @Test
    fun aWholeTokenAnLnurlAndNoPaymentStepsInARelease() {
        val token = "cashuB" + "o2FteCJodHRwczovL21pbnQ".repeat(2) + "+/OiAiaHR0cHM6Ly9taW50" + "/x+y"
        val said = FieldLog.redact("got $token now")
        assertEquals("got <cashu token, ${token.length} chars, not logged> now", said)
        assertFalse(FieldLog.redact("creqA" + "b".repeat(30) + "+/c+/d").contains("+/c"))
        val lnurl = "lnurl1dp68gurn8ghj7um9wfmxjcm99e3k7mf0v9cxj0m385ekvcenxc6r2c35xvukxefcv5mkvv34x5ekzd3ev56nyd3hxqurzepexejxxepnxscrvwfnv9nxzcn9xq6xyefhvgcxxcmyxymnserxfq5fns"
        assertEquals("pay <lnurl, ${lnurl.length} chars, not logged>", FieldLog.redact("pay $lnurl"))
        for (testing in listOf(true, false)) {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).delete()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, testing, "16"), testing)
            FieldLog.write("[foxy] pay steps: crossing to mint.example 2100 sats")
            FieldLog.write("[foxy] a request was paid: 2100 sats")
            FieldLog.saveForNextRun()
            val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
            assertEquals("$testing: pay steps", testing, saved.contains("pay steps"))
            assertEquals("$testing: a request was paid", testing, saved.contains("a request was paid"))
        }
    }

    /** FieldLog.swift `keepPrefixes`: what the phone was on and when Foxy was put away are kept in every build. */
    @Test
    fun theNetworkAndTheAppsComingsAndGoingsAreKeptInEveryBuild() {
        for (testing in listOf(true, false)) {
            FieldLog.resetForTests()
            File(dir, FieldLog.LAST_RUN_FILE).delete()
            FieldLog.begin(dir, FieldLog.banner("0.1.0", 1, testing, "16"), testing)
            FieldLog.write("[foxy] network: wifi")
            FieldLog.write("[foxy] app: put away")
            FieldLog.write("[foxy] something else entirely")
            FieldLog.saveForNextRun()
            val saved = File(dir, FieldLog.LAST_RUN_FILE).readText()
            assertTrue("$testing: network", saved.contains("[foxy] network: wifi"))
            assertTrue("$testing: app", saved.contains("[foxy] app: put away"))
            assertFalse("$testing: not every line", saved.contains("something else entirely"))
        }
    }

    @Test
    fun theBannerCarriesTheDate() {
        val day = java.util.GregorianCalendar(2026, 10, 19, 12, 0).time
        assertEquals("[foxy] Foxy 1.2 (27) Debug on Android 16, 2026-11-19", FieldLog.banner("1.2", 27, true, "16", day))
    }
}
