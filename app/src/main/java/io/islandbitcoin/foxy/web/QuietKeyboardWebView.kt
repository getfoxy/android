package io.islandbitcoin.foxy.web

import android.content.Context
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

    companion object {
        fun quiet(imeOptions: Int): Int = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
}
