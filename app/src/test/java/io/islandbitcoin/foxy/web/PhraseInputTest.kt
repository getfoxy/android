package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review of ab4/host, M4: a keyboard's clipboard suggestion commits a recovery phrase as typing, which the page's paste
 * guard lets by. What the keyboard commits, composes or pastes into the page is checked where it enters the WebView
 * (PhraseInput.Guarded around the WebView's input connection), with the clipboard read's rule, and goes in as nothing;
 * ordinary typing is passed on unread. That a keyboard's chip arrives as `commitText` is a phone's to show.
 */
class PhraseInputTest {
    private val wl = TestSupport.wordlist
    private val refuses: (CharSequence) -> Boolean = { PhraseInput.refuses(it, wl) }
    private val seed = TestSupport.SAVED

    @Test
    fun aPhraseFromTheKeyboardGoesInAsNothing() {
        for (t in listOf(
            seed, seed.uppercase(), seed.split(" ").drop(1).joinToString(" "),
            seed.split(" ").mapIndexed { i, w -> "${i + 1}. $w" }.joinToString("\n"),
            seed.split(" ").joinToString(" ") { it.take(4) },
        )) {
            assertTrue(t, PhraseInput.refuses(t, wl))
            assertEquals(t, "", PhraseInput.entered(t, refuses))
        }
        // the keyboard's Paste key with a phrase on the clipboard pastes nothing; a token pastes
        assertTrue(PhraseInput.pastesNothing(seed, refuses))
        assertFalse(PhraseInput.pastesNothing("cashuBo2FteCJodHRwczovL3Rlc3RudXQ", refuses))
        assertTrue(PhraseInput.isPaste(android.R.id.paste))
        assertTrue(PhraseInput.isPaste(android.R.id.pasteAsPlainText))
        assertFalse(PhraseInput.isPaste(android.R.id.copy))
    }

    @Test
    fun ordinaryTypingIsPassedOnUnread() {
        assertEquals("ten list words of three letters with a letter between", 39, PhraseInput.SHORTEST)
        var asked = 0
        val counting: (CharSequence) -> Boolean = { asked++; PhraseInput.refuses(it, wl) }
        for (t in listOf("a", "w", "winner", "Legal", " ", "legal winner thank year wave sausage", "Coffee with Ana at 3")) {
            assertEquals(t, t, PhraseInput.entered(t, counting))
        }
        assertEquals(null, PhraseInput.entered(null, counting))
        // a long sentence, a token, an invoice: read, and passed on
        for (t in listOf(
            "Remember to call mom about the trip, then water the garden, feed the cat, and check the mail before the bank closes.",
            "cashuBo2FteCJodHRwczovL3Rlc3RudXQuY2FzaHUuc3BhY2VhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEQYXN4QDEzYjM",
            "lnbc10u1pjzq2jhpp5r2fz5w0kx6gl9x3dj8zqvm4f6mq0g2y0q2e8yq8a0s6rd9zv9lqsdqqcqzzsxqyz5vqsp5",
        )) assertEquals(t, t, PhraseInput.entered(t, counting))
        assertEquals("every one asked: short ones answered without reading", 10, asked)
        assertFalse("six list words are read and are no phrase", PhraseInput.refuses("abandon ability able about above absent", wl))
        // without the pinned list: a phrase's worth of words is refused, typing still goes in
        assertTrue(PhraseInput.refuses(seed, null))
        assertFalse(PhraseInput.refuses("winner", null))
        assertFalse(PhraseInput.refuses("Bring the budget sheet and the plan", null))
    }

    /**
     * Delta review of ab4/host, D1: InputConnectionWrapper hands the newer calls straight to its target, past the two
     * overrides, so every call of InputConnection that carries text from the keyboard is Guarded's own: the TextAttribute
     * forms of commitText and setComposingText (API 33), replaceText (API 34), commitCompletion, and a handwriting gesture
     * (API 34, an InsertGesture's text). Read by reflection: the JVM cannot build the wrapper, but it can list its methods.
     */
    @Test
    fun everyCallThatCarriesTextFromTheKeyboardIsChecked() {
        val own = PhraseInput.Guarded::class.java.declaredMethods.map { m -> m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName } }.toSet()
        val carrying = android.view.inputmethod.InputConnection::class.java.methods
            .filter { m -> m.parameterTypes.any { it == CharSequence::class.java } }
            .map { m -> m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName } }.toSet()
        assertEquals(
            setOf("commitText(CharSequence,int)", "commitText(CharSequence,int,TextAttribute)",
                "setComposingText(CharSequence,int)", "setComposingText(CharSequence,int,TextAttribute)",
                "replaceText(int,int,CharSequence,int,TextAttribute)"),
            carrying,
        )
        for (call in carrying) assertTrue("Guarded checks $call", call in own)
        assertTrue("commitCompletion", "commitCompletion(CompletionInfo)" in own)
        assertTrue("a handwriting gesture", "performHandwritingGesture(HandwritingGesture,Executor,IntConsumer)" in own)
        assertTrue("the keyboard's Paste key", "performContextMenuAction(int)" in own)
    }

    @Test
    fun thePagesWebViewWrapsItsInputConnection() {
        val view = File("src/main/java/io/islandbitcoin/foxy/web/QuietKeyboardWebView.kt").readText()
        assertTrue(view.contains("return connection?.let { PhraseInput.Guarded(it, refuses, clipboardText) }"))
        val guarded = File("src/main/java/io/islandbitcoin/foxy/web/PhraseInput.kt").readText()
        for (door in listOf("override fun commitText(", "override fun setComposingText(", "override fun performContextMenuAction(")) {
            assertTrue(door, guarded.contains(door))
        }
        val host = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue(host.contains("view.refuses = { PhraseInput.refuses(it, services.wordlist) }"))
        assertTrue(host.contains("view.clipboardText = { services.clipboard.read() }"))
    }
}
