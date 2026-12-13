/* foxy-store.js — the page's store, over the native file (Foxy/WebStore/NativeStore.swift).
 *
 * window.FoxyStore keeps localStorage's own contract, synchronously:
 * getItem, setItem, removeItem, key, length, plus keys() and clear(), and
 * setItem throws when there is no room, as localStorage does. Nothing in the
 * wallet becomes asynchronous except the moment something leaves the phone.
 *
 * The file is the wallet's only store. The page's view is given by `.store.js`;
 * every write is applied to the view at once (the next line reads it back) and
 * joins the open batch. The batch is posted to native as one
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
 * page that is no longer the one loaded (StoreGate.swift).
 *
 * WebKit's own localStorage is never read or written in the app. A page with
 * no native side at all (a browser, a test with no bridge) is plain
 * localStorage (MODE 0). A page with the app's bridge that was not given its
 * store refuses to start: never an empty view, which would look like a new
 * install and write over the wallet. The words an old install kept in the page
 * (foxy.seed.v1) never join a batch: the words never cross the bridge.
 */
(function () {
  'use strict';
  var w = window;
  if (w.FoxyStore) return;

  /* Equal to StoreGate.free (tests/store-page.js holds the two to tests/fixtures/native-store.json). */
  var FREE = {
    storePut: 1, log: 1, covered: 1, fieldLog: 1, fieldLogClear: 1, scan: 1, clipboard: 1, biometric: 1, isDebug: 1,
    seedStatus: 1, counterReserve: 1, counterReserveAt: 1, counterSnapshot: 1, p2pkReserve: 1, p2pkPubkeys: 1,
    previewStart: 1, previewStop: 1, nameFieldStart: 1, nameFieldStop: 1, awake: 1, shakeStart: 1, shakeStop: 1
  };
  var REFUSED = 'Foxy could not save to this phone, so nothing was sent.';
  var NEVER_COPIED = { 'foxy.seed.v1': 1, 'foxy.seed.v1.toPhone': 1 };
  /* The store's reserve (build/wallet/01, RESERVE_KEY): counted here against the wall like any row, and spent and grown
   * back as it always was, but never sent to the file (PERF-APP-03). It is 768 KB of one letter, made again at every
   * launch (`growReserve`): kept in the file, it was written, hashed, read back twice and carried in `.store.js` to be
   * parsed at every launch, for nothing a launch did not make again. A row an earlier build left is removed. */
  var PAGE_ONLY = { 'foxy.store.reserve': 1 };
  var MiB = 1024 * 1024;
  var CAP = 32 * MiB;
  var WALL = 36 * MiB;
  var VALUE_WALL = 10 * MiB;

  /* As WebKit counts a string against its quota: one byte a character when every
   * character is at or below U+00FF, else two (build/wallet/01, `webkitBytes`). */
  var WIDE_CHAR = /[^\u0000-ÿ]/;
  function counted(s) { return s.length * (WIDE_CHAR.test(s) ? 2 : 1); }

  function handler() {
    return w.webkit && w.webkit.messageHandlers && w.webkit.messageHandlers.foxy;
  }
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
  var gen = boot && typeof boot.gen === 'number' ? boot.gen : 0;
  var wired = !!(boot && boot.mode === 3 && gen > 0);
  if (!wired && (boot || handler())) {
    // the app's page with no store: never started on an empty view or on WebKit's store
    w.__foxyStoreFailed = 'the store was not given to the page';
    throw new Error('[foxy] ' + w.__foxyStoreFailed);
  }
  if (wired && (!given || given.mode !== 3 || given.gen !== gen || !Array.isArray(given.data))) {
    w.__foxyStoreFailed = 'the store was not given to the page';
    throw new Error('[foxy] ' + w.__foxyStoreFailed);
  }
  var mode = wired ? 3 : 0;
  var cap = given && given.cap > 0 ? given.cap : CAP;

  /* ---- MODE 0: no native side (a browser, a test): plain localStorage ---- */

  if (mode === 0) {
    var plain = null;
    try { plain = w.localStorage; } catch (e) { plain = null; }
    var ls = function () { if (!plain) throw new Error('[foxy] there is no store here'); return plain; };
    var plainApi = {
      getItem: function (k) { return ls().getItem(String(k)); },
      setItem: function (k, v) { ls().setItem(String(k), String(v)); },
      removeItem: function (k) { ls().removeItem(String(k)); },
      key: function (i) { return ls().key(Number(i)); },
      keys: function () {
        var out = [], s = ls();
        for (var i = 0; i < s.length; i++) { var k = s.key(i); if (k !== null && k !== undefined) out.push(k); }
        return out;
      },
      clear: function () { var all = plainApi.keys(); for (var i = 0; i < all.length; i++) ls().removeItem(all[i]); },
      bytes: function () {
        var n = 0, s = ls();
        try {
          for (var i = 0; i < s.length; i++) {
            var k = s.key(i);
            if (k === null || k === undefined) continue;
            n += counted(String(k)) + counted(s.getItem(k) || '');
          }
        } catch (e) {}
        return n;
      },
      cap: function () { return Math.round(4.5 * MiB); },
      wall: function () { return 5 * MiB; },
      settled: function () { return Promise.resolve(); },
      post: function (msg) { var mh = handler(); if (!mh) throw new Error('This needs the app.'); mh.postMessage(msg); },
      isFree: function (action) { return FREE[action] === 1; },
      onChange: function () {},
      status: function () { return { mode: 0, wired: false, stalled: false, down: null, said: null, at: 0, slowest: null }; },
      _report: function () {}, _durable: function () {}, _stalled: function () {}, _down: function () {},
      _state: function () {
        return { mode: 0, gen: 0, wired: false, seq: 0, durable: 0, stalled: false, down: null, waiting: 0, open: 0,
          report: [], measured: { posts: 0, postLongestMs: 0, batches: 0, batchLongestMs: 0, opsSent: 0 } };
      },
      MODE: 0,
      REFUSED: REFUSED,
      FREE: Object.keys(FREE)
    };
    Object.defineProperty(plainApi, 'length', { get: function () { return ls().length; }, enumerable: true });
    w.FoxyStore = plainApi;
    return;
  }

  /* ---- the view ---- */

  var view = new Map(), sizes = new Map(), total = 0;
  var leftInFile = [];
  for (var i = 0; i < given.data.length; i++) {
    var kv = given.data[i];
    var k0 = String(kv[0]), v0 = String(kv[1]);
    if (NEVER_COPIED[k0] === 1) continue;
    if (PAGE_ONLY[k0] === 1) { leftInFile.push(k0); continue; }
    view.set(k0, v0);
    var n0 = counted(k0) + counted(v0);
    sizes.set(k0, n0);
    total += n0;
  }

  /* ---- the batch ---- */

  var seq = 0, durable = 0, open = null, scheduled = false;
  var down = null;
  /* A page loaded while the store cannot save starts knowing it: from its own `.store.js`, and from the word native
   * leaves on the window whenever a stall begins or ends (StoreLink.tellStalled), which is the later of the two. */
  var stalled = !!(given && given.stalled === true);
  var stallSaid = w.__foxyStoreStall;
  if (Array.isArray(stallSaid) && stallSaid[0] === gen) stalled = stallSaid[1] === true;
  var waiters = [];
  var listeners = [];
  var measured = { posts: 0, postLongestMs: 0, batches: 0, batchLongestMs: 0, opsSent: 0, durableBatches: 0, durableMs: 0 };
  /* (Build 32) when each batch out was posted, by its seq, until native says it is durable: each batch's wait for its write, summed in
   * `measured.durableMs` (`durableBatches` of them), for the beta reports' `store.write` (backlog 576). Times only. */
  var postedAt = {};

  function join(k, v) {
    if (NEVER_COPIED[k] === 1 || PAGE_ONLY[k] === 1) return;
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
    postedAt[seq] = t;
    measured.batches += 1;
    measured.opsSent += ops.length;
    var mh = handler();
    if (mh) mh.postMessage({ action: 'storePut', id: 's' + gen + '.' + seq, gen: gen, seq: seq, ops: ops });
    var ms = now() - t;
    if (ms > measured.batchLongestMs) measured.batchLongestMs = ms;
  }

  // what an earlier build kept in the file of the page's own rows, taken out with the first batch
  for (var j = 0; j < leftInFile.length; j++) {
    if (!open) open = new Map();
    open.set(leftInFile[j], null);
    if (!scheduled) { scheduled = true; tick(flushTick); }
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

  var keyCache = null;
  function keyList() {
    if (!keyCache) keyCache = Array.from(view.keys());
    return keyCache;
  }

  function getItem(k) {
    k = String(k);
    return view.has(k) ? view.get(k) : null;
  }

  function setItem(k, v) {
    k = String(k); v = String(v);
    if (down) throw refused();
    var n = counted(k) + counted(v);
    if (counted(v) > VALUE_WALL) throw quota('One value is larger than this store holds.');
    var after = total - (sizes.get(k) || 0) + n;
    if (after > WALL) throw quota('The store is full.');
    if (!view.has(k)) keyCache = null;
    view.set(k, v);
    sizes.set(k, n);
    total = after;
    join(k, v);
  }

  function removeItem(k) {
    k = String(k);
    if (down) throw refused();
    if (view.has(k)) {
      keyCache = null;
      total -= sizes.get(k) || 0;
      view.delete(k);
      sizes.delete(k);
    }
    join(k, null);
  }

  function key(i) {
    i = Number(i);
    var list = keyList();
    return i >= 0 && i < list.length ? list[i] : null;
  }

  function length() { return keyList().length; }

  function keys() { return keyList().slice(); }

  function clear() {
    var all = keys();
    for (var i = 0; i < all.length; i++) removeItem(all[i]);
  }

  /* The counted size, for storeBytes, kept as each write is made. */
  function bytes() { return total; }

  /* Resolves when every write made so far is durable. Never rejects: stalled,
   * it waits; broken, the page is replaced. */
  function settled() {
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
    if (gated) {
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
    var was = durable, at = now();
    durable = Math.min(s, seq);
    for (var q = was + 1; q <= durable; q++) {
      if (postedAt[q] === undefined) continue;
      measured.durableBatches += 1;
      measured.durableMs += Math.max(0, at - postedAt[q]);
      delete postedAt[q];
    }
    release();
  }

  function onStalled(g, on) {
    if (g !== gen) return;
    stalled = !!on;
    tell({ stalled: stalled });
  }

  function onDown(g, why) {
    if (g !== gen) return;
    down = String(why || 'down');
    open = null;
    postedAt = {};
    tell({ down: down });
  }

  /* The launch's report rows (native's meta; JSON text, never a value or a whole key name), newest last. */
  var rows = given && Array.isArray(given.report) ? given.report.map(String) : [];
  function onReport(g, line) {
    if (g !== gen) return;
    rows.push(String(line));
    if (rows.length > 20) rows = rows.slice(-20);
    tell({ report: true });
  }

  /* What the storage line says: the last report row in words, and the slowest hold of the session before. */
  function status() {
    var last = null;
    for (var i = rows.length - 1; i >= 0 && !last; i--) {
      try { var r = JSON.parse(rows[i]); if (r && typeof r === 'object') last = r; } catch (e) {}
    }
    var slowest = null;
    var main = last && last.last && last.last.main;
    if (main && typeof main === 'object') slowest = { action: 'main', ms: Number(main.longest) || 0 };
    return { mode: mode, wired: wired, stalled: stalled, down: down,
      said: last && typeof last.said === 'string' ? last.said : null,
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
    wall: function () { return WALL; },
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
      return { mode: mode, gen: gen, wired: wired, seq: seq, durable: durable, stalled: stalled, down: down,
        waiting: waiters.length, open: open ? open.size : 0, report: rows.slice(), measured: Object.assign({}, measured) };
    },
    MODE: mode,
    REFUSED: REFUSED,
    FREE: Object.keys(FREE)
  };
  Object.defineProperty(api, 'length', { get: length, enumerable: true });
  w.FoxyStore = api;
})();
