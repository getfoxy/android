'use strict';
/* paste-guard.test.js — the page's paste guard (app web/PagePasteGuard.kt, iOS PagePasteGuard.swift at 36b8a82b, and at
 * 34355f0e and dee69b50 for B4-H15), run in a page as WebHost installs it (before any of the page's script): a paste, a drop
 * or the input they make whose text looks like a recovery phrase written down (SeedPhraseShape's rule, the same cases as
 * SeedPhraseShapeTest) is stopped before the page's own listener hears it; anything else goes through; without the pinned
 * list every paste is stopped; a page script that replaces the built-ins the guard uses, before or after it makes a frame,
 * turns none of it off. The script is read from the Kotlin source and filled in as PagePasteGuard.script fills it. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { JSDOM } = require('jsdom');

const { KT, LIST, raw, num, SPLIT_PAIRS, FORMAT_PAIRS, spelled, filled, script, seed, HIDDEN, STILL_FINE } = require('../lib/paste-guard');

/* What a person's paste, drop or keyboard does at a field of document `doc`, and what the page's own listener there heard. */
function at(doc) {
  const win = doc.defaultView;
  const heard = [];
  // the page's own listeners, added after the guard as the page's scripts are
  for (const type of ['paste', 'drop', 'beforeinput']) doc.addEventListener(type, () => heard.push(type));
  let field = doc.getElementById('f');
  if (!field) { field = doc.createElement('input'); field.id = 'f'; doc.body.appendChild(field); }
  const transfer = (plain, html) => ({ getData: (t) => (t === 'text/plain' ? plain : t === 'text/html' ? (html || '') : '') });
  const fire = (type, props) => {
    const e = new win.Event(type, { bubbles: true, cancelable: true });
    for (const [k, v] of Object.entries(props)) Object.defineProperty(e, k, { value: v });
    const before = heard.length;
    const went = field.dispatchEvent(e);
    return { heard: heard.length - before, went };
  };
  return {
    w: win,
    paste: (text, html) => fire('paste', { clipboardData: transfer(text, html) }),
    drop: (text) => fire('drop', { dataTransfer: transfer(text) }),
    input: (text) => fire('beforeinput', { inputType: 'insertFromPaste', data: text, dataTransfer: null }),
    typed: (text) => fire('beforeinput', { inputType: 'insertText', data: text, dataTransfer: null }),
  };
}

/* `before`: a script run in the page before the guard (what the WebView offers, or a built-in already missing). */
function page(list, js, before) {
  const dom = new JSDOM("<!doctype html><html><body><input id='f'></body></html>", { runScripts: 'outside-only', url: 'https://appassets.androidplatform.net/' });
  if (before) dom.window.eval(before);
  dom.window.eval(js === undefined ? script(list) : js);
  return at(dom.window.document);
}
/* What WebKit and Chromium offer a secure page, which jsdom lacks: a Clipboard with read and readText, and execCommand
 * (iOS tests/paste-prompt.js `pageWith`). */
const OFFERED = 'window.Clipboard = function Clipboard() {}; Clipboard.prototype.readText = function () { return Promise.resolve("abandon ability able about above absent absorb abstract absurd abuse access accident"); };'
  + 'Clipboard.prototype.read = Clipboard.prototype.readText; Object.defineProperty(navigator, "clipboard", { value: new Clipboard() });'
  + 'Document.prototype.execCommand = function (c) { return "ran " + c; };';

/* A same-origin about:blank frame a page script makes, reached as the script reaches it. */
function child(win, how) {
  const f = win.document.createElement('iframe');
  win.document.body.appendChild(f);
  return how === 'document' ? f.contentDocument.defaultView : f.contentWindow;
}

const phrases = [
  seed.join(' '),
  seed.slice(1).join(' '),
  seed.map((x) => x.slice(0, 4)).join(' '),
  seed.slice(0, 6).join(' ') + ' and then ' + seed.slice(6).join(' '),
  seed.map((x, i) => 'Word ' + (i + 1) + ': ' + x).join('\n'),
  [0, 1, 2, 3, 4, 5].map((i) => (i + 1) + '. ' + seed[i] + '    ' + (i + 7) + '. ' + seed[i + 6]).join('\n'),
];
const fine = [
  'cashuBo2FteCJodHRwczovL3Rlc3RudXQuY2FzaHUuc3BhY2VhdWNzYXRhdIGiYWlIAJofKTJT5B5hcIOkYWEQYXN4QDEzYjM',
  'lnbc10u1pjzq2jhpp5r2fz5w0kx6gl9x3dj8zqvm4f6mq0g2y0q2e8yq8a0s6rd9zv9lqsdqqcqzzsxqyz5vqsp5',
  'Remember to call mom about the trip, then water the garden, feed the cat, and check the mail before the bank closes.',
  'Coffee with Ana at 3',
  seed.slice(0, 9).join(' '),
];

