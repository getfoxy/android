package io.islandbitcoin.foxy.web

import android.os.Build
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InsertGesture
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import java.util.function.IntConsumer
import io.islandbitcoin.foxy.bridge.ClipboardFilter
import io.islandbitcoin.foxy.bridge.SeedPhraseShape
import io.islandbitcoin.foxy.debug.Log

/**
 * Text the keyboard puts into the page's fields, checked where it enters the WebView (review of ab4/host, M4).
 *
 * Android's keyboards offer what was just copied as a chip in their suggestion strip, and keep a clipboard panel. Tapping
 * one commits the text through the input connection (`commitText`), and the page hears typing (`beforeinput` with
 * `insertText`), not a paste, so the page's paste guard ([PagePasteGuard]) lets it by. So the page's WebView
 * ([QuietKeyboardWebView]) wraps its input connection: text the keyboard commits or composes, and its own Paste key, that
 * holds a recovery phrase (the clipboard read's rule, [ClipboardFilter.holdsSeedPhrase]) goes in as nothing, as the
 * clipboard read answers "" for one. No page script can reach this.
 *
 * Ordinary typing is untouched: a key, a word or a correction is far shorter than [SHORTEST], below which no text can hold
 * ten list words, and is passed on unread.
 */
object PhraseInput {
    /**
     * The shortest text that can look like a phrase: [SeedPhraseShape.FEWEST] list words of at least three letters with a
     * letter between each (a part of two letters never counts as a list word; the exact check needs twelve).
     */
    const val SHORTEST = SeedPhraseShape.FEWEST * 3 + (SeedPhraseShape.FEWEST - 1)

    /**
     * Whether `text` from the keyboard holds a recovery phrase and so goes in as nothing. Without the pinned list nothing
     * can be checked: then text of as many words as a phrase is refused, and shorter text passes, so typing still works.
     */
    fun refuses(text: CharSequence?, wordlist: List<String>?): Boolean {
        if (text == null || text.length < SHORTEST) return false
        val t = text.toString()
        if (wordlist == null || wordlist.size != 2048) return ClipboardFilter.parts(t).size >= SeedPhraseShape.FEWEST
        return ClipboardFilter.holdsSeedPhrase(t, wordlist)
    }

    /** What the keyboard's text becomes: itself, or nothing when [refuses] says so. */
    fun entered(text: CharSequence?, refuses: (CharSequence) -> Boolean): CharSequence? {
        if (text == null || !refuses(text)) return text
        Log.line("[foxy] keyboard: text holding a recovery phrase was not put into the page")
        return ""
    }

    /** Whether the keyboard's Paste of `clip` is answered with nothing, as the clipboard read answers a phrase. */
    fun pastesNothing(clip: CharSequence, refuses: (CharSequence) -> Boolean): Boolean {
        if (!refuses(clip)) return false
        Log.line("[foxy] keyboard: a Paste of a recovery phrase put nothing into the page")
        return true
    }

    /** Whether a context menu action is the keyboard's Paste, which puts the clipboard into the field. */
    fun isPaste(id: Int): Boolean = id == android.R.id.paste || id == android.R.id.pasteAsPlainText

    /**
     * The WebView's own input connection, with what the keyboard commits, composes or pastes checked first ([entered]).
     * `clipboardText` reads the clipboard for the keyboard's Paste key.
     *
     * Every call that carries text from the keyboard is overridden here: InputConnectionWrapper hands each newer form
     * straight to its target, past the older overrides, and the accessibility keyboard commits only with the
     * TextAttribute form (delta review of ab4/host, D1).
     */
    class Guarded(
        target: InputConnection,
        private val refuses: (CharSequence) -> Boolean,
        private val clipboardText: () -> String,
    ) : InputConnectionWrapper(target, true) {
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
            super.commitText(entered(text, refuses), newCursorPosition)

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
            super.setComposingText(entered(text, refuses), newCursorPosition)

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
            super.commitText(entered(text, refuses) ?: "", newCursorPosition, textAttribute)

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
            super.setComposingText(entered(text, refuses) ?: "", newCursorPosition, textAttribute)

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
            super.replaceText(start, end, entered(text, refuses) ?: "", newCursorPosition, textAttribute)

        /** A completion the keyboard picks puts its text in: one holding a phrase puts in nothing. */
        override fun commitCompletion(text: CompletionInfo?): Boolean {
            val words = text?.text
            if (words != null && entered(words, refuses)?.isEmpty() == true && words.isNotEmpty()) return true
            return super.commitCompletion(text)
        }

        /** A handwriting gesture that inserts text (an InsertGesture): one holding a phrase is answered as failed. */
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) {
            val words = (gesture as? InsertGesture)?.textToInsert
            if (words != null && words.isNotEmpty() && entered(words, refuses)?.isEmpty() == true) {
                if (executor != null && consumer != null) executor.execute { consumer.accept(InputConnection.HANDWRITING_GESTURE_RESULT_FAILED) }
                return
            }
            super.performHandwritingGesture(gesture, executor, consumer)
        }

        /** The keyboard's Paste key: a clipboard holding a phrase pastes nothing. */
        override fun performContextMenuAction(id: Int): Boolean {
            if (isPaste(id) && pastesNothing(clipboardText(), refuses)) return true
            return super.performContextMenuAction(id)
        }
    }
}
