'use strict';
/* flashcard-card.js: a model of the Cashu Card, protocol 2.3, for tests.
 *
 * The card is an applet (the Cashu Card repository, cashucard/javacard; its
 * commands are in spec/APDU.md there). A wallet cannot be tested against a card
 * in a test run, so this answers the same commands with the same bytes: APDUs
 * in, as hex, and the answer out with its status word. It is held to the
 * applet two ways: tests/flashcard-model.js replays a conversation the applet
 * had under its simulator and compares every answer, and
 * tests/flashcard-applet.js (opt in) sends the same commands to the applet
 * itself and to this model and compares them as they go.
 *
 * It answers as the 2.3 applet does, the build named in BUILT below, with every
 * profile that build has: PIN before money, the card's own change finished on
 * the card (LOAD_CHANGE) under a key shown to be one of its keyset's keys
 * (KEYSET_KEYS), two units on one card, the no-PIN window and the floor of every
 * payment's wait, a holder with no phone (the claim held for six askings, the
 * history held for ten, the PIN's wait, the reset by the PIN), the paid list and
 * the loads of a day, the certificate (CERT_READ, CERT_WRITE), keys per load
 * (GROUP_KEYS, every piece locked to P + t*G of its date and the refund key
 * R + u*G, t and u drawn from the card's secret c), the inbox (INBOX) and the
 * hand-over (SET_OWNER replacing an owner draws a new c and lets the last
 * owner's history go). And two things the card program gained after that build,
 * from its spec (spec/APDU.md): the owner's c (SET_OWNER P1 = 1, an envelope
 * sealed to the PIN key, and the check of it at the claim or hand-over that
 * follows, c = SHA-256("CashuCard/c" || s || n)), and REFRESH's owner's back form
 * (the header and 01: the clock back to an older header, the day's window and
 * the day of loads begun again at it with their counts); P1 or P2 values neither
 * command knows are 6B00.
 *
 *     const card = makeCard({ window, key });   // window: the page's (its CashuTS signs); key: 64 hex, the card's private key
 *     makeCard({ window, key, pinKey, c })       // and the key a PIN is sealed to, and the card's secret c (64 hex each); random where not given
 *     makeCard({ window, install })              // the installation's 32 bytes (64 hex), random where not given
 *     makeCard({ window, room: { dleq: false } })   // a card refused the room for the mint's proofs at its first SET_CARD;
 *                                                // also book (the keyset table), openKeys (the change's keys), outbox,
 *                                                // paid (the paid list: a card refused it takes no piece) and cert
 *     makeCard({ window, teachNoEntry: false })     // an older 2.3 file: a keyset in no entry of its table is not taught before a piece (6A88)
 *     makeCard({ window, floorBits: 0x207fffff })   // the least work a block header must show: the real floor unless a test mines its own
 *     makeCard({ window, version: '3.0', curveByAgreement: false })   // a 3.0 chip whose key agreement did not hold to the curve at its
 *                                                // set-up: LOAD_PROOF's 04 form (P2 bit 3, D212) is 6B00
 *     const answer = await card.send('b001000000');
 *     card.tap();                                // the card leaves and comes back: a new time in the field
 *     card.leaveAfter(2);                        // it leaves the field two commands from now
 *     card.leaveBefore('24', 1);                 // it leaves as the first SPEND_ALL_SIGN is sent, which is not answered
 *     card.loseAnswerOf('24', 1);                // it does the first SPEND_ALL_SIGN and leaves before the answer
 *     card.copy();                               // another card with this one's keys and everything on it
 *     card.setNonce(hex);                        // the sixteen bytes it last gave are these (replaying a recording)
 *     card.setChange(nonceHex, rHex);            // the next change it makes for itself has this nonce and blinding factor
 *     card.setNewKey(privHex, pinPrivHex, cHex); // the keys the next RESET_CARD gives it, and the c it draws then
 *     card.setNextC(cHex);                       // the c the card draws next (RESET_CARD, or SET_OWNER replacing an owner)
 *     card.markTaught();                         // every keyset entry in use is marked taught, as a teaching would end
 *     card.markShown(k);                         // opening k's key is marked shown, as KEYSET_KEYS P1 = 3 would mark it
 *     card.groupKeys(date);                      // { t, P, R } (hex): the keys of a date, as GROUP_KEYS answers them
 *
 * `card.state` is everything the card keeps, for a test to read or set. It is
 * not a card: no torn writes inside a command, and it signs in microseconds.
 * What it has in common is every rule the applet keeps.
 */
const crypto = require('crypto');
/* Android's conformance suite: this file is getfoxy/iOS tests/flashcard-card.js at the commit in core/PIN
 * (7df1ac05, build 3, the same bytes as at b377babd: the Cashu Card of 2.3, and of 3.0 and 3.1 where a flow asks, `version` or FOXY_CARD_VERSION), byte for
 * byte but for this one change: p256Verify, which iOS takes from its tests/harness.js, is that function copied here
 * (harness.js:1455-1462), so the model needs nothing else of iOS's harness. lib/card-host.js puts it behind the fake host's
 * card session, which carries the page's commands to it through the gate Android has (flashcard/CardGate.kt). The model
 * stays iOS's: refreshed with the pin, never edited for a test of ours. */
function p256Verify(pubHex, message, sig) {
  try {
    const pub = Buffer.from(pubHex, 'hex');
    const key = crypto.createPublicKey({ key: { kty: 'EC', crv: 'P-256', x: pub.subarray(1, 33).toString('base64url'),
      y: pub.subarray(33, 65).toString('base64url') }, format: 'jwk' });
    return crypto.verify('sha256', message, { key, dsaEncoding: 'der' }, Buffer.from(sig, 'hex'));
  } catch (e) { return false; }
}

/* The build of the applet this model answers as: the frozen 2.3 (its CAP's SHA-256 begins b1711046). */
const BUILT = '2.3';
const AID = 'f043415348554341524401';
const VERSION = '0203';
/* Software 3.0 (the card repository's merge-3.0 branch, tip bbd283c), where a test asks for it: `makeCard({ version: '3.0' })`, or
 * every card of a run where FOXY_CARD_VERSION=3.0 is set (tests/flashcard-30-runs.js runs the card suites so). The 3.0 wire is
 * this 2.3 one with the changes marked `3.0:` below, each from that branch's spec/APDU.md and CashuApplet.java (the same patch
 * as the card libraries' 3.0 model, card-ts test/vendor/cashucard-card.js):
 *   - SELECT and GET_INFO answer 03 00 (D205); only the whole AID selects the applet, a part of the package's name reaches the
 *     opener (9000 with no version, then 6D00);
 *   - GET_INFO P1 = 4 byte 55 is 7F on a card whose record is set and whose first SET_CARD was refused the paid list (D210);
 *   - VERIFY_PIN arms nothing; a held tap completed on a card with no owner arms the allowance (D208);
 *   - SPEND_ALL_OUTPUTS and SPEND_ALL_CHANGE after the payment's first SPEND_ALL_SIGN give the payment up, 6985 (D225);
 *   - SPEND_ALL_SIGN refuses 6AA0 a payment that makes the card's own change in a shape that leaves no settlement record:
 *     more than 32 pieces, or (on a card with the record's room) a seventeenth output or an output of 0 (D224);
 *   - `failSignature()`: the next signing SPEND_ALL_SIGN answers 6F00, nothing burned and the payment given up, as a signature
 *     that fails the card's own check does (D207);
 *   - a claim right after the first set-up's record, written under its PIN in the same time in the field, is one asking (D221);
 *   - a teaching's table entry is made at its end, KEYSET_KEYS P1 = 2 (D220).
 * Not modelled of 3.0: the keyset table's internal bits of D223 and D226 (a till's made-up keyset let go after its tap, the
 * set-up bit), 6A9D (keys already taught replaced only under the holder's say), AUTH's and GET_NONCE's 6F00, the rotating tag
 * (D222, another applet). */
const VERSION_30 = '0300';
/* Software 3.1 (the card repository's wait-per-second branch: D228 and D229), where a test asks for it (`version: '3.1'`, or
 * FOXY_CARD_VERSION=3.1): the 3.0 wire answering 03 01, with the wait over the limit on one payment two askings for each limit's worth
 * past the first and no larger first step, a second payment in the tap at least two, the change's credit one for every two outputs, and
 * the held taps of a card with no owner shorter: the history three askings, the reset by the PIN four. */
const VERSION_31 = '0301';
const WAIT_STEP_31 = 2, WAIT_SECOND_31 = 2, HISTORY_ASKINGS_31 = 3, RESET_ASKINGS_31 = 4;
const OPENER_AID = 'f04341534855434152444d';
const SLOTS = 128;
const PAGE_MAX = 255;
const DAY = 86400;
const WEEK = 604800;
const TOP32 = 4294967295;
const MINT_MAX = 77;
const CHANGE_MOST = 8;
const CHANGE_PAGE = 3;
const ENTRIES = 6;
const UNMARKED_MOST = 2;
const BUDGET_DEFAULT = 7, BUDGET_MOST = 30;
const RESET_CONFIRM = 0xad, LOCK_CONFIRM = 0xde;
// the wait on a payment over its limit (10 askings for the first limit's worth over, 4 for each after) and the most it waits
const WAIT_OVER = 10, WAIT_MORE = 4, UNITS_MOST = 255;
const WAIT_MOST = WAIT_OVER + WAIT_MORE * (UNITS_MOST - 2);
// every payment is at least this many askings of the card's work from SPEND_ALL_BEGIN to its own signature
// (D205: no floor, so a payment within its limit signs at its first SPEND_ALL_SIGN; `o.legacy` is the build before it, the one recorded in the transcript)
const WAIT_FLOOR_OLD = 4, WAIT_FLOOR_NEW = 1;
// the held taps: the claim, the history, the reset by the PIN; the PIN's wait a stretch at a time, and the most it owes
const CLAIM_ASKINGS_OLD = 6, HISTORY_ASKINGS_OLD = 10, RESET_ASKINGS_OLD = 60, CLAIM_ASKINGS_NEW = 4, HISTORY_ASKINGS_NEW = 7, RESET_ASKINGS_NEW = 17, PIN_STRETCH = 16, PIN_OWED_MOST = 0x4000;
const HELD_HISTORY = 0x80, HELD_PIN = 0x40, HELD_RESET = 0xc0;
// the paid list's rows, the pieces loaded in a day, the certificate's room
const PAID_ROWS = 1024, LOADS_A_DAY = 300, CERT_MOST = 1024, CERT_PAGE_IN = 240, CERT_DEEPEST = 16;
// what a hand-over or a forgotten PIN leaves owed to go
const FORGET_HISTORY = 1, FORGET_PLACES = 2, PIN_OWED = 4;
// the keyset table's state bits
const ENTRY_USED = 0x40, ENTRY_MARK = 0x80, ENTRY_KEYS = 0x02;
// KEYSET_KEYS: the most keys, a key on the wire (amount 8, K 33), the longest tail, the deepest path
const KEYS_MOST = 64, KEY_WIRE = 41, TAIL_MOST = 64, PATH_MOST = 6;
// the assisted-settlement record: the most inputs and outputs it holds
const OUT_IN_MOST = 32, OUT_OUT_MOST = 16;
// the order of secp256k1 and its field, and its generator, compressed
const CURVE_N = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141n;
const CURVE_P = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2Fn;
const CURVE_G = '0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798';
const ascii = (t) => Buffer.from(t, 'ascii');
const hex = (bytes) => Buffer.from(bytes).toString('hex');
const u32 = (n) => ('00000000' + (Number(n) >>> 0).toString(16)).slice(-8);
const u16 = (n) => ('0000' + (Number(n) & 0xffff).toString(16)).slice(-4);
const byte = (v) => ('0' + (v & 0xff).toString(16)).slice(-2);
const sha256 = (buf) => crypto.createHash('sha256').update(buf).digest();
const stop = (n) => Math.min(TOP32, n);
const isZeroHex = (h) => /^0*$/.test(h);
const modPow = (b, e, m) => { let r = 1n; b %= m; while (e > 0n) { if (e & 1n) r = r * b % m; b = b * b % m; e >>= 1n; } return r; };
// x^3 + 7 is a square of the field, and not zero: Euler's test, as the applet makes it
const squareSide = (x) => modPow((x * x % CURVE_P * x + 7n) % CURVE_P, (CURVE_P - 1n) / 2n, CURVE_P) === 1n;
// 33 bytes that are a compressed point: 02 or 03, then an x under p with a point (SPEND_ALL_CHANGE's K, a piece's C, the refund key)
const isCompressed = (b) => (b[0] === 2 || b[0] === 3) && BigInt('0x' + hex(b.subarray(1, 33))) < CURVE_P && squareSide(BigInt('0x' + hex(b.subarray(1, 33))));
// 65 bytes that are a point: 04, x and y under p, and on the curve (LOAD_CHANGE's K and C_, a sealed command's E)
const isFull = (b) => {
  if (b.length < 65 || b[0] !== 4) return false;
  const x = BigInt('0x' + hex(b.subarray(1, 33))), y = BigInt('0x' + hex(b.subarray(33, 65)));
  if (x >= CURVE_P || y >= CURVE_P || !squareSide(x)) return false;
  return y * y % CURVE_P === (x * x % CURVE_P * x + 7n) % CURVE_P;
};
// the target a header's `bits` name: null for bits no header could carry
const targetOf = (bits) => {
  const exp = bits >>> 24, man = bits & 0xffffff;
  if (exp < 1 || exp > 32 || (man & 0x800000)) return null;
  return exp >= 3 ? BigInt(man) << BigInt(8 * (exp - 3)) : BigInt(man >> (8 * (3 - exp)));
};
const TOP = (1n << 256n) - 1n;
// the keys' tree: a leaf SHA-256(00 || amount (8) || K), a node SHA-256(01 || left || right), a missing leaf SHA-256(02)
const node = (l, r) => sha256(Buffer.concat([Buffer.from([1]), l, r]));
const treeTop = (leaves) => {
  let level = leaves.slice();
  let size = 1;
  while (size < level.length) size *= 2;
  while (level.length < size) level.push(sha256(Buffer.from([2])));
  while (level.length > 1) {
    const up = [];
    for (let i = 0; i < level.length; i += 2) up.push(node(level[i], level[i + 1]));
    level = up;
  }
  return level[0];
};
const freshLog = () => ({ taps: 0, sats: 0, refused: 0, tampers: 0, runAt: 0, run: 0,
  ring: Array.from({ length: 8 }, () => ({ time: 0, sats: 0, pieces: 0, refused: 0, flags: 0, loads: 0, loaded: 0, told: 0 })) });
const freshReceipts = () => ({ count: 0, ring: Array.from({ length: 16 }, () => ({ time: 0, told: 0, sats: 0, hash: '00'.repeat(32), out: '00'.repeat(33) })) });
const freshBook = () => ({ table: Array.from({ length: ENTRIES }, () => ({ keyset: '00'.repeat(8), state: 0, top: '00'.repeat(32) })), last: 0, other: 0, units: Array.from({ length: 16 }, () => 0) });
const freshOpenings = () => Array.from({ length: CHANGE_MOST }, () => ({ state: 'empty' }));
const freshRecord = () => ({ set: false, unit: 0, limit: 0, refund: '00'.repeat(33), mint: '', design: '' });
// the paid list: the first eight bytes (16 hex) of each nonce signed for, a ring; and the signature kept beside each receipt
const freshPaid = () => ({ rows: Array.from({ length: PAID_ROWS }, () => '00'.repeat(8)), next: 0, round: false, sigs: Array.from({ length: 16 }, () => ({ mark: 0, sig: '' })) });
// the PIN's and the day's marks, which RESET_CARD leaves: wrong tries in a row and the askings owed (a card with no owner), the first
// set-up, the day of loads and its count, the openings whose change this window counted (bits), and what is owed to go
const freshMarks = () => ({ wrong: 0, owed: 0, first: false, loadDay: 0, loads: 0, counted: 0, forget: 0 });