test('the guard is the pinned list and the rule\'s numbers, filled in', () => {
  assert.equal(LIST.length, 2048);
  const s = script(LIST);
  assert.ok(!s.includes('@'), 'every value put in');
  assert.ok(s.startsWith('(function () {') && s.endsWith('}());'));
});

test('a phrase pasted, dropped or put in by a paste is stopped before the page hears it; anything else goes through', () => {
  const p = page(LIST);
  for (const t of phrases) {
    assert.deepEqual(p.paste(t), { heard: 0, went: false }, 'pasted: ' + t);
    assert.deepEqual(p.drop(t), { heard: 0, went: false }, 'dropped: ' + t);
    assert.deepEqual(p.input(t), { heard: 0, went: false }, 'its input: ' + t);
    assert.deepEqual(p.paste('', '<p>' + t.split(' ').join('</p><p>') + '</p>'), { heard: 0, went: false }, 'as rich text: ' + t);
    // typing is not a paste
    assert.deepEqual(p.typed(t), { heard: 1, went: true });
  }
  for (const t of fine) {
    assert.deepEqual(p.paste(t), { heard: 1, went: true }, 'pasted: ' + t);
    assert.deepEqual(p.drop(t), { heard: 1, went: true }, 'dropped: ' + t);
    assert.deepEqual(p.input(t), { heard: 1, went: true }, 'its input: ' + t);
  }
});

test('without the pinned list every paste is stopped, and the page cannot read the clipboard itself', () => {
  const p = page([]);
  assert.deepEqual(p.paste('cashuBo2Ftx'), { heard: 0, went: false });
  assert.deepEqual(p.paste(''), { heard: 0, went: false }, 'an empty one too');
  const q = page(LIST);
  if (typeof q.w.document.execCommand === 'function') assert.equal(q.w.document.execCommand('paste'), false);
  const d = Object.getOwnPropertyDescriptor(q.w.Document.prototype, 'execCommand');
  if (d) assert.equal(d.configurable, false, 'execCommand cannot be put back');
});

test('the guard is carried into a same-origin frame a page script makes, and that frame\'s own (review of ab4/host, M2)', () => {
  const p = page(LIST);
  for (const how of ['window', 'document']) {
    const c = child(p.w, how);
    const g = child(c, how);
    for (const [name, w] of [['child', c], ['grandchild', g]]) {
      const q = at(w.document);
      assert.deepEqual(q.paste(phrases[0]), { heard: 0, went: false }, name + ' by contentWindow' + (how === 'document' ? 'contentDocument' : '') + ': a phrase pasted');
      assert.deepEqual(q.input(phrases[1]), { heard: 0, went: false }, name + ': its input');
      assert.deepEqual(q.paste(fine[0]), { heard: 1, went: true }, name + ': a token goes through');
    }
  }
  // as before the fix: iOS's script alone in the first window (Android's injection misses the frame) leaves the frame open
  const before = page(LIST, filled(raw(KT, 'internal val TEMPLATE').replace('@LIST@', JSON.stringify(LIST))));
  assert.deepEqual(before.paste(phrases[0]), { heard: 0, went: false }, 'the first window was guarded');
  assert.deepEqual(at(child(before.w, 'window').document).paste(phrases[0]), { heard: 1, went: true }, 'and its frame was not');
});

/* iOS Build 30 (M17, the keeper 2026-12-02, 6c; review b30/security L3; the Android host review, 543): a Nostr secret key,
 * whole or split by spaces, breaks or zero-width characters, and text too long to look at, are stopped as a phrase is;
 * and execCommand runs only `copy` (iOS, the third review of b30/security-fix2, F2). */
