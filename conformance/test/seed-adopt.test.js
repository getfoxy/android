'use strict';
/* seed-adopt.test.js — seedAdopt's counters and reach, as the phone takes them, replayed against the host's model
 * (lib/seed-counters.js) and the pinned page.
 *
 * The page-level attacks on an adoption, from the reviews of iOS b19/money and the Android catch-up (R6, N8, X1, X2,
 * 2026-11-20): a mint that answers a restore with signatures it never made walks typed words to 20,000; a page that
 * names counters or a reach past what was served; more ids than the counter file holds; two ids of one derivation
 * path. Each is replayed here as the page (or a script in it) would post it, and the phone's answer and its counters
 * are held to Android's rules, which the input checks share with iOS byte for byte (the Swift answers to the same 31
 * bodies, cut unchanged from NativeSeedBridge.swift at 4c4be9c7, are app/src/test/resources/fixtures/
 * seed-adopt-bodies.swift.txt). */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const { makeHost } = require('../lib/host');
const { adoptCheck } = require('../lib/seed-counters');
const { flow, record, fundedWallet } = require('../lib/flows');

record(__filename);

const A = '009a1f293253e41e', B = '0000000033882270', V = '01' + 'ab'.repeat(32);
const big = (n) => { const o = {}; for (let i = 0; i < n; i++) o['01' + i.toString(16).padStart(64, '0')] = i + 1; return o; };

/* The review's 31 bodies (Local/reports/redteam-2026-11-20/android/p1-money/gen-adopt-bodies.js), as JSON text. */
function bodies() {
  const L = [];
  const c = (o) => L.push(JSON.stringify(o));
  const one = (k, v) => ({ [k]: v });
  c({ candidate: 'x' });
  c({ candidate: 'x', counters: {} });
  c({ candidate: 'x', counters: null });
  c({ candidate: 'x', counters: [] });
  c({ candidate: 'x', counters: one(A, 9007199254740991) });
  for (const raw of ['9007199254740992', '9007199254740993', '-0', '1.5', '1.0', '1e3', '1e21', '-1']) L.push(`{"candidate":"x","counters":{"${A}":${raw}}}`);
  c({ candidate: 'x', counters: one(A, '5') });
  c({ candidate: 'x', counters: one(A, true) });
  c({ candidate: 'x', counters: one(A, null) });
  c({ candidate: 'x', counters: one('02' + A.slice(2), 5) });
  c({ candidate: 'x', counters: one(A.slice(0, 15), 5) });
  c({ candidate: 'x', counters: { [A.toUpperCase()]: 5, [A]: 7 } });
  c({ candidate: 'x', counters: { [A]: 5, [B]: 9, [V]: 3 } });
  c({ candidate: 'x', counters: one(V.toUpperCase(), 3) });
  c({ candidate: 'x', counters: big(4096) });
  c({ candidate: 'x', counters: big(4097) });
  c({ candidate: 'x', counters: big(300) });
  c({ candidate: 'x', counters: one(A, 5), reach: null });
  c({ candidate: 'x', counters: one(A, 5), reach: [] });
  c({ candidate: 'x', counters: one(A, 5), reach: {} });
  c({ candidate: 'x', counters: one(A, 5), reach: { [A]: 9007199254740991, [V]: 20000 } });
  c({ candidate: 'x', reach: one(A, 20000) });
  c({ candidate: 'x', counters: one(A, 5), reach: big(4097) });
  c({ candidate: 'x', counters: one(A, 5), reach: one('zz', 1) });
  return L;
}

/* As the review's probes print a check: `ok{<first 6 of each id>…=n,…}#size` (sorted by id) or `refuse(bad request)`. */
function show(map) {
  if (!map) return 'refuse(bad request)';
  const keys = [...map.keys()].sort();
  return 'ok{' + keys.map((k) => k.slice(0, 6) + '…=' + map.get(k)).join(',') + '}#' + keys.length;
}

