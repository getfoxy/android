'use strict';
/* flows-build26.test.js — the doors getfoxy/iOS added between Build 15 and Build 26.
 *
 * Each new action and push, as the page asks and takes it, on a host with no
 * phase (iOS's table: everything served, as an iPhone answers at the pin): Tor
 * asked for new circuits after a return (torRebuild), a payment posted to a web
 * address (httpsPost), the fifteen-day reminder, a text saved outside Foxy
 * (exportText), the keeper's yes before a card is held up (cardOwnerApprove), a
 * card's load sent as one batch (cardSendMany), the Ecash ID (its keys, its
 * signatures, its inbox and what arrives there), the till (a cashier code's key,
 * its inbox and a cashier's payment), the shake off the receive screen
 * (`_shaken`), what opened Foxy on a first run (`_arrived`), and the two globals
 * a debug build sets. Then the same doors on a P3 host, as Android answers them
 * today: `torRebuild` and `httpsPost` served (P3 since the catch-up's network
 * stage, Android's httpsPost Tor only); `cardOwnerApprove`, `cardSendMany` and
 * `exportText` served (P3 since stage 3: the keeper's yes held to by every owner's
 * signature, the batch, a file the person saves); the Ecash ID's keys, signatures
 * and inboxes and their three pushes served (P3 since the Ecash ID job:
 * CashuIdBridge and keychain/CashuID.kt); every other one LATER, answered by its
 * contract stub, and the screens that ask them still standing.
 *
 * The checks after every flow (no violation, nothing on the network, every
 * answer in the contract), and the record of what the flows posted for the
 * coverage check (test/coverage/flows-coverage.test.js), are lib/flows.js's.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('crypto');
const { CONTRACT, makeHost } = require('../lib/host');
const { record, flow, askAsPage, fundedWallet } = require('../lib/flows');
const { makeCard } = require('../lib/flashcard-card');

record(__filename);

const by = (n) => CONTRACT.find((e) => e.name === n);
const FOXY_ID_P3 = ['cashuIdPublic', 'cashuIdSign', 'cashuIdSignUnblinded', 'cashuIdTag', 'cashuIdEphemeral',
  'cashuIdInboxOpen', 'cashuIdCopiesOpen', 'cashuIdInboxClose'];
const BUILD_26_P3 = ['torRebuild', 'httpsPost', 'cardOwnerApprove', 'cardSendMany', 'exportText', ...FOXY_ID_P3];
// (cashuIdShop is gone: neither the pinned page nor the iOS table at the pin has it)
const BUILD_26 = ['reminder', 'tillKeyMake', 'tillKeyDrop', 'tillInboxOpen', 'tillInboxClose'];
const STORAGE = { 'foxy.intro.seen': '2026-10-12', 'foxy.custody.told': JSON.stringify({ Minibits: true, Forge: true }) };

/* As the page's `tillAsk` asks (08d-till.js): the message's own id is the cashier code's. */
function askTill(s, action, passId) {
  return new Promise((ok, no) => {
    s.W._scans[passId] = { ok: (t) => ok(String(t)), no: (e) => no(new Error(String((e && e.message) || e))) };
    s.window.webkit.messageHandlers.foxy.postMessage({ action, id: passId });
  });
}

/* A point on secp256k1, compressed, as hex: the public key of a made-up scalar. */
function point(label) {
  const e = crypto.createECDH('secp256k1');
  e.setPrivateKey(crypto.createHash('sha256').update(String(label)).digest());
  return e.getPublicKey('hex', 'compressed');
}
/* A NUT-10 P2PK secret locked to `key`. */
const lockSecret = (key, flag) => JSON.stringify(['P2PK', { nonce: crypto.randomBytes(16).toString('hex'), data: key, tags: flag ? [['sigflag', flag]] : [] }]);

test('the iOS table (Build 26): a return\'s unanswered askings, Tor asked for new circuits once, then its connections started again', async () => {
  await flow({ seed: true, tor: 'up', storage: STORAGE }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    // before any return: counted all the same, from launch (build 4, REL-CONN-23)
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 2 }), 'counted');
    // back from the background (TorService.resumed): two unanswered are counted, the third asks Tor for new circuits, once
    s.host.returned();
    s.host.pushAs('_resumed', 45);
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 1 }), 'counted');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 2 }), 'counted');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'rebuilding');
    // then the second stage: three more within 20 s, no host having answered since the return, and Tor's network off and on
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 4 }), 'counted after new circuits');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 5 }), 'counted after new circuits');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 6 }), 'restarting');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 7 }), 'already restarted on this return');
    // another return, and a host answers: the second stage is off for it, and the first is cooling down
    s.host.returned();
    s.host.hostAnswered();
    // inside the minute the second stage answers, and this return has no new circuits of its own (build 4, REL-CONN-23)
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'no new circuits asked for on this return');
    for (const said of s.host.answered.filter((a) => a[0] === 'torRebuild')) assert.ok(by('torRebuild').reply.values.includes(said[1]), said[1]);
    assert.equal(typeof s.W.torRebuilding(), 'boolean', 'the shield\'s ring reads it');
  });
});

