package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.keychain.BIP39

/**
 * The clipboard around the seed and the money (Foxy/Bridge/SeedPasteboard.swift
 * and FoxyBridge.swift `handleCopy`), the rules apart from Android's
 * ClipboardManager so the JVM tests hold them:
 *
 * - the page is never handed a seed phrase from the clipboard: text that holds
 *   one reads as "" ([forPage]);
 * - Foxy's own copies are labelled `foxy:<nonce>`, so the restore screen can
 *   refuse words Foxy itself put there ([isFoxys]: a page could otherwise copy
 *   words it knows and lead the person to restore them as their own, review M8),
 *   and a sensitive copy is cleared after [EXPIRE_MS] only while it is still the
 *   copy Foxy made ([expired]);
 * - a sensitive copy carries `android.content.extra.IS_SENSITIVE`, which keeps
 *   it out of the clipboard preview and keyboard suggestions (the string key,
 *   which Android 12L and earlier read too, rather than the API 33 constant).
 *
 * What Android cannot do, said in SECURITY-INVARIANTS.md S23: no device-only
 * flag like iOS's `.localOnly`, so a vendor's clipboard sync may carry a copy
 * off the phone; the clear is Foxy's own timer, which dies with the process
 * (it is checked again when Foxy has focus); and the share sheet's own Copy has
 * no callback, so a token copied there is not Foxy's label and never expires.
 */
object ClipboardFilter {
    const val SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"

    /** A sensitive copy is cleared this long after it was made, if it is still Foxy's. */
    const val EXPIRE_MS = 120_000L

    const val LABEL_PREFIX = "foxy:"

    /** Said on the restore screen when the clipboard holds words Foxy copied. */
    const val PASTE_REFUSAL = "These words were copied inside Foxy. Type or paste words you wrote down yourself."

    /** The reply to `copy` with nothing to copy (contract `copy` errors). */
    const val NOTHING_TO_COPY = "nothing to copy"

    /**
     * The most a copy carries (audit 2026-11-23): Android's clipboard goes through one binder call, which throws on the main
     * thread past about 1 MB (two bytes a character) and ended Foxy. A token of a hundred pieces is about 90,000.
     */
    const val MOST_COPY_CHARS = 400_000
    const val TOO_LONG_TO_COPY = "too long to copy"

    /**
     * The most checksums [holdsSeedPhrase] works out before it takes the text for one that holds a phrase (audit 2026-11-23):
     * a clipboard of hundreds of KB of list words cost 5 checks a word on the main thread. A note, or a phrase in one, takes
     * a few hundred.
     */
    const val MOST_CHECKS = 20_000

    private val LENGTHS = listOf(12, 15, 18, 21, 24)

    /**
     * The words in a text as the restore screen reads a cell
     * (SeedScreens.swift `SeedEntry.parts`): in NFKD form first, as BIP-39 reads
     * the words (a word typed in fullwidth letters is that word; iOS 9b291834,
     * red team FSV-L2), lowercased, split at anything that is not a letter a to z.
     */
    fun parts(typed: String): List<String> =
        java.text.Normalizer.normalize(typed, java.text.Normalizer.Form.NFKD).lowercase(java.util.Locale.ROOT)
            // a letter with marks on it is one character, and not a to z (as Swift reads "ü" in NFKD form)
            .replace(MARKED, " ")
            .split(Regex("[^a-z]+")).filter { it.isNotEmpty() }

    private val MARKED = Regex("\\p{L}\\p{M}+")

    /**
     * Whether `text` holds a BIP-39 phrase: 12, 15, 18, 21 or 24 words in a row
     * that are on the list and have a right checksum, read as the restore
     * screen reads words, so a numbered list or a phrase inside a note counts.
     * Or anything that looks like one written down, loosely ([SeedPhraseShape]:
     * ten or more list words within any 40, prefixes and words one letter off
     * counted, in columns, under labels, mistyped or interrupted; iOS 36b8a82b).
     */
    fun holdsSeedPhrase(text: String, wordlist: List<String>): Boolean {
        if (wordlist.size != 2048) return false
        if (SeedPhraseShape.looksLikeOne(text, wordlist)) return true
        val run = ArrayList<String>()
        var checks = 0
        fun runHoldsOne(): Boolean {
            for (length in LENGTHS) {
                if (run.size < length) continue
                for (start in 0..(run.size - length)) {
                    // past the budget, taken as holding one: never handed on unread, never a freeze
                    if (++checks > MOST_CHECKS) return true
                    if (BIP39.isValid(run.subList(start, start + length), wordlist)) return true
                }
            }
            return false
        }
        for (part in parts(text)) {
            if (BIP39.index(part, wordlist) != null) {
                run.add(part)
            } else {
                if (runHoldsOne()) return true
                run.clear()
            }
        }
        return runHoldsOne()
    }

    /**
     * What the page may be handed of clipboard text: nothing, when it holds a
     * seed phrase, as if the clipboard held nothing usable. Without the pinned
     * wordlist nothing can be checked, so nothing is handed over. Nothing either for a Nostr secret key or text too long
     * to look at ([SeedPhraseShape.refusedOutright], iOS Build 30).
     */
    fun forPage(text: String, wordlist: List<String>?): String {
        if (text.isEmpty()) return text
        SeedPhraseShape.refusedOutright(text)?.let { why ->
            io.islandbitcoin.foxy.debug.Log.line("[foxy] clipboard: it held $why; the page was not given it")
            return ""
        }
        if (wordlist == null) return ""
        return if (holdsSeedPhrase(text, wordlist)) "" else text
    }

    /** The clip label of one of Foxy's copies. */
    fun label(nonce: String): String = LABEL_PREFIX + nonce

    /** Whether a clip label is one of Foxy's copies. */
    fun isFoxys(label: CharSequence?): Boolean = label != null && label.startsWith(LABEL_PREFIX)

    /**
     * Whether the clip now on the clipboard should be cleared: it is still the
     * sensitive copy Foxy made (its label carries that copy's nonce) and
     * [EXPIRE_MS] have passed since. Anything copied since is never touched.
     * `now` and `copiedAt` are the same monotonic clock.
     */
    fun expired(currentLabel: CharSequence?, nonce: String?, copiedAt: Long?, now: Long): Boolean {
        if (nonce == null || copiedAt == null) return false
        if (currentLabel?.toString() != label(nonce)) return false
        return now - copiedAt >= EXPIRE_MS
    }
}
