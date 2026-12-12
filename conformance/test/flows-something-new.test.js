'use strict';
/* flows-something-new.test.js — SOMETHING NEW on Android's host (P4 of the Build 34 catch-up, notify/SomethingNew.kt), the
 * page pinned at iOS fe25a351. The first home screen's one ask goes to the phone once and turns the switch on with a yes;
 * where notifications are allowed already the phone answers "skip" and it stays off until the switch (the keeper's D3); a
 * refusal leaves it off; off is heard by the phone; the page's own run (`newBackground`, which only the phone's job calls)
 * answers within its time; and while it is on the Ecash ID's listen names the next day's IDs (`next`), which the phone
 * keeps the REQs of for the look with no seed. A P2 host answers the stub's "refused".
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract) are lib/flows.js's. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');

record(__filename);

const asked = (s, op) => s.host.posted.filter((m) => m.action === 'somethingNew' && (!op || m.op === op));

test('P3 (Android): the first ask once, a yes turns it on, the page follows the phone, and off is heard', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'notDetermined' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.newFirstAsk(), 'on');
    assert.equal(await W.newFirstAsk(), 'done', 'never asked again by itself');
    assert.equal(asked(s, 'first').length, 1);
    assert.deepEqual({ ...W.newView() }, { on: true, phone: true });
    assert.equal(await W.newSettle(), true, "the phone's word: on");
    assert.equal(await W.newTurnOff(), 'off');
    assert.deepEqual({ ...W.newView() }, { on: false, phone: true });
    assert.equal(await W.newSettle(), false);
    assert.deepEqual(asked(s).map((m) => m.op), ['first', 'status', 'off', 'status']);
  });
});

test('P3 (Android): allowed already, the first ask is "skip" and it stays off; refused, the switch says so', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'authorized' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.newFirstAsk(), 'off', 'skip: nothing asked, off until the switch');
    assert.deepEqual({ ...W.newView() }, { on: false, phone: true });
    assert.equal(await W.newTurnOn(), 'on', 'the switch turns it on');
  });
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'denied' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.newTurnOn(), 'refused', 'NOTIFICATIONS ARE OFF');
    assert.deepEqual({ ...W.newView() }, { on: false, phone: true });
  });
});

test('P3 (Android): the page\'s own run answers within its time, and only looks', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'authorized' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.newTurnOn(), 'on');
    const began = Date.now();
    const out = await W.newBackground({ ms: 8000 });
    assert.ok(Date.now() - began < 9000, 'within its time');
    assert.deepEqual([...Object.keys(out)].sort(), ['checks', 'collected', 'cut', 'found', 'quotes']);
    assert.ok(Array.isArray(out.found) && out.found.length === 0, 'nothing waiting: nothing found');
    assert.equal(out.collected, 0);
    assert.equal(W._newLooking(), false, 'the background look is over: the page takes route changes again');
  });
});

test('P2 (Android before P4\'s served phase): the stub\'s "refused", read as off', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P2' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.newTurnOn(), 'refused');
    assert.equal(await W.newSettle(), false);
  });
});