function makeCard(opts) {
  const o = opts || {};
  // 3.0: the software this card answers as (`version`, or FOXY_CARD_VERSION for a whole run); 2.3 where neither says
  const SOFTWARE = o.version || process.env.FOXY_CARD_VERSION || '2.3';
  const V31 = SOFTWARE === '3.1';
  const V30 = SOFTWARE === '3.0' || V31;
  const MY_VERSION = V31 ? VERSION_31 : V30 ? VERSION_30 : VERSION;
  const WAIT_FLOOR = o.legacy ? WAIT_FLOOR_OLD : WAIT_FLOOR_NEW;
  const CLAIM_ASKINGS = o.legacy ? CLAIM_ASKINGS_OLD : CLAIM_ASKINGS_NEW, HISTORY_ASKINGS = V31 ? HISTORY_ASKINGS_31 : o.legacy ? HISTORY_ASKINGS_OLD : HISTORY_ASKINGS_NEW, RESET_ASKINGS = V31 ? RESET_ASKINGS_31 : o.legacy ? RESET_ASKINGS_OLD : RESET_ASKINGS_NEW;
  if (o.software !== undefined || (o.format !== undefined && o.format !== 4) || (o.places !== undefined && o.places !== SLOTS) || o.burnMost !== undefined) {
    throw new Error('flashcard-card.js models the Cashu Card 2.3 only: `software`, `format: 3`, `places` and `burnMost` are cards before it (the suite that asks waits to be moved to 2.3)');
  }
  // (a keyset in no entry is entered at its teaching. The build the recording was made with, `legacy`, answers 6A88 to it, as does a card of an older file, `teachNoEntry: false`)
  const ENTER_AT_TEACH = o.teachNoEntry !== undefined ? !!o.teachNoEntry : !o.legacy;
  const CT = o.window.CashuTS;
  // the library checks for its own realm's Uint8Array, which a Node Buffer is not
  const own = (buf) => o.window.Uint8Array.from(buf);
  const pubOf = (privHex) => hex(CT.getPubKeyFromPrivKey(own(Buffer.from(privHex, 'hex'))));
  const G = CT.pointFromHex(CURVE_G);
  // the room the first SET_CARD reserves (and the first CERT_WRITE, the certificate's); a test may have the card refused any of it
  const room = Object.assign({ dleq: o.proofRoom !== false, book: o.book !== false, openKeys: true, outbox: true, paid: true, cert: true }, o.room || {});
  const FLOOR_BITS = o.floorBits === undefined ? 0x17087BC0 : (Number(o.floorBits) >>> 0);
  const scalar = (h) => String(h).toLowerCase();
  let priv = scalar(o.key || crypto.randomBytes(32).toString('hex'));
  let pub = pubOf(priv);
  let pinPriv = scalar(o.pinKey || crypto.randomBytes(32).toString('hex'));
  let pinPub = pubOf(pinPriv);
  let nextKey = null, nextPinKey = null, nextC = null;

  const s = {
    pin: null, pinState: 0, tries: 3, locked: false,
    record: freshRecord(),
    // the clock (the newest block header's time), the day's window and what has left the card in it (the pieces whole)
    now: 0, windowStart: 0, spent: 0,
    // the limit on one payment; the no-PIN allowance, the count of the no-PIN window that runs, when it began, and its switch (0 a
    // window of 24 hours, 1 none: the allowance comes back only at an arming)
    tapLimit: 0, noPinLimit: 0, noPinSpent: 0, noPinStart: 0, noPinDay: 0,
    // the rollover budget (GET_CARD 76 to 78): rolls since the owner's last REFRESH, the budget (0 is 7), the allowance armed
    rolls: 0, budget: 0, armed: 0,
    // the rate, sats to the dollar, 0 for none (kept in the record, said only to the holder)
    rate: 0,
    // the clock's proof: the hardest header's bits (a number, as the header's four bytes read little-endian) and the last header's hash
    hardest: 0, headerHash: '00'.repeat(32),
    log: freshLog(),
    receipts: freshReceipts(),
    slots: Array.from({ length: SLOTS }, () => ({ status: 0, data: '' })),   // data: 81 bytes as hex
    /* The openings of the change the card has made for itself: { state, amount, keyset (16 hex), date, nonce (64 hex), r (64 hex),
     * K (66 hex, the mint's key it is bound to), B (66 hex, its blinded message), shown (its key shown to be its keyset's) }. A state
     * is 'empty', 'draft' (made for a payment not yet signed for) or 'pending' (owed: the piece is to come back by LOAD_CHANGE). */
    openings: freshOpenings(),
    // the owner's public key (hex, 04 || X || Y), never read out
    owner: null,
    tagOff: false,
    /* What the first SET_CARD reserves, null until then and for good where the card is refused it: the paid list, the mint's proof for
     * each place (96 bytes as hex, e || s || r, or '' for none), the keyset table, the openings' keys, and the assisted-settlement
     * record. The certificate is reserved by the first CERT_WRITE: { data (2,048 hex), sealed, length }. */
    paid: null, dleq: null, book: null, openKeys: false, outbox: null, outStage: null, cert: null,
    // the installation (32 bytes, kept through RESET_CARD) and the generation (1, one more at each RESET_CARD and each forgetting)
    install: scalar(o.install || crypto.randomBytes(32).toString('hex')), generation: 1,
    // the card's secret c, from which the keys of every date are drawn (a new one at RESET_CARD and at a hand-over)
    c: scalar(o.c || crypto.randomBytes(32).toString('hex')),
    // whether the card has ever had a PIN (no certificate is written after it), and the PIN's and the day's marks
    hadPin: false, marks: freshMarks(),
    /* the owner's c (D202): how many owners' c the card has taken (n, kept through every reset and hand-over), and the owner's s an
     * envelope just opened (SET_OWNER P1 = 1), held in working memory for the SET_OWNER that comes next and let go by any other command */
    cTaken: 0, ownerS: null,
    // the last signature (hex) and whether it was given with no PIN; the card key's signature over its PIN key, made once
    lastSig: null, lastNoPin: false, pinKeySig: null,
    // this tap's (from SELECT): the PIN given, the sixteen bytes it last gave (good once), the owner's grant, a payment in hand, a
    // teaching of keyset keys in hand, the count of a held tap's askings and the command it counts, the claim's data asked for
    verified: false, nonce: null, grant: false, selected: false, all: null, allNet: 0, teach: null, held: { count: 0, mark: 0 }, claimHash: null,
    /* this time in the field's (from the power): the log's entry begun; a payment signed (no claim, no held history, no hold after
     * it); a RESET_CARD since that payment (the next is not the second of the tap); a VERIFY_PIN that armed the allowance; an owner
     * claimed (no payment after it); the history of a card with no owner held for and read (the holder's say, and no payment); the
     * time the terminal told */
    tapOpen: false, tapPaid: false, paidThenReset: false, tapArmed: false, tapClaimed: false, tapRead: false, told: 0,
    opener: false, tapSetup: false,
    // 3.0 (D212): LOAD_PROOF's 04 form is taken (set at SET_CARD, false before the first)
    curveByAgreement: false,
  };
  let leaveIn = -1, gone = false;
  let leaveAt = null;        // { ins, nth }: gone when the nth command of that instruction arrives
  let loseAt = null;         // { ins, nth }: the nth command of that instruction is carried out, and its answer is lost
  // { nth, lose }: the nth SPEND_ALL_SIGN that signs (not a "not yet") is carried out and its answer lost, or (lose false) not carried out
  let signAt = null;
  let nextChange = null;     // { nonce, r } (hex): what the next change the card makes is made of, where a test says
  let failNext = false;      // 3.0: the next signing SPEND_ALL_SIGN answers 6F00 (D207)
  const sent = [];

  const amountOf = (slot) => parseInt(slot.data.substr(16, 8), 16);
  const dateOf = (slot) => parseInt(slot.data.substr(154, 8), 16);
  const nonceOf = (slot) => slot.data.substr(24, 64);

  /* ---- keys per load ---------------------------------------------------------------------------------------------------- */
  const tweak = (label, date) => BigInt('0x' + hex(sha256(Buffer.concat([ascii('CashuCard/' + label), Buffer.from(s.c, 'hex'), Buffer.from(u32(date), 'hex')])))) % CURVE_N;
  const keyCache = new Map();
  /* The keys of a date: t = SHA-256("CashuCard/key" || c || date) mod n, the card's key for it P + t*G, and the refund key for it
   * R + u*G, u the same with "CashuCard/refund-key" (zeros with no refund key, and for the date 0). */
  const groupKeys = (date) => {
    const id = s.c + pub + s.record.refund + date;
    if (keyCache.has(id)) return keyCache.get(id);
    const t = tweak('key', date);
    const P = CT.pointFromHex(pub).add(G.multiply(t)).toHex(true).toLowerCase();
    let R = '00'.repeat(33);
    if (!isZeroHex(s.record.refund) && date !== 0) R = CT.pointFromHex(s.record.refund).add(G.multiply(tweak('refund-key', date))).toHex(true).toLowerCase();
    const got = { t: t.toString(16).padStart(64, '0'), P, R };
    if (keyCache.size > 256) keyCache.clear();
    keyCache.set(id, got);
    return got;
  };
  // the NUT-10 secret of a piece with this nonce and this date: a card proof secret of format 4 (NUT-CCP), under the keys of its date
  const secretFor = (nonce, date) => {
    const k = groupKeys(date);
    let text = '["P2PK",{"nonce":"' + nonce + '","data":"' + k.P + '","tags":[';
    if (date) text += '["locktime","' + date + '"],["refund","' + k.R + '"],';
    return text + '["sigflag","SIG_ALL"]]}]';
  };
  const secretOf = (slot) => secretFor(nonceOf(slot), dateOf(slot));
  // the blinded message of a change output (NUT-00): the secret hashed to the curve, plus r times the generator; compressed hex
  const blinded = (secret, rHex) => CT.blindMessage(own(Buffer.from(secret, 'utf8')), BigInt('0x' + rHex)).B_.toHex(true);
  const freshR = () => {
    for (;;) {
      const r = BigInt('0x' + crypto.randomBytes(32).toString('hex')) % CURVE_N;
      if (r !== 0n) return r.toString(16).padStart(64, '0');
    }
  };
  // a BIP-340 signature by the card key, or (with a date) by d + t, whose key is P + t*G
  const sign = (digest, date) => {
    let key = priv;
    if (date !== undefined) key = ((BigInt('0x' + priv) + tweak('key', date)) % CURVE_N).toString(16).padStart(64, '0');
    const sig = CT.schnorrSignDigest(own(digest), own(Buffer.from(key, 'hex')));
    return typeof sig === 'string' ? sig : hex(sig);
  };
  const onCard = (nonce) => s.slots.findIndex((x) => x.status !== 0 && nonceOf(x) === nonce);
  const emptySlot = () => s.slots.findIndex((x) => x.status === 0);
  const unspent = () => s.slots.some((x) => x.status === 1);
  const drawC = () => { const c = nextC || crypto.randomBytes(32).toString('hex'); nextC = null; return c; };

  /* ---- who is told what ------------------------------------------------------------------------------------------------- */
  // the PIN given (and not blocked) or the owner's grant in this tap: told the history (the day, a spent place, the last unit)
  const readerTold = () => (s.pinState === 1 && s.verified) || s.grant;
  // the holder's say: the owner's grant on an owned card; on one with none, the PIN given in a held tap
  const holderSays = () => (s.owner ? s.grant : s.verified && s.tapRead);
  // a payment signed in this time in the field, and no RESET_CARD since it
  const tapSigned = () => s.tapPaid && !s.paidThenReset;
  // a record of a holder's: one written whose mint is not '-' alone (a factory record)
  const holderRecord = () => s.record.set && s.record.mint !== '-';
  const pinGiven = () => s.pinState === 1 && s.verified;
  const loadAuthority = () => (s.pinState === 0 ? '6a97' : !pinGiven() ? '6982' : null);
  const pinIfSet = () => (s.pinState === 2 || (s.pinState !== 0 && !s.verified) ? '6982' : null);
  // a held tap: refused in a time in the field that paid, and where the history was not held for and read
  const held = () => (s.tapPaid ? '6985' : !s.tapRead ? '6982' : null);
  const say = () => (s.owner ? (s.grant ? null : '6982') : held());
  // one asking of a held tap: '6a98' short of `most`, null at it (the count begun again)
  const holdOn = (most, mark) => {
    const asked = s.held.count + 1;
    if (asked < most) { s.held = { count: asked, mark }; return '6a98'; }
    s.held = { count: 0, mark: 0 };
    return null;
  };

  /* ---- the sealed PIN (the applet's `unseal`) ------------------------------------------------------------------------- */
  const SEAL = ascii('CashuCard/seal');
  const sealBlock = (shared, E, nonce, insByte, i, more) => sha256(Buffer.concat([SEAL, Buffer.from([i]), shared, E, Buffer.from(nonce, 'hex'), Buffer.from([insByte]), more || Buffer.alloc(0)]));
  const agree = (E) => {
    if (!isFull(E)) throw new Error('not a point');
    const dh = crypto.createECDH('secp256k1');
    dh.setPrivateKey(Buffer.from(pinPriv, 'hex'));
    return dh.computeSecret(E.subarray(0, 65));
  };
  // { sw } where it is not to be tried, { bad } where it does not open, { clear } where it does. `spend`: the sixteen bytes are used up
  const unseal = (insByte, data, spend) => {
    if (data.length < 65 + 1 + 16) return { sw: '6700' };
    const nonce = s.nonce;
    if (spend) s.nonce = null;
    if (!nonce) return { sw: '6985' };
    const E = data.subarray(0, 65), ct = data.subarray(65, data.length - 16), tag = data.subarray(data.length - 16);
    let shared;
    try { shared = agree(E); } catch (e) { s.nonce = null; return { bad: true }; }
    if (!sealBlock(shared, E, nonce, insByte, 0, ct).subarray(0, 16).equals(tag)) { s.nonce = null; return { bad: true }; }
    const clear = Buffer.alloc(ct.length);
    for (let at = 0; at < ct.length; at += 32) {
      const ks = sealBlock(shared, E, nonce, insByte, 1 + at / 32);
      for (let k = 0; k < 32 && at + k < ct.length; k++) clear[at + k] = ct[at + k] ^ ks[k];
    }
    return { clear };
  };
  // the PIN block that ends a sealed command's data: its length (4 to 8), the PIN, zeros to nine bytes; null where it is not one
  const unblock = (clear) => {
    if (clear.length < 9) return null;
    const b = clear.subarray(clear.length - 9);
    if (b[0] < 4 || b[0] > 8) return null;
    return Buffer.concat([clear.subarray(0, clear.length - 9), b.subarray(1, 1 + b[0])]);
  };

  /* ---- the no-PIN window ------------------------------------------------------------------------------------------------- */
  // a window that began at `from` and lasts `seconds` has ended by the card's clock (one whose end is past four bytes never ends)
  const windowIsOver = (from, seconds) => from + seconds <= TOP32 && s.now >= from + seconds;
  // the no-PIN window ended and the allowance armed: an owner's good proof, and a SET_LIMIT that carries the allowance
  const endNoPinWindow = () => {
    if (s.noPinSpent !== 0) { s.noPinSpent = 0; s.noPinStart = 0; }
    s.armed = 1;
  };
  // a payment with no PIN signed now begins a no-PIN window: none runs, or the allowance is armed and the window is over (or there is none)
  const noPinBegins = () => s.noPinSpent === 0 || (s.armed === 1 && (s.noPinDay !== 0 || windowIsOver(s.noPinStart, DAY)));

  /* The owner's proof at the front of an owner's command: its length (1), an ECDSA signature (P-256, SHA-256, DER) over
   * label || nonce || everything after it. { sw } refused, { value } the owner's. The nonce is spent by being tried, and a good
   * proof ends the no-PIN window and arms the allowance. */
  const ownerProof = (label, data) => {
    if (!s.owner) return { sw: '6a90' };
    const nonce = s.nonce;
    s.nonce = null;
    if (!nonce || data.length < 1) return { sw: '6a91' };
    const len = data[0];
    if (len < 1 || len > 72 || data.length < 1 + len) return { sw: '6a91' };
    const value = data.subarray(1 + len);
    const message = Buffer.concat([ascii('CashuCard/' + label), Buffer.from(nonce, 'hex'), value]);
    if (!p256Verify(s.owner, message, hex(data.subarray(1, 1 + len)))) return { sw: '6a91' };
    endNoPinWindow();
    return { value };
  };

  /* ---- the log --------------------------------------------------------------------------------------------------------- */
  // this time in the field's entry, begun where none is, or where its unit is not this one (0x20 the other unit, 0 the card's, 'any')
  const logEntry = (unit) => {
    const at = () => (((s.log.taps & 0xff) - 1) & 7);
    if (!s.tapOpen || (unit !== 'any' && ((s.log.ring[at()].flags & 0x20) !== unit))) {
      s.log.taps = stop(s.log.taps + 1);
      s.log.ring[at()] = { time: s.now, sats: 0, pieces: 0, refused: 0, flags: unit === 0x20 ? 0x20 : 0, loads: 0, loaded: 0, told: s.told };
    }
    return s.log.ring[at()];
  };
  // what was put on, in an entry of its unit
  const logLoaded = (amounts, unit) => {
    if (!amounts.length) return;
    const e = logEntry(unit);
    e.loaded = stop(e.loaded + amounts.reduce((a, v) => stop(a + v), 0));
    e.loads = Math.min(255, e.loads + amounts.length);
    s.tapOpen = true;
  };
  /* The history gone (RESET_CARD, a SET_PIN replacing a forgotten PIN, a hand-over): the generation stepped, the table's history,
   * the log, the receipts, the last signature and the ones kept beside the receipts, and the last payment's packet. */
  const forget = () => {
    s.generation = stop(s.generation + 1);
    if (s.book) { s.book.last = 0; s.book.other = 0; s.book.units = s.book.units.map(() => 0); }
    s.log = freshLog();
    s.receipts = freshReceipts();
    s.lastSig = null; s.lastNoPin = false; delete s.lastText;
    if (s.paid) s.paid.sigs = s.paid.sigs.map(() => ({ mark: 0, sig: '' }));
    if (s.outbox) s.outbox = { status: 0, body: '', desc: null };
  };
  const freeSpent = () => {
    let freed = 0;
    s.slots.forEach((x) => { if (x.status === 2) { x.status = 0; x.data = ''; freed += 1; } });
    return freed;
  };
  /* What a hand-over leaves owed to go, taken down: the spent places and their proofs, the staged outputs and the openings, the
   * refund key, the day's counts, the day of loads, the clock's last hash, the rolls and the arming, the paid list and the entries
   * nothing names; then the history. The new PIN stays owed until the next owner's CHANGE_PIN. */
  const forgetOwed = () => {
    const owed = s.marks.forget;
    if ((owed & (FORGET_HISTORY | FORGET_PLACES)) === 0) return;
    if (owed & FORGET_PLACES) {
      freeSpent();
      if (s.dleq) s.dleq = s.dleq.map(() => '');
      if (s.outStage) s.outStage = { count: 0, outs: [], keyset: null };
      s.openings = freshOpenings();
      s.record.refund = '00'.repeat(33);
      s.windowStart = 0; s.spent = 0; s.noPinStart = 0;
      s.marks.loadDay = 0; s.marks.loads = 0; s.marks.counted = 0;
      s.headerHash = '00'.repeat(32); s.rolls = 0; s.armed = 0;
      if (s.paid) { s.paid.next = 0; s.paid.round = false; }
      reclaim();
    }
    forget();
    s.marks.forget = owed & PIN_OWED;
  };

  /* ---- the keyset table ------------------------------------------------------------------------------------------------ */
  const entryOf = (keyset) => (s.book ? s.book.table.findIndex((x) => (x.state & ENTRY_USED) !== 0 && x.keyset === keyset) : -1);
  // a place's unit code as the table has its keyset: -1 where no entry has it; with no table, the card's
  const placeUnit = (slot) => {
    if (!s.book) return s.record.unit;
    const e = entryOf(slot.data.substr(0, 16));
    return e < 0 ? -1 : (s.book.table[e].state & 1);
  };
  // the unit of the payment in hand, or of the last one begun (place 0's after a SELECT): its first place's
  const paymentUnit = () => placeUnit(s.slots[s.all ? s.all.list[0] : (s.lastList || [0])[0]]);
  const logUnit = (unit) => (unit >= 0 && unit !== s.record.unit ? 0x20 : 0);
  const cardFormat = () => (s.book && s.book.table.some((x) => (x.state & ENTRY_USED) !== 0 && (x.state & 1) !== s.record.unit) ? 5 : 4);
  // a free entry for a new keyset, or -1: none free, or (not `marked`) a third live one without the mark
  const freeEntry = (marked) => {
    let free = -1, unmarked = 0;
    for (let e = ENTRIES - 1; e >= 0; e--) {
      const st = s.book.table[e].state;
      if ((st & ENTRY_USED) === 0) free = e; else if ((st & ENTRY_MARK) === 0) unmarked += 1;
    }
    return !marked && unmarked >= UNMARKED_MOST ? -1 : free;
  };
  // the entry is written as the applet writes it: the keyset, then the state; the top is left as it was
  const enter = (e, keyset, state) => { s.book.table[e].keyset = keyset; s.book.table[e].state = state; };
  // every entry that no unspent place and no opening (drafted or owed) names is let go
  function reclaim() {
    if (!s.book) return;
    const live = {};
    s.slots.forEach((x) => { if (x.status === 1) { const e = entryOf(x.data.substr(0, 16)); if (e >= 0) live[e] = true; } });
    s.openings.forEach((x) => { if (x.state !== 'empty') { const e = entryOf(x.keyset); if (e >= 0) live[e] = true; } });
    s.book.table.forEach((x, e) => { if (!live[e] && x.state !== 0) x.state = 0; });
  }
  // a limit set (the day's, one payment's or the allowance) and no rate: a card that can weigh no payment in the other unit
  const limitWithNoRate = () => s.rate === 0 && (s.record.limit !== 0 || s.tapLimit !== 0 || s.noPinLimit !== 0);
  // an amount of the other unit in the card's: ceil(S x 100 / R) cents on a usd card, ceil(C x R / 100) sats on a sat card; past four bytes FFFFFFFF
  const turn = (x) => {
    const toCents = s.record.unit === 1;
    const num = BigInt(x) * BigInt(toCents ? 100 : s.rate), den = BigInt(toCents ? s.rate : 100);
    const q = (num + den - 1n) / den;
    return q > BigInt(TOP32) ? TOP32 : Number(q);
  };

  /* ---- the paid list --------------------------------------------------------------------------------------------------- */
  // a nonce the card has signed for: its first eight bytes in a row in use
  const paidHas = (nonce) => {
    if (!s.paid) return false;
    const head = nonce.slice(0, 16);
    const rows = s.paid.round ? PAID_ROWS : s.paid.next;
    for (let r = 0; r < rows; r++) if (s.paid.rows[r] === head) return true;
    return false;
  };
  const paidAdd = (nonces) => {
    if (!s.paid) return;
    const from = s.paid.next;
    nonces.forEach((n, i) => { s.paid.rows[(from + i) & (PAID_ROWS - 1)] = n.slice(0, 16); });
    if (from + nonces.length >= PAID_ROWS) s.paid.round = true;
    s.paid.next = (from + nonces.length) & (PAID_ROWS - 1);
  };
  /* ---- the day of loads, by the card's clock (`s.now`, `windowIsOver`): kept here, and nowhere else, so that a change to how the
   * clock moves is a change to this block ---------------------------------------------------------------------------------------- */
  // the pieces the card will still load in the day of loads that runs
  const loadsLeft = () => (windowIsOver(s.marks.loadDay, DAY) ? LOADS_A_DAY : LOADS_A_DAY - s.marks.loads);
  // one piece more loaded in the day: a day begins at the first load a day after the last began; '6a8f' past the day's pieces, and nothing counted
  const countLoad = () => countLoads(1);
  /* `n` pieces more in the day of loads, or '6a8f' and nothing counted. A payment's change is counted here at SPEND_ALL_SIGN's commit, with
   * the openings it makes owed, and LOAD_CHANGE counts nothing (D200): so no change is owed that the card cannot load. */
  const countLoads = (n) => {
    let day = s.marks.loadDay, loads = s.marks.loads;
    if (windowIsOver(s.marks.loadDay, DAY)) { day = s.now; loads = 0; }
    if (loads + n > LOADS_A_DAY) return '6a8f';
    s.marks.loadDay = day; s.marks.loads = loads + n;
    return '';
  };

  /* ---- the day, the limits and the wait -------------------------------------------------------------------------------- */
  const windowNotBegun = () => s.windowStart === 0;
  const dayIsOver = () => windowIsOver(s.windowStart, DAY);
  // a payment that moves value (`net`, what leaves the card, not 0) begins a new day while the budget lasts; a first window is no roll
  const windowRolls = (net) => {
    if (net === 0 || !dayIsOver()) return false;
    if (windowNotBegun()) return true;
    return s.rolls < (s.budget || BUDGET_DEFAULT);
  };
  // a payment over a limit: written in the log, and refused
  const refuse = (sw) => {
    const e = logEntry(logUnit(paymentUnit()));
    s.log.refused = stop(s.log.refused + 1);
    if (e.refused < 255) e.refused += 1;
    if (s.log.run === 0 || s.now === 0 || s.now < s.log.runAt || (s.log.runAt + 10 <= TOP32 && s.now >= s.log.runAt + 10)) { s.log.runAt = s.now; s.log.run = 1; }
    else if (s.log.run < 255) s.log.run += 1;
    if (s.log.run === 3) s.log.tampers = stop(s.log.tampers + 1);
    if (s.log.run >= 3) e.flags |= 1;
    s.tapOpen = true;
    return sw;
  };
  // the day's limit, held to the pieces whole (in the card's unit): { sw } refused and written, or { sum } what the day would have signed for
  const underLimits = (fig, carry) => {
    if (s.record.limit === 0) return { sum: 0 };
    const t = (windowRolls(fig.net) ? 0 : s.spent) + fig.whole;
    if (carry || t > TOP32 || t > s.record.limit) return { sw: refuse('6a8f') };
    return { sum: t };
  };
  // a PIN set and not given in this tap (a blocked PIN counts as not given)
  const needsAllowance = () => s.pinState !== 0 && (!s.verified || s.pinState === 2);
  /* SPEND_ALL_SIGN's gate: { noPin: false } with the PIN or no PIN set; { noPin: true, count } under the allowance, the count of the
   * no-PIN window with this payment's pieces whole; { sw } refused and the payment given up: 6A94 with no allowance (nothing written),
   * 6A9E past it (written in the log as a refusal over a limit). */
  const allowanceOrPin = (whole) => {
    if (!needsAllowance()) return { noPin: false };
    if (s.pinState !== 1 || s.tries === 0 || s.noPinLimit === 0) { s.all = null; return { sw: '6a94' }; }
    const count = (noPinBegins() ? 0 : s.noPinSpent) + whole;
    if (count > TOP32 || count > s.noPinLimit) { s.all = null; return { sw: refuse('6a9e') }; }
    return { noPin: true, count };
  };
  /* The askings past the floor: within the limit on one payment (or a thirty-second over it) none; over it WAIT_OVER for the first
   * limit's worth and WAIT_MORE for each after, a part counting as one; a second payment in the time in the field at least one limit's
   * worth over; a sum that wrapped waits the most. SPEND_ALL_SIGN adds the floor and takes off two for every three change outputs. */
  const waitsFor = (net, carry, second) => {
    if (V31) {
      // 3.1 (D228, D229): two a limit's worth past the first, a second payment at least two
      if (s.tapLimit === 0) return second ? WAIT_SECOND_31 : 0;
      if (carry) return WAIT_STEP_31 * (UNITS_MOST - 1);
      const most1 = s.tapLimit + Math.floor(s.tapLimit / 32);
      const u = most1 > TOP32 || net <= most1 ? 1 : Math.min(UNITS_MOST, Math.ceil(net / s.tapLimit));
      const w = WAIT_STEP_31 * (u - 1);
      return second ? Math.max(w, WAIT_SECOND_31) : w;
    }
    if (s.tapLimit === 0) return second ? WAIT_OVER : 0;
    if (carry) return WAIT_MOST;
    const most = s.tapLimit + Math.floor(s.tapLimit / 32);
    let units = most > TOP32 || net <= most ? 1 : Math.min(UNITS_MOST, Math.ceil(net / s.tapLimit));
    if (second && units <= 1) units = 2;
    if (units <= 1) return 0;
    return WAIT_OVER + WAIT_MORE * (units - 2);
  };
  // the payment in hand's figures in the card's unit: { whole, net } (the pieces whole, and less the card's own change), or { sw } (6A99, the payment given up)
  const inCardUnit = () => {
    const pay = s.all;
    const whole = pay.total, net = pay.total - pay.change;
    if (paymentUnit() === s.record.unit) return { whole, net };
    if (s.rate === 0) {
      if (limitWithNoRate()) { s.all = null; return { sw: '6a99' }; }
      return { whole, net };
    }
    return { whole: turn(whole), net: turn(net) };
  };

  /* ---- SET_LIMIT's value: 4, 8, 12, 13, 17 or 18 bytes, in both forms ---------------------------------------------------- */
  const writeLimit = (v) => {
    const len = v.length;
    if (len >= 13 && (v[12] < 1 || v[12] > BUDGET_MOST)) return '6a80';
    if (len === 18 && (v[17] & 0xfe) !== 0) return '6a80';
    const both = len >= 8, three = len >= 12;
    const day = v.readUInt32BE(0);
    const tap = both ? v.readUInt32BE(4) : s.tapLimit, allow = three ? v.readUInt32BE(8) : s.noPinLimit;
    const rateNone = len >= 17 ? v.readUInt32BE(13) === 0 : s.rate === 0;
    // a limit that would stand with no rate on a card holding pieces of the other unit
    if (rateNone && !(day === 0 && tap === 0 && allow === 0) && cardFormat() === 5) return '6a99';
    if (three) endNoPinWindow();
    if (day !== s.record.limit) { s.record.limit = day; s.windowStart = s.now; s.spent = 0; s.marks.counted = 0; }
    if (both) s.tapLimit = tap;
    if (three) s.noPinLimit = allow;
    if (len >= 13) s.budget = v[12];
    if (len >= 17) s.rate = v.readUInt32BE(13);
    if (len === 18) s.noPinDay = v[17];
    return '9000';
  };
  const limitLength = (n) => n === 4 || n === 8 || n === 12 || n === 13 || n === 17 || n === 18;
  // anything unspent, or change owed: an owed opening whose piece is on the card already is let go, and owes nothing
  const owed = () => {
    if (unspent()) return true;
    for (let k = 0; k < CHANGE_MOST; k++) {
      const x = s.openings[k];
      if (x.state !== 'pending') continue;
      if (onCard(x.nonce) < 0) return true;
      s.openings[k] = { state: 'empty' };
    }
    return false;
  };

  /* ---- the PIN's tries ------------------------------------------------------------------------------------------------- */
  // the PIN checked as the card's counter checks it: a try taken before it compares, and all of them back on a right PIN
  const pinCheck = (pinHex) => {
    if (s.tries === 0) return false;
    s.tries -= 1;
    if (pinHex !== null && pinHex === s.pin) { s.tries = 3; return true; }
    return false;
  };
  // a card with no owner: the try counted wrong before the check, and the wait the next one would owe; its counter never blocks
  const countTry = () => {
    if (s.owner) return;
    const w = s.marks.wrong;
    s.marks.wrong = w < 15 ? w + 1 : w;
    s.marks.owed = w < 14 ? (1 << w) : PIN_OWED_MOST;
    if (s.tries !== 3) s.tries = 3;
  };
  const failPin = () => {
    s.verified = false;
    // a card with no owner never blocks: 63CX, X the wrong tries in a row
    if (!s.owner) return '63c' + s.marks.wrong.toString(16);
    if (s.tries === 0) { s.pinState = 2; return '6983'; }
    return '63c' + s.tries.toString(16);
  };
  // the wait a card with no owner owes before a try: a stretch of askings at a time, each stretch written down as it ends
  const waitOwed = () => {
    const due = s.marks.owed;
    if (!due) return null;
    const stretch = Math.min(due, PIN_STRETCH);
    const hold = holdOn(stretch + 1, HELD_PIN);
    if (hold) return hold;
    s.marks.owed = due - stretch;
    return s.marks.owed ? '6a98' : null;
  };

  /* ---- a block header: { sw } refused, or { how } 0 nothing, 1 the clock moves, 2 and the hardest is raised; and { time, hash } */
  const checkHeader = (h) => {
    const shown = Buffer.from(sha256(sha256(h))).reverse();
    const bits = h.readUInt32LE(72);
    const own2 = targetOf(bits);
    if (own2 === null) return { sw: '6a80' };
    if (BigInt('0x' + hex(shown)) > own2) return { sw: '6a93' };
    const floor = targetOf(FLOOR_BITS);
    if (floor === null || own2 > floor) return { sw: '6a93' };
    const seen = s.hardest !== 0;
    if (seen) {
      const quarter = targetOf(s.hardest) * 4n;
      if (own2 > (quarter > TOP ? TOP : quarter)) return { sw: '6a93' };
    }
    const time = h.readUInt32LE(68);
    const said = { time, bits, hash: hex(shown) };
    if (time <= s.now) return Object.assign(said, { how: 0 });
    return Object.assign(said, { how: !seen || own2 < targetOf(s.hardest) ? 2 : 1 });
  };
  const writeHeader = (got) => {
    if (got.how === 0) return;
    s.now = got.time;
    // a day's limit set before any header begins its window here, and a no-PIN window begun with no clock is anchored here
    if (s.record.limit !== 0 && s.windowStart === 0) s.windowStart = got.time;
    if (s.noPinSpent !== 0 && s.noPinStart === 0) s.noPinStart = got.time;
    if (got.how === 2) s.hardest = got.bits;
    s.headerHash = got.hash;
  };

  /* The first set-up's anchor (D204): in a card's first set-up, while it holds nothing (no unspent piece, no change owed), the header
   * SET_HEADER or a claim takes becomes the clock even where the clock is later, and the hardest where it is harder; the day's window and
   * the day of loads that began after it begin again at it, and a no-PIN window begun with no clock is anchored at it. */
  const holdsNothing = () => !unspent() && !s.openings.some((x) => x.state === 'pending');
  const firstAnchor = (got) => {
    s.now = got.time;
    s.headerHash = got.hash;
    if (s.hardest === 0 || targetOf(got.bits) < targetOf(s.hardest)) s.hardest = got.bits;
    if (s.record.limit !== 0 && (s.windowStart === 0 || s.windowStart > got.time)) s.windowStart = got.time;
    if (s.marks.loadDay > got.time) s.marks.loadDay = got.time;
    if (s.noPinSpent !== 0 && s.noPinStart === 0) s.noPinStart = got.time;
  };

  /* ---- the assisted-settlement record of the payment just signed ----------------------------------------------------------- */
  const writeOutbox = (pay) => {
    if (!s.outbox || !s.outStage) return;
    s.outbox = { status: 0, body: '', desc: null };
    const outs = s.outStage.count;
    const n = pay.list.length;
    if (n < 1 || n > OUT_IN_MOST || outs === 0 || outs > OUT_OUT_MOST) return;
    const first = s.slots[pay.list[0]];
    if (dateOf(first) !== 0) return;
    const mint = Buffer.from(s.record.mint, 'latin1');
    if (mint.length < 8 || mint.length > MINT_MAX || !s.record.mint.startsWith('https://')) return;
    if (s.receipts.count === TOP32 || s.generation === TOP32) return;
    // the payment's key: the card's for the date 0, P + t*G
    let body = hex(Buffer.from('CCP-AS', 'ascii')) + '01' + groupKeys(0).P + s.install + '00000000' + u32(s.receipts.count) + '00' + u32(s.generation)
      + '01' + u16(mint.length) + hex(mint) + byte(Math.max(0, paymentUnit())) + byte(n);
    pay.list.forEach((i) => { const d = s.slots[i].data; body += byte(i) + u32(s.generation) + d.substr(16, 8) + '08' + d.substr(0, 16) + d.substr(24, 64) + d.substr(88, 66); });
    body += byte(outs);
    const tills = outs - pay.changes;
    s.outStage.outs.forEach((x, k) => {
      const mine = k < tills ? null : s.openings.find((y) => y.state === 'pending' && y.B === x.B);
      body += x.amount + '08' + (mine ? mine.keyset : (s.outStage.keyset || first.data.substr(0, 16))) + x.B;
    });
    s.outbox = { status: 1, body: body + s.lastSig, desc: null };
  };
  const stageOutput = (amountHex, B) => {
    if (!s.outStage || s.outStage.count === 255) return;
    if (s.outStage.count >= OUT_OUT_MOST || amountHex === '00000000') { s.outStage.count = 255; return; }
    s.outStage.outs.push({ amount: amountHex, B });
    s.outStage.count += 1;
  };

  /* ---- one piece onto the card (the applet's `loadOne`): its place, or the word it is refused with, nothing written --------- */
  // `unit` is the piece's unit code, or -1 for the card's own change (which enters nothing in the table and is held to no limit)
  // (3.0, D212: `whole`, the piece's C as it came in the 04 form, held to the curve whole in place of the test of a compressed x)
  const loadOne = (piece, proof, unit, whole) => {
    const at = emptySlot();
    if (at < 0 || !s.paid) return '6a84';
    if (piece.readUInt32BE(77) !== 0 && s.record.refund.slice(0, 2) === '00') return '6a8e';
    if (whole ? !isFull(whole) : !isCompressed(piece.subarray(44, 77))) return '6a80';
    if (piece.readUInt32BE(8) === 0 || (proof && proof.every((v) => v === 0))) return '6a80';
    // the table: a keyset entered as the other unit 6A9B; a new keyset the tap may not enter 6A9D; no room 6A9C
    let entry = -1, state = 0;
    if (unit >= 0 && s.book) {
      const ks = hex(piece.subarray(0, 8));
      const e = entryOf(ks);
      if (e >= 0) {
        if ((s.book.table[e].state & 1) !== unit) return '6a9b';
      } else {
        const mayEnter = holderSays();
        const last = s.book.last === 0x80 ? s.record.unit : s.book.last === 0xa0 ? 1 - s.record.unit : -1;
        if (!mayEnter && unit !== s.record.unit && unit !== last) return '6a9d';
        entry = freeEntry(mayEnter);
        if (entry < 0) { reclaim(); entry = freeEntry(mayEnter); if (entry < 0) return '6a9c'; }
        state = ENTRY_USED | unit | (mayEnter ? ENTRY_MARK : 0);
      }
    }
    // a piece is on the card once (any place, spent or not), and never one the card has signed for
    const nonce = hex(piece.subarray(12, 44));
    if (onCard(nonce) >= 0 || paidHas(nonce)) return '6a94';
    // never a piece no payment could take off: one above the day's limit, its amount in the card's unit
    if (unit >= 0 && s.record.limit !== 0) {
      let amount = piece.readUInt32BE(8);
      if (unit !== s.record.unit && s.rate !== 0) amount = turn(amount);
      if (amount > s.record.limit) return '6a8f';
    }
    // the day's loads (`countLoad`): the card's own change was counted when its payment was signed, and counts nothing here
    const pastDay = unit >= 0 ? countLoad() : '';
    if (pastDay) return pastDay;
    if (entry >= 0) enter(entry, hex(piece.subarray(0, 8)), state);
    if (s.dleq) s.dleq[at] = proof ? hex(proof) : '';
    s.slots[at] = { status: 1, data: hex(piece) };
    s.openings.forEach((y, k) => { if (y.state !== 'empty' && y.nonce === nonce) s.openings[k] = { state: 'empty' }; });
    return at;
  };

  function answer(apdu) {
    const b = Buffer.from(apdu, 'hex');
    if (b.length < 4) return '6700';
    const cla = b[0], ins = b[1], p1 = b[2], p2 = b[3];
    // the data field, where there is one: Lc, then that many bytes, then perhaps Le
    const data = b.length > 5 ? b.subarray(5, 5 + b[4]) : Buffer.alloc(0);

    if (s.pinState === 1 && s.tries === 0) s.pinState = 2;
    // 3.1 (D234): whether the card had a PIN when this time in the field began, read at its first command; (D236) or had one before a
    // reset: the persistent hadPin, read at the same first command, as the applet does (CashuApplet TAP_HADPIN). Read at the tap's start,
    // not as the claim is asked: a blank card's own SET_PIN in its set-up tap sets hadPin and must not take its one-asking claim away.
    if (!s.tapBegun) { s.tapBegun = true; s.tapHadPin = s.pinState !== 0 || s.hadPin; }
    // a held tap is the same command asked again: anything else begins its count again
    const holding = { 0x43: 0, 0x18: HELD_HISTORY, 0x40: HELD_PIN, 0x51: HELD_RESET }[ins];
    if (s.held.mark !== holding) s.held = { count: 0, mark: 0 };
    // the owner's s an envelope gave is kept for the SET_OWNER that comes next alone (a SELECT among the others lets it go)
    if (!(cla === 0xb0 && ins === 0x43 && p1 === 0)) s.ownerS = null;

    if (cla === 0x00 && ins === 0xa4) {
      if (V30) {
        /* 3.0: only the card's whole AID selects the card's applet. A part of the package's name (five bytes or more), or the
         * opener's own AID, reaches the opener: 9000 with no version, and 6D00 to every command after. Any other name is 6A82. */
        const named = hex(data);
        const toOpener = data.length >= 5 && OPENER_AID.indexOf(named) === 0;
        if (named !== AID && !toOpener) return '6a82';
        s.verified = false; s.nonce = null; s.grant = false; s.selected = !toOpener; s.opener = toOpener; s.all = null; s.allNet = 0; s.teach = null; s.lastList = null;
        s.held = { count: 0, mark: 0 }; s.claimHash = null; s.marks.first = false;
        if (toOpener) return '9000';
        return (o.answerVersion || MY_VERSION) + '9000';
      }
      if (!data.length || AID.indexOf(hex(data)) !== 0) return '6a82';
      // a SELECT is a new selection: the PIN given, the sixteen bytes, the grant, a payment or a teaching in hand, a held count; the first set-up ends
      s.verified = false; s.nonce = null; s.grant = false; s.selected = true; s.all = null; s.allNet = 0; s.teach = null; s.lastList = null;
      s.held = { count: 0, mark: 0 }; s.claimHash = null; s.marks.first = false;
      return (o.answerVersion || VERSION) + '9000';
    }
    if (s.opener) return '6d00';
    if (!s.selected) return '6999';
    if (cla !== 0xb0) return '6e00';
    // a payment begun is given up by anything that is not its next step; a teaching of keyset keys by anything that is not KEYSET_KEYS
    if (ins === 0x23 || ins === 0x24 || ins === 0x26) s.teach = null;
    else if (!(ins === 0x38 && s.teach)) { s.all = null; s.teach = null; }
    // the payment commands: none on a card with no PIN, and none in a time in the field that claimed an owner or read a guest's history
    if (ins >= 0x22 && ins <= 0x26) {
      if (s.pinState === 0) return '6a97';
      if (s.tapClaimed || s.tapRead) return '6985';
    }

    switch (ins) {
      case 0x01: {
        const n = (st) => s.slots.filter((x) => x.status === st).length;
        const told = readerTold();
        let out = [parseInt(MY_VERSION.slice(0, 2), 16), parseInt(MY_VERSION.slice(2), 16), SLOTS, n(1), n(2), n(0), 0xff, s.pinState, cardFormat(), s.tries, s.locked ? 1 : 0, s.record.set ? 1 : 0].map(byte).join('')
          + u32(s.record.limit) + (s.owner ? '01' : '00') + u32(s.now) + (told ? u32(s.windowStart) + u32(s.spent) : '00'.repeat(8))
          + (s.openings.some((x) => x.state === 'pending') ? '01' : '00');
        if (p1 >= 1 && p1 <= 4) {
          // the limit on one payment and the rate are the holder's: said to the holder's say in this tap, zeros to anyone else
          const holder = holderSays();
          out += u32(holder ? s.tapLimit : 0) + u32(s.noPinLimit) + u32(s.noPinSpent);
          if (p1 >= 2) out += s.tagOff ? '01' : '00';
          if (p1 >= 3) {
            const used = s.book ? s.book.table.filter((x) => (x.state & ENTRY_USED) !== 0) : [];
            out += (s.book ? '01' : '00') + u32(holder ? s.rate : 0) + byte(used.length) + byte(used.filter((x) => (x.state & ENTRY_MARK) === 0).length)
              + byte(s.book && told ? s.book.last : 0);
          }
          // P1 = 4: when the no-PIN window that runs began, the profiles (the certificate and keys per load), the loads left today
          // 3.0: byte 55 bit 3 is clear (D228: no wait on every payment), F7, and 77 on a card whose record is set and that was refused its paid list (D210)
          if (p1 === 4) out += u32(told && s.noPinSpent !== 0 ? s.noPinStart : 0) + (V30 ? (s.record.set && !s.paid ? '7703' : 'f703') : 'ff03') + u16(told ? loadsLeft() : 0);
        }
        return out + '9000';
      }
      case 0x10: return pub + '9000';
      case 0x11: {
        const sums = [{ n: 0, sum: 0 }, { n: 0, sum: 0 }];
        s.slots.forEach((x) => {
          if (x.status !== 1) return;
          const u = placeUnit(x);
          if (u < 0) return;
          sums[u].n += 1; sums[u].sum = (sums[u].sum + amountOf(x)) % 4294967296;
        });
        if (p1 !== 1) return u32(sums[s.record.unit === 1 ? 1 : 0].sum) + '9000';
        const kept = [0, 1].filter((u) => sums[u].n > 0);
        return byte(kept.length) + kept.map((u) => byte(u) + byte(sums[u].n) + u32(sums[u].sum)).join('') + '9000';
      }
      case 0x12: return byte(s.slots.filter((x) => x.status !== 0).length) + '9000';
      case 0x13: {
        if (p1 >= SLOTS) return '6a83';
        const slot = s.slots[p1];
        // a spent place is history: to a reader not told it, an empty one
        if (slot.status === 0 || (slot.status === 2 && !readerTold())) return '6a88';
        return byte(slot.status) + slot.data + '9000';
      }
      case 0x14: return s.slots.map((x) => byte(x.status)).join('') + '9000';
      case 0x15: {
        if (data.length !== 16) return '6700';
        const mine = crypto.randomBytes(16);
        const tag = sha256(ascii('CashuCard/auth'));
        return hex(mine) + sign(sha256(Buffer.concat([tag, tag, data, mine, Buffer.from(pub, 'hex')]))) + '9000';
      }
      case 0x16: {
        if (p1 === 3) {
          /* The card's secret c, sealed: to the refund key where the record has one (to the holder's say at any tap), else to the PIN
           * key with the reader's E (to the owner's grant, or on a card with no owner to the PIN given in its first set-up) */
          const toRefund = !isZeroHex(s.record.refund);
          if (s.owner ? !s.grant : (!s.verified || (!toRefund && !s.marks.first))) return '6982';
          if (!toRefund && data.length !== 65) return '6700';
          if (!s.nonce) return '6985';
          const nonce = s.nonce;
          s.nonce = null;
          let E, shared;
          if (toRefund) {
            const k = BigInt('0x' + freshR());
            E = Buffer.from(G.multiply(k).toHex(false), 'hex');
            shared = Buffer.from(CT.pointFromHex(s.record.refund).multiply(k).toHex(false).slice(2, 66), 'hex');
          } else {
            E = data.subarray(0, 65);
            try { shared = agree(E); } catch (e) { return '6a80'; }
          }
          const block = sealBlock(shared, E, nonce, 0x16, 1);
          const c = Buffer.from(s.c, 'hex').map((v, i) => v ^ block[i]);
          return (toRefund ? hex(E) : '') + hex(c) + '9000';
        }
        if (p1 === 2) {
          const used = s.book ? s.book.table.filter((x) => (x.state & ENTRY_USED) !== 0) : [];
          return byte(used.length) + used.map((x) => x.keyset + byte(x.state)).join('') + '9000';
        }
        const mint = Buffer.from(s.record.mint, 'latin1');
        const told = readerTold();
        /* the hardest header's bits (as a header carries them), the last header's hash, the rolls, the budget, the arming, the rate as
         * zeros, the no-PIN window's start and its switch, zeros; the hash, the rolls, the arming and the start zeros to a reader not told */
        return byte(cardFormat()) + (s.record.set ? '01' : '00') + byte(s.record.unit) + u32(s.record.limit) + s.record.refund
          + hex(Buffer.from(u32(s.hardest), 'hex').reverse()) + (told ? s.headerHash + byte(s.rolls) : '00'.repeat(33)) + byte(s.budget)
          + byte(told ? s.armed : 0) + '00000000' + u32(told ? s.noPinStart : 0) + byte(s.noPinDay) + '00'.repeat(17)
          + byte(mint.length) + hex(mint) + (s.record.design ? hex(Buffer.from(s.record.design, 'latin1')) : '000000') + '9000';
      }
      case 0x17: {
        // P2 = 2: the places named, whole, in the order asked; a spent one, to a reader not told, as an empty one
        if (p2 === 2) {
          if (data.length < 1 || data.length > 3) return '6700';
          if (Array.from(data).some((i) => i >= SLOTS)) return '6a83';
          const told = readerTold();
          return Array.from(data).map((i) => (s.slots[i].status === 2 && !told ? '00'.repeat(82) : byte(s.slots[i].status) + (s.slots[i].data || '00'.repeat(81)))).join('') + '9000';
        }
        if (p2 !== 0 && p2 !== 3) return '6a86';
        if (p1 >= SLOTS) return '6a83';
        // P2 = 3: the short listing of the unspent places, the keyset and date where they are not the entry before's
        if (p2 === 3) {
          let at = p1, size = 1, said = '', prev = null;
          for (; at < SLOTS; at += 1) {
            const x = s.slots[at];
            if (x.status !== 1) continue;
            const named = !prev || prev.data.substr(0, 16) !== x.data.substr(0, 16) || prev.data.substr(154, 8) !== x.data.substr(154, 8);
            const amount = amountOf(x);
            const power = (amount > 0 && Number.isInteger(Math.log2(amount))) ? Math.log2(amount) : -1;
            const cost = 2 + (named ? 12 : 0) + (power < 0 ? 4 : 0);
            if (size + cost > PAGE_MAX) break;
            size += cost;
            said += byte(at | (named ? 0x80 : 0)) + (named ? x.data.substr(0, 16) + x.data.substr(154, 8) : '') + (power < 0 ? 'ff' + x.data.substr(16, 8) : byte(power));
            prev = x;
          }
          return byte(at) + said + '9000';
        }
        // P2 = 0: a page, each place that is not empty by its tag (0x80 where spent, to a reader told it) and an unspent one's 81 bytes
        const told = readerTold();
        let next = p1, len = 1, body = '';
        for (; next < SLOTS; next += 1) {
          const x = s.slots[next];
          const cost = x.status === 1 ? 82 : x.status === 2 && told ? 1 : 0;
          if (len + cost > PAGE_MAX) break;
          len += cost;
          if (cost) body += byte(next | (x.status === 2 ? 0x80 : 0)) + (x.status === 1 ? x.data : '');
        }
        return byte(next) + body + '9000';
      }
      case 0x18: {
        /* Who reads the history: anyone on a card with no PIN; on an owned card the owner's grant, or for the log alone the PIN given;
         * on a card with no owner the PIN, never in a time in the field that paid, held for ten askings and then open in that time in the field */
        const history = (receipts) => {
          if (s.pinState === 0) return null;
          if (s.owner) return !s.grant && (receipts || !s.verified) ? '6982' : null;
          if (!pinGiven()) return '6982';
          if (s.tapPaid) return '6985';
          if (s.tapRead) return null;
          const hold = holdOn(HISTORY_ASKINGS, HELD_HISTORY);
          if (hold) return hold;
          s.tapRead = true;
          // 3.0: a held tap completed arms the allowance (D208, the applet's armAllowance); it ends no window
          if (V30) s.armed = 1;
          return null;
        };
        if (p1 === 1 || p1 === 3) {
          const refused = history(true);
          if (refused) return refused;
          const n = s.receipts.count, kept = n < 16 ? n : 16, last = (((n & 0xff) - 1) & 15);
          let said = u32(n);
          for (let k = p2; k < kept && k < p2 + 3; k++) {
            const r = s.receipts.ring[(last - k) & 15];
            said += u32(r.time) + u32(r.told) + u32(r.sats) + r.hash + r.out;
            if (p1 === 3) said += byte(s.book ? s.book.units[(last - k) & 15] : 0);
          }
          return said + '9000';
        }
        if (p1 !== 0 && p1 !== 2) return '6a86';
        const refused = history(false);
        if (refused) return refused;
        let out = u32(s.log.taps) + u32(s.log.sats) + u32(s.log.refused) + u32(s.log.tampers);
        if (p1 === 2) out += u32(s.book ? s.book.other : 0);
        const kept = s.log.taps < 8 ? s.log.taps : 8, newest = (((s.log.taps & 0xff) - 1) & 7);
        for (let k = 0; k < kept; k++) {
          const e = s.log.ring[(newest - k) & 7];
          out += u32(e.time) + u32(e.sats) + byte(e.pieces) + byte(e.refused) + byte(e.flags) + byte(e.loads) + u32(e.loaded) + u32(e.told);
        }
        return out + '9000';
      }
      case 0x19: {
        // GET_CHANGE: the owed openings, three to a page, each its number, amount, keyset, date, B_ and K; one whose piece is on the card is let go
        let skip = p1 * CHANGE_PAGE, n = 0, said = '';
        for (let k = 0; k < CHANGE_MOST && n < CHANGE_PAGE; k++) {
          const x = s.openings[k];
          if (x.state !== 'pending') continue;
          if (onCard(x.nonce) >= 0) { s.openings[k] = { state: 'empty' }; continue; }
          if (skip > 0) { skip -= 1; continue; }
          said += byte(k) + u32(x.amount) + x.keyset + u32(x.date) + x.B + x.K;
          n += 1;
        }
        return byte(n) + said + '9000';
      }
      case 0x1a: {
        if (p1 >= SLOTS || (p2 !== 0xff && p2 >= SLOTS)) return '6a83';
        let said = '';
        for (const place of (p2 === 0xff ? [p1] : [p1, p2])) {
          const rec = (s.dleq && s.slots[place].status === 1) ? s.dleq[place] : '';
          said += rec ? '01' + rec : '00';
        }
        return said + '9000';
      }
      case 0x1b: {
        // GET_OUTBOX: in the time in the field that paid, both forms; else the scope to a reader told, the packet to the holder's say
        if (p2 !== 0 || (p1 !== 0 && p1 !== 1)) return '6a86';
        if (!s.tapPaid && !(p1 === 0 ? readerTold() : holderSays())) return '6982';
        if (!s.outbox || s.outbox.status !== 1) return '6a88';
        const body = s.outbox.body;
        const describe = () => {
          if (s.outbox.desc) return;
          const tag = sha256(ascii('CashuCard/assisted-settlement/v1'));
          s.outbox.desc = sign(sha256(Buffer.concat([tag, tag, Buffer.from(body, 'hex')])), 0);
        };
        if (p1 === 0) { describe(); return body.substr(160, 2) + body.substr(144, 16) + body.substr(162, 8) + hex(sha256(Buffer.from(body, 'hex'))) + '9000'; }
        if (data.length !== 3) return '6700';
        const offset = data.readUInt16BE(0), count = data[2];
        if (count === 0) return '6700';
        const total = body.length / 2 + 64;
        if (offset >= total || offset >= 32768) return '6a83';
        describe();
        const all = body + s.outbox.desc;
        return all.substr(offset * 2, Math.min(count, total - offset) * 2) + '9000';
      }
      case 0x1c: {
        // CERT_READ: whether one is sealed, its version and length (P1 = FF), or a page of 256 bytes (P1 = 0 to 3), to anyone
        if (p2 !== 0 || (p1 !== 0xff && p1 > 3)) return '6a86';
        const sealed = !!(s.cert && s.cert.sealed);
        const len = sealed ? s.cert.length : 0;
        if (p1 === 0xff) return (sealed ? '0101' : '0000') + u16(len) + '9000';
        if (!sealed) return '6a88';
        const off = p1 << 8;
        if (off >= len) return '6a83';
        return s.cert.data.substr(off * 2, Math.min(256, len - off) * 2) + '9000';
      }
      case 0x1d: {
        // GROUP_KEYS: a date's keys, t, P + t*G and R + u*G, to a reader told
        if (!readerTold()) return '6982';
        if (data.length !== 4) return '6700';
        const k = groupKeys(data.readUInt32BE(0));
        return k.t + k.P + k.R + '9000';
      }
      case 0x1e: {
        // INBOX: SHA-256("CashuCard/inbox" || c || W) and W, the week of the card's own clock, to anyone
        if (p1 !== 0 || p2 !== 0) return '6b00';
        if (s.locked) return '6986';
        if (!holderRecord()) return '6a8c';
        if (s.now === 0) return '6985';
        const week = u32(Math.floor(s.now / WEEK));
        return hex(sha256(Buffer.concat([ascii('CashuCard/inbox'), Buffer.from(s.c, 'hex'), Buffer.from(week, 'hex')]))) + week + '9000';
      }
      case 0x22: {
        // SPEND_ALL_BEGIN: the reader builds the secrets with the keys per load (P1 bit 1), and the places a payment is made of, in order
        if ((p1 & 2) === 0) return '6a86';
        if (data.length < 1) return '6700';
        if (data.length > SLOTS) return '6a96';
        const list = Array.from(data);
        let sum = 0;
        s.lastList = list;
        for (let i = 0; i < list.length; i++) {
          if (list[i] >= SLOTS) return '6a83';
          const slot = s.slots[list[i]];
          if (slot.status === 0) return '6a88';
          if (slot.status === 2) return '6985';
          for (let j = 0; j < i; j++) if (list[j] === list[i]) return '6a80';
          if (dateOf(slot) !== dateOf(s.slots[list[0]])) return '6a80';
          // one unit a payment: a first place of no entry 6A9A, of the other unit without P1 bit 0 6A9B; a later one of another keyset and unit 6A9A
          if (i === 0) {
            const u = placeUnit(slot);
            if (u < 0) return '6a9a';
            if (u !== s.record.unit && (p1 & 1) === 0) return '6a9b';
          } else if (slot.data.substr(0, 16) !== s.slots[list[0]].data.substr(0, 16) && placeUnit(slot) !== placeUnit(s.slots[list[0]])) return '6a9a';
          sum += amountOf(slot);
        }
        const carry = sum > TOP32;
        const total = carry ? TOP32 : sum;
        // a sum that wraps is past any allowance (the PIN's to ask for, nothing in the log) and past any day's limit
        if (carry && needsAllowance()) return '6a94';
        if (carry && s.record.limit !== 0) return refuse('6a8f');
        s.openings.forEach((x, k) => { if (x.state === 'draft') s.openings[k] = { state: 'empty' }; });
        const date = dateOf(s.slots[list[0]]);
        s.all = { list, total, carry, date, waits: null, waited: false, net: 0, change: 0, changes: 0, out: null,
          text: list.map((i) => secretOf(s.slots[i]) + s.slots[i].data.substr(88, 66)).join('') };
        if (s.outStage) s.outStage = { count: 0, outs: [], keyset: null };
        // what the pieces are worth, then the date's tweak t and refund key R + u*G
        const k = groupKeys(date);
        return u32(total) + k.t + k.R + '9000';
      }
      case 0x23: {
        // SPEND_ALL_OUTPUTS: the swap's outputs, 37 bytes each, hashed as the mint reads them; with P1 = 1 their keyset first
        if (!s.all) return '6985';
        // 3.0: none once the payment's first SIGN has been asked (D225)
        if (V30 && s.all.waits !== null) { s.all = null; return '6985'; }
        if (s.all.changes > 0) { s.all = null; return '6985'; }
        const named = p1 === 1;
        const outs = named ? data.subarray(8) : data;
        if (data.length - (named ? 8 : 0) < 37 || outs.length % 37 !== 0) { s.all = null; return '6700'; }
        // the outputs and the change together come to no more than the pieces
        for (let at = 0; at < outs.length; at += 37) {
          s.all.net += outs.readUInt32BE(at);
          if (s.all.net > TOP32 || s.all.net > s.all.total) { s.all = null; return '6a80'; }
        }
        if (named && s.outStage) s.outStage.keyset = hex(data.subarray(0, 8));
        if (!s.all.out) s.all.out = hex(outs.subarray(4, 37));
        for (let at = 0; at < outs.length; at += 37) {
          s.all.text += String(outs.readUInt32BE(at)) + hex(outs.subarray(at + 4, at + 37));
          stageOutput(hex(outs.subarray(at, at + 4)), hex(outs.subarray(at + 4, at + 37)));
        }
        return '9000';
      }
      case 0x26: {
        /* SPEND_ALL_CHANGE: one change output the card makes for itself: the amount, the mint's key K for it and the keyset it is signed
         * in, one the card holds and was taught, of the payment's unit (45 bytes). The card draws the nonce and r; the opening keeps them,
         * bound to K and not yet shown. Answers B_. */
        if (!s.all) return '6985';
        // 3.0: none once the payment's first SIGN has been asked (D225)
        if (V30 && s.all.waits !== null) { s.all = null; return '6985'; }
        if (data.length !== 45) { s.all = null; return '6700'; }
        const amount = data.readUInt32BE(0);
        s.all.net += amount;
        if (amount === 0 || s.all.net > TOP32 || s.all.net > s.all.total || !isCompressed(data.subarray(4, 37))) { s.all = null; return '6a80'; }
        const which = s.openings.findIndex((x) => x.state === 'empty');
        if (which < 0 || !s.openKeys || !s.book) { s.all = null; return '6a84'; }
        const keyset = hex(data.subarray(37, 45));
        const e = entryOf(keyset);
        if (e < 0 || (s.book.table[e].state & ENTRY_KEYS) === 0) { s.all = null; return '6a9f'; }
        if ((s.book.table[e].state & 1) !== paymentUnit()) { s.all = null; return '6a9b'; }
        // the day of loads with no room for this change and the change before it in the payment: refused, the payment given up
        if (s.all.changes + 1 > loadsLeft()) { s.all = null; return '6a8f'; }
        const mine = nextChange || { nonce: crypto.randomBytes(32).toString('hex'), r: freshR() };
        nextChange = null;
        const date = s.all.date;
        const point = blinded(secretFor(mine.nonce, date), mine.r);
        s.openings[which] = { state: 'draft', amount, keyset, date, nonce: mine.nonce, r: mine.r, K: hex(data.subarray(4, 37)), B: point, shown: false };
        stageOutput(hex(data.subarray(0, 4)), point);
        s.all.change += amount;
        s.all.changes += 1;
        s.all.text += String(amount) + point;
        return point + '9000';
      }
      case 0x24: {
        // SPEND_ALL_SIGN: one signature over the whole message, after the payment's wait
        if (!s.all) return '6985';
        const pay = s.all;
        let fig = null;
        if (pay.waits === null || pay.waits === 0) {
          fig = inCardUnit();
          if (fig.sw) return fig.sw;
          // 3.0: D224, a payment that makes the card's own change in a shape that leaves no record: given up, nothing written
          if (V30 && pay.changes > 0 && (pay.list.length > OUT_IN_MOST || (s.outStage && s.outStage.count > OUT_OUT_MOST))) { s.all = null; return '6aa0'; }
        }
        if (pay.waits === null) {
          const gate = allowanceOrPin(fig.whole);
          if (gate.sw) return gate.sw;
          const under = underLimits(fig, false);
          if (under.sw) { s.all = null; return under.sw; }
          const second = tapSigned() && !s.grant;
          const past = waitsFor(fig.net, pay.carry, second);
          pay.waited = past > 0;
          pay.waits = Math.max(0, past + WAIT_FLOOR - 1 - (V31 ? Math.floor(pay.changes / 2) : Math.floor(2 * pay.changes / 3)));
          // 3.1 (D231 as amended 2026-11-22): a second payment's two at the least are waited after the change's credit, whatever its change
          if (V31 && second) pay.waits = Math.max(WAIT_SECOND_31, pay.waits);
        }
        if (pay.waits > 0) {
          pay.waits -= 1;
          s.waited = (s.waited || 0) + 1;
          // "not yet", and never how many are to come
          return '0001' + '9000';
        }
        s.all = null;
        s.allNet = pay.total - pay.change;
        const gate = allowanceOrPin(fig.whole);
        if (gate.sw) return gate.sw;
        const begins = gate.noPin && noPinBegins();
        const under = underLimits(fig, false);
        if (under.sw) return under.sw;
        // the day of loads asked again for the payment's change before anything is written (given up, nothing written)
        if (pay.changes > loadsLeft()) return '6a8f';
        const limited = s.record.limit !== 0;
        const unit = logUnit(paymentUnit());
        const newDay = limited && windowRolls(fig.net);
        const first = windowNotBegun();
        // 3.0: D207, a signature that fails the card's own check: nothing burned, counted or kept, the payment given up
        if (V30 && failNext) { failNext = false; return '6f00'; }
        const sig = sign(sha256(Buffer.from(pay.text, 'utf8')), pay.date);
        let counted = 0;
        s.openings.forEach((x, k) => { if (x.state === 'draft') counted |= 1 << k; });
        if (limited) {
          if (newDay) {
            s.windowStart = s.now;
            if (!first) s.rolls = (s.rolls + 1) & 0xff;
          }
          s.spent = under.sum;
          // the change this window counted, and only it, is given back to it when it comes back
          s.marks.counted = (newDay ? 0 : s.marks.counted) | counted;
        }
        if (gate.noPin) {
          if (begins) s.noPinStart = s.now;
          s.noPinSpent = gate.count;
        }
        if (begins || s.tapArmed) s.armed = 0;
        const nonces = pay.list.map((i) => nonceOf(s.slots[i]));
        pay.list.forEach((i) => { s.slots[i].status = 2; });
        paidAdd(nonces);
        const e = logEntry(unit);
        e.sats = stop(e.sats + s.allNet);
        e.pieces = Math.min(255, e.pieces + pay.list.length);
        if (unit === 0) s.log.sats = stop(s.log.sats + s.allNet); else s.book.other = stop(s.book.other + s.allNet);
        if (s.book) s.book.last = unit === 0 ? 0x80 : 0xa0;
        s.openings.forEach((x) => { if (x.state === 'draft') x.state = 'pending'; });
        // the change counted in the day of loads in the same commit as its openings made owed; a payment with no change leaves it as it is
        if (pay.changes > 0) countLoads(pay.changes);
        if (pay.waited) e.flags |= 2;
        if (gate.noPin) e.flags |= 8;
        s.lastSig = sig;
        s.lastNoPin = gate.noPin;
        s.tapOpen = true;
        s.tapPaid = true;
        s.paidThenReset = false;
        // the receipt: when, what left the card, the hash of what was signed, the first output; and the signature kept beside it
        const index = s.receipts.count & 15;
        s.receipts.ring[index] = { time: s.now, told: s.told, sats: s.allNet, hash: hex(sha256(Buffer.from(pay.text, 'utf8'))), out: pay.out || '00'.repeat(33) };
        if (s.book) s.book.units[index] = s.book.last;
        if (s.paid) s.paid.sigs[index] = { mark: gate.noPin ? 2 : 1, sig };
        s.receipts.count = stop(s.receipts.count + 1);
        writeOutbox(pay);
        // what it was over, for a test to read
        s.lastText = pay.text;
        return sig + '9000';
      }
      case 0x25: {
        // SPEND_ALL_AGAIN: the last signature, again (P1 = 1: the one kept beside the receipt of the hash given); with the PIN unless it was given with none
        let mark = s.lastSig ? (s.lastNoPin ? 2 : 1) : 0, sig = s.lastSig;
        if (p1 === 1) {
          if (data.length !== 32) return '6700';
          const told = !needsAllowance(), asked = hex(data);
          let found = -1;
          for (let i = 0; s.paid && i < 16; i++) {
            if (s.receipts.ring[i].hash === asked && (told || s.paid.sigs[i].mark === 2)) found = i;
          }
          if (found < 0) return '6a88';
          mark = s.paid.sigs[found].mark; sig = s.paid.sigs[found].sig;
        }
        if (mark !== 2 && pinIfSet()) return '6982';
        if (mark === 0) return '6a88';
        return sig + '9000';
      }
      case 0x27: {
        /* LOAD_CHANGE: an owed opening made into its piece from the mint's answer: C_ (65), K (65), e (32), s (32). From anyone, with no
         * PIN, under the key the opening was bound to and shown to be its keyset's; the mint's proof checked against K and the opening's
         * B_, r taken off, and the piece written as LOAD_PROOF writes one, with e, s and r as its proof. The day gives its change back. */
        if (s.pinState === 0) return '6a97';
        if ((p2 & 2) === 0) return '6a86';
        if (p1 >= CHANGE_MOST) return '6a83';
        const x = s.openings[p1];
        if (x.state !== 'pending') return '6a88';
        if (onCard(x.nonce) >= 0) { s.openings[p1] = { state: 'empty' }; return '6a94'; }
        if (emptySlot() < 0) return '6a84';
        if (data.length !== 194) return '6700';
        if (!x.shown) return '6a9f';
        const K = data.subarray(65, 130), Cm = data.subarray(0, 65);
        if (K[0] !== 4 || x.K !== ((K[64] & 1) ? '03' : '02') + hex(K.subarray(1, 33))) return '6a80';
        if (!isFull(K) || !isFull(Cm)) return '6a80';
        let C;
        try {
          const P = (h) => CT.pointFromHex(h);
          const Kp = P(hex(K)), Cp = P(hex(Cm)), Bp = P(x.B);
          const e = BigInt('0x' + hex(data.subarray(130, 162))) % CURVE_N, sv = BigInt('0x' + hex(data.subarray(162, 194)));
          const R1 = G.multiply(sv).subtract(Kp.multiply(e)), R2 = Bp.multiply(sv).subtract(Cp.multiply(e));
          const text = [R1, R2, Kp, Cp].map((q) => q.toHex(false).toLowerCase()).join('');
          if (hex(sha256(Buffer.from(text, 'utf8'))) !== hex(data.subarray(130, 162))) return '6a80';
          C = Cp.subtract(Kp.multiply(BigInt('0x' + x.r))).toHex(true).toLowerCase();
        } catch (err) { return '6a80'; }
        const piece = Buffer.from(x.keyset + u32(x.amount) + x.nonce + C + u32(x.date), 'hex');
        const at = loadOne(piece, Buffer.concat([data.subarray(130, 194), Buffer.from(x.r, 'hex')]), -1);
        if (typeof at === 'string') return at;
        const unit = logUnit(placeUnit(s.slots[at]));
        if (unit === 0 && (s.marks.counted & (1 << p1)) !== 0) s.spent = s.spent > x.amount ? s.spent - x.amount : 0;
        logLoaded([x.amount], unit);
        return byte(at) + (s.dleq ? '01' : '00') + hex(piece) + '9000';
      }
      case 0x30: {
        // LOAD_PROOF: under the PIN given in this tap, onto a record of the holder's; every piece locked to the keys of its date (P2 bit 1)
        if (s.locked) return '6986';
        const authority = loadAuthority();
        if (authority) return authority;
        if (!holderRecord()) return '6a8c';
        if (emptySlot() < 0) return '6a84';
        // (3.0: P2 bit 3 too, D212's 04 form)
        if ((p2 & (V30 ? 0xf4 : 0xfc)) !== 0) return '6b00';
        if ((p2 & 2) === 0) return '6a86';
        /* 3.0 (D212): P2 bit 3, one piece a command with its C whole (04 || x || y: 113 bytes, 209 with the mint's proof); 6B00 before the
         * data is read on a chip whose key agreement did not hold to the curve at its set-up (`curveByAgreement`). The piece is stored as
         * the 33-byte form's: C 02 or 03 by y's low bit, then x. */
        const full = V30 && (p2 & 8) !== 0;
        if (full && !s.curveByAgreement) return '6b00';
        const withProof = p1 === 1;
        const shift = p2 & 1;
        let body = data.subarray(shift);
        let whole = null;
        if (full) {
          if (body.length !== (withProof ? 209 : 113)) return '6700';
          whole = Buffer.from(body.subarray(44, 109));
          const C = Buffer.concat([Buffer.from([0x02 | (whole[64] & 1)]), whole.subarray(1, 33)]);
          body = Buffer.concat([body.subarray(0, 44), C, body.subarray(109)]);
        }
        const len = body.length;
        if (withProof ? len !== 177 : (len < 81 || len > 243 || len % 81 !== 0)) return '6700';
        let unit = s.record.unit;
        if (shift) {
          unit = data[0];
          if (unit !== 0 && unit !== 1) return '6a80';
          if (!s.book && unit !== s.record.unit) return '6a9c';
        }
        if (unit !== s.record.unit && limitWithNoRate()) return '6a99';
        let stored = '';
        const amounts = [];
        for (let k = 0; k * 81 < body.length && !(withProof && k > 0); k++) {
          const got = loadOne(body.subarray(k * 81, k * 81 + 81), withProof ? body.subarray(81) : null, unit, whole);
          if (typeof got === 'string') { if (k === 0) return got; break; }
          stored += byte(got);
          amounts.push(body.readUInt32BE(k * 81 + 8));
        }
        logLoaded(amounts, logUnit(unit));
        return stored + (withProof ? (s.dleq ? '01' : '00') : '') + '9000';
      }
      case 0x31: {
        if (s.locked) return '6986';
        const authority = loadAuthority();
        if (authority) return authority;
        const freed = freeSpent();
        reclaim();
        return byte(freed) + '9000';
      }
      case 0x32: {
        /* SET_CARD: no owner, before the PIN or in the first set-up under it; an owner, the owner's proof over the record. Nothing
         * unspent and nothing owed. A mint of '-' alone is a factory record, on a card that never had a PIN and holds no holder's record. */
        if (s.locked) return '6986';
        let rec = data;
        if (s.owner) {
          const got = ownerProof('set-card', data);
          if (got.sw) return got.sw;
          rec = got.value;
        } else {
          const refused = pinIfSet();
          if (refused) return refused;
          if (s.pinState !== 0 && !s.marks.first) return '6a91';
        }
        if (owed()) return '6a8d';
        if (rec.length < 101) return '6700';
        const mintLen = rec[99];
        if (mintLen === 1 && rec[100] === 0x2d && (s.hadPin || holderRecord())) return '6a80';
        const withDesign = rec.length === 103 + mintLen;
        if (mintLen < 1 || mintLen > MINT_MAX || (rec.length !== 100 + mintLen && !withDesign)) return '6700';
        let design = '';
        if (withDesign) {
          const d = rec.subarray(100 + mintLen, 103 + mintLen);
          if (d.some((v) => v !== 0)) {
            if (!d.every((v) => (v >= 0x41 && v <= 0x5a) || (v >= 0x30 && v <= 0x39))) return '6a80';
            design = Buffer.from(d).toString('latin1');
          }
        }
        if (rec[0] !== 0 && rec[0] !== 1) return '6a80';
        // a new unit turns the limits and the day's counts into it at the rate; a card with a limit and no rate keeps its unit
        let newUnit = rec[0] !== s.record.unit && holderRecord();
        if (newUnit && limitWithNoRate()) return '6a99';
        newUnit = newUnit && s.rate !== 0;
        const refund = rec.subarray(1, 34);
        if (refund[0] === 0) { if (refund.some((v) => v !== 0)) return '6a80'; }
        else if (!isCompressed(refund)) return '6a80';
        // the room the first SET_CARD that gets this far reserves, once
        if (s.paid === null && room.paid) s.paid = freshPaid();
        if (s.dleq === null && room.dleq) s.dleq = Array.from({ length: SLOTS }, () => '');
        if (s.outbox === null && room.outbox) { s.outbox = { status: 0, body: '', desc: null }; s.outStage = { count: 0, outs: [], keyset: null }; }
        if (s.book === null && room.book) s.book = freshBook();
        if (!s.openKeys && room.openKeys) s.openKeys = true;
        s.openings.forEach((x, k) => { if (x.state === 'draft') s.openings[k] = { state: 'empty' }; });
        reclaim();
        if (s.book) s.book.last = 0;
        s.record.unit = rec[0];
        if (newUnit) {
          s.record.limit = turn(s.record.limit); s.spent = turn(s.spent); s.tapLimit = turn(s.tapLimit);
          s.noPinLimit = turn(s.noPinLimit); s.noPinSpent = turn(s.noPinSpent);
        }
        s.record = { set: true, unit: rec[0], limit: s.record.limit, refund: hex(refund), mint: rec.subarray(100, 100 + mintLen).toString('latin1'), design };
        // a new record keeps the clock and the hardest difficulty taken (D203)
        // 3.0: the claim of this first set-up is then one asking (D221)
        if (V30 && !s.owner && s.pinState !== 0) s.tapSetup = true;
        // 3.0 (D212): and whether the chip's key agreement holds a point to the curve, tested last (`curveByAgreement: false`, a chip whose does not)
        if (V30) s.curveByAgreement = o.curveByAgreement !== false;
        return '9000';
      }
      case 0x33: {
        // SET_LIMIT_PIN: a card with no owner in its first set-up, the PIN given, nothing unspent or owed
        if (s.locked) return '6986';
        if (!pinGiven()) return '6982';
        if (s.owner || !s.marks.first) return '6a91';
        if (owed()) return '6a8d';
        if (!limitLength(data.length)) return '6700';
        return writeLimit(data);
      }
      case 0x34: {
        if (s.locked) return '6986';
        if (!s.owner) return '6a90';
        const got = ownerProof('set-limit', data);
        if (got.sw) return got.sw;
        const v = got.value;
        if (!limitLength(v.length)) return '6700';
        // no allowance on a card with no PIN
        if (v.length >= 12 && s.pinState === 0 && v.readUInt32BE(8) !== 0) return '6985';
        return writeLimit(v);
      }
      case 0x36: {
        if (data.length !== 80) return '6700';
        const got = checkHeader(data);
        if (got.sw) return got.sw;
        if (s.marks.first && holdsNothing()) firstAnchor(got);
        else writeHeader(got);
        return u32(s.now) + '9000';
      }
      case 0x37: {
        if (data.length !== 4) return '6700';
        s.told = data.readUInt32BE(0);
        return '9000';
      }
      case 0x38: {
        /* KEYSET_KEYS: P1 0 to 2 teach a keyset's keys under the PIN, held to its ID and kept as the top of a tree of them; P1 3 shows an
         * opening's key to be one of them by its path (from anyone), or binds the opening to another key (the holder's say) */
        if (s.pinState === 0) return '6a97';
        if (p1 === 3) { s.teach = null; return showKey(data); }
        if (p1 > 2) { s.teach = null; return '6a86'; }
        if (!pinGiven()) return '6982';
        if (p1 !== 0 && !s.teach) return '6985';
        if (p1 === 0) {
          s.teach = null;
          if (data.length < 8 || data.length > 8 + TAIL_MOST) return '6700';
          let e = entryOf(hex(data.subarray(0, 8)));
          // (a keyset in no entry is entered at its teaching, as its first piece would enter it; an older file answers 6A88)
          if (e < 0 && !ENTER_AT_TEACH) return '6a88';
          const version = data[0];
          if (version !== 0 && version !== 1) return '6a80';
          if (version === 0 && data.length !== 8) return '6700';
          if (version === 1) {
            const unitTail = e >= 0 ? ((s.book.table[e].state & 1) ? '|unit:usd' : '|unit:sat')
              : (data.length >= 17 && data.subarray(8, 17).toString('latin1') === '|unit:usd' ? '|unit:usd' : '|unit:sat');
            if (data.length < 17 || data.subarray(8, 17).toString('latin1') !== unitTail || (data.length > 17 && data[17] !== 0x7c)) return '6a80';
          }
          let made = 0;
          if (e < 0) {
            const unit = version === 1 && data.subarray(8, 17).toString('latin1') === '|unit:usd' ? 1 : (version === 1 ? 0 : s.record.unit);
            const mayEnter = holderSays();
            const last = s.book.last === 0x80 ? s.record.unit : s.book.last === 0xa0 ? 1 - s.record.unit : -1;
            if (!mayEnter && unit !== s.record.unit && unit !== last) return '6a9d';
            e = freeEntry(mayEnter);
            if (e < 0) { reclaim(); e = freeEntry(mayEnter); if (e < 0) return '6a9c'; }
            /* 3.0 (D220): only the room is held, the keyset's eight bytes in a free entry (state 00, which nothing reads); the
             * entry is made at the end (P1 = 2) with its keys, so that a teaching cut or refused leaves nothing */
            if (V30) { enter(e, hex(data.subarray(0, 8)), 0); made = ENTRY_USED | unit | (mayEnter ? ENTRY_MARK : 0); }
            else enter(e, hex(data.subarray(0, 8)), ENTRY_USED | unit | (mayEnter ? ENTRY_MARK : 0));
          }
          s.teach = { e, version, tail: hex(data.subarray(8)), n: 0, last: 0n, id: [], leaves: [], made };
          return '9000';
        }
        const t = s.teach;
        if (p1 === 1) {
          if (data.length === 0 || data.length > 6 * KEY_WIRE || data.length % KEY_WIRE !== 0) { s.teach = null; return '6700'; }
          for (let at = 0; at < data.length; at += KEY_WIRE) {
            const amount = data.readBigUInt64BE(at);
            if (t.n >= KEYS_MOST || amount <= t.last) { s.teach = null; return '6a80'; }
            if (t.version === 0 && amount !== (t.n === 0 ? 1n : (t.last << 1n) & 0xffffffffffffffffn)) { s.teach = null; return '6a80'; }
            t.last = amount;
            t.leaves.push(hex(sha256(Buffer.concat([Buffer.from([0]), data.subarray(at, at + KEY_WIRE)]))));
            t.id.push(t.version === 0 ? hex(data.subarray(at + 8, at + 41)) : hex(Buffer.from((t.n ? ',' : '') + amount.toString(10) + ':' + hex(data.subarray(at + 8, at + 41)), 'latin1')));
            t.n += 1;
          }
          return '9000';
        }
        // P1 = 2: the ID, held to the keyset's eight bytes, and the top kept
        s.teach = null;
        if (data.length !== 0) return '6700';
        if (t.n === 0) return '6a80';
        const id = byte(t.version) + hex(sha256(Buffer.concat([Buffer.from(t.id.join(''), 'hex'), Buffer.from(t.tail, 'hex')])));
        const entry = s.book.table[t.e];
        if (id.slice(0, 16) !== entry.keyset) return '6a80';
        entry.top = hex(treeTop(t.leaves.map((x) => Buffer.from(x, 'hex'))));
        entry.state |= (t.made || 0) | ENTRY_KEYS;
        return (t.version === 0 ? id.slice(0, 16) : id.slice(0, 66)) + '9000';
      }
      case 0x40: {
        if (p1 > 1) return '6a86';
        if (s.pinState === 0) return '6984';
        // an owner replaced: the PIN is the last owner's too, and is taken again only after the next owner's CHANGE_PIN
        if (s.marks.forget & PIN_OWED) return '6982';
        if (s.pinState === 2 || s.tries === 0) return '6983';
        if (!s.owner) { const wait = waitOwed(); if (wait) return wait; }
        let pin = data;
        if (p1 === 1) {
          // sealed: an envelope that does not open costs a try, as a wrong PIN does
          const got = unseal(0x40, data, true);
          if (got.sw) return got.sw;
          if (got.bad) { countTry(); pinCheck(null); return failPin(); }
          if (got.clear.length !== 9) return '6700';
          pin = unblock(got.clear);
          if (!pin) return '6700';
        }
        if (pin.length < 4 || pin.length > 8) return '6700';
        countTry();
        if (!pinCheck(hex(pin))) return failPin();
        if (s.marks.wrong !== 0) { s.marks.wrong = 0; s.marks.owed = 0; }
        s.verified = true;
        // it arms the allowance only in a time in the field that signed no payment, and only where it was not armed
        // (3.0: the PIN alone arms nothing, D208)
        if (!V30 && !tapSigned() && s.armed !== 1) { s.armed = 1; s.tapArmed = true; }
        return '9000';
      }
      case 0x41: {
        /* SET_PIN: a card with no owner, nothing unspent or owed. A card with a PIN keeps it: a new one wants it given, and on a used
         * card a held tap; a forgotten PIN (blocked, or three wrong tries in a row) is replaced with no PIN asked, and its history goes. */
        if (p1 > 1) return '6a86';
        if (s.locked) return '6986';
        if (s.owner) return '6a91';
        const forgotten = s.pinState === 2 || s.marks.wrong >= 3;
        const first = s.pinState === 0;
        const setUp = !first && !forgotten;
        if (setUp && !pinGiven()) return '6982';
        if (owed()) return '6a8d';
        if (setUp && s.log.taps !== 0) { const refused = held(); if (refused) return refused; }
        let pin = data;
        if (p1 === 1) {
          const got = unseal(0x41, data, true);
          if (got.sw) return got.sw;
          if (got.bad || got.clear.length !== 9) return '6700';
          pin = unblock(got.clear);
          if (!pin) return '6700';
        }
        if (pin.length < 4 || pin.length > 8) return '6700';
        s.pin = hex(pin); s.pinState = 1; s.tries = 3; s.hadPin = true;
        if (first) s.marks.first = true;
        // 3.0: a set-up it begins has no record written under it yet (D221)
        if (first) s.tapSetup = false;
        s.marks.wrong = 0; s.marks.owed = 0;
        if (forgotten) s.marks.forget = FORGET_HISTORY;
        // 3.1 (D232): a card's first PIN stands as given for the selection that set it
        s.verified = V31 && first;
        forgetOwed();
        return '9000';
      }
      case 0x42: {
        // CHANGE_PIN: the owner's proof over the new PIN; any PIN state, any funds; a locked card only where its PIN is blocked
        if (p1 > 1) return '6a86';
        if (s.pinState !== 2 && s.locked) return '6986';
        if (!s.owner) return '6a90';
        let proved = data;
        if (p1 === 1) {
          // sealed under the same sixteen bytes the proof is over: opening it leaves them for the proof
          const open = unseal(0x42, data, false);
          if (open.sw) return open.sw;
          if (open.bad) return '6a91';
          proved = unblock(open.clear);
          if (!proved) return '6700';
        }
        const got = ownerProof('change-pin', proved);
        if (got.sw) return got.sw;
        if (got.value.length < 4 || got.value.length > 8) return '6700';
        s.pin = hex(got.value); s.pinState = 1; s.tries = 3; s.verified = false;
        s.marks.forget &= ~PIN_OWED;
        return '9000';
      }
      case 0x43: {
        /* SET_OWNER: on an owned card the old owner's proof, nothing unspent or owed: a hand-over, a new c, the last owner's history to go.
         * On one with none a claim: the PIN, a holder's record, the first set-up, no payment in this time in the field, nothing unspent or
         * owed, and the same data six askings in a row. */
        if (s.locked) return '6986';
        if (p2 !== 0 || p1 > 1) return '6b00';
        if (p1 === 1) {
          /* The owner's c, sealed to the PIN key Q: E (65) || s XOR block 1 (32) || block 0's first sixteen bytes, block i =
           * SHA-256("CashuCard/c" || i || x(e*Q) || E [|| the 32 sealed bytes, for block 0]). Nothing written; a claim's askings begin again. */
          s.held = { count: 0, mark: 0 };
          if (data.length !== 113) return '6700';
          const E = data.subarray(0, 65), ct = data.subarray(65, 97), tag = data.subarray(97, 113);
          let x;
          try { x = agree(E).subarray(0, 32); } catch (e) { return '6a80'; }
          const block = (i, more) => sha256(Buffer.concat([ascii('CashuCard/c'), Buffer.from([i]), x, E, more || Buffer.alloc(0)]));
          if (!block(0, ct).subarray(0, 16).equals(tag)) return '6a80';
          const b1 = block(1);
          s.ownerS = hex(ct.map((v, k) => v ^ b1[k]));
          return '9000';
        }
        let key = data;
        const replacing = !!s.owner;
        if (replacing) {
          const got = ownerProof('set-owner', data);
          if (got.sw) return got.sw;
          key = got.value;
          if (owed()) return '6a8d';
        } else {
          const authority = loadAuthority();
          if (authority) return authority;
          if (!holderRecord()) return '6a8c';
          if (!s.marks.first) return '6a91';
          if (s.tapPaid) return '6985';
          if (owed()) return '6a8d';
        }
        // the key, an anchor header if sent, and the check of the owner's c if sent: 65, 145, 81 or 161 bytes
        const given = key.length === 81 || key.length === 161;
        const check = given ? key.subarray(key.length - 16) : null;
        if (given) key = key.subarray(0, key.length - 16);
        const anchored = key.length === 145;
        if (key.length !== 65 && !anchored) return '6700';
        if (key[0] !== 4) return '6a80';
        let header = null;
        if (anchored) {
          header = checkHeader(key.subarray(65));
          if (header.sw) return header.sw;
        }
        // the owner's c: the s an envelope gave just before (6985 where none is kept), and its check (6A80), before anything is counted
        if (given) {
          if (!s.ownerS) return '6985';
          if (!sha256(Buffer.concat([ascii('CashuCard/c'), Buffer.from(s.ownerS, 'hex')])).subarray(0, 16).equals(check)) return '6a80';
        }
        if (!replacing) {
          const asked = hex(sha256(key));
          if (s.held.count === 0 || s.claimHash !== asked) { s.claimHash = asked; s.held = { count: 0, mark: 0 }; }
          // 3.0: one asking right after this set-up's record written under its PIN in this time in the field (D221)
          // (3.1, D234 with D236: one asking for a blank card alone: no PIN when the tap began and none ever before it (tapHadPin takes in
          // the persistent hadPin), so a card reset by its PIN in an earlier tap, its field cut after the reset, is held for every asking)
          const hold = holdOn(V30 && s.tapSetup && !(V31 && s.tapHadPin) ? 1 : CLAIM_ASKINGS, 0);
          if (hold) return hold;
        }
        try {
          crypto.createPublicKey({ key: { kty: 'EC', crv: 'P-256', x: key.subarray(1, 33).toString('base64url'), y: key.subarray(33, 65).toString('base64url') }, format: 'jwk' });
        } catch (e) { return '6a80'; }
        if (given) {
          // c = SHA-256("CashuCard/c" || s || n), n the owners' c taken, this one with them
          s.cTaken = stop(s.cTaken + 1);
          s.c = hex(sha256(Buffer.concat([ascii('CashuCard/c'), Buffer.from(s.ownerS, 'hex'), Buffer.from(u32(s.cTaken), 'hex')])));
          s.ownerS = null;
        }
        if (replacing) {
          if (!given) s.c = drawC();
          if (s.outbox) s.outbox.status = 0;
          s.marks.forget = FORGET_HISTORY | FORGET_PLACES | PIN_OWED;
        }
        // a hand-over's anchor, on an empty card, becomes the clock even where it is older (D200)
        if (header && replacing && header.time < s.now) { s.now = header.time; s.headerHash = header.hash; }
        // a claim's anchor is the first set-up's, of an empty card (D204)
        if (header && !replacing) { firstAnchor(header); s.rolls = 0; }
        else if (header) { writeHeader(header); s.rolls = 0; }
        s.owner = hex(key.subarray(0, 65));
        if (!replacing) { s.tapClaimed = true; return '9000'; }
        // a hand-over: nothing the last owner's PIN or grant gave in this tap stands, and its history goes now
        s.verified = false; s.grant = false; s.tapArmed = false; s.tapRead = false;
        forgetOwed();
        return '9000';
      }
      case 0x44: {
        // P1 = 1: the sixteen bytes, the PIN key (33) and the card key's signature over it (64), made once and kept
        if (p1 === 1) {
          if (!s.pinKeySig) s.pinKeySig = sign(sha256(Buffer.concat([ascii('CashuCard/pinkey'), Buffer.from(pinPub, 'hex')])));
          s.nonce = crypto.randomBytes(16).toString('hex');
          return s.nonce + pinPub + s.pinKeySig + '9000';
        }
        if (p1 !== 0) return '6a86';
        if (!s.owner) return '6a90';
        s.nonce = crypto.randomBytes(16).toString('hex');
        return s.nonce + '9000';
      }
      case 0x45: {
        // ALLOW_LOAD: the owner's grant for this tap. It opens no load, and says so: 6200
        if (s.locked) return '6986';
        if (!s.owner) return '6a90';
        const got = ownerProof('load', data);
        if (got.sw) return got.sw;
        if (got.value.length !== 0) return '6700';
        s.grant = true;
        return '6200';
      }
      case 0x50: {
        if (!pinGiven()) return '6982';
        if (p2 !== LOCK_CONFIRM) return '6b00';
        if (s.locked) return '6985';
        const got = ownerProof('lock', data);
        if (got.sw) return got.sw;
        if (got.value.length !== 0) return '6700';
        s.locked = true;
        return '9000';
      }
      case 0x51: {
        if (p1 === 1) {
          // the let-go: one owed opening given up, its piece never loaded
          if (p2 >= CHANGE_MOST) return '6a83';
          let value = data;
          if (s.owner) {
            const got = ownerProof('reset', data);
            if (got.sw) return got.sw;
            if (s.locked && !s.verified) return '6982';
            value = got.value;
          } else {
            const refused = loadAuthority() || held();
            if (refused) return refused;
          }
          if (value.length !== 1) return '6700';
          if (value[0] !== p2) return '6b00';
          const x = s.openings[p2];
          if (x.state !== 'pending') return '6a88';
          if (onCard(x.nonce) >= 0) { s.openings[p2] = { state: 'empty' }; return '6a94'; }
          logEntry('any').flags |= 0x10;
          s.openings[p2] = { state: 'empty' };
          s.tapOpen = true;
          return '9000';
        }
        if (p1 !== 0 || p2 !== RESET_CONFIRM) return '6b00';
        let value = data;
        if (s.owner) {
          const got = ownerProof('reset', data);
          if (got.sw) return got.sw;
          value = got.value;
        } else {
          // a card with no owner: its PIN given in a held tap, then sixty askings of the same command
          const refused = loadAuthority() || held();
          if (refused) return refused;
        }
        // nothing, or an anchor header (80): the clock it is reset to, even where it is older (D200)
        if (value.length !== 0 && value.length !== 80) return '6700';
        if (s.locked && !s.verified) return '6982';
        if (owed()) return '6a8d';
        let anchor = null;
        if (value.length === 80) {
          anchor = checkHeader(value);
          if (anchor.sw) return anchor.sw;
        }
        if (!s.owner) { const hold = holdOn(RESET_ASKINGS, HELD_RESET); if (hold) return hold; }
        // the card as out of its packet: it keeps its clock's time, the installation, its generation (one more), the PIN's marks
        freeSpent();
        if (s.dleq) s.dleq = s.dleq.map(() => '');
        if (s.outStage) s.outStage = { count: 0, outs: [], keyset: null };
        forget();
        s.openings = freshOpenings();
        if (s.book) s.book = freshBook();
        s.record = freshRecord();
        s.headerHash = '00'.repeat(32); s.rolls = 0; s.budget = 0; s.armed = 0; s.rate = 0; s.noPinStart = 0; s.noPinDay = 0;
        s.windowStart = 0; s.spent = 0; s.tapLimit = 0; s.noPinLimit = 0; s.noPinSpent = 0;
        s.pinKeySig = null;
        s.c = drawC();
        // the anchor, in a transaction of its own after the record is cleared: the clock, and the hardest where it is harder
        if (anchor) {
          s.now = anchor.time;
          if (s.hardest === 0 || targetOf(anchor.bits) < targetOf(s.hardest)) s.hardest = anchor.bits;
          s.headerHash = anchor.hash;
        }
        // a certified card keeps the key its certificate names, and its paid list
        const certified = !!(s.cert && s.cert.sealed);
        if (!certified) {
          priv = nextKey || crypto.randomBytes(32).toString('hex');
          pub = pubOf(priv);
        }
        pinPriv = nextPinKey || crypto.randomBytes(32).toString('hex');
        pinPub = pubOf(pinPriv);
        nextKey = null; nextPinKey = null; nextChange = null;
        s.locked = false; s.pinState = 0; s.owner = null; s.tagOff = false; s.marks.forget = 0;
        if (!certified && s.paid) { s.paid.next = 0; s.paid.round = false; }
        s.pin = null; s.tries = 3;
        s.verified = false; s.grant = false; s.tapOpen = false;
        if (s.tapPaid) s.paidThenReset = true;
        s.tapArmed = false; s.tapRead = false;
        return '9000';
      }
      case 0x52: {
        if (p1 > 1 || p2 !== 0) return '6b00';
        if (s.locked) return '6986';
        const got = ownerProof('tag', data);
        if (got.sw) return got.sw;
        if (got.value.length !== 1) return '6700';
        if (got.value[0] !== p1) return '6b00';
        s.tagOff = p1 === 1;
        return '9000';
      }
      case 0x53: {
        /* REFRESH: the owner's proof over a block header; P1 = 1 on a card with no owner, the header alone under the PIN in a held tap.
         * The owner's back form: the header and 01, both under the proof: the clock goes back to an older header, and the day's window and
         * the day of loads that began after it begin again at it, keeping what they counted (D201, D203). */
        if (p1 > 1) return '6b00';
        let header = data;
        let back = false;
        if (p1 === 1) {
          if (s.owner) return '6a91';
          const refused = loadAuthority() || held();
          if (refused) return refused;
        } else {
          const got = ownerProof('refresh', data);
          if (got.sw) return got.sw;
          header = got.value;
          if (header.length === 81) {
            if (header[80] !== 1) return '6700';
            back = true;
            header = header.subarray(0, 80);
          }
        }
        if (header.length !== 80) return '6700';
        const h = checkHeader(header);
        if (h.sw) return h.sw;
        if (back && h.time < s.now) {
          s.now = h.time;
          s.headerHash = h.hash;
          if (s.windowStart > h.time) s.windowStart = h.time;
          if (s.marks.loadDay > h.time) s.marks.loadDay = h.time;
        } else writeHeader(h);
        s.rolls = 0;
        return u32(s.now) + '9000';
      }
      case 0x54: {
        /* CERT_WRITE: the certificate's container written in pieces (P1 = 0: the offset and 1 to 240 bytes) and sealed (P1 = 1: the
         * length and the container's SHA-256), on a card that never had a PIN, with no owner and nothing on it. The seal holds it to its
         * form and to the card key. */
        if ((p1 !== 0 && p1 !== 1) || p2 !== 0) return '6a86';
        if ((s.cert && s.cert.sealed) || s.hadPin) return '6985';
        if (s.owner) return '6a91';
        if (owed()) return '6a8d';
        const n = data.length - 2;
        if (p1 === 0 ? (n < 1 || n > CERT_PAGE_IN) : n !== 32) return '6700';
        const at = data.readInt16BE(0);
        if (at < 0 || at > CERT_MOST - n + p1 * 32) return '6a83';
        if (!s.cert && room.cert) s.cert = { data: '00'.repeat(CERT_MOST), sealed: false, length: 0 };
        if (!s.cert) return '6a84';
        if (p1 === 0) {
          s.cert.data = s.cert.data.slice(0, at * 2) + hex(data.subarray(2)) + s.cert.data.slice((at + n) * 2);
          return '9000';
        }
        const box = Buffer.from(s.cert.data, 'hex');
        if (!sha256(box.subarray(0, at)).equals(data.subarray(2, 34))) return '6a80';
        if (!box.subarray(0, 9).equals(Buffer.concat([ascii('CCP-CERT'), Buffer.from([1])]))) return '6a80';
        let q = 10;
        if (box[9] === 1) {
          if (hex(box.subarray(10, 43)) !== pub) return '6a80';
          q += 33;
        } else if (box[9] === 2) {
          let index = box.readUInt16BE(10);
          const depth = box.readInt8(12);
          if (depth < 0 || depth > CERT_DEEPEST) return '6a80';
          let cur = sha256(Buffer.concat([Buffer.from([0]), ascii('CashuCard/cert-leaf/1'), Buffer.from(pub, 'hex')]));
          q = 13;
          for (let h = 0; h < depth; h++) {
            const sib = box.subarray(q, q + 32);
            cur = (index & 1) ? node(sib, cur) : node(cur, sib);
            index = (index >> 1) & 0x7fff;
            q += 32;
          }
          if (index !== 0 || !box.subarray(q, q + 32).equals(cur)) return '6a80';
          q += 32;
        } else return '6a80';
        // the statement, the signature and the chain: each its length and its bytes, the last ending at the length given
        for (let k = 0; k < 3; k++) {
          if (q > at - 2) return '6a80';
          const part = box.readInt16BE(q);
          q += 2;
          if (part < 0 || part > at - q) return '6a80';
          q += part;
        }
        if (q !== at) return '6a80';
        s.cert.length = at;
        s.cert.sealed = true;
        return '9000';
      }
      default: return '6d00';
    }
  }

  /* KEYSET_KEYS P1 = 3: an opening's key shown to be one of its keyset's keys: the opening (1), the leaf's index (1), the depth (1),
   * the path (32 a height), and to bind the opening to another key, that key (33), and to move it to another keyset as well, that keyset (8). */
  function showKey(data) {
    if (data.length < 3) return '6700';
    const k = data[0];
    if (k >= CHANGE_MOST) return '6a83';
    const x = s.openings[k];
    if (x.state !== 'pending') return '6a88';
    const depth = data[2];
    const given = 3 + depth * 32;
    const more = data.length - given;
    const other = more !== 0;
    if (depth > PATH_MOST || (other && more !== 33 && more !== 41)) return '6700';
    const was = entryOf(x.keyset);
    const e = more === 41 ? entryOf(hex(data.subarray(given + 33, given + 41))) : was;
    if (was < 0 || e < 0 || (s.book.table[e].state & ENTRY_KEYS) === 0) return '6a9f';
    if (((s.book.table[e].state ^ s.book.table[was].state) & 1) !== 0) return '6a9b';
    if (other) {
      if (!pinGiven()) return '6982';
      const refused = say();
      if (refused) return refused;
      if (tapSigned()) return '6985';
    }
    const key = other ? hex(data.subarray(given, given + 33)) : x.K;
    // the leaf: 00 || the amount in eight bytes || the key
    let cur = sha256(Buffer.from('00' + '00000000' + u32(x.amount) + key, 'hex'));
    const index = data[1];
    for (let i = 0; i < depth; i++) {
      const path = data.subarray(3 + i * 32, 3 + i * 32 + 32);
      cur = ((index >> i) & 1) ? node(path, cur) : node(cur, path);
    }
    if (hex(cur) !== s.book.table[e].top) return '6a80';
    if (other) { x.K = key; x.keyset = s.book.table[e].keyset; }
    x.shown = true;
    return '9000';
  }

  const tapState = { verified: false, nonce: null, grant: false, selected: false, all: null, allNet: 0, teach: null, held: { count: 0, mark: 0 }, claimHash: null, ownerS: null,
    tapOpen: false, tapPaid: false, paidThenReset: false, tapArmed: false, tapClaimed: false, tapRead: false, told: 0, lastList: null, opener: false, tapSetup: false,
    tapBegun: false, tapHadPin: false };
  const hex64 = (h, what) => {
    const v = String(h).toLowerCase();
    if (!/^[0-9a-f]{64}$/.test(v)) throw new Error(what + ' is 32 bytes');
    return v;
  };
  return {
    // the card's key now (compressed hex), and the key a PIN is sealed to
    get key() { return pub; },
    get pinKey() { return pinPub; },
    state: s,
    sent,
    /* An APDU in, the answer out, both hex. Rejects once the card has left. */
    send(apdu) {
      if (gone) return Promise.reject(new Error('the card is not there'));
      if (leaveIn === 0) { gone = true; return Promise.reject(new Error('the card is not there')); }
      if (leaveIn > 0) leaveIn -= 1;
      const a = String(apdu).toLowerCase();
      if (leaveAt && a.slice(0, 2) === 'b0' && a.slice(2, 4) === leaveAt.ins) {
        leaveAt.nth -= 1;
        if (leaveAt.nth <= 0) { gone = true; leaveAt = null; return Promise.reject(new Error('the card is not there')); }
      }
      sent.push(a);
      if (signAt && a.slice(0, 4) === 'b024') {
        const before = signAt.lose ? null : JSON.stringify(s);
        const got = answer(a);
        if (got.length === 132 && got.slice(-4) === '9000') {
          signAt.nth -= 1;
          if (signAt.nth <= 0) {
            // the signing SIGN: its answer lost, or (it left as the command came) nothing of it done
            if (before !== null) Object.keys(s).forEach((k) => { delete s[k]; }), Object.assign(s, JSON.parse(before));
            gone = true; signAt = null;
            return Promise.reject(new Error('the card is not there'));
          }
        }
        return Promise.resolve(got);
      }
      if (loseAt && a.slice(0, 2) === 'b0' && a.slice(2, 4) === loseAt.ins) {
        loseAt.nth -= 1;
        if (loseAt.nth <= 0) { answer(a); gone = true; loseAt = null; return Promise.reject(new Error('the card is not there')); }
      }
      return Promise.resolve(answer(a));
    },
    /* The card is taken away and brought back: a new time in the field, and nothing of the last tap. */
    tap() { gone = false; leaveIn = -1; leaveAt = null; loseAt = null; signAt = null; Object.assign(s, JSON.parse(JSON.stringify(tapState))); },
    /* It leaves just as the `nth` command of this instruction (two hex digits) is sent, which is not answered. */
    leaveBefore(ins, nth) { leaveAt = { ins: String(ins).toLowerCase(), nth: nth || 1 }; },
    /* (Cashu Card 2.3: every payment waits its floor, so its signature is not its first SPEND_ALL_SIGN.) It leaves as it answers the
     * `nth` SPEND_ALL_SIGN that signs: it has signed and burned, and nobody hears. And it leaves just as that one is sent: not answered,
     * nothing of it done (the "not yet" answers before it were). */
    loseSignature(nth) { signAt = { nth: nth || 1, lose: true }; },
    leaveAtSignature(nth) { signAt = { nth: nth || 1, lose: false }; },
    /* It leaves as it answers the `nth` command of this instruction: the card has done what was asked, and nobody hears. */
    loseAnswerOf(ins, nth) { loseAt = { ins: String(ins).toLowerCase(), nth: nth || 1 }; },
    /* It leaves the field after `n` more commands have been answered. */
    leaveAfter(n) { leaveIn = n; },
    /* Another card with this one's keys and everything on it as it is now: what a copied card would be. */
    copy() {
      const twin = makeCard({ legacy: o.legacy, teachNoEntry: o.teachNoEntry, version: V31 ? '3.1' : V30 ? '3.0' : '2.3', answerVersion: o.answerVersion, curveByAgreement: o.curveByAgreement, window: o.window, key: priv, pinKey: pinPriv, c: s.c, install: s.install, floorBits: FLOOR_BITS, room });
      Object.assign(twin.state, JSON.parse(JSON.stringify(s)), JSON.parse(JSON.stringify(tapState)));
      return twin;
    },
    setNonce(nonceHex) { s.nonce = String(nonceHex).toLowerCase(); },
    // the private keys (32 bytes, hex) the next RESET_CARD gives it, in place of random ones, and the c it draws then: what a recording needs
    setNewKey(privHex, pinPrivHex, cHex) {
      nextKey = hex64(privHex, 'a key');
      if (pinPrivHex !== undefined && pinPrivHex !== null) nextPinKey = hex64(pinPrivHex, 'a key');
      if (cHex !== undefined && cHex !== null) nextC = hex64(cHex, 'c');
    },
    /* The c the card draws next, at a RESET_CARD or at a SET_OWNER that replaces an owner (32 bytes, hex). */
    setNextC(cHex) { nextC = hex64(cHex, 'c'); },
    /* The next change the card makes for itself has this nonce and this blinding factor (32 bytes each, as hex). */
    setChange(nonceHex, rHex) {
      const nonce = String(nonceHex).toLowerCase(), r = String(rHex).toLowerCase();
      if (!/^[0-9a-f]{64}$/.test(nonce) || !/^[0-9a-f]{64}$/.test(r)) throw new Error('a change is made of a nonce and a blinding factor of 32 bytes each');
      if (BigInt('0x' + r) === 0n || BigInt('0x' + r) >= CURVE_N) throw new Error('a blinding factor is under the curve’s order and not zero');
      nextChange = { nonce, r };
    },
    /* Every keyset entry in use marked taught (the top of its keys' tree is not written): a test that has no keys to teach. */
    markTaught() { if (s.book) s.book.table.forEach((x) => { if (x.state & ENTRY_USED) x.state |= ENTRY_KEYS; }); },
    /* Opening k's key marked shown to be one of its keyset's keys: a test that has no path to show. */
    markShown(k) { if (s.openings[k] && s.openings[k].state !== 'empty') s.openings[k].shown = true; },
    groupKeys: (date) => Object.assign({}, groupKeys(Number(date) >>> 0)),
    secretOf: (i) => secretOf(s.slots[i]),
    format: 4,
    protocol: V31 ? '3.1' : V30 ? '3.0' : '2.3',
    // 3.0: the next SPEND_ALL_SIGN that would sign answers 6F00 instead, nothing burned (D207)
    failSignature() { failNext = true; },
    built: V31 ? '3.1' : V30 ? '3.0' : BUILT,
    balance: () => s.slots.reduce((a, x) => (x.status === 1 ? a + amountOf(x) : a), 0),
  };
}