test('the iOS table (Build 26): a payment posted to a request\'s https address, and the addresses it refuses', async () => {
  const site = (url, body) => (/redirect/.test(url) ? [302, '', 'redirected'] : /gone/.test(url) ? [404, '{"detail":"gone"}'] : [200, '{"ok":true,"got":' + JSON.stringify(JSON.parse(body).id || '') + '}']);
  const s = await flow({ seed: true, tor: 'up', storage: STORAGE, website: site }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    const body = JSON.stringify({ id: 'req1', mint: s.W.mintUrl, unit: 'sat', proofs: [] });
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body, timeout: 60000 }), '200\n{"ok":true,"got":"req1"}');
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/redirect', body, timeout: 60000 }), 'redirected 302\n', 'a redirect is never followed');
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/gone', body, timeout: 60000 }), '404\n{"detail":"gone"}');
    for (const [url, why] of [['http://shop.example.com/pay', 'That is not an https address.'], ['https://' + 'a'.repeat(56) + '.onion/pay', 'That is not an https address.'],
      ['https://user:pw@shop.example.com/', 'That is not an https address.'], ['https://shop.example.com/#x', 'That is not an https address.'],
      ['https://127.0.0.1/pay', 'That is not an address Foxy will pay to.'], ['https://printer.local/pay', 'That is not an address Foxy will pay to.'],
      ['https://localhost/pay', 'That is not an address Foxy will pay to.'], ['https://intranet/pay', 'That is not an address Foxy will pay to.']]) {
      await assert.rejects(askAsPage(s, 'httpsPost', { url, body, timeout: 60000 }), new RegExp('^Error: ' + why.replace(/\./g, '\\.') + '$'), url);
    }
    await assert.rejects(askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body: '', timeout: 60000 }), /too large to send/);
    for (const e of s.host.answered.filter((a) => a[0] === 'httpsPost' && a[2])) assert.ok(by('httpsPost').reply.errors.includes(e[2]), e[2]);
  });
  assert.equal(s.host.posts.length, 3, 'only the three good addresses reached a website');
});

test('the iOS table (Build 26): the fifteen-day reminder, asked only with an Ecash ID in use, and a text saved outside Foxy', async () => {
  await flow({ seed: true, tor: 'up', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(await W.remindStatus(), 'none', 'no Ecash ID in use: nobody is asked');
    assert.ok(!s.host.asked.has('reminder'));
    await W.cashuIdShown();
    // never asked: the phone says the question is still to be asked, and the card is due
    assert.equal(await W.remindStatus(), 'ask');
    assert.equal(await W.remindTurnOn(), 'on', 'yes to the card: iOS asks, the person allows');
    assert.ok(s.host.state.reminderOn);
    assert.equal(await W.remindStatus(), 'on');
    assert.equal(await W.remindTurnOff(), 'off');
    assert.equal(s.host.state.reminderOn, false);
    await assert.rejects(askAsPage(s, 'reminder', { days: 14 }), /^Error: unknown reminder$/, 'only the fixed fifteen days');
    // exportText: a file the person puts where they choose
    assert.equal(await W.exportText('cashuBconformance-unclaimed', 'unclaimed tokens'), 'saved');
    assert.deepEqual(s.host.exported, [['unclaimed tokens', 'cashuBconformance-unclaimed'.length]]);
    s.host.state.exportAnswer = 'cancelled';
    assert.equal(await W.exportText('cashuBconformance-unclaimed', ''), 'cancelled');
    await assert.rejects(W.exportText('   ', 'x'), /Nothing to save\./);
  });
});

