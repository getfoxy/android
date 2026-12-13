package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            // a NUT-26 request in either case, as a still code reads it back (iOS a09bf299, NetDiaryTests, review F2)
            "CREQB1" + "QYQQWAR".repeat(4) to "<payment request, 34 chars, not logged>",
            "creqb1" + "qyqqwar".repeat(4) to "<payment request, 34 chars, not logged>",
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
        // read back on the log's thread (review of r3-lastrun, 2): deleted once it has been
        FieldLog.drain()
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

    /**
     * FOXY-MED-95: a kept line holding a line break is written as one line, so the next launch reads it as it was, and
     * no part of it is read as a line of its own with a time of its choosing.
     */
    @Test
    fun aKeptLineWithALineBreakComesBackAsOneLine() {
        FieldLog.begin(dir, "[foxy] Foxy 0.1.0 (1) on Android 16")
        FieldLog.write("[foxy] tor: said\n1000\t[foxy] tor: a line of its own\r\nend")
        FieldLog.saveForNextRun()
        FieldLog.resetForTests()
        FieldLog.begin(dir, "[foxy] Foxy 0.1.0 (1) on Android 16")
        val back = FieldLog.lines().filter { it.text.startsWith("last run · ") && it.text.contains("tor:") }
        assertEquals(back.map { it.text }.toString(), 1, back.size)
        assertTrue(back[0].text.contains("said") && back[0].text.contains("end"))
        assertFalse("a time the line chose", FieldLog.lines().any { it.at == 1000L })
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

    /**
     * PERF-APP-15: the word list is read off the main thread at start. A line written before it is here waits on the
     * log's thread and is kept with the phrase taken out; the caller never waits for the redaction.
     */
    @Test
    fun aLineWrittenBeforeTheWordListIsHereIsKeptOnlyWithThePhraseTakenOut() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = emptySet()
        try {
            FieldLog.expectWords()
            val t0 = System.nanoTime()
            FieldLog.write("[foxy] seed typed: ${words.take(12).joinToString(" ")} ok")
            assertTrue("the caller waited for the word list", (System.nanoTime() - t0) / 1_000_000 < 1_000)
            assertNull(FieldLog.useWords(words))
            val kept = FieldLog.lines().last().text
            assertEquals("[foxy] seed typed: <recovery phrase, 12 words, not logged> ok", kept)
        } finally {
            FieldLog.wordSet = was
        }
    }

    /**
     * Review I1: the word list's read failed. The log does not wait five seconds a line from then on, and the lines held
     * for the list are not kept without the phrase check: dropped, and said once.
     */
    @Test
    fun aFailedWordListDropsTheHeldLinesAndStallsNothing() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = emptySet()
        try {
            FieldLog.expectWords()
            FieldLog.write("[foxy] seed typed: ${words.take(12).joinToString(" ")} ok")
            assertEquals(FieldLog.NO_WORD_LIST, FieldLog.useWords(null))
            val t0 = System.nanoTime()
            FieldLog.write("[foxy] after the list failed")
            val texts = FieldLog.lines().map { it.text }
            assertTrue("a line waited for a list that had failed", (System.nanoTime() - t0) / 1_000_000 < 2_000)
            assertFalse("a held line was kept without the phrase check", texts.any { it.contains(words[3]) })
            assertTrue(texts.joinToString("\n"), texts.any { it.contains("1 early line(s) not kept") })
            assertEquals("[foxy] after the list failed", texts.last())
        } finally {
            FieldLog.wordSet = was
        }
    }

    /** iOS 3ad0335e, 76f8f396, 1d76ae27: a recovery phrase never reaches a log, whatever the line calls it. */
    @Test
    fun aRecoveryPhraseIsTakenOutOfALine() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = words.toSet()
        try {
            for (count in listOf(12, 15, 18, 21, 24)) {
                val phrase = words.take(count).joinToString(" ")
                for (shaped in listOf(phrase, phrase.uppercase(), words.take(count).joinToString(", "))) {
                    assertEquals("$count words", "[foxy] seed typed: <recovery phrase, $count words, not logged> ok",
                        FieldLog.redact("[foxy] seed typed: $shaped ok"))
                }
                // a numbered list: the first number may stay, no word does
                val numbered = words.take(count).mapIndexed { i, w -> "${i + 1}. $w" }.joinToString(" ")
                val kept = FieldLog.redact("[foxy] seed typed: $numbered ok")
                assertTrue(kept, kept.contains("<recovery phrase, $count words, not logged>"))
                assertFalse(kept, kept.contains(words[1]))
            }
            // eleven words, and a long sentence of ordinary words, are left alone
            val eleven = "[foxy] ${words.take(11).joinToString(" ")} xyzzy"
            assertEquals(eleven, FieldLog.redact(eleven))
            val plain = "[foxy] the mint answered after a short wait and the token was kept for the next try with no change"
            assertEquals(plain, FieldLog.redact(plain))
            // a printed list and a JSON array of the words, one with escaped newlines, and a quoted, slashed one
            val twelve = words.take(12)
            val printed = "[" + twelve.joinToString(", ") { "\"$it\"" } + "]"
            for (shaped in listOf(printed, "{\"words\":$printed}", twelve.joinToString("\\n"), twelve.joinToString(" / ") { "'$it'" })) {
                val kept = FieldLog.redact("[foxy] $shaped ok")
                assertTrue(kept, kept.contains("<recovery phrase, 12 words, not logged>"))
                assertFalse(kept, kept.contains(words[3]))
            }
            // an escaped newline elsewhere in a line with a phrase stays escaped
            assertEquals("a\\nb [foxy] <recovery phrase, 12 words, not logged> c\\td",
                FieldLog.redact("a\\nb [foxy] " + twelve.joinToString(" ") + " c\\td"))
            // and the saved test phrase, written to the log, is never kept
            FieldLog.write("[foxy] seed: ${TestSupport.SAVED}")
            assertFalse(FieldLog.lines().last().text.contains("winner"))
        } finally {
            FieldLog.wordSet = was
        }
    }

    /** Review 2026-11-24, L1: a phrase joined by +, %20, |, a bullet or a no-break space goes too. */
    @Test
    fun aPhraseJoinedByUrlAndListMarksIsTakenOut() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = words.toSet()
        try {
            val twelve = words.take(12)
            for (gap in listOf("+", "%20", " | ", " \u2022 ", "\u00a0")) {
                val kept = FieldLog.redact("[foxy] ?w=" + twelve.joinToString(gap) + " ok")
                assertTrue("gap '$gap': $kept", kept.contains("<recovery phrase, 12 words, not logged>"))
                assertFalse("gap '$gap': $kept", kept.contains(words[5]))
            }
        } finally {
            FieldLog.wordSet = was
        }
    }

    /**
     * Outside red team 2 (IOS-PASTE-KEYS): a JSON-escaped `\r\n` list, a numbered object `{"1":"abandon",...}` and an
     * array of `{"i":0,"w":"abandon"}` objects each kept the phrase whole in the log.
     */
    @Test
    fun aPhraseInEscapedLinesNumberedObjectsAndArraysOfObjectsIsTakenOut() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = words.toSet()
        try {
            val twelve = words.take(12)
            val shapes = listOf(
                twelve.joinToString("\\r\\n"),
                twelve.joinToString("\\r"),
                "{" + twelve.mapIndexed { i, w -> "\"${i + 1}\":\"$w\"" }.joinToString(",") + "}",
                "{" + twelve.mapIndexed { i, w -> "\"${i + 1}\": \"$w\"" }.joinToString(", ") + "}",
                "[" + twelve.mapIndexed { i, w -> "{\"i\":$i,\"w\":\"$w\"}" }.joinToString(",") + "]",
            )
            for (shaped in shapes) {
                val kept = FieldLog.redact("[foxy] $shaped ok")
                assertTrue(kept, kept.contains("<recovery phrase, 12 words, not logged>"))
                assertFalse(kept, kept.contains(words[5]))
            }
            // a sentence of ordinary words is still left alone
            val plain = "[foxy] the mint answered after a short wait and the token was kept for the next try with no change"
            assertEquals(plain, FieldLog.redact(plain))
        } finally {
            FieldLog.wordSet = was
        }
    }

    /** Review 2026-11-24, L1: a word list that will not load turns the phrase check off out loud, never silently. */
    @Test
    fun aWordListThatDidNotLoadIsSaid() {
        val was = FieldLog.wordSet
        try {
            assertEquals(FieldLog.NO_WORD_LIST, FieldLog.useWords(null))
            assertTrue(FieldLog.wordSet.isEmpty())
            assertEquals(FieldLog.NO_WORD_LIST, FieldLog.useWords(emptyList()))
            assertNull(FieldLog.useWords(TestSupport.wordlist))
            assertEquals(2048, FieldLog.wordSet.size)
        } finally {
            FieldLog.wordSet = was
        }
    }

    /** iOS 2a76e127, 81adc3db (NET-M2, P2-M10): a Nostr public key, bitcoin addresses and a BOLT12 offer name a payee or a person. */
    @Test
    fun theOtherPayeeShapesAreTakenOut() {
        val lnurl = "lnurl1dp68gurn8ghj7um9wfmxjcm99e3k7mf0v9cxj0m385ekvcenxc6r2c35xvukxefcv5mkvv34x5ekzd3ev56nyd3hxqurzepexejxxepnxscrvwfnv9nxzcn9xq6xyefhvgcxxcmyxymnserxfq5fns"
        val segwit = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val legacy = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"
        val npub = "npub180cvv07tjdrrgpa0j7j7tmnyl2yr6yr7l8j4s3evf6u64th6gkwsyjh6w6"
        val offer = "lno1pg257enxv4ezqcneype82um50ynhxgrwdajx283qfwdpl28qqmc78ymlvhmxcsywdk5wrjnj36jryg488qwlrnzyjczlqs85ck65ycmkdk92smwt9zuewdzfe7v4aavvaz5kgv9mkk63v3s0ge0f099kssh3yc95qztx504hu92hnx8ctzhtt08pgk0texz0509tk"
        val kept = FieldLog.redact("[foxy] to $lnurl $segwit $legacy $npub $offer")
        for (shape in listOf(lnurl, segwit, legacy, npub, offer)) assertFalse(kept, kept.contains(shape))
        for (what in listOf("<lnurl,", "<bitcoin address,", "<nostr public key,", "<bolt12 offer,")) assertTrue(kept, kept.contains(what))
        val plain = "[foxy] mint m.test | keyset 00b4cd27d8861a44 | 12 proofs | took 1320 ms"
        assertEquals(plain, FieldLog.redact(plain))
    }

    /**
     * L3 (REVIEW-rt2), the density rule: a phrase goes whatever its keys and separators, an array of `{"pos":1,"value":…}`
     * objects, `idx`/`num` keys and a query string among them; the stretch from the first listed word to the last goes (iOS
     * redactDenseLine, a38b8627).
     */
    @Test
    fun aPhraseInAnyShapeGoesByItsDensity() {
        val words = TestSupport.wordlist
        val was = FieldLog.wordSet
        FieldLog.wordSet = words.toSet()
        try {
            for (count in listOf(12, 24)) {
                val phrase = words.shuffled(java.util.Random(count.toLong())).take(count)
                val shapes = listOf(
                    "[" + phrase.mapIndexed { i, w -> "{\"pos\":${i + 1},\"value\":\"$w\"}" }.joinToString(",") + "]",
                    "[" + phrase.mapIndexed { i, w -> "{\"idx\":$i,\"word\":\"$w\"}" }.joinToString(",") + "]",
                    "[" + phrase.mapIndexed { i, w -> "{\"num\": $i, \"value\": \"$w\"}" }.joinToString(", ") + "]",
                    phrase.mapIndexed { i, w -> if (i % 2 == 0) "$w=" else "$w&" }.joinToString(""),
                    phrase.joinToString("&") { "w=$it" },
                    phrase.joinToString(" ~ ") { "<$it>" },
                )
                // (behind a real line's prefix, whose words count as others too, a 24-word phrase still goes)
                val prefixes = if (count == 24) listOf("[foxy] ", "[foxy-js] +189030ms [log] [foxy] restore: ") else listOf("[foxy] ")
                for (prefix in prefixes) {
                    for (shaped in shapes) {
                        val kept = FieldLog.redact("$prefix$shaped ok")
                        assertTrue(kept, kept.contains("<recovery phrase, "))
                        for (w in phrase) assertFalse("$w in $kept", Regex("\\b$w\\b").containsMatchIn(kept))
                        assertTrue("the line around it stays: $kept", kept.startsWith(prefix) && kept.endsWith(" ok"))
                    }
                }
            }
        } finally {
            FieldLog.wordSet = was
        }
    }

    /**
     * L3 (REVIEW-rt2): real log lines never change, the ones richest in listed words among them (from the field logs of
     * 2026-11-22/23 and Android's own lines: a card read's timings, the card clock, the books' audit rows).
     */
    @Test
    fun realLogLinesNeverChange() {
        val was = FieldLog.wordSet
        FieldLog.wordSet = TestSupport.wordlist.toSet()
        try {
            val real = listOf(
                "[foxy-js] +12561ms [log] [foxy] card: read in 1735 ms (chosen 15, time 0, what it is 80, clock 102, key 17, proof 675, record 29, table 11, pieces 23, other 14)",
                "[foxy-js] +57392ms [log] [foxy] card clock: only blockstream.info (exit) gave a header this phone could use (mempool.space: mempool.space did not answer within 25s.; blockstream.info: blockstream.info did not answer within 25s.)",
                "[foxy-js] +14085ms [log] [foxy] card clock: no block header could be used: mempool.space: mempool.space did not answer within 8s.; blockstream.info: blockstream.info did not answer within 8s.",
                "[foxy-js] +120917ms [log] [foxy] audit rows 0: -57218g57218 +0<card-0r1tnmo1w> -0<token-17953778> +0<card-11pkms40b> -0<token-17953777> +0<card-0r1tnmo1w> -0<token-17953776>",
                "[foxy-js] +189773ms [log] [foxy] card: commands this sheet: 24, 4032 ms at the page, 3983 ms at the card (work 3983 ms in 24, chosen wait 0 ms in 0 not yet and 0 keep holding), 49 ms crossing",
                "[foxy-js] +341ms [log] [foxy] blocked: betaNotice — While Foxy is in testing, it sends us how long things take and whether they worked, so we can fix what's slow or broken. Never an amount, never an address.",
                "[foxy] tor: off the network; Foxy was put away before its control link came up",
                "[foxy] put away: the screen lock's confirmation is over Foxy; nothing is put away for it until it answers",
                "[foxy] seed: the copy behind the screen lock would not go; the seed in force noted again",
                "Only this phone, or a phone restored from its seed phrase, can change or remove the limit.",
                "[foxy] the mint answered after a short wait and the token was kept for the next try with no change",
            )
            for (line in real) assertEquals(line, FieldLog.redact(line))
        } finally {
            FieldLog.wordSet = was
        }
    }

    /** A save already going when the log is cleared never brings the cleared lines back for the next launch: it copied
     * them before the clear and wrote the file after it. Found by the review of GitHub's first Build 34 run, 2026-12-13. */
    @Test
    fun aSaveGoingWhileTheLogIsClearedNeverBringsItBack() {
        val place = TestSupport.tempDir("clear-race")
        val file = java.io.File(place, FieldLog.LAST_RUN_FILE)
        val saves = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            FieldLog.begin(place, FieldLog.banner("0.1.0", 1, false, "16"), false)
            repeat(1_500) { round ->
                FieldLog.write("[foxy] tor: ready $round")
                FieldLog.drain()
                val gate = java.util.concurrent.CyclicBarrier(2)
                val save = saves.submit { gate.await(); FieldLog.saveForNextRun() }
                gate.await()
                FieldLog.clear()
                save.get(20, java.util.concurrent.TimeUnit.SECONDS)
                assertFalse("round $round: the cleared log is back on disk", file.exists())
            }
        } finally {
            saves.shutdownNow()
            FieldLog.resetForTests()
            place.deleteRecursively()
        }
    }
}
