package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.bridge.SeedPhraseShape

/**
 * The WebView's own ways into the clipboard, closed to the page (iOS PagePasteGuard.swift, the review of b31/paste-prompt
 * F1; iOS 36b8a82b, and c8c8faf1 for the one-letter-off bound).
 *
 * Every PASTE reads through the bridge's `clipboard`, past the seed filter ([io.islandbitcoin.foxy.bridge.ClipboardFilter]).
 * But the page is a secure context, so the WebView may also offer it `navigator.clipboard.read()` / `readText()` and
 * `document.execCommand('paste')`; and a long-press Paste into any of the page's own text fields (NAME CARD's name, which
 * Android keeps as the page's own field, a search, a note) puts the clipboard into the field, where any script reads it.
 *
 * This script runs before any of the page's, in every frame: a document-start script for every origin, carried by the
 * frame guards ([Scripts.frameGuards]) into each child frame as it is reached, since Android's injection misses a
 * same-origin `about:blank` or `srcdoc` frame (review of ab4/host, M2):
 * - `Clipboard.prototype.read` and `readText` become refusals that cannot be put back (not writable, not configurable);
 * - `execCommand('paste')` does nothing;
 * - a paste, a drop or the input either makes (`beforeinput`, insertFromPaste / insertFromDrop) whose text looks like a
 *   phrase ([SeedPhraseShape], the same rule, carried here with the list), in its plain text or its rich text with the tags
 *   taken out, is stopped before any of the page's listeners hears of it and before the field takes it. Other pastes and
 *   drops go through as they always did.
 *
 * [TEMPLATE] is iOS's script at c8c8faf1 byte for byte but for its five interpolations. To guard a child frame it is run
 * as the body of a function whose parameters are named `window` and `Document` ([WRAP_OPEN], [WRAP_CLOSE]), given the
 * child's own, so the text stays iOS's. Without the pinned list every paste into the page is stopped, as the seed filter
 * hands the page nothing without it.
 *
 * What it cannot stop, said so nobody relies on more (review of ab4/host): a page script that replaces a built-in the
 * guard calls at paste time (`preventDefault`, `normalize`, `some`, …; M3, iOS's H15), and text a keyboard commits as
 * typing (its clipboard suggestion), which the WebView's own input connection checks instead ([PhraseInput], M4).
 */
object PagePasteGuard {
    /**
     * The script WebHost installs in every frame at document start: the frame guards (no WebRTC) carrying the paste guard
     * into each window they reach, with the list it checks a paste against.
     */
    fun script(wordlist: List<String>?): String = fill(Scripts.frameGuards(WRAP_OPEN + TEMPLATE + WRAP_CLOSE), wordlist)

    /** The values put into iOS's script: the list (none without the pinned one) and the rule's four numbers. */
    fun fill(js: String, wordlist: List<String>?): String {
        val list = if (wordlist != null && wordlist.size == 2048) wordlist else emptyList()
        return js
            .replace("@LIST@", list.joinToString(",", "[", "]") { Json.quote(it) })
            .replace("@FEWEST@", SeedPhraseShape.FEWEST.toString())
            .replace("@EXACT@", SeedPhraseShape.FEWEST_EXACT.toString())
            .replace("@WINDOW@", SeedPhraseShape.WINDOW.toString())
            .replace("@OFF@", SeedPhraseShape.longestOff.toString())
    }

    /** iOS's script run for one window: its `window` and `Document` are that window's own. */
    internal const val WRAP_OPEN = "function (w) { (function (window, Document) {\n"
    internal const val WRAP_CLOSE = "\n}(w, w.Document)); }"