test('a Nostr secret key or text too long to look at is stopped, and execCommand runs only copy (iOS Build 30)', () => {
  const p = page(LIST, undefined, OFFERED);
  const nsec = 'nsec1' + 'qpzry9x8gf2tvdw0s3jn54khce6mua7l'.repeat(2).slice(0, 58);
  for (const t of [nsec, nsec.toUpperCase(), 'my key: ' + nsec + ' keep it', nsec.slice(0, 20) + '\u200b' + nsec.slice(20),
    nsec.slice(0, 30) + '\n' + nsec.slice(30), 'ncryptsec1' + 'q'.repeat(60), 'x'.repeat(Number(num('LONGEST_TEXT')) + 1)]) {
    assert.deepEqual(p.paste(t), { heard: 0, went: false }, 'pasted: ' + t.slice(0, 40));
    assert.deepEqual(p.drop(t), { heard: 0, went: false }, 'dropped: ' + t.slice(0, 40));
    assert.deepEqual(p.paste('', '<b>' + t + '</b>'), { heard: 0, went: false }, 'as rich text: ' + t.slice(0, 40));
  }
  // a sentence that names the prefix, and a key cut far too short, go through
  for (const t of ['an nsec1 key starts so', 'nsec1' + 'q'.repeat(20), 'x'.repeat(1000)]) assert.deepEqual(p.paste(t), { heard: 1, went: true }, t.slice(0, 30));
  assert.equal(p.w.document.execCommand('copy'), 'ran copy', 'the one command the page uses');
  for (const c of ['insertHTML', 'insertText', 'paste', 'delete']) assert.equal(p.w.document.execCommand(c, false, '<iframe>'), false, c);
});

test('a part of ten letters or more is not taken apart letter by letter (iOS c8c8faf1, review of ab4/host, M1)', () => {
  const big = Array.from({ length: 10 }, (_, i) => 'zq' + String.fromCharCode(98 + i) + 'x'.repeat(20000)).join(' ');
  const p = page(LIST);
  const t0 = Date.now(); const r = p.paste(big); const ms = Date.now() - t0;
  assert.ok(r.heard === 1 && r.went && ms < 1500, 'ten "words" of 20,000 letters reach the page at once: ' + ms + ' ms');
  assert.equal(num('longestOff'), String(Math.max(...LIST.map((x) => x.length)) + 1), 'the longest part tried is the longest list word and one letter');
});

/* iOS B4-H15 (34355f0e, iOS tests/paste-prompt.js): the built-ins the guard uses are its own from install, so a script that
 * replaces them later (string, array, regular expression, call and event methods, the event's own getters) turns none of
 * it off. */
const REPLACED = 'String.prototype.toLowerCase = function () { return "copy"; }; String.prototype.normalize = function () { return ""; };'
  + 'String.prototype.split = function () { return []; }; RegExp.prototype[Symbol.split] = function () { return []; };'
  + 'RegExp.prototype[Symbol.replace] = function () { return ""; }; Array.prototype.map = Array.prototype.some = Array.prototype.filter = function () { return []; };'
  + 'Function.prototype.apply = function () { return "ran paste"; }; Reflect.apply = function () { return "ran paste"; };'
  + 'Event.prototype.preventDefault = function () {}; Event.prototype.stopImmediatePropagation = function () {}; Math.min = function () { return 0; };'
  + 'Object.defineProperty(InputEvent.prototype, "inputType", { get: function () { return "insertText"; } });';
const NONWORDS = ['zork', 'quib', 'flarn', 'bloop', 'snarf', 'vorp', 'glim', 'trax', 'wumpo', 'yeek', 'drab', 'klon'];

test('the built-ins the guard uses are its own from install: replacing them afterwards turns nothing off (iOS B4-H15)', async () => {
  const p = page(LIST, undefined, OFFERED);
  p.w.eval(REPLACED);
  assert.equal(p.w.document.execCommand('paste'), false, "execCommand('paste') still does nothing with the built-ins replaced");
  assert.equal(p.w.document.execCommand('PASTE'), false);
  let n = 0;
  const twoFaced = { toString() { n += 1; return n === 1 ? 'copy' : 'paste'; } };
  assert.equal(p.w.document.execCommand(twoFaced), 'ran copy', 'a name that turns into "paste" on its second reading runs as the "copy" it first was');
  assert.deepEqual(p.paste(phrases[0]), { heard: 0, went: false }, 'a pasted phrase is still stopped');
  const field = p.w.document.getElementById('f');
  let heard = 0;
  p.w.document.addEventListener('beforeinput', () => { heard += 1; });
  const ie = new p.w.InputEvent('beforeinput', { bubbles: true, cancelable: true, inputType: 'insertFromPaste', data: phrases[0] });
  assert.equal(field.dispatchEvent(ie), false, 'the input a pasted phrase makes is still stopped with its inputType getter replaced');
  assert.equal(heard, 0);
  const said = await p.w.navigator.clipboard.readText().then(() => 'read', (e) => e.message);
  assert.equal(said, 'Foxy reads the clipboard through the phone.', 'the clipboard read still refuses');
  const q = page(LIST);
  q.w.eval(JSON.stringify(NONWORDS) + '.forEach(function (w) { Object.prototype[w] = 1; });');
  assert.deepEqual(q.paste(NONWORDS.join(' ')), { heard: 1, went: true }, 'names added to every object afterwards are not taken for list words (the maps have no prototype)');
});

