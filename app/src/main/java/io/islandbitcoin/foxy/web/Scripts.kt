package io.islandbitcoin.foxy.web

/**
 * The scripts installed at document start, before any page script runs
 * (Foxy/FoxyWebView.swift:137-203, :394; docs/BRIDGE.md §1). The page itself is
 * never edited: these are the only native words in the page.
 */
object Scripts {
    /** The name of the object addWebMessageListener puts in the page. */
    const val NATIVE_OBJECT = "foxyNative"

    /**
     * The shim: `window.webkit.messageHandlers.foxy.postMessage(m)` posts
     * `JSON.stringify(m)` to native, so core/web runs unchanged. Locked, so a
     * later script cannot swap it.
     */
    val shim = """
        (function () {
          if (window.top !== window) return;
          var n = window.$NATIVE_OBJECT;
          if (!n || (window.webkit && window.webkit.messageHandlers)) return;
          var foxy = Object.freeze({ postMessage: function (m) {
            var s = JSON.stringify(m);
            if (typeof s === 'string') n.postMessage(s);
          } });
          Object.defineProperty(window, 'webkit', {
            value: Object.freeze({ messageHandlers: Object.freeze({ foxy: foxy }) }),
            writable: false, configurable: false
          });
        }());
    """.trimIndent()

