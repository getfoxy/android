'use strict';
/* no-frames.test.js — no frames in the page (Scripts.noFrames; iOS Build 30's rule, the keeper's decision of 2026-12-04,
 * d6 A), in jsdom: every attack of lib/no-frames.js keeps no frame and has no frame's window; frames in the markup are
 * gone; the guard holds with the frame guards and the paste guard after it, as WebHost installs them; and the real page,
 * with the guard before its first script, boots as before with no frame and nothing refused that it uses. The same
 * attacks run in a real Chromium in no-frames-chromium.test.js (jsdom is not a browser: what only Chromium does, its
 * frame windows, fenced frames, the streaming parsers, is proved there). */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');
const { noFramesScript, RUNNER, ATTACKS, CONTROL, trimIndent } = require('../lib/no-frames');
const { ROOT } = require('../lib/page');
const { boot } = require('../lib/session');

const GUARD = noFramesScript();
const URL0 = 'https://appassets.androidplatform.net/assets/web/index.html';

/* What jsdom has not got, so the attack cannot say there what it says in a browser: execCommand (jsdom has none). */
const JSDOM_LACKS = {
  'execCommand runs only copy: insertHTML into an editable, in the page and in a closed root, does nothing': 'no execCommand in jsdom',
  'Chromium: srcdoc, data: and blob: frames by markup, their window read at once': 'no blob: URLs in jsdom',
};

/* A page with the guard (and `after`, what WebHost installs after it), loaded: the attacks run once the page has loaded,
 * as a hostile script in Foxy's page would, and in a page that is still loading in the Chromium suite. */
async function fresh(guard, after) {
  const dom = new JSDOM('<!doctype html><html><head></head><body><p>x</p></body></html>', { runScripts: 'outside-only', url: URL0, pretendToBeVisual: true });
  if (guard) dom.window.eval(guard);
  if (after) dom.window.eval(after);
  dom.window.eval(RUNNER);
  if (dom.window.document.readyState !== 'complete') await new Promise((ok) => dom.window.addEventListener('load', ok));
  return dom;
}

const CLEAN = { stayed: 0, had: 0, framesLen: 0, inDoc: 0 };

test('the guard is iOS\'s script with the Chromium additions, read from Scripts.kt', () => {
  assert.ok(GUARD.startsWith('(function () {') && GUARD.trimEnd().endsWith('}());'));
  for (const s of ["'iframe,frame,object,embed,fencedframe,portal'", "'__foxyNoFrames'", 'Foxy makes no frames', 'Foxy runs no XSLT',
    'Foxy writes no markup into the page', 'Foxy defines no custom elements', 'Foxy parses no HTML with shadow roots']) {
    assert.ok(GUARD.includes(s), s);
  }
});

for (const a of ATTACKS) {
  test('no frame: ' + a.name, async (t) => {
    if (JSDOM_LACKS[a.name]) return t.skip(JSDOM_LACKS[a.name]);
    const dom = await fresh(GUARD);
    try {
      const r = await dom.window.__noFramesRun(a.body, a.wait);
      const { refused, note, ...judged } = r;
      assert.deepEqual(judged, CLEAN, JSON.stringify(r));
      if (a.expect && 'note' in a.expect) assert.deepEqual(note, a.expect.note, JSON.stringify(r));
    } finally { dom.window.close(); }
  });
}

test('the control: with no guard the same probe sees the frame and its window', async () => {
  const dom = await fresh(null);
  try {
    const r = await dom.window.__noFramesRun(CONTROL.body);
    assert.ok(r.stayed > 0 && r.had > 0 && r.framesLen > 0 && r.inDoc > 0, JSON.stringify(r));
  } finally { dom.window.close(); }
});

/* jsdom runs a parser-inserted script before the observer hears what the parser added (a browser does not: the Chromium
 * suite proves the frame is gone before the next script); what is asserted here is that none is left once loaded. */
test('frames in the markup are taken out, none is left once the page has loaded', async () => {
  const html = '<!doctype html><html><head></head><body><iframe srcdoc="x"></iframe><embed src="index.html">'
    + '<div><object data="index.html"></object></div><p>end</p></body></html>';
  const dom = new JSDOM(html, { runScripts: 'dangerously', url: URL0, beforeParse(w) { w.eval(GUARD); } });
  const w = dom.window;
  try {
    if (w.document.readyState !== 'complete') await new Promise((ok) => w.addEventListener('load', ok));
    await new Promise((ok) => setTimeout(ok, 50));
    assert.equal(w.document.querySelectorAll('iframe,embed,object').length, 0);
    assert.equal(w.length, 0);
  } finally { w.close(); }
});

