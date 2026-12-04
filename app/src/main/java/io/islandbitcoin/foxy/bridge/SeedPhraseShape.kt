package io.islandbitcoin.foxy.bridge

/**
 * Whether clipboard text looks like a written-down recovery phrase, checked loosely (iOS SeedPhraseShape.swift, the review
 * of b31/paste-prompt F2 and R2-1; the neon audit's MED-96 on Android: a stranger word between seed words reset the run).
 *
 * The exact check ([ClipboardFilter.holdsSeedPhrase]'s run of 12 to 24 list words with a right checksum) missed the ways
 * people write a phrase down: two columns copied row by row, "Word 1: …" labels, "1st …", ten or eleven of the words, one or
 * two typed wrong, the four-letter prefixes a metal plate holds, a phrase with another word in the middle, a phrase in a
 * notes file under a heading and beside other entries. Any of those, handed to the page, is a phrase a hostile script can
 * finish with a few thousand guesses against the checksum.
 *
 * So, anywhere in the text, within any stretch of at most [WINDOW] words (words outside it do not count, so a heading or
 * the rest of a notes file does not hide it):
 * - [FEWEST] or more that read as list words: a list word, a list word's four-letter prefix (unique in the English list,
 *   and how a typo after the fourth letter still reads), or, for four letters or more, one letter off a list word (one
 *   added, left out or changed);
 * - at least [FEWEST_EXACT] of those a list word or its prefix outright (so prose, whose words are often one letter off
 *   some list word, is not read as a phrase by near misses alone);
 * - and other words of two letters or more (not "st", "nd", "rd", "th", which a "1st" leaves) no more than a quarter as many.
 *
 * A token, an invoice, an address, an Ecash ID or a payment request has no such stretch of English words; prose has too
 * many other words. A list of ten or more common nouns (a shopping list) is refused too: the page then reads an empty
 * clipboard, which costs a person nothing but typing it. The same rule runs in the page's paste guard
 * ([io.islandbitcoin.foxy.web.PagePasteGuard]).
 */
object SeedPhraseShape {
    /** How many list words make a phrase: two short of the shortest phrase, for words left out or mistyped. */
    const val FEWEST = 10

    /** How many of them must be list words (or prefixes) outright, not one letter off. */
    const val FEWEST_EXACT = 8

    /** The longest stretch of words looked at together. */
    const val WINDOW = 40

    /**
     * The longest clipboard text looked at, in UTF-16 units (JavaScript's length, so the page guard counts the same): far
     * more than the longest token or request a person pastes. Longer text is handed to the page as nothing, never read word
     * by word (iOS SeedPhraseShape.longestText, Build 30; the Android host review, 543).
     */
    const val LONGEST_TEXT = 262_144

    /**
     * A Nostr secret key, as it is written: `nsec1` (the key itself) or `ncryptsec1` (the key under a password, NIP-49),
     * followed by at least [NOSTR_KEY_LETTERS] bech32 letters, in either case. Not a phrase, but a key all the same (M17, the
     * keeper 2026-12-02, 6c). No label words and no memory across pastes, by the same decision.
     */
    val NOSTR_KEY_PREFIXES = listOf("nsec1", "ncryptsec1")

    /** An nsec has 58 letters after its prefix and an ncryptsec more; 50 leaves room for a few cut off. */
    const val NOSTR_KEY_LETTERS = 50

    private const val BECH32 = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

