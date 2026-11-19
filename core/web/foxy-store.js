/* foxy-store.js — the page's store, over the native file (Foxy/WebStore/NativeStore.swift).
 *
 * window.FoxyStore keeps localStorage's own contract, synchronously:
 * getItem, setItem, removeItem, key, length, plus keys() and clear(), and
 * setItem throws when there is no room, as localStorage does. Nothing in the
 * wallet becomes asynchronous except the moment something leaves the phone.
 *
 * Every write is applied to the page's view at once (the next line reads it
 * back) and joins the open batch. The batch is posted to native as one
 * `storePut {gen, seq, ops}` at the end of the current run of script, or
 * earlier by post() of a gated action, so all writes of one run are one batch
 * unless a gated action is posted in the middle of it, and then the cut falls
 * exactly at the send. One batch is one transaction on disk, so after any kill
 * the file holds the first N batches whole. Only the last value of each key in
 * a batch is sent. A free action (a log line, a haptic) never cuts the batch.
 *
 * post(msg, {timeoutMs}) is the one place a bridge message is posted: a gated
 * one is stamped with `w`, the number of the last batch made before it, `wg`,
 * this page's `gen`, and `dl`, the page's own deadline for the answer. Native
 * runs it only once that batch is durable, and refuses it when it comes from a
 * page that is no longer the one loaded (modes 2 and 3; StoreGate.swift).
 *
 * The three modes (StoreStages.swift):
 *   1  localStorage is the truth. Reads come from it, every write goes to it
 *      first (a throw there is the wallet's, and nothing is copied), then to the
 *      batch. settled() resolves at once and nothing is held. With no native
 *      store (a browser, a test, a build before the launch is wired, or a
 *      `.store.js` that did not arrive) it is plain localStorage, exactly.
 *   2  the file is the truth: the view is given by `.store.js`, the old store is
 *      a spare written after it, and the doors are in force.
 *   3  the file alone, with the larger limit.
 *
 * The old store's own keys (foxy.schema.kept, foxy.store.reserve.kept,
 * foxy.follow) are hidden from the wallet, and while the old store carries the
 * tombstone (foxy.schema = 1000, which Build 26 reads as a newer schema and
 * refuses) the wallet's schema and reserve are read and written under their
 * kept names there. The words an old install kept in the page (foxy.seed.v1)
 * never join a batch: the words never cross the bridge.
 */
