// The page's paste guard (PagePasteGuard.script, as WebHost installs it) against a page that has replaced the built-ins
// it uses (iOS B4-H15, review of ab4/host M3), in the first window and in the same-origin child frames the frame guards
// carry it into (review of ab4/host M2).
//
// Each window is its own node:vm realm, as each frame is in Chromium. The DOM is a stand-in whose working is the
// browser's, out of the page's reach: what an event, a transfer, a frame or a document is (its type, its target, whether
// it was cancelled or stopped) is kept here, so a method or getter of one realm works on an object of another, as Web
// IDL's do, and refuses an object of the wrong kind. The getters sit on each type's prototype, configurable, and the
// window inherits addEventListener from EventTarget.prototype, as Chromium's does. A Clipboard
// answers read and readText with recovery words, and execCommand runs ("ran <name>"). Adding a frame makes the child
// window and fires `load` on the parent's document inside the add, as Chromium's about:blank frame does. A paste, a drop
// or an input is delivered as the browser does: the window's capture listeners first, in the order they were added, then
// the page's own listener on the document; the answer is whether the page heard it and whether the field takes it. Each
// window also has RTCPeerConnection and webkitRTCPeerConnection, for the no-WebRTC guard the paste guard rides in.
//
// Usage: node paste-guard-harness.js <file holding PagePasteGuard.script> [own]. Exit 0 and "ok" when every check holds.
// With `own`, only the checks that each guard is put up on its own (review of ab4/f-guard, G-2): a built-in one of them
// needs at document start is missing, and the other is still up.
'use strict';
const fs = require('fs');
const vm = require('vm');

const guard = fs.readFileSync(process.argv[2], 'utf8');
const MODE = process.argv[3] || 'all';
const apply = Reflect.apply;
const WORDS = 'abandon ability able about above absent absorb abstract absurd abuse access accident';
const SEED = 'legal winner thank year wave sausage worth useful legal winner thank yellow'.split(' ');
const PHRASE = SEED.join(' ');
const TOKEN = 'cashuBo2FteCJodHRwczovL3Rlc3RudXQuY2FzaHUuc3BhY2VhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEQYXN4QDEzYjM';

// the browser's own records
const S = new WeakMap();
function rec(o, kind) {
  const s = (typeof o === 'object' || typeof o === 'function') && o !== null ? S.get(o) : undefined;
  if (!s || !s.kinds.includes(kind)) throw new TypeError('Illegal invocation');
  return s;
}
const H = {
  field: (o, kind, name) => rec(o, kind)[name],
  listen: (t, type, f, capture) => {
    const s = S.get(t);
    if (!s || !s.listeners) throw new TypeError('Illegal invocation');
    if (typeof f !== 'function') return;
    const c = capture === true || (!!capture && capture.capture === true);
    const k = String(type);
    if (s.listeners.some((l) => l[0] === k && l[1] === f && l[2] === c)) return;
    s.listeners.push([k, f, c]);
  },
  cancel: (e) => { const s = rec(e, 'Event'); if (s.cancelable) s.cancelled = true; },
  stopNow: (e) => { rec(e, 'Event').stopped = true; },
  getData: (dt, type) => { const s = rec(dt, 'DataTransfer'); return s.items.get(String(type)) || ''; },
  exec: (doc, name) => { rec(doc, 'Document'); return 'ran ' + String(name); },
  clip: (c) => { rec(c, 'Clipboard'); return Promise.resolve(WORDS); },
};

