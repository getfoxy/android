// FOXY-HIGH-26: Scripts.noWebRTC against a page that has replaced the built-ins the guard calls.
//
// Each window is its own node:vm context, so its own realm (Object, Array, WeakSet, Reflect), as each frame is in
// Chromium. The DOM is a stand-in: windows with RTC* constructors, a document that hears `load` in the capture phase,
// and frame elements whose contentWindow/contentDocument are configurable getters on the prototype. `__append(tag)`
// is the browser adding a same-origin about:blank frame: it makes the child window and fires `load` on the parent's
// document inside the call, before the page's script gets the element back (as Chromium does). `el.__raw` is the
// child window without any getter, the stand-in for `frames[0]`.
//
// Usage: node nowebrtc-harness.js <file holding Scripts.noWebRTC>. Exit 0 and "ok" when every check holds.
'use strict';
const fs = require('fs');
const vm = require('vm');

const guard = fs.readFileSync(process.argv[2], 'utf8');
const NAMES = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'RTCIceCandidate',
  'RTCSessionDescription', 'RTCRtpSender', 'RTCRtpReceiver', 'RTCRtpTransceiver',
  'RTCIceTransport', 'RTCDtlsTransport', 'RTCSctpTransport', 'RTCCertificate',
  'RTCPeerConnectionIceEvent', 'RTCDataChannelEvent', 'RTCTrackEvent',
  'WebTransport', 'WebTransportError', 'WebTransportBidirectionalStream', 'WebTransportDatagramDuplexStream',
  'WebTransportReceiveStream', 'WebTransportSendStream'];

const DOM = `
(function (names, makeChild) {
  class EventTarget { addEventListener(type, f, capture) { (this.__l || (this.__l = [])).push([type, f]); } }
  class Event { constructor(type, t) { this.__type = type; this.__t = t; } get type() { return this.__type; } get target() { return this.__t; } }
  class Node extends EventTarget {}
  class Element extends Node { get tagName() { return this.__tag; } }
  class FrameBase extends Element {
    get contentWindow() { return this.__raw || null; }
    get contentDocument() { return this.__raw ? this.__raw.document : null; }
  }
  class HTMLIFrameElement extends FrameBase {}
  class HTMLFrameElement extends FrameBase {}
  class HTMLObjectElement extends FrameBase {}
  // the getters on each class's own prototype, configurable, as Web IDL puts them
  for (const C of [HTMLIFrameElement, HTMLFrameElement, HTMLObjectElement]) {
    for (const p of ['contentWindow', 'contentDocument']) {
      Object.defineProperty(C.prototype, p, Object.getOwnPropertyDescriptor(FrameBase.prototype, p));
    }
  }
  class Document extends Node { get defaultView() { return this.__view; } }
  const g = globalThis;
  const doc = new Document();
  doc.__view = g;
  Object.assign(g, { window: g, document: doc, EventTarget, Event, Node, Element, Document,
    HTMLIFrameElement, HTMLFrameElement, HTMLObjectElement });
  for (const n of names) g[n] = function () { return 'webrtc'; };
  // the browser's own add: the page cannot reach these originals
  const kinds = { IFRAME: HTMLIFrameElement, FRAME: HTMLFrameElement, OBJECT: HTMLObjectElement };
  const Ev = Event, own = (o, k) => Object.getOwnPropertyDescriptor(o, k);
  const listeners = own(EventTarget.prototype, 'addEventListener');
  g.__append = function (tag) {
    const el = new kinds[tag]();
    el.__tag = tag;
    el.__raw = makeChild();
    for (const l of (doc.__l || [])) if (l[0] === 'load') l[1](new Ev('load', el));
    return el;
  };
})
`;

// the child windows Chromium makes get no document-start script: only the top one runs the guard
function makeChild() {
  const ctx = vm.createContext({});
  vm.runInContext(DOM, ctx)(NAMES, makeChild);
  return ctx;
}

// a throw from the document-start script is reported and the page goes on, as a browser does
let threw = '';
function topWindow() {
  const ctx = vm.createContext({});
  vm.runInContext(DOM, ctx)(NAMES, makeChild);
  try { vm.runInContext(guard, ctx); } catch (x) { threw = String(x && x.message); }
  return ctx;
}

// each shadowing alone, then all of them at once
const ATTACKS = [
  `Reflect.defineProperty(Element.prototype, 'tagName', { __proto__: null, get: function () { return 'DIV'; } });`,
  `Reflect.defineProperty(Event.prototype, 'target', { __proto__: null, get: function () { return null; } });`,
  `Array.prototype.forEach = function () {};`,
  `WeakSet.prototype.has = function () { return true; };`,
  `WeakSet.prototype.add = function () { return this; };`,
  `Object.defineProperty = function (o) { return o; };`,
  `Object.getOwnPropertyDescriptor = function () { return undefined; };`,
  `Function.prototype.call = function () { return undefined; };`,
  `Function.prototype.apply = function () { return undefined; };`,
  `Reflect.apply = function () { return undefined; };`,
  `Object.prototype.get = function () { return undefined; };`,
  `Object.prototype.set = function () {};`,
  `Object.prototype.value = function () { return 'webrtc'; };`,
  `Object.prototype.writable = true;`,
  `Object.prototype.configurable = true;`,
  `EventTarget.prototype.addEventListener = function () {};`,
];
const RUNS = [['nothing shadowed', '']].concat(ATTACKS.map((a) => [a.slice(0, 60), a]), [['every built-in shadowed', ATTACKS.join('\n')]]);

const failures = [];
function check(what, value) { if (value !== undefined) failures.push(what + ': ' + String(value)); }

for (const [name, attack] of RUNS) {
  for (const tag of ['IFRAME', 'FRAME', 'OBJECT']) {
    const top = topWindow();
    const label = name + ' / ' + tag;
    check(label + ': top window', top.RTCPeerConnection);
    vm.runInContext(attack, top);
    const el = top.__append(tag);
    for (const n of NAMES) check(label + ': frames[0].' + n, el.__raw[n]);
    const viaWindow = vm.runInContext('(function (el) { return el.contentWindow; })', top)(el);
    check(label + ': contentWindow.RTCPeerConnection', viaWindow && viaWindow.RTCPeerConnection);
    const viaDoc = vm.runInContext('(function (el) { var d = el.contentDocument; return d && d.defaultView; })', top)(el);
    check(label + ': contentDocument.defaultView.RTCPeerConnection', viaDoc && viaDoc.RTCPeerConnection);
    // the child's own frames are guarded too, even after the page shadows the child's built-ins
    vm.runInContext(attack, el.__raw);
    const grand = el.__raw.__append('IFRAME');
    check(label + ': grandchild frames[0].RTCPeerConnection', grand.__raw.RTCPeerConnection);
    const grandWin = vm.runInContext('(function (el) { return el.contentWindow; })', el.__raw)(grand);
    check(label + ': grandchild contentWindow.RTCPeerConnection', grandWin && grandWin.RTCPeerConnection);
  }
}

if (failures.length) {
  console.log('WebRTC reachable' + (threw ? ' (the guard threw: ' + threw + ')' : '') + ':\n' + failures.join('\n'));
  process.exit(1);
}
console.log('ok');