(function () {
  'use strict';
  var w = window;
  if (w.FoxyStore) return;

  /* Equal to StoreGate.free (tests/store-page.js holds the two to tests/fixtures/native-store.json). */
  var FREE = {
    storePut: 1, log: 1, covered: 1, fieldLog: 1, fieldLogClear: 1, scan: 1, clipboard: 1, biometric: 1, isDebug: 1,
    seedStatus: 1, counterReserve: 1, counterReserveAt: 1, counterSnapshot: 1, p2pkReserve: 1, p2pkPubkeys: 1,
    previewStart: 1, previewStop: 1, pasteStart: 1, pasteStop: 1, awake: 1, shakeStart: 1, shakeStop: 1
  };
  var REFUSED = 'Foxy could not save to this phone, so nothing was sent.';
  var TOMB_KEY = 'foxy.schema', TOMB = '1000';
  var SCHEMA_KEPT = 'foxy.schema.kept', RESERVE = 'foxy.store.reserve', RESERVE_KEPT = 'foxy.store.reserve.kept';
  var FOLLOW = 'foxy.follow', LIVE = 'live ', STALE = 'stale';
  var OWN = {}; OWN[SCHEMA_KEPT] = 1; OWN[RESERVE_KEPT] = 1; OWN[FOLLOW] = 1;
  var NEVER_COPIED = { 'foxy.seed.v1': 1, 'foxy.seed.v1.toPhone': 1 };
  var MiB = 1024 * 1024;
  var CAP = { 1: Math.round(4.5 * MiB), 2: Math.round(4.5 * MiB), 3: 32 * MiB };
  var WALL = { 2: 5 * MiB, 3: 36 * MiB };
  var WALL_SAID = { 1: 5 * MiB, 2: 5 * MiB, 3: 36 * MiB };   /* mode 1's is WebKit's own, which the page object never applies */
  var VALUE_WALL = { 3: 10 * MiB };

  /* As WebKit counts a string against its quota: one byte a character when every
   * character is at or below U+00FF, else two (build/wallet/01, `webkitBytes`). */
  var WIDE_CHAR = /[^\u0000-ÿ]/;
  function counted(s) { return s.length * (WIDE_CHAR.test(s) ? 2 : 1); }

  function handler() {
    return w.webkit && w.webkit.messageHandlers && w.webkit.messageHandlers.foxy;
  }
  /* WebKit's store, taken once as the page object loads: nothing after it can put another object in its place. */
  var OLD = null, OLD_SET = null, OLD_REMOVE = null;
  try { OLD = w.localStorage; } catch (e) { OLD = null; }
  /* The spare (mode 2) is written with WebKit's own calls as they were when the page loaded. */
  try { if (OLD) { OLD_SET = OLD.setItem; OLD_REMOVE = OLD.removeItem; } } catch (e) {}
  function ls() { if (!OLD) throw new Error('[foxy] the old store cannot be read'); return OLD; }
  function now() { return Date.now(); }
  var tick = typeof w.queueMicrotask === 'function' ? function (f) { w.queueMicrotask(f); }
    : function (f) { Promise.resolve().then(f); };

  function quota(why) {
    var e;
    try { e = new w.DOMException(why, 'QuotaExceededError'); } catch (x) { e = new Error(why); e.name = 'QuotaExceededError'; }
    return e;
  }
  function refused() {
    var e = new Error(REFUSED);
    e.storageRefused = true;
    return e;
  }

  /* ---- what native gave this load ---- */

  var boot = w.__foxyStoreMode;
  var given = w.__foxyStore;
  try { delete w.__foxyStore; } catch (e) { w.__foxyStore = undefined; }
  var mode = boot && (boot.mode === 2 || boot.mode === 3) ? boot.mode : 1;
  var gen = boot && typeof boot.gen === 'number' ? boot.gen : 0;
  var wired = !!(boot && gen > 0);
  var report = [];
  if (mode !== 1) {
    // the file is the truth: never start on an empty view, which would look like a new install and write over it
    if (!given || given.mode !== mode || given.gen !== gen || !Array.isArray(given.data)) {
      w.__foxyStoreFailed = 'the store was not given to the page';
      throw new Error('[foxy] ' + w.__foxyStoreFailed + ' (mode ' + mode + ')');
    }
  }
  // mode 1 copies only when native gave this page a store; without one it is plain localStorage
  var copying = wired && mode === 1 && !!(given && given.gen === gen && given.mode === 1);
  if (wired && mode === 1 && !copying) report.push('the store was not given to the page: no copy this session');
  var cap = given && given.cap > 0 ? given.cap : CAP[mode];

  /* ---- the tombstone, in the old store ---- */

  var tomb = false;
  try { tomb = ls() && ls().getItem(TOMB_KEY) === TOMB; } catch (e) {}
  /* The name a wallet key has in the old store. */
  function oldName(k) {
    if (tomb && k === TOMB_KEY) return SCHEMA_KEPT;
    if (tomb && k === RESERVE) return RESERVE_KEPT;
    return k;
  }

  /* ---- the view (modes 2 and 3) ---- */

  var view = null, order = null, sizes = null, total = 0;
  if (mode !== 1) {
    view = new Map();
    sizes = new Map();
    for (var i = 0; i < given.data.length; i++) {
      var kv = given.data[i];
      var k0 = String(kv[0]), v0 = String(kv[1]);
      if (OWN[k0] === 1 || NEVER_COPIED[k0] === 1) continue;
      view.set(k0, v0);
      var n0 = counted(k0) + counted(v0);
      sizes.set(k0, n0);
      total += n0;
    }
  }
  /* In mode 2 the old store follows only when it says so and holds the tombstone.
   * When it does not, nothing is written to it, and the report says why: a spare
   * that silently follows nothing would look kept when it is not. */
  var spareLive = false, spareWhy = null;
  if (mode === 2) {
    var follow = null;
    try { follow = ls().getItem(FOLLOW); } catch (e) { spareWhy = 'the old store could not be read'; }
    if (!spareWhy) {
      if (!tomb) spareWhy = 'no tombstone in the old store';
      else if (follow !== LIVE) spareWhy = 'the old store says ' + (follow === null ? 'nothing' : JSON.stringify(follow));
      else spareLive = true;
    }
    if (!spareLive) report.push('the spare does not follow this session: ' + spareWhy);
  }

  /* ---- the batch ---- */

  var seq = 0, durable = 0, open = null, scheduled = false;
  var down = null, stalled = false;
  /* A page loaded while the store cannot save starts knowing it: from its own `.store.js`, and from the word native
   * leaves on the window whenever a stall begins or ends (StoreLink.tellStalled), which is the later of the two. */
  if (mode !== 1) {
    stalled = !!(given && given.stalled === true);
    var stallSaid = w.__foxyStoreStall;
    if (Array.isArray(stallSaid) && stallSaid[0] === gen) stalled = stallSaid[1] === true;
  }
  var waiters = [];
  var listeners = [];
  var measured = { posts: 0, postLongestMs: 0, batches: 0, batchLongestMs: 0, opsSent: 0 };

  function batching() { return copying || mode !== 1; }

  function join(k, v) {
    if (!batching() || NEVER_COPIED[k] === 1) return;
    if (!open) open = new Map();
    open.delete(k);              // the last value, in the order last written
    open.set(k, v);
    if (!scheduled) { scheduled = true; tick(flushTick); }
  }
  function flushTick() { scheduled = false; flush(); }

  function flush() {
    if (!open || open.size === 0) return;
    var t = now();
    var ops = [];
    open.forEach(function (v, k) { ops.push([k, v]); });
    open = null;
    seq += 1;
    measured.batches += 1;
    measured.opsSent += ops.length;
    var mh = handler();
    if (mh) mh.postMessage({ action: 'storePut', id: 's' + gen + '.' + seq, gen: gen, seq: seq, ops: ops });
    var ms = now() - t;
    if (ms > measured.batchLongestMs) measured.batchLongestMs = ms;
  }

  function release() {
    if (!waiters.length) return;
    var left = [];
    for (var i = 0; i < waiters.length; i++) {
      if (waiters[i].seq <= durable) waiters[i].ok(); else left.push(waiters[i]);
    }
    waiters = left;
  }

  function tell(what) {
    for (var i = 0; i < listeners.length; i++) { try { listeners[i](what); } catch (e) {} }
  }

  /* ---- the calls ---- */

  function visibleOldKeys() {
    var out = [], s = ls(), kept = false, reserveKept = false;
    for (var i = 0; i < s.length; i++) {
      var k = s.key(i);
      if (k === null || k === undefined) continue;
      if (OWN[k] === 1) { if (k === SCHEMA_KEPT) kept = true; if (k === RESERVE_KEPT) reserveKept = true; continue; }
      if (tomb && (k === TOMB_KEY || k === RESERVE)) continue;
      out.push(k);
    }
    if (tomb && kept) out.push(TOMB_KEY);
    if (tomb && reserveKept) out.push(RESERVE);
    return out;
  }

  var keyCache = null;
  function keyList() {
    if (keyCache) return keyCache;
    if (mode !== 1) { keyCache = Array.from(view.keys()); return keyCache; }
    // with no store keys and no tombstone, localStorage's own list (this is Build 26's)
    return null;
  }
  function hasOwnKeysInOld() {
    if (tomb) return true;
    var s = ls();
    return s.getItem(SCHEMA_KEPT) !== null || s.getItem(RESERVE_KEPT) !== null || s.getItem(FOLLOW) !== null;
  }

  function getItem(k) {
    k = String(k);
    if (mode !== 1) {
      if (OWN[k] === 1) return null;
      return view.has(k) ? view.get(k) : null;
    }
    if (OWN[k] === 1) return null;
    return ls().getItem(oldName(k));
  }

  function setItem(k, v) {
    k = String(k); v = String(v);
    if (OWN[k] === 1) throw new Error('[foxy] ' + k + ' is the store’s own key');
    if (down) throw refused();
    if (mode === 1) {
      ls().setItem(oldName(k), v);        // a throw is the wallet's, and nothing is copied
      join(k, v);
      return;
    }
    var n = counted(k) + counted(v);
    if (VALUE_WALL[mode] && counted(v) > VALUE_WALL[mode]) throw quota('One value is larger than this store holds.');
    var after = total - (sizes.get(k) || 0) + n;
    if (after > WALL[mode]) throw quota('The store is full.');
    if (!view.has(k)) keyCache = null;
    view.set(k, v);
    sizes.set(k, n);
    total = after;
    join(k, v);
    spare(function (s) { OLD_SET.call(s, oldName(k), v); });
  }

  function removeItem(k) {
    k = String(k);
    if (OWN[k] === 1) return;
    if (down) throw refused();
    if (mode === 1) {
      ls().removeItem(oldName(k));
      join(k, null);
      return;
    }
    if (view.has(k)) {
      keyCache = null;
      total -= sizes.get(k) || 0;
      view.delete(k);
      sizes.delete(k);
    }
    join(k, null);
    spare(function (s) { OLD_REMOVE.call(s, oldName(k)); });
  }

  /* Mode 2: the old store follows every write until WebKit refuses one; then
   * it is marked stale and never written again. The wallet is not told. */
  function spare(write) {
    if (mode !== 2 || !spareLive) return;
    try { write(ls()); }
    catch (e) {
      spareLive = false;
      spareWhy = 'refused: ' + (e && e.name ? e.name : 'refused');
      try { ls().setItem(FOLLOW, STALE); } catch (x) {}
      report.push('the spare stopped following: ' + (e && e.name ? e.name : 'refused'));
      tell({ spare: 'stale' });
    }
  }

  function key(i) {
    i = Number(i);
    var list = keyList();
    if (list) return i >= 0 && i < list.length ? list[i] : null;
    if (!hasOwnKeysInOld()) return ls().key(i);
    var vis = visibleOldKeys();
    return i >= 0 && i < vis.length ? vis[i] : null;
  }

  function length() {
    var list = keyList();
    if (list) return list.length;
    if (!hasOwnKeysInOld()) return ls().length;
    return visibleOldKeys().length;
  }

  function keys() {
    var list = keyList();
    if (list) return list.slice();
    if (!hasOwnKeysInOld()) {
      var out = [], s = ls();
      for (var i = 0; i < s.length; i++) { var k = s.key(i); if (k !== null && k !== undefined) out.push(k); }
      return out;
    }
    return visibleOldKeys();
  }

  function clear() {
    var all = keys();
    for (var i = 0; i < all.length; i++) removeItem(all[i]);
  }

  /* The counted size, for storeBytes: in mode 1 a scan of everything WebKit
   * counts, as Build 26's own scan; from mode 2 kept as each write is made. */
  function bytes() {
    if (mode !== 1) return total;
    var n = 0, s = ls();
    try {
      for (var i = 0; i < s.length; i++) {
        var k = s.key(i);
        if (k === null || k === undefined) continue;
        var v = s.getItem(k);
        n += counted(String(k)) + counted(v || '');
      }
    } catch (e) {}
    return n;
  }

  /* Resolves when every write made so far is durable. Never rejects: stalled,
   * it waits; broken, the page is replaced. In mode 1 it resolves at once. */
  function settled() {
    if (mode === 1) return Promise.resolve();
    flush();
    var target = seq;
    if (durable >= target) return Promise.resolve();
    return new Promise(function (ok) { waiters.push({ seq: target, ok: ok }); });
  }

  /* The one place a bridge message is posted. */
  function post(msg, opts) {
    var t = now();
    var mh = handler();
    if (!mh) throw new Error('This needs the app.');
    var action = msg && msg.action;
    var gated = typeof action === 'string' && FREE[action] !== 1;
    if (gated && batching()) {
      flush();                   // the cut falls exactly at the send
      msg.w = seq;
      msg.wg = gen;
      if (opts && opts.timeoutMs > 0) msg.dl = now() + opts.timeoutMs;
    }
    mh.postMessage(msg);
    measured.posts += 1;
    var ms = now() - t;
    if (ms > measured.postLongestMs) measured.postLongestMs = ms;
  }

  /* ---- from native ---- */

  function onDurable(g, s) {
    if (g !== gen || typeof s !== 'number' || s <= durable) return;
    durable = Math.min(s, seq);
    release();
  }

  function onStalled(g, on) {
    if (g !== gen || mode === 1) return;
    stalled = !!on;
    tell({ stalled: stalled });
  }

  function onDown(g, why) {
    if (g !== gen) return;
    if (mode === 1) {
      // the copy stopped for this session; the wallet runs on as Build 26 and is not told
      copying = false;
      open = null;
      report.push('the copy stopped: ' + String(why || ''));
      return;
    }
    down = String(why || 'down');
    open = null;
    tell({ down: down });
  }

  /* The launch's report rows (native's meta; JSON text, never a value or a whole key name), newest last, and one row a
   * mode-1 launch adds once its comparison lands, after the page has loaded. */
  var rows = given && Array.isArray(given.report) ? given.report.map(String) : [];
  function onReport(g, line) {
    if (g !== gen) return;
    rows.push(String(line));
    if (rows.length > 20) rows = rows.slice(-20);
    tell({ report: true });
  }

  /* What the storage line says: the stage, the last comparison in words, and the slowest hold of the session before. */
  function status() {
    var last = null;
    for (var i = rows.length - 1; i >= 0 && !last; i--) {
      try { var r = JSON.parse(rows[i]); if (r && typeof r === 'object') last = r; } catch (e) {}
    }
    var slowest = null;
    var holds = last && last.last && last.last.holds;
    if (holds && typeof holds === 'object') {
      Object.keys(holds).forEach(function (name) {
        var ms = Number(holds[name] && holds[name].longest) || 0;
        if (!slowest || ms > slowest.ms) slowest = { action: name, ms: ms };
      });
    }
    return { mode: mode, wired: wired, copying: copying, offered: !!(given && given.offered), stalled: stalled, down: down,
      spareLive: spareLive, spareWhy: spareWhy, said: last && typeof last.said === 'string' ? last.said : null,
      card: last && typeof last.card === 'string' ? last.card : null,
      at: last && last.at ? Number(last.at) : 0, slowest: slowest };
  }

  var api = {
    getItem: getItem,
    setItem: setItem,
    removeItem: removeItem,
    key: key,
    keys: keys,
    clear: clear,
    bytes: bytes,
    cap: function () { return cap; },
    wall: function () { return WALL_SAID[mode]; },
    settled: settled,
    post: post,
    isFree: function (action) { return FREE[action] === 1; },
    onChange: function (fn) { if (typeof fn === 'function') listeners.push(fn); },
    status: status,
    _report: onReport,
    _durable: onDurable,
    _stalled: onStalled,
    _down: onDown,
    /* For the report and the tests: nothing here is a value. */
    _state: function () {
      return { mode: mode, gen: gen, wired: wired, copying: copying, seq: seq, durable: durable, tomb: tomb,
        spareLive: spareLive, spareWhy: spareWhy, stalled: stalled, down: down, waiting: waiters.length, open: open ? open.size : 0,
        report: report.slice(), measured: Object.assign({}, measured), offered: !!(given && given.offered) };
    },
    MODE: mode,
    REFUSED: REFUSED,
    FREE: Object.keys(FREE)
  };
  Object.defineProperty(api, 'length', { get: length, enumerable: true });
  w.FoxyStore = api;
})();