/* WebHost's order: noFrames first, then the frame guards carrying the paste guard (PagePasteGuard.script). */
function pasteGuardScript() {
  const SCRIPTS = fs.readFileSync(path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/web/Scripts.kt'), 'utf8');
  const KT = fs.readFileSync(path.join(ROOT, 'app/src/main/java/io/islandbitcoin/foxy/web/PagePasteGuard.kt'), 'utf8');
  const raw = (src, name) => {
    const open = name + ' = """', a = src.indexOf(open), b = src.indexOf('""".trimIndent()', a);
    assert.ok(a > 0 && b > a, name);
    return trimIndent(src.slice(a + open.length, b));
  };
  const perWindow = raw(KT, 'internal val WRAP_OPEN') + '\n' + raw(KT, 'internal val TEMPLATE') + '\n' + raw(KT, 'internal val WRAP_CLOSE');
  return raw(SCRIPTS, 'private val FRAME_GUARDS').replace('@ALSO@', perWindow).replace('@LIST@', '[]')
    .replace(/@[A-Z]+@/g, '0');
}

test('with the frame guards and the paste guard after it, as WebHost installs them, every attack still keeps no frame', async () => {
  const after = pasteGuardScript();
  for (const a of ATTACKS) {
    if (JSDOM_LACKS[a.name]) continue;
    const dom = await fresh(GUARD, after);
    try {
      const r = await dom.window.__noFramesRun(a.body, a.wait);
      const { refused, note, ...judged } = r;
      assert.deepEqual(judged, CLEAN, a.name + ': ' + JSON.stringify(r));
      // the frame guards left the guard's null contentWindow as it was, and WebRTC is still gone
      assert.equal(dom.window.eval("Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentWindow').get.call(document.body)"), null);
      assert.equal(dom.window.eval('typeof RTCPeerConnection'), 'undefined');
    } finally { dom.window.close(); }
  }
});

test('the real page, with the guard first, boots as before: no frame, nothing it uses refused', async () => {
  const s = await boot({ tor: 'up', beforeScripts(w) { w.eval(GUARD); } });
  const p = s.page;
  try {
    await s.settle(1500);
    const w = p.window;
    assert.equal(typeof w.__foxyNoFrames, 'object', 'the guard is in the page');
    assert.equal(w.length, 0);
    assert.equal(w.document.querySelectorAll('iframe,frame,object,embed').length, 0);
    const refusals = p.logs.filter((l) => /Foxy (makes no frames|writes no markup|parses no HTML|runs no XSLT|defines no custom|opens no)/.test(l[1]));
    assert.deepEqual(refusals, []);
    assert.deepEqual(s.violations(), []);
    // the guard's refusals answer the page's own calls it never makes: the page's own copy (execCommand) still runs
    assert.equal(w.eval("Object.getOwnPropertyDescriptor(Document.prototype, 'createElement').configurable"), false);
  } finally { s.close(); }
});

/* What Android's guard cannot reach, unlike iOS's: a frame in a CLOSED declarative shadow root that the page's own markup
 * makes. Chromium does not count such a frame in window.length, and Android runs no document-start script in a srcdoc or
 * about:blank frame, so neither the top window's cull nor the frame's own copy of the guard takes it out (proved in a
 * headless Chromium, docs/THREAT-MODEL.md). No script can make one: the only parsers that make declarative roots are the
 * main document's (document.write takes nothing but the language pack, document.open refuses) and setHTMLUnsafe,
 * parseHTMLUnsafe and their kin (gone). So the pinned page itself must have none: checked here, in the outer page, its
 * template and every resource its bundle unpacks. */
test('the pinned page makes no declarative shadow root, in its markup or anything its bundle unpacks', () => {
  const zlib = require('zlib');
  const web = path.join(ROOT, 'core/web');
  const DSD = /shadowroot(mode)?\s*=/i;
  const seen = [];
  for (const f of fs.readdirSync(web)) {
    const p = path.join(web, f);
    if (!fs.statSync(p).isFile() || !/\.(html|js)$/.test(f)) continue;
    const text = fs.readFileSync(p, 'utf8');
    if (DSD.test(text)) seen.push(f);
    if (f !== 'index.html') continue;
    const manifest = text.match(/<script type="__bundler\/manifest">([\s\S]*?)<\/script>/);
    assert.ok(manifest, 'the bundle manifest is in the page');
    const entries = JSON.parse(manifest[1]);
    assert.ok(Object.keys(entries).length > 0);
    for (const [id, e] of Object.entries(entries)) {
      let bytes = Buffer.from(e.data, 'base64');
      if (e.compressed) bytes = zlib.gunzipSync(bytes);
      if (DSD.test(bytes.toString('utf8'))) seen.push('index.html bundle ' + id + ' (' + e.mime + ')');
    }
  }
  assert.deepEqual(seen, []);
});

/* The review of android-frame-guard, L2: DOMParser.parseFromString is given its first two arguments only, so an older
 * Chromium's { includeShadowRoots: true } cannot make declarative shadow roots scrub does not see into. */
test('parseFromString gets only its first two arguments', () => {
  const dom = new JSDOM('<!doctype html><html><body></body></html>', { runScripts: 'outside-only', url: URL0 });
  const w = dom.window;
  try {
    // what the real one is handed, recorded by a stand-in put there before the guard (as the WebView's own would be)
    w.eval("var real = DOMParser.prototype.parseFromString; window.__given = []; DOMParser.prototype.parseFromString = function () { __given.push(arguments.length); return real.apply(this, [arguments[0], arguments[1]]); };");
    w.eval(GUARD);
    w.eval("new DOMParser().parseFromString('<p>x</p>', 'text/html', { includeShadowRoots: true }); new DOMParser().parseFromString('<p>y</p>', 'text/html');");
    assert.deepEqual(Array.from(w.__given), [2, 2]);
  } finally { w.close(); }
});
