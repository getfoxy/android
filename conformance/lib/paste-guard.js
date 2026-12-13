'use strict';
/* paste-guard.js — the page's paste guard as the app installs it (app web/PagePasteGuard.kt `script`: the frame guards of
 * Scripts.kt carrying iOS's PagePasteGuard.swift text, filled in as PagePasteGuard.fill fills it, the values read from
 * SeedPhraseShape.kt), and the cases iOS's tests/paste-prompt.js holds it to (Build 32's outside-review fixes). For
 * paste-guard.test.js (jsdom) and paste-guard-chromium.test.js (a real Chromium). Test-only. */
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');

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
const num = (name) => SHAPE.match(new RegExp('const val ' + name + ' = ([\\d_]+)'))[1].replace(/_/g, '');
/* SeedPhraseShape's ranges (NOSTR_KEY_IGNORED_RANGES, FORMAT_IGNORED_RANGES), read from the Kotlin and worked out as
 * `merged` does (sorted, and ranges that overlap or touch made one): the pairs the guard is handed (iOS tests/paste-prompt.js
 * `rangesOf`, Build 32). */
function rangesOf(name) {
  const at = SHAPE.indexOf('val ' + name + ': List<IntRange>');
  assert.ok(at > 0, name + ' is in SeedPhraseShape.kt');
  const expr = SHAPE.slice(at, SHAPE.indexOf('\n    val ', at + 10));
  let rs = [];
  if (name !== 'FORMAT_IGNORED_RANGES' && expr.includes('FORMAT_IGNORED_RANGES')) rs = rs.concat(rangesOf('FORMAT_IGNORED_RANGES'));
  expr.replace(/(0x[0-9A-Fa-f]+)\.\.(0x[0-9A-Fa-f]+)/g, (_, x, y) => { rs.push([Number(x), Number(y)]); return ''; });
  rs.sort((x, y) => x[0] - y[0]);
  const out = [];
  for (const r of rs) { const l = out[out.length - 1]; if (l && r[0] <= l[1] + 1) l[1] = Math.max(l[1], r[1]); else out.push(r.slice()); }
  return out;
}
const SPLIT_PAIRS = rangesOf('NOSTR_KEY_IGNORED_RANGES');
const FORMAT_PAIRS = rangesOf('FORMAT_IGNORED_RANGES');
const spelled = (pairs) => { const out = []; pairs.forEach(([x, y]) => { for (let c = x; c <= y; c += 1) out.push(c); }); return out; };
/* The values PagePasteGuard.fill puts in, but the list (Build 34: the ranges and the label's length, iOS 9c904b80). */
const filled = (s) => s.replace('@FEWEST@', num('FEWEST')).replace('@EXACT@', num('FEWEST_EXACT')).replace('@WINDOW@', num('WINDOW'))
  .replace('@OFF@', num('longestOff')).replace('@LONGEST@', num('LONGEST_TEXT')).replace('@NOSTR@', num('NOSTR_KEY_LETTERS'))
  .replace('@SPLIT@', JSON.stringify(SPLIT_PAIRS)).replace('@FORMAT@', JSON.stringify(FORMAT_PAIRS)).replace('@LABEL@', num('LABEL_LONGEST'));

/* PagePasteGuard.script, as the Kotlin makes it: the frame guards (Scripts.frameGuards) carrying iOS's script, run once
 * against a stand-in window, what it puts on a window put on each window they reach, and the values put in. */
function script(list) {
  const perWindow = raw(KT, 'internal val WRAP_OPEN') + '\n' + raw(KT, 'internal val TEMPLATE') + '\n' + raw(KT, 'internal val WRAP_CLOSE');
  return raw(SCRIPTS, 'private val FRAME_GUARDS').replace('@ALSO@', perWindow)
    .replace('@LIST@', JSON.stringify(list.length === 2048 ? list : []))
    .replace(/@[A-Z]+@/g, (m) => (m === '@LIST@' ? m : filled(m)));
}

const seed = 'legal winner thank year wave sausage worth useful legal winner thank yellow'.split(' ');

const NSEC = 'nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5';
const NCRYPT = 'ncryptsec1qgg9947rlpvqu76pj5ecreduf9jxhselq2nae2kghhvd5g7dgjtcxfqtd67p9m0w57lspw8gsq6yphnm8623nsl8xn9j4jdzz84zm3frztj3z7s35vpzmqf6ksu8r89qk5z2zxfmu5gv8th8wclt0h4p';
const cut = (t, gap, every) => { let o = ''; for (let i = 0; i < t.length; i++) { if (i > 0 && i % every === 0) o += gap; o += t[i]; } return o; };
const fmt = (w, ch) => w.map((x) => x.slice(0, 2) + ch + x.slice(2)).join(' ');
const fwide = (t) => [...t].map((c) => (/[!-~]/.test(c) ? String.fromCodePoint(c.charCodeAt(0) + 0xFEE0) : c)).join('');
const mbold = (t) => [...t].map((c) => (/[a-z]/.test(c) ? String.fromCodePoint(0x1D41A + c.charCodeAt(0) - 97)
  : /[0-9]/.test(c) ? String.fromCodePoint(0x1D7CE + c.charCodeAt(0) - 48) : c)).join('');
