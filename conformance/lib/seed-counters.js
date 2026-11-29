'use strict';
/* seed-counters.js — the phone's counter rules a seed adoption runs through, as Android's keychain has them, so the
 * conformance host answers seedAdopt, restoreSecrets and counterSnapshot as the phone does and the page-level attacks
 * on an adoption (a mint's made-up restore answers, a page that lies in `counters` or `reach`, more ids than the file
 * holds) can be replayed against the pinned page. Test-only; nothing here ships.
 *
 *   keychain/CounterRules.kt      slot, MOST_KEYSETS, ceiling, capped
 *   keychain/RestoreWindow.kt     savedSeedAllowed, candidateAllowed, countersBySlot, adoptedCounters (both forms)
 *   keychain/SeedCandidates.kt    serve (the served end per slot, the first id served for it, the 256 cap)
 *   keychain/CounterStore.kt      raise, raiseReach (per slot, at most 256 slots, never lowered)
 *   bridge/SeedBridge.kt          seedAdoptCountersCheck (at most 4096 ids, 00/01 hex ids, safe integers)
 *
 * Numbers are BigInt inside, so 2^53 and the 00 index arithmetic are exact. */

const MOST_KEYSETS = 256;
const MOST_ADOPT_COUNTERS_READ = 4096;
const BEYOND = 1000n;
const CANDIDATE_CAP = 20000n;
const MAX_SAFE = BigInt(Number.MAX_SAFE_INTEGER);

function version(id) {
  if (typeof id !== 'string' || !/^[0-9a-fA-F]+$/.test(id)) return null;
  if (id.length === 16 && id.startsWith('00')) return 0;
  if (id.length === 66 && id.startsWith('01')) return 1;
  return null;
}

/* `00:<index>` for a 00 keyset (the id as a number mod 2^31 - 1), the lowercased id for a 01 keyset, null otherwise. */
function slot(id) {
  const v = version(id);
  if (v === 0) return '00:' + (BigInt('0x' + id) % 0x7fffffffn).toString();
  if (v === 1) return id.toLowerCase();
  return null;
}

const ceiling = (v) => (v === 0 ? 1n << 31n : 1n << 53n);
const capped = (value, v) => (value < ceiling(v) ? value : ceiling(v));
const big = (n) => BigInt(n);

/* The stored id with the same slot if there is one, else the id lowercased (CounterRules.storedKey). */
function storedKey(id, keys) {
  const low = id.toLowerCase();
  const want = slot(low);
  if (want === null || version(low) === 1) return low;
  for (const k of keys) if (slot(k) === want) return k;
  return low;
}

/* SeedBridge.seedAdoptCountersCheck: null for "bad request", else one per slot and the 256 highest. */
function adoptCheck(given) {
  if (given === null || typeof given !== 'object' || Array.isArray(given)) return null;
  const entries = Object.entries(given);
  if (entries.length > MOST_ADOPT_COUNTERS_READ) return null;
  const out = new Map();
  for (const [id, value] of entries) {
    if (version(id) === null) return null;
    if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) return null;
    const k = id.toLowerCase();
    out.set(k, out.has(k) ? (out.get(k) > big(value) ? out.get(k) : big(value)) : big(value));
  }
  return countersBySlot(out, MOST_KEYSETS);
}

/* RestoreWindow.countersBySlot: the highest per slot (a tie keeps the smaller id), then the `most` highest by value, then id. */
function countersBySlot(given, most) {
  const best = new Map();
  for (const [id, n] of given) {
    const s = slot(id);
    if (s === null) continue;
    const low = id.toLowerCase();
    const had = best.get(s);
    if (had && (had[1] > n || (had[1] === n && had[0] <= low))) continue;
    best.set(s, [low, n]);
  }
  const top = [...best.values()].sort((a, b) => (a[1] === b[1] ? (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0) : a[1] > b[1] ? -1 : 1));
  return new Map(top.slice(0, Math.max(0, most)));
}

/* RestoreWindow.adoptedCounters: with `proved`, each named id to its value but no further than its slot was served;
 * without, every served id to its end less 1000. */
function adoptedCounters(servedEnds, proved) {
  if (proved === undefined) {
    const out = new Map();
    for (const [id, end] of servedEnds) out.set(id, end > BEYOND ? end - BEYOND : 0n);
    return out;
  }
  const bySlot = new Map();
  for (const [id, end] of servedEnds) {
    const s = slot(id);
    if (s === null) continue;
    bySlot.set(s, bySlot.has(s) && bySlot.get(s) > end ? bySlot.get(s) : end);
  }
  const out = new Map();
  for (const [id, value] of proved) {
    const s = slot(id);
    if (s === null || !bySlot.has(s)) continue;
    const end = bySlot.get(s);
    const to = value < end ? value : end;
    const low = id.toLowerCase();
    if (to > 0n) out.set(low, out.has(low) && out.get(low) > to ? out.get(low) : to);
  }
  return out;
}

