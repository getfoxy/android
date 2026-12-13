'use strict';
/* flows-reply-watch.test.js — a case screen's watch (iOS Build 34 at fe25a351, review of reply-fast M1/M2): the page names
 * a screen's visit (`watch`, 16 lowercase hex) on its reply lookups and ends it with `problemReport` `{op:"replyEnd",
 * watch}` as the screen goes. On the iOS host (lib/host.js, as FoxyBridge+Problem.swift and ProblemReports.swift
 * `ReplyWatches`): the watch is bound to the first case it names, on one circuit `reply-w-<watch>`; another case, an ended
 * watch or a lookup while a card sheet is up is "Not sent: the screen's watch stopped."; replyEnd answers "ok" and closes the
 * circuit of a watch that began. On Android's host (a phased one) problemReport is served from P3 (the Build 34 catch-up's
 * P3, bridge/ProblemBridge.kt) and answers replyEnd "ok" as iOS does; a P2 host still answers its contract stub, whose error
 * the page catches and goes on, with no violation.
 *
 * The checks after every flow (no violation, nothing on the network, every answer in the contract) are lib/flows.js's. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');
const { makeHost } = require('../lib/host');

record(__filename);

const KEY = 'ab'.repeat(32);
const WATCH = '0123456789abcdef';

test('the iOS host\'s watches: one case per watch, one circuit, ended for good at replyEnd', () => {
  const h = makeHost({ tor: 'up' });
  const ask = (m) => h.answerers.problemReport(m);
  const ENDED = [null, "Not sent: the screen's watch stopped."];
  // the hourly lookup: a circuit of its own
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF' }), [null, 'Our server did not answer.']);
  assert.match(h.replyLookups[0], /^reply-[0-9a-f]{16}$/);
  assert.deepEqual(ask({ op: 'reply', key: 'nope', case: 'FX-ABCDEF', watch: WATCH }), [null, "That is not a case's key."]);
  // a watch: bound to its first case
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF', watch: WATCH }), [null, 'Our server did not answer.']);
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF', watch: WATCH }), [null, 'Our server did not answer.']);
  assert.deepEqual(h.replyLookups.slice(1), ['reply-w-' + WATCH, 'reply-w-' + WATCH]);
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEG', watch: WATCH }), ENDED, 'another case on the same watch');
  for (const bad of ['0123456789ABCDEF', '0123456789abcde', 'x'.repeat(16)]) {
    assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF', watch: bad }), ENDED, bad);
  }
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEI', watch: 'fedcba9876543210' }), ENDED, 'a case code of another shape (I)');
  // a card sheet up: not sent
  h.cardHeld = true;
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF', watch: WATCH }), ENDED);
  h.cardHeld = false;
  assert.equal(h.replyLookups.length, 3);
  // replyEnd: "ok", its circuit closed once; a watch never begun closes nothing
  assert.deepEqual(ask({ op: 'replyEnd', watch: WATCH }), ['ok', null]);
  assert.deepEqual(ask({ op: 'replyEnd', watch: WATCH }), ['ok', null]);
  assert.deepEqual(ask({ op: 'replyEnd', watch: 'fedcba9876543210' }), ['ok', null]);
  assert.deepEqual(ask({ op: 'replyEnd' }), ['ok', null]);
  assert.deepEqual(h.circuitsClosed, ['reply-w-' + WATCH]);
  // ended for good
  assert.deepEqual(ask({ op: 'reply', key: KEY, case: 'FX-ABCDEF', watch: WATCH }), ENDED);
  assert.equal(h.replyLookups.length, 3);
});

test('the page ends a watch: "ok" from the iOS host', async () => {
  await flow({ seed: true, tor: 'up' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(W.problemReplyWatchEnd(WATCH), undefined);
    W.problemReplyWatchEnd('not a watch');
    await s.until(() => s.host.answered.some((a) => a[0] === 'problemReport'), 10000, 'replyEnd answered');
    await s.settle(300);
    assert.deepEqual(s.host.answered.filter((a) => a[0] === 'problemReport'), [['problemReport', 'ok', null]], 'one replyEnd, the bad name never asked');
    assert.deepEqual(s.host.posted.filter((m) => m.action === 'problemReport').map((m) => [m.op, m.watch]), [['replyEnd', WATCH]]);
  });
});

test('the page ends a watch on Android\'s host: served from P3, "ok" as on iOS', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    W.problemReplyWatchEnd(WATCH);
    await s.until(() => s.host.answered.some((a) => a[0] === 'problemReport'), 10000, 'replyEnd answered');
    await s.settle(300);
    assert.deepEqual(s.host.answered.filter((a) => a[0] === 'problemReport'), [['problemReport', 'ok', null]]);
    assert.equal(W.connected, true);
  });
});

test('the page ends a watch on a P2 host: the stub\'s error is caught and nothing else happens', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P2' }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    W.problemReplyWatchEnd(WATCH);
    await s.until(() => s.host.answered.some((a) => a[0] === 'problemReport'), 10000, 'replyEnd answered');
    await s.settle(300);
    assert.deepEqual(s.host.answered.filter((a) => a[0] === 'problemReport'), [['problemReport', null, 'Reports cannot be sent from this build.']]);
    assert.equal(W.connected, true);
  });
});
