package io.islandbitcoin.foxy.web

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 2026-11-23 (S30): the page's text fields ask the keyboard not to learn what is typed. */
class QuietKeyboardTest {
    @Test
    fun everyInputConnectionAsksTheKeyboardNotToLearn() {
        assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, QuietKeyboardWebView.quiet(0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals("what was asked stays", EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            QuietKeyboardWebView.quiet(EditorInfo.IME_ACTION_DONE))
        val host = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("the page's WebView is the quiet one", "val view = QuietKeyboardWebView(activity)" in host)
    }

    /**
     * Review of android-b31, M3: a hardware keyboard's Ctrl+V, Ctrl+Shift+V, Shift+Insert and Paste key are swallowed by the
     * page's WebView (the keeper's decision "A", no system Paste), at the pre-IME, view and shortcut stages. Typing, Ctrl+C,
     * Ctrl+Insert and a plain V go through. (No Robolectric here: the rule is read as numbers, the wiring from the source.)
     */
    @Test
    fun aHardwareKeyboardsPasteIsSwallowed() {
        val k = QuietKeyboardWebView
        assertTrue("Paste key", k.isPasteKey(KeyEvent.KEYCODE_PASTE, ctrl = false, shift = false, meta = false))
        assertTrue("Ctrl+V", k.isPasteKey(KeyEvent.KEYCODE_V, ctrl = true, shift = false, meta = false))
        assertTrue("Ctrl+Shift+V", k.isPasteKey(KeyEvent.KEYCODE_V, ctrl = true, shift = true, meta = false))
        assertTrue("Meta+V", k.isPasteKey(KeyEvent.KEYCODE_V, ctrl = false, shift = false, meta = true))
        assertTrue("Shift+Insert", k.isPasteKey(KeyEvent.KEYCODE_INSERT, ctrl = false, shift = true, meta = false))
        assertFalse("V", k.isPasteKey(KeyEvent.KEYCODE_V, ctrl = false, shift = false, meta = false))
        assertFalse("Shift+V", k.isPasteKey(KeyEvent.KEYCODE_V, ctrl = false, shift = true, meta = false))
        assertFalse("Ctrl+C", k.isPasteKey(KeyEvent.KEYCODE_C, ctrl = true, shift = false, meta = false))
        assertFalse("Ctrl+Insert copies", k.isPasteKey(KeyEvent.KEYCODE_INSERT, ctrl = true, shift = false, meta = false))
        assertFalse("Insert", k.isPasteKey(KeyEvent.KEYCODE_INSERT, ctrl = false, shift = false, meta = false))
        assertFalse("Enter", k.isPasteKey(KeyEvent.KEYCODE_ENTER, ctrl = true, shift = false, meta = false))
        val view = File("src/main/java/io/islandbitcoin/foxy/web/QuietKeyboardWebView.kt").readText()
        for (stage in listOf("dispatchKeyEventPreIme", "dispatchKeyEvent", "dispatchKeyShortcutEvent")) {
            assertTrue(stage, Regex("override fun $stage\\(event: KeyEvent\\?\\): Boolean =\\s+if \\(event != null && pasteKey\\(event\\)\\) true").containsMatchIn(view))
        }
    }
}