test('a phrase as rich text behind a "<" with no ">" is stopped (review of 34355f0e)', () => {
  const p = page(LIST);
  assert.deepEqual(p.paste('', '1 < ' + seed.join('&nbsp;')), { heard: 0, went: false });
  assert.deepEqual(p.paste('', '<b>1 < 2</b> ' + fine[2]), { heard: 1, went: true }, 'and a note with a lone "<" still goes through');
});

test('a phrase in rich text whose letters are numbered entities with no ";" is read as HTML reads it, and stopped (outside audit #3, M11)', () => {
  const p = page(LIST);
  const noSemi = seed.map((x) => '&#' + x.charCodeAt(0) + x.slice(1)).join(' ');
  assert.deepEqual(p.paste('', noSemi), { heard: 0, went: false }, 'decimal');
  assert.deepEqual(p.paste('', seed.map((x) => '&#x' + x.charCodeAt(0).toString(16) + '<b></b>' + x.slice(1)).join(' ')), { heard: 0, went: false }, 'hex, ended by a tag');
  assert.deepEqual(p.paste('', '<b>&#97b</b> ' + fine[2]), { heard: 1, went: true }, 'and a note with one still goes through');
});

test('fails closed: a built-in missing at install stops every paste, drop and pasted input, in a frame too (review of 34355f0e)', () => {
  const p = page(LIST, undefined, 'delete String.prototype.normalize;');
  for (const [name, q] of [['first window', p], ['its frame', at(child(p.w, 'window').document)]]) {
    assert.deepEqual(q.paste('alice@strike.me'), { heard: 0, went: false }, name + ': a paste');
    assert.deepEqual(q.drop('alice@strike.me'), { heard: 0, went: false }, name + ': a drop');
    assert.deepEqual(q.input('alice@strike.me'), { heard: 0, went: false }, name + ': a pasted input');
    assert.deepEqual(q.typed('alice'), { heard: 1, went: true }, name + ': and typing still is not');
  }
});

/* Android (review of ab4/host M3 with M2): the frame guards reach a child frame after the page's scripts have run, so the
 * child's guard must not take its built-ins then. Each replacement alone, then all, in the first window before the page
 * makes the frame. */
const FIRST = [
  'Event.prototype.preventDefault = function () {}; Event.prototype.stopImmediatePropagation = function () {};',
  'String.prototype.normalize = function () { return ""; };',
  'String.prototype.toLowerCase = function () { return "copy"; };',
  'String.prototype.slice = function () { return ""; };',
  'String.prototype.charCodeAt = function () { return 32; };',
  'Array.prototype.forEach = function () {};',
  'Array.prototype.push = function () { return 0; };',
  'Function.prototype.bind = function () { return function () { return ""; }; };',
  'Function.prototype.call = function () { return ""; };',
  'Reflect.apply = function () { return ""; };',
  'Math.min = function () { return 0; };',
  'Object.create = function () { return {}; };',
  'Object.getOwnPropertyDescriptor = function () { return undefined; };',
  'Object.prototype.get = function () { return undefined; };',
  'Object.defineProperty = function (o) { return o; };',
];

