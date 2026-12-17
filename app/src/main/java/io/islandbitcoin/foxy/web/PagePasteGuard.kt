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
 * [TEMPLATE] is iOS's script at 803dbb05 byte for byte but for its ten interpolations. Since outside audit #3 (M11, Android
 * first; iOS bc606d5f and 98e7c98b) a numbered entity is read to its first character that is not a digit, its ';' taken
 * where there is one, as HTML reads it (`&#97bandon` is "abandon"). It runs once, at document start in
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

    /**
     * The values put into iOS's script: the list (none without the pinned one), the rule's numbers, and the two lists of
     * characters deleted before a key or the words are read, as ranges (iOS `nostrKeyIgnoredPairs`, `formatIgnoredPairs`).
     */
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
            .replace("@SPLIT@", SeedPhraseShape.pairs(SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES))
            .replace("@FORMAT@", SeedPhraseShape.pairs(SeedPhraseShape.FORMAT_IGNORED_RANGES))
            .replace("@LABEL@", SeedPhraseShape.LABEL_LONGEST.toString())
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
     * iOS's script (PagePasteGuard.swift `script` at 803dbb05, Build 34: Build 32's outside-review fixes M8, M12, L8 and
     * LOW-1 on ab276d8b's: NFKC and the invisible characters deleted by code point, numbered labels, rich text's entities,
     * comments and quoted attributes read, each tag read both as a space and as nothing), its interpolations written @LIST@,
     * @FEWEST@, @EXACT@, @WINDOW@, @OFF@, @LONGEST@, @NOSTR@, @SPLIT@, @FORMAT@ and @LABEL@. (Outside audit #3, M11) and
     * `entity`'s numbered form read as HTML reads it, with no ';' needed, which iOS took from Android (98e7c98b).
     */
    internal val TEMPLATE = """
        (function () {
          try {
            var LIST = @LIST@, FEWEST = @FEWEST@, EXACT = @EXACT@, WINDOW = @WINDOW@, OFF = @OFF@,
                LONGEST = @LONGEST@, NOSTR = @NOSTR@,
                SPLIT = @SPLIT@, FORMAT = @FORMAT@, LABEL = @LABEL@;
            // every built-in a paste or execCommand uses, taken now: a script in the page that replaces one later turns nothing
            // off (outside audit B4-H15). No regular expressions and no array methods after this point, for the same reason.
            var uncurry = Function.prototype.bind.bind(Function.prototype.call), apply = Reflect.apply, Str = String, Err = Error,
                min = Math.min, makeMap = Object.create, reject = Promise.reject.bind(Promise),
                lower = uncurry(String.prototype.toLowerCase), normalize = uncurry(String.prototype.normalize),
                slice = uncurry(String.prototype.slice), code = uncurry(String.prototype.charCodeAt), fromCode = String.fromCharCode,
                prevent = uncurry(Event.prototype.preventDefault), stopNow = uncurry(Event.prototype.stopImmediatePropagation);
            // a built-in missing now is a throw here, and the catch below stops every paste (fails closed)
            [Reflect.apply, String.prototype.toLowerCase, String.prototype.normalize, String.prototype.slice, String.prototype.charCodeAt,
             Event.prototype.preventDefault, Event.prototype.stopImmediatePropagation, Math.min, Object.create, String.fromCharCode].forEach(function (f) {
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
            function within(c, ranges) {
              if (c >= 0x21 && c <= 0x7E) return false;
              var lo = 0, hi = ranges.length - 1;
              while (lo <= hi) {
                var mid = (lo + hi) >> 1, r = ranges[mid];
                if (c < r[0]) hi = mid - 1; else if (c > r[1]) lo = mid + 1; else return true;
              }
              return false;
            }
            function cleaned(t, drop) {
              var raw = normalize(Str(t || ''), 'NFKC'), y = '', from = 0;
              for (var r = 0; r < raw.length;) {
                var c = code(raw, r), wide = 1;
                if (c >= 0xD800 && c <= 0xDBFF && r + 1 < raw.length) {
                  var lo = code(raw, r + 1);
                  if (lo >= 0xDC00 && lo <= 0xDFFF) { c = (c - 0xD800) * 0x400 + (lo - 0xDC00) + 0x10000; wide = 2; }
                }
                if (within(c, drop)) { if (r > from) y += slice(raw, from, r); from = r + wide; }
                r += wide;
              }
              return from === 0 ? raw : (from < raw.length ? y + slice(raw, from) : y);
            }
            function looksLikeOne(t) {
              if (LIST.length !== 2048) return true;
              var y = cleaned(t, FORMAT);
              var x = lower(normalize(y, 'NFKD')), kinds = makeMap(null), parts = makeMap(null), numbered = makeMap(null), n = 0, at = -1;
              for (var i = 0; i <= x.length; i++) {
                var c = i < x.length ? code(x, i) : 0;
                if (c >= 97 && c <= 122) { if (at < 0) at = i; continue; }
                if (at >= 0) { parts[n] = slice(x, at, i); kinds[n] = kind(parts[n]); n += 1; at = -1; }
                if (c >= 48 && c <= 57 && n > 0) numbered[n - 1] = 1;
              }
              if (n < FEWEST) return false;
              var seen = makeMap(null), label = '', most = 0;
              for (var q = 0; q < n; q++) {
                if (kinds[q] !== 2 || numbered[q] !== 1 || parts[q].length > LABEL) continue;
                var cnt = (seen[parts[q]] || 0) + 1;
                seen[parts[q]] = cnt;
                if (cnt > most) { most = cnt; label = parts[q]; }
              }
              if (most >= FEWEST) { for (var lq = 0; lq < n; lq++) { if (numbered[lq] === 1 && parts[lq] === label) kinds[lq] = 0; } }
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
            var B32 = makeMap(null), B32S = 'qpzry9x8gf2tvdw0s3jn54khce6mua7l';
            for (var b = 0; b < B32S.length; b++) B32[slice(B32S, b, b + 1)] = 1;
            function outright(t) {
              var x = Str(t || '');
              if (x.length > LONGEST) return true;
              x = lower(cleaned(x, SPLIT));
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
            // an entity at h[i] ('&'): [its text, its length], or null (text). By the standard's rules (see `script`'s notes)
            var NAMED = makeMap(null);
            NAMED.nbsp = ' '; NAMED.amp = '&'; NAMED.lt = '<'; NAMED.gt = '>'; NAMED.quot = '"'; NAMED.apos = "'"; NAMED.shy = fromCode(173);
            var HIDDEN = ['ZeroWidthSpace', 'NegativeVeryThinSpace', 'NegativeThinSpace', 'NegativeMediumSpace', 'NegativeThickSpace',
              'zwj', 'zwnj', 'lrm', 'rlm', 'NoBreak', 'InvisibleTimes', 'it', 'InvisibleComma', 'ic', 'ApplyFunction', 'af'];
            for (var hn = 0; hn < HIDDEN.length; hn++) NAMED[HIDDEN[hn]] = '';
            // the standard's names that may go without a ';', with their code points
            var LEGACY = makeMap(null), LEGACY_LIST = ['AElig', 198, 'AMP', 38, 'Aacute', 193, 'Acirc', 194, 'Agrave', 192, 'Aring', 197,
              'Atilde', 195, 'Auml', 196, 'COPY', 169, 'Ccedil', 199, 'ETH', 208, 'Eacute', 201, 'Ecirc', 202, 'Egrave', 200, 'Euml', 203,
              'GT', 62, 'Iacute', 205, 'Icirc', 206, 'Igrave', 204, 'Iuml', 207, 'LT', 60, 'Ntilde', 209, 'Oacute', 211, 'Ocirc', 212,
              'Ograve', 210, 'Oslash', 216, 'Otilde', 213, 'Ouml', 214, 'QUOT', 34, 'REG', 174, 'THORN', 222, 'Uacute', 218, 'Ucirc', 219,
              'Ugrave', 217, 'Uuml', 220, 'Yacute', 221, 'aacute', 225, 'acirc', 226, 'acute', 180, 'aelig', 230, 'agrave', 224, 'amp', 38,
              'aring', 229, 'atilde', 227, 'auml', 228, 'brvbar', 166, 'ccedil', 231, 'cedil', 184, 'cent', 162, 'copy', 169, 'curren', 164,
              'deg', 176, 'divide', 247, 'eacute', 233, 'ecirc', 234, 'egrave', 232, 'eth', 240, 'euml', 235, 'frac12', 189, 'frac14', 188,
              'frac34', 190, 'gt', 62, 'iacute', 237, 'icirc', 238, 'iexcl', 161, 'igrave', 236, 'iquest', 191, 'iuml', 239, 'laquo', 171,
              'lt', 60, 'macr', 175, 'micro', 181, 'middot', 183, 'nbsp', 160, 'not', 172, 'ntilde', 241, 'oacute', 243, 'ocirc', 244,
              'ograve', 242, 'ordf', 170, 'ordm', 186, 'oslash', 248, 'otilde', 245, 'ouml', 246, 'para', 182, 'plusmn', 177, 'pound', 163,
              'quot', 34, 'raquo', 187, 'reg', 174, 'sect', 167, 'shy', 173, 'sup1', 185, 'sup2', 178, 'sup3', 179, 'szlig', 223,
              'thorn', 254, 'times', 215, 'uacute', 250, 'ucirc', 251, 'ugrave', 249, 'uml', 168, 'uuml', 252, 'yacute', 253, 'yen', 165,
              'yuml', 255];
            for (var ln = 0; ln < LEGACY_LIST.length; ln += 2) LEGACY[LEGACY_LIST[ln]] = typeof NAMED[LEGACY_LIST[ln]] === 'string' ? NAMED[LEGACY_LIST[ln]] : fromCode(LEGACY_LIST[ln + 1]);
            // 0x80-0x9F as windows-1252
            var C1 = [0x20AC, 0x81, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0x8D, 0x017D, 0x8F,
              0x90, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x9D, 0x017E, 0x0178];
            function letterOf(name) {
              var c = code(name, 0), tail = slice(name, 1);
              if (!((c >= 97 && c <= 122) || (c >= 65 && c <= 90))) return null;
              return tail === 'scr' || tail === 'fr' || tail === 'opf' ? slice(name, 0, 1) : null;
            }
            function fromPoint(v) {
              if (v <= 0xFFFF) return fromCode(v);
              v -= 0x10000;
              return fromCode(0xD800 + ((v - (v % 0x400)) / 0x400)) + fromCode(0xDC00 + (v % 0x400));
            }
            // set when a reading met an unknown named entity: only then is the text read again with them deleted
            var unknownSeen = false;
            function entity(h, i, unknown) {
              var j = i + 1;
              if (j < h.length && code(h, j) === 35) {
                j += 1;
                var hex = j < h.length && (code(h, j) === 120 || code(h, j) === 88), v = 0, from;
                if (hex) j += 1;
                from = j;
                while (j < h.length) {
                  var c = code(h, j);
                  var d = c >= 48 && c <= 57 ? c - 48 : (hex && c >= 97 && c <= 102 ? c - 87 : (hex && c >= 65 && c <= 70 ? c - 55 : -1));
                  if (d < 0) break;
                  v = min(v * (hex ? 16 : 10) + d, 0x110000);
                  j += 1;
                }
                if (j === from) return null;                       // no digits: '&#' (or '&#x') is text
                if (j < h.length && code(h, j) === 59) j += 1;      // the ';' may be left out
                if (v === 0 || v > 0x10FFFF || (v >= 0xD800 && v <= 0xDFFF)) return [fromCode(0xFFFD), j - i];
                if (v >= 0x80 && v <= 0x9F) v = C1[v - 0x80];
                return [fromPoint(v), j - i];
              }
              var start = j;
              while (j < h.length && j - start < 32) {
                var k = code(h, j);
                if (!((k >= 97 && k <= 122) || (k >= 65 && k <= 90) || (k >= 48 && k <= 57))) break;
                j += 1;
              }
              if (j === start) return null;
              var name = slice(h, start, j), semi = j < h.length && code(h, j) === 59;
              if (semi) {
                var t = NAMED[name];
                if (typeof t === 'string') return [t, j + 1 - i];
                var l = letterOf(name);
                if (l !== null) return [l, j + 1 - i];
              }
              for (var n = min(name.length, 6); n >= 2; n--) {
                var g = LEGACY[slice(name, 0, n)];
                if (typeof g !== 'string') continue;
                // a longer name with ';' (&notin;): this reading, and the unknown ones too
                if (semi && n < name.length) { unknownSeen = true; if (typeof unknown === 'string') return [unknown, j + 1 - i]; }
                return [g, n + 1 + (n === name.length && semi ? 1 : 0)];
              }
              if (!semi) return null;
              unknownSeen = true;
              return typeof unknown === 'string' ? [unknown, j + 1 - i] : null;
            }
            // rich text with the tags taken out and its entities read, as WebKit makes text of it in a field: each tag as `gap`
            // (' ' or '', M8), markup read by the standard's tokenizer (see `script`'s notes). `unknown`: what an unknown
            // named entity reads as (null: as written). `cdataText`: <![CDATA[ as the text it is in <svg>/<math>
            var RAW = makeMap(null);
            RAW.xmp = 1; RAW.textarea = 1; RAW.plaintext = 1; RAW.style = 1; RAW.script = 1; RAW.title = 1; RAW.iframe = 1;
            RAW.noembed = 1; RAW.noframes = 1;
            var cdataSeen = false;
            function alpha(k) { return (k >= 97 && k <= 122) || (k >= 65 && k <= 90); }
            function blank(k) { return k === 32 || k === 9 || k === 10 || k === 12 || k === 13; }
            function untag(h, gap, unknown, cdataText) {
              var o = '', i = 0, shut = true;
              while (i < h.length) {
                var c = code(h, i);
                if (c === 60 && shut && i + 1 < h.length) {
                  var n = code(h, i + 1), j = i + 1;
                  if (slice(h, i, i + 4) === '<!--') {
                    if (slice(h, i + 4, i + 5) === '>') { o += gap; i += 5; continue; }
                    if (slice(h, i + 4, i + 6) === '->') { o += gap; i += 6; continue; }
                    j = i + 4;
                    while (j < h.length && slice(h, j, j + 3) !== '-->' && slice(h, j, j + 4) !== '--!>') j += 1;
                    o += gap; i = j + (slice(h, j, j + 4) === '--!>' ? 4 : 3); continue;
                  }
                  if (slice(h, i, i + 9) === '<![CDATA[') {
                    cdataSeen = true;
                    if (cdataText) {
                      j = i + 9;
                      while (j < h.length && slice(h, j, j + 3) !== ']]>') j += 1;
                      o += gap + slice(h, i + 9, j) + gap; i = j + 3; continue;
                    }
                  }
                  var end = n === 47 && i + 2 < h.length ? code(h, i + 2) : -1;
                  if (n === 33 || n === 63 || (n === 47 && end !== -1 && !alpha(end))) {
                    // a bogus comment (`</>` among them): to the first '>', or to the end
                    while (j < h.length && code(h, j) !== 62) j += 1;
                    o += gap; i = j + 1; continue;
                  }
                  if (alpha(n) || (n === 47 && alpha(end))) {
                    if (n === 47) j += 1;
                    var from = j;
                    while (j < h.length) { var t = code(h, j); if (blank(t) || t === 47 || t === 62) break; j += 1; }
                    var tag = lower(slice(h, from, j));
                    // 0 before a name, 1 name, 2 after it, 3 before a value, 4 unquoted value, 5 after a quoted one, 6 after '/'
                    var st = 0, quote = 0;
                    while (j < h.length) {
                      var k = code(h, j);
                      if (quote) { if (k === quote) { quote = 0; st = 5; } j += 1; continue; }
                      if (k === 62) break;
                      if (st === 0) { if (k === 47) st = 6; else if (!blank(k)) st = 1; }
                      else if (st === 1) { if (blank(k)) st = 2; else if (k === 47) st = 6; else if (k === 61) st = 3; }
                      else if (st === 2) { if (k === 47) st = 6; else if (k === 61) st = 3; else if (!blank(k)) st = 1; }
                      else if (st === 3) { if (k === 34 || k === 39) quote = k; else if (!blank(k)) st = 4; }
                      else if (st === 4) { if (blank(k)) st = 0; }
                      else if (st === 5) { if (blank(k)) st = 0; else if (k === 47) st = 6; else { st = 0; continue; } }
                      else { st = 0; continue; }
                      j += 1;
                    }
                    // no '>' after it, and none after any later '<': kept as it is, as the old expression left it
                    if (j >= h.length) { shut = false; o += '<'; i += 1; continue; }
                    o += gap; i = j + 1;
                    if (n !== 47 && RAW[tag] === 1) {
                      var p = i, stopAt = h.length, esc = 0;
                      while (tag !== 'plaintext' && p < h.length) {
                        if (tag === 'script') {
                          if (esc === 0 && slice(h, p, p + 4) === '<!--') {
                            if (slice(h, p + 4, p + 5) === '>') { p += 5; continue; }
                            if (slice(h, p + 4, p + 6) === '->') { p += 6; continue; }
                            esc = 1; p += 4; continue;
                          }
                          if (esc > 0 && slice(h, p, p + 3) === '-->') { esc = 0; p += 3; continue; }
                          if (esc === 1 && p + 7 < h.length && code(h, p) === 60 && lower(slice(h, p + 1, p + 7)) === 'script') {
                            var sa = code(h, p + 7);
                            if (blank(sa) || sa === 47 || sa === 62) { esc = 2; p += 7; continue; }
                          }
                        }
                        if (p + 2 + tag.length < h.length && code(h, p) === 60 && code(h, p + 1) === 47 && lower(slice(h, p + 2, p + 2 + tag.length)) === tag) {
                          var after = code(h, p + 2 + tag.length);
                          if (blank(after) || after === 47 || after === 62) {
                            if (tag === 'script' && esc === 2) { esc = 1; p += 8; continue; }
                            stopAt = p; break;
                          }
                        }
                        p += 1;
                      }
                      if (tag === 'textarea' || tag === 'title') {
                        for (var rk = i; rk < stopAt;) {
                          if (code(h, rk) === 38) { var ren = entity(h, rk, unknown); if (ren && rk + ren[1] <= stopAt) { o += ren[0]; rk += ren[1]; continue; } }
                          o += slice(h, rk, rk + 1); rk += 1;
                        }
                      } else { o += slice(h, i, stopAt); }
                      i = stopAt;
                    }
                    continue;
                  }
                }
                if (c === 38) { var en = entity(h, i, unknown); if (en) { o += en[0]; i += en[1]; continue; } }
                o += slice(h, i, i + 1); i += 1;
              }
              return o;
            }
            // what a transfer carries: its plain text, and its rich text with the tags taken out; with no list, everything stops
            function stop(e, dt, data) {
              var hit = LIST.length !== 2048 || (typeof data === 'string' && data !== '' && (outright(data) || looksLikeOne(data)));
              if (!hit && dt) {
                // text too long, or a key, is stopped before any reading of the tags (no reading is longer than the rich text)
                var plain = read(dt, 'text/plain'), rich = read(dt, 'text/html');
                hit = outright(plain) || outright(rich);
                if (!hit) {
                  unknownSeen = false; cdataSeen = false;
                  var spaced = untag(rich, ' ', null, false), joined = untag(rich, '', null, false), unknownMet = unknownSeen, cdataMet = cdataSeen;
                  hit = outright(spaced) || outright(joined) || looksLikeOne(plain) || looksLikeOne(spaced) || looksLikeOne(joined);
                  // with unknown named entities deleted (M12), then as a space (&emsp;), only where there was one
                  if (!hit && unknownMet) {
                    var spacedGone = untag(rich, ' ', '', false), joinedGone = untag(rich, '', '', false);
                    hit = outright(spacedGone) || outright(joinedGone) || looksLikeOne(spacedGone) || looksLikeOne(joinedGone);
                  }
                  if (!hit && unknownMet) {
                    var asSpace = untag(rich, ' ', ' ', false), joinedSpace = untag(rich, '', ' ', false);
                    hit = outright(asSpace) || outright(joinedSpace) || looksLikeOne(asSpace) || looksLikeOne(joinedSpace);
                  }
                  // <![CDATA[ as text, only where there was one
                  if (!hit && cdataMet) {
                    var spacedData = untag(rich, ' ', null, true), joinedData = untag(rich, '', null, true);
                    hit = outright(spacedData) || outright(joinedData) || looksLikeOne(spacedData) || looksLikeOne(joinedData);
                  }
                }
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
