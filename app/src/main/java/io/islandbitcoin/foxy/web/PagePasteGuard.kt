package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.bridge.SeedPhraseShape

/**
 * The WebView's own ways into the clipboard, closed to the page (iOS PagePasteGuard.swift, the review of b31/paste-prompt
 * F1; iOS 36b8a82b, c8c8faf1 for the one-letter-off bound, and 34355f0e and dee69b50 for the built-ins, B4-H15).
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
 * - `execCommand` runs only `copy`, the one command the page uses: `paste`, `insertHTML` and every other does nothing;
 * - a paste, a drop or the input either makes (`beforeinput`, insertFromPaste / insertFromDrop) whose text looks like a
 *   phrase ([SeedPhraseShape], the same rule, carried here with the list), in its plain text or its rich text with the tags
 *   taken out, is stopped before any of the page's listeners hears of it and before the field takes it. Other pastes and
 *   drops go through as they always did.
 *
 * Every built-in the script uses is taken when it runs, so a page script that replaces one afterwards turns nothing off
 * (iOS B4-H15, review of ab4/host M3), and a built-in missing then stops every paste, drop and pasted input instead.
 *
 * [TEMPLATE] is iOS's script at acba4461 byte for byte but for its five interpolations. It runs once, at document start in
 * the first window, before any page script, as the body of a function whose `window` and `Document` are a stand-in
 * ([WRAP_OPEN], [WRAP_CLOSE]), so the text stays iOS's. What it puts on that stand-in (its paste, drop and input listeners,
 * the clipboard refusals, the execCommand wrapper) is then put on each window the frame guards reach, the first window's
 * at once. So a child frame's guard is the first window's, with the built-ins taken at document start: run again in the
 * child as the child is reached, after the page's scripts, iOS's text would take whatever a page script had put in their
 * place by then. Without the pinned list every paste into the page is stopped, as the seed filter hands the page nothing
 * without it.
 *
 * What it cannot stop, said so nobody relies on more: text a keyboard commits as typing (its clipboard suggestion), which
 * the WebView's own input connection checks instead ([PhraseInput], review of ab4/host M4); and a script running inside a
 * child frame's own document before the frame guards reach it (a `srcdoc` document's `blob:` script, the WebRTC guard's
 * reach).
 */
object PagePasteGuard {
    /**
     * The script WebHost installs in every frame at document start: the frame guards (no WebRTC) carrying the paste guard
     * into each window they reach, with the list it checks a paste against.
     */
    fun script(wordlist: List<String>?): String = fill(Scripts.frameGuards(PER_WINDOW), wordlist)

    /** The frame guards' `perWindow`: iOS's script run once, now, and a function putting what it made on a window. */
    internal val PER_WINDOW: String get() = WRAP_OPEN + "\n" + TEMPLATE + "\n" + WRAP_CLOSE

    /** The values put into iOS's script: the list (none without the pinned one) and the rule's four numbers. */
    fun fill(js: String, wordlist: List<String>?): String {
        val list = if (wordlist != null && wordlist.size == 2048) wordlist else emptyList()
        return js
            .replace("@LIST@", list.joinToString(",", "[", "]") { Json.quote(it) })
            .replace("@FEWEST@", SeedPhraseShape.FEWEST.toString())
            .replace("@EXACT@", SeedPhraseShape.FEWEST_EXACT.toString())
            .replace("@WINDOW@", SeedPhraseShape.WINDOW.toString())
            .replace("@OFF@", SeedPhraseShape.longestOff.toString())
            .replace("@LONGEST@", SeedPhraseShape.LONGEST_TEXT.toString())
            .replace("@NOSTR@", SeedPhraseShape.NOSTR_KEY_LETTERS.toString())
            .replace("@SPLIT@", SeedPhraseShape.NOSTR_KEY_IGNORED.joinToString(",", "[", "]"))
    }

