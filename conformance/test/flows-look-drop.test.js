'use strict';
/* flows-look-drop.test.js — what the page at iOS d149cb04 adds to SOMETHING NEW (outside audit #2 H10 and OPEN-H9 b):
 *   - `somethingNew` {op: "lookDrop"}: a new Ecash ID shown (`cidVisit`, `cidShownAgain`), so the phone's kept look lets go
 *     of the next day's REQs, made for the IDs before it. Posted only while the switch is on, never waited for. iOS answers
 *     "ok" on or off (SomethingNew.swift `handle`). Android's SomethingNew.handle answers "ok" too and drops the kept look's
 *     next-day REQs (outside audit #3 AND-H7, SomethingNewRules.lookNextDropped).
 *   - the push `_newLookEnd`: Foxy came to the front during the wake (SomethingNewWake.swift `cameToFrontDuringRun`); the
 *     page's quiet time for the look ends at once, the run's own work goes on. Android pushes it too (outside audit #3
 *     AND-H6, SomethingNewWake.kt `cameToFrontDuringRun`), so it is played on both hosts.
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract) are lib/flows.js's. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');
const { makeHost } = require('../lib/host');

record(__filename);

const drops = (s) => s.host.posted.filter((m) => m.action === 'somethingNew' && m.op === 'lookDrop');

test('both hosts answer lookDrop "ok", on or off', () => {
  for (const phase of [undefined, 'P3']) {
    const h = makeHost({ tor: 'up', phase });
    assert.deepEqual(h.answerers.somethingNew({ op: 'lookDrop' }), ['ok', null], String(phase));
    assert.equal(h.lookDrops, 1);
  }
});

for (const phase of [undefined, 'P3']) {
  const who = phase ? 'P3 (Android)' : 'the iOS host';
  test(who + ': with SOMETHING NEW on, MY ECASH ID posts lookDrop for a new ID and for one shown again; off, nothing', async () => {
    await flow({ seed: true, tor: 'up', phase, notifications: 'authorized' }, async (s) => {
      const W = s.W;
      await s.until(() => W.connected === true, 30000, 'connected');
      await W.cashuIdNext();
      assert.equal(drops(s).length, 0, 'off: no lookDrop');
      assert.equal(await W.newTurnOn(), 'on');
      const first = await W.cashuIdNext();
      await s.until(() => drops(s).length === 1, 5000, 'lookDrop for the ID shown');
      await W.cashuIdAt(first.index);
      await s.until(() => drops(s).length === 2, 5000, 'lookDrop for a listed ID shown again');
      assert.equal(s.host.lookDrops, 2);
    });
  });
}

for (const phase of [undefined, 'P3']) {
  const who = phase ? 'P3 (Android)' : 'the iOS host';
  test(who + ': _newLookEnd during a run ends the page\'s quiet time at once, and the run still answers', async () => {
    await flow({ seed: true, tor: 'up', phase, notifications: 'authorized' }, async (s) => {
      const W = s.W;
      await s.until(() => W.connected === true, 30000, 'connected');
      assert.equal(await W.newTurnOn(), 'on');
      const run = W.newBackground({ ms: 8000 });
      assert.equal(W._newLooking(), true, 'the run has begun: the page is quiet');
      assert.equal(s.host.pushAs('_newLookEnd'), true);
      assert.equal(W._newLooking(), false, 'Foxy came to the front: the page takes route changes again');
      const out = await run;
      assert.equal(out.collected, 0);
      assert.equal(W._newLooking(), false);
    });
  });
}