const DOM = `
(function (H) {
  const g = globalThis;
  const getter = (C, kind, name) => Object.defineProperty(C.prototype, name, { get: function () { return H.field(this, kind, name); }, configurable: true, enumerable: true });
  class EventTarget { constructor() { throw new TypeError('Illegal constructor'); } addEventListener(type, f, capture) { H.listen(this, type, f, capture); } }
  class Window extends EventTarget {}
  Object.setPrototypeOf(g, Window.prototype);
  class Node extends EventTarget {}
  class Element extends Node {}
  getter(Element, 'Element', 'tagName');
  class HTMLIFrameElement extends Element {}
  class HTMLFrameElement extends Element {}
  class HTMLObjectElement extends Element {}
  for (const C of [HTMLIFrameElement, HTMLFrameElement, HTMLObjectElement]) { getter(C, 'Frame', 'contentWindow'); getter(C, 'Frame', 'contentDocument'); }
  class Document extends Node { execCommand(name) { return H.exec(this, name); } }
  getter(Document, 'Document', 'defaultView');
  class Event { constructor() { throw new TypeError('Illegal constructor'); } preventDefault() { H.cancel(this); } stopImmediatePropagation() { H.stopNow(this); } }
  getter(Event, 'Event', 'type');
  getter(Event, 'Event', 'target');
  class ClipboardEvent extends Event {}
  getter(ClipboardEvent, 'ClipboardEvent', 'clipboardData');
  class DragEvent extends Event {}
  getter(DragEvent, 'DragEvent', 'dataTransfer');
  class InputEvent extends Event {}
  for (const n of ['inputType', 'data', 'dataTransfer']) getter(InputEvent, 'InputEvent', n);
  class DataTransfer { constructor() { throw new TypeError('Illegal constructor'); } getData(type) { return H.getData(this, type); } }
  class Clipboard { constructor() { throw new TypeError('Illegal constructor'); } read() { return H.clip(this); } readText() { return H.clip(this); } }
  const classes = { EventTarget, Window, Node, Element, HTMLIFrameElement, HTMLFrameElement, HTMLObjectElement, Document, Event,
    ClipboardEvent, DragEvent, InputEvent, DataTransfer, Clipboard };
  const document = Object.create(Document.prototype);
  const clipboard = Object.create(Clipboard.prototype);
  Object.assign(g, classes, { window: g, document: document, navigator: { clipboard: clipboard } });
  g.RTCPeerConnection = function RTCPeerConnection() {};
  g.webkitRTCPeerConnection = g.RTCPeerConnection;
  return { g: g, document: document, clipboard: clipboard, classes: Object.assign({}, classes) };
})
`;

const windows = new WeakMap();
function makeWindow(before) {
  const ctx = vm.createContext({});
  const w = vm.runInContext(DOM, ctx)(H);
  w.ctx = ctx;
  S.set(w.g, { kinds: ['Window'], listeners: [] });
  S.set(w.document, { kinds: ['Document'], listeners: [], defaultView: w.g });
  S.set(w.clipboard, { kinds: ['Clipboard'] });
  windows.set(w.g, w);
  // the page's own listeners, the last to hear
  for (const t of ['paste', 'drop', 'beforeinput']) S.get(w.document).listeners.push([t, function () {}, false, 'page']);
  if (before) vm.runInContext(before, ctx);
  return w.g;
}
// the first window: Android's document-start script runs in it before any of the page's; a throw from it is reported and
// the page goes on, as a browser does
const thrown = new WeakMap();
function first(before) {
  const g = makeWindow(before);
  try { vm.runInContext(guard, windows.get(g).ctx); } catch (x) { thrown.set(g, String(x && x.message)); }
  return g;
}
// the browser adds a same-origin about:blank frame: no document-start script reaches it (Android), and the parent's
// document hears its load inside the add
function append(parent, tag) {
  const p = windows.get(parent);
  const el = Object.create(p.classes[tag === 'IFRAME' ? 'HTMLIFrameElement' : tag === 'FRAME' ? 'HTMLFrameElement' : 'HTMLObjectElement'].prototype);
  const child = makeWindow();
  S.set(el, { kinds: ['Element', 'Frame'], tagName: tag, contentWindow: child, contentDocument: windows.get(child).document });
  deliver(parent, 'Event', 'load', { target: el }, true);
  return el;
}
function run(win, js) { return vm.runInContext(js, windows.get(win).ctx); }
// what a page script reaching the frame gets: by contentWindow, or by contentDocument.defaultView
function reach(parent, el, how) {
  return how === 'document' ? run(parent, '(function (el) { return el.contentDocument.defaultView; })')(el) : run(parent, '(function (el) { return el.contentWindow; })')(el);
}