/* What a reader does to seal a PIN for the card (VERIFY_PIN, SET_PIN, CHANGE_PIN with P1 = 1): the card's PIN key (33 hex), the
 * sixteen bytes GET_NONCE P1 = 1 gave, the instruction it is for, the clear data (hex), and the sender's one-message scalar
 * (64 hex, random where not given). Answers E (65) || the data under the keystream || the tag (16), as hex. */
function seal(pinKey, nonce, ins, clearHex, ephHex) {
  const dh = crypto.createECDH('secp256k1');
  dh.setPrivateKey(Buffer.from(ephHex || crypto.randomBytes(32).toString('hex'), 'hex'));
  const E = dh.getPublicKey(null, 'uncompressed');
  const shared = dh.computeSecret(Buffer.from(pinKey, 'hex'));
  const clear = Buffer.from(clearHex, 'hex');
  const block = (i, more) => sha256(Buffer.concat([ascii('CashuCard/seal'), Buffer.from([i]), shared, E, Buffer.from(nonce, 'hex'),
    Buffer.from([typeof ins === 'string' ? parseInt(ins, 16) : ins]), more || Buffer.alloc(0)]));
  const ct = Buffer.alloc(clear.length);
  for (let at = 0; at < clear.length; at += 32) {
    const ks = block(1 + at / 32);
    for (let k = 0; k < 32 && at + k < clear.length; k++) ct[at + k] = clear[at + k] ^ ks[k];
  }
  return hex(Buffer.concat([E, ct, block(0, ct).subarray(0, 16)]));
}

module.exports = { makeCard, seal, AID, VERSION, VERSION_30, VERSION_31, OPENER_AID, BUILT };
