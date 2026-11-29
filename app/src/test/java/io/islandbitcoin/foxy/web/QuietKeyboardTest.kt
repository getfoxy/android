package io.islandbitcoin.foxy.web

import android.view.inputmethod.EditorInfo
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
}
