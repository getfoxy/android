'use strict';
/* store-native.test.js — the pinned page runs on the native store alone (iOS Build 27, ca41d6c9).
 *
 * The page's store object knows two modes: no native side at all (a browser), plain localStorage; and the file alone
 * (mode 3), given by `.store.js`. A page with the app's bridge and no store refuses to start: never an empty view, which
 * would look like a new install. So Android wakes the store (app/.../webstore/StoreHost.WAKES) and its launch is
 * native-only (StoreStages.NATIVE_ONLY): the WebView's old store is brought into the file once, whole, and never written
 * again (StoreLaunch.afterCheckNative). The fake host gives the page that file (lib/page.js, lib/session.js).
 *
 * The upgrade: a wallet funded by the page the previous Android build shipped (Build 26, read from FOXY_IOS_REF with
 * git, never a working tree; skipped without it), then the pinned page started over the file the bring-in makes from
 * that page's localStorage, with the same counters on the phone, as an app update leaves them. Every piece the old page
 * held is held, the balance reads the same, the new page spends and takes back from it, and the WebView's own store is
 * never written by it.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { boot } = require('../lib/session');
const { loadPage } = require('../lib/page');
const { record, flow, fundedWallet } = require('../lib/flows');

record(__filename);

/* The page the previous Android build shipped: Build 26. */
const LAST_PIN = '34b338a6681d0ee9dee97a2e5243cc33d2fcc806';
const IOS = process.env.FOXY_IOS_REF || '';

function lastPage() {
  if (!IOS) return null;
  try { execFileSync('git', ['-C', IOS, 'cat-file', '-e', LAST_PIN + '^{commit}'], { stdio: 'ignore' }); } catch (e) { return null; }
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'foxy-last-page-'));
  const tar = execFileSync('git', ['-C', IOS, 'archive', '--format=tar', LAST_PIN, 'Web'], { maxBuffer: 256 * 1024 * 1024 });
  execFileSync('tar', ['-x', '-C', dir], { input: tar });
  return { web: path.join(dir, 'Web'), done: () => fs.rmSync(dir, { recursive: true, force: true }) };
}

/* Every entry of the page's localStorage, as the WebView holds it. */
function entries(w) {
  const out = {};
  for (let i = 0; i < w.localStorage.length; i++) { const k = w.localStorage.key(i); out[k] = w.localStorage.getItem(k); }
  return out;
}

/* Every ecash secret held anywhere in the page's localStorage: the pieces themselves. */
function secrets(store) {
  const out = new Set();
  for (const v of Object.values(store)) for (const m of String(v).matchAll(/"secret":"((?:[^"\\]|\\.)+)"/g)) out.add(m[1]);
  return out;
}

/* Every ecash secret held anywhere in a store's values. */
const NEVER_COPIED = new Set(['foxy.seed.v1', 'foxy.seed.v1.toPhone']);

/* What the bring-in makes of an old store: every key, the words and their mark left out (OldStore EXPORT, NativeStore.NEVER_COPIED). */
function broughtIn(held) {
  return new Map(Object.entries(held).filter(([k]) => !NEVER_COPIED.has(k)));
}

test('the app\'s page with no store given refuses to start, and never on WebKit\'s own store', async () => {
  const p = loadPage({ postMessage: () => {}, storage: { 'foxy.cashu.proofs': '[{"secret":"x","amount":8}]' } });
  try {
    await new Promise((r) => setTimeout(r, 1500));
    assert.equal(p.window.FoxyStore, undefined, 'no store object');
    assert.equal(p.window.__foxyStoreFailed, 'the store was not given to the page');
    assert.equal(p.window.localStorage.getItem('foxy.cashu.proofs'), '[{"secret":"x","amount":8}]', 'WebKit\'s store untouched');
  } finally {
    p.close();
  }
});

test('the pinned page runs on the file alone: money made, sent and taken back, every write a batch, WebKit\'s store unwritten', async () => {
  await flow({ seed: true, tor: 'up' }, async (s) => {
    const W = s.W;
    assert.ok(fs.readFileSync(path.join(__dirname, '..', '..', 'core', 'web', 'index.html'), 'utf8').includes('<script src=".store.js"></script>'), 'the pinned page asks for .store.js');
    await fundedWallet(s, 64);
    const tok = await W.sendToken(8);
    await W.receiveToken(tok.token);
    s.logic().refreshBalance();
    await s.until(() => s.logic().state.balSats === 64, 10000, 'the balance back at 64');
    await s.settle(500);
    const st = s.window.FoxyStore._state();
    assert.deepEqual([st.mode, st.wired], [3, true], 'the file alone');
    assert.ok(st.seq > 0 && st.durable === st.seq, 'every batch posted is durable: ' + st.seq + '/' + st.durable);
    assert.ok(secrets(Object.fromEntries(s.host.file)).size > 0, 'the pieces are in the file');
    assert.equal(s.window.localStorage.length, 0, 'and none in WebKit\'s store');
    for (const [k, v] of s.host.file) assert.equal(s.window.FoxyStore.getItem(k), v, k);
  });
});

test('an upgrade from the page the last Android build shipped: its store brought in, every piece held, and worked on', { skip: !IOS && 'FOXY_IOS_REF not set' }, async (t) => {
  const last = lastPage();
  if (!last) return t.skip('FOXY_IOS_REF has no ' + LAST_PIN.slice(0, 12));
  try {
    // the earlier page funds a wallet: its localStorage and the phone's counters are what the update finds
    const before = await boot({ seed: true, tor: 'up', web: last.web, store: false });
    let held, counters, balance;
    try {
      assert.ok(!fs.readFileSync(path.join(last.web, 'index.html'), 'utf8').includes('.store.js'), 'the earlier page asks for no store');
      await fundedWallet(before, 64);
      await before.settle(800);
      held = entries(before.window);
      counters = new Map(before.host.state.counters);
      balance = before.logic().state.balSats;
    } finally {
      before.close();
    }
    const pieces = secrets(held);
    assert.equal(balance, 64);
    assert.ok(pieces.size > 0, 'the earlier page held its pieces in localStorage');

    // the launch brings the old store in (StoreLaunch.afterCheckNative), and the pinned page starts over the file it made
    const file = broughtIn(held);
    await flow({ seed: true, tor: 'up', store: file, counters }, async (s) => {
      s.logic().refreshBalance();
      await s.until(() => s.logic().state.balSats === 64, 15000, 'the same balance after the update');
      await s.settle(800);
      const after = Object.fromEntries(s.host.file);
      for (const p of pieces) assert.ok(secrets(after).has(p), 'a piece the earlier page held is still held');
      const st = s.window.FoxyStore._state();
      assert.deepEqual([st.mode, st.wired], [3, true]);
      // and it works on that money: sent and taken back, the books the same
      const tok = await s.W.sendToken(8);
      await s.W.receiveToken(tok.token);
      s.logic().refreshBalance();
      await s.until(() => s.logic().state.balSats === 64, 10000, 'the balance back at 64 after a send taken back');
      assert.equal(s.window.localStorage.length, 0, 'the new page never writes WebKit\'s store');
    });
  } finally {
    last.done();
  }
});