    /**
     * No frames in the page: iOS Build 30's rule (FoxyWebView.swift `noFrames`, the keeper's decision of 2026-12-02, 6a),
     * ported to Android's WebView by the keeper's decision of 2026-12-04 (board item d6, option A). Foxy's page makes no
     * frame: its card pictures are images (`<img>`), not frames, so the allowed set is empty, as on iOS. A frame is the
     * one way a hostile script in the page reads or overlays the wallet from a window the guards here do not reach first:
     * Android's document-start scripts do not run in a same-origin `about:blank` or `srcdoc` frame at all ([noWebRTC]).
     *
     * The script is iOS's, line for line (every refusal, every wrapper, every review's fix is described there), with
     * these Chromium additions:
     * - `fencedframe` and `portal` are frame elements too (HTMLFencedFrameElement, HTMLPortalElement): refused by name and
     *   by prototype, taken out of every parse, their windows answered null;
     * - every other method that takes markup on Element, Document, DocumentFragment, ShadowRoot, HTMLElement or
     *   CharacterData (setHTMLUnsafe's kin, the streaming `…HTMLUnsafe` calls of a later Chromium) is gone, as setHTMLUnsafe
     *   is on iOS; only getHTML and the wrapped insertAdjacentHTML stay;
     * - a desktop Chromium's picture-in-picture window is refused (Android's WebView has none);
     * - DOMParser.parseFromString is given its first two arguments only (an older Chromium's `includeShadowRoots` made
     *   closed declarative shadow roots).
     *
     * It is the first document-start script, in every frame of every origin, before the shim and before the frame guards
     * ([frameGuards]), as iOS adds it before noWebRTC: its null contentWindow and contentDocument are the ones that stay
     * (the frame guards wrap a getter only while it is still configurable), and its copy-only execCommand is the one the
     * paste guard puts its own in front of. The frame guards stay a second layer: a frame that got past this script and
     * fires `load` where they listen (in a window's document, not in a shadow root) is found among the window's frames
     * by its frameElement and has WebRTC removed and the paste guard put in, before the insertion that made it returns.
     * They cannot reach a frame no window counts and no listener hears: one in a closed declarative shadow root of the
     * page's own markup (the known limit, SECURITY-INVARIANTS S17a), which keeps WebRTC; no script can make one.
     *
     * WebHost also refuses natively any request for a document that is not the main frame's ([WebHost.framesDocument]),
     * the Android stand-in for iOS's decidePolicyFor cancelling every frame.
     *
     * Tested in node (conformance/test/no-frames.test.js, jsdom; conformance/test/no-frames-chromium.test.js, the
     * same attacks in a real headless Chromium where one is installed), and on a device (PageBootTest; the same attacks in
     * the app's own WebView through its remote inspector, tools/no-frames-redteam.js).
     */
    val noFrames = """
        (function () {
          var apply = Reflect.apply, defineProperty = Object.defineProperty, getDesc = Object.getOwnPropertyDescriptor;
          var freeze = Object.freeze, regexExec = RegExp.prototype.exec;
          var D = Document.prototype, E = Element.prototype, HD = window.HTMLDocument && HTMLDocument.prototype;
          var makeEl = D.createElement, makeElNS = D.createElementNS;
          var attach = E.attachShadow, qsaE = E.querySelectorAll, qsaR = window.ShadowRoot && ShadowRoot.prototype.querySelectorAll;
          var qsaD = D.querySelectorAll;
          var removeChild = Node.prototype.removeChild;
          var parentGet = getDesc(Node.prototype, 'parentNode').get;
          var localGet = getDesc(E, 'localName').get;
          var typeGet = getDesc(Node.prototype, 'nodeType').get;
          var shadowGet = (getDesc(E, 'shadowRoot') || {}).get;
          var readyGet = getDesc(D, 'readyState').get;
          var lower = String.prototype.toLowerCase, sliceStr = String.prototype.slice, lastIndexOf = String.prototype.lastIndexOf;
          var getProto = Object.getPrototypeOf, ownNames = Object.getOwnPropertyNames;
          var addedGet = getDesc(MutationRecord.prototype, 'addedNodes').get;
          var lengthGet = getDesc(NodeList.prototype, 'length').get;
          var MO = MutationObserver, observe = MO.prototype.observe;
          var push = Array.prototype.push, ErrorC = Error, StringC = String, DOMExc = DOMException, TypeErrorC = TypeError;
          var addListener = EventTarget.prototype.addEventListener;
          var qsaF = window.DocumentFragment && DocumentFragment.prototype.querySelectorAll;
          // for a parse done away from the page, then moved in (the third review, F1), and for reaching into shadow roots
          var N0 = Node.prototype, DF0 = window.DocumentFragment && DocumentFragment.prototype;
          var rawAppend = N0.appendChild, rawInsertBefore = N0.insertBefore, rawReplaceChild = N0.replaceChild;
          var rawReplaceAllE = E.replaceChildren, rawReplaceAllF = DF0 && DF0.replaceChildren;
          var makeFrag = D.createDocumentFragment, containsN = N0.contains, rootOf = N0.getRootNode;
          var firstGet = getDesc(N0, 'firstChild').get, nextGet = getDesc(N0, 'nextSibling').get;
          var prevGet = getDesc(N0, 'previousSibling').get, ownerDocGet = getDesc(N0, 'ownerDocument').get;
          var connectedGet = (getDesc(N0, 'isConnected') || {}).get;
          var nsGet = getDesc(E, 'namespaceURI').get;
          var hostGet = window.ShadowRoot ? (getDesc(ShadowRoot.prototype, 'host') || {}).get : null;
          var CD0 = window.CharacterData && CharacterData.prototype;
          var dataGet = CD0 ? getDesc(CD0, 'data').get : null, appendData = CD0 ? CD0.appendData : null;
          var TP = window.HTMLTemplateElement && HTMLTemplateElement.prototype;
          var contentGet = TP ? (getDesc(TP, 'content') || {}).get : null;
          function winGetter(name) { var d = getDesc(window, name); return d && d.get ? d.get : null; }
          var countGet = winGetter('length'), ownerGet = winGetter('frameElement'), topGet = winGetter('top');
          var origWrite = (D.write || (HD && HD.write));
          var FRAMES = 'iframe,frame,object,embed,fencedframe,portal';
          // Chromium (Android) has two frame elements WebKit has not: a fenced frame and, in older builds, a portal
          var isFrame = { __proto__: null, iframe: 1, frame: 1, object: 1, embed: 1, fencedframe: 1, portal: 1 };
          var htmlNS = 'http://www.w3.org/1999/xhtml';
          // the one markup document.write may take: foxy-i18n.js's language pack, while the page loads
          var PACK = /^<script src="foxy-i18n-[A-Za-z]{2,3}(?:-[A-Za-z]{2,4})?\.js"><\/script>$/;
          var KEY = '__foxyNoFrames';
          // an own element, defined, not set: a page's setter for an index on Array.prototype would take a pushed one
          function put(list, v) {
            defineProperty(list, list.length, { __proto__: null, value: v, writable: true, enumerable: true, configurable: true });
          }
          function out(el) {
            try { var p = apply(parentGet, el, []); if (p) apply(removeChild, p, [el]); } catch (e) {}
          }
          // every child frame this window counts, by its frame element: in the document or in any shadow root, open or closed
          var NONE = [];
          function cull() {
            try {
              var n = apply(countGet, window, NONE);
              if (n === 0) return;
              for (var i = n - 1; i >= 0; i--) {
                var w = window[i], el = null;
                if (!w) continue;
                try { el = apply(ownerGet, w, []); } catch (e) {}
                if (el) out(el);
              }
            } catch (e) {}
          }
          function sweep(node, qsa) {
            try {
              if (apply(typeGet, node, []) === 1 && isFrame[apply(localGet, node, [])]) out(node);
              var found = apply(qsa, node, [FRAMES]), list = [], i, n = apply(lengthGet, found, []);
              for (i = 0; i < n; i++) put(list, found[i]);
              for (i = 0; i < list.length; i++) out(list[i]);
            } catch (e) {}
          }
          // what a parser made, before the page has it: every frame element in it taken out, in template contents too (at any
          // depth, by a list, not by recursion a deep nest could overflow), so none exists for the page to put anywhere
          // the prototypes WebKit gives a frame element, taken before the page runs: the one test that does not go by a name
          // (the fourth review, G1: a name read one way by a check and another way by createElementNS made a frame)
          var frameProtos = [], frameKinds = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement',
            'HTMLFencedFrameElement', 'HTMLPortalElement'];
          for (var fk = 0; fk < frameKinds.length; fk++) { var fc = window[frameKinds[fk]]; if (fc && fc.prototype) put(frameProtos, fc.prototype); }
          function frameKind(node) {
            var pr = getProto(node);
            for (var i = 0; i < frameProtos.length; i++) if (pr === frameProtos[i]) return true;
            return false;
          }
          // a frame element, or one named like one: the local name after any prefix, lower-cased (an unknown element named
          // 'a:object' is taken out too; the page has none)
          function isFrameNode(node) {
            try {
              if (apply(typeGet, node, NONE) !== 1) return false;
              return isFrame[named(apply(localGet, node, NONE))] === 1 || frameKind(node);
            } catch (e) { return false; }
          }
          // every shadow root this window's attachShadow made, closed ones included, and those a frame's made (they report to
          // the top window): querySelectorAll never looks inside a shadow root, so scrub reaches each one through this list
          var madeRoots = [];
          // the root's host is `node` or inside it, across shadow boundaries (a host inside another root counts)
          function within(root, node) {
            try {
              var h = apply(hostGet, root, NONE);
              for (var hops = 0; h && hops < 10000; hops++) {
                if (h === node || apply(containsN, node, [h])) return true;
                var rn = apply(rootOf, h, NONE);
                if (!rn || rn === h || apply(typeGet, rn, NONE) !== 11) return false;
                h = apply(hostGet, rn, NONE);
              }
            } catch (e) {}
            return false;
          }
          // every element in `root` (and the root itself): a frame element is taken out, and its own subtree is still looked
          // at (the fourth review, G1: a frame at the root was taken out and its children were skipped); a template's content
          // and every open shadow root, whoever made it (G2: a declarative one a parser made is on no list here), are looked
          // into, by a list, not by recursion a deep nest could overflow. A node is judged by its local name (a prefix is not
          // part of it) and by its prototype, which no name can change; written out inline: this runs for every element
          var FP0 = frameProtos[0], FP1 = frameProtos[1], FP2 = frameProtos[2], FP3 = frameProtos[3], FP4 = frameProtos[4], FP5 = frameProtos[5];
          function look(el, todo) {
            var name = apply(localGet, el, NONE), pr = getProto(el);
            if (isFrame[name] === 1 || pr === FP0 || pr === FP1 || pr === FP2 || pr === FP3 || pr === FP4 || pr === FP5) out(el);
            else if (name === 'template' && contentGet) { try { put(todo, apply(contentGet, el, NONE)); } catch (e) {} }
            var sr = shadowGet ? apply(shadowGet, el, NONE) : null;
            if (sr) put(todo, sr);
          }
          function scrub(root) {
            if (root === null || (typeof root !== 'object' && typeof root !== 'function')) return;
            var todo = [root];
            if (hostGet) {
              for (var m = 0; m < madeRoots.length; m++) {
                if (madeRoots[m] !== root && within(madeRoots[m], root)) put(todo, madeRoots[m]);
              }
            }
            while (todo.length > 0) {
              var node = todo[todo.length - 1];
              todo.length = todo.length - 1;
              try {
                var t = apply(typeGet, node, NONE);
                if (t === 1) { if (isFrameNode(node)) out(node); look(node, todo); }
                var qsa = t === 1 ? qsaE : (t === 9 ? qsaD : (t === 11 ? qsaF : null));
                if (!qsa) continue;
                // querySelectorAll's list is static: taking a node out does not change it, so it is read as it is
                var found = apply(qsa, node, ['*']), n = apply(lengthGet, found, NONE);
                for (var i = 0; i < n; i++) { try { look(found[i], todo); } catch (e) {} }
              } catch (e) {}
            }
          }
          function seen(records) {
            for (var r = 0; r < records.length; r++) {
              var added = apply(addedGet, records[r], []), count = apply(lengthGet, added, []);
              for (var n = 0; n < count; n++) {
                var node = added[n];
                if (node && apply(typeGet, node, []) === 1) sweep(node, qsaE);
              }
            }
            cull();
          }
          var watcher = new MO(seen);
          function watch(root) {
            try { apply(observe, watcher, [root, { __proto__: null, childList: true, subtree: true }]); } catch (e) {}
            if (qsaR) sweep(root, qsaR);
            cull();
          }
          // open shadow roots the parser made, and every frame still counted: once the page has loaded
          function deep() {
            try {
              var all = apply(qsaD, document, ['*']), n = apply(lengthGet, all, []), roots = [], i;
              for (i = 0; i < n; i++) {
                var root = shadowGet ? apply(shadowGet, all[i], []) : null;
                if (root) put(roots, root);
              }
              for (i = 0; i < roots.length; i++) watch(roots[i]);
            } catch (e) {}
            scrub(document);
            cull();
          }
          function refused(name) {
            return new ErrorC('Foxy makes no frames (' + apply(sliceStr, StringC(name), [0, 40]) + ')');
          }
          function named(n) {
            var s = apply(lower, StringC(n), []);
            var colon = apply(lastIndexOf, s, [':']);
            return colon >= 0 ? apply(sliceStr, s, [colon + 1]) : s;
          }
          function lock(proto, name, value) {
            try { defineProperty(proto, name, { __proto__: null, value: value, writable: false, configurable: false, enumerable: false }); }
            catch (e) {}
          }
          // a frame: take it out from inside, wherever it was put, and use the top window's watcher, which outlives it
          // (a frame already taken out has no top: it is still a frame, and with no live watcher to tell, it makes no root)
          var top = null, topWatch = null;
          try { top = apply(topGet, window, []); } catch (e) {}
          var isTop = top === window;
          if (!isTop) {
            try { var me = apply(ownerGet, window, []); if (me) out(me); } catch (e) {}
            if (top) { try { var api = getDesc(top, KEY); topWatch = api && api.value && api.value.watch; } catch (e) {} }
          } else {
            lock(window, KEY, freeze({ __proto__: null, watch: function (root) { put(madeRoots, root); watch(root); } }));
          }
          // the name is made a string once, here, and that string is what WebKit is given: an object whose toString answers
          // 'div' first and 'iframe' after would otherwise pass the check and make a frame
          lock(D, 'createElement', function createElement(name, options) {
            if (arguments.length < 1) return apply(makeEl, this, arguments);
            var s = StringC(name);
            if (isFrame[named(s)] === 1) throw refused(s);
            var el = apply(makeEl, this, arguments.length < 2 ? [s] : [s, options]);
            if (frameKind(el)) throw refused(s);
            return el;
          });
          lock(D, 'createElementNS', function createElementNS(ns, name, options) {
            if (arguments.length < 2) return apply(makeElNS, this, arguments);
            var space = ns === null || ns === undefined ? ns : StringC(ns), s = StringC(name);
            // in every namespace, with any prefix (the fourth review, G1): only the HTML namespace makes a frame, and no page
            // of Foxy's names any element so
            if (isFrame[named(s)] === 1) throw refused(s);
            var el = apply(makeElNS, this, arguments.length < 3 ? [space, s] : [space, s, options]);
            if (frameKind(el)) throw refused(s);
            return el;
          });
          lock(E, 'attachShadow', function attachShadow(init) {
            if (!isTop && !topWatch) throw new ErrorC('Foxy makes no shadow root from a frame no live watcher sees');
            // each field read once, into a new dictionary: no clonable root (cloneNode would copy one no list here holds). A
            // function is a dictionary to WebIDL too (fn.mode, fn.clonable): read the same way (outside review of Build 31, M7)
            var args = arguments;
            if (init !== null && (typeof init === 'object' || typeof init === 'function')) {
              if (init.clonable) throw new ErrorC('Foxy makes no clonable shadow root');
              args = [{ __proto__: null, mode: init.mode, delegatesFocus: init.delegatesFocus, slotAssignment: init.slotAssignment,
                        serializable: init.serializable, clonable: false }];
            }
            var root = apply(attach, this, args);
            put(madeRoots, root);
            watch(root);
            if (topWatch) { try { topWatch(root); } catch (e) {} }
            return root;
          });
          var writeNot = function () { throw new ErrorC('Foxy writes no markup into the page'); };
          var writePack = function write(markup) {
            if (arguments.length === 1 && typeof markup === 'string' && this === document && origWrite
                && apply(readyGet, document, []) === 'loading' && apply(regexExec, PACK, [markup]) !== null) {
              return apply(origWrite, this, [markup]);
            }
            throw new ErrorC('Foxy writes no markup into the page');
          };
          var protos = HD ? [D, HD] : [D];
          for (var p = 0; p < protos.length; p++) {
            if (getDesc(protos[p], 'write')) lock(protos[p], 'write', writePack);
            if (getDesc(protos[p], 'writeln')) lock(protos[p], 'writeln', writeNot);
            if (getDesc(protos[p], 'open')) lock(protos[p], 'open', writeNot);
          }
          lock(window, 'open', function open() { return null; });
          // every way of putting nodes in the page: any frame the window counts is taken out before the call returns, so no
          // statement of the page's comes between a frame being made and its going (frames[n] would hand it the first window)
          function after(proto, name) {
            var d = proto && getDesc(proto, name);
            if (!d || typeof d.value !== 'function') return;
            var orig = d.value;
            lock(proto, name, function () { try { return apply(orig, this, arguments); } finally { cull(); } });
          }
          // A parse into a node in the page is done AWAY from the page, then moved in (the third review, F1): a frame the
          // parser adds to a connected node fires its load event inside the setter, before any scrub after it, and a page
          // listener there reads frames[n], a first window with untouched built-ins. So the markup is parsed into a new,
          // unconnected element of the same name (the same parsing context; the same document, so the same scripting rules),
          // where a frame element gets no window; that copy is scrubbed; and only then are its nodes moved in. Scripts the
          // parser made stay inert when moved, as with innerHTML. A node not in the page parses where it is, then is scrubbed:
          // no frame element there gets a window. `context` is the element the parse is for; `put(frag)` moves the nodes in.
          // a DOMString as WebKit converts one (a symbol is a TypeError); `nullEmpty`, innerHTML's and outerHTML's null as ''
          function text(v, nullEmpty) {
            if (nullEmpty && v === null) return '';
            if (typeof v === 'symbol') throw new TypeErrorC('Cannot convert a Symbol value to a string');
            return StringC(v);
          }
          function connected(node) {
            try { return connectedGet ? apply(connectedGet, node, NONE) === true : true; } catch (e) { return true; }
          }
          // The fresh element is made by its namespace and LOCAL name, never a rebuilt prefixed name (the fourth review, G1:
          // an unknown element named 'a:object' rebuilt as 'a:object' made createElementNS split it, prefix 'a', and answer a
          // real object element). The parse goes by the local name and namespace alone. A local name with a colon in it,
          // which createElementNS would split, is an unknown element: parsed as WebKit parses one, as a div (or, outside
          // HTML, any element with no meaning to the parser). A frame-like name refuses: no such element is in the page.
          // A template's parse lands in its content: what is moved in is taken from there (G3), as WebKit puts it in.
          function away(context, owner, markup, set) {
            var ns = htmlNS, name = 'body';
            if (context && apply(typeGet, context, NONE) === 1) {
              ns = apply(nsGet, context, NONE);
              name = apply(localGet, context, NONE);
              if (apply(lastIndexOf, name, [':']) >= 0) name = ns === htmlNS ? 'div' : 'x';
              else if (isFrame[named(name)] === 1) throw refused(name);
            }
            var fresh = apply(makeElNS, owner, [ns, name]);
            if (frameKind(fresh)) throw refused(name);
            apply(set, fresh, [markup]);
            scrub(fresh);
            var from = isHTMLTemplate(fresh) && contentGet ? apply(contentGet, fresh, NONE) : fresh;
            var frag = apply(makeFrag, owner, NONE), c;
            while ((c = apply(firstGet, from, NONE)) !== null) apply(rawAppend, frag, [c]);
            return frag;
          }
          // WebKit's outerHTML joins the text nodes either side of what it put in (mergeWithNextTextNode)
          function mergeNext(node) {
            try {
              if (!node || apply(typeGet, node, NONE) !== 3) return;
              var next = apply(nextGet, node, NONE);
              if (!next || apply(typeGet, next, NONE) !== 3) return;
              apply(appendData, node, [apply(dataGet, next, NONE)]);
              out(next);
            } catch (e) {}
          }
          function isHTMLTemplate(node) {
            try { return apply(localGet, node, NONE) === 'template' && apply(nsGet, node, NONE) === htmlNS; } catch (e) { return false; }
          }
          var innerSet = (getDesc(E, 'innerHTML') || (window.HTMLElement && getDesc(HTMLElement.prototype, 'innerHTML')) || {}).set;
          // parses: 'inner' (Element, ShadowRoot), 'outer'; null, a setter that takes a node and parses nothing
          function afterSet(proto, name, parses) {
            var d = proto && getDesc(proto, name);
            if (!d || !d.set) return;
            var set = d.set;
            try {
              defineProperty(proto, name, { __proto__: null, get: d.get, configurable: false, enumerable: !!d.enumerable,
                set: function (v) {
                  var self = this, t = 0;
                  try { t = apply(typeGet, self, NONE); } catch (e) { t = 0; }
                  if (parses === null || (t !== 1 && t !== 11)) {
                    try { apply(set, self, [v]); } finally { cull(); }
                    return;
                  }
                  // the markup made a string FIRST, as WebKit makes it: a toString that puts a node in the page after it was
                  // found away from it would otherwise have the parse done in the page
                  var markup = text(v, true);
                  if (parses === 'inner') {
                    // a template's own content is in a document with no window: it parses there
                    if (!connected(self) || (t === 1 && isHTMLTemplate(self))) {
                      try { apply(set, self, [markup]); } finally { scrub(self); cull(); }
                      return;
                    }
                    var context = t === 11 ? apply(hostGet, self, NONE) : self;
                    try {
                      var frag = away(context, apply(ownerDocGet, self, NONE), markup, innerSet);
                      apply(t === 11 ? rawReplaceAllF : rawReplaceAllE, self, [frag]);
                    } finally { cull(); }
                    return;
                  }
                  // outer
                  var parent = null;
                  try { parent = apply(parentGet, self, NONE); } catch (e) {}
                  if (parent === null || apply(typeGet, parent, NONE) === 9 || !connected(parent)) {
                    try { apply(set, self, [markup]); } finally { if (parent) scrub(parent); cull(); }
                    return;
                  }
                  // WebKit refuses a parent that is not an element (a shadow root, a fragment) before it parses: so does this
                  if (apply(typeGet, parent, NONE) !== 1) throw new DOMExc('The parent is not an element', 'NoModificationAllowedError');
                  try {
                    var prev = apply(prevGet, self, NONE), next = apply(nextGet, self, NONE);
                    var pfrag = away(parent, apply(ownerDocGet, self, NONE), markup, innerSet);
                    apply(rawReplaceChild, parent, [pfrag, self]);
                    mergeNext(prev);
                    if (next) mergeNext(apply(prevGet, next, NONE));
                  } finally { cull(); }
                } });
            } catch (e) {}
          }
          // a call whose answer a parser made (or a copy of nodes): the answer scrubbed before it is returned; `node`, the one
          // node it takes (importNode, adoptNode) or `this` (cloneNode), may not itself be a frame, which nothing could take out
          // `node` 'two': the call is given its first two arguments only (Android, the review of android-frame-guard, L2:
          // an older Chromium's parseFromString(markup, type, { includeShadowRoots: true }) made declarative shadow roots,
          // closed ones too, that scrub cannot look into)
          function parsed(proto, name, node) {
            var d = proto && getDesc(proto, name);
            if (!d || typeof d.value !== 'function') return;
            var orig = d.value;
            lock(proto, name, function () {
              if (node === 'this' ? isFrameNode(this) : (node === 'first' && isFrameNode(arguments[0]))) throw refused(name);
              var r = apply(orig, this, node === 'two' && arguments.length > 2 ? [arguments[0], arguments[1]] : arguments);
              scrub(r);
              return r;
            });
          }
          function parsedGet(proto, name) {
            var d = proto && getDesc(proto, name);
            if (!d || !d.get) return;
            var get = d.get;
            try {
              defineProperty(proto, name, { __proto__: null, set: d.set, configurable: false, enumerable: !!d.enumerable,
                get: function () { var r = apply(get, this, NONE); if (r !== null && typeof r === 'object') scrub(r); return r; } });
            } catch (e) {}
          }
          var N = Node.prototype, CD = window.CharacterData && CharacterData.prototype, DT = window.DocumentType && DocumentType.prototype,
              DF = window.DocumentFragment && DocumentFragment.prototype, SR = window.ShadowRoot && ShadowRoot.prototype,
              RG = window.Range && Range.prototype, HE = window.HTMLElement && HTMLElement.prototype;
          var calls = [[N, 'appendChild'], [N, 'insertBefore'], [N, 'replaceChild'],
            [E, 'append'], [E, 'prepend'], [E, 'before'], [E, 'after'], [E, 'replaceWith'], [E, 'replaceChildren'],
            [E, 'insertAdjacentElement'], [E, 'moveBefore'],
            [CD, 'before'], [CD, 'after'], [CD, 'replaceWith'], [DT, 'before'], [DT, 'after'], [DT, 'replaceWith'],
            [D, 'append'], [D, 'prepend'], [D, 'replaceChildren'], [D, 'moveBefore'],
            [DF, 'append'], [DF, 'prepend'], [DF, 'replaceChildren'], [DF, 'moveBefore'],
            [RG, 'insertNode'], [RG, 'surroundContents'],
            // the review of b30/security-fix (R1): these put a node in a select or a table (options[i]= and select[i]= cannot
            // be wrapped; with no frame element to put, they have none to put)
            [window.HTMLSelectElement && HTMLSelectElement.prototype, 'add'],
            [window.HTMLOptionsCollection && HTMLOptionsCollection.prototype, 'add']];
          for (var ci = 0; ci < calls.length; ci++) after(calls[ci][0], calls[ci][1]);
          // execCommand: the page uses only 'copy' (the third review, F2). Every other command is refused (it answers false,
          // and does nothing): insertHTML parsed into an editable, in a shadow root too, and paste reads the clipboard.
          // PagePasteGuard, after this script, puts its own in front of this one (it must be able to) and refuses the same.
          function copyOnly(proto) {
            var d = proto && getDesc(proto, 'execCommand');
            if (!d || typeof d.value !== 'function') return;
            var orig = d.value;
            var only = function execCommand(command) {
              // made a string once, and that string is what runs: a name that reads 'copy' here and 'insertHTML' later cannot
              var c = StringC(command), args = [c];
              if (apply(lower, c, NONE) !== 'copy') return false;
              for (var i = 1; i < arguments.length; i++) put(args, arguments[i]);
              try { return apply(orig, this, args); } finally { cull(); }
            };
            try { defineProperty(proto, 'execCommand', { __proto__: null, value: only, writable: false, configurable: true, enumerable: !!d.enumerable }); }
            catch (e) {}
          }
          copyOnly(D);
          if (HD) copyOnly(HD);
          var TB = window.HTMLTableElement && HTMLTableElement.prototype;
          var sets = [[E, 'innerHTML', 'inner'], [E, 'outerHTML', 'outer'], [HE, 'innerHTML', 'inner'], [HE, 'outerHTML', 'outer'],
            [SR, 'innerHTML', 'inner'], [D, 'body', null], [HD, 'body', null], [TB, 'tHead', null], [TB, 'tFoot', null], [TB, 'caption', null]];
          for (var si = 0; si < sets.length; si++) afterSet(sets[si][0], sets[si][1], sets[si][2]);
          var insertHTML = E.insertAdjacentHTML;
          lock(E, 'insertAdjacentHTML', function insertAdjacentHTML(position, markup) {
            if (arguments.length < 2) return apply(insertHTML, this, arguments);
            var where = text(position, false), html = text(markup, false), into = null;
            var w = apply(lower, where, NONE);
            if (w === 'beforebegin' || w === 'afterend') { try { into = apply(parentGet, this, NONE); } catch (e) {} }
            var self = this;
            var inside = w === 'afterbegin' || w === 'beforeend', outside = w === 'beforebegin' || w === 'afterend';
            // a position WebKit refuses, a node with no parent to put it beside, or a node not in the page: as before, the
            // parse where it is (WebKit throws before parsing for the first two; nothing there gets a window for the third)
            var t = 0;
            try { t = apply(typeGet, self, NONE); } catch (e) { t = 0; }
            if (t !== 1 || !(inside || outside) || (outside && (into === null || apply(typeGet, into, NONE) === 9))
                || !connected(inside ? self : into)) {
              try { return apply(insertHTML, self, [where, html]); } finally { scrub(self); if (into) scrub(into); cull(); }
            }
            // in the page: parsed away from it, then moved in (F1); the context, as WebKit's: the node itself or its parent,
            // and the body for a parent that is not an element or for an html element
            var ctx = inside ? self : into;
            if (apply(typeGet, ctx, NONE) !== 1 || (apply(localGet, ctx, NONE) === 'html' && apply(nsGet, ctx, NONE) === htmlNS)) ctx = null;
            try {
              var frag = away(ctx, apply(ownerDocGet, self, NONE), html, innerSet);
              if (w === 'beforebegin') apply(rawInsertBefore, into, [frag, self]);
              else if (w === 'afterend') apply(rawInsertBefore, into, [frag, apply(nextGet, self, NONE)]);
              else if (w === 'afterbegin') apply(rawInsertBefore, self, [frag, apply(firstGet, self, NONE)]);
              else apply(rawAppend, self, [frag]);
            } finally { cull(); }
          });
          // every parser's answer, and every copy of nodes, has no frame element in it (the second review's design change: no
          // frame element exists, wherever a page would put it)
          var XP = window.XMLHttpRequest && XMLHttpRequest.prototype;
          var XS = window.XSLTProcessor && XSLTProcessor.prototype;
          var DI = window.DOMImplementation && DOMImplementation.prototype;
          var DP = window.DOMParser && DOMParser.prototype;
          var answers = [[DP, 'parseFromString', 'two'], [RG, 'createContextualFragment', null],
            [DI, 'createDocument', null], [DI, 'createHTMLDocument', null],
            [D, 'importNode', 'first'], [D, 'adoptNode', 'first'], [N, 'cloneNode', 'this'],
            // copies a range makes (the third review, L2)
            [RG, 'cloneContents', null], [RG, 'extractContents', null]];
          for (var ai = 0; ai < answers.length; ai++) parsed(answers[ai][0], answers[ai][1], answers[ai][2]);
          // no XSLT (the fourth review, G2; the page uses none): transformToDocument is a whole-document parse that makes
          // declarative shadow roots, closed ones too, which nothing here could look into. The constructor and every method
          // refuse, so a processor had some other way does nothing either
          if (XS) {
            var noXSLT = function () { throw new ErrorC('Foxy runs no XSLT'); };
            var xsNames = ['importStylesheet', 'transformToFragment', 'transformToDocument'];
            for (var xi = 0; xi < xsNames.length; xi++) if (getDesc(XS, xsNames[xi])) lock(XS, xsNames[xi], noXSLT);
            var noProcessor = function XSLTProcessor() { throw new ErrorC('Foxy runs no XSLT'); };
            noProcessor.prototype = XS;
            lock(XS, 'constructor', noProcessor);
            lock(window, 'XSLTProcessor', noProcessor);
          }
          parsedGet(TP, 'content');
          parsedGet(XP, 'responseXML');
          parsedGet(XP, 'response');
          // no custom elements (the page defines none): their callbacks run inside the calls above, before cull
          if (window.CustomElementRegistry) {
            lock(CustomElementRegistry.prototype, 'define', function define() { throw new ErrorC('Foxy defines no custom elements'); });
          }
          // no mutation events: DOMNodeInserted runs the page's code in the moment a frame's first window exists and this
          // script has not yet run in it, so the page could take that window's untouched built-ins (the fix's red team)
          var MUTATION = { __proto__: null, DOMNodeInserted: 1, DOMNodeInsertedIntoDocument: 1, DOMNodeRemoved: 1,
            DOMNodeRemovedFromDocument: 1, DOMSubtreeModified: 1, DOMAttrModified: 1, DOMCharacterDataModified: 1 };
          lock(EventTarget.prototype, 'addEventListener', function addEventListener(type, listener, options) {
            var t = StringC(type);
            if (MUTATION[t] === 1) return;
            return apply(addListener, this, arguments.length < 2 ? [t] : [t, listener, options]);
          });
          var gone = function () { throw new ErrorC('Foxy parses no HTML with shadow roots'); };
          var parsers = [[E, 'setHTMLUnsafe'], [E, 'setHTML'], [Document, 'parseHTMLUnsafe'], [Document, 'parseHTML']];
          if (window.ShadowRoot) { apply(push, parsers, [[ShadowRoot.prototype, 'setHTMLUnsafe']]); apply(push, parsers, [[ShadowRoot.prototype, 'setHTML']]); }
          for (var q = 0; q < parsers.length; q++) if (parsers[q][0][parsers[q][1]]) lock(parsers[q][0], parsers[q][1], gone);
          // Chromium (Android): every other method that takes markup, in this WebView or a later one (setHTMLUnsafe's kin:
          // streamHTMLUnsafe, appendHTMLUnsafe, beforeHTMLUnsafe and the rest), is gone the same way. Only getHTML, which writes
          // markup out, and insertAdjacentHTML, wrapped above, are kept; innerHTML and outerHTML are setters, wrapped above
          var markupOwners = [E, D, Document, DF, SR, HE, CD], keepHTML = { __proto__: null, getHTML: 1, insertAdjacentHTML: 1 };
          var HTMLNAME = /HTML/;
          for (var mo = 0; mo < markupOwners.length; mo++) {
            var mOwner = markupOwners[mo];
            if (!mOwner) continue;
            var mNames = ownNames(mOwner);
            for (var mi = 0; mi < mNames.length; mi++) {
              var mName = mNames[mi], md = null;
              if (typeof mName !== 'string' || keepHTML[mName] === 1 || apply(regexExec, HTMLNAME, [mName]) === null) continue;
              try { md = getDesc(mOwner, mName); } catch (e) { md = null; }
              if (md && typeof md.value === 'function') lock(mOwner, mName, gone);
            }
          }
          // Chromium on a desktop: a picture-in-picture window is a new same-origin window with untouched built-ins (Android's
          // WebView has none; locked where it is there)
          if (window.DocumentPictureInPicture && DocumentPictureInPicture.prototype.requestWindow) {
            lock(DocumentPictureInPicture.prototype, 'requestWindow', function requestWindow() { throw new ErrorC('Foxy opens no windows'); });
          }
          var kinds = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement', 'HTMLFencedFrameElement',
            'HTMLPortalElement'];
          var nothing = function () { return null; };
          for (var k = 0; k < kinds.length; k++) {
            var c = window[kinds[k]], proto = c && c.prototype;
            if (!proto) continue;
            var names = ['contentWindow', 'contentDocument'];
            for (var j = 0; j < names.length; j++) {
              var d = getDesc(proto, names[j]);
              if (d && d.configurable) {
                try { defineProperty(proto, names[j], { __proto__: null, get: nothing, configurable: false, enumerable: !!d.enumerable }); }
                catch (e) {}
              }
            }
            if (proto.getSVGDocument) lock(proto, 'getSVGDocument', nothing);
          }
          watch(document);
          sweep(document, qsaD);
          try {
            apply(addListener, document, ['DOMContentLoaded', deep, { __proto__: null, capture: true }]);
            apply(addListener, window, ['load', deep, { __proto__: null, capture: true }]);
            // a person's paste or drop into an editable field is the one parse no call of the page's makes. What the third
            // review saw (iOS 18.3 simulator): rich text from another origin is sanitized by WebKit, no frame made; text/html
            // the page itself wrote in a copy event keeps its frames in plain WebKit, and they load inside the paste; with
            // this script none was left and no load was seen, but it was not shown that this listener is the reason. Drop,
            // and a later WebKit, are not tested. So this cull is a belt only; the closing answer is native (no system Paste
            // in the web view, a decision waiting on the keeper)
            apply(addListener, window, ['input', cull, { __proto__: null, capture: true }]);
          } catch (e) {}
        }());
    """.trimIndent()

