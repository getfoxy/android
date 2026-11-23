package io.islandbitcoin.foxy.web

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

/**
 * The page's WebView, whose text fields ask the keyboard not to learn what is typed in them (amounts, memos, contact
 * names): IME_FLAG_NO_PERSONALIZED_LEARNING on every input connection (audit 2026-11-23, S30). The seed words use
 * Foxy's own keys and never reach a keyboard. iOS has no such flag.
 */
class QuietKeyboardWebView(context: Context) : WebView(context) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        outAttrs.imeOptions = quiet(outAttrs.imeOptions)
        return connection
    }

    companion object {
        fun quiet(imeOptions: Int): Int = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
}