test('the iOS table (Build 26): the keeper\'s yes before a card is held up, and a card\'s load sent as one batch', async () => {
  await flow({ seed: true, tor: 'up', storage: STORAGE, p2pk: true }, async (s) => {
    const W = s.W;
    await fundedWallet(s, 3000);
    // the keeper's yes, in the shapes the screens ask it (cardApprove: 08a-flashcard.js)
    assert.equal(await W.cardApprove({ label: 'change-pin', pin: '1234' }), true);
    // (Build 27: each figure with the number it is set to, in the card's unit)
    assert.equal(await W.cardApprove({ label: 'set-limit', figures: ['day'], numbers: { day: 500 }, unit: 'sat' }), true);
    assert.equal(await W.cardApprove({ label: 'set-limit', lift: true }), true);
    assert.equal(await W.cardApprove({ label: 'reset', lift: true }), true);
    assert.equal(s.host.approvals.length, 4);
    assert.deepEqual(s.host.approvals[0], { action: 'cardOwnerApprove', id: s.host.approvals[0].id, label: 'change-pin', value: '31323334' });
    // a no is the page's `declined`, said as the keeper's
    s.host.state.cardYes = false;
    const no = await W.cardApprove({ label: 'reset' }).then(() => null, (e) => e);
    assert.equal(no && no.card, 'declined');
    assert.equal(no.message, 'Nothing was changed on the card.');
    s.host.state.cardYes = true;
    await assert.rejects(askAsPage(s, 'cardOwnerApprove', { label: 'load' }), /^Error: bad request$/, 'load is never asked');
    // a card set up and loaded: its LOADs go as batches (cardSendMany), and what was put on it is what it holds
    const card = makeCard({ window: s.window });
    s.host.state.card = card;
    const tap = (fn) => W.cardSession('Tap behind the phone.', fn);
    await tap((link) => W.cardSetUp(link, { anyCard: true, pin: '1234', recoverable: true }));
    const added = await tap((link) => W.cardAdd(link, { anyCard: true, sats: 1000, pin: '1234' }));
    assert.equal(added.sats, 1000);
    assert.equal(card.balance(), 1000);
    assert.ok(s.host.asked.get('cardSendMany') > 0, 'the load went as batches');
    // a batch of anything but LOADs is refused, with nothing sent
    const refused = [];
    await tap(async () => {
      for (const apdus of [['b011000004'], [], Array(17).fill('b030000004')]) {
        refused.push(await askAsPage(s, 'cardSendMany', { apdus }).then(() => 'sent', (e) => e.message));
      }
    });
    assert.deepEqual(refused, Array(3).fill('That is not a command Foxy sends to a card.'), 'GET_BALANCE, none, seventeen: nothing sent');
  });
});

test('the iOS table (Build 26): the Ecash ID\'s keys and signatures, held to its own binding, and the tag the same from both sides', async () => {
  const other = makeHost({ seed: true, seedLabel: 'the other phone' });
  await flow({ seed: true, tor: 'up', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // the page takes the phone's ID only with the ID key's own signature binding the delivery key (cidBound)
    const mine = await W.cashuIdMine();
    assert.match(mine.id, /^0[23][0-9a-f]{64}$/);
    assert.match(mine.nostr, /^[0-9a-f]{64}$/);
    assert.ok(W.cashuIdLooks(mine.text), 'an ID string');
    assert.deepEqual(JSON.parse(JSON.stringify(W.cashuIdDecode(mine.text))), { id: mine.id, nostr: mine.nostr });
    // the tag: x(d·peer) on both sides, so payer and receiver agree on the payer's name
    other.window = s.window;
    const theirs = JSON.parse(other.answerers.cashuIdPublic()[0]);
    const E = point('E');
    const ours = JSON.parse(await askAsPage(s, 'cashuIdTag', { peer: theirs.id, e: E })).tag;
    assert.equal(ours, JSON.parse(other.answerers.cashuIdTag({ peer: mine.id, e: E })[0]).tag, 'the same tag on both phones');
    await assert.rejects(askAsPage(s, 'cashuIdTag', { peer: '02' + '00'.repeat(32), e: E }), /^Error: bad request$/, 'a peer that is no point');
    // the base of a payment's throwaway keys: the same words, contact, index and locktime give the same base
    const base = JSON.parse(await askAsPage(s, 'cashuIdEphemeral', { to: theirs.id, index: 7, locktime: 1800000000 })).base;
    assert.match(base, /^[0-9a-f]{64}$/);
    assert.equal(JSON.parse(await askAsPage(s, 'cashuIdEphemeral', { to: theirs.id, index: 7, locktime: 1800000000 })).base, base);
    assert.notEqual(JSON.parse(await askAsPage(s, 'cashuIdEphemeral', { to: theirs.id, index: 8, locktime: 1800000000 })).base, base);
    await assert.rejects(askAsPage(s, 'cashuIdEphemeral', { to: theirs.id, index: -1, locktime: 0 }), /^Error: bad request$/);
    // signatures: one per piece, never a key; SIG_ALL and anything but a P2PK secret refused before the seed is read
    const sigs = JSON.parse(await askAsPage(s, 'cashuIdSign', { pieces: [{ secret: lockSecret(point('a')), e: E }, { secret: lockSecret(point('b')), e: E }] })).sigs;
    assert.equal(sigs.length, 2);
    await assert.rejects(askAsPage(s, 'cashuIdSign', { pieces: [{ secret: lockSecret(point('a'), 'SIG_ALL'), e: E }] }), /^Error: bad request$/);
    await assert.rejects(askAsPage(s, 'cashuIdSign', { pieces: [] }), /^Error: bad request$/);
    assert.equal(JSON.parse(await askAsPage(s, 'cashuIdSignUnblinded', { secrets: [lockSecret(mine.id)] })).sigs.length, 1);
    await assert.rejects(askAsPage(s, 'cashuIdSignUnblinded', { secrets: ['not a secret'] }), /^Error: bad request$/);
  });
});