    /** iOS's script (PagePasteGuard.swift `script` at c8c8faf1), its interpolations written @LIST@, @FEWEST@, @EXACT@, @WINDOW@ and @OFF@. */
    internal val TEMPLATE = """
        (function () {
          var LIST = @LIST@, FEWEST = @FEWEST@, EXACT = @EXACT@, WINDOW = @WINDOW@, OFF = @OFF@;
          var words = {}, prefixes = {}, dropped = {}, ORD = { st: 1, nd: 1, rd: 1, th: 1 };
          function leftOut(w) { var o = []; for (var i = 0; i < w.length; i++) o.push(w.slice(0, i) + w.slice(i + 1)); return o; }
          LIST.forEach(function (w) {
            words[w] = 1;
            if (w.length >= 4) prefixes[w.slice(0, 4)] = 1;
            leftOut(w).forEach(function (d) { dropped[d] = 1; });
          });
          function kind(p) {
            if (words[p] === 1 || (p.length >= 4 && prefixes[p.slice(0, 4)] === 1)) return 1;
            if (p.length >= 4 && p.length <= OFF) {
              if (dropped[p] === 1) return 3;
              var d = leftOut(p);
              for (var i = 0; i < d.length; i++) if (words[d[i]] === 1 || dropped[d[i]] === 1) return 3;
            }
            if (p.length >= 3 || (p.length === 2 && ORD[p] !== 1)) return 2;
            return 0;
          }
          // SeedPhraseShape.looksLikeOne, the same rule (tests/paste-prompt.js holds the two together)
          function looksLikeOne(t) {
            if (LIST.length !== 2048) return true;
            var parts = String(t || '').normalize('NFKD').toLowerCase().split(/[^a-z]+/).filter(function (p) { return p; });
            if (parts.length < FEWEST) return false;
            var kinds = parts.map(kind);
            for (var s = 0; s < kinds.length; s++) {
              if (kinds[s] !== 1 && kinds[s] !== 3) continue;
              var exact = 0, listed = 0, other = 0;
              for (var j = s; j < Math.min(kinds.length, s + WINDOW); j++) {
                if (kinds[j] === 1) { exact += 1; listed += 1; } else if (kinds[j] === 3) listed += 1; else if (kinds[j] === 2) other += 1;
                if (listed >= FEWEST && exact >= EXACT && other * 4 <= listed) return true;
              }
            }
            return false;
          }
          // what a transfer carries: its plain text, and its rich text with the tags taken out (WebKit makes text of it in a field)
          function carried(dt, data) {
            var out = [];
            if (typeof data === 'string' && data) out.push(data);
            if (dt) {
              try { out.push(dt.getData('text/plain') || ''); } catch (x) {}
              try { out.push(String(dt.getData('text/html') || '').replace(/<[^>]*>/g, ' ').replace(/&nbsp;/g, ' ')); } catch (x) {}
            }
            if (!out.join('').trim() && LIST.length !== 2048) out.push('?');
            return out;
          }
          function stop(e, dt, data) {
            if (!carried(dt, data).some(looksLikeOne)) return;
            e.preventDefault();
            e.stopImmediatePropagation();
          }
          try {
            if (window.Clipboard && window.Clipboard.prototype) {
              ['read', 'readText'].forEach(function (name) {
                Object.defineProperty(window.Clipboard.prototype, name, {
                  value: function () { return Promise.reject(new Error('Foxy reads the clipboard through the phone.')); },
                  writable: false, configurable: false, enumerable: false
                });
              });
            }
          } catch (e) {}
          try {
            var exec = Document.prototype.execCommand;
            Object.defineProperty(Document.prototype, 'execCommand', {
              value: function (command) {
                if (String(command).toLowerCase() === 'paste') return false;
                return exec.apply(this, arguments);
              },
              writable: false, configurable: false, enumerable: false
            });
          } catch (e) {}
          // a paste, a drop (text dragged in from another app), and the input either makes: stopped before the page or the
          // field has a phrase in them
          window.addEventListener('paste', function (e) { stop(e, e.clipboardData, null); }, true);
          window.addEventListener('drop', function (e) { stop(e, e.dataTransfer, null); }, true);
          window.addEventListener('beforeinput', function (e) {
            if (e.inputType !== 'insertFromPaste' && e.inputType !== 'insertFromDrop' && e.inputType !== 'insertFromPasteAsQuotation') return;
            stop(e, e.dataTransfer, e.data);
          }, true);
        }());
    """.trimIndent()
}
