package io.islandbitcoin.foxy.web

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.ActionMode
import android.view.DragEvent
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

/**
 * The page's WebView, whose text fields ask the keyboard not to learn what is typed in them (amounts, memos, contact
 * names): IME_FLAG_NO_PERSONALIZED_LEARNING on every input connection (audit 2026-11-23, S30). The seed words use
 * Foxy's own keys and never reach a keyboard. iOS has no such flag. And what the keyboard commits, composes or pastes is
 * checked for a recovery phrase first ([PhraseInput.Guarded]).
 */
class QuietKeyboardWebView(context: Context) : WebView(context) {
    init {
        /* Nothing typed or shown in the page goes to an autofill service or to content capture (outside audit #3, M9): the
         * page's fields hold amounts, memos, contact names, tokens and words, and a third-party autofill service is otherwise
         * handed each field's text through the WebView's virtual structure. FLAG_SECURE already keeps content capture off
         * the window; this says so on the view as well, for the page and everything under it. The keyboard is not autofill:
         * typing, the input connection and the page's own fields are as they were (instrumented: PageFieldsTest). */
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
    }

    /** Whether text from the keyboard holds a recovery phrase ([PhraseInput.refuses]); set by WebHost. */
    var refuses: (CharSequence) -> Boolean = { false }

    /** The clipboard's text, for the keyboard's Paste key; set by WebHost. */
    var clipboardText: () -> String = { "" }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        outAttrs.imeOptions = quiet(outAttrs.imeOptions)
        // and no recovery phrase from the keyboard's clipboard strip or Paste key (review of ab4/host, M4)
        return connection?.let { PhraseInput.Guarded(it, refuses, clipboardText) }
    }

    /*
     * No system Paste and no drop into Foxy's page (the keeper's decision of 2026-12-03, "A"; iOS NoSystemPaste.swift,
     * Build 30): the clipboard reaches the page only through the bridge (`clipboard`, where a recovery phrase is answered as
     * nothing), whatever field the page made. Three doors on Android: the text selection menu's Paste items (taken out of
     * every action mode this view starts, `withoutPaste`), the keyboard's Paste key ([PhraseInput.Guarded]
     * `performContextMenuAction`), and a drag from another app (refused at its start, `onDragEvent`). And a hardware keyboard's
     * paste keys (Ctrl+V, Ctrl+Shift+V, Shift+Insert, the Paste key: a Bluetooth or USB keyboard, Samsung DeX, ChromeOS), which
     * Chromium's own key handling would paste with, are swallowed before the keyboard app or the page hears them
     * ([isPasteKey]; review of android-b31, M3; iOS refuses ⌘V with `paste:`). Page script cannot undo any of it. What stays: a keyboard's own clipboard strip types the text it holds (commitText), which the phrase check
     * of [PhraseInput.Guarded] still holds to.
     */
    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
        super.startActionMode(callback?.let { WithoutPaste(it) })

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(callback?.let { WithoutPaste(it) }, type)

    /** A hardware keyboard's paste, swallowed at every stage a key passes: before the keyboard app, at the view, and as a shortcut. */
    override fun dispatchKeyEventPreIme(event: KeyEvent?): Boolean =
        if (event != null && pasteKey(event)) true else super.dispatchKeyEventPreIme(event)

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean =
        if (event != null && pasteKey(event)) true else super.dispatchKeyEvent(event)

    override fun dispatchKeyShortcutEvent(event: KeyEvent?): Boolean =
        if (event != null && pasteKey(event)) true else super.dispatchKeyShortcutEvent(event)

    private fun pasteKey(event: KeyEvent): Boolean = PhraseInput.pastes(event)

    /*
     * An accessibility service's Paste (TalkBack's, or any service's ACTION_PASTE on a field's node), which Chromium answers
     * with a paste of its own past every other door (review of android-b31, N2; iOS's goes through the refused `paste:`):
     * refused, and taken out of every node, so no service offers it. ACTION_SET_TEXT puts in the service's own text, not
     * the clipboard, and stays.
     */
    private var providers: Pair<AccessibilityNodeProvider, AccessibilityNodeProvider>? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
        val inner = super.getAccessibilityNodeProvider() ?: return null
        providers?.let { (was, wrapped) -> if (was === inner) return wrapped }
        return WithoutPasteProvider(inner).also { providers = inner to it }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean =
        if (action == AccessibilityNodeInfo.ACTION_PASTE) false else super.performAccessibilityAction(action, arguments)

    /** The WebView's accessibility nodes, with Paste refused and taken out of each one ([refusesAction], [withoutPaste]). */
    internal class WithoutPasteProvider(private val inner: AccessibilityNodeProvider) : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? =
            inner.createAccessibilityNodeInfo(virtualViewId)?.also { withoutPaste(it) }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean =
            if (refusesAction(action)) false else inner.performAction(virtualViewId, action, arguments)

        override fun findAccessibilityNodeInfosByText(text: String?, virtualViewId: Int): MutableList<AccessibilityNodeInfo>? =
            inner.findAccessibilityNodeInfosByText(text, virtualViewId)?.onEach { withoutPaste(it) }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? = inner.findFocus(focus)?.also { withoutPaste(it) }

        override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?) =
            inner.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
    }


    /** A drop from another app: refused at its start, so the page hears nothing of it. */
    override fun onDragEvent(event: DragEvent?): Boolean = false

    override fun dispatchDragEvent(event: DragEvent?): Boolean = false

    /** The page's selection menu, as WebView builds it, with every paste item taken out each time it is made or prepared. */
    private class WithoutPaste(private val inner: ActionMode.Callback) : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onCreateActionMode(mode, menu).also { withoutPaste(menu) }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onPrepareActionMode(mode, menu).also { withoutPaste(menu) }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
            if (PhraseInput.isPaste(item.itemId)) true else inner.onActionItemClicked(mode, item)

        override fun onDestroyActionMode(mode: ActionMode) = inner.onDestroyActionMode(mode)

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (inner is ActionMode.Callback2) inner.onGetContentRect(mode, view, outRect) else super.onGetContentRect(mode, view, outRect)
        }
    }

    companion object {
        fun quiet(imeOptions: Int): Int = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

        /**
         * Whether a hardware key pastes: the Paste key, Ctrl+V (with Shift or not; Meta+V as well), or Shift+Insert (Ctrl+Insert
         * copies, and is left alone). Down, repeat and up alike, so Chromium hears no part of it.
         */
        fun isPasteKey(keyCode: Int, ctrl: Boolean, shift: Boolean, meta: Boolean): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_PASTE -> true
            KeyEvent.KEYCODE_V -> ctrl || meta
            KeyEvent.KEYCODE_INSERT -> shift && !ctrl
            else -> false
        }

        /** Whether an accessibility action is refused on the page: Paste alone. */
        fun refusesAction(action: Int): Boolean = action == AccessibilityNodeInfo.ACTION_PASTE

        /** `node` with Paste taken out of the actions it offers. */
        fun withoutPaste(node: AccessibilityNodeInfo) {
            node.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE)
        }

        /** Every paste item of `menu` taken out ([PhraseInput.pasteItems]). */
        fun withoutPaste(menu: Menu) {
            val ids = (0 until menu.size()).map { menu.getItem(it).itemId }
            for (id in PhraseInput.pasteItems(ids)) menu.removeItem(id)
        }
    }
}
