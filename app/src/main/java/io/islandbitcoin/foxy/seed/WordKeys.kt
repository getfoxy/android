package io.islandbitcoin.foxy.seed

import io.islandbitcoin.foxy.keychain.BIP39

/**
 * Foxy's own keyboard for the restore screen (red team A3, the keeper's decision
 * A of 2026-11-13): no system or other app's keyboard ever sees a seed word, so
 * none can learn, log or send it. Twenty-six letters, a delete key, and words
 * from the BIP-39 list only; nothing is ever pasted or copied.
 *
 * Pure: what each key does to the cell being typed. EnterWordsActivity draws it.
 */
object WordKeys {
    /** The letters, as a phone's keyboard has them. */
    val ROWS: List<String> = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    /** The longest BIP-39 word: a cell holds no more. */
    const val LONGEST = 8

    /** The letters that, typed after `prefix`, still begin a word on the list: every other key is dimmed and does nothing. */
    fun open(prefix: String, wordlist: List<String>): Set<Char> =
        ROWS.joinToString("").filter { BIP39.suggestions(prefix + it, wordlist, 1).isNotEmpty() }.toSet()

    /** The cell after `letter` is typed into `cell`; null when no word on the list begins with it (nothing changes). */
    fun type(cell: String, letter: Char, wordlist: List<String>): String? {
        if (letter !in 'a'..'z' || cell.length >= LONGEST) return null
        val next = cell + letter
        return if (BIP39.suggestions(next, wordlist, 1).isNotEmpty()) next else null
    }

    /** The cell after delete: one letter fewer. Null for an empty cell: the delete goes back to the cell before. */
    fun delete(cell: String): String? = if (cell.isEmpty()) null else cell.dropLast(1)

    /** The words on the list that begin with what is typed, the word itself first where it is one: what the bar above the keys offers. */
    fun suggestions(cell: String, wordlist: List<String>): List<String> = BIP39.suggestions(cell, wordlist)
}