    /**
     * No WebRTC in any frame: its STUN traffic is UDP no request block sees
     * (FoxyWebView.swift `noWebRTC`). Every RTC* constructor is defined as
     * undefined, non-writable and non-configurable before any page script runs.
     *
     * Android's document-start scripts do not reach a same-origin `about:blank`
     * or `srcdoc` frame (checked on the Pixel, PageBootTest), where iOS's do. So
     * the same removal is carried into every child frame from its parent: when
     * its window or document is read through `contentWindow`/`contentDocument`,
     * and when it fires `load`, which an `about:blank` frame does inside the
     * appendChild that adds it, before the script that added it can reach
     * `frames[0]`. Each child gets the same guard for its own children.
     */
    val noWebRTC: String get() = frameGuards(null)

    /**
     * [noWebRTC], and with it `perWindow` (a script whose value is a function of a window, or null), run once for each
     * document the guard reaches: the first window's, and every child frame's as it is reached, before the page's script
     * has it. So a guard that must be in every frame (the paste guard, [PagePasteGuard]) reaches the same-origin
     * `about:blank` and `srcdoc` frames Android's document-start scripts do not (review of ab4/host, M2). The function is
     * taken at document start, as every built-in here is, run after the window's own frames are guarded, and a throw from
     * it is swallowed. Each is put up on its own (review of ab4/f-guard, G-2): a throw while `perWindow` is evaluated
     * leaves WebRTC removed, and the frame guards' own built-ins missing at document start still leave the first window
     * with WebRTC removed and `perWindow` run for it.
     */
    fun frameGuards(perWindow: String?): String = FRAME_GUARDS.replace("@ALSO@", perWindow ?: "null")