test('the iOS table (Build 26): the Ecash ID\'s inbox opened once it is shown, a delivery and the ANY WALLET answer pushed, closed again', async () => {
  await flow({ seed: true, tor: 'up', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // not shown yet: the phone is not asked to listen
    assert.equal(await W.cashuIdListen(), 0);
    assert.ok(!s.host.asked.has('cashuIdInboxOpen'));
    // MY CASHU ID shown: the phone listens on the window's days, today among them
    assert.equal(await W.cashuIdShown(), 1);
    const today = Math.floor(Date.now() / 86400000);
    assert.ok(s.host.state.cid.days.includes(today), 'today is asked: ' + JSON.stringify(s.host.state.cid.days));
    // what a relay hands the open inbox reaches the page; a body that is no payment is refused, never thrown
    const said = await s.host.cashuId.arrive('{"not":"a payment"}');
    assert.equal(said, 'refused');
    assert.ok(['taken', 'kept', 'waiting', 'away', 'there', 'back', 'seen', 'held', 'refused'].includes(await s.host.cashuId.arrive('not json at all')));
    assert.equal(s.host.cashuId.anyHeard(), 0, 'no ANY WALLET request asked, none marked');
    // a restore's copies, read on the recovery key: asked here as the page asks after a restore
    assert.equal(await askAsPage(s, 'cashuIdCopiesOpen', { since: Math.floor(Date.now() / 1000) - 86400 }), '1');
    assert.equal(await s.host.cashuId.copy('{"not":"a copy"}'), 'refused');
    // closed: nothing more reaches the page
    assert.equal(await W.cashuIdHush(), true);
    assert.equal(s.host.cashuId.arrive('{}'), undefined, 'a closed inbox hears nothing');
    assert.ok(s.host.pushes.includes('_cashuIdArrived') && s.host.pushes.includes('_cashuIdCopy') && s.host.pushes.includes('_cashuIdAnyHeard'));
  });
});

test('the iOS table (Build 26): a keeper\'s cashier code, its key kept and listened on, a cashier\'s payment pushed, the code\'s key dropped', async () => {
  await flow({ seed: true, tor: 'up', storage: STORAGE, p2pk: true }, async (s) => {
    const W = s.W;
    await fundedWallet(s, 100);
    // the message's own id is the code's: anything but 16 lowercase hex is no cashier code
    const id = '0123456789abcdef';
    const profile = await askTill(s, 'tillKeyMake', id);
    assert.match(profile, /^nprofile1/);
    assert.equal(await askTill(s, 'tillKeyMake', id), profile, 'asked twice, the same key: never replaced');
    await assert.rejects(askTill(s, 'tillKeyMake', 'NOT-A-CODE'), /^Error: That is not a cashier code\.$/);
    // listened on: one code with a key, one without
    assert.equal(await askAsPage(s, 'tillInboxOpen', { ids: [id, 'fedcba9876543210'], since: Math.floor(Date.now() / 1000) - 3600 }), '1');
    // (a list that is no list is not something the page sends: native's word for it, asked of the host directly)
    assert.deepEqual(s.host.answerers.tillInboxOpen({ ids: 'x', since: 0 }), [null, 'No cashier codes were named.']);
    // a cashier's payment for a code the page does not hold is refused, never thrown
    assert.equal(await askAsPage(s, 'tillInboxOpen', { ids: [id], since: 0 }), '1');
    assert.equal(await s.host.till.arrive(id, JSON.stringify({ id: 'x', mint: W.mintUrl, unit: 'sat', proofs: [] })), 'refused');
    assert.ok(s.host.pushes.includes('_tillArrived'));
    // the page's own: listen and hush (no codes made: nothing asked), then the code's key dropped
    assert.equal(await W.tillListen(), 0);
    assert.equal(await W.tillHush(), true);
    assert.equal(s.host.till.arrive(id, '{}'), undefined, 'closed: nothing heard');
    assert.equal(await askTill(s, 'tillKeyDrop', id), 'ok');
    assert.equal(s.host.state.tillKeys.has(id), false);
  });
});