    /**
     * What the Nostr-key check leaves out before it looks (iOS review b30/security L3): every Unicode White_Space character
     * and the invisible ones that split a word without showing, U+200B to U+200D, U+2060 and U+FEFF. All in the Basic
     * Multilingual Plane, one UTF-16 unit each; the page guard leaves out the same list ([PagePasteGuard], handed this one).
     */
    val NOSTR_KEY_IGNORED: List<Int> = listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0x85, 0xA0, 0x1680) +
        (0x2000..0x200A).toList() + listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000) + listOf(0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF)
    private val NOSTR_IGNORED_SET: Set<Int> = NOSTR_KEY_IGNORED.toHashSet()

    /**
     * Why the page is never handed `text` whatever its words are, or null: too long to look at, or a Nostr secret key (iOS
     * SeedPhraseShape.refusedOutright, Build 30, M17).
     */
    fun refusedOutright(text: String): String? {
        if (text.length > LONGEST_TEXT) return "longer than $LONGEST_TEXT characters"
        val squeezed = StringBuilder(text.length)
        for (ch in text) if (ch.code !in NOSTR_IGNORED_SET) squeezed.append(ch)
        val b = squeezed.toString().lowercase(java.util.Locale.ROOT)
        for (prefix in NOSTR_KEY_PREFIXES) {
            if (b.length < prefix.length + NOSTR_KEY_LETTERS) continue
            var at = b.indexOf(prefix)
            while (at >= 0) {
                var n = 0
                while (at + prefix.length + n < b.length && b[at + prefix.length + n] in BECH32) n++
                if (n >= NOSTR_KEY_LETTERS) return "a Nostr secret key"
                at = b.indexOf(prefix, at + 1)
            }
        }
        return null
    }

    /**
     * The longest part that can be one letter off a list word (iOS `longestOff`, c8c8faf1): the longest list word has eight
     * letters, so nine with one added. A longer part is never taken apart: leaving each letter out of a part of n letters
     * makes n strings of n letters, and ten 20,000-letter "words" held PASTE for 11.5 s and hundreds of megabytes on the
     * main thread (review of ab4/host, M1). No answer changes: such a part could never be one letter off.
     */
    @Suppress("ConstPropertyName")
    const val longestOff = 9

    private val ORDINALS = setOf("st", "nd", "rd", "th")

    /** The list, its prefixes, and every list word with one letter left out, for the one-letter-off match. */
    private class Lookup(val list: List<String>) {
        val words: Set<String> = list.toHashSet()
        val prefixes: Set<String> = list.filter { it.length >= 4 }.mapTo(HashSet()) { it.substring(0, 4) }
        val dropped: Set<String> = list.flatMapTo(HashSet()) { withOneLeftOut(it) }
    }

    @Volatile private var cache: Lookup? = null

    private fun lookup(wordlist: List<String>): Lookup {
        cache?.let { if (it.list === wordlist || it.list == wordlist) return it }
        return Lookup(wordlist).also { cache = it }
    }

    fun withOneLeftOut(s: String): List<String> = s.indices.map { i -> s.substring(0, i) + s.substring(i + 1) }

    /** What a part reads as: 1 a list word or prefix, 3 one letter off one, 2 another word, 0 a label or a letter. */
    private fun kind(p: String, l: Lookup): Int {
        if (p in l.words || (p.length >= 4 && p.substring(0, 4) in l.prefixes)) return 1
        if (p.length >= 4 && p.length <= longestOff) {
            // one added (p less a letter is a word), left out (p is a word less a letter), or changed (both less a letter)
            if (p in l.dropped) return 3
            for (d in withOneLeftOut(p)) if (d in l.words || d in l.dropped) return 3
        }
        if (p.length >= 3 || (p.length == 2 && p !in ORDINALS)) return 2
        return 0
    }

    /** The loose check above. The words are read as the restore screen reads a cell ([ClipboardFilter.parts]). */
    fun looksLikeOne(text: String, wordlist: List<String>): Boolean {
        if (wordlist.size != 2048) return false
        val parts = ClipboardFilter.parts(text)
        if (parts.size < FEWEST) return false
        val l = lookup(wordlist)
        val kinds = IntArray(parts.size) { kind(parts[it], l) }
        for (start in kinds.indices) {
            if (kinds[start] != 1 && kinds[start] != 3) continue
            var exact = 0
            var listed = 0
            var other = 0
            for (j in start until minOf(kinds.size, start + WINDOW)) {
                when (kinds[j]) {
                    1 -> { exact += 1; listed += 1 }
                    3 -> listed += 1
                    2 -> other += 1
                }
                if (listed >= FEWEST && exact >= FEWEST_EXACT && other * 4 <= listed) return true
            }
        }
        return false
    }
}