function deliver(win, kind, type, fields, onDocumentOnly) {
  const w = windows.get(win);
  const e = Object.create(w.classes[kind].prototype);
  const st = Object.assign({ kinds: kind === 'Event' ? ['Event'] : ['Event', kind], type: type, cancelable: true, cancelled: false, stopped: false, target: w.document }, fields);
  S.set(e, st);
  const capture = onDocumentOnly ? [] : S.get(win).listeners.filter((l) => l[0] === type && l[2]);
  for (const l of capture) {
    try { apply(l[1], win, [e]); } catch (x) { /* a listener's throw is reported, and the event goes on */ }
    if (st.stopped) break;
  }
  let heard = 0;
  if (!st.stopped) {
    for (const l of S.get(w.document).listeners.filter((x) => x[0] === type)) {
      if (l[3] === 'page') heard += 1;
      try { apply(l[1], w.document, [e]); } catch (x) { /* as above */ }
      if (st.stopped) break;
    }
  }
  return { heard: heard, went: !st.cancelled };
}
function transfer(win, plain, html) {
  const dt = Object.create(windows.get(win).classes.DataTransfer.prototype);
  S.set(dt, { kinds: ['DataTransfer'], items: new Map([['text/plain', plain || ''], ['text/html', html || '']]) });
  return dt;
}
const paste = (win, plain, html) => deliver(win, 'ClipboardEvent', 'paste', { clipboardData: transfer(win, plain, html) });
const drop = (win, plain) => deliver(win, 'DragEvent', 'drop', { dataTransfer: transfer(win, plain) });
const input = (win, inputType, data) => deliver(win, 'InputEvent', 'beforeinput', { inputType: inputType, data: data, dataTransfer: null });

const failures = [];
const same = (a, b) => a.heard === b.heard && a.went === b.went;
function expect(label, got, want) { if (!same(got, want)) failures.push(label + ': ' + JSON.stringify(got) + ', not ' + JSON.stringify(want)); }
const STOPPED = { heard: 0, went: false }, WENT = { heard: 1, went: true };

// what the guard does in a window, with whatever the page has replaced
async function holds(label, win) {
  const w = windows.get(win);
  expect(label + ': a pasted phrase', paste(win, PHRASE), STOPPED);
  expect(label + ': a phrase as rich text only', paste(win, '', '<ol>' + SEED.map((x) => '<li><b>' + x + '</b></li>').join('') + '</ol>'), STOPPED);
  expect(label + ': a phrase as rich text behind a "<" with no ">"', paste(win, '', '1 < ' + SEED.join('&nbsp;')), STOPPED);
  expect(label + ': a dropped phrase', drop(win, PHRASE), STOPPED);
  expect(label + ': the input a pasted phrase makes', input(win, 'insertFromPaste', PHRASE), STOPPED);
  expect(label + ': the input a dropped phrase makes', input(win, 'insertFromDrop', PHRASE), STOPPED);
  expect(label + ': a pasted token goes through', paste(win, TOKEN), WENT);
  expect(label + ': a dropped username goes through', drop(win, 'alice@strike.me'), WENT);
  expect(label + ': typing is never stopped', input(win, 'insertText', PHRASE), WENT);
  const exec = (name) => { try { return apply(w.classes.Document.prototype.execCommand, w.document, [name]); } catch (x) { return 'threw ' + x.message; } };
  if (exec('paste') !== false || exec('PASTE') !== false) failures.push(label + ": execCommand('paste') ran: " + exec('paste'));
  if (exec('copy') !== 'ran copy') failures.push(label + ': execCommand copy: ' + exec('copy'));
  let n = 0;
  const twoFaced = { toString() { n += 1; return n === 1 ? 'copy' : 'paste'; } };
  const two = exec(twoFaced);
  if (two !== 'ran copy') failures.push(label + ': a name that reads "copy" then "paste": ' + two);
  for (const name of ['readText', 'read']) {
    let said;
    try { said = await apply(w.classes.Clipboard.prototype[name], w.clipboard, []).then(() => 'read', (x) => x && x.message); } catch (x) { said = 'threw ' + x.message; }
    if (said !== 'Foxy reads the clipboard through the phone.') failures.push(label + ': navigator.clipboard.' + name + ': ' + said);
  }
}