const HIDDEN = {
  'a phrase with a soft hyphen in every word': ['text/plain', fmt(seed, '\u00ad')],
  'a phrase with a left-to-right mark in every word': ['text/plain', fmt(seed, '\u200e')],
  'a phrase with right-to-left marks and isolates in its words': ['text/plain', fmt(seed, '\u200f\u2067')],
  'a phrase under "No. 1:" labels': ['text/plain', seed.map((x, i) => 'No. ' + (i + 1) + ': ' + x).join('\n')],
  'a phrase under "Row 1:" labels': ['text/plain', seed.map((x, i) => 'Row ' + (i + 1) + ': ' + x).join('\n')],
  'a phrase under "Line 1 -" labels': ['text/plain', seed.map((x, i) => 'Line ' + (i + 1) + ' - ' + x).join('\n')],
  'an nsec with a soft hyphen': ['text/plain', cut(NSEC, '\u00ad', 6)],
  'an nsec with left-to-right marks': ['text/plain', cut(NSEC, '\u200e', 4)],
  'a phrase in rich text only, its words split across spans': ['text/html', seed.map((x) => '<span>' + x.slice(0, 2) + '</span><span>' + x.slice(2) + '</span>').join(' ')],
  'a phrase in rich text only, its letters written &#NN;': ['text/html', seed.map((x) => x.split('').map((c) => '&#' + c.charCodeAt(0) + ';').join('')).join(' ')],
  'a phrase in rich text only, a &shy; in every word': ['text/html', seed.map((x) => x.slice(0, 3) + '&shy;' + x.slice(3)).join(' ')],
  'an nsec in rich text only, split by tags': ['text/html', '<p>' + cut(NSEC, '</b><b>', 5) + '</p>'],
  'a phrase with a combining grapheme joiner in every word': ['text/plain', fmt(seed, '\u034f')],
  'a phrase with a variation selector in every word': ['text/plain', fmt(seed, '\ufe0f')],
  'a phrase with a supplementary variation selector in every word': ['text/plain', fmt(seed, '\u{E0100}')],
  'a phrase with a Hangul filler in every word': ['text/plain', fmt(seed, '\u3164')],
  'a phrase with a halfwidth Hangul filler in every word': ['text/plain', fmt(seed, '\uffa0')],
  'a phrase with Hangul choseong and jungseong fillers in every word': ['text/plain', fmt(seed, '\u115f\u1160')],
  'a phrase with a tag character in every word': ['text/plain', fmt(seed, '\u{E0020}')],
  'a phrase with tag characters U+E0001 and U+E007F in every word': ['text/plain', fmt(seed, '\u{E0001}\u{E007F}')],
  'a phrase with an interlinear annotation mark in every word': ['text/plain', fmt(seed, '\ufff9')],
  'a phrase with a Mongolian free variation selector in every word (L8)': ['text/plain', fmt(seed, '\u180b')],
  'a phrase with a C1 control in every word (L8)': ['text/plain', fmt(seed, '\u0080')],
  'a phrase with a shorthand format control in every word (L8)': ['text/plain', fmt(seed, '\u{1BCA0}')],
  'a fullwidth nsec': ['text/plain', fwide(NSEC)],
  'a fullwidth nsec in capitals': ['text/plain', fwide(NSEC.toUpperCase())],
  'a mathematical bold nsec': ['text/plain', mbold(NSEC)],
  'a fullwidth ncryptsec': ['text/plain', fwide(NCRYPT)],
  'an nsec with a combining grapheme joiner': ['text/plain', cut(NSEC, '\u034f', 7)],
  'an nsec with tag characters': ['text/plain', cut(NSEC, '\u{E0041}', 4)],
  'an nsec with variation selectors and Hangul fillers': ['text/plain', cut(NSEC, '\ufe0e\u3164', 5)],
  'a fullwidth nsec in rich text only': ['text/html', '<p>' + fwide(NSEC) + '</p>'],
  'a phrase in rich text only, each first letter a math bold &#x1D41A;-style entity': ['text/html',
    seed.map((x) => '&#x' + (0x1D41A + x.charCodeAt(0) - 97).toString(16) + ';' + x.slice(1)).join(' ')],
  'a phrase in rich text only, each first letter &#NN; padded to 11 digits': ['text/html',
    seed.map((x) => '&#' + String(x.charCodeAt(0)).padStart(11, '0') + ';' + x.slice(1)).join(' ')],
  'a phrase in rich text only, each first letter &#x...; padded with zeros': ['text/html',
    seed.map((x) => '&#x' + x.charCodeAt(0).toString(16).padStart(14, '0') + ';' + x.slice(1)).join(' ')],
  'a phrase in rich text only, a &ZeroWidthSpace; in every word': ['text/html', seed.map((x) => x.slice(0, 2) + '&ZeroWidthSpace;' + x.slice(2)).join(' ')],
  'a phrase in rich text only, an unknown named entity in every word': ['text/html', seed.map((x) => x.slice(0, 2) + '&NotAName;' + x.slice(2)).join(' ')],
  'a phrase in rich text only, each first letter &lscr;-style': ['text/html', seed.map((x) => '&' + x[0] + 'scr;' + x.slice(1)).join(' ')],
  'a phrase in rich text only, each first letter &lopf;- and &Lfr;-style': ['text/html',
    seed.map((x, i) => '&' + (i % 2 ? x[0].toUpperCase() + 'fr' : x[0] + 'opf') + ';' + x.slice(1)).join(' ')],
  'a phrase in rich text only, <span title=">"> in every word': ['text/html', seed.map((x) => x.slice(0, 2) + '<span title=">">' + x.slice(2) + '</span>').join(' ')],
  "a phrase in rich text only, <span title='>'> in every word": ['text/html', seed.map((x) => x.slice(0, 2) + "<span title='a>b'>" + x.slice(2) + '</span>').join(' ')],
  'a phrase in rich text only, <!-- a>b --> in every word': ['text/html', seed.map((x) => x.slice(0, 2) + '<!-- a>b -->' + x.slice(2)).join(' ')],
  'an nsec in rich text only, split by comments with > in them': ['text/html', '<p>' + cut(NSEC, '<!-- > -->', 5) + '</p>'],
};
const STILL_FINE = {
  'a chat with the same short name on every line': ['text/plain', ['hi, are you still coming over tonight?', 'yes, around eight I think', 'great, should I bring anything?',
    'maybe some drinks if you can', 'sure, what do you like?', 'anything is fine honestly', 'ok see you then', 'running a bit late, sorry',
    'no worries, take your time', 'here now', 'come on up'].map((x) => 'Sam: ' + x).join('\n')],
  'rich text of an ordinary note, with entities and tags': ['text/html', '<p>Thanks for the <b>coffee</b> yesterday &amp; the cake!</p><p>Send the rest to alice@strike.me&nbsp;when you can.</p>'],
  'a Lightning address in rich text': ['text/html', '<span>alice</span>@<span>strike.me</span>'],
  'a soft-hyphenated paragraph': ['text/plain', 'Hy\u00adphen\u00adation in a para\u00adgraph is only a hint for the line break, and nothing more than that.'],
  'a chat with emoji and their variation selectors': ['text/plain', 'see you at 8 \u2764\ufe0f\nok \ud83d\udc4d\ud83c\udffd thanks!\n\u263a\ufe0f great, bring the cake \ud83c\udf82'],
  'a flag emoji with tag characters, in a note': ['text/plain', 'Lunch with Sam \ud83c\udff4\udb40\udc67\udb40\udc62\udb40\udc73\udb40\udc63\udb40\udc74\udb40\udc7f at noon, then the bank.'],
  'a fullwidth Lightning address': ['text/plain', fwide('alice@strike.me')],
  'a note in Korean with a Hangul filler': ['text/plain', '\uc548\ub155\ud558\uc138\uc694 \u3164 \ub0b4\uc77c \ubd2c\uc694'],
  'a fullwidth amount and memo': ['text/plain', fwide('Pay 2100 sats for coffee')],
  'rich text with named and numeric entities, a comment and a quoted >': ['text/html',
    '<p title="a > b">Caf&eacute; &copy; 2026 &#8212; &frac12; price &#x1F600;</p><!-- note > --><p>See you at 8&nbsp;&amp; bring cake.</p>'],
  'rich text with an unclosed comment': ['text/html', '<p>Lunch at noon</p><!-- left open'],
};

module.exports = { ROOT, KT, SCRIPTS, SHAPE, LIST, raw, num, rangesOf, SPLIT_PAIRS, FORMAT_PAIRS, spelled, filled, script, seed, NSEC, NCRYPT,
  cut, fmt, fwide, mbold, HIDDEN, STILL_FINE };
