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
 *
 * Brought up to iOS build 3 (b377babd, tests/harness.js `cardGate`): the phone's own nonce for a tap's AUTH (`nonce`,
 * cardAuthNonce) and the AUTH proved over it, once; this phone's owner key for each card (`ownerKey`, cardOwnerKey's
 * answer) and a claim noted and pegged only for it; a set-up's numbers held at SET_LIMIT_PIN and pegged only at the claim
 * of a proved card, and only numbers the keeper can set; the card's figures adopted as the keeper's at its first owner's
 * read (`held`) and a limit with nobody asked held to them; a said rate outside 100 to 20,000 never agreed; "no owner"
 * and "an owner" never both held; another key in one tap starts the card afresh; only a whole reset forgets a card.
 *
 * Brought up to iOS build 4 (d0deb8bb, tests/harness.js `cardGate`, merged from iOS's own function: Android's differences above are
 * the few lines that remain different): a card's record, budget and switch believed only from a card that proved its key in the tap
 * (and kept for it in its peg), a record or limit signed held until the card answers 9000, a REFRESH header within three hours of the
 * clock, a set-card only for the record kept, `needsProof` (cardOwnerNeedsProof), and the recording's `nonce` step.
 */
const crypto = require('crypto');

// secp256k1, for BIP-340 verification of a card's AUTH (CardOwner.authProved): plain BigInt arithmetic
const SECP_P = BigInt('0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F');
const SECP_N = BigInt('0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141');
const SECP_G = [BigInt('0x79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798'),
  BigInt('0x483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8')];
const fmod = (a, m) => ((a % m) + m) % m;
function fpow(b, e, m) { let r = 1n; b = fmod(b, m); while (e > 0n) { if (e & 1n) r = r * b % m; b = b * b % m; e >>= 1n; } return r; }
const finv = (a) => fpow(a, SECP_P - 2n, SECP_P);
function ptAdd(a, b) {
  if (!a) return b;
  if (!b) return a;
  if (a[0] === b[0] && fmod(a[1] + b[1], SECP_P) === 0n) return null;
  const l = a[0] === b[0] && a[1] === b[1] ? fmod(3n * a[0] * a[0] * finv(2n * a[1]), SECP_P) : fmod((b[1] - a[1]) * finv(b[0] - a[0]), SECP_P);
  const x = fmod(l * l - a[0] - b[0], SECP_P);
  return [x, fmod(l * (a[0] - x) - a[1], SECP_P)];
}
function ptMul(k, P) { let R = null, Q = P; while (k > 0n) { if (k & 1n) R = ptAdd(R, Q); Q = ptAdd(Q, Q); k >>= 1n; } return R; }
const big = (b) => BigInt('0x' + (Buffer.from(b).toString('hex') || '0'));
const n32 = (x) => Buffer.from(x.toString(16).padStart(64, '0'), 'hex');
const sha = (...parts) => crypto.createHash('sha256').update(Buffer.concat(parts.map((p) => Buffer.from(p)))).digest();
const tagged = (tag, ...parts) => { const t = sha(Buffer.from(tag)); return sha(t, t, ...parts); };
// BIP-340 verification of `sig` (64 bytes) over a 32-byte digest by the x of a compressed key (33 bytes)
function schnorrVerify(key, digest, sig) {
  try {
    key = Buffer.from(key); sig = Buffer.from(sig);
    if (key.length !== 33 || (key[0] !== 2 && key[0] !== 3) || sig.length !== 64) return false;
    const x = big(key.subarray(1));
    if (x >= SECP_P) return false;
    let y = fpow(fmod(x * x * x + 7n, SECP_P), (SECP_P + 1n) / 4n, SECP_P);
    if (fmod(y * y, SECP_P) !== fmod(x * x * x + 7n, SECP_P)) return false;
    if (y & 1n) y = SECP_P - y;
    const P = [x, y];
    const r = big(sig.subarray(0, 32)), sv = big(sig.subarray(32, 64));
    if (r >= SECP_P || sv >= SECP_N) return false;
    const e = big(tagged('BIP0340/challenge', sig.subarray(0, 32), n32(x), digest)) % SECP_N;
    const R = ptAdd(ptMul(sv, SECP_G), ptMul(fmod(SECP_N - e, SECP_N), P));
    return !!R && (R[1] & 1n) === 0n && R[0] === r;
  } catch (err) { return false; }
}

