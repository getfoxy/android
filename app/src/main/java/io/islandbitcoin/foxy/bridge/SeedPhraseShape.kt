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
     * (spaces of every width, tabs, line and paragraph breaks) and the invisible ones that split a word without showing. And
     * the format characters and the other characters that show nothing ([FORMAT_IGNORED_RANGES], iOS outside review of Build
     * 31 M8, review of b32/ext-general LOW-1, outside review of Build 32 L8): a soft hyphen or a direction mark inside the key
     * hid it. The key is looked for in the text after NFKC ([cleaned], LOW-1): a fullwidth or mathematical-letter nsec is the
     * nsec. The page guard leaves out the same list ([io.islandbitcoin.foxy.web.PagePasteGuard], handed these ranges).
     */
    val NOSTR_KEY_IGNORED_RANGES: List<IntRange> by lazy {
        merged(
            listOf(
                0x09..0x0D, 0x20..0x20, 0x85..0x85, 0xA0..0xA0, 0x1680..0x1680, 0x2000..0x200A, 0x2028..0x2029, 0x202F..0x202F,
                0x205F..0x205F, 0x3000..0x3000,
            ) + FORMAT_IGNORED_RANGES,
        )
    }
    val NOSTR_KEY_IGNORED: List<Int> by lazy { NOSTR_KEY_IGNORED_RANGES.flatMap { it.toList() } }

    /**
     * Unicode format characters (general category Cf) that show nothing and that text copied from a note or a right-to-left
     * app carries inside words: the soft hyphen, the Arabic letter mark, the Mongolian vowel separator, zero-width spaces and
     * joiners, left-to-right and right-to-left marks, embeddings, overrides and isolates, the word joiner and invisible
     * operators, and the byte order mark. Deleted, not read as a break, before the words are read ([looksLikeOne]): a soft
     * hyphen or a mark inside each word hid a whole phrase (iOS outside review of Build 31, M8). And the other characters
     * that show nothing (Unicode's Default_Ignorable_Code_Point; review of b32/ext-general, LOW-1, and outside review of Build
     * 32, L8): the combining grapheme joiner, the Hangul fillers, the variation selectors, the interlinear annotation marks,
     * the tag characters and the rest of U+E0000 to U+E0FFF, the Khmer inherent vowels, the Mongolian free variation
     * selectors, U+2065, U+FFF0 to U+FFF8, the shorthand format controls and the musical symbol beams; and the C0 and C1
     * controls, but not the tab and the line breaks U+000A to U+000D and U+0085, which part words as a space does. Several
     * are outside the Basic Multilingual Plane (two UTF-16 units each): both checks read by code point. iOS's list exactly
     * (SeedPhraseShape.swift `formatIgnoredRanges` at 9c904b80), kept as ranges: the page guard is handed the ranges, not
     * 4,236 code points one by one.
     */
    val FORMAT_IGNORED_RANGES: List<IntRange> = merged(
        listOf(
            // the format characters (M8)
            0xAD..0xAD, 0x61C..0x61C, 0x180E..0x180E, 0x200B..0x200F, 0x202A..0x202E, 0x2060..0x2064, 0x2066..0x206F,
            0xFEFF..0xFEFF,
            // the other Default_Ignorable_Code_Point (LOW-1)
            0x34F..0x34F, 0x115F..0x1160, 0x3164..0x3164, 0xFFA0..0xFFA0, 0xFE00..0xFE0F, 0xFFF9..0xFFFB,
            0xE0000..0xE007F, 0xE0100..0xE01EF,
            // and the rest of them (L8)
            0x17B4..0x17B5, 0x180B..0x180D, 0x180F..0x180F, 0x2065..0x2065, 0xFFF0..0xFFF8, 0x1BCA0..0x1BCA3,
            0x1D173..0x1D17A, 0xE0080..0xE00FF, 0xE01F0..0xE0FFF,
            // the C0 and C1 controls, but tab, LF, VT, FF, CR and NEL (L8)
            0x00..0x08, 0x0E..0x1F, 0x7F..0x84, 0x86..0x9F,
        ),
    )
    val FORMAT_IGNORED: List<Int> by lazy { FORMAT_IGNORED_RANGES.flatMap { it.toList() } }

    /** The ranges as the page guard is handed them: [[first, last], ...], sorted, none touching another. */
    fun pairs(ranges: List<IntRange>): String = ranges.joinToString(",", "[", "]") { "[${it.first},${it.last}]" }

    /** Sorted, and ranges that overlap or touch made one. */
    fun merged(ranges: List<IntRange>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (r in ranges.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, r.last) else out.add(r)
        }
        return out
    }

    /** Whether code point `c` is in `ranges` (sorted and apart), by halving. */
    fun within(c: Int, ranges: List<IntRange>): Boolean {
        var lo = 0
        var hi = ranges.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val r = ranges[mid]
            if (c < r.first) hi = mid - 1 else if (c > r.last) lo = mid + 1 else return true
        }
        return false
    }

    /**
     * The text as both checks read it (iOS `cleaned`, LOW-1): NFKC first, so a fullwidth letter, a mathematical bold one or a
     * ligature is the plain letter it stands for, then every code point in `ignoring` deleted. NFKC before the deletion, as it
     * can make one (U+FFA0 is U+3164).
     */
    fun cleaned(text: String, ignoring: List<IntRange>): String {
        val raw = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw.codePointAt(i)
            if (!within(c, ignoring)) out.appendCodePoint(c)
            i += Character.charCount(c)
        }
        return out.toString()
    }

    /**
     * One label word, written with a number before every word of a phrase ("No. 1:", "Row 1:", "Line 1 -"), is not counted
     * as another word (iOS outside review of Build 31, M8): the part of [LABEL_LONGEST] letters or fewer, not a list word,
     * that a number follows (before the next part), seen so most often (of those, the first to reach that count), when it is
     * seen so [FEWEST] times or more. Only those, and only one: prose has many short words, and a chat's "Sam:" on every line
     * is followed by no number.
     */
    const val LABEL_LONGEST = 5

    /**
     * Why the page is never handed `text` whatever its words are, or null: too long to look at, or a Nostr secret key (iOS
     * SeedPhraseShape.refusedOutright, Build 30, M17; read through [cleaned] since Build 32).
     */
    fun refusedOutright(text: String): String? {
        if (text.length > LONGEST_TEXT) return "longer than $LONGEST_TEXT characters"
        val b = cleaned(text, NOSTR_KEY_IGNORED_RANGES).lowercase(java.util.Locale.ROOT)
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

    /**
     * The loose check above. The text is read through [cleaned] (NFKC, the format characters and the other invisible ones
     * deleted: a word with a soft hyphen in it is still the word), then as the restore screen reads a cell
     * ([ClipboardFilter.parts]); one label word with a number before each word is read as a label ([LABEL_LONGEST]).
     */
    fun looksLikeOne(text: String, wordlist: List<String>): Boolean {
        if (wordlist.size != 2048) return false
        val kept = cleaned(text, FORMAT_IGNORED_RANGES)
        val parts = ClipboardFilter.parts(kept)
        if (parts.size < FEWEST) return false
        val l = lookup(wordlist)
        val kinds = IntArray(parts.size) { kind(parts[it], l) }
        val numbered = numbered(kept, parts.size)
        // one label word with a number before each word ("No. 1:"), read as a label, not as another word
        val seen = HashMap<String, Int>()
        var label = ""
        var most = 0
        for (i in parts.indices) {
            if (kinds[i] != 2 || !numbered[i] || parts[i].length > LABEL_LONGEST) continue
            val n = (seen[parts[i]] ?: 0) + 1
            seen[parts[i]] = n
            if (n > most) { most = n; label = parts[i] }
        }
        if (most >= FEWEST) for (i in parts.indices) if (numbered[i] && parts[i] == label) kinds[i] = 0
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

    /**
     * Which of the `count` parts of `kept` a number follows before the next part, the text read as [ClipboardFilter.parts]
     * reads it (NFKD, lower case, a to z the parts) and as iOS walks it, a Character at a time: a letter or digit with marks
     * on it is neither a letter a to z nor a digit (so the count of parts made agrees with [ClipboardFilter.parts]).
     */
    private fun numbered(kept: String, count: Int): BooleanArray {
        val x = java.text.Normalizer.normalize(kept, java.text.Normalizer.Form.NFKD).lowercase(java.util.Locale.ROOT)
        val out = BooleanArray(count)
        var made = 0
        var inPart = false
        var i = 0
        while (i < x.length) {
            val c = x.codePointAt(i)
            var j = i + Character.charCount(c)
            while (j < x.length && extends(x.codePointAt(j))) j += Character.charCount(x.codePointAt(j))
            val alone = j == i + 1
            if (alone && c in 'a'.code..'z'.code) {
                if (!inPart) { made += 1; inPart = true }
            } else {
                inPart = false
                if (alone && c in '0'.code..'9'.code && made in 1..count) out[made - 1] = true
            }
            i = j
        }
        return out
    }

    private fun extends(c: Int): Boolean {
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt() ||
            t == Character.COMBINING_SPACING_MARK.toInt()
    }
}
