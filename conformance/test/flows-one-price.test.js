'use strict';
/* flows-one-price.test.js — the one price (iOS Build 34, e542d7a2; Android P2c of the Build 34 catch-up) on the fake
 * host: at Forge, and since fe25a351 (528a200e) at every other mint too, the page asks the price action for one source by name, Flash's ("<usd> <seconds>", NetBridge `priceOne`,
 * PriceRules.flash) and its two checks, mempool's and Kraken's, beside the market walk, and shows Flash's figure once a
 * check is within 2% of it. With Tor off, in "continue without Tor", Android asks Flash over Tor alone, so Flash's is
 * refused and the page keeps the market's price (the walk's), never a wrong one. Android's own answers (the request's bytes,
 * the circuit, no redirect, the hostile answers) are app/src/test's (NetBridgeTest, PriceRulesTest).
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract) are lib/flows.js's. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');

record(__filename);

test('one price at Forge: Flash\'s figure, checked against mempool\'s and Kraken\'s, is the one shown', async () => {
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
    assert.ok(texts.filter((t) => t === '65000.5').length >= 2, 'its checks and the walk answered the market figure');
  });
});

test('one price at Forge: with Tor off, Flash is not asked in the clear and the market\'s price is shown', async () => {
  await flow({ seed: true, tor: 'failed' }, async (s) => {
    const W = s.W;
    s.host.state.unprotected = true;
    s.host.push('_privacy', { tor: 'failed', progress: 0, everUp: false, unprotected: true });
    await s.until(() => s.host.answered.some((a) => a[0] === 'price' && a[1] === '65000.5'), 30000, 'the market walk answered');
    await s.until(() => s.host.answered.some((a) => a[0] === 'price' && a[2] === 'Foxy is not connected to Tor.'), 30000, 'Flash refused');
    await s.settle(500);
    assert.notEqual(W._rateSrc, 'flash', 'never Flash\'s figure without Tor');
    assert.equal(W._flash, null);
  });
});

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
    assert.ok(texts.filter((t) => t === '65000.5').length >= 2, 'its checks and the walk answered the market figure');
  });
});

test('one price at a mint that is not Forge: with Tor off, Flash is not asked in the clear and the market\'s price is shown', async () => {
  const mint = 'https://mint.minibits.cash/Bitcoin';
  await flow({ seed: true, tor: 'failed', storage: { 'foxy.cashu.mint': JSON.stringify(mint) } }, async (s) => {
    const W = s.W;
    s.host.state.unprotected = true;
    s.host.push('_privacy', { tor: 'failed', progress: 0, everUp: false, unprotected: true });
    await s.until(() => s.host.answered.some((a) => a[0] === 'price' && a[1] === '65000.5'), 30000, 'the market walk answered');
    await s.until(() => s.host.answered.some((a) => a[0] === 'price' && a[2] === 'Foxy is not connected to Tor.'), 30000, 'Flash refused');
    await s.settle(500);
    assert.equal(W.priceSource(mint), 'flash');
    assert.notEqual(W._rateSrc, 'flash', 'never Flash\'s figure without Tor');
    assert.equal(W._flash, null);
  });
});