test('the input checks: the 31 bodies answered as iOS 4c4be9c7 and Android answer them, line for line', () => {
  const swift = fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'test', 'resources', 'fixtures', 'seed-adopt-bodies.swift.txt'), 'utf8').trim().split('\n');
  const mine = bodies().map((text) => {
    const b = JSON.parse(text);
    return ['counters', 'reach'].map((k) => k + ':' + (k in b ? show(adoptCheck(b[k])) : 'absent')).join(' ');
  });
  assert.equal(mine.length, swift.length);
  mine.forEach((line, i) => assert.equal(line, swift[i], 'body ' + (i + 1) + ': ' + bodies()[i].slice(0, 120)));
});

/* A host whose typed words are walked from 0 to `to` on keyset `id` (a mint answering made-up signatures keeps the
 * page's scan going that far). */
function walked(o, id, to) {
  const host = makeHost(o || {});
  const [enter] = host.answer.seedEnter();
  const candidate = JSON.parse(enter).candidate;
  for (let s = 0; s < to; s += 1000) {
    const [, err] = host.answer.restoreSecrets({ keysetId: id, start: s, count: 1000, candidate });
    assert.equal(err, null, 'served at ' + s);
  }
  return { host, candidate };
}
const adopt = (host, body) => host.answer.seedAdopt(body);
const snap = (host) => JSON.parse(host.answer.counterSnapshot()[0]);

test('R6: a walk pushed to 20,000 by made-up answers raises the counter to what the page proved, not 19,000', () => {
  const { host, candidate } = walked({ typedOther: true }, V, 20000);
  host.state.counters.set(A, 5000);
  const [text, err] = adopt(host, { candidate, counters: { [V]: 900 }, reach: { [V]: 1200 } });
  assert.equal(err, null);
  assert.deepEqual(JSON.parse(text), { adopted: true });
  assert.deepEqual(snap(host), { counters: { [V]: 900 }, reach: { [V]: 1200 } }, "the old seed's 5,000 went aside; the page's proved 900");
  // without counters (an older page): every served slot to its end less 1,000, as the phone always did
  const old = walked({ typedOther: true }, V, 20000);
  adopt(old.host, { candidate: old.candidate });
  assert.equal(snap(old.host).counters[V], 19000);
});

test('X1: a page that lies in counters and reach is held to the end each slot was served', () => {
  const { host, candidate } = walked({}, V, 3000);
  const most = Number.MAX_SAFE_INTEGER;
  const [text] = adopt(host, { candidate, counters: { [V]: most, [A]: most }, reach: { [V]: most, [A]: most } });
  assert.deepEqual(JSON.parse(text), { adopted: false, same: true });
  assert.deepEqual(snap(host), { counters: { [V]: 3000 }, reach: { [V]: 3000 } }, 'served to 3,000; A was never served');
  // and the saved seed may then be read 1,000 past that reach, no further
  assert.equal(host.answer.restoreSecrets({ keysetId: V, start: 3900, count: 100 })[1], null);
  assert.equal(host.answer.restoreSecrets({ keysetId: V, start: 3901, count: 100 })[1], 'outside the restore window');
});

test('N8: more ids than the counter file holds never refuse the adoption, and only served slots move', () => {
  const { host, candidate } = walked({}, '01' + (4095).toString(16).padStart(64, '0'), 2000);
  assert.equal(adopt(host, { candidate, counters: big(4097) })[1], 'bad request', 'over 4,096 ids read');
  const [text, err] = adopt(host, { candidate, counters: big(4096), reach: big(4096) });
  assert.equal(err, null);
  assert.deepEqual(JSON.parse(text), { adopted: false, same: true });
  const id = '01' + (4095).toString(16).padStart(64, '0');
  assert.deepEqual(snap(host), { counters: { [id]: 2000 }, reach: { [id]: 2000 } }, 'the 256 highest kept, and of those only the one served raised (4,096 cut to its 2,000)');
});

test('the slot merge: two ids of one 00 derivation path are one counter, the higher kept', () => {
  // A and B are both 00 ids whose index (id mod 2^31 - 1) is the same
  const { host, candidate } = walked({}, A, 1000);
  adopt(host, { candidate, counters: { [A]: 5, [B]: 9 } });
  assert.deepEqual(snap(host).counters, { [B]: 9 }, 'B named the higher, and its slot was served through A');
  assert.equal(host.answer.restoreSecrets({ keysetId: B, start: 1000, count: 10, candidate })[1], null, 'B continues where A was served');
});

