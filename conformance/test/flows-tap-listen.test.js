'use strict';
/* flows-tap-listen.test.js — the payer's listen on a funded home screen (ENG-671, ENG-658).
 *
 * A funded wallet's home screen listens for a receiver with no one acting
 * (`tapPayStart`). Android answered that listen "Stopped." at once until
 * ENG-671, and the page, reading a search that ended at once, asked again,
 * backing off from one second to a minute: a re-ask every few seconds for as
 * long as Foxy was open (ENG-658). The listen is now answered only by an offer:
 * a phone whose Bluetooth cannot listen says why as a stage, once, and the call
 * stays open. Here: Bluetooth allowed, a phone with none, and, as the control,
 * the "Stopped." that made the page ask again. Bluetooth off and refused, and a
 * listen that hears a receiver, are flows-tap-pay.test.js's.
 *
 * The checks after every flow (no violation, nothing on the network, every
 * answer in the contract), and the record of what the flows posted for the
 * coverage check (test/coverage/flows-coverage.test.js), are lib/flows.js's.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const { wait } = require('../lib/session');
const { record, flow, toFundedHome, REARM_WINDOW_MS, RECEIVE_ALSO_ASKS } = require('../lib/flows');

record(__filename);

for (const bluetooth of ['allowed', 'unsupported']) {
  test('P3 (ENG-658, ENG-671): a funded home screen listens once and is not made to ask again (Bluetooth ' + bluetooth + ')', async () => {
    const s = await flow({ seed: true, tor: 'up', phase: 'P3', bluetooth, unknown: RECEIVE_ALSO_ASKS }, async (s) => {
      const heard = [];
      s.W.onTap((ev) => { if (ev.side === 'pay') heard.push(ev.stage); });
      await toFundedHome(s, 2000);
      const first = s.host.asked.get('tapPayStart');
      // the window the page's re-listen would have asked in three more times after a "Stopped."
      await wait(REARM_WINDOW_MS);
      assert.equal(s.host.asked.get('tapPayStart'), first, 'no second listen: the first is still open');
      // iOS build 4's page lets the listen go itself when the screen leaves home for the PAID one (the funding above), by
      // tapPayStop, which answers the open listen "Stopped." and is not asked again: not an answer to a listen that failed
      const answered = s.host.answered.filter((a) => a[0] === 'tapPayStart');
      assert.ok(answered.length === 0 || (s.host.asked.get('tapPayStop') >= 1 && answered.every((a) => a[2] === 'Stopped.')), 'and it was answered only by the page letting it go: ' + JSON.stringify(answered));
      // a radio that cannot listen is said, once
      // (said once for each listen the page made: the one before the RECEIVED screen, and the one when DONE brought home back)
      assert.ok(heard.length <= 2 && heard.every((h) => h === bluetooth) && (bluetooth === 'allowed') === (heard.length === 0), 'said by each listen, not again: ' + JSON.stringify(heard));
      await s.W.tapPayStop();
    });
    assert.ok(s.host.asked.get('tapPayStop') >= 1);
  });
}

test('a listen answered "Stopped." at once is asked again and again (the ENG-658 bug, as a control)', async () => {
  // What main a7e7497 answered (the p1 stub on a P3 host). The control that shows the flows above can fail.
  const s = await flow({ seed: true, tor: 'up', phase: 'P3', bluetooth: 'allowed', unknown: RECEIVE_ALSO_ASKS,
    answers: { tapPayStart: (m) => (m.now ? ['ok', null] : [null, 'Stopped.']) } }, async (s) => {
    await toFundedHome(s, 2000);
    const before = s.host.asked.get('tapPayStart');
    // (the page's back-off after DONE brings the RECEIVED screen's listen back at about the window's end: a few seconds more)
    await wait(REARM_WINDOW_MS);
    /* Counted from home, not from the start: the listens before DONE are answered "Stopped." too, and on a slow runner they
     * had already made four before home was reached. Two more asks from home are the page asking again and again. The page
     * backs off from a second to a minute at most, so two more come within two minutes however many came before; the
     * deadline is that, with room, and is only how long a page that has stopped asking is waited for. */
    await s.until(() => s.host.asked.get('tapPayStart') >= before + 2, 150000, 'the listen asked again and again').catch(() => {});
    assert.ok(s.host.asked.get('tapPayStart') >= before + 2, 'asked again and again from home: ' + before + ' then ' + s.host.asked.get('tapPayStart'));
  });
  assert.ok(s.host.answered.filter((a) => a[0] === 'tapPayStart').every((a) => a[2] === 'Stopped.'));
});
