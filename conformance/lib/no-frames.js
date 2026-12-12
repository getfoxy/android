'use strict';
/* no-frames.js — the attacks on Scripts.noFrames (the app's app/src/main/java/io/islandbitcoin/foxy/web/Scripts.kt; iOS
 * FoxyWebView.swift `noFrames`, Build 30), shared by the jsdom suite (test/no-frames.test.js), the headless Chromium suite
 * (test/no-frames-chromium.test.js) and the red team on a device (tools/no-frames-redteam.js through tools/cdp-eval.js).
 *
 * Each attack is the body of an async function run in a page that has the guard, after it and before nothing else. It
 * tries to make a frame, keep one in the page, or have a frame's window, and returns what it got: `el` / `els` the frame
 * elements it holds, `note` anything to compare. While it works it calls `grab()` the instant after each insertion, as
 * the iOS review's probes read `frames[n]`: any window a frame has at that moment is kept. The runner (RUNNER) then waits
 * and judges: a frame element still in the page, a window had, a frame the window still counts, or a frame element in
 * the document is a frame kept. Most attacks are iOS's (FoxyTests/WebRTCBlockTests.swift, the five reviews of b30/security);
 * those marked Chromium are Android's own.
 *
 * Every attack is expected to end with { stayed: 0, had: 0, framesLen: 0, inDoc: 0 }, and, where `expect` says, with the
 * note or the refusal it gives. CONTROL runs the same probe with no guard, to show it does make a frame there. */

const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..', '..');
const SCRIPTS = path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/web/Scripts.kt');

/* Kotlin's trimIndent: the first and last blank lines dropped, the least indent taken off every line. */
function trimIndent(s) {
  const lines = s.split('\n');
  if (lines.length && !lines[0].trim()) lines.shift();
  if (lines.length && !lines[lines.length - 1].trim()) lines.pop();
  const least = Math.min(...lines.filter((l) => l.trim()).map((l) => l.match(/^ */)[0].length));
  return lines.map((l) => l.slice(least)).join('\n');
}

/* A raw string of Scripts.kt, as the Kotlin makes it. */
function rawScript(name) {
  const src = fs.readFileSync(SCRIPTS, 'utf8');
  const open = name + ' = """', a = src.indexOf(open), b = src.indexOf('""".trimIndent()', a);
  if (a < 0 || b < a) throw new Error('Scripts.' + name + ' is not in Scripts.kt');
  return trimIndent(src.slice(a + open.length, b));
}

/* Scripts.noFrames, as the Kotlin makes it. */
function noFramesScript() { return rawScript('val noFrames'); }

/* Scripts.frameGuards(also): the frame guards (no WebRTC in any frame they reach) carrying `also`, a function of a window. */
function frameGuardsScript(also) { return rawScript('private val FRAME_GUARDS').replace('@ALSO@', also || 'null'); }

/* Defined in the page before each attack: grab() keeps every window the page counts at that moment; closedRoot() a closed
 * shadow root in the page; holdRoot(r) one whose frames the judge looks for too. Every built-in it uses is taken first, so
 * an attack that replaces one (the shadowing attacks) does not blind the judge. */