    /**
     * Before iOS's script: the built-ins the wrapping uses, taken at document start, and the stand-in window iOS's script
     * runs against. The stand-in hands it this window's own event and transfer types (for their getters), and keeps what it
     * puts on a window: the listeners it adds, the refusals it puts on `Clipboard.prototype`, the execCommand it puts on
     * `Document.prototype` (around this window's own). Everything kept has no prototype. All of it is in a try, so a
     * built-in missing here never throws out into the frame guards (review of ab4/f-guard, G-2); see [WRAP_CLOSE].
     */
    internal val WRAP_OPEN = """
        (function () {
          try {
            var apply = Reflect.apply, defineProperty = Object.defineProperty, getDesc = Object.getOwnPropertyDescriptor;
            var listen = EventTarget.prototype.addEventListener, exec0 = Document.prototype.execCommand;
            var heard = { __proto__: null }, n = 0, clip = { __proto__: null }, doc = { __proto__: null, execCommand: exec0 };
            var stand = { __proto__: null, DataTransfer: window.DataTransfer, ClipboardEvent: window.ClipboardEvent,
              DragEvent: window.DragEvent, InputEvent: window.InputEvent,
              Clipboard: window.Clipboard && window.Clipboard.prototype ? { __proto__: null, prototype: clip } : undefined,
              addEventListener: function (type, f, capture) { heard[n] = { __proto__: null, type: type, f: f, capture: capture }; n += 1; } };
            (function (window, Document) {
    """.trimIndent()

    /**
     * After iOS's script: what it put on the stand-in, as descriptors with no prototype (a property it did not put there is
     * left alone), and the function the frame guards run for each window they reach, the first window's at document start.
     * It uses only what was taken at document start, so nothing a page script has replaced by the time a frame is reached
     * reaches the frame's guard. If the wrapping itself cannot be put up (a built-in it takes is missing), the function
     * stops every paste, drop and pasted input in each window instead, as iOS's script does when it cannot be put up.
     */
    internal val WRAP_CLOSE = """
            }(stand, { __proto__: null, prototype: doc }));
            var kept = function (o, name, was) {
              var d = getDesc(o, name);
              return d && d.value !== was ? { __proto__: null, value: d.value, writable: d.writable, enumerable: d.enumerable, configurable: d.configurable } : null;
            };
            var read = kept(clip, 'read'), readText = kept(clip, 'readText'), execCommand = kept(doc, 'execCommand', exec0);
            return function (w) {
              for (var i = 0; i < n; i++) {
                try { apply(listen, w, [heard[i].type, heard[i].f, heard[i].capture]); } catch (x) {}
              }
              var proto = null;
              try { proto = w.Clipboard && w.Clipboard.prototype; if (proto && read) defineProperty(proto, 'read', read); } catch (x) {}
              try { if (proto && readText) defineProperty(proto, 'readText', readText); } catch (x) {}
              try { proto = w.Document && w.Document.prototype; if (proto && execCommand) defineProperty(proto, 'execCommand', execCommand); } catch (x) {}
            };
          } catch (failed) {
            // review of ab4/f-guard, G-2: the guard could not be put up, so each window stops every paste, drop and input
            // either makes instead of none
            var all = function (e) { try { e.preventDefault(); e.stopImmediatePropagation(); } catch (x) {} };
            var pasted = function (e) {
              var t;
              try { t = e.inputType; } catch (x) {}
              if (t === 'insertFromPaste' || t === 'insertFromDrop' || t === 'insertFromPasteAsQuotation') all(e);
            };
            return function (w) {
              try { w.addEventListener('paste', all, true); } catch (x) {}
              try { w.addEventListener('drop', all, true); } catch (x) {}
              try { w.addEventListener('beforeinput', pasted, true); } catch (x) {}
            };
          }
        }())
    """.trimIndent()

