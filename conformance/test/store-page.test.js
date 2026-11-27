'use strict';
/* store-page.test.js — the native store's wiring speaks the page's language.
 *
 * The pinned page uses the store: its store object is Web/foxy-store.js,
 * read here from core/web (this build keeps the store asleep, so on a phone
 * the page never meets the transcript below: store-asleep.test.js). One
 * transcript, app/src/test/resources/fixtures/store-page.json, ties the two
 * sides together: here the real foxy-store.js, behind Android's real shim
 * (app/.../web/Scripts.kt) and given the `.store.js` body the transcript
 * holds, must post exactly the transcript's messages, and the pushes the
 * transcript holds must do in the page what they say; on the JVM
 * (webstore/StorePageTest) the bridge fed those exact messages must emit
 * exactly those pushes, and StoreScript must make exactly that body.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const ROOT = path.join(__dirname, '..', '..');
/* The pinned page's own store object (core/web is Web/ at core/PIN's commit). */
const STORE_JS = path.join(ROOT, 'core', 'web', 'foxy-store.js');
const IOS = process.env.FOXY_IOS_REF || '';
const { execFileSync } = require('child_process');
const { pin } = require('../lib/refs');
const { GONE_AT_NEXT_PIN } = require('../lib/gone-at-next-pin');
const HAVE = fs.existsSync(STORE_JS);
const T = JSON.parse(fs.readFileSync(path.join(ROOT, 'app', 'src', 'test', 'resources', 'fixtures', 'store-page.json'), 'utf8'));

/* Android's shim, as WebHost installs it at document start. */
function shim() {
  const src = fs.readFileSync(path.join(ROOT, 'app', 'src', 'main', 'java', 'io', 'islandbitcoin', 'foxy', 'web', 'Scripts.kt'), 'utf8');
  const m = /val shim = """([\s\S]*?)"""\.trimIndent\(\)/.exec(src);
  assert.ok(m, 'the shim is in Scripts.kt');
  return m[1].replace('$NATIVE_OBJECT', 'foxyNative');
}

/* A page of the wallet's origin with the store given as the transcript says, and what it posts. */
function page() {
  const dom = new JSDOM('<!doctype html><html><head></head><body></body></html>', {
    url: 'https://appassets.androidplatform.net/assets/web/index.html', runScripts: 'outside-only',
  });
  const w = dom.window;
  const posted = [];
  w.foxyNative = { postMessage: (s) => posted.push(s) };
  w.Date.now = () => T.now;
  w.eval(shim());
  w.eval(T.modeScript);
  w.eval(T.storeJs);
  w.eval(fs.readFileSync(STORE_JS, 'utf8'));
  return { w, posted };
}

const tick = (w) => new Promise((ok) => w.setTimeout(ok, 0));

test('the store object reads the store it is given, a lone surrogate as its code unit', { skip: !HAVE && 'core/web has no foxy-store.js' }, () => {
  const { w } = page();
  const s = w.FoxyStore._state();
  assert.equal(s.mode, T.mode);
  assert.equal(s.gen, T.gen);
  for (const [k, v] of T.given) assert.equal(w.FoxyStore.getItem(k), v);
  assert.equal(w.FoxyStore.getItem('foxy.b').charCodeAt(1), 0xD800);
  assert.equal(w.__foxyStore, undefined, 'the given store is taken off the window');
  assert.equal(w.FoxyStore.REFUSED, T.refusal, 'the page says what the gate refuses with');
  // but what native serves no longer, which the next pin's page no longer frees (lib/gone-at-next-pin.js)
  assert.deepEqual([...w.FoxyStore.FREE].filter((a) => !GONE_AT_NEXT_PIN.has(a)).sort(), Object.keys(T.free).sort(), 'the page frees what the gate frees');
});

test('the page posts exactly the transcript, through the shim', { skip: !HAVE && 'core/web has no foxy-store.js' }, async () => {
  const { w, posted } = page();
  w.eval(T.pageScript);
  await tick(w);
  assert.deepEqual(posted, T.posted);
});