function savedSeedAllowed(start, count, next) {
  if (count <= 0n || start < 0n) return false;
  return start + count <= next + BEYOND;
}

function candidateAllowed(start, count, servedEnd) {
  if (count <= 0n || start < 0n) return false;
  return start + count <= CANDIDATE_CAP && start <= servedEnd + BEYOND;
}

/* The phone's side: `counters` the host's own map (stored id -> Number, which the host's other counter actions move too),
 * the reach by slot, and per candidate the served end per slot. */
function makeCounters(counters) {
  const reach = new Map();
  const candidates = new Map();
  const self = {
    counters, reach, candidates,
    next(id) { return big(counters.get(storedKey(id, counters.keys())) || 0); },
    reachOf(id) { const s = slot(id); return (s !== null && reach.get(s)) || 0n; },
    /* CounterStore.raise: never lowered, capped at the ceiling; a new keyset past 256 is refused ("too many keysets"). */
    raise(ends) {
      const sorted = [...ends].sort((a, b) => (a[0] < b[0] ? -1 : 1));
      const next = new Map([...counters].map(([k, v]) => [k, big(v)]));
      for (const [id, end] of sorted) {
        const v = version(id);
        if (v === null || end <= 0n) continue;
        const k = storedKey(id, next.keys());
        if (!next.has(k) && next.size >= MOST_KEYSETS) throw new Error('too many keysets');
        const to = capped(end, v);
        next.set(k, next.has(k) && next.get(k) > to ? next.get(k) : to);
      }
      counters.clear();
      for (const [k, v] of next) counters.set(k, Number(v));
    },
    /* CounterStore.raiseReach: per slot, ids in sorted order, a new slot past 256 left out, never lowered. */
    raiseReach(ends) {
      const sorted = [...ends].sort((a, b) => (a[0] < b[0] ? -1 : 1));
      for (const [id, end] of sorted) {
        const s = slot(id), v = version(id);
        if (s === null || v === null || end <= 0n) continue;
        if (!reach.has(s) && reach.size >= MOST_KEYSETS) continue;
        const to = capped(end, v);
        reach.set(s, reach.has(s) && reach.get(s) > to ? reach.get(s) : to);
      }
    },
    /* The seed changed: the old counters, lock-key index and reach go aside together (CounterStore.moveAside). */
    setAside() { counters.clear(); reach.clear(); },
    /* SeedCandidates.serve: an error text, or null and the served end noted. */
    serve(candidate, id, start, count) {
      const c = candidates.get(candidate);
      if (!c) return 'unknown candidate';
      const s = slot(id);
      if (s === null) return 'outside the restore window';
      const before = c.get(s);
      if (!before && c.size >= MOST_KEYSETS) return 'too many keysets';
      const served = before ? before[1] : 0n;
      if (!candidateAllowed(start, count, served)) return 'outside the restore window';
      c.set(s, [before ? before[0] : id.toLowerCase(), served > start + count ? served : start + count]);
      return null;
    },
    servedEnds(candidate) {
      const c = candidates.get(candidate);
      return new Map(c ? [...c.values()] : []);
    },
    /* The saved seed: as far as the counter, or as far as an adopted restore read, and 1000 past it. */
    savedSeedAllowed(id, start, count) {
      const n = self.next(id), r = self.reachOf(id);
      return savedSeedAllowed(start, count, n > r ? n : r);
    },
    /* SeedActions.adopt after the input checks: `same` is whether the typed words are the saved seed's. */
    adopt(candidate, provedCounters, provedReach, same) {
      if (!candidates.has(candidate)) return 'unknown candidate';
      const ends = self.servedEnds(candidate);
      const reachTo = adoptedCounters(ends, provedReach || new Map());
      const served = provedCounters ? adoptedCounters(ends, provedCounters) : adoptedCounters(ends);
      if (!same) self.setAside();
      self.raise(served);
      self.raiseReach(reachTo);
      return null;
    },
    snapshot() {
      const num = (m) => Object.fromEntries([...m].map(([k, v]) => [k, Number(v)]));
      return { counters: num(counters), reach: num(reach) };
    },
  };
  return self;
}

module.exports = { makeCounters, adoptCheck, countersBySlot, adoptedCounters, slot, storedKey, MOST_KEYSETS, MOST_ADOPT_COUNTERS_READ, BEYOND, CANDIDATE_CAP, MAX_SAFE };
