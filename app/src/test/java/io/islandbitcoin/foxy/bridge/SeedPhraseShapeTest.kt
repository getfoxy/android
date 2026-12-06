package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loose check of clipboard text for a written-down recovery phrase (SeedPhraseShape; iOS SeedPhraseShapeTests.swift,
 * the same cases): every way iOS's reviewer found a phrase passing the exact check is refused, and what a person really
 * pastes (a token, an invoice, an address, an Ecash ID, a payment request, an ordinary note) still passes. The neon audit's
 * MED-96 (a stranger word between seed words reset the run) is "split by other words" and the notes-file cases.
 */
class SeedPhraseShapeTest {
    private val wl = TestSupport.wordlist
    private fun looks(t: String) = SeedPhraseShape.looksLikeOne(t, wl)

    private val seed = "legal winner thank year wave sausage worth useful legal winner thank yellow".split(" ")
    private val other = "abandon ability able about above absent absorb abstract absurd abuse access accident".split(" ")

    @Test
    fun theWaysAPhraseIsWrittenDownAreRefused() {
        for (w in listOf(seed, other)) {
            val cols = (0 until 6).joinToString("\n") { "${it + 1}. ${w[it]}    ${it + 7}. ${w[it + 6]}" }
            assertTrue("plain", looks(w.joinToString(" ")))
            assertTrue("two columns copied row by row", looks(cols))
            assertTrue("Word 1: labels", looks(w.mapIndexed { i, x -> "Word ${i + 1}: $x" }.joinToString("\n")))
            val ord = listOf("st", "nd", "rd")
            assertTrue("1st, 2nd …", looks(w.mapIndexed { i, x -> "${i + 1}${if (i < 3) ord[i] else "th"} $x" }.joinToString(" ")))
            assertTrue("eleven words", looks(w.drop(1).joinToString(" ")))
            assertTrue("ten of the twelve words", looks(w.take(10).joinToString(" ")))
            assertTrue("two words typed wrong altogether", looks((w.take(10) + listOf("xqzv", "qqqq")).joinToString(" ")))
            assertTrue("three words with their first letter wrong (one letter off)",
                looks(w.mapIndexed { i, x -> if (i < 3) "x" + x.drop(1) else x }.joinToString(" ")))
            assertTrue("two columns inside a longer note, under a heading",
                looks("Foxy backup, written down Tuesday, kept inside the drawer\nPlease never share this with anyone at all\n" +
                    cols + "\nAlso the wifi password is on the fridge door, and the gym locker code is 4411"))
            assertTrue("labels inside a notes file with other entries",
                looks("Wifi: hunter2 router upstairs\nGym locker code 4411\n" + w.mapIndexed { i, x -> "Word ${i + 1}: $x" }.joinToString("\n")))
            val typo = w.toMutableList().also { it[3] = it[3].take(4) + "qz" }
            assertTrue("a word typed wrong after its fourth letter", looks(typo.joinToString(" ")))
            val wrong = w.toMutableList().also { it[3] = "zzzzz" }
            assertTrue("a word typed wrong altogether", looks(wrong.joinToString(" ")))
            assertTrue("four-letter prefixes, as on a metal plate", looks(w.joinToString(" ") { it.take(4) }))
            assertTrue("split by other words (MED-96)", looks(w.take(6).joinToString(" ") + " and then " + w.drop(6).joinToString(" ")))
            assertTrue("inside a note", looks("My backup — keep safe!\n" + w.joinToString(", ") + "\n(paper copy in the drawer)"))
            assertTrue("capitals", looks(w.joinToString(" ").uppercase()))
            assertFalse("nine words are not taken for one", looks(w.take(9).joinToString(" ")))
        }
    }

    @Test
    fun whatAPersonReallyPastesStillPasses() {
        val fine = listOf(
            "cashuBo2FteCJodHRwczovL3Rlc3RudXQuY2FzaHUuc3BhY2VhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEQYXN4QDEzYjM",
            "cashuAeyJ0b2tlbiI6W3sibWludCI6Imh0dHBzOi8vbWludC5taW5pYml0cy5jYXNoL0JpdGNvaW4iLCJwcm9vZnMiOlt7ImlkIjoiMDA1MDA1NTBmMDQ5NGQ1ZCIsImFtb3VudCI6MiwiYyI6IjAyYmM5MDk3OTk3ZDgxYWZiMmNjNzM0NmI1ZTQzNDVhOTM0NmJkMmE1MDZlYjc5NThhZGIifV19XX0",
            "lnbc10u1pjzq2jhpp5r2fz5w0kx6gl9x3dj8zqvm4f6mq0g2y0q2e8yq8a0s6rd9zv9lqsdqqcqzzsxqyz5vqsp5",
            "lightning:LNBC2500N1PJ9XQZZPP5QQQSYQCYQ5RQWZQFQQQSYQCYQ5RQWZQFQQQSYQCYQ5RQWZQFQYPQDQ5XYSXXATSYP3K7ENXV4JSXQZPU",
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq",
            "bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297",
            "alice@strike.me", "\$alice",
            "LNURL1DP68GURN8GHJ7UM9WFMXJCM99E3K7MF0V9CXJ0M385EKVCENXC6R2C35XVUKXEFCV5MKVV34X5EKZD3EV56NYD3HXQURZEPEXEJXXEPNXSCRVWFNV9NXZCN9XQ6XYEFHVGCXXCMYXYMNSERXFQ5FNS",
            "creqApWF0YWNhYQBhdWNzYXRhbYF4Imh0dHBzOi8vbm9mZWVzLnRlc3RudXQuY2FzaHUuc3BhY2U",
            "ecashid1qvqsyqjqgpzq5v8x7g9wch0ehq4a9x0m7dz2y0z5w4lr8u8kx0c3l7n2q4k9f3z2s9yq",
            "Hi Sam, thanks for dinner last night. Can you send me the photos from the beach when you get a chance? Also remind me " +
                "about the concert ticket for Friday, I think we need to buy them before the price goes up again next week.",
            "Remember to call mom about the trip, then water the garden, feed the cat, and check the mail before the bank closes.",
            "Meeting moved to Tuesday afternoon. Bring the budget sheet, the project plan and the client list. Parking is behind the " +
                "office building near the main gate.",
            "Coffee with Ana at 3", "",
        )
        for (t in fine) assertFalse(t, looks(t))
        // and random token-shaped and invoice-shaped strings, from iOS's fixed seed (the same xorshift)
        var x = 0x9E3779B97F4A7C15uL
        fun next(n: Int): Int {
            x = x xor (x shl 13); x = x xor (x shr 7); x = x xor (x shl 17)
            return (x % n.toULong()).toInt()
        }
        val b64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val b32 = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
        var refused = 0
        repeat(300) {
            if (looks("cashuB" + String(CharArray(200 + next(4000)) { b64[next(b64.length)] }))) refused += 1
            if (looks("lnbc" + String(CharArray(200 + next(1300)) { b32[next(b32.length)] }))) refused += 1
        }
        assertEquals("random tokens and invoices", 0, refused)
    }

