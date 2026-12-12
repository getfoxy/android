'use strict';
/* flows-one-price.test.js — the one price (iOS Build 34, e542d7a2; Android P2c of the Build 34 catch-up) on the fake
 * host: at Forge, and since fe25a351 (528a200e) at every other mint too, the page asks the price action for one source by name, Flash's ("<usd> <seconds>", NetBridge `priceOne`,
 * PriceRules.flash) beside the market walk, and shows Flash's figure once the walk's young market figure is within 2% of it
 * (since d149cb04, iOS 9ada0268: the walk's answer is the check; mempool and Kraken are no longer asked by name in the round). With Tor off, once the person chose CONTINUE WITHOUT TOR, Flash is asked on the open connection
 * as every price is (keeper 2026-12-11, as iOS); with Tor not up and no such choice, nothing is asked and Flash's figure is
 * never shown. Android's own answers (the request's bytes,
 * the circuit, no redirect, the hostile answers) are app/src/test's (NetBridgeTest, PriceRulesTest).
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract) are lib/flows.js's. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');

record(__filename);

test('one price at Forge: Flash\'s figure, checked against the market walk\'s, is the one shown', async () => {
  await flow({ seed: true, tor: 'up' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(W.mintUrl, 'https://forge.flashapp.me');
    assert.equal(W.priceSource(), 'flash');
    await s.until(() => W._rateSrc === 'flash', 30000, 'Flash\'s price shown');
    assert.equal(W._rate, 65010.25, 'Flash\'s figure, from "<usd> <seconds>"');
    assert.equal(W._flash.verdict, 'ok', 'within 2% of the market sources');
    const texts = s.host.answered.filter((a) => a[0] === 'price').map((a) => a[1]);
    assert.ok(texts.some((t) => /^65010\.25 \d+$/.test(t)), 'Flash asked by name and answered with its time');
    assert.ok(texts.includes('65000.5'), 'the walk answered the market figure');
    // since d149cb04 (iOS 9ada0268, outside audit #2 low) the round is judged against the walk's own answer: mempool and
    // Kraken are not asked by name a second time in the same minute
    const named = s.host.posted.filter((m) => m.action === 'price' && m.source).map((m) => m.source);
    assert.deepEqual([...new Set(named)], ['flash'], 'only Flash asked by name');
  });
});

/* CONTINUE WITHOUT TOR chosen: Flash's figure is asked on the open connection and shown once checked (keeper 2026-12-11). */
async function withoutTor(mint) {
  await flow(Object.assign({ seed: true, tor: 'failed' }, mint ? { storage: { 'foxy.cashu.mint': JSON.stringify(mint) } } : {}), async (s) => {
    const W = s.W;
    s.host.state.unprotected = true;
    s.host.push('_privacy', { tor: 'failed', progress: 0, everUp: false, unprotected: true });
    await s.until(() => W._rateSrc === 'flash', 30000, 'Flash\'s price shown');
    assert.equal(W._rate, 65010.25);
    assert.equal(W._flash.verdict, 'ok', 'within 2% of the market sources');
    assert.ok(s.host.answered.some((a) => a[0] === 'price' && /^65010\.25 \d+$/.test(a[1])), 'Flash asked by name');
    assert.ok(!s.host.answered.some((a) => a[0] === 'price' && a[2]), 'nothing refused');
  });
}

/* Tor not up and CONTINUE WITHOUT TOR not chosen: no price leaves at all, and Flash's figure is never shown. */
async function torNotUp(mint) {
  await flow(Object.assign({ seed: true, tor: 'connecting' }, mint ? { storage: { 'foxy.cashu.mint': JSON.stringify(mint) } } : {}), async (s) => {
    const W = s.W;
    await s.settle(3000);
    assert.ok(!s.host.answered.some((a) => a[0] === 'price' && a[1]), 'no price answered with no route');
    assert.notEqual(W._rateSrc, 'flash');
    assert.equal(W._flash, null);
  });
}

test('one price at Forge: continuing without Tor, Flash\'s figure is asked on the open connection and shown', () => withoutTor(null));
test('one price at Forge: with Tor not up and no choice to continue without it, Flash is never asked', () => torNotUp(null));

/* Since fe25a351 (iOS 528a200e) Flash's price is the one at every mint, not Forge's alone: the same asks and the same
 * figure at a mint that is not Forge. Nothing native changed for it (NetBridge `priceOne` is the same action). */
test('one price at a mint that is not Forge: Flash\'s figure, checked the same way, is the one shown', async () => {
  const mint = 'https://mint.minibits.cash/Bitcoin';
  await flow({ seed: true, tor: 'up', storage: { 'foxy.cashu.mint': JSON.stringify(mint) } }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(W.mintUrl, mint);
    assert.equal(W.priceSource(), 'flash');
    await s.until(() => W._rateSrc === 'flash', 30000, 'Flash\'s price shown');
    assert.equal(W._rate, 65010.25, 'Flash\'s figure, from "<usd> <seconds>"');
    assert.equal(W._flash.verdict, 'ok', 'within 2% of the market sources');
    const texts = s.host.answered.filter((a) => a[0] === 'price').map((a) => a[1]);
    assert.ok(texts.some((t) => /^65010\.25 \d+$/.test(t)), 'Flash asked by name and answered with its time');
    assert.ok(texts.includes('65000.5'), 'the walk answered the market figure');
    // since d149cb04 (iOS 9ada0268, outside audit #2 low) the round is judged against the walk's own answer: mempool and
    // Kraken are not asked by name a second time in the same minute
    const named = s.host.posted.filter((m) => m.action === 'price' && m.source).map((m) => m.source);
    assert.deepEqual([...new Set(named)], ['flash'], 'only Flash asked by name');
  });
});

test('one price at a mint that is not Forge: continuing without Tor, Flash\'s figure is asked on the open connection and shown', () => withoutTor('https://mint.minibits.cash/Bitcoin'));
test('one price at a mint that is not Forge: with Tor not up and no choice to continue without it, Flash is never asked', () => torNotUp('https://mint.minibits.cash/Bitcoin'));