    private val FRAME_GUARDS = """
        (function () {
          // FOXY-HIGH-26: every built-in the guard calls is taken here, before any page script runs, and called through
          // Reflect.apply, so a page that replaces Array.prototype.forEach, WeakSet.prototype.has, Object.defineProperty,
          // Function.prototype.call, Event.prototype.target or Element.prototype.tagName cannot turn the guard off. Descriptors have no prototype,
          // so a page's Object.prototype.get or .value cannot spoil them.
          // Review of ab4/f-guard, G-2: the WebRTC removal and the guard it carries are each put up on their own, so a throw
          // while either is being put up never takes the other down.
          var apply = Reflect.apply, defineProperty = Object.defineProperty, getDesc = Object.getOwnPropertyDescriptor;
          var names = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'RTCIceCandidate',
            'RTCSessionDescription', 'RTCRtpSender', 'RTCRtpReceiver', 'RTCRtpTransceiver',
            'RTCIceTransport', 'RTCDtlsTransport', 'RTCSctpTransport', 'RTCCertificate',
            'RTCPeerConnectionIceEvent', 'RTCDataChannelEvent', 'RTCTrackEvent',
            // (outside audit #3, LOW) WebTransport too: HTTP/3 over UDP, which no proxy setting is sure to carry
            'WebTransport', 'WebTransportError', 'WebTransportBidirectionalStream', 'WebTransportDatagramDuplexStream',
            'WebTransportReceiveStream', 'WebTransportSendStream'];
          function noRtc(w) {
            for (var i = 0; i < names.length; i++) {
              try { defineProperty(w, names[i], { __proto__: null, value: undefined, writable: false, configurable: false }); } catch (e) {}
            }
          }
          // what else each document the guard reaches gets (Scripts.frameGuards), taken before any page script runs
          var also = null;
          try { also = @ALSO@; } catch (e) { also = null; }
          try {
            var has = WeakSet.prototype.has, add = WeakSet.prototype.add;
            var listen = EventTarget.prototype.addEventListener;
            var tagName = getDesc(Element.prototype, 'tagName').get, target = getDesc(Event.prototype, 'target').get;
            // a window's frames counted and their elements, read with the first window's getters: Scripts.noFrames answers
            // null for every contentWindow, so the load handler finds the frame it heard among the window's frames (the
            // review of android-frame-guard, L1)
            var countGet = (getDesc(window, 'length') || {}).get, ownerGet = (getDesc(window, 'frameElement') || {}).get;
            var frames = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement'];
            var guarded = new WeakSet();
          } catch (e) {
            // the frame guards cannot be put up: the first window still has WebRTC removed and gets what else it carries
            noRtc(window);
            if (also) {
              try { apply(also, undefined, [window]); } catch (x) {}
            }
            return;
          }
          // the first window's own contentWindow getters, which a load handler calls on the frame it heard
          var windowOf = { __proto__: null };
          function strip(w) {
            if (!w) return;
            try {
              noRtc(w);
              guard(w);
            } catch (e) {}
          }
          // the window of frame element `el`, a frame of window `w`: by its own getter where it still answers, else by the
          // frames `w` counts, each matched by its frameElement
          function windowFor(w, el, tag) {
            var get = windowOf[tag], x = null;
            if (get) { try { x = apply(get, el, []); } catch (e) { x = null; } }
            if (x) return x;
            var n = 0;
            try { n = apply(countGet, w, []); } catch (e) { n = 0; }
            for (var i = 0; i < n; i++) {
              try { var c = w[i]; if (c && apply(ownerGet, c, []) === el) return c; } catch (e) {}
            }
            return null;
          }
          function guard(w) {
            var doc = w.document;
            if (!doc || apply(has, guarded, [doc])) return;
            apply(add, guarded, [doc]);
            for (var i = 0; i < frames.length; i++) {
              try {
                var c = w[frames[i]];
                var proto = c && c.prototype;
                if (!proto) continue;
                var win = getDesc(proto, 'contentWindow');
                if (win && win.get && win.configurable) {
                  (function (get) {
                    defineProperty(proto, 'contentWindow', { __proto__: null, configurable: false, enumerable: win.enumerable,
                      get: function () { var x = apply(get, this, []); strip(x); return x; } });
                  }(win.get));
                }
                var d = getDesc(proto, 'contentDocument');
                if (d && d.get && d.configurable) {
                  (function (get) {
                    defineProperty(proto, 'contentDocument', { __proto__: null, configurable: false, enumerable: d.enumerable,
                      get: function () { var x = apply(get, this, []); if (x) strip(x.defaultView); return x; } });
                  }(d.get));
                }
                var own = getDesc(proto, 'contentWindow');
                if (w === window && own && own.get) windowOf[frames[i] === 'HTMLIFrameElement' ? 'IFRAME' : frames[i] === 'HTMLFrameElement' ? 'FRAME' : 'OBJECT'] = own.get;
              } catch (e) {}
            }
            try {
              apply(listen, doc, ['load', function (e) {
                var t, tag;
                try { t = apply(target, e, []); tag = apply(tagName, t, []); } catch (x) { return; }
                try { strip(windowFor(w, t, tag)); } catch (x) {}
              }, true]);
            } catch (e) {}
            // last, once this window's own frames are guarded: whatever runs inside it cannot reach a frame of this window first
            if (also) {
              try { apply(also, undefined, [w]); } catch (e) {}
            }
          }
          strip(window);
        }());
    """.trimIndent()

