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

function script(list) {
  const a = KT.indexOf('internal val TEMPLATE = """'), b = KT.indexOf('""".trimIndent()', a);
  assert.ok(a > 0 && b > a, 'PagePasteGuard.kt has its template');
  const num = (name) => SHAPE.match(new RegExp('const val ' + name + ' = (\\d+)'))[1];
  return trimIndent(KT.slice(a + 'internal val TEMPLATE = """'.length, b))
    .replace('@LIST@', JSON.stringify(list.length === 2048 ? list : []))
    .replace('@FEWEST@', num('FEWEST')).replace('@EXACT@', num('FEWEST_EXACT')).replace('@WINDOW@', num('WINDOW'));
}

function page(list) {
  const dom = new JSDOM("<!doctype html><html><body><input id='f'></body></html>", { runScripts: 'outside-only', url: 'https://appassets.androidplatform.net/' });
  const w = dom.window;
  w.eval(script(list));
  const heard = [];
  // the page's own listeners, added after the guard as the page's scripts are
  for (const type of ['paste', 'drop', 'beforeinput']) w.document.addEventListener(type, () => heard.push(type));
  const transfer = (plain, html) => ({ getData: (t) => (t === 'text/plain' ? plain : t === 'text/html' ? (html || '') : '') });
  const fire = (type, props) => {
    const e = new w.Event(type, { bubbles: true, cancelable: true });
    for (const [k, v] of Object.entries(props)) Object.defineProperty(e, k, { value: v });
    const before = heard.length;
    const went = w.document.getElementById('f').dispatchEvent(e);
    return { heard: heard.length - before, went };
  };
  return {
    w,
    paste: (text, html) => fire('paste', { clipboardData: transfer(text, html) }),
    drop: (text) => fire('drop', { dataTransfer: transfer(text) }),
    input: (text) => fire('beforeinput', { inputType: 'insertFromPaste', data: text, dataTransfer: null }),
    typed: (text) => fire('beforeinput', { inputType: 'insertText', data: text, dataTransfer: null }),
  };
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
