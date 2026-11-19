package io.islandbitcoin.foxy.seed

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Red team A3: the restore screen took the words through the system keyboard,
 * which any keyboard app installed can be, and which can learn, log or send
 * what is typed. Now Foxy's own keys, which type only what begins a word on
 * the BIP-39 list, and no paste.
 */
class WordKeysTest {
    private val words = TestSupport.wordlist

    @Test
    fun theKeysAreTheTwentySixLetters() {
        assertEquals(('a'..'z').toSet(), WordKeys.ROWS.joinToString("").toSet())
        assertEquals(26, WordKeys.ROWS.joinToString("").length)
    }

    @Test
    fun onlyWhatBeginsAWordOnTheListCanBeTyped() {
        assertEquals("a", WordKeys.type("", 'a', words))
        assertEquals("ab", WordKeys.type("a", 'b', words))
        assertNull("no word begins with xx", WordKeys.type("x", 'x', words))
        assertNull("nor with abx", WordKeys.type("ab", 'x', words))
        assertNull("not a letter", WordKeys.type("a", '1', words))
        assertNull("not a capital", WordKeys.type("", 'A', words))
        assertNull("eight letters is the longest word", WordKeys.type("absolute", 'z', words))
        // every word on the list can be typed, letter by letter
        for (w in words) {
            var cell = ""
            for (c in w) cell = WordKeys.type(cell, c, words) ?: error("$w stopped at $cell")
            assertEquals(w, cell)
        }
    }

    @Test
    fun theOpenKeysAreTheOnesThatLeadToAWord() {
        assertEquals("every letter but x begins a word", ('a'..'z').toSet() - 'x', WordKeys.open("", words))
        val afterZ = WordKeys.open("z", words)
        assertEquals(setOf('e', 'o'), afterZ)
        assertTrue(WordKeys.open("zoo", words).isEmpty())
    }

    @Test
    fun deleteTakesALetterAndAnEmptyCellGoesBack() {
        assertEquals("ab", WordKeys.delete("abc"))
        assertEquals("", WordKeys.delete("a"))
        assertNull(WordKeys.delete(""))
    }

    @Test
    fun theBarOffersWordsFromTheListOnly() {
        assertEquals(listOf("act", "action", "actor", "actress"), WordKeys.suggestions("act", words))
        assertTrue(WordKeys.suggestions("", words).isEmpty())
        for (prefix in listOf("a", "ab", "z", "wo", "zoo")) {
            assertTrue(WordKeys.suggestions(prefix, words).all { it in words })
        }
    }

    /** No system keyboard, no input connection, no clipboard on the restore screen (the old cell was an EditText that took both). */
    @Test
    fun theRestoreScreenTakesNoSystemKeyboardAndNoClipboard() {
        val source = File("src/main/java/io/islandbitcoin/foxy/seed/EnterWordsActivity.kt").readText()
        for (refused in listOf("EditText", "InputConnection", "ClipboardManager", ".clipboard", "android.R.id.paste", "onTextContextMenuItem", "InputMethodManager", "imeOptions", "inputType")) {
            assertFalse("EnterWordsActivity names $refused", source.contains(refused))
        }
    }
}
