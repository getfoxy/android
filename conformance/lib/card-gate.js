'use strict';
/* card-gate.js — the keeper's yes and the owner key's rule, as the phone holds them (Build 26).
 *
 * The rule of NativeSeedBridge.swift `cardOwnerAllows` and CardOwner (NUT13.swift), which Android ports as
 * app/src/main/java/io/islandbitcoin/foxy/bridge/CardOwnerGate.kt: the yeses given before a card session
 * (cardOwnerApprove), each for the next session to begin and ending with it or after 90 s (a lift's lasting its
 * session), four at the most; the card's own answers as the session carried them (its key, its limits after the
 * owner's grant, its record); what signs unasked; a lift and the limits it put back; moves kept for a later tap.
 * Ported from iOS's own model of it (tests/harness.js `cardGate`, at the pin), with one difference: iOS's model
 * signs anything asked outside a card session (for its suites that drive a card without a session), and this one
 * signs nothing there, as the phone does (no session, no card key said in it). The Kotlin and this model are both
 * held to tests/fixtures/card-gate-flows.json (CardOwnerGateTest, harness.test.js).
 */
function makeGate(now) {
  const hex = (b) => Buffer.from(b).toString('hex');
  const bytes = (h) => [...Buffer.from(String(h || ''), 'hex')];
  const u32 = (b, i) => ((b[i] << 24) >>> 0) + (b[i + 1] << 16) + (b[i + 2] << 8) + b[i + 3];
  const figuresOf = (v) => { const o = {}; if (v.length >= 4) o.day = u32(v, 0); if (v.length >= 8) o.tap = u32(v, 4); if (v.length >= 12) o.noPin = u32(v, 8); return o; };
  const limitsSeen = (a, granted) => {
    if (a.length === 29 || a.length === 30) return (a[0] === 0 || (a[0] === 1 && a[1] < 3)) ? { day: u32(a, 12) } : null;
    if (![42, 51, 55].includes(a.length)) return null;
    const o = { day: u32(a, 12), noPin: u32(a, 34) };
    if (granted || (a[6] & 16) === 0) o.tap = u32(a, 30);
    return o;
  };
  const recordMint = (v) => (v.length > 100 && v.length >= 100 + v[99]) ? { unit: v[0], mint: hex(v.slice(100, 100 + v[99])) } : null;
  // setUp (a935dcbb): the keys of the cards this phone has seen take an owner, the newest last, 512 at the most
  const g = { approvals: [], moves: [], lifts: [], setUp: [], session: 0, open: false, declined: [], signed: [] };
  const fresh = () => ({ limits: null, unowned: false, granted: false, key: null, unit: null, mint: null, moveSigned: null, setUpBefore: false });
  const keepSetUp = (k) => { if (!g.setUp.includes(k)) g.setUp = g.setUp.concat([k]).slice(-512); };
  g.seen = fresh();
  g.now = now || (() => Date.now());
  const isLift = (asked, seen) => {
    const l = seen.limits;
    if (!l || !((l.day || 0) > 0 || (l.tap || 0) > 0)) return false;
    if (!Object.keys(asked).every((f) => l[f] !== undefined) || asked.day !== 0) return false;
    if (l.tap !== undefined && asked.tap !== 0) return false;
    if (asked.noPin !== undefined && asked.noPin !== l.noPin) return false;
    return true;
  };
  const holds = (lift, l) => !!l && Object.keys(lift.from).every((f) => l[f] === lift.from[f]);
  const matches = (m, value, a) => {
    if (a.label !== m.label) return false;
    if (a.card && a.card !== m.key) return false;
    if (['change-pin', 'reset', 'set-owner'].includes(m.label)) return hex(a.value || []) === hex(value);
    if (m.label === 'set-card') { const r = recordMint(value); return !!r && r.mint === a.mint && (!a.units || a.units.includes(r.unit)); }
    if (m.label === 'set-limit') {
      const asked = figuresOf(value);
      if (a.lift) return isLift(asked, g.seen);
      // a figure set: no limit (0) only where the keeper set none (`off`), and a limit where they set one
      return Object.keys(asked).every((f) => ((a.figures || []).includes(f)
        ? (asked[f] === 0) === (a.off || []).includes(f)
        : !!(g.seen.limits && g.seen.limits[f] === asked[f])));
    }
    return false;
  };
  const unasked = (m, value) => {
    if (m.label === 'set-limit') {
      if (g.seen.unowned && !g.seen.setUpBefore) return true;
      const l = g.seen.limits, asked = figuresOf(value);
      return value.length === 16 && !!l && Object.keys(asked).every((f) => l[f] === asked[f]);
    }
    if (m.label === 'set-card') { const r = recordMint(value); return !!r && g.seen.unit != null && r.unit === g.seen.unit && r.mint === g.seen.mint; }
    return false;
  };
  const settle = (l) => {
    if (!g.seen.key || !l) return;
    g.lifts = g.lifts.filter((x) => !(x.card === g.seen.key && holds(x, l)));
  };
  const dropSpent = () => {
    const t = g.now();
    g.approvals = g.approvals.filter((x) => !((t - x.at > 90000 && !(x.a.lift && x.session !== null))
      || (x.session !== null && (x.session !== g.session || !g.open))));
  };
  /* a yes the keeper gave, already held to CardOwner.approval's shapes */
  g.approve = (m) => {
    const a = { label: m.label, value: m.value !== undefined ? bytes(m.value) : null, mint: m.mint ? hex(Buffer.from(String(m.mint), 'ascii')) : null,
                units: m.units ? m.units.map((u) => (u === 'usd' ? 1 : 0)) : null, figures: m.figures || null,
                off: m.off && m.off.length ? m.off : null,
                card: m.card ? String(m.card).toLowerCase() : null, keep: m.keep === true, lift: m.lift === true };
    const own = Object.assign({}, a, { lift: false });
    const liftOnly = a.label === 'set-limit' && !a.figures;
    const list = a.lift ? (liftOnly ? [Object.assign({}, a, { lift: true })] : [own, { label: 'set-limit', card: a.card, lift: true }]) : [a];
    list.forEach((x) => {
      if (x.keep) g.moves = g.moves.filter((y) => y.card !== x.card).concat([x]).slice(-16);
      else { g.approvals.push({ a: x, session: null, at: g.now() }); if (g.approvals.length > 4) g.approvals.splice(0, g.approvals.length - 4); }
    });
  };
  g.begin = () => {
    g.session += 1; g.open = true; g.seen = fresh();
    dropSpent();
    g.approvals.forEach((x) => { if (x.session === null) x.session = g.session; });
  };
  g.again = () => { g.seen = fresh(); };
  g.end = () => { g.open = false; g.seen = fresh(); dropSpent(); };
  g.saw = (apdu, answer) => {
    const c = bytes(apdu), a = bytes(answer);
    if (c.length < 4 || a.length < 2 || a[a.length - 2] !== 0x90 || a[a.length - 1] !== 0x00) return;
    const body = a.slice(0, -2);
    if (c[1] === 0x01) {
      const l = limitsSeen(body, g.seen.granted);
      if (l) { g.seen.limits = l; settle(l); }
      if ([29, 30, 42, 51, 55].includes(body.length) && body[16] === 0) g.seen.unowned = true;
    } else if (c[1] === 0x10) {
      if (body.length === 33) { const k = hex(body); if (g.seen.key !== k) g.seen.setUpBefore = g.setUp.includes(k); g.seen.key = k; }
    } else if (c[1] === 0x43) { if (g.seen.key) keepSetUp(g.seen.key); }
    else if (c[1] === 0x16) {
      if (body.length >= 107 && body[105] >= 1 && body[105] <= 80 && (body.length === 106 + body[105] || body.length === 109 + body[105])) {
        g.seen.unit = body[2]; g.seen.mint = hex(body.slice(106, 106 + body[105]));
      }
    } else if (c[1] === 0x45) g.seen.granted = true;
    else if (c[1] === 0x32 && g.seen.moveSigned) { const k = g.seen.moveSigned; g.moves = g.moves.filter((x) => x.card !== k); g.seen.moveSigned = null; }
  };
  /* cardOwnerAllows: true where the phone signs `m` ({ key, label, nonce, value }, a label other than load) */
  g.allows = (m) => {
    if (m.label === 'load') return false;
    const value = bytes(m.value);
    const key = String(m.key).toLowerCase();
    const r = Object.assign({}, m, { key });
    let yes = false;
    dropSpent();
    const inSession = (x) => x.session === g.session && g.open;
    const asked = figuresOf(value);
    // the card held gave its key in this session, and what is signed is for it
    if (!g.seen.key || g.seen.key !== key) yes = false;
    else if (m.label === 'set-limit' && g.approvals.some((x) => inSession(x) && x.a.lift && matches(r, value, x.a))
             && (() => { const k = g.lifts.find((x) => x.card === key); return !k || holds(k, g.seen.limits); })() && g.seen.limits) {
      g.lifts = g.lifts.filter((x) => x.card !== key).concat([{ card: key, from: Object.assign({}, g.seen.limits) }]).slice(-16);
      yes = true;
    } else if (unasked(r, value)) {
      // a card set up in this tap is kept as one that has taken an owner
      if (m.label === 'set-limit' && g.seen.unowned) keepSetUp(key);
      yes = true;
    }
    else if (m.label === 'set-limit' && g.seen.limits && g.lifts.some((x) => x.card === key && asked.day === x.from.day
             && (x.from.tap === undefined || asked.tap === x.from.tap) && Object.keys(asked).every((f) => x.from[f] === asked[f])
             && g.seen.limits.day === 0 && (x.from.tap === undefined || g.seen.limits.tap === 0))) yes = true;
    else {
      const i = g.approvals.findIndex((x) => inSession(x) && !x.a.lift && matches(r, value, x.a));
      if (i >= 0) {
        g.approvals.splice(i, 1);
        if (m.label === 'set-limit') g.lifts = g.lifts.filter((x) => x.card !== key);
        yes = true;
      } else if (m.label === 'set-card') {
        const j = g.moves.findIndex((x) => x.keep && x.card === key && matches(r, value, x));
        if (j >= 0) { g.seen.moveSigned = key; yes = true; }
      }
    }
    if (yes && m.label === 'set-limit' && g.seen.limits) g.seen.limits = Object.assign({}, g.seen.limits, asked);
    (yes ? g.signed : g.declined).push(m.label + ' ' + m.value);
    return yes;
  };
  return g;
}

module.exports = { makeGate };
