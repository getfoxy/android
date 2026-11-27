'use strict';
/* paste-guard.test.js — the page's paste guard (app web/PagePasteGuard.kt, iOS PagePasteGuard.swift at 36b8a82b), run in a
 * page as WebHost installs it (before any of the page's script): a paste, a drop or the input they make whose text looks
 * like a recovery phrase written down (SeedPhraseShape's rule, the same cases as SeedPhraseShapeTest) is stopped before the
 * page's own listener hears it; anything else goes through; without the pinned list every paste is stopped. The script is
 * read from the Kotlin source and filled in as PagePasteGuard.script fills it. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const ROOT = path.join(__dirname, '..', '..');
const KT = fs.readFileSync(path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/web/PagePasteGuard.kt'), 'utf8');
const SCRIPTS = fs.readFileSync(path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/web/Scripts.kt'), 'utf8');
const SHAPE = fs.readFileSync(path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/bridge/SeedPhraseShape.kt'), 'utf8');
const LIST = fs.readFileSync(path.join(ROOT, 'app/src/main/assets/bip39-english.txt'), 'utf8').split('\n').map((w) => w.trim()).filter(Boolean);

/* Kotlin's trimIndent: the first and last blank lines dropped, the least indent taken off every line. */
function trimIndent(s) {
  const lines = s.split('\n');
  if (lines.length && !lines[0].trim()) lines.shift();
  if (lines.length && !lines[lines.length - 1].trim()) lines.pop();
  const least = Math.min(...lines.filter((l) => l.trim()).map((l) => l.match(/^ */)[0].length));
  return lines.map((l) => l.slice(least)).join('\n');
}
function raw(src, name) {
  const open = name + ' = """', a = src.indexOf(open), b = src.indexOf('""".trimIndent()', a);
  assert.ok(a > 0 && b > a, name + ' is in its file');
  return trimIndent(src.slice(a + open.length, b));
}
const constant = (src, name) => JSON.parse(src.match(new RegExp('const val ' + name + ' = ("(?:[^"\\\\]|\\\\.)*")'))[1]);
const num = (name) => SHAPE.match(new RegExp('const val ' + name + ' = (\\d+)'))[1];

/* PagePasteGuard.script, as the Kotlin makes it: the frame guards (Scripts.frameGuards) carrying iOS's script, run for
 * each window with its own `window` and `Document`, and the values put in. */
function script(list) {
  const perWindow = constant(KT, 'WRAP_OPEN') + raw(KT, 'internal val TEMPLATE') + constant(KT, 'WRAP_CLOSE');
  return raw(SCRIPTS, 'private val FRAME_GUARDS').replace('@ALSO@', perWindow)
    .replace('@LIST@', JSON.stringify(list.length === 2048 ? list : []))
    .replace('@FEWEST@', num('FEWEST')).replace('@EXACT@', num('FEWEST_EXACT')).replace('@WINDOW@', num('WINDOW'))
    .replace('@OFF@', num('longestOff'));
}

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

function page(list, js) {
  const dom = new JSDOM("<!doctype html><html><body><input id='f'></body></html>", { runScripts: 'outside-only', url: 'https://appassets.androidplatform.net/' });
  dom.window.eval(js === undefined ? script(list) : js);
  return at(dom.window.document);
}

/* A same-origin about:blank frame a page script makes, reached as the script reaches it. */
function child(win, how) {
  const f = win.document.createElement('iframe');
  win.document.body.appendChild(f);
  return how === 'document' ? f.contentDocument.defaultView : f.contentWindow;
}

const seed = 'legal winner thank year wave sausage worth useful legal winner thank yellow'.split(' ');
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
  const before = page(LIST, raw(KT, 'internal val TEMPLATE').replace('@LIST@', JSON.stringify(LIST)).replace('@FEWEST@', num('FEWEST'))
    .replace('@EXACT@', num('FEWEST_EXACT')).replace('@WINDOW@', num('WINDOW')).replace('@OFF@', num('longestOff')));
  assert.deepEqual(before.paste(phrases[0]), { heard: 0, went: false }, 'the first window was guarded');
  assert.deepEqual(at(child(before.w, 'window').document).paste(phrases[0]), { heard: 1, went: true }, 'and its frame was not');
});

test('a part of ten letters or more is not taken apart letter by letter (iOS c8c8faf1, review of ab4/host, M1)', () => {
  const big = Array.from({ length: 10 }, (_, i) => 'zq' + String.fromCharCode(98 + i) + 'x'.repeat(20000)).join(' ');
  const p = page(LIST);
  const t0 = Date.now(); const r = p.paste(big); const ms = Date.now() - t0;
  assert.ok(r.heard === 1 && r.went && ms < 1500, 'ten "words" of 20,000 letters reach the page at once: ' + ms + ' ms');
  assert.equal(num('longestOff'), String(Math.max(...LIST.map((x) => x.length)) + 1), 'the longest part tried is the longest list word and one letter');
});