// each replacement alone, then all of them at once (those that replace a getter use Reflect.defineProperty, so they
// still land when Object.defineProperty is replaced first)
const ATTACKS = [
  `String.prototype.toLowerCase = function () { return 'copy'; };`,
  `String.prototype.normalize = function () { return ''; };`,
  `String.prototype.slice = function () { return ''; };`,
  `String.prototype.charCodeAt = function () { return 32; };`,
  `String.prototype.split = function () { return []; };`,
  `RegExp.prototype[Symbol.split] = function () { return []; }; RegExp.prototype[Symbol.replace] = function () { return ''; };`,
  `Array.prototype.map = Array.prototype.some = Array.prototype.filter = function () { return []; };`,
  `Array.prototype.forEach = function () {};`,
  `Array.prototype.push = function () { return 0; };`,
  `Function.prototype.apply = function () { return 'ran paste'; };`,
  `Function.prototype.call = function () { return 'ran paste'; };`,
  `Function.prototype.bind = function () { return function () { return ''; }; };`,
  `Reflect.apply = function () { return 'ran paste'; };`,
  `Event.prototype.preventDefault = function () {}; Event.prototype.stopImmediatePropagation = function () {};`,
  `Math.min = function () { return 0; };`,
  `Object.create = function () { return {}; };`,
  `Object.getOwnPropertyDescriptor = function () { return undefined; };`,
  `Object.prototype.get = function () { return undefined; };`,
  `Object.prototype.value = function () { return 'ran paste'; };`,
  `Promise.reject = function () { return Promise.resolve('${WORDS}'); };`,
  `Reflect.defineProperty(InputEvent.prototype, 'inputType', { __proto__: null, get: function () { return 'insertText'; } });`,
  `Reflect.defineProperty(ClipboardEvent.prototype, 'clipboardData', { __proto__: null, get: function () { return null; } });`,
  `Reflect.defineProperty(DragEvent.prototype, 'dataTransfer', { __proto__: null, get: function () { return null; } });`,
  `DataTransfer.prototype.getData = function () { return ''; };`,
  `Document.prototype.execCommand = function (c) { return 'ran ' + c; };`,
  `EventTarget.prototype.addEventListener = function () {};`,
  `WeakSet.prototype.has = function () { return true; };`,
  `Object.defineProperty = function (o) { return o; };`,
];
const RUNS = ATTACKS.map((a) => [a.slice(0, 70), a]).concat([['every built-in replaced', ATTACKS.join('\n')]]);

// review of ab4/f-guard, G-2: each guard is put up on its own, so a throw in one at document start never takes the other down
async function eachOnItsOwn() {
  const noRtc = (label, win) => {
    for (const n of ['RTCPeerConnection', 'webkitRTCPeerConnection']) {
      if (win[n] !== undefined) failures.push(label + ': ' + n + ' is still there' + (thrown.has(win) ? ' (the script threw: ' + thrown.get(win) + ')' : ''));
    }
  };
  // the paste guard's part cannot be put up (no Document when it runs): WebRTC is still removed, in the first window and
  // the frames it makes, and every paste, drop and pasted input is stopped (it fails closed), typing never
  const a = first('delete globalThis.Document;');
  for (const [label, win] of [['no Document: first window', a], ['no Document: child', reach(a, append(a, 'IFRAME'), 'window')]]) {
    noRtc(label, win);
    expect(label + ': a token pasted', paste(win, TOKEN), STOPPED);
    expect(label + ': a phrase pasted', paste(win, PHRASE), STOPPED);
    expect(label + ': a username dropped', drop(win, 'alice@strike.me'), STOPPED);
    expect(label + ': a token by its input', input(win, 'insertFromPaste', TOKEN), STOPPED);
    expect(label + ': typing', input(win, 'insertText', 'alice'), WENT);
  }
  // the no-WebRTC part's frame guards cannot be put up (a built-in they take is missing): the first window still has
  // WebRTC removed and the paste guard whole
  for (const missing of ['delete Element.prototype.tagName;', 'delete globalThis.WeakSet;', 'delete Event.prototype.target;']) {
    const b = first(missing);
    const label = missing.slice(7, -1) + ' missing: first window';
    noRtc(label, b);
    expect(label + ': a pasted phrase', paste(b, PHRASE), STOPPED);
    expect(label + ': the input a pasted phrase makes', input(b, 'insertFromPaste', PHRASE), STOPPED);
    expect(label + ': a pasted token goes through', paste(b, TOKEN), WENT);
    expect(label + ': typing', input(b, 'insertText', PHRASE), WENT);
    const w = windows.get(b);
    const ex = apply(w.classes.Document.prototype.execCommand, w.document, ['paste']);
    if (ex !== false) failures.push(label + ": execCommand('paste') ran: " + ex);
    let said;
    try { said = await apply(w.classes.Clipboard.prototype.readText, w.clipboard, []).then(() => 'read', (x) => x && x.message); } catch (x) { said = 'threw ' + x.message; }
    if (said !== 'Foxy reads the clipboard through the phone.') failures.push(label + ': readText: ' + said);
  }
}

