'use strict';
/* card-gate.js — the keeper's yes and the owner key's rule, as the phone holds them (Build 27, a Cashu Card of 2.3).
 *
 * The rule of NativeSeedBridge.swift `cardOwnerAllows` and CardOwner (NUT13.swift), which Android ports as
 * app/src/main/java/io/islandbitcoin/foxy/bridge/CardOwnerGate.kt. Ported from iOS's own model of it (tests/harness.js
 * `cardGate`, at the pin ca41d6c9), with Android's differences kept: iOS's model signs anything asked outside a card
 * session (for its suites that drive a card without a session), and this one signs nothing there, as the phone does (no
 * session, no card key said in it); a session's end drops its yeses by the 90 s rule (dropSpent), as the Kotlin does;
 * moves and lifts are kept sixteen at the most, set-up keys 512. The Kotlin and this model are both held to
 * tests/fixtures/card-gate-flows.json (CardOwnerGateTest, harness.test.js).
 */
function makeGate(now) {
  const hex = (b) => Buffer.from(b).toString('hex');
  const bytes = (h) => [...Buffer.from(String(h || ''), 'hex')];
  const eq = (a, b) => a != null && b != null && hex(a) === hex(b);
  const u32 = (b, i) => ((b[i] << 24) >>> 0) + (b[i + 1] << 16) + (b[i + 2] << 8) + b[i + 3];
  const figuresOf = (v) => { const o = {}; if (v.length >= 4) o.day = u32(v, 0); if (v.length >= 8) o.tap = u32(v, 4); if (v.length >= 12) o.noPin = u32(v, 8); return o; };
  const limitsSeen = (a, granted) => {
    if (a.length === 29 || a.length === 30) return (a[0] === 0 || (a[0] === 1 && a[1] < 3)) ? { day: u32(a, 12) } : null;
    if (![42, 43, 51, 55, 59].includes(a.length)) return null;
    const o = { day: u32(a, 12), noPin: u32(a, 34) };
    if (granted || (a[6] & 16) === 0) o.tap = u32(a, 30);
    return o;
  };
  const recordMint = (v) => (v.length > 100 && v.length >= 100 + v[99]) ? { unit: v[0], mint: hex(v.slice(100, 100 + v[99])) } : null;
  // `setUp`: the card keys seen take an owner (SET_OWNER answered 9000, or limits signed in a set-up), as the phone keeps them (`CardsSetUp`)
  const g = { trace: [], approvals: [], moves: [], lifts: [], session: 0, open: false, seen: {}, declined: [], signed: [], setUp: [], pegs: [] };
  const fresh = () => ({ limits: null, unowned: false, owned: false, granted: false, key: null, unit: null, mint: null, moveSigned: null, setUpBefore: false, rate: null,
    budget: null, window: null, said: null, rateSigned: false, resetSigned: null });
  g.seen = fresh();
  /* a limit's rate (17 or 18 bytes, at 13) is within half and twice the rate the card said to its owner's grant in this tap, 0 near
   * none but none; a shorter limit carries none (CardOwner.rateKept); its budget (byte 12) and no-PIN switch (byte 17) the card's own
   * as its record said them in this tap (CardOwner.settingsKept) */
  const rateOf = (v) => (v.length === 17 || v.length === 18 ? u32(v, 13) : null);
  const near = (r, c) => c != null && (c === 0 ? r === 0 : r * 2 >= c && r <= c * 2);
  const rateKept = (v) => rateOf(v) === null || near(rateOf(v), g.seen.rate);
  const settingsKept = (v) => (v.length < 13 || v[12] === g.seen.budget) && (v.length !== 18 || v[17] === g.seen.window);
  // figures the keeper set in dollars on a bitcoin card, re-pegged within half and twice of the sats they were set at (CardOwner.repegged)
  const repegged = (key, v) => {
    const l = g.seen.limits;
    if (!l) return false;
    const peg = g.seen.unit === 0 ? ((g.pegs.find((x) => x.card === key) || {}).figures || {}) : {};
    return Object.entries(figuresOf(v)).every(([f, n]) => {
      if (l[f] === n) return true;
      if (peg[f] === undefined) return false;
      // a figure pegged at 0 (turned off) never passes this way: the card's own 0 already does (iOS 64b732e3, H3)
      return peg[f] !== 0 && n * 2 >= peg[f] && n <= peg[f] * 2;
    });
  };
  const keepPeg = (key, figs, rate) => {
    const was = g.pegs.find((x) => x.card === key) || {};
    const kept = { card: key, figures: Object.assign({}, was.figures || {}, figs || {}) };
    const r = rate > 0 ? rate : (was.rate || 0);
    if (r > 0) kept.rate = r;
    g.pegs = g.pegs.filter((x) => x.card !== key).concat([kept]).slice(-512);
  };
  /* the rate the keeper last agreed to for the card (CardOwner.Peg.rate). Android follows the keeper's rule of 2026-11-19, "10% everywhere"
   * (CardOwner.rateAgreed): every limit signed that carries a rate is within 10% of it (what signs unasked, a lift, a put-back, a yes to limits
   * that names no rate); with none agreed only a card that said none may write none. A rate signed in a tap is never taken as agreed. */
  const agreedOf = (key) => (g.pegs.find((x) => x.card === key) || {}).rate || 0;
  // 10% of the PRICE (100,000,000 / rate) either way (iOS f54e2b2a): rate x 11 >= agreed x 10 and rate x 9 <= agreed x 10
  const within = (r, a) => a > 0 && r * 11 >= a * 10 && r * 9 <= a * 10;
  const rateAgreed = (key, v) => {
    const r = rateOf(v);
    if (r === null) return true;
    const a = agreedOf(key);
    return a > 0 ? within(r, a) : r === 0 && g.seen.said === 0;
  };
  // the card keys kept as set up (CardOwner.keepSetUp): none pushed out; a full list keeps no new key; one kept moves to the end
  const keepSetUp = (key) => {
    if (g.setUp.includes(key)) { g.setUp = g.setUp.filter((k) => k !== key).concat([key]); return true; }
    if (g.setUp.length >= 512) return false;
    g.setUp = g.setUp.concat([key]);
    return true;
  };
  // the card's own rate taken as the one agreed where none is kept, whichever of its key and its rate came first, and not once a rate was signed
  const adopt = () => {
    const k = g.seen.key;
    if (k && g.seen.said > 0 && !g.seen.rateSigned && !(agreedOf(k) > 0) && g.pegs.length < 512) keepPeg(k, {}, g.seen.said);
  };
  const isLift = (asked, seen, value) => {
    const l = seen.limits;
    if (!l || !((l.day || 0) > 0 || (l.tap || 0) > 0) || !rateKept(value) || !rateAgreed(g.seen.key, value)) return false;
    if (!settingsKept(value) || !Object.keys(asked).every((f) => l[f] !== undefined) || asked.day !== 0) return false;
    if (l.tap !== undefined && asked.tap !== 0) return false;
    if (asked.noPin !== undefined && asked.noPin !== l.noPin) return false;
    return true;
  };
  const holds = (lift, l) => !!l && Object.keys(lift.from).every((f) => l[f] === lift.from[f]);
  /* the card's figures a set-limit holds to where the yes named none (CardOwner.held): as it said them, or, where a lift is kept for it
   * and it is seen lifted (the day's 0, and the one payment's 0 where the lift has one), as they were before that lift */
  const held = (key) => {
    if (!g.seen.limits) return null;
    const out = Object.assign({}, g.seen.limits);
    const k = g.lifts.find((x) => x.card === key);
    if (k && out.day === 0 && (k.from.tap === undefined || out.tap === 0)) Object.assign(out, k.from);
    return out;
  };
  const matches = (m, value, a) => {
    if (a.label !== m.label) return false;
    if (a.card && a.card !== m.key) return false;
    if (['change-pin', 'reset', 'set-owner'].includes(m.label)) return hex(a.value || []) === hex(value);
    if (m.label === 'set-card') { const r = recordMint(value); return !!r && r.mint === a.mint && (!a.units || a.units.includes(r.unit)); }
    if (m.label === 'set-limit') {
      const asked = figuresOf(value);
      if (a.lift) return isLift(asked, g.seen, value);
      // the rate the keeper was shown, or one near the card's own
      if (rateOf(value) !== null && rateOf(value) !== a.rate && (!rateKept(value) || !rateAgreed(m.key, value))) return false;
      // the rate alone: that rate, every figure the card's own (`held`)
      if (!a.figures) {
        const others = held(m.key);
        return a.rate != null && rateOf(value) === a.rate && settingsKept(value) && !!others && Object.keys(asked).every((f) => others[f] === asked[f]);
      }
      // the numbers in its record's unit as it said it, its budget and switch its own
      if (!a.numbers || typeof a.cents !== 'boolean') return false;
      if (g.seen.unit == null || (g.seen.unit === 1) !== a.cents || !settingsKept(value)) return false;
      const set = a.figures || [];
      if (!set.every((f) => asked[f] !== undefined)) return false;
      // each figure named at the number the keeper was shown; every other held to the card's own (`held`)
      const others = held(m.key);
      return Object.keys(asked).every((f) => (set.includes(f) ? a.numbers[f] === asked[f] : (!!others && others[f] === asked[f])));
    }
    return false;
  };
  const unasked = (m, value) => {
    if (m.label === 'set-limit') {
      // (never on the card's own "no owner": NUT13.swift `signsUnasked`, iOS 1a7de815, red team 2026-11-19)
      return rateOf(value) !== null && rateKept(value) && rateAgreed(m.key, value) && settingsKept(value) && repegged(m.key, value);
    }
    if (m.label === 'refresh') return g.seen.owned && g.seen.key === m.key;
    if (m.label === 'set-card') { const r = recordMint(value); return !!r && g.seen.unit != null && r.unit === g.seen.unit && r.mint === g.seen.mint; }
    return false;
  };
  // a lift kept for the card that a GET_INFO answer shows it holding again is done with: from that answer's own figures alone
  const settle = (l) => {
    if (!g.seen.key || !l) return;
    g.lifts = g.lifts.filter((x) => !(x.card === g.seen.key && holds(x, l)));
  };
  // a yes lasts 90 seconds, or the session it is for, and four at the most are kept (NativeSeedBridge.swift `dropSpentCardApprovals`)
  g.now = now || (() => Date.now());
  const dropSpent = () => {
    const now = g.now();
    g.approvals = g.approvals.filter((x) => !((now - x.at > 90000 && !(x.a.lift && x.session !== null))
      || (x.session !== null && (x.session !== g.session || !g.open))));
  };
  g.approve = (m) => {
    g.trace.push({ step: 'approve', body: m });
    const a = { label: m.label, value: m.value !== undefined ? bytes(m.value) : null, mint: m.mint ? hex(Buffer.from(String(m.mint), 'ascii')) : null,
                units: m.units ? m.units.map((u) => (u === 'usd' ? 1 : 0)) : null, figures: m.figures || null, off: m.off || null, card: m.card || null, keep: !!m.keep, lift: !!m.lift,
                numbers: m.numbers ? Object.assign({}, m.numbers) : null, cents: m.unit === 'usd' ? true : m.unit === 'sat' ? false : null,
                rate: typeof m.rate === 'number' ? m.rate : null };
    const own = Object.assign({}, a, { lift: false });
    const liftOnly = a.label === 'set-limit' && !a.figures;
    const list = a.lift ? (liftOnly ? [Object.assign({}, a, { lift: true })] : [own, { label: 'set-limit', card: a.card, lift: true }]) : [a];
    list.forEach((x) => {
      if (x.keep) g.moves = g.moves.filter((y) => y.card !== x.card).concat([x]).slice(-16);
      else { g.approvals.push({ a: x, session: null, at: g.now() }); if (g.approvals.length > 4) g.approvals.splice(0, g.approvals.length - 4); }
    });
  };
  g.begin = () => {
    g.trace.push({ step: 'begin' });
    g.session += 1; g.open = true; g.seen = fresh();
    dropSpent();
    g.approvals.forEach((x) => { if (x.session === null) x.session = g.session; });
  };
  g.again = () => { g.trace.push({ step: 'again' }); g.seen = fresh(); };
  g.end = () => { g.trace.push({ step: 'end' }); g.open = false; g.seen = fresh(); dropSpent(); };
  /* a SELECT answered (CardOwnerGate.selected, CardOwner.seenAfterSelect, iOS 51ad6121 NFC-H1): chosen again, the card dropped its
   * owner's grant, and so do the grant and the limits it showed here (its key stays); refused, nothing of the card is kept */
  g.selected = (chosen) => {
    g.trace.push({ step: 'selected', chosen });
    if (!chosen) { g.seen = fresh(); return; }
    g.seen.granted = false; g.seen.limits = null;
  };
  /* the page is gone (CardOwnerGate.pageGone, iOS 64b732e3 M5): its session ends and its yeses go */
  g.pageGone = () => { g.trace.push({ step: 'pageGone' }); g.end(); g.approvals = []; };
  /* CardOwner.loadSigns (iOS 64b732e3, M5): a load is signed only for the card held, as it gave its key, in a session open now */
  g.loadAllows = (m) => g.open && !!g.seen.key && g.seen.key === String(m.key).toLowerCase();
  g.saw = (apdu, answer) => {
    const c = bytes(apdu), a = bytes(answer);
    // a card of 2.3 answers its owner's grant 6200 (the grant given, nothing written); every other answer read here is 9000
    const grantGiven = c.length >= 4 && c[1] === 0x45 && a.length === 2 && a[0] === 0x62 && a[1] === 0x00;
    if (c.length < 4 || a.length < 2 || !(grantGiven || (a[a.length - 2] === 0x90 && a[a.length - 1] === 0x00))) return;
    // (only the answers the rule reads: GET_INFO, GET_KEY, GET_CARD and the owner's grant)
    if ([0x01, 0x10, 0x16, 0x32, 0x33, 0x43, 0x45, 0x51].includes(c[1])) g.trace.push({ step: 'saw', apdu, answer });
    const body = a.slice(0, -2);
    if (c[1] === 0x01) {
      const l = limitsSeen(body, g.seen.granted);
      if (l) { g.seen.limits = l; settle(l); }
      if ([29, 30, 42, 43, 51, 55, 59].includes(body.length) && body[16] === 0) g.seen.unowned = true;
      if ([29, 30, 42, 43, 51, 55, 59].includes(body.length) && body[16] === 1) g.seen.owned = true;
      // the rate, said to its owner's grant alone
      if (g.seen.granted && (body.length === 51 || body.length === 55 || body.length === 59)) {
        g.seen.rate = u32(body, 44);
        g.seen.said = g.seen.rate;
        // a card with no agreed rate kept: the rate it holds now taken as the one agreed, at this first owner's read
        adopt();
      }
    } else if (c[1] === 0x10) {
      if (body.length === 33) {
        if (g.seen.key !== hex(body)) g.seen.setUpBefore = g.setUp.includes(hex(body));
        g.seen.key = hex(body);
        adopt();
      }
    } else if (c[1] === 0x43) { if (g.seen.key) keepSetUp(g.seen.key); }
    else if (c[1] === 0x16) {
      if (body.length >= 107 && body[105] >= 1 && body[105] <= 80 && (body.length === 106 + body[105] || body.length === 109 + body[105])) {
        g.seen.unit = body[2]; g.seen.mint = hex(body.slice(106, 106 + body[105]));
        g.seen.budget = body[77] === 0 ? 7 : body[77]; g.seen.window = body[87];
      }
    } else if (c[1] === 0x33) {
      // the holder's numbers at a first set-up, pegged at those sats (CardsPegs)
      const v = c.slice(5, 5 + c[4]);
      // only in the tap that sets the card up, and never over a peg kept for the key (CardOwner.pegsAtSetUp, iOS 64b732e3, H3)
      if (g.seen.key && g.seen.unowned && !g.seen.setUpBefore && !g.pegs.some((x) => x.card === g.seen.key)
        && [4, 8, 12, 13, 17, 18].includes(v.length)) keepPeg(g.seen.key, figuresOf(v), rateOf(v) || 0);
    } else if (c[1] === 0x51 && c[2] === 0) {
      // only after this phone signed a reset for that key in the tap (CardOwner.dropsAtReset)
      if (g.seen.key && g.seen.resetSigned === g.seen.key) {
        g.setUp = g.setUp.filter((k) => k !== g.seen.key); g.pegs = g.pegs.filter((x) => x.card !== g.seen.key); g.seen.resetSigned = null;
      }
    } else if (c[1] === 0x45) g.seen.granted = true;
    else if (c[1] === 0x32 && g.seen.moveSigned) { const k = g.seen.moveSigned; g.moves = g.moves.filter((x) => x.card !== k); g.seen.moveSigned = null; }
  };
  // cardOwnerAllows: true where the phone signs `m` ({ key, label, nonce, value }, a label other than load)
  g.allows = (m) => {
    // a wallet call a suite makes with the card as its link has no session the phone carried: nothing to hold it to
    if (m.label === 'load') return false;
    const value = bytes(m.value);
    const key = String(m.key).toLowerCase();
    const r = Object.assign({}, m, { key });
    let yes = false;
    dropSpent();
    const inSession = (x) => x.session === g.session && g.open;
    const asked = figuresOf(value);
    // the card held gave its key in this tap, and what is signed is for it
    if (!g.seen.key || g.seen.key !== key) yes = false;
    else if (m.label === 'set-limit' && g.approvals.some((x) => inSession(x) && x.a.lift && matches(r, value, x.a))
             && (() => { const k = g.lifts.find((x) => x.card === key); return !k || holds(k, g.seen.limits); })() && g.seen.limits) {
      g.lifts = g.lifts.filter((x) => x.card !== key).concat([{ card: key, from: Object.assign({}, g.seen.limits) }]).slice(-16);
      yes = true;
    } else if (unasked(r, value)) {
      // a card set up in this tap is kept as one that has taken an owner, or nothing is signed for it (a full list keeps no new key)
      yes = !(m.label === 'set-limit' && g.seen.unowned) || keepSetUp(key);
    }
    else if (m.label === 'set-limit' && g.seen.limits && rateKept(value) && rateAgreed(key, value) && settingsKept(value) && g.lifts.some((x) => x.card === key && asked.day === x.from.day
             && (x.from.tap === undefined || asked.tap === x.from.tap) && Object.keys(asked).every((f) => x.from[f] === asked[f])
             && g.seen.limits.day === 0 && (x.from.tap === undefined || g.seen.limits.tap === 0))) yes = true;
    else {
      const i = g.approvals.findIndex((x) => inSession(x) && !x.a.lift && matches(r, value, x.a));
      if (i >= 0) {
        // a bitcoin card's figures the keeper set, pegged at the sats signed now
        if (m.label === 'set-limit' && g.seen.unit === 0 && g.approvals[i].a.numbers && g.approvals[i].a.cents === false) keepPeg(key, g.approvals[i].a.numbers);
        // a rate the yes named, written: the rate agreed
        if (m.label === 'set-limit' && g.approvals[i].a.rate != null && rateOf(value) === g.approvals[i].a.rate) keepPeg(key, {}, g.approvals[i].a.rate);
        g.approvals.splice(i, 1);
        if (m.label === 'set-limit') g.lifts = g.lifts.filter((x) => x.card !== key);
        yes = true;
      } else if (m.label === 'set-card') {
        // a kept move: used up only when the card takes the record (SET_CARD answered 9000, `saw`)
        const j = g.moves.findIndex((x) => x.keep && x.card === key && matches(r, value, x));
        if (j >= 0) { g.seen.moveSigned = key; yes = true; }
      }
    }
    if (yes && m.label === 'set-limit' && g.seen.limits) g.seen.limits = Object.assign({}, g.seen.limits, asked);
    if (yes && m.label === 'set-limit' && rateOf(value) !== null) { g.seen.rate = rateOf(value); g.seen.rateSigned = true; }
    if (yes && m.label === 'reset') g.seen.resetSigned = key;
    g.trace.push({ step: 'sign', body: { key: m.key, label: m.label, nonce: m.nonce, value: m.value }, allowed: yes });
    (yes ? g.signed : []).push(m.label + ' ' + m.value);
    if (!yes) {
      g.declined.push(m.label + ' ' + m.value);
    }
    return yes;
  };
  return g;
}

module.exports = { makeGate };
