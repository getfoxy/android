'use strict';
/* store-asleep.test.js — the pinned page asks for the native store, and this build keeps it asleep.
 *
 * The page's shell loads `.store.js` and `foxy-store.js` (getfoxy/iOS after Build 26), and every message it posts
 * goes through FoxyStore.post. On Android the store does not wake (app/.../webstore/StoreHost.WAKES), so no
 * `.store.js` is served: the asset loader answers it 404, as lib/page.js does here for a file core/web lacks. The
 * page's store object is then plain localStorage, exactly (Web/foxy-store.js, mode 1 with no store given): nothing
 * is batched, nothing is stamped, no tombstone, and the money stays in the WebView's localStorage where every
 * earlier Android build kept it.
 *
 * The upgrade: a wallet funded by the page the previous Android build shipped (core/PIN before this one, read from
 * FOXY_IOS_REF with git, never a working tree; skipped without it), then the pinned page started over the same
 * localStorage and the same counters on the phone, as an app update leaves them. Every piece the old page held is
 * still held, the balance reads the same, and the new page spends and takes back from it.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { boot } = require('../lib/session');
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

/* The store is asleep in the page: plain localStorage, nothing copied, nothing posted for it, nothing stamped. */
function asleep(s) {
  const st = s.window.FoxyStore._state();
  assert.deepEqual([st.mode, st.wired, st.copying, st.tomb, st.seq], [1, false, false, false, 0], 'the store object is plain localStorage');
  assert.ok(!s.host.posted.some((m) => m && m.action === 'storePut'), 'no batch is posted');
  const stamped = s.host.posted.filter((m) => m && typeof m === 'object' && ('w' in m || 'wg' in m || 'dl' in m));
  assert.deepEqual(stamped, [], 'no message carries a store stamp');
  const ls = entries(s.window);
  assert.notEqual(ls['foxy.schema'], '1000', 'no tombstone');
  for (const k of ['foxy.schema.kept', 'foxy.store.reserve.kept', 'foxy.follow']) assert.ok(!(k in ls), k + ' is never written');
  // the bring-in reads and writes nothing while the WebView's store is the truth (09-bring-in.js: modes 2 and 3 only)
  for (const k of ['foxy.store.bringin', 'foxy.store.broughtin', 'foxy.store.broughtleft']) assert.ok(!(k in ls), k + ' is never written');
  // the store object reads and writes the WebView's own store, key for key
  assert.equal(s.window.FoxyStore.length, s.window.localStorage.length);
  for (const [k, v] of Object.entries(ls)) assert.equal(s.window.FoxyStore.getItem(k), v, k);
}

test('the pinned page runs with the store asleep: money made, sent and taken back in the WebView\'s own store', async () => {
  await flow({ seed: true, tor: 'up' }, async (s) => {
    const W = s.W;
    // the shell asks for .store.js (the document is rebuilt from its template once it has loaded)
    assert.ok(fs.readFileSync(path.join(__dirname, '..', '..', 'core', 'web', 'index.html'), 'utf8').includes('<script src=".store.js"></script>'), 'the pinned page asks for .store.js');
    assert.ok(!fs.existsSync(path.join(__dirname, '..', '..', 'core', 'web', '.store.js')), 'and no such file ships: the loader answers it 404');
    await fundedWallet(s, 64);
    const tok = await W.sendToken(8);
    await W.receiveToken(tok.token);
    s.logic().refreshBalance();
    await s.until(() => s.logic().state.balSats === 64, 10000, 'the balance back at 64');
    await s.settle(500);
    asleep(s);
    assert.ok(secrets(entries(s.window)).size > 0, 'the pieces are in the WebView\'s store');
  });
});

test('an upgrade from the page the last Android build shipped keeps every piece where it was, and works on it', { skip: !IOS && 'FOXY_IOS_REF not set' }, async (t) => {
  const last = lastPage();
  if (!last) return t.skip('FOXY_IOS_REF has no ' + LAST_PIN.slice(0, 12));
  try {
    // the earlier page funds a wallet: its localStorage and the phone's counters are what the update finds
    const before = await boot({ seed: true, tor: 'up', web: last.web });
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

    // the pinned page over the same localStorage, with the store asleep
    await flow({ seed: true, tor: 'up', storage: held, counters }, async (s) => {
      s.logic().refreshBalance();
      await s.until(() => s.logic().state.balSats === 64, 15000, 'the same balance after the update');
      await s.settle(800);
      const after = entries(s.window);
      for (const p of pieces) assert.ok(secrets(after).has(p), 'a piece the earlier page held is still held');
      // nothing the earlier page wrote is gone
      const gone = Object.keys(held).filter((k) => !(k in after));
      assert.deepEqual(gone, [], 'no key the earlier page wrote is removed');
      asleep(s);
      // and it works on that money as today: sent and taken back, the books the same
      const tok = await s.W.sendToken(8);
      await s.W.receiveToken(tok.token);
      s.logic().refreshBalance();
      await s.until(() => s.logic().state.balSats === 64, 10000, 'the balance back at 64 after a send taken back');
      asleep(s);
    });
  } finally {
    last.done();
  }
});