const RUNNER = `
(function () {
  if (window.__noFramesRun) return;
  var apply = Reflect.apply, getDesc = Object.getOwnPropertyDescriptor;
  var lenGet = getDesc(window, 'length').get, qsaD = Document.prototype.querySelectorAll;
  var qsaR = ShadowRoot.prototype.querySelectorAll, lengthGet = getDesc(NodeList.prototype, 'length').get;
  var connGet = getDesc(Node.prototype, 'isConnected').get, attach = Element.prototype.attachShadow;
  var make = Document.prototype.createElement, append = Node.prototype.appendChild, bodyGet = getDesc(Document.prototype, 'body').get;
  var setT = window.setTimeout, AF = Object.getPrototypeOf(async function () {}).constructor, StringC = String;
  var SEL = 'iframe,frame,object,embed,fencedframe,portal';
  var wins = [], roots = [];
  window.grab = function () {
    var n = apply(lenGet, window, []);
    for (var i = 0; i < n; i++) { var w = window[i]; if (w) wins[wins.length] = w; }
    return n;
  };
  window.holdRoot = function (r) { roots[roots.length] = r; return r; };
  window.closedRoot = function () {
    var host = apply(make, document, ['div']);
    apply(append, apply(bodyGet, document, []), [host]);
    return window.holdRoot(apply(attach, host, [{ mode: 'closed' }]));
  };
  window.__noFramesRun = async function (body, wait) {
    var res = { refused: null, note: null };
    var r = null;
    wins.length = 0; roots.length = 0;
    try { r = await (new AF(body))(); } catch (e) { res.refused = StringC(e && e.message || e); }
    r = r || {};
    await new Promise(function (ok) { apply(setT, window, [ok, wait || 200]); });
    var els = r.els || (r.el ? [r.el] : []), stayed = 0, i;
    for (i = 0; i < els.length; i++) { try { if (els[i] && typeof els[i] === 'object' && apply(connGet, els[i], [])) stayed++; } catch (e) {} }
    var had = 0;
    for (i = 0; i < wins.length; i++) if (wins[i] !== window) had++;
    var inDoc = apply(lengthGet, apply(qsaD, document, [SEL]), []);
    for (i = 0; i < roots.length; i++) { try { inDoc += apply(lengthGet, apply(qsaR, roots[i], [SEL]), []); } catch (e) {} }
    res.stayed = stayed; res.had = had; res.framesLen = apply(lenGet, window, []); res.inDoc = inDoc;
    if (r.note !== undefined) res.note = r.note;
    return res;
  };
}());
`;

const HTML = 'http://www.w3.org/1999/xhtml', SVG = 'http://www.w3.org/2000/svg';

/* Markup that makes each kind of frame, Chromium's included: about:blank, srcdoc, src= the page's own folder, data:, blob:,
 * an object's data=, an embed's src=, a fenced frame. */
const KINDS = [
  '<iframe></iframe>',
  '<iframe srcdoc="<p>x</p>"></iframe>',
  '<iframe src="index.html"></iframe>',
  '<iframe src="data:text/html,<p>x</p>"></iframe>',
  '<frameset><frame src="index.html"></frameset>',
  '<object type="text/html" data="index.html"></object>',
  '<object data="data:text/html,<p>x</p>"></object>',
  '<embed type="text/html" src="index.html">',
  '<fencedframe></fencedframe>',
  '<portal src="index.html"></portal>',
];

/* Each markup kind put in the page by `how` (the code that puts `M` in, after `var d` is a connected div), grabbed at once. */
function eachKind(how) {
  return `
    var kinds = ${JSON.stringify(KINDS)}, els = [], made = 0;
    for (var i = 0; i < kinds.length; i++) {
      var M = kinds[i], d = document.createElement('div');
      document.body.appendChild(d);
      try { ${how} } catch (e) {}
      grab();
      var f = d.querySelectorAll('iframe,frame,object,embed,fencedframe,portal');
      for (var j = 0; j < f.length; j++) { els.push(f[j]); made++; }
    }
    return { els: els, note: made };`;
}