    /** iOS c8c8faf1 (review of ab4/host, M1): a part is taken apart letter by letter only at nine letters or fewer. */
    @Test
    fun aVeryLongWordIsNotTakenApartLetterByLetter() {
        assertEquals("the longest list word, and one letter added", SeedPhraseShape.longestOff - 1, wl.maxOf { it.length })
        val big = (0 until 10).joinToString(" ") { "zq" + ('b' + it) + "x".repeat(20_000) }
        val t0 = System.nanoTime()
        assertFalse("ten nonsense words are no phrase", looks(big))
        assertTrue("and are answered at once: ${(System.nanoTime() - t0) / 1_000_000} ms", System.nanoTime() - t0 < 2_000_000_000L)
        // nine letters are still read: eight list words and two of the longest with a letter added in front
        val longest = wl.filter { it.length == SeedPhraseShape.longestOff - 1 }.take(2).map { "q$it" }
        assertEquals(2, longest.size)
        assertTrue("one letter added to an eight-letter word", looks((other.take(8) + longest).joinToString(" ")))
        // and what PASTE hands the page, the exact check behind it included, is as quick
        val t1 = System.nanoTime()
        assertEquals(big, ClipboardFilter.forPage(big, wl))
        assertTrue("forPage: ${(System.nanoTime() - t1) / 1_000_000} ms", System.nanoTime() - t1 < 2_000_000_000L)
    }

    @Test
    fun itReadsWordsAsTheRestoreScreenDoes() {
        assertEquals(listOf("abandon", "ability", "fix"), ClipboardFilter.parts("1. Abandon\n2.ABILITY, ﬁx"))
        assertFalse("no list, no answer", SeedPhraseShape.looksLikeOne(other.joinToString(" "), listOf("abandon")))
    }

    /** What the page is handed (ClipboardFilter.forPage) now refuses these too: the exact check alone handed them over. */
    @Test
    fun thePageIsHandedNoneOfThem() {
        val cols = (0 until 6).joinToString("\n") { "${it + 1}. ${seed[it]}    ${it + 7}. ${seed[it + 6]}" }
        for (t in listOf(cols, seed.drop(1).joinToString(" "), seed.joinToString(" ") { it.take(4) })) {
            assertEquals(t, "", ClipboardFilter.forPage(t, wl))
        }
        assertEquals("lnbc10u1pjzq2jhpp5", ClipboardFilter.forPage("lnbc10u1pjzq2jhpp5", wl))
    }

    /**
     * iOS Build 30 (SeedPhraseShapeTests at ab276d8b; M17, the keeper 2026-12-02, 6c; review b30/security L3; the Android host
     * review, 543): a Nostr secret key, whole or split by spaces, breaks or zero-width characters, in either case, and text too
     * long to look at, are refused outright, and the page is handed nothing for them; a sentence naming the prefix is not.
     */
    @Test
    fun aNostrSecretKeyOrTextTooLongIsRefusedOutright() {
        val wl = TestSupport.wordlist
        val nsec = "nsec1" + "qpzry9x8gf2tvdw0s3jn54khce6mua7l".repeat(2).take(58)
        val refused = listOf(
            nsec, nsec.uppercase(), "my key: $nsec keep it", nsec.take(20) + "\u200b" + nsec.drop(20),
            nsec.take(30) + "\n" + nsec.drop(30), nsec.take(10) + "\u3000" + nsec.drop(10), "ncryptsec1" + "q".repeat(60),
            "x".repeat(SeedPhraseShape.LONGEST_TEXT + 1),
        )
        for (t in refused) {
            assertTrue(t.take(30), SeedPhraseShape.refusedOutright(t) != null)
            assertEquals(t.take(30), "", ClipboardFilter.forPage(t, wl))
        }
        assertEquals("a Nostr secret key", SeedPhraseShape.refusedOutright(nsec))
        for (t in listOf("an nsec1 key starts so", "nsec1" + "q".repeat(49), "x".repeat(SeedPhraseShape.LONGEST_TEXT), "cashuB" + "a".repeat(400))) {
            assertEquals(t.take(30), null, SeedPhraseShape.refusedOutright(t))
        }
        assertEquals("a token goes through", "cashuBabc", ClipboardFilter.forPage("cashuBabc", wl))
        assertEquals(30, SeedPhraseShape.NOSTR_KEY_IGNORED.size)
    }
}