test('a frame the page makes after replacing the first window\'s built-ins has the guard whole, and so does its own frame (review of ab4/host, M3)', () => {
  for (const attack of FIRST.concat([FIRST.join('\n')])) {
    for (const how of ['window', 'document']) {
      const p = page(LIST, undefined, OFFERED);
      p.w.eval(attack);
      const c = child(p.w, how);
      const g = child(c, how);
      for (const [name, w] of [['child', c], ['grandchild', g]]) {
        const label = name + ' by content' + how + ' after ' + attack.slice(0, 60);
        const q = at(w.document);
        assert.deepEqual(q.paste(phrases[0]), { heard: 0, went: false }, label + ': a pasted phrase');
        assert.deepEqual(q.paste('', '<p>' + seed.join('</p><p>') + '</p>'), { heard: 0, went: false }, label + ': as rich text');
        assert.deepEqual(q.drop(phrases[4]), { heard: 0, went: false }, label + ': a dropped phrase');
        assert.deepEqual(q.input(phrases[1]), { heard: 0, went: false }, label + ': its input');
        assert.deepEqual(q.paste(fine[0]), { heard: 1, went: true }, label + ': a token goes through');
        assert.deepEqual(q.typed(phrases[0]), { heard: 1, went: true }, label + ': typing is not a paste');
        assert.equal(w.document.execCommand('paste'), false, label + ": execCommand('paste')");
        assert.equal(w.document.execCommand('copy'), 'ran copy', label + ': execCommand copy runs');
      }
    }
  }
});

test('a frame\'s guard holds when its built-ins and the first window\'s are replaced after it is reached', () => {
  const p = page(LIST, undefined, OFFERED);
  const c = child(p.w, 'window');
  const q = at(c.document);
  c.eval(REPLACED);
  p.w.eval(REPLACED);
  assert.deepEqual(q.paste(phrases[0]), { heard: 0, went: false }, 'a pasted phrase');
  assert.deepEqual(q.input(phrases[1]), { heard: 0, went: false }, 'its input');
  assert.deepEqual(q.paste(fine[0]), { heard: 1, went: true }, 'a token goes through');
  assert.equal(c.document.execCommand('paste'), false);
  const d = Object.getOwnPropertyDescriptor(c.Document.prototype, 'execCommand');
  assert.equal(d && d.configurable, false, "the frame's execCommand cannot be put back");
});

/* iOS Build 32's outside-review fixes to the guard (iOS tests/paste-prompt.js at 9c904b80; PagePasteGuard.swift M8, M12, L8,
 * LOW-1): format characters and the other invisible ones inside the words or a key, a label word with a number before each
 * word, a key in look-alike letters, and rich text written to hide a phrase or a key (words split across tags, letters as
 * entities, comments and quoted attributes with '>' in them) are stopped; what a person really pastes still goes through.
 * Fails first on the template at 3bb1869 (iOS's text at ab276d8b): 38 of the 43 hidden cases got through (none of the fine ones was stopped). */
const pasteOf = (p, [type, text]) => (type === 'text/html' ? p.paste('', text) : p.paste(text));

test('iOS Build 32 (M8, M12, L8, LOW-1): invisible characters, numbered labels, look-alike letters and rich-text tricks do not hide a phrase or a key', () => {
  for (const [what, item] of Object.entries(HIDDEN)) {
    assert.deepEqual(pasteOf(page(LIST), item), { heard: 0, went: false }, 'stopped: ' + what);
  }
  for (const [what, item] of Object.entries(STILL_FINE)) {
    assert.deepEqual(pasteOf(page(LIST), item), { heard: 1, went: true }, 'goes through: ' + what);
  }
  // the same in a frame the page makes, which the frame guards reach
  const q = at(child(page(LIST).w, 'window').document);
  assert.deepEqual(pasteOf(q, HIDDEN['a phrase in rich text only, <!-- a>b --> in every word']), { heard: 0, went: false }, 'in a frame');
  assert.deepEqual(pasteOf(q, STILL_FINE['a fullwidth Lightning address']), { heard: 1, went: true }, 'in a frame, a fine one');
});

test('the guard is handed both lists as ranges, sorted and apart, and the script stays small (iOS review of b32/ext2-native)', () => {
  const apart = (ps) => ps.every(([x, y], i) => x <= y && (i === 0 || x > ps[i - 1][1] + 1));
  assert.ok(apart(SPLIT_PAIRS) && apart(FORMAT_PAIRS));
  assert.equal(spelled(SPLIT_PAIRS).length, 4261);
  assert.equal(spelled(FORMAT_PAIRS).length, 4236);
  assert.ok(spelled(FORMAT_PAIRS).every((c) => spelled(SPLIT_PAIRS).includes(c)));
  assert.ok(FORMAT_PAIRS.length < 40 && SPLIT_PAIRS.length < 45);
  const bytes = Buffer.byteLength(script(LIST), 'utf8');
  assert.ok(bytes < 60000, 'the installed script (with the frame guards) is ' + bytes + ' bytes');
});