test('the candidate window: from 0, 1,000 past the furthest served, none past 20,000, 256 slots', () => {
  const host = makeHost({});
  const candidate = JSON.parse(host.answer.seedEnter()[0]).candidate;
  const ask = (id, start, count) => host.answer.restoreSecrets({ keysetId: id, start, count, candidate })[1];
  assert.equal(ask(V, 1001, 1), 'outside the restore window');
  assert.equal(ask(V, 1000, 1), null);
  assert.equal(ask(V, 19999, 2), 'outside the restore window');
  for (let i = 0; i < 255; i++) assert.equal(ask('01' + i.toString(16).padStart(64, '0'), 0, 1), null);
  assert.equal(ask('01' + (999).toString(16).padStart(64, '0'), 0, 1), 'too many keysets');
  assert.equal(ask(V, 0, 1), null, 'a slot already served is served again');
});

/* R6 at the page: typed words scanned at a mint whose keyset this phone never used, which answers every output with a
 * signature it never made (no proof). The walk goes to 20,000, as far as the phone serves typed words; the page's rule
 * (13-restore `finish`) moves the counter at most 900 past the last proved signature where nothing shows the keyset is
 * the mint's own, and names no reach; the phone takes that, not the served end less 1,000. */
test('the page itself: a scan of typed words at a mint that makes up restore answers, adopted, raises only what the page can stand behind', { timeout: 600000 }, async () => {
  await flow({ seed: true, tor: 'up', typedOther: true }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    s.host.mint.lies.restore = true;
    const candidate = await W.enterSeedNative();
    const found = await W.scanSeed({ candidate }, [W.mintUrl]);
    await W.adoptScan(found, { candidate }).catch(() => {});
    const posted = s.host.posted.filter((m) => m.action === 'seedAdopt');
    assert.equal(posted.length, 1, 'one adoption asked');
    const id = s.host.mint.id;
    assert.equal(s.host.state.seedCounters.servedEnds(candidate).get(id), 20000n, 'the made-up answers walked the words to 20,000');
    assert.deepEqual(posted[0].counters, { [id]: 900 }, 'the page names 900, past no proved signature');
    assert.deepEqual(posted[0].reach, {}, 'and no reach: nothing was proved');
    assert.deepEqual(snap(s.host), { counters: { [id]: 900 }, reach: {} }, 'the phone raised to 900, not 19,000, and widened nothing');
  });
});

/* L1 (review 2026-11-20 android-2): every answer the vault gives when it would not answer before seedAdopt's write
 * (app/src/test/resources/fixtures/keychain-not-written.json, which KeychainNothingWrittenTest holds to SeedVault.kt) is
 * one the pinned page takes as nothing replaced: the person is told the words were not saved, the flag goes, and no
 * proof is marked imported. The wording before L1, a bracket inside the brackets, is the control: the page took it as
 * maybe written. */
test('L1: every keychain refusal before the write is taken by the page as nothing written; the old wording was not', async () => {
  const F = require('../../app/src/test/resources/fixtures/keychain-not-written.json');
  let why = null;
  await flow({ seed: true, tor: 'up', typedOther: true, answers: { seedAdopt: () => [null, why] } }, async (s) => {
    const W = s.W, store = s.window.FoxyStore;
    await s.until(() => W.connected === true, 30000, 'connected');
    const adopt = async () => {
      const candidate = await W.enterSeedNative();
      const row = { state: 'done', url: W.mintUrl, proofs: [], counters: {} };
      return W.adoptScan([row], { candidate, overwrite: true }).then(() => 'adopted', (e) => String(e && e.message));
    };
    const marked = () => store.getItem('foxy.cashu.imported');
    for (const answer of F.answers) {
      why = answer;
      const before = marked();
      const said = await adopt();
      assert.equal(said, 'Those words were not saved, so nothing was restored. (' + answer + ')', answer);
      assert.equal(store.getItem('foxy.seed.replacing'), null, 'the flag goes: ' + answer);
      assert.equal(marked(), before, 'nothing marked: ' + answer);
    }
    for (const answer of F.notThese) {
      why = answer;
      const said = await adopt();
      assert.ok(said.startsWith('Those words may have been saved'), 'the control: ' + said);
      assert.notEqual(store.getItem('foxy.seed.replacing'), null, 'the flag kept for the next restore');
    }
  });
});