test('the iOS table (Build 26): a shake off the receive screen, what opened Foxy on a first run, and a debug build\'s two globals', async () => {
  const hosts = ['mint.example.com'];
  await flow({
    seed: true, tor: 'up', storage: STORAGE,
    beforeScripts: (w) => { w.FOXY_DEBUG = true; w.__foxyRequestIdHosts = hosts; w.__foxyFirstDepth = 4; },
  }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // shaken anywhere but an armed receive screen: the page is told, and asks about the logs
    let told = 0;
    W.onShaken(() => { told += 1; });
    s.host.shake();
    assert.equal(told, 1, '_shaken reached the page\'s listener');
    await W.shakeSense(true);
    s.host.shake();
    assert.equal(told, 1, 'armed, a shake is TAP, not _shaken');
    await W.shakeSense(false);
    // what opened Foxy on its first run: the page's answer is one of three words
    await s.until(() => typeof W._arrived === 'function', 30000, 'the app to put _arrived on the wallet');
    assert.ok(['keep', 'shown', 'over'].includes(s.host.pushAs('_arrived', 'card', '')), 'the page answers keep, shown or over');
    // a debug build's globals, read by the page
    assert.deepEqual(W.requestIdHosts, hosts, 'the request mark\'s hosts');
  });
});

/* Android today: every Build 26 door but the network's two, stage 3's three and the Ecash ID's eight is LATER, answered by
 * its contract stub (the Kotlin bridge's generated ContractStubs), and the screens that ask them stand. */
test('P3 (Android today): every LATER Build 26 action is answered by its stub, and the screens that ask them stand', async () => {
  const s = await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // the screens' own calls, answered by stubs: nothing breaks, nothing changes
    assert.equal(await W.remindStatus(), 'none');
    assert.equal(await W.tillListen(), 0);
    // and every other one, as the page would ask it
    const ask = {
      reminder: { days: 15, ask: false },
      tillInboxOpen: { ids: [], since: 0 }, tillInboxClose: {},
    };
    for (const [name, extra] of Object.entries(ask)) {
      const e = by(name);
      const got = await askAsPage(s, name, extra).then((t) => [t, null], (x) => [null, x.message]);
      assert.deepEqual(got, [e.p1.text, e.p1.error], name + ' answers its stub');
    }
    assert.equal(await askTill(s, 'tillKeyMake', '0123456789abcdef').catch((e) => e.message), by('tillKeyMake').p1.error);
    assert.equal(await askTill(s, 'tillKeyDrop', '0123456789abcdef'), by('tillKeyDrop').p1.text);
  });
  for (const name of BUILD_26_P3) assert.equal(by(name).phase, 'P3', name + ' is served from P3');
  for (const name of BUILD_26) {
    assert.equal(by(name).phase, 'LATER', name + ' is LATER');
    assert.ok(by(name).p1, name + ' has a stub');
    assert.ok(s.host.asked.get(name) > 0, name + ' asked of the P3 host');
  }
  // stage 3's doors and the Ecash ID's keep their stubs for a P1 or P2 host: the keeper's yes declines, the batch is unknown, no sheet
  assert.deepEqual([by('cardOwnerApprove').p1.text, by('cardOwnerApprove').p1.error], [null, 'Nothing was changed on the card.']);
  assert.deepEqual([by('cardSendMany').p1.text, by('cardSendMany').p1.error], [null, 'Unknown action: cardSendMany']);
  assert.deepEqual([by('exportText').p1.text, by('exportText').p1.error], [null, 'Nothing to show the sheet on.']);
  for (const name of FOXY_ID_P3) assert.ok(by(name).p1, name + ' keeps its stub for a P1 or P2 host');
  // and the pushes: a P3 host may send the Ecash ID's, not yet the others
  const h = makeHost({ phase: 'P3' });
  for (const name of ['_shaken', '_arrived', '_tillArrived']) h.pushAs(name, '');
  assert.deepEqual(h.violations.map((v) => v.kind), Array(3).fill('unserved'));
  const h2 = makeHost({ phase: 'P3' });
  for (const name of ['_cashuIdArrived', '_cashuIdCopy', '_cashuIdAnyHeard']) h2.pushAs(name, '');
  assert.deepEqual(h2.violations, []);
});

/* Android since the Ecash ID job: the ID's keys, signatures and inboxes served from P3 (SeedBridge, CashuIdBridge), the page's
 * own screens asking them as in the iOS app, and what the relays hand the inboxes pushed. */