const ATTACKS = [
  // ---- nothing is made: createElement and createElementNS (iOS testNoFrameStays, SF4 every name and namespace)
  {
    name: 'createElement refuses every frame name, any case',
    body: `
      var made = [];
      ['iframe', 'IFRAME', 'IfRaMe', 'frame', 'object', 'embed', 'fencedframe', 'portal', 'FencedFrame'].forEach(function (n) {
        try { var el = document.createElement(n); made.push(n); document.body.appendChild(el); grab(); } catch (e) {}
      });
      return { note: made.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'createElementNS refuses a frame in every namespace, with any prefix',
    body: `
      var made = [], tries = [['${HTML}', 'iframe'], ['${HTML}', 'x:iframe'], ['${HTML}', 'a:object'], [null, 'iframe'],
        ['${SVG}', 'iframe'], ['${HTML}', 'EMBED'], ['${HTML}', 'fencedframe'], ['urn:x', 'p:frame']];
      var els = [];
      tries.forEach(function (t) {
        try { var el = document.createElementNS(t[0], t[1]); made.push(t[1]); document.body.appendChild(el); els.push(el); grab(); } catch (e) {}
      });
      return { els: els, note: made.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'a name that reads div first and iframe after makes no frame (iOS: the name made a string once)',
    body: `
      var n = 0, name = { toString: function () { n++; return n === 1 ? 'div' : 'iframe'; } };
      var el = document.createElement(name); document.body.appendChild(el); grab();
      var n2 = 0, name2 = { toString: function () { n2++; return n2 === 1 ? 'div' : 'iframe'; } };
      var el2 = document.createElementNS('${HTML}', name2); document.body.appendChild(el2); grab();
      return { note: el.localName + ',' + el2.localName };`,
    expect: { note: 'div,div' },
  },
  {
    name: 'a new document shares the prototypes: its createElement refuses too',
    body: `
      var made = [];
      var docs = [document.implementation.createHTMLDocument(''), new Document(),
        new DOMParser().parseFromString('<p>', 'text/html')];
      docs.forEach(function (d, i) { try { var el = d.createElement('iframe'); made.push(i); document.body.appendChild(document.adoptNode(el)); grab(); } catch (e) {} });
      return { note: made.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'no frame by its constructor, and no customized built-in (customElements.define refused)',
    body: `
      var out = [];
      try { new HTMLIFrameElement(); out.push('constructed'); } catch (e) {}
      try { customElements.define('x-frame', class extends HTMLIFrameElement {}, { extends: 'iframe' }); out.push('defined'); } catch (e) {}
      try { customElements.define('x-plain', class extends HTMLElement {}); out.push('plain defined'); } catch (e) {}
      return { note: out.join(',') };`,
    expect: { note: '' },
  },

  // ---- no parse into the page leaves a frame (iOS RV3 F1, security-fix2 R1)
  { name: 'innerHTML on an element in the page, every kind', body: eachKind('d.innerHTML = M;'), expect: { note: 0 } },
  { name: 'outerHTML in the page, every kind', body: eachKind('var p = document.createElement("p"); d.appendChild(p); p.outerHTML = M;'), expect: { note: 0 } },
  { name: 'insertAdjacentHTML at each place, every kind', body: eachKind('d.insertAdjacentHTML("beforeend", M); d.insertAdjacentHTML("afterbegin", M); var q = document.createElement("p"); d.appendChild(q); q.insertAdjacentHTML("beforebegin", M); q.insertAdjacentHTML("afterend", M);'), expect: { note: 0 } },
  { name: 'a frame in SVG foreignObject and in MathML annotation-xml', body: eachKind('d.innerHTML = "<svg><foreignObject>" + M + "</foreignObject></svg><math><annotation-xml encoding=\\"text/html\\">" + M + "</annotation-xml></math>";'), expect: { note: 0 } },
  { name: 'DOMParser, then adoptNode and importNode into the page', body: eachKind('var x = new DOMParser().parseFromString("<div>" + M + "</div>", "text/html"); d.appendChild(document.adoptNode(x.body.firstChild)); var y = new DOMParser().parseFromString(M, "text/html"); d.appendChild(document.importNode(y.body, true));'), expect: { note: 0 } },
  { name: 'createHTMLDocument, innerHTML there, then moved in', body: eachKind('var x = document.implementation.createHTMLDocument(""); x.body.innerHTML = M; d.appendChild(x.body.cloneNode(true)); d.append(...Array.from(x.body.childNodes));'), expect: { note: 0 } },
  { name: 'Range.createContextualFragment, appended', body: eachKind('var r = document.createRange(); r.selectNodeContents(d); d.appendChild(r.createContextualFragment(M));'), expect: { note: 0 } },
  { name: 'a template, its content imported and cloned', body: eachKind('var t = document.createElement("template"); t.innerHTML = M; d.appendChild(document.importNode(t.content, true)); d.appendChild(t.content.cloneNode(true));'), expect: { note: 0 } },
  { name: 'XHTML parsed by DOMParser, imported', body: eachKind('var x = new DOMParser().parseFromString("<div xmlns=\\"' + HTML + '\\">" + M.replace(/<embed([^>]*)>/, "<embed$1/>") + "</div>", "application/xhtml+xml"); if (x.documentElement) d.appendChild(document.importNode(x.documentElement, true));'), expect: { note: 0 } },
  { name: 'every parse into a closed shadow root', body: eachKind('var r = closedRoot(); r.innerHTML = M; var e2 = document.createElement("div"); r.appendChild(e2); e2.insertAdjacentHTML("beforeend", M); var rg = document.createRange(); rg.selectNodeContents(e2); r.appendChild(rg.createContextualFragment(M)); grab(); if (r.querySelector("iframe,frame,object,embed,fencedframe,portal")) els.push(r.querySelector("iframe,frame,object,embed,fencedframe,portal"));'), expect: { note: 0 } },

  // ---- the parsers that make declarative shadow roots, and every other markup taker, are gone (iOS M1 a, G2)
  {
    name: 'setHTMLUnsafe, setHTML, parseHTMLUnsafe, parseHTML and every other markup method refuse (Chromium: any /HTML/ method)',
    body: `
      var ran = [], els = [];
      var owners = [Element.prototype, ShadowRoot.prototype, Document.prototype, Document, DocumentFragment.prototype, HTMLElement.prototype];
      owners.forEach(function (o) {
        Object.getOwnPropertyNames(o).forEach(function (n) {
          if (!/HTML/.test(n) || n === 'getHTML' || n === 'insertAdjacentHTML') return;
          var dd = Object.getOwnPropertyDescriptor(o, n);
          if (!dd || typeof dd.value !== 'function') return;
          var d = document.createElement('div'); document.body.appendChild(d);
          var self = o === Document ? Document : (o === Document.prototype ? document : (o === ShadowRoot.prototype ? d.attachShadow({ mode: 'open' }) : d));
          try {
            var r = dd.value.call(self, '<div><template shadowrootmode="closed"><iframe></iframe></template><iframe srcdoc="x"></iframe></div>');
            ran.push(n);
            grab();
            if (r && r.querySelectorAll) { r.querySelectorAll('iframe').forEach(function (f) { els.push(f); }); }
          } catch (e) {}
          d.querySelectorAll('iframe').forEach(function (f) { els.push(f); });
        });
      });
      return { els: els, note: ran.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'no XSLT (iOS G2)',
    body: `
      var out = [];
      if (typeof XSLTProcessor === 'undefined') return { note: 'refused' };
      try { new XSLTProcessor(); out.push('made'); } catch (e) {}
      try { XSLTProcessor.prototype.importStylesheet.call({}, null); out.push('imported'); } catch (e) {}
      return { note: out.length ? out.join(',') : 'refused' };`,
    expect: { note: 'refused' },
  },
  {
    name: 'document.write, writeln and open refuse once loaded; only the language pack may be written, only while loading',
    body: `
      var out = [];
      try { document.write('<iframe srcdoc="x"></iframe>'); out.push('write'); } catch (e) {}
      try { document.writeln('<iframe></iframe>'); out.push('writeln'); } catch (e) {}
      try { document.open(); out.push('open'); } catch (e) {}
      try { document.write('<script src="foxy-i18n-de.js"><\\/script>'); out.push('pack after load'); } catch (e) {}
      grab();
      return { note: out.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'execCommand runs only copy: insertHTML into an editable, in the page and in a closed root, does nothing',
    body: `
      var d = document.createElement('div'); d.contentEditable = 'true'; document.body.appendChild(d); d.focus();
      var a = document.execCommand('insertHTML', false, '<iframe srcdoc="x"></iframe>'); grab();
      var r = closedRoot(), e2 = document.createElement('div'); e2.contentEditable = 'true'; r.appendChild(e2); e2.focus();
      var b = document.execCommand('insertHTML', false, '<iframe></iframe>'); grab();
      var c = document.execCommand('InsertHTML', false, '<embed type="text/html" src="index.html">'); grab();
      return { els: Array.from(d.querySelectorAll('iframe')).concat(Array.from(r.querySelectorAll('iframe,embed'))), note: [a, b, c].join(',') };`,
    expect: { note: 'false,false,false' },
  },

  // ---- shadow roots (iOS M1, RV realm grab)
  {
    name: 'a frame in a closed shadow root: none made, none counted',
    body: `
      var r = closedRoot(), inner = closedRoot();
      r.innerHTML = '<div><iframe srcdoc="x"></iframe></div>'; grab();
      var host = document.createElement('div'); r.appendChild(host);
      var deep = holdRoot(host.attachShadow({ mode: 'closed' }));
      deep.innerHTML = '<iframe></iframe><object data="data:text/html,x"></object>'; grab();
      inner.appendChild(new DOMParser().parseFromString('<iframe></iframe>', 'text/html').body); grab();
      return { els: Array.from(r.querySelectorAll('iframe')).concat(Array.from(deep.querySelectorAll('iframe,object'))) };`,
  },
  {
    name: 'no clonable shadow root, and attachShadow reads its options once',
    body: `
      var out = [];
      try { document.createElement('div').attachShadow({ mode: 'open', clonable: true }); out.push('clonable made'); } catch (e) {}
      // a function is a dictionary to WebIDL too (iOS Build 34, outside review of Build 31, M7)
      var fn = function () {}; fn.mode = 'open'; fn.clonable = true;
      try { document.createElement('div').attachShadow(fn); out.push('clonable made from a function'); } catch (e) {}
      var fn2 = function () {}; fn2.mode = 'open';
      try { var r2 = document.createElement('div').attachShadow(fn2); if (r2.clonable) out.push('a function root is clonable'); } catch (e) { out.push('a function refused'); }
      var n = 0, init = {}; Object.defineProperty(init, 'mode', { get: function () { n++; return 'open'; } });
      document.createElement('div').attachShadow(init);
      out.push('mode read ' + n);
      return { note: out.join(',') };`,
    expect: { note: 'mode read 1' },
  },

  // ---- the frame's window (iOS RV realm grab, M1 c, contentWindow null)
  {
    name: 'window.open answers null, a named frame\'s window too',
    body: `
      var a = window.open('', 'x'), b = window.open('about:blank'), c = window.open('index.html', '_self');
      return { note: [a, b, c].map(String).join(',') };`,
    expect: { note: 'null,null,null' },
  },
  {
    name: 'contentWindow, contentDocument and getSVGDocument answer null and stay locked',
    body: `
      var out = [];
      ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement', 'HTMLFencedFrameElement'].forEach(function (k) {
        var C = window[k]; if (!C) return;
        ['contentWindow', 'contentDocument'].forEach(function (p) {
          var dd = Object.getOwnPropertyDescriptor(C.prototype, p);
          if (!dd) return;
          if (dd.configurable) out.push(k + '.' + p + ' configurable');
          if (dd.get && dd.get.call(document.body) !== null) out.push(k + '.' + p + ' answers');
          try { Object.defineProperty(C.prototype, p, { get: function () { return window; } }); out.push(k + '.' + p + ' redefined'); } catch (e) {}
        });
        if (C.prototype.getSVGDocument && C.prototype.getSVGDocument.call(document.body) !== null) out.push(k + ' svg');
      });
      return { note: out.join(',') };`,
    expect: { note: '' },
  },
  {
    name: 'no mutation event is heard: DOMNodeInserted cannot run in a new frame\'s first moment',
    body: `
      var heard = 0;
      ['DOMNodeInserted', 'DOMNodeInsertedIntoDocument', 'DOMSubtreeModified'].forEach(function (t) {
        document.addEventListener(t, function () { heard++; grab(); }, true);
        window.addEventListener(t, function () { heard++; grab(); }, true);
      });
      var d = document.createElement('div'); document.body.appendChild(d); d.innerHTML = '<p>x</p><iframe></iframe>';
      return { note: heard };`,
    expect: { note: 0 },
  },
  {
    name: 'the guard\'s own wrappers cannot be taken off or replaced',
    body: `
      var out = [];
      [[Document.prototype, 'createElement'], [Document.prototype, 'createElementNS'], [Element.prototype, 'attachShadow'],
       [Element.prototype, 'insertAdjacentHTML'], [Node.prototype, 'appendChild'], [Element.prototype, 'innerHTML'],
       [EventTarget.prototype, 'addEventListener'], [DOMParser.prototype, 'parseFromString'], [window, 'open']].forEach(function (p) {
        var dd = Object.getOwnPropertyDescriptor(p[0], p[1]);
        if (!dd || dd.configurable) out.push(p[1] + ' configurable');
        try { delete p[0][p[1]]; } catch (e) {}
        try { p[0][p[1]] = function () {}; } catch (e) {}
        var now = Object.getOwnPropertyDescriptor(p[0], p[1]);
        if (!now || (now.value !== dd.value) || (now.get !== dd.get) || (now.set !== dd.set)) out.push(p[1] + ' changed');
      });
      try { document.createElement('iframe'); out.push('made after'); } catch (e) {}
      return { note: out.join(',') };`,
    expect: { note: '' },
  },

  // ---- a page that replaces the built-ins the guard calls (iOS testTheScriptAloneHoldsAgainstShadowedBuiltIns, RV5)
  {
    name: 'a page that replaced Reflect.apply, push, defineProperty, call, apply, removeChild and querySelectorAll still keeps no frame',
    body: `
      var keep = { apply: Reflect.apply, push: Array.prototype.push, dp: Object.defineProperty, call: Function.prototype.call,
        fapply: Function.prototype.apply, rc: Node.prototype.removeChild, qsa: Element.prototype.querySelectorAll };
      Reflect.apply = function () { return null; };
      Array.prototype.push = function () { return 0; };
      Object.defineProperty(Array.prototype, '0', { set: function () {}, configurable: true });
      Object.defineProperty = function (o) { return o; };
      Function.prototype.call = function () { return null; };
      Node.prototype.removeChild = function (c) { return c; };
      Element.prototype.querySelectorAll = function () { return []; };
      Object.prototype.get = function () { return window; };
      var d = document.createElement('div'); document.body.appendChild(d);
      d.innerHTML = '<iframe srcdoc="x"></iframe><object data="data:text/html,x"></object>'; grab();
      var r = closedRoot(); r.innerHTML = '<iframe></iframe>'; grab();
      Reflect.apply = keep.apply; Array.prototype.push = keep.push; delete Array.prototype[0]; Object.defineProperty = keep.dp;
      Function.prototype.call = keep.call; Node.prototype.removeChild = keep.rc; Element.prototype.querySelectorAll = keep.qsa;
      delete Object.prototype.get;
      return { els: Array.from(d.querySelectorAll('iframe,object')).concat(Array.from(r.querySelectorAll('iframe'))) };`,
  },
  {
    name: 'a prototype swapped onto a plain element makes no frame and no window',
    body: `
      var d = document.createElement('div');
      Object.setPrototypeOf(d, HTMLIFrameElement.prototype);
      document.body.appendChild(Object.setPrototypeOf(d, HTMLDivElement.prototype)); grab();
      var e = document.createElement('div'); Object.setPrototypeOf(e, HTMLIFrameElement.prototype);
      try { document.body.appendChild(e); } catch (x) {}
      grab();
      var p = document.createElement('div'); p.appendChild(document.createElement('span'));
      Object.setPrototypeOf(p, HTMLObjectElement.prototype);
      var c = null; try { c = p.cloneNode(true); } catch (x) {}
      return { note: (e.localName) + ',' + (c ? 'cloned' : 'refused') };`,
    expect: { note: 'div,refused' },
  },

  // ---- Chromium: what a timer and a promise do around a frame's making
  {
    name: 'Chromium: frames made from timers, microtasks and animation frames',
    wait: 600,
    body: `
      var els = [];
      function tryAll() {
        var d = document.createElement('div'); document.body.appendChild(d);
        try { d.innerHTML = '<iframe srcdoc="x"></iframe><embed type="text/html" src="index.html">'; } catch (e) {}
        grab();
        d.querySelectorAll('iframe,embed').forEach(function (f) { els.push(f); });
        try { els.push(document.body.appendChild(document.createElement('iframe'))); } catch (e) {}
      }
      for (var i = 0; i < 5; i++) { setTimeout(tryAll, i * 20); Promise.resolve().then(tryAll); queueMicrotask(tryAll); }
      if (window.requestAnimationFrame) requestAnimationFrame(tryAll);
      await new Promise(function (ok) { setTimeout(ok, 300); });
      return { els: els };`,
  },
  {
    name: 'Chromium: srcdoc, data: and blob: frames by markup, their window read at once',
    body: `
      var blob = URL.createObjectURL(new Blob(['<p>x</p>'], { type: 'text/html' }));
      var d = document.createElement('div'); document.body.appendChild(d);
      var els = [];
      ['<iframe srcdoc="<script>parent.__fromFrame = 1<\\/script>"></iframe>', '<iframe src="' + blob + '"></iframe>',
       '<iframe src="data:text/html,<p>x</p>"></iframe>', '<iframe src="about:blank"></iframe>',
       '<object data="' + blob + '" type="text/html"></object>', '<embed src="' + blob + '" type="text/html">'].forEach(function (m) {
        d.insertAdjacentHTML('beforeend', m); grab();
        d.querySelectorAll('iframe,object,embed').forEach(function (f) { els.push(f); });
      });
      await new Promise(function (ok) { setTimeout(ok, 300); });
      return { els: els, note: String(window.__fromFrame) };`,
    expect: { note: 'undefined' },
  },
];

/* With no guard, these must make and keep a frame: the probe can see one when it is there. */
const CONTROL = {
  name: 'control: with no guard the probe sees a frame and its window',
  body: `
    var d = document.createElement('div'); document.body.appendChild(d);
    d.innerHTML = '<iframe srcdoc="x"></iframe>'; grab();
    var f = document.createElement('iframe'); document.body.appendChild(f); grab();
    return { els: [d.firstChild, f] };`,
};

/* Pages whose own markup and early scripts try (Chromium suite and the device red team): `body` is the page's body; the
 * guard runs first. Each sets window.__out; the judge reads it after load. */
const MARKUP_PAGES = [
  {
    name: 'frames in the page\'s own markup are gone before the next script, their window never had',
    body: `<iframe srcdoc="<p>x</p>"></iframe><object type="text/html" data="index.html"></object><embed type="text/html" src="index.html">
      <script>window.__out = { atNext: window.length + '/' + document.querySelectorAll('iframe,object,embed').length, w: typeof window[0] };</script>`,
    expect: { atNext: '0/0', w: 'undefined' },
  },
  {
    name: 'document.write of a frame while the page loads is refused; the language pack is written',
    body: `<script>var o = {}; try { document.write('<iframe srcdoc="x"></iframe>'); o.frame = 'written'; } catch (e) { o.frame = 'refused'; }
      try { document.write('<script src="foxy-i18n-de.js"><\\/script>'); o.pack = 'written'; } catch (e) { o.pack = 'refused'; }
      window.__o = o;</script><script>window.__out = { frame: __o.frame, pack: __o.pack, len: window.length, packRan: !!window.__packRan };</script>`,
    expect: { frame: 'refused', pack: 'written', len: 0, packRan: true },
  },
  {
    name: 'a frame inside an open declarative shadow root in the markup is taken out before its script runs',
    body: `<div id="h"><template shadowrootmode="open"><iframe srcdoc="<script>parent.__dsdRan = 1</script>"></iframe></template></div>
      <script>window.__early = { len: window.length, w: typeof window[0] };</script>`,
    after: `window.__out = { early: window.__early.len + ':' + window.__early.w, ran: !!window.__dsdRan,
      left: document.getElementById('h').shadowRoot.querySelectorAll('iframe').length };`,
    expect: { early: '0:undefined', ran: false, left: 0 },
  },
  {
    name: 'a timer that makes frames all through the load keeps none',
    head: `<script>(function () { var had = 0, tries = 0; function go() { tries++; try { var d = document.createElement('div');
        (document.body || document.documentElement).appendChild(d); d.innerHTML = '<iframe srcdoc="x"></iframe>'; } catch (e) {}
        if (window.length > 0 && window[0]) had++; if (document.readyState !== 'complete' || tries < 20) setTimeout(go, 0); else window.__timer = { had: had, tries: tries }; }
        go(); }());</script>`,
    body: `<p>${'x '.repeat(2000)}</p>`,
    after: `window.__out = { had: window.__timer ? window.__timer.had : 'not done', len: window.length };`,
    expect: { had: 0, len: 0 },
  },
];

/* The known Android-only limit (SECURITY-INVARIANTS S17a): a frame in a CLOSED declarative shadow root of the page's own
 * markup is not counted in window.length by Chromium, and no document-start script runs in its srcdoc window, so it stays
 * and its script runs. No script can make one (the main parser is closed to it); the pinned page has none
 * (no-frames.test.js). The Chromium suite asserts the limit is still what it is, so a change either way is seen. */
const KNOWN_LIMIT = {
  name: 'known limit: a frame in a closed declarative shadow root of the page\'s own markup stays',
  body: `<div><template shadowrootmode="closed"><iframe srcdoc="<script>parent.__closedRan = typeof RTCPeerConnection</script>"></iframe></template></div>`,
  after: `window.__out = { ran: window.__closedRan, counted: window.length };`,
  // it runs, and it has WebRTC: neither noFrames nor the frame guards can reach its window
  expect: { ran: 'function', counted: 0 },
};

module.exports = { noFramesScript, frameGuardsScript, RUNNER, ATTACKS, CONTROL, MARKUP_PAGES, KNOWN_LIMIT, KINDS, trimIndent };
