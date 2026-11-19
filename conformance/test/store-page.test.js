'use strict';
/* store-page.test.js — the native store's wiring speaks the page's language.
 *
 * The page that uses the store is not the pinned one: its store object is
 * Web/foxy-store.js in the iOS tree after the pinned commit, read here from
 * FOXY_IOS_REF's working copy (read only) and skipped without it. One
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
const IOS = process.env.FOXY_IOS_REF || '';
const STORE_JS = IOS ? path.join(IOS, 'Web', 'foxy-store.js') : '';
const HAVE = !!(STORE_JS && fs.existsSync(STORE_JS));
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

test('the store object reads the store it is given, a lone surrogate as its code unit', { skip: !HAVE && 'FOXY_IOS_REF has no Web/foxy-store.js' }, () => {
  const { w } = page();
  const s = w.FoxyStore._state();
  assert.equal(s.mode, T.mode);
  assert.equal(s.gen, T.gen);
  for (const [k, v] of T.given) assert.equal(w.FoxyStore.getItem(k), v);
  assert.equal(w.FoxyStore.getItem('foxy.b').charCodeAt(1), 0xD800);
  assert.equal(w.__foxyStore, undefined, 'the given store is taken off the window');
  assert.equal(w.FoxyStore.REFUSED, T.refusal, 'the page says what the gate refuses with');
  assert.deepEqual([...w.FoxyStore.FREE].sort(), Object.keys(T.free).sort(), 'the page frees what the gate frees');
});

test('the page posts exactly the transcript, through the shim', { skip: !HAVE && 'FOXY_IOS_REF has no Web/foxy-store.js' }, async () => {
  const { w, posted } = page();
  w.eval(T.pageScript);
  await tick(w);
  assert.deepEqual(posted, T.posted);
});

test('the pushes native sends do in the page what they say', { skip: !HAVE && 'FOXY_IOS_REF has no Web/foxy-store.js' }, async () => {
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