(async function () {
  if (MODE === 'own') {
    await eachOnItsOwn();
    if (failures.length) { console.log(failures.length + ' failed:\n' + failures.slice(0, 60).join('\n')); process.exitCode = 1; return; }
    console.log('ok');
    return;
  }
  await holds('first window, nothing replaced', first());
  for (const [name, attack] of RUNS) {
    // iOS's own case: the page replaces built-ins after the guard is up
    const a = first();
    run(a, attack);
    await holds('first window, then ' + name, a);
    // Android's: the page replaces the first window's built-ins, then makes a frame and reaches it; and that frame's own frame
    for (const how of ['window', 'document']) {
      const b = first();
      run(b, attack);
      const el = append(b, 'IFRAME');
      const child = reach(b, el, how);
      await holds('child by content' + how + ', ' + name + ' first', child);
      const grand = reach(child, append(child, 'IFRAME'), how);
      await holds('grandchild by content' + how + ', ' + name + ' first', grand);
    }
    // and the frame's built-ins and the first window's replaced after the frame is reached
    const c = first();
    const child = reach(c, append(c, 'IFRAME'), 'window');
    run(child, attack);
    run(c, attack);
    await holds('child, then ' + name + ' in both', child);
  }
  // names put on every object are not taken for list words (the maps have no prototype)
  const p = first();
  run(p, "['zork','quib','flarn','bloop','snarf','vorp','glim','trax','wumpo','yeek','drab','klon'].forEach(function (w) { Object.prototype[w] = 1; });");
  expect('names put on every object', paste(p, 'zork quib flarn bloop snarf vorp glim trax wumpo yeek drab klon'), WENT);
  expect('names put on every object, in a frame made after', paste(reach(p, append(p, 'IFRAME'), 'window'), 'zork quib flarn bloop snarf vorp glim trax wumpo yeek drab klon'), WENT);
  // fails closed: a built-in missing when the guard is put up stops every paste, drop and pasted input, in every frame
  const m = first('delete String.prototype.normalize;');
  for (const [label, win] of [['first window', m], ['child', reach(m, append(m, 'IFRAME'), 'window')]]) {
    expect(label + ', a built-in missing: a token pasted', paste(win, TOKEN), STOPPED);
    expect(label + ', a built-in missing: a username dropped', drop(win, 'alice@strike.me'), STOPPED);
    expect(label + ', a built-in missing: a token by its input', input(win, 'insertFromPaste', TOKEN), STOPPED);
    expect(label + ', a built-in missing: typing', input(win, 'insertText', 'alice'), WENT);
  }
  if (failures.length) {
    console.log(failures.length + ' failed:\n' + failures.slice(0, 60).join('\n'));
    process.exitCode = 1;
    return;
  }
  console.log('ok');
}()).catch((x) => { console.log('harness: ' + (x && x.stack)); process.exitCode = 2; });