test('P3 (Android, Ecash ID): the ID shown, its tag and signatures, its inbox opened, a delivery pushed, closed again', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    const mine = await W.cashuIdMine();
    assert.ok(W.cashuIdLooks(mine.text), 'an ID string');
    const E = point('E');
    assert.match(JSON.parse(await askAsPage(s, 'cashuIdTag', { peer: point('peer'), e: E })).tag, /^[0-9a-f]{64}$/);
    assert.match(JSON.parse(await askAsPage(s, 'cashuIdEphemeral', { to: point('peer'), index: 1, locktime: 1 })).base, /^[0-9a-f]{64}$/);
    assert.equal(JSON.parse(await askAsPage(s, 'cashuIdSign', { pieces: [{ secret: lockSecret(point('a')), e: E }] })).sigs.length, 1);
    assert.equal(JSON.parse(await askAsPage(s, 'cashuIdSignUnblinded', { secrets: [lockSecret(mine.id)] })).sigs.length, 1);
    assert.equal(await W.cashuIdShown(), 1);
    assert.equal(await s.host.cashuId.arrive('{"not":"a payment"}'), 'refused');
    assert.equal(await askAsPage(s, 'cashuIdCopiesOpen', { since: Math.floor(Date.now() / 1000) - 86400 }), '1');
    assert.equal(await s.host.cashuId.copy('{"not":"a copy"}'), 'refused');
    assert.equal(await W.cashuIdHush(), true);
    assert.equal(s.host.cashuId.arrive('{}'), undefined, 'a closed inbox hears nothing');
    for (const name of FOXY_ID_P3) assert.ok(s.host.asked.get(name) > 0, name + ' asked of the P3 host');
    assert.ok(s.host.pushes.includes('_cashuIdArrived') && s.host.pushes.includes('_cashuIdCopy'));
  });
});

/* Android since the catch-up's network stage: torRebuild served by NetBridge and the Tor machine (tor/TorReturn.kt), with
 * iOS's two stages and words. */
test('P3 (Android): a return\'s unanswered askings, Tor asked for new circuits once, then its connections started again', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    assert.equal(by('torRebuild').phase, 'P3');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 2 }), 'counted');
    s.host.returned();
    s.host.pushAs('_resumed', 45);
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 2 }), 'counted');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'rebuilding');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 4 }), 'counted after new circuits');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 5 }), 'counted after new circuits');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 6 }), 'restarting');
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 7 }), 'already restarted on this return');
    s.host.returned();
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'no new circuits asked for on this return', 'a minute apart, across returns');
    // Tor not up: no control link to ask on, and nothing is used up
    s.host.state.tor_return.lastAsked = 0;
    s.host.state.tor = 'connecting';
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'no control link');
    s.host.state.tor = 'up';
    assert.equal(await askAsPage(s, 'torRebuild', { silent: 3 }), 'rebuilding');
    for (const said of s.host.answered.filter((a) => a[0] === 'torRebuild')) assert.ok(by('torRebuild').reply.values.includes(said[1]), said[1]);
  });
});

/* Android since the catch-up's network stage: httpsPost served by NetBridge, Tor only. */
test('P3 (Android): a payment posted to a request\'s https address over Tor only, never the open connection', async () => {
  const site = (url, body) => (/moved/.test(url) ? [302, ''] : [200, '{"ok":true,"got":' + JSON.stringify(JSON.parse(body).id || '') + '}']);
  const s = await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE, website: site }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    assert.equal(by('httpsPost').phase, 'P3');
    const body = JSON.stringify({ id: 'req2', mint: s.W.mintUrl, unit: 'sat', proofs: [] });
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body, timeout: 60000 }), '200\n{"ok":true,"got":"req2"}');
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/moved', body, timeout: 60000 }), '302\n', 'the redirect itself, not followed');
    for (const [url, why] of [['HTTPS://shop.example.com/pay', 'That is not an https address.'], ['https://shop.example.com/pay#', 'That is not an https address.'],
      ['https://shop.example.com/p ay', 'That is not an https address.'], ['https://' + 'a'.repeat(56) + '.onion./pay', 'That is not an https address.'],
      ['https://0x7f.1/pay', 'That is not an address Foxy will pay to.'], ['https://[::1]/pay', 'That is not an address Foxy will pay to.']]) {
      await assert.rejects(askAsPage(s, 'httpsPost', { url, body, timeout: 60000 }), new RegExp('^Error: ' + why.replace(/\./g, '\\.') + '$'), url);
    }
    await assert.rejects(askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body: 'x'.repeat(256 * 1024 + 1), timeout: 60000 }), /too large to send/);
    // Tor gone and the person chose to continue without it: an iPhone posts on the open connection, Android refuses
    s.host.state.tor = 'failed';
    s.host.state.unprotected = true;
    await assert.rejects(askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body, timeout: 60000 }), /^Error: Foxy is not connected to Tor\.$/);
    s.host.state.unprotected = false;
    s.host.state.tor = 'up';
  });
  assert.equal(s.host.posts.length, 2, 'only the two good posts reached the website, and none without Tor');
});