    /**
     * No long-press callout or text selection outside text fields: Translate,
     * Search and the like hand selected text to services on the open network.
     * Document end on iOS; here it waits for DOMContentLoaded so there is a head.
     */
    val noCallout = """
        (function () {
          if (window.top !== window) return;
          function add() {
            var s = document.createElement('style');
            s.textContent = 'html{-webkit-touch-callout:none;-webkit-user-select:none;user-select:none}'
              + 'input,textarea,[contenteditable]{-webkit-user-select:text;user-select:text}';
            (document.head || document.documentElement).appendChild(s);
          }
          if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', add, { once: true });
          else add();
        }());
    """.trimIndent()

    /** The phone's 12/24-hour setting. */
    fun clock24(is24: Boolean) = "if (window.top === window) window.__foxyClock24 = $is24;"

    /** Debug builds: the page's synchronous debug flag. */
    const val foxyDebug = "if (window.top === window) window.FOXY_DEBUG = true;"

    /** Debug builds launched with the FOXY_SHOW_WARNING extra: the first-launch warning again. */
    const val showWarning = "if (window.top === window) window.FOXY_SHOW_WARNING = true;"

    /** Release builds: the page's console says nothing but errors. */
    val consoleSilence = """
        (function () {
          if (window.top !== window) return;
          var noop = function () {};
          console.log = noop;
          console.warn = noop;
          console.info = noop;
          console.debug = noop;
        }());
    """.trimIndent()

    /** sha256(core/SHA256SUMS), hex only, for the drawer (S26). */
    fun pageHash(hash: String) = "if (window.top === window) window.__foxyPageHash = '${hash.filter { it in '0'..'9' || it in 'a'..'f' }}';"
}
