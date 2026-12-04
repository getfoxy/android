package io.islandbitcoin.foxy.web

import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.inputmethod.InputConnection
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

    /**
     * Review of android-b31, N1: a keyboard app's own paste key (sendKeyEvent through its connection, which Chromium runs
     * past the view's key dispatch) is swallowed by PhraseInput.Guarded and never reaches the WebView's connection. (The
     * JVM's KeyEvent cannot be read here; the rule itself is [aHardwareKeyboardsPasteIsSwallowed]'s.)
     */
    @Test
    fun aKeyboardAppsPasteKeyIsSwallowed() {
        val reached = ArrayList<String>()
        val target = java.lang.reflect.Proxy.newProxyInstance(InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)) { _, m, _ ->
            reached.add(m.name)
            if (m.returnType == java.lang.Boolean.TYPE) true else null
        } as InputConnection
        val paste = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE)
        val guarded = PhraseInput.Guarded(target, { false }, { "clip" }, pasteKey = { it === paste })
        assertTrue(guarded.sendKeyEvent(paste))
        assertTrue("nothing handed to the WebView's connection: $reached", reached.isEmpty())
        assertTrue("Guarded declares sendKeyEvent", PhraseInput.Guarded::class.java.declaredMethods.any { it.name == "sendKeyEvent" })
        val source = File("src/main/java/io/islandbitcoin/foxy/web/PhraseInput.kt").readText()
        assertTrue("the default rule is the view's", "QuietKeyboardWebView.isPasteKey(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isMetaPressed)" in source)
        assertTrue("Guarded's default is it", "private val pasteKey: (KeyEvent) -> Boolean = ::pastes" in source)
    }

    private class FakeNode : AccessibilityNodeInfo() {
        val removed = ArrayList<Any?>()
        override fun removeAction(action: AccessibilityAction?): Boolean { removed.add(action); return true }
    }

    private class FakeProvider : AccessibilityNodeProvider() {
        val nodes = HashMap<Int, FakeNode>()
        val performed = ArrayList<Pair<Int, Int>>()
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? = nodes.getOrPut(virtualViewId) { FakeNode() }
        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean { performed.add(virtualViewId to action); return true }
        override fun findAccessibilityNodeInfosByText(text: String?, virtualViewId: Int): MutableList<AccessibilityNodeInfo>? = mutableListOf(FakeNode(), FakeNode())
        override fun findFocus(focus: Int): AccessibilityNodeInfo? = FakeNode()
    }

    /**
     * Review of android-b31, N2: an accessibility service's ACTION_PASTE on a field's node is refused before Chromium sees
     * it, and Paste is taken out of every node the provider builds or finds. Every other action, ACTION_SET_TEXT included,
     * goes through.
     */
    @Test
    fun anAccessibilityServicesPasteIsRefused() {
        val inner = FakeProvider()
        val p = QuietKeyboardWebView.WithoutPasteProvider(inner)
        assertFalse(p.performAction(7, AccessibilityNodeInfo.ACTION_PASTE, null))
        assertTrue("Chromium never asked to paste", inner.performed.isEmpty())
        for (a in listOf(AccessibilityNodeInfo.ACTION_SET_TEXT, AccessibilityNodeInfo.ACTION_CLICK, AccessibilityNodeInfo.ACTION_COPY, AccessibilityNodeInfo.ACTION_FOCUS)) {
            assertTrue(p.performAction(7, a, null))
        }
        assertEquals(listOf(7 to AccessibilityNodeInfo.ACTION_SET_TEXT, 7 to AccessibilityNodeInfo.ACTION_CLICK, 7 to AccessibilityNodeInfo.ACTION_COPY,
            7 to AccessibilityNodeInfo.ACTION_FOCUS), inner.performed)
        val paste = AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE
        val node = p.createAccessibilityNodeInfo(3) as FakeNode
        assertEquals("Paste taken out of a built node", listOf<Any?>(paste), node.removed)
        val found = p.findAccessibilityNodeInfosByText("x", 3)!!
        assertTrue(found.all { (it as FakeNode).removed == listOf<Any?>(paste) })
        assertEquals(listOf<Any?>(paste), (p.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) as FakeNode).removed)
        assertTrue(QuietKeyboardWebView.refusesAction(AccessibilityNodeInfo.ACTION_PASTE))
        assertFalse(QuietKeyboardWebView.refusesAction(AccessibilityNodeInfo.ACTION_SET_TEXT))
        // the view hands out the wrapped provider, and refuses Paste on its own node too
        val view = File("src/main/java/io/islandbitcoin/foxy/web/QuietKeyboardWebView.kt").readText()
        assertTrue("return WithoutPasteProvider(inner)" in view)
        assertTrue("override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider?" in view)
        assertTrue("if (action == AccessibilityNodeInfo.ACTION_PASTE) false else super.performAccessibilityAction(action, arguments)" in view)
    }
}
