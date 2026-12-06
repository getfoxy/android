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

    /**
     * Review of android-b31, M2: a keyboard's clipboard chip holding an nsec (or text over the length cap) commits it as
     * typing, which the page's paste guard never sees. It goes in as nothing, with the list and without it (Build 30 M17:
     * the page is never handed an nsec).
     */
    @Test
    fun aNostrSecretKeyOrOverLongTextFromTheKeyboardGoesInAsNothing() {
        val bech = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
        val nsec = "nsec1" + (0 until 58).map { bech[(it * 7) % bech.length] }.joinToString("")
        val ncrypt = "ncryptsec1" + (0 until 60).map { bech[(it * 5) % bech.length] }.joinToString("")
        val long = "a".repeat(300_000)
        for (t in listOf(nsec, nsec.uppercase(), "my key: $nsec", ncrypt, long)) {
            assertTrue(t.take(40), PhraseInput.refuses(t, wl))
            assertTrue(t.take(40), PhraseInput.refuses(t, null))
            assertEquals(t.take(40), "", PhraseInput.entered(t, refuses))
            assertTrue(t.take(40), PhraseInput.pastesNothing(t, refuses))
        }
        // an npub (public) is typing like any other
        val npub = "npub1" + (0 until 58).map { bech[(it * 7) % bech.length] }.joinToString("")
        assertFalse(PhraseInput.refuses(npub, wl))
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

    /**
     * No system Paste and no drop into Foxy's page (the keeper's decision of 2026-12-03, "A"; iOS NoSystemPaste, Build 30):
     * the selection menu loses its paste items, the keyboard's Paste key pastes nothing whatever the clipboard holds, and a
     * drop is refused at its start. Held by the source, as the WebView's own menus need a device (DEVICE-TESTS).
     */
    @Test
    fun noSystemPasteAndNoDropIntoThePage() {
        assertEquals(listOf(android.R.id.paste, android.R.id.pasteAsPlainText),
            PhraseInput.pasteItems(listOf(android.R.id.copy, android.R.id.paste, android.R.id.selectAll, android.R.id.pasteAsPlainText, android.R.id.cut)))
        assertEquals(emptyList<Int>(), PhraseInput.pasteItems(listOf(android.R.id.copy, android.R.id.selectAll)))
        val view = File("src/main/java/io/islandbitcoin/foxy/web/QuietKeyboardWebView.kt").readText()
        for (door in listOf(
            "override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =",
            "override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =",
            "override fun onDragEvent(event: DragEvent?): Boolean = false",
            "override fun dispatchDragEvent(event: DragEvent?): Boolean = false",
            "inner.onCreateActionMode(mode, menu).also { withoutPaste(menu) }",
            "inner.onPrepareActionMode(mode, menu).also { withoutPaste(menu) }",
        )) assertTrue(door, view.contains(door))
        val guarded = File("src/main/java/io/islandbitcoin/foxy/web/PhraseInput.kt").readText()
        assertTrue("the Paste key pastes nothing, whatever the clipboard holds",
            Regex("""if \(isPaste\(id\)\) \{[^}]*return true""").containsMatchIn(guarded))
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