    /**
     * iOS's script (PagePasteGuard.swift `script` at ab276d8b, Build 31: acba4461's and Build 30's text refused outright and
     * execCommand running only `copy`), its interpolations written @LIST@, @FEWEST@, @EXACT@, @WINDOW@, @OFF@, @LONGEST@,
     * @NOSTR@ and @SPLIT@.
     */
    internal val TEMPLATE = """
        (function () {
          try {
            var LIST = @LIST@, FEWEST = @FEWEST@, EXACT = @EXACT@, WINDOW = @WINDOW@, OFF = @OFF@,
                LONGEST = @LONGEST@, NOSTR = @NOSTR@,
                SPLIT = @SPLIT@;
            // every built-in a paste or execCommand uses, taken now: a script in the page that replaces one later turns nothing
            // off (outside audit B4-H15). No regular expressions and no array methods after this point, for the same reason.
            var uncurry = Function.prototype.bind.bind(Function.prototype.call), apply = Reflect.apply, Str = String, Err = Error,
                min = Math.min, makeMap = Object.create, reject = Promise.reject.bind(Promise),
                lower = uncurry(String.prototype.toLowerCase), normalize = uncurry(String.prototype.normalize),
                slice = uncurry(String.prototype.slice), code = uncurry(String.prototype.charCodeAt),
                prevent = uncurry(Event.prototype.preventDefault), stopNow = uncurry(Event.prototype.stopImmediatePropagation);
            // a built-in missing now is a throw here, and the catch below stops every paste (fails closed)
            [Reflect.apply, String.prototype.toLowerCase, String.prototype.normalize, String.prototype.slice, String.prototype.charCodeAt,
             Event.prototype.preventDefault, Event.prototype.stopImmediatePropagation, Math.min, Object.create].forEach(function (f) {
              if (typeof f !== 'function') throw new TypeError('a built-in the paste guard needs is missing');
            });
            function getter(type, name) { try { return Object.getOwnPropertyDescriptor(window[type].prototype, name).get || null; } catch (x) { return null; } }
            var getData = window.DataTransfer ? window.DataTransfer.prototype.getData : null, CLIP = getter('ClipboardEvent', 'clipboardData'),
                DRAG = getter('DragEvent', 'dataTransfer'), TYPE = getter('InputEvent', 'inputType'),
                INDT = getter('InputEvent', 'dataTransfer'), DATA = getter('InputEvent', 'data');
            // an event's field through the getter taken at install; an object that is not that kind of event has its own
            function field(e, g, name) { if (g) { try { return apply(g, e, []); } catch (x) {} } return e[name]; }
            var words = makeMap(null), prefixes = makeMap(null), dropped = makeMap(null), ORD = makeMap(null);
            ORD.st = 1; ORD.nd = 1; ORD.rd = 1; ORD.th = 1;
            function leftOut(w) { var o = []; for (var i = 0; i < w.length; i++) o.push(w.slice(0, i) + w.slice(i + 1)); return o; }
            LIST.forEach(function (w) {
              words[w] = 1;
              if (w.length >= 4) prefixes[w.slice(0, 4)] = 1;
              leftOut(w).forEach(function (d) { dropped[d] = 1; });
            });
            function kind(p) {
              if (words[p] === 1 || (p.length >= 4 && prefixes[slice(p, 0, 4)] === 1)) return 1;
              if (p.length >= 4 && p.length <= OFF) {
                if (dropped[p] === 1) return 3;
                for (var i = 0; i < p.length; i++) {
                  var d = slice(p, 0, i) + slice(p, i + 1);
                  if (words[d] === 1 || dropped[d] === 1) return 3;
                }
              }
              if (p.length >= 3 || (p.length === 2 && ORD[p] !== 1)) return 2;
              return 0;
            }
            // SeedPhraseShape.looksLikeOne, the same rule (tests/paste-prompt.js holds the two together): the parts are the runs of a to z
            function looksLikeOne(t) {
              if (LIST.length !== 2048) return true;
              var x = lower(normalize(Str(t || ''), 'NFKD')), kinds = makeMap(null), n = 0, at = -1;
              for (var i = 0; i <= x.length; i++) {
                var c = i < x.length ? code(x, i) : 0;
                if (c >= 97 && c <= 122) { if (at < 0) at = i; continue; }
                if (at >= 0) { kinds[n] = kind(slice(x, at, i)); n += 1; at = -1; }
              }
              if (n < FEWEST) return false;
              for (var s = 0; s < n; s++) {
                if (kinds[s] !== 1 && kinds[s] !== 3) continue;
                var exact = 0, listed = 0, other = 0;
                for (var j = s; j < min(n, s + WINDOW); j++) {
                  if (kinds[j] === 1) { exact += 1; listed += 1; } else if (kinds[j] === 3) listed += 1; else if (kinds[j] === 2) other += 1;
                  if (listed >= FEWEST && exact >= EXACT && other * 4 <= listed) return true;
                }
              }
              return false;
            }
            // SeedPhraseShape.refusedOutright, the same rule: text too long to look at, or a Nostr secret key (nsec1 or
            // ncryptsec1 and at least NOSTR bech32 letters, either case)
            var B32 = makeMap(null), B32S = 'qpzry9x8gf2tvdw0s3jn54khce6mua7l';
            for (var b = 0; b < B32S.length; b++) B32[slice(B32S, b, b + 1)] = 1;
            // SeedPhraseShape.nostrKeyIgnored: spaces, breaks and zero-width characters, left out before the key is looked for
            var GAP = makeMap(null);
            for (var g = 0; g < SPLIT.length; g++) GAP[SPLIT[g]] = 1;
            function outright(t) {
              var x = Str(t || '');
              if (x.length > LONGEST) return true;
              var kept = '';
              for (var k = 0; k < x.length; k++) { if (GAP[code(x, k)] !== 1) kept += slice(x, k, k + 1); }
              x = lower(kept);
              for (var i = 0; i + 5 <= x.length; i++) {
                var at = slice(x, i, i + 5) === 'nsec1' ? i + 5 : (slice(x, i, i + 10) === 'ncryptsec1' ? i + 10 : -1);
                if (at < 0) continue;
                var n = 0;
                while (at + n < x.length && B32[slice(x, at + n, at + n + 1)] === 1) n += 1;
                if (n >= NOSTR) return true;
              }
              return false;
            }
            function read(dt, type) {
              try { return Str((getData ? apply(getData, dt, [type]) : dt.getData(type)) || ''); } catch (x) {}
              try { return Str(dt.getData(type) || ''); } catch (x) { return ''; }
            }
            // rich text with the tags taken out, as WebKit makes text of it in a field
            function untag(h) {
              var o = '', i = 0, shut = true;
              while (i < h.length) {
                var c = code(h, i);
                if (c === 60 && shut) {
                  var j = i + 1;
                  while (j < h.length && code(h, j) !== 62) j += 1;
                  // no '>' after it, and none after any later '<': kept as it is, as the old expression left it
                  if (j >= h.length) { shut = false; o += '<'; i += 1; continue; }
                  o += ' '; i = j + 1; continue;
                }
                if (c === 38 && slice(h, i, i + 6) === '&nbsp;') { o += ' '; i += 6; continue; }
                o += slice(h, i, i + 1); i += 1;
              }
              return o;
            }
            // what a transfer carries: its plain text, and its rich text with the tags taken out; with no list, everything stops
            function stop(e, dt, data) {
              var hit = LIST.length !== 2048 || (typeof data === 'string' && data !== '' && (outright(data) || looksLikeOne(data)));
              if (!hit && dt) {
                var plain = read(dt, 'text/plain'), rich = read(dt, 'text/html');
                hit = outright(plain) || outright(rich) || looksLikeOne(plain) || looksLikeOne(untag(rich));
              }
              if (!hit) return;
              prevent(e);
              stopNow(e);
            }
            try {
              if (window.Clipboard && window.Clipboard.prototype) {
                ['read', 'readText'].forEach(function (name) {
                  Object.defineProperty(window.Clipboard.prototype, name, {
                    value: function () { return reject(new Err('Foxy reads the clipboard through the phone.')); },
                    writable: false, configurable: false, enumerable: false
                  });
                });
              }
            } catch (e) {}
            try {
              var exec = Document.prototype.execCommand;
              Object.defineProperty(Document.prototype, 'execCommand', {
                value: function (command) {
                  // turned into text once, and that text is what runs: a name that reads "copy" here and "paste" later cannot.
                  // The page uses only "copy"; every other command does nothing (the third review of b30/security-fix2, F2:
                  // insertHTML parsed markup into an editable in a shadow root, out of every scrub's sight)
                  var c = Str(command), args = [c];
                  if (lower(c) !== 'copy') return false;
                  for (var i = 1; i < arguments.length; i++) args[i] = arguments[i];
                  return apply(exec, this, args);
                },
                writable: false, configurable: false, enumerable: false
              });
            } catch (e) {}
            // a paste, a drop (text dragged in from another app), and the input either makes: stopped before the page or the
            // field has a phrase in them
            window.addEventListener('paste', function (e) { stop(e, field(e, CLIP, 'clipboardData'), null); }, true);
            window.addEventListener('drop', function (e) { stop(e, field(e, DRAG, 'dataTransfer'), null); }, true);
            window.addEventListener('beforeinput', function (e) {
              var type = field(e, TYPE, 'inputType');
              if (type !== 'insertFromPaste' && type !== 'insertFromDrop' && type !== 'insertFromPasteAsQuotation') return;
              stop(e, field(e, INDT, 'dataTransfer'), field(e, DATA, 'data'));
            }, true);
          } catch (failed) {
            // the guard could not be put up: every paste, drop and input either makes is stopped instead of none
            var all = function (e) { try { e.preventDefault(); e.stopImmediatePropagation(); } catch (x) {} };
            try {
              window.addEventListener('paste', all, true);
              window.addEventListener('drop', all, true);
              window.addEventListener('beforeinput', function (e) {
                var t = e.inputType;
                if (t === 'insertFromPaste' || t === 'insertFromDrop' || t === 'insertFromPasteAsQuotation') all(e);
              }, true);
            } catch (x) {}
          }
        }());
    """.trimIndent()
}