test('the pushes native sends do in the page what they say', { skip: !HAVE && 'core/web has no foxy-store.js' }, async () => {
  const { w } = page();
  w.eval(T.pageScript);
  await tick(w);
  let settled = false;
  w.FoxyStore.settled().then(() => { settled = true; });
  for (const e of T.evaluated) if (e.push) w.eval(e.push);
  await tick(w);
  assert.equal(w.FoxyStore._state().durable, 2);
  assert.ok(settled, 'settled() resolved once every write was durable');
  w.eval(T.stalled);
  assert.equal(w.FoxyStore._state().stalled, true);
  assert.deepEqual([...w.__foxyStoreStall], [T.gen, true]);
  w.eval(T.report);
  assert.equal(w.FoxyStore.status().said, 'stores agree');
  w.eval(T.down.push);
  assert.equal(w.FoxyStore._state().down, T.down.why);
  assert.throws(() => w.FoxyStore.setItem('foxy.x', '1'), (e) => e.message === T.refusal);
});

/* The old store's scripts (app/.../webstore/OldStore.kt), as the launch runs them in the check page. */
function oldStoreScript(name) {
  const src = fs.readFileSync(path.join(ROOT, 'app', 'src', 'main', 'java', 'io', 'islandbitcoin', 'foxy', 'webstore', 'OldStore.kt'), 'utf8');
  const m = new RegExp('const val ' + name + ' = """([\\s\\S]*?)"""').exec(src);
  assert.ok(m, name + ' is in OldStore.kt');
  return m[1];
}
const ARGS = {
  markKey: 'foxy-store-mark', tombstoneKey: 'foxy.schema', tombstone: '1000', schemaKeptKey: 'foxy.schema.kept',
  reserveKey: 'foxy.store.reserve', reserveKeptKey: 'foxy.store.reserve.kept', followKey: 'foxy.follow',
  legacyKeys: ['foxy.seed.v1', 'foxy.seed.v1.toPhone'], wordsKey: 'foxy.seed.v1', live: 'live ', gone: 'gone ', keptSchema: null,
};
function runOld(name, items) {
  const dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'https://appassets.androidplatform.net/assets/web/index.html', runScripts: 'outside-only' });
  const w = dom.window;
  for (const [k, v] of items) w.localStorage.setItem(k, v);
  const vars = Object.entries(ARGS).map(([k, v]) => 'var ' + k + ' = ' + JSON.stringify(v) + ';').join('\n');
  return JSON.parse(w.eval('JSON.stringify((function () {\n' + vars + '\nreturn (function () {\n' + oldStoreScript(name) + '\n})();\n})())'));
}

test('the export says words only for the words themselves, never for the record of their move', () => {
  const pile = ['foxy.cashu.proofs.https://m', '[{"amount":8}]'];
  const moved = runOld('EXPORT', [pile, ['foxy.seed.v1.toPhone', '{"answer":"migrated"}']]);
  assert.equal(moved.legacyWords, false);
  assert.deepEqual(moved.items, [pile], 'the record is never returned');
  const words = runOld('EXPORT', [pile, ['foxy.seed.v1', 'abandon about']]);
  assert.equal(words.legacyWords, true);
  assert.deepEqual(words.items, [pile], 'the words are never returned');
});

/* Build 27: iOS reads an older version's store from its database files and runs no script in a page; Android's WebView
 * keeps its store where nothing but a page of the wallet's origin can read it, so the launch's bring-in still reads it
 * with the export script, as iOS last had it (a935dcbb, the commit before the file alone). */
const EXPORT_PIN = 'a935dcbb6e2b8fc93639dd4522b212c6d7fbdb02';
test("the old store's export script is iOS's last, word for word", { skip: !IOS && 'no FOXY_IOS_REF' }, () => {
  const swift = execFileSync('git', ['-C', IOS, 'show', EXPORT_PIN + ':Foxy/WebStore/WebStore.swift'], { encoding: 'utf8' });
  const norm = (t) => t.trim().split('\n').map((l) => l.trim()).join('\n');
  for (const [kotlin, ios] of [['EXPORT', 'exportScript']]) {
    const m = new RegExp('static let ' + ios + ' = """([\\s\\S]*?)"""').exec(swift);
    assert.ok(m, ios + ' is in WebStore.swift');
    assert.equal(norm(oldStoreScript(kotlin)), norm(m[1]), kotlin);
  }
});

test('the page stamps every gated message with its own gen (wg), the gen the gate checks', { skip: !HAVE && 'core/web has no foxy-store.js' }, async () => {
  const { w, posted } = page();
  w.eval(T.pageScript);
  await tick(w);
  const gated = posted.map((s) => JSON.parse(s)).filter((m) => m.action && !(m.action in T.free));
  assert.ok(gated.length > 0);
  for (const m of gated) assert.equal(m.wg, T.gen, m.action);
});
