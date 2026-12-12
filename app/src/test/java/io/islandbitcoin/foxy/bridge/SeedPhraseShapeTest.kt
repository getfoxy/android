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
        assertEquals(4261, SeedPhraseShape.NOSTR_KEY_IGNORED.size)
        // (the page reads them by code point, so the tag characters' two UTF-16 units are one character there too: LOW-1)
        assertTrue(SeedPhraseShape.NOSTR_KEY_IGNORED.all { it <= 0x10FFFF && it !in 0xD800..0xDFFF })
    }

    private val nsecB = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5"
    private fun mark(w: List<String>, ch: String) = w.joinToString(" ") { it.take(2) + ch + it.drop(2) }
    private fun cutEvery(t: String, every: Int, gap: String): String {
        val out = StringBuilder()
        t.forEachIndexed { n, c -> if (n > 0 && n % every == 0) out.append(gap); out.append(c) }
        return out.toString()
    }
    private fun cps(vararg c: Int) = String(c, 0, c.size)
    private fun wide(t: String) = t.map { if (it.code in 0x21..0x7E) (it.code + 0xFEE0).toChar() else it }.joinToString("")
    private fun bold(t: String) = t.codePoints().toArray().map { c ->
        when (c) { in 0x61..0x7A -> 0x1D41A + c - 0x61; in 0x30..0x39 -> 0x1D7CE + c - 0x30; else -> c }
    }.let { String(it.toIntArray(), 0, it.size) }

    /**
     * iOS outside review of Build 31, M8 (SeedPhraseShapeTests at 9c904b80): format characters inside the words (a soft hyphen,
     * direction marks), a label word with a number before every word ("No. 1:", "Row 1:"), and a key cut by format characters,
     * all read through; a chat with one name on every line, and a soft-hyphenated paragraph, still pass.
     */
    @Test
    fun formatCharactersAndNumberedLabelsDoNotHideAPhrase() {
        for (w in listOf(seed, other)) {
            assertTrue("a soft hyphen in every word", looks(mark(w, "\u00AD")))
            assertTrue("a left-to-right mark in every word", looks(mark(w, "\u200E")))
            assertTrue("right-to-left marks and isolates", looks(mark(w, "\u200F\u2067")))
            assertTrue("No. 1: labels", looks(w.mapIndexed { i, x -> "No. ${i + 1}: $x" }.joinToString("\n")))
            assertTrue("Row 1: labels", looks(w.mapIndexed { i, x -> "Row ${i + 1}: $x" }.joinToString("\n")))
        }
        for (gap in listOf("\u00AD", "\u200E", "\u202A", "\u2066")) {
            val out = cutEvery(nsecB, 6, gap)
            assertEquals(out, "a Nostr secret key", SeedPhraseShape.refusedOutright(out))
        }
        val chat = listOf("hi, are you still coming over tonight?", "yes, around eight I think", "great, should I bring anything?",
            "maybe some drinks if you can", "sure, what do you like?", "anything is fine honestly", "ok see you then",
            "running a bit late, sorry", "no worries, take your time", "here now", "come on up").map { "Sam: $it" }
        assertFalse("a chat with one short name on every line", looks(chat.joinToString("\n")))
        assertFalse("a soft-hyphenated paragraph",
            looks("Hy\u00ADphen\u00ADation in a para\u00ADgraph is only a hint for the line break, and nothing more than that."))
        assertEquals(4236, SeedPhraseShape.FORMAT_IGNORED.size)
        assertTrue(SeedPhraseShape.NOSTR_KEY_IGNORED.containsAll(SeedPhraseShape.FORMAT_IGNORED))
    }

    /**
     * iOS review of b32/ext-general, LOW-1: the other characters that show nothing (the combining grapheme joiner, variation
     * selectors, Hangul fillers, tag characters, interlinear marks) inside the words or a key, and a key in fullwidth or
     * mathematical letters (NFKC), are all read through; emoji, a flag, Korean text and fullwidth addresses still pass.
     */
    @Test
    fun ignorablesAndLookAlikeLettersDoNotHideAPhraseOrAKey() {
        for (w in listOf(seed, other)) {
            for (ch in listOf("\u034F", "\uFE0F", cps(0xE0100), "\u3164", "\uFFA0", "\u115F\u1160", cps(0xE0020), cps(0xE0001, 0xE007F), "\uFFF9")) {
                assertTrue("a phrase with ${ch.codePoints().toArray().joinToString { Integer.toHexString(it) }} in every word", looks(mark(w, ch)))
            }
        }
        for (t in listOf(wide(nsecB), wide(nsecB.uppercase()), bold(nsecB), cutEvery(nsecB, 5, "\u034F"), cutEvery(nsecB, 5, cps(0xE0041)),
            cutEvery(nsecB, 5, "\uFE0E\u3164"), "key: " + wide(nsecB) + " keep safe")) {
            assertEquals(t, "a Nostr secret key", SeedPhraseShape.refusedOutright(t))
        }
        for (t in listOf(
            "see you at 8 \u2764\uFE0F\nok " + cps(0x1F44D, 0x1F3FD) + " thanks!\n\u263A\uFE0F great, bring the cake " + cps(0x1F382),
            "Lunch with Sam " + cps(0x1F3F4, 0xE0067, 0xE0062, 0xE0073, 0xE0063, 0xE0074, 0xE007F) + " at noon, then the bank.",
            wide("alice@strike.me"), "\uC548\uB155\uD558\uC138\uC694 \u3164 \uB0B4\uC77C \uBD2C\uC694",
            wide("Pay 2100 sats for coffee"), wide("nsec1vl029mgpspedva04g90vlt"),
        )) {
            assertFalse(t, looks(t))
            assertEquals(t, null, SeedPhraseShape.refusedOutright(t))
        }
    }

    /**
     * iOS outside review of Build 32, L8: the rest of Default_Ignorable_Code_Point and the C0 and C1 controls inside every
     * word hid a phrase from the phone's own filter. Each is read through now; a phrase split by a tab, a line break or NEL is
     * still read as words, and none of the separators is deleted. And what the page is handed (ClipboardFilter.forPage) is
     * nothing for each.
     */
    @Test
    fun theRestOfTheIgnorablesAndTheControlsDoNotHideAPhrase() {
        for (c in listOf(0x180B, 0x180C, 0x180D, 0x180F, 0x17B4, 0x17B5, 0x2065, 0x01, 0x00, 0x08, 0x0E, 0x1F, 0x7F, 0x80, 0x9F,
            0x1BCA0, 0x1BCA3, 0x1D173, 0xFFF0, 0xFFF8, 0xE0080, 0xE0FFF)) {
            val t = mark(seed, cps(c))
            assertTrue("U+${Integer.toHexString(c).uppercase()} in every word", looks(t))
            assertEquals("U+${Integer.toHexString(c).uppercase()}", "", ClipboardFilter.forPage(t, wl))
        }
        for (sep in listOf("\t", "\n", "\r", "\u000B", "\u000C", "\u0085")) {
            assertTrue("words parted by ${sep.codePointAt(0)}", looks(seed.joinToString(sep)))
        }
        for (keep in listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x20)) {
            assertFalse("U+${Integer.toHexString(keep)} parts words; it is not deleted", keep in SeedPhraseShape.FORMAT_IGNORED)
        }
        assertEquals("no character listed twice", SeedPhraseShape.FORMAT_IGNORED.toSet().size, SeedPhraseShape.FORMAT_IGNORED.size)
    }

    /**
     * iOS review of b32/ext2-native: the lists are kept as ranges (and the page is handed the ranges). They hold exactly the
     * code points iOS's lists held when spelled out one by one (as of c0d6901e), and the ranges are sorted and apart.
     */
    @Test
    fun theRangesHoldExactlyTheCodePointsSpelledOutBefore() {
        val formatCf = listOf(0xAD, 0x61C, 0x180E) + (0x200B..0x200F) + (0x202A..0x202E) + (0x2060..0x2064) + (0x2066..0x206F) + listOf(0xFEFF)
        val ignorableMore = listOf(0x34F, 0x115F, 0x1160, 0x3164, 0xFFA0) + (0xFE00..0xFE0F) + (0xFFF9..0xFFFB)
        val ignorableAstral = (0xE0000..0xE007F) + (0xE0100..0xE01EF)
        val rest1 = listOf(0x17B4, 0x17B5, 0x180B, 0x180C, 0x180D, 0x180F, 0x2065) + (0xFFF0..0xFFF8)
        val rest2 = (0x1BCA0..0x1BCA3) + (0x1D173..0x1D17A) + (0xE0080..0xE00FF) + (0xE01F0..0xE0FFF)
        val controls = (0x00..0x08) + (0x0E..0x1F) + (0x7F..0x84) + (0x86..0x9F)
        val format = formatCf + ignorableMore + ignorableAstral + rest1 + rest2 + controls
        val spaces = listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0x85, 0xA0, 0x1680) + (0x2000..0x200A) + listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
        val nostr = spaces + format
        assertEquals(format.sorted(), SeedPhraseShape.FORMAT_IGNORED)
        assertEquals(nostr.sorted(), SeedPhraseShape.NOSTR_KEY_IGNORED)
        for (ranges in listOf(SeedPhraseShape.FORMAT_IGNORED_RANGES, SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES)) {
            ranges.forEachIndexed { i, r ->
                assertTrue(r.first <= r.last)
                if (i > 0) assertTrue("sorted, and apart", r.first > ranges[i - 1].last + 1)
            }
        }
        for (c in nostr) assertTrue(SeedPhraseShape.within(c, SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES))
        for (c in listOf(0x21, 0x41, 0x7E, 0xA1, 0x2010, 0x3001, 0xE1000, 0x10FFFF)) assertFalse(SeedPhraseShape.within(c, SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES))
        assertTrue("the page is handed a few dozen ranges", (SeedPhraseShape.pairs(SeedPhraseShape.FORMAT_IGNORED_RANGES) +
            SeedPhraseShape.pairs(SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES)).length < 2000)
    }
}