test('the iOS table: the open connection the person chose is honoured for an https post (Android differs)', async () => {
  const s = await flow({ seed: true, tor: 'up', storage: STORAGE, website: () => [200, '{}'] }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    s.host.state.tor = 'failed';
    s.host.state.unprotected = true;
    assert.equal(await askAsPage(s, 'httpsPost', { url: 'https://shop.example.com/pay', body: '{"id":"x"}', timeout: 60000 }), '200\n{}');
    s.host.state.unprotected = false;
    s.host.state.tor = 'up';
  });
  assert.equal(s.host.posts.length, 1);
});

/* Android since stage 3 of the catch-up: the keeper's yes (SeedBridge.cardOwnerApprove), the owner key's rule on every
 * signature but a load (CardOwnerGate.kt, lib/card-gate.js here), and the batch (CardBridge.sendMany). The page's own
 * card screens' calls, against iOS's model of a card: with no yes the owner's commands stop with nothing changed on the
 * card; with the yes asked first they go through, once. */
test('P3 (Android, stage 3): the keeper\'s yes before the tap, and every owner\'s signature held to it; a card\'s load as batches', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE, p2pk: true }, async (s) => {
    const W = s.W;
    await fundedWallet(s, 3000);
    const card = makeCard({ window: s.window });
    s.host.state.card = card;
    const tap = (fn) => W.cardSession('Tap behind the phone.', fn);
    await tap((link) => W.cardSetUp(link, { anyCard: true, pin: '1234', recoverable: true }));
    const added = await tap((link) => W.cardAdd(link, { anyCard: true, sats: 1000, pin: '1234' }));
    assert.equal(added.sats, 1000);
    assert.equal(card.balance(), 1000);
    assert.ok(s.host.asked.get('cardSendMany') > 0, 'the load went as batches, on Android too');
    // a batch of anything but LOADs is refused, with nothing sent
    const refused = [];
    await tap(async () => {
      for (const apdus of [['b011000004'], [], Array(17).fill('b030000004')]) {
        refused.push(await askAsPage(s, 'cardSendMany', { apdus }).then(() => 'sent', (e) => e.message));
      }
    });
    assert.deepEqual(refused, Array(3).fill('That is not a command Foxy sends to a card.'));
    const gate = s.host.cardGate;
    const declinedBefore = gate.declined.length;
    // CHANGE PIN with no yes asked first: the owner key does not sign, and the card keeps its PIN
    const unasked = await tap((link) => W.cardChangePin(link, { anyCard: true, newPin: '5678', pin: '1234' })).then(() => null, (e) => e);
    assert.ok(unasked, 'a PIN change nobody said yes to does not go through');
    assert.ok(gate.declined.slice(declinedBefore).some((d) => d.startsWith('change-pin ')), 'declined by the rule, not by the card');
    // the yes, at the screen where it begins, then the tap
    assert.equal(await W.cardApprove({ label: 'change-pin', pin: '5678' }), true);
    assert.equal(await tap((link) => W.cardChangePin(link, { anyCard: true, newPin: '5678', pin: '1234' })), true);
    // used up: the same change again is not signed
    const again = await tap((link) => W.cardChangePin(link, { anyCard: true, newPin: '5678', pin: '5678' })).then(() => null, (e) => e);
    assert.ok(again, 'a yes signs its command once');
    // a no in the dialog is the page's `declined`
    s.host.state.cardYes = false;
    const no = await W.cardApprove({ label: 'reset' }).then(() => null, (e) => e);
    assert.equal(no && no.card, 'declined');
    s.host.state.cardYes = true;
    // a daily limit: not without the keeper's yes for that figure, and then once
    const limitless = await tap((link) => W.cardSetLimit(link, { sats: 500, rateOk: true })).then(() => null, (e) => e);
    assert.ok(limitless, 'a limit nobody said yes to is not set');
    assert.equal(await W.cardApprove({ label: 'set-limit', figures: ['day'], numbers: { day: 500 }, unit: 'sat' }), true);
    await tap((link) => W.cardSetLimit(link, { sats: 500, rateOk: true }));
    // WITHDRAW from the keeper's own card, which now has a limit to lift: with no yes, nothing comes off it
    const before = card.balance();
    const noLift = await tap((link) => W.cardWithdraw(link, { anyCard: true, pin: '5678' })).then(() => null, (e) => e);
    assert.ok(noLift, 'a withdrawal whose lift nobody said yes to does not go through');
    assert.ok(gate.declined.some((d) => /^set-limit 00000000/.test(d)), 'the lift was asked, and declined by the rule');
    assert.equal(card.balance(), before, 'and nothing came off the card');
    // with the one lift question asked first, it comes off
    assert.equal(await W.cardApprove({ label: 'set-limit', lift: true }), true);
    await tap((link) => W.cardWithdraw(link, { anyCard: true, pin: '5678' }));
    assert.equal(card.balance(), 0, 'all of it off the card');
    assert.ok(s.host.asked.get('cardOwnerApprove') >= 3);
  });
});