// the largest figure the keeper can set (CardOwner.MOST_FIGURE, the keypad's nine digits), and the rates a yes may name
const MOST_FIGURE = 999999999, RATE_LOWEST = 100, RATE_HIGHEST = 20000;
// the keys kept as set up and the pegs kept, at the most (CardOwner.mostSetUp, mostPegs)
const MOST_PEGS = 512, MOST_SETUP = 512;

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
    said: null, rateSigned: false, resetSigned: null, budget: null, window: null, heldPegs: null, proved: false, authNonce: null,
    // a record and a limit this phone signed in the tap, until the card answers 9000 to it (CardOwner.Seen.recordSigned, FOXY-HIGH-16)
    recordSigned: null, limitSigned: null });
  g.seen = fresh();
  /* sixteen random bytes for this tap's AUTH, made by the phone (cardAuthNonce, FoxyBridge+Flashcard.swift): only for the card that gave
   * its key in an open session; kept in the tap's `seen` and used once. An AUTH proves the key only over them (B3-H7). Null: refused. */
  g.nonce = () => {
    if (!g.open || !g.seen.key) return null;
    g.seen.authNonce = crypto.randomBytes(16).toString('hex');
    // recorded, so the replay hands the Swift the same nonce the card signed over (CardGateReplayTests)
    g.trace.push({ step: 'nonce', nonce: g.seen.authNonce });
    return g.seen.authNonce;
  };
  /* this phone's owner key for each card it was asked for (cardOwnerKey's answer, FoxyBridge.cardOwnerKeys, the newest 16): a claim is
   * noted and pegged only where it gave the card that key (CardOwner.claimIsOurs, external audit 2026-11-23 B3-H7) */
  g.ownerKeys = {};
  g.ownerKey = (card, pub) => {
    card = String(card).toLowerCase(); pub = String(pub).toLowerCase();
    g.trace.push({ step: 'ownerKey', card, pub });
    delete g.ownerKeys[card]; g.ownerKeys[card] = pub;
    const all = Object.keys(g.ownerKeys);
    if (all.length > 16) delete g.ownerKeys[all[0]];
  };
  // the owner key a claim (SET_OWNER P1 = 0) gives the card: its data's first 65 bytes, from 04 (CardOwner.claimOwner)
  const claimOwner = (c) => (c.length >= 5 && c[2] === 0 && [65, 81, 145, 161].includes(c[4]) && c.length >= 5 + c[4] && c[5] === 4 ? hex(c.slice(5, 70)) : null);
  /* a limit's rate (17 or 18 bytes, at 13; a shorter limit carries none): within half and twice the rate the card holds as this tap knows
   * it (`seen.rate`: the one it said to its owner's grant, or one signed after it; CardOwner.rateKept), and a price (100,000,000 / rate)
   * within 10% of the price the keeper last agreed to for the card, the card's own included, up or down: rate x 11 >= agreed x 10 and
   * rate x 9 <= agreed x 10, exactly (CardOwner.rateAgreed, rateWithin; whole numbers under 2^36, which a double holds exactly); with
   * none agreed, only none, on a card that said none. Its
   * budget (byte 12) and no-PIN switch (byte 17) the card's own as its record said them in this tap (CardOwner.settingsKept) */
  const rateOf = (v) => (v.length === 17 || v.length === 18 ? u32(v, 13) : null);
  const near = (r, c) => c != null && (c === 0 ? r === 0 : r * 2 >= c && r <= c * 2);
  const within = (r, agreed) => agreed > 0 && r * 11 >= agreed * 10 && r * 9 <= agreed * 10;
  // the rate the keeper last agreed to for the card (CardOwner.Peg.rate, agreedRate), 0 for none
  const agreedOf = (key) => (g.pegs.find((x) => x.card === key) || {}).rate || 0;
  const rateKept = (v) => rateOf(v) === null || near(rateOf(v), g.seen.rate);
  const rateAgreed = (key, v) => rateOf(v) === null || (agreedOf(key) > 0 ? within(rateOf(v), agreedOf(key)) : rateOf(v) === 0 && g.seen.said === 0);
  const rateHeld = (key, v) => rateKept(v) && rateAgreed(key, v);
  /* (as kept for the card in its peg, `Peg.budget` and `Peg.window`, or where none is kept as said in this tap: CardOwner.settingsKept,
   * FOXY-HIGH-16) */
  const pegOf = (key) => g.pegs.find((x) => x.card === key) || null;
  // (the tap's own only from a card that proved its key in it, on every path: R3)
  const settingsKept = (v, key, s) => {
    const seen = trusted(s || g.seen), peg = pegOf(key) || {};
    const budget = peg.budget != null ? peg.budget : seen.budget, window = peg.window != null ? peg.window : seen.window;
    return (v.length < 13 || v[12] === budget) && (v.length !== 18 || v[17] === window);
  };
  /* what a tap's own answers stand for when nobody is asked: all of them for a card that proved its key in this tap, and where it did not,
   * nothing of its record (CardOwner.trusted, FOXY-HIGH-16) */
  const trusted = (s) => (s.proved ? s : Object.assign({}, s, { unit: null, mint: null, budget: null, window: null }));
  // the card's unit and mint as kept for it (Peg, pinned together), or where none is kept as said in this tap (CardOwner.recordHeld)
  const recordHeld = (key, s) => {
    const peg = pegOf(key);
    if (peg && peg.unit != null && peg.mint != null) return { unit: peg.unit, mint: peg.mint };
    return s.key === key && s.unit != null && s.mint != null ? { unit: s.unit, mint: s.mint } : null;
  };
  // a REFRESH header's time (bytes 68 to 71, little-endian) within 3 h of the phone's clock (CardOwner.headerFresh, FOXY-HIGH-17)
  const headerFresh = (v) => (v.length === 80 || v.length === 81)
    && Math.abs(g.now() / 1000 - (v[68] + v[69] * 256 + v[70] * 65536 + v[71] * 16777216)) <= 3 * 3600;
  /* each figure the one kept as the keeper's (the peg), or on a bitcoin card within half and twice of the sats it was kept at; never
   * merely what the card said in this tap, which a relay can rewrite (CardOwner.repegged, AND-H10) */
  const repegged = (key, v, s) => {
    const seen = s || g.seen;
    if (!seen.limits) return false;
    const found = g.pegs.find((x) => x.card === key) || {};
    const peg = found.figures || {}, held = found.held || {};
    // a bitcoin card as kept for it, or as it said in this tap where none is kept (FOXY-HIGH-16)
    const unit = found.unit != null ? found.unit : seen.unit;
    return Object.entries(figuresOf(v)).every(([f, n]) => {
      // a figure kept at 0 (turned off) passes only as 0, to a card that says 0
      if (peg[f] !== undefined) {
        if (n === peg[f]) return peg[f] !== 0 || seen.limits[f] === 0;
        return unit === 0 && peg[f] !== 0 && n * 2 >= peg[f] && n <= peg[f] * 2;
      }
      // held as the card had it at its first owner's read: exactly, never re-pegged
      if (held[f] === undefined) return false;
      return n === held[f] && (held[f] !== 0 || seen.limits[f] === 0);
    });
  };
  const keepPeg = (key, figs, rate) => {
    const was = g.pegs.find((x) => x.card === key) || {};
    const kept = { card: key, figures: Object.assign({}, was.figures || {}, figs || {}) };
    if (was.held) kept.held = Object.assign({}, was.held);
    const r = rate > 0 ? rate : (was.rate || 0);
    if (r > 0) kept.rate = r;
    ['unit', 'mint', 'budget', 'window'].forEach((k) => { if (was[k] != null) kept[k] = was[k]; });
    g.pegs = g.pegs.filter((x) => x.card !== key).concat([kept]).slice(-MOST_PEGS);
  };
  // the card's peg with its record (unit and mint) and the budget and switch given, where given (CardPegs.keep(card:record:budget:window:))
  const settlePeg = (key, o) => {
    keepPeg(key, {});
    const kept = pegOf(key);
    if (o.unit != null && o.mint != null) { kept.unit = o.unit; kept.mint = o.mint; }
    if (o.budget != null) kept.budget = o.budget;
    if (o.window != null) kept.window = o.window;
  };
  const budgetOf = (v) => (v.length >= 13 ? v[12] : null);
  const windowOf = (v) => (v.length === 18 ? v[17] : null);
  /* a card that proved its key in this tap: its record (unit and mint together), budget and switch kept where its peg had none of them
   * yet, and only while the pegs kept have room (CardOwner.recordAdopted, FOXY-HIGH-16) */
  const adoptRecord = (key) => {
    const s = g.seen;
    if (!key || !s.proved || !s.owned || s.key !== key) return;
    const was = pegOf(key);
    if (!was && g.pegs.length >= MOST_PEGS) return;
    const add = {};
    if ((!was || was.unit == null || was.mint == null) && s.unit != null && s.mint != null) { add.unit = s.unit; add.mint = s.mint; }
    if ((!was || was.budget == null) && s.budget != null) add.budget = s.budget;
    if ((!was || was.window == null) && s.window != null) add.window = s.window;
    if (Object.keys(add).length) settlePeg(key, add);
  };
  /* a card's rate at an owner's read taken as the one agreed (CardOwner.seedsAgreed): one it said, for a card with none agreed, not once a
   * rate was signed in the tap, and only while the pegs kept have room (once full, a card missing from them may have been pushed out) */
  // the card keys seen take an owner (CardsSetUp, CardOwner.keepSetUp): none pushed out; once full, a new one is not kept
  const keepSetUp = (key) => {
    if (g.setUp.includes(key)) { g.setUp = g.setUp.filter((k) => k !== key).concat([key]); return true; }
    if (g.setUp.length >= MOST_SETUP) return false;
    g.setUp = g.setUp.concat([key]);
    return true;
  };
  // (only a rate the keeper could agree to here, RATE_LOWEST to RATE_HIGHEST: external audit 2026-11-23, B3-H7)
  // (and only from a card that proved its key in this tap: FOXY-HIGH-16)
  const seedsAgreed = (key, said, signed) => said >= RATE_LOWEST && said <= RATE_HIGHEST && !signed && g.seen.proved && !(agreedOf(key) > 0) && g.pegs.length < MOST_PEGS;
  const adopt = (key) => { if (key && seedsAgreed(key, g.seen.said, g.seen.rateSigned)) keepPeg(key, {}, g.seen.said); };
  /* the figures a card said to its owner's grant, kept as the keeper's where none are kept for them: a card that said it has an owner,
   * no lift kept for it, nothing signed in the tap, and room in the pegs (CardOwner.figuresAdopted, AND-H10) */
  const adoptFigures = (key) => {
    const l = g.seen.limits;
    // (only from a card that proved its key in this tap: FOXY-HIGH-16)
    if (!key || !l || !g.seen.proved || !g.seen.owned || !g.seen.granted || g.seen.rateSigned || g.seen.key !== key || g.lifts.some((x) => x.card === key)) return;
    const peg = g.pegs.find((x) => x.card === key);
    if (!peg && g.pegs.length >= MOST_PEGS) return;
    const have = Object.assign({}, (peg && peg.held) || {}, (peg && peg.figures) || {});
    const missing = {};
    // (a figure off, 0, or past the largest the keeper can set is not taken as the keeper's: CardOwner.figuresAdopted)
    Object.keys(l).forEach((f) => { if (have[f] === undefined && l[f] !== 0 && l[f] <= MOST_FIGURE) missing[f] = l[f]; });
    if (!Object.keys(missing).length) return;
    keepPeg(key, {});
    const kept = g.pegs.find((x) => x.card === key);
    kept.held = Object.assign({}, kept.held || {}, missing);
  };
  const isLift = (asked, seen, value, key) => {
    const l = seen.limits;
    if (!l || !((l.day || 0) > 0 || (l.tap || 0) > 0) || !rateHeld(key, value)) return false;
    if (!settingsKept(value, key) || !Object.keys(asked).every((f) => l[f] !== undefined) || asked.day !== 0) return false;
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
      if (a.lift) return isLift(asked, g.seen, value, m.key);
      // the rate the keeper was shown, or the card's own, or one within 10% of the one agreed
      if (rateOf(value) !== null && rateOf(value) !== a.rate && !rateHeld(m.key, value)) return false;
      // the rate alone: that rate, every figure the card's own (`held`)
      if (!a.figures) {
        const others = held(m.key);
        return a.rate != null && rateOf(value) === a.rate && settingsKept(value, m.key) && !!others && Object.keys(asked).every((f) => others[f] === asked[f]);
      }
      // the numbers in its record's unit as it said it, its budget and switch its own
      if (!a.numbers || typeof a.cents !== 'boolean') return false;
      const rec = recordHeld(m.key, g.seen), unit = rec ? rec.unit : g.seen.unit;
      if (unit == null || (unit === 1) !== a.cents || !settingsKept(value, m.key)) return false;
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
      // (never on the card's own "no owner": NUT13.swift `signsUnasked`, red team 2026-11-19)
      // the card's record as kept for it, or said in a tap it proved its key in (FOXY-HIGH-16)
      const said = trusted(g.seen);
      return rateOf(value) !== null && rateHeld(m.key, value) && settingsKept(value, m.key, said) && repegged(m.key, value, said);
    }
    // (only a header within 3 h of the phone's clock: FOXY-HIGH-17)
    if (m.label === 'refresh') return g.seen.owned && g.seen.key === m.key && headerFresh(value);
    if (m.label === 'set-card') {
      const r = recordMint(value), held = recordHeld(m.key, trusted(g.seen));
      return !!r && !!held && r.unit === held.unit && r.mint === held.mint;
    }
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
    // a rate a yes names: a whole number of sats a dollar from the page's own price check, 100 to 20,000 (CardOwner.approval, rateLowest)
    if (m.rate !== undefined && !(typeof m.rate === 'number' && Number.isInteger(m.rate) && m.rate >= RATE_LOWEST && m.rate <= RATE_HIGHEST)) return false;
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
    if ([0x01, 0x10, 0x15, 0x16, 0x32, 0x33, 0x34, 0x43, 0x45, 0x51].includes(c[1])) g.trace.push({ step: 'saw', apdu, answer });
    const body = a.slice(0, -2);
    if (c[1] === 0x01) {
      const l = limitsSeen(body, g.seen.granted);
      if (l) { g.seen.limits = l; settle(l); }
      // "no owner" and "an owner" never both held (CardOwner.seenAfterInfo)
      if ([29, 30, 42, 43, 51, 55, 59].includes(body.length) && body[16] === 0) { g.seen.unowned = true; g.seen.owned = false; }
      if ([29, 30, 42, 43, 51, 55, 59].includes(body.length) && body[16] === 1) { g.seen.owned = true; g.seen.unowned = false; }
      adoptFigures(g.seen.key);
      /* and its record, now that "has an owner" is known: a tap that reads GET_KEY, AUTH, the grant, GET_CARD and GET_INFO kept none, and a
       * limit in sats was signed for a card that proved itself a dollar card (CardOwnerGate.kt RECORD_KEPT_AT_INFO, backlog 551, M04; iOS harness at ab276d8b) */
      adoptRecord(g.seen.key);
      // the rate, said to its owner's grant alone
      if (g.seen.granted && (body.length === 51 || body.length === 55 || body.length === 59)) {
        g.seen.rate = u32(body, 44);
        g.seen.said = g.seen.rate;
        // a card with no agreed rate kept: the rate it holds now taken as the one agreed, at this first owner's read (either order)
        adopt(g.seen.key);
      }
    } else if (c[1] === 0x10) {
      if (body.length === 33) {
        // another key in the same tap is another card: nothing the first one said is this one's (AND-H10)
        if (g.seen.key && g.seen.key !== hex(body)) g.seen = fresh();
        if (g.seen.key !== hex(body)) g.seen.setUpBefore = g.setUp.includes(hex(body));
        g.seen.key = hex(body);
        adopt(g.seen.key);
        adoptFigures(g.seen.key);
      }
    } else if (c[1] === 0x15) {
      /* AUTH: the card proved it holds the key it gave, checked here (CardOwner.authProved), only over the sixteen bytes the phone handed
       * out for this tap's AUTH (`g.nonce`), used once (B3-H7) */
      const nonce = g.seen.authNonce;
      g.seen.authNonce = null;
      if (g.seen.key && nonce && c.length >= 21 && c[4] === 16 && hex(c.slice(5, 21)) === nonce && body.length === 80) {
        const tag = sha(Buffer.from('CashuCard/auth'));
        const digest = sha(tag, tag, Buffer.from(c.slice(5, 21)), Buffer.from(body.slice(0, 16)), Buffer.from(g.seen.key, 'hex'));
        if (schnorrVerify(Buffer.from(g.seen.key, 'hex'), digest, Buffer.from(body.slice(16, 80)))) {
          g.seen.proved = true;
          // what it said before its proof, kept now that it is proved (FOXY-HIGH-16)
          adopt(g.seen.key); adoptFigures(g.seen.key); adoptRecord(g.seen.key);
        }
      }
    } else if (c[1] === 0x43) {
      /* the claim (P1 = 0; never the c's seal, P1 = 1, NFC-M5), and only one that gave the card this phone's own owner key for it (B3-H7):
       * the card's key kept as set up here, and the holder's numbers held from this tap's SET_LIMIT_PIN pegged now, only for a card that
       * proved its key in this tap, over this tap's nonce from the phone (CardOwner.pegsAtClaim, red team 2026-11-23 H3, B3-H7); then, whoever's key it
       * took, it is no longer one being set up */
      if (c[2] === 0) {
        const ours = !!(g.seen.key && g.ownerKeys[g.seen.key] && claimOwner(c) === g.ownerKeys[g.seen.key]);
        if (ours) keepSetUp(g.seen.key);
        const key = ours ? g.seen.key : null, v = g.seen.heldPegs;
        // proved in this tap, over this tap's nonce from the phone (B3-H7): a proof from an earlier tap stands for nothing
        const proved = g.seen.proved;
        // (only numbers the keeper can set here: each figure 0 to MOST_FIGURE, a rate 0 or RATE_LOWEST to RATE_HIGHEST, CardOwner.numbersSettable, B3-H7)
        const settable = Object.values(figuresOf(v || [])).every((n) => n <= MOST_FIGURE)
          && (rateOf(v || []) === null || rateOf(v || []) === 0 || (rateOf(v || []) >= RATE_LOWEST && rateOf(v || []) <= RATE_HIGHEST));
        if (key && v && proved && settable && g.seen.unowned && !g.seen.setUpBefore && !g.pegs.some((x) => x.card === key)
          && [4, 8, 12, 13, 17, 18].includes(v.length)) {
          keepPeg(key, figuresOf(v), rateOf(v) || 0);
          // with the budget and switch they carry (FOXY-HIGH-16)
          settlePeg(key, { budget: budgetOf(v), window: windowOf(v) });
        }
        g.seen.unowned = false; g.seen.heldPegs = null;
      }
    }
    else if (c[1] === 0x16) {
      if (body.length >= 107 && body[105] >= 1 && body[105] <= 80 && (body.length === 106 + body[105] || body.length === 109 + body[105])) {
        g.seen.unit = body[2]; g.seen.mint = hex(body.slice(106, 106 + body[105]));
        g.seen.budget = body[77] === 0 ? 7 : body[77]; g.seen.window = body[87];
        adoptRecord(g.seen.key);
      }
    } else if (c[1] === 0x33) {
      /* the holder's numbers at a first set-up, held for the claim (above) and pegged at those sats there (CardsPegs): only in the tap
       * that sets the card up, the card having said no owner and its key never set up here, and never over a peg kept for the key
       * (CardOwner.pegsAtSetUp) */
      const v = c.slice(5, 5 + c[4]);
      if (g.seen.key && g.seen.unowned && !g.seen.setUpBefore && !g.pegs.some((x) => x.card === g.seen.key)) g.seen.heldPegs = v;
    } else if (c[1] === 0x51 && c[2] === 0) {
      // only after this phone signed a reset for the key in this tap (CardOwner.dropsAtReset)
      if (g.seen.key && g.seen.resetSigned === g.seen.key) {
        g.setUp = g.setUp.filter((k) => k !== g.seen.key); g.pegs = g.pegs.filter((x) => x.card !== g.seen.key); g.seen.resetSigned = null;
      }
    } else if (c[1] === 0x45) g.seen.granted = true;
    else if (c[1] === 0x32) {
      if (g.seen.moveSigned) { const k = g.seen.moveSigned; g.moves = g.moves.filter((x) => x.card !== k); g.seen.moveSigned = null; }
      // the record this phone signed, taken: its mint and unit are the ones kept for the card (FOXY-HIGH-16)
      // (only from a card that proved its key in this tap: R3)
      // (let go at this 9000 either way: R6)
      const signed = g.seen.recordSigned;
      g.seen.recordSigned = null;
      const r = g.seen.key && g.seen.proved && signed ? recordMint(signed) : null;
      if (r) { g.seen.unit = r.unit; g.seen.mint = r.mint; settlePeg(g.seen.key, r); }
    } else if (c[1] === 0x34) {
      // a limit this phone signed, taken: the budget and switch it carries are the ones kept for the card (FOXY-HIGH-16), let go either way
      const v = g.seen.limitSigned;
      g.seen.limitSigned = null;
      if (v && g.seen.key && g.seen.proved && (budgetOf(v) != null || windowOf(v) != null)) settlePeg(g.seen.key, { budget: budgetOf(v), window: windowOf(v) });
    }
  };
  /* CardOwner.way: how the phone signs `m` ({ key, label, value }), with no side: 'lift' under a lift's yes; 'unasked'; 'putBack';
   * 'yes:i' for a yes it matches; null for none. `i` indexes this session's yeses, in order. */
  g.way = (m) => {
    const value = bytes(m.value);
    const key = String(m.key).toLowerCase();
    const r = Object.assign({}, m, { key });
    const asked = figuresOf(value);
    if (!g.seen.key || g.seen.key !== key) return null;
    const yeses = g.approvals.filter((x) => x.session === g.session && g.open).map((x) => x.a);
    if (m.label === 'set-limit' && g.seen.limits && yeses.some((a) => a.lift && matches(r, value, a))
        && (() => { const k = g.lifts.find((x) => x.card === key); return !k || holds(k, g.seen.limits); })()) return 'lift';
    if (unasked(r, value)) return 'unasked';
    if (m.label === 'set-limit' && g.seen.limits && rateHeld(key, value) && settingsKept(value, key) && g.lifts.some((x) => x.card === key && asked.day === x.from.day
        && (x.from.tap === undefined || asked.tap === x.from.tap) && Object.keys(asked).every((f) => x.from[f] === asked[f])
        && g.seen.limits.day === 0 && (x.from.tap === undefined || g.seen.limits.tap === 0))) return 'putBack';
    const n = yeses.findIndex((a) => !a.lift && matches(r, value, a));
    return n >= 0 ? 'yes:' + n : null;
  };
  // cardOwnerAllows: true where the phone signs `m` ({ key, label, nonce, value }, a label other than load)
  g.allows = (m) => {
    // a load is never signed here (`loadAllows`), and outside a session no card key was said, so nothing is
    if (m.label === 'load') return false;
    const value = bytes(m.value);
    const key = String(m.key).toLowerCase();
    const r = Object.assign({}, m, { key });
    let yes = false;
    dropSpent();
    const asked = figuresOf(value);
    const way = g.way(m);
    if (way === 'lift') {
      g.lifts = g.lifts.filter((x) => x.card !== key).concat([{ card: key, from: Object.assign({}, g.seen.limits) }]).slice(-16);
      yes = true;
    } else if (way === 'unasked') {
      // a card set up in this tap is kept as one that has taken an owner, or nothing is signed for it (the list full: CardOwner.keepSetUp)
      yes = !(m.label === 'set-limit' && g.seen.unowned) || keepSetUp(key);
    } else if (way === 'putBack') yes = true;
    else if (way && way.indexOf('yes:') === 0) {
      const open = g.approvals.map((x, j) => j).filter((j) => g.approvals[j].session === g.session && g.open);
      const i = open[Number(way.slice(4))];
      // a bitcoin card's figures the keeper set, pegged at the sats signed now
      if (m.label === 'set-limit' && g.approvals[i].a.numbers) keepPeg(key, g.approvals[i].a.numbers);
      // a rate the yes named, written: the rate agreed
      if (m.label === 'set-limit' && g.approvals[i].a.rate != null && rateOf(value) === g.approvals[i].a.rate) keepPeg(key, {}, g.approvals[i].a.rate);
      g.approvals.splice(i, 1);
      if (m.label === 'set-limit') g.lifts = g.lifts.filter((x) => x.card !== key);
      yes = true;
    } else if (g.seen.key === key && m.label === 'set-card') {
      // a kept move: used up only when the card takes the record (SET_CARD answered 9000, `saw`)
      const j = g.moves.findIndex((x) => x.keep && x.card === key && matches(r, value, x));
      if (j >= 0) { g.seen.moveSigned = key; yes = true; }
    }
    // what the card holds once it takes this (CardOwner.seen(after:)): its figures and its rate, which is never taken as agreed
    if (yes && m.label === 'set-limit' && g.seen.limits) g.seen.limits = Object.assign({}, g.seen.limits, asked);
    if (yes && m.label === 'set-limit' && rateOf(value) !== null) { g.seen.rate = rateOf(value); g.seen.rateSigned = true; }
    // a reset signed: only now may a RESET_CARD answered 9000 let the phone forget this card (CardOwner.dropsAtReset)
    // (a whole reset only, an empty value: a give-up with a value leaves the card set up, CRD-H1)
    if (yes && m.label === 'reset' && !m.value) g.seen.resetSigned = key;
    // and what the peg keeps once the card answers 9000 to it (`saw`, FOXY-HIGH-16)
    if (yes && m.label === 'set-card') g.seen.recordSigned = value;
    if (yes && m.label === 'set-limit') g.seen.limitSigned = value;
    (yes ? g.signed : []).push(m.label + ' ' + m.value);
    g.trace.push({ step: 'sign', body: { key: m.key, label: m.label, nonce: m.nonce, value: m.value }, allowed: yes });
    if (!yes) {
      g.declined.push(m.label + ' ' + m.value);
    }
    return yes;
  };
  /* cardOwnerNeedsProof (CardOwner.needsProof): whether a read that asks no proof should ask it, where nothing is kept for the card's unit,
   * mint, budget or switch and it has not proved its key in this tap (review of b32/ios-native, R2) */
  g.needsProof = (key) => {
    key = String(key || '').toLowerCase();
    if (g.seen.proved && g.seen.key === key) return false;
    const peg = pegOf(key);
    return !peg || peg.unit == null || peg.mint == null || peg.budget == null || peg.window == null;
  };
  g.agreedOf = agreedOf;
  g.seedsAgreed = seedsAgreed;
  g.keepSetUp = keepSetUp;
  return g;
}

module.exports = { makeGate, schnorrVerify };
