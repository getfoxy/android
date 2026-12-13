'use strict';
/* flows-quote-keys.test.js — an invoice's NUT-20 key from the words (iOS Build 33, Android P2b of the Build 34 catch-up).
 *
 * The page's own cases from iOS tests/receive-keys.js, on the fake host: p2pkReserve, p2pkPubkeys and p2pkKey with
 * `use: "quote"` answer quote keys from their own index and say `"use":"quote"`, so the page makes its invoices' keys
 * from the words (primeQuoteKeys), and a phone with the words and nothing else finds a paid invoice's key by walking the
 * quote path and claims it (claimQuoteFromWords). The lock keys' index is never touched by any of it. Android's own
 * answers (byte for byte as iOS's, its vectors, the index file and its limits) are app/src/test's (P2PKTest,
 * CounterStoreTest, SeedActionsTest, SeedBridgeTest, SeedOrderVectorsTest).
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract), and the record of
 * what the flows posted for the coverage check, are lib/flows.js's.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow, askAsPage } = require('../lib/flows');

record(__filename);

const read = (s, key, dflt) => { try { const v = JSON.parse(s.window.FoxyStore.getItem(key)); return v === null ? dflt : v; } catch (e) { return dflt; } };
/* The page's background top-ups done: both pools full (primeLocks resolves once the lock pool is, and starts the quote keys
 * after it), and neither index moved for a second (twenty looks 50 ms apart). */
async function settled(s) {
  await s.W.primeLocks();
  await s.W.primeQuoteKeys();
  let last = null;
  let still = 0;
  await s.until(() => {
    const now = s.host.state.p2pkNext + '/' + s.host.state.p2pkQuoteNext;
    still = now === last ? still + 1 : 0;
    last = now;
    return still >= 20;
  }, 30000, 'the key pools settled');
}
const answeredWithUse = (s, name) => s.host.answered.filter((a) => a[0] === name && a[1] && JSON.parse(a[1]).use === 'quote').length;

test('quote keys: an invoice\'s key is a quote key from its own index, and the words find it again', async () => {
  await flow({ seed: true, tor: 'up', nut20: true }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    await settled(s); // the connect's own lock-pool top-up done first, so it cannot land between the readings below
    const locksBefore = s.host.state.p2pkNext;

    // made ahead: a peek that says "quote", then four from the quote keys' own index, each private half checked
    assert.equal(await W.primeQuoteKeys(), 4, 'four quote keys made ahead');
    assert.equal(W.quoteKeysReady(), 4);
    assert.ok(answeredWithUse(s, 'p2pkReserve') >= 2, 'the peek and the reservation said "quote"');
    assert.ok(answeredWithUse(s, 'p2pkKey') >= 4, 'and every private half did');
    assert.equal(s.host.state.p2pkNext, locksBefore, 'no lock index spent on quote keys');
    const pool = read(s, 'foxy.quote.keypool', []);
    assert.deepEqual(pool.map((k) => k.i), [locksBefore, locksBefore + 1, locksBefore + 2, locksBefore + 3],
      'none made before: the quote keys start at the lock keys\' next');

    // an invoice takes the first: its record names the index and derivation, and the mint holds the quote to that key
    const inv = await W.invoice(64, 'quote keys');
    const rec = read(s, 'foxy.cashu.quotes', []).filter((e) => e && e.quote === inv.hash)[0];
    assert.ok(rec && rec.qk === pool[0].i && rec.qkv === 1 && rec.pubkey === pool[0].pub, 'the invoice\'s key is the pool\'s first');
    assert.equal(s.host.mint.quotes[inv.hash].pubkey, rec.pubkey, 'the mint\'s quote is locked to it');

    // the phone's data lost: no record of the invoice, no history row to hint its index, a new phone's index files
    s.window.FoxyStore.setItem('foxy.cashu.quotes', '[]');
    s.window.FoxyStore.setItem('foxy.cashu.log', JSON.stringify(read(s, 'foxy.cashu.log', []).filter((e) => !(e && Number.isInteger(e.qk)))));
    s.window.FoxyStore.setItem('foxy.quote.keypool', '[]');
    s.host.state.p2pkQuoteNext = null;
    s.host.state.p2pkNext = 0;
    const walksBefore = s.host.asked.get('p2pkPubkeys') || 0;
    const got = await W.claimQuoteFromWords(W.mintUrl, inv.hash, { span: 600 });
    assert.deepEqual(JSON.parse(JSON.stringify(got)), { state: 'claimed', sats: 64 }, 'the words claim the paid invoice by its id');
    assert.ok((s.host.asked.get('p2pkPubkeys') || 0) > walksBefore, 'found by a walk of the quote path');
    assert.ok(answeredWithUse(s, 'p2pkPubkeys') > 0, 'whose answers said "quote"');
    assert.equal(s.host.state.p2pkQuoteNext, rec.qk + 1, 'the next invoice takes a key past the one found');
    assert.equal(s.host.state.p2pkNext, 0, 'and the lock keys\' index is where the new phone had it');
    assert.deepEqual(JSON.parse(JSON.stringify(await W.claimQuoteFromWords(W.mintUrl, inv.hash, { span: 600 }))), { state: 'issued', sats: 0 }, 'asked again: given out');
  });
});

test('quote keys: a `use` the phone does not know is refused, never read as a lock', async () => {
  await flow({ seed: true, tor: 'up' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // The connect tops the lock pool up (and then the quote keys) in the background, and that moves both indexes on its own
    // time: let it finish first, so what is compared below is the refused asks' doing only. (Under load the top-up could
    // land between the reading before and the one after, and the test failed with nothing wrong.)
    await settled(s);
    const before = [s.host.state.p2pkNext, s.host.state.p2pkQuoteNext];
    const reservesBefore = s.host.answered.filter((a) => a[0] === 'p2pkReserve' && !a[2]).length;
    for (const [action, extra] of [['p2pkReserve', { count: 1 }], ['p2pkPubkeys', { start: 0, count: 1 }], ['p2pkKey', { index: 0 }]]) {
      await assert.rejects(askAsPage(s, action, Object.assign({ use: 'Quote' }, extra)), /bad request/, action);
    }
    assert.equal(s.host.answered.filter((a) => a[0] === 'p2pkReserve' && !a[2]).length, reservesBefore, 'no reservation answered meanwhile');
    assert.deepEqual([s.host.state.p2pkNext, s.host.state.p2pkQuoteNext], before, 'nothing moved');
    const lock = JSON.parse(await askAsPage(s, 'p2pkReserve', { count: 0, use: 'lock' }));
    assert.equal(lock.use, undefined, 'a lock key\'s answer is as it was');
    const quote = JSON.parse(await askAsPage(s, 'p2pkReserve', { count: 0, use: 'quote' }));
    assert.equal(quote.use, 'quote');
  });
});