test('P3 (Android, stage 3): a text saved outside Foxy, where the person chooses', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', storage: STORAGE }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(by('exportText').phase, 'P3');
    assert.equal(await W.exportText('cashuBconformance-unclaimed', 'unclaimed tokens'), 'saved');
    assert.deepEqual(s.host.exported, [['unclaimed tokens', 'cashuBconformance-unclaimed'.length]]);
    s.host.state.exportAnswer = 'cancelled';
    assert.equal(await W.exportText('cashuBconformance-unclaimed', ''), 'cancelled');
    await assert.rejects(W.exportText('   ', 'x'), /Nothing to save\./);
    assert.ok(s.host.asked.get('exportText') >= 3);
  });
});

test('several Ecash IDs (iOS build 2): each ID asked by its index, and a listen cut short keeps the IDs heard (_cashuIdHeard): the next listen asks them from then on, not the whole window', async () => {
  // no relay finishes a whole listen (the inbox answers "0"), so the page marks nothing itself: only the push does
  await flow({ seed: true, tor: 'up', storage: STORAGE, nostrDeaf: true }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    // MY ECASH ID twice. Since iOS build 4 (a3b0e29e) the same ID is shown until it is paid or named, so the first is marked
    // paid in the page's store between the visits, as iOS's own tests do (tests/cashu-ids.js `paidLast`): then a fresh ID,
    // its own index, each asked of native by it
    const first = await W.cashuIdNext();
    assert.equal((await W.cashuIdNext()).index, first.index, 'the same ID until it is paid or named');
    const st = JSON.parse(s.window.FoxyStore.getItem('foxy.cid.ids'));
    st.rows[st.next - 1] = Object.assign({}, st.rows[st.next - 1] || {}, { p: Date.now() });
    s.window.FoxyStore.setItem('foxy.cid.ids', JSON.stringify(st));
    const second = await W.cashuIdNext();
    assert.notEqual(first.index, second.index, 'a fresh index at each visit');
    assert.notEqual(first.id, second.id, 'each index its own ID');
    const top = Math.max(first.index, second.index);
    assert.ok(top > 0, 'an ID past ID 0: ' + top);
    // CHECK NOW: every known ID asked at once, [index, oldest day] each; ID 0, never heard to the end, over the whole window
    const today = Math.floor(Date.now() / 86400000);
    const run = await W.cashuIdCheckNow();
    assert.equal(run.got, 0, 'no relay listened to the end');
    const asked = new Map(s.host.state.cid.ids.map(([k, d]) => [k, d]));
    assert.ok(asked.has(0) && asked.has(top), 'IDs 0 and ' + top + ' asked: ' + JSON.stringify(s.host.state.cid.ids));
    assert.ok(asked.get(0) < today - 7, 'ID 0 over the whole window: ' + JSON.stringify(s.host.state.cid.ids));
    // the relay ended both IDs' REQs before the listen was cut: heard today; the push answers how many IDs past ID 0 it marked
    assert.equal(await s.host.cashuId.heard(today, '0,' + top), 1, 'ID ' + top + ' marked heard');
    assert.equal(await s.host.cashuId.heard(today, String(top)), 0, 'heard twice is marked once');
    assert.equal(await s.host.cashuId.heard(today, 'not,ids'), 0, 'what is no index is passed over');
    assert.ok(s.host.pushes.includes('_cashuIdHeard'), 'pushed into a page that defines it');
    // the next listen asks ID 0 from today on, not the whole window again
    await W.cashuIdCheckNow();
    const again = new Map(s.host.state.cid.ids.map(([k, d]) => [k, d]));
    assert.equal(again.get(0), today, 'ID 0 asked from today: ' + JSON.stringify(s.host.state.cid.ids));
    assert.equal(again.get(top), today, 'ID ' + top + ' too');
  });
});
