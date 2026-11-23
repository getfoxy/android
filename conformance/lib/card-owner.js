'use strict';
/* card-owner.js — a card's owner key, as Android answers it
 * (app/src/main/java/io/islandbitcoin/foxy/keychain/CardOwner.kt, a port of
 * iOS's CardOwner in Foxy/Keychain/NUT13.swift at the pin), in Node's own crypto,
 * so the fake host answers cardOwnerKey and cardOwnerSign with real keys and
 * signatures and refuses what the phone refuses, with the same words. The signed
 * time (cardTime) is gone at Build 26: a card's clock is the block headers it is
 * shown. And the shapes of the keeper's yes (cardOwnerApprove, Build 26:
 * CardOwner.approval), which Android does not ask yet.
 *
 * The owner key (Build 27, a Cashu Card of 2.3): d = HMAC-SHA256(key = the 64-byte BIP-39 seed,
 * "CashuCard/owner" || 0x00 || the card's compressed key [|| counter]) mod n, P-256.
 * The proof: ECDSA P-256 / SHA-256, DER, over "CashuCard/" + label || nonce || value,
 * for seven labels only, each with its value shape. And the card's c from the words
 * (cardOwnerC, CardOwnerC.kt): s = HMAC-SHA256(seed, "CashuCard/c" || 00 || the card's key),
 * sealed to its PIN key, its check, and c = SHA-256("CashuCard/c" || s || n).
 */
const crypto = require('crypto');

const N = BigInt('0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551');
const NONCE_LENGTH = 16;
const MOST_VALUE_BYTES = 180;
const LABELS = ['change-pin', 'set-limit', 'set-owner', 'set-card', 'load', 'reset', 'refresh'];


/* Hex of either case, every character a hex digit, an even count; else null. */
function hexBytes(text) {
  if (typeof text !== 'string' || text.length % 2 || !/^[0-9a-fA-F]*$/.test(text)) return null;
  return Buffer.from(text, 'hex');
}
const utf8 = (s) => Buffer.byteLength(s, 'utf8');

function isCardKey(key) { return key.length === 33 && (key[0] === 2 || key[0] === 3); }

/* cardOwnerKey's {key}: 66 hex characters for 33 bytes starting 02 or 03. */
function cardKey(text) {
  if (typeof text !== 'string' || utf8(text) !== 66) return null;
  const key = hexBytes(text);
  return key && isCardKey(key) ? key : null;
}

function accepts(label, v) {
  switch (label) {
    case 'change-pin': return v.length >= 4 && v.length <= 8 && [...v].every((b) => b >= 0x30 && b <= 0x39);
    // 13: and the rollover budget (1 to 30), 17: and the rate, 18: and the no-PIN window's switch (Cashu Card 2.3)
    case 'set-limit': return [4, 8, 12, 13, 17, 18].includes(v.length) && (v.length < 13 || (v[12] >= 1 && v[12] <= 30)) && (v.length !== 18 || v[17] <= 1);
    // the key, and an anchor header (80), and the next owner's c check (16)
    case 'set-owner': return [65, 145, 81, 161].includes(v.length) && v[0] === 4;
    case 'refresh': return v.length === 80 || (v.length === 81 && v[80] === 1);
    case 'set-card': {
      if (v.length < 100) return false;
      if (v[34] !== 4 && [...v.subarray(34, 99)].some((b) => b !== 0)) return false;
      const mint = v[99];
      if (!(mint >= 1 && mint <= 77)) return false;
      if (v.length === 100 + mint) return true;
      // or the card's design after the mint: three capital letters or digits, or three zeros
      if (v.length !== 103 + mint) return false;
      const design = [...v.subarray(100 + mint)];
      return design.every((b) => b === 0) || design.every((b) => (b >= 0x41 && b <= 0x5a) || (b >= 0x30 && b <= 0x39));
    }
    case 'load': return v.length === 0;
    // or the let-go of one opening of change, its number 0 to 7 (card software 1.22, Build 26)
    case 'reset': return v.length === 0 || (v.length === 1 && v[0] <= 7) || v.length === 80;
    default: return false;
  }
}

/* cardOwnerSign's {key, label, nonce, value}, or null for anything else. */
function signRequest(m) {
  const key = cardKey(m.key);
  if (!key || typeof m.label !== 'string' || !LABELS.includes(m.label)) return null;
  if (typeof m.nonce !== 'string' || utf8(m.nonce) !== 2 * NONCE_LENGTH) return null;
  const nonce = hexBytes(m.nonce);
  if (!nonce || nonce.length !== NONCE_LENGTH) return null;
  if (typeof m.value !== 'string' || utf8(m.value) > 2 * MOST_VALUE_BYTES) return null;
  const value = hexBytes(m.value);
  if (!value || !accepts(m.label, value)) return null;
  // set-card's refund index, where given (Build 26): a whole number 0 to 2^31 - 1, a lock key's index
  let refundIndex;
  if (m.refundIndex !== undefined) {
    const n = m.refundIndex;
    if (m.label !== 'set-card' || typeof n !== 'number' || !Number.isInteger(n) || n < 0 || n >= 2 ** 31) return null;
    refundIndex = n;
  }
  return { key, label: m.label, nonce, value, refundIndex };
}

/* The BIP-39 seed of a phrase (no passphrase). */
function seedOf(words) {
  return crypto.pbkdf2Sync(Buffer.from(words.normalize('NFKD'), 'utf8'), Buffer.from('mnemonic', 'utf8'), 2048, 64, 'sha512');
}

/* d for a seed and a card's key, 32 bytes. */
function scalar(seed, key) {
  for (let counter = 0; counter < 256; counter++) {
    const parts = [Buffer.from('CashuCard/owner'), Buffer.from([0]), key];
    if (counter > 0) parts.push(Buffer.from([counter]));
    const h = BigInt('0x' + crypto.createHmac('sha256', seed).update(Buffer.concat(parts)).digest('hex'));
    const d = h % N;
    if (d !== 0n) return Buffer.from(d.toString(16).padStart(64, '0'), 'hex');
  }
  return null;
}

function publicKey(d) {
  const ecdh = crypto.createECDH('prime256v1');
  ecdh.setPrivateKey(d);
  return ecdh.getPublicKey(null, 'uncompressed');
}

const b64u = (b) => Buffer.from(b).toString('base64url');
function sign(d, message) {
  const pub = publicKey(d);
  const key = crypto.createPrivateKey({ format: 'jwk', key: { kty: 'EC', crv: 'P-256', d: b64u(d), x: b64u(pub.subarray(1, 33)), y: b64u(pub.subarray(33)) } });
  return crypto.sign('sha256', message, { key, dsaEncoding: 'der' });
}
function verify(pubHex, message, sigHex) {
  try {
    const pub = Buffer.from(pubHex, 'hex');
    if (pub.length !== 65 || pub[0] !== 4) return false;
    const key = crypto.createPublicKey({ format: 'jwk', key: { kty: 'EC', crv: 'P-256', x: b64u(pub.subarray(1, 33)), y: b64u(pub.subarray(33)) } });
    return crypto.verify('sha256', message, { key, dsaEncoding: 'der' }, Buffer.from(sigHex, 'hex'));
  } catch (e) {
    return false;
  }
}

function message(label, nonce, value) { return Buffer.concat([Buffer.from('CashuCard/' + label), nonce, value]); }

/* The bridge's answers, as [text, error]; `seed` null: no seed is saved. */
function ownerKey(m, seed) {
  const key = cardKey(m.key);
  if (!key) return [null, 'bad request'];
  if (!seed) return [null, 'no seed'];
  return [JSON.stringify({ pub: publicKey(scalar(seed, key)).toString('hex') }), null];
}
function ownerSign(m, seed) {
  const r = signRequest(m);
  if (!r) return [null, 'bad request'];
  if (!seed) return [null, 'no seed'];
  return [JSON.stringify({ sig: sign(scalar(seed, r.key), message(r.label, r.nonce, r.value)).toString('hex') }), null];
}

/* cardOwnerApprove's body, as CardOwner.approval reads it (NUT13.swift, Build 26), or null: a label but load; `card`
 * a card key where given; `lift` true only, and only with reset, set-card or set-limit; change-pin, reset and set-owner
 * a `value` of that label's shape (set-owner a point on P-256); set-card a `mint` of 1 to 80 printable ASCII, `units`
 * one or two of "sat" and "usd", and `keep` only with a `card`; set-limit one to three of "day", "tap" and "noPin", each
 * once, and `off` those of them set to no limit, or none with `lift`. Only the shape: the yes itself is the keeper's. */
function approval(m) {
  const label = m && m.label;
  if (typeof label !== 'string' || !LABELS.includes(label) || label === 'load' || label === 'refresh') return null;
  if (m.card !== undefined && !cardKey(m.card)) return null;
  if (m.lift !== undefined && !(m.lift === true && ['reset', 'set-card', 'set-limit'].includes(label))) return null;
  if (label === 'change-pin' || label === 'reset' || label === 'set-owner') {
    if (typeof m.value !== 'string' || utf8(m.value) > 2 * MOST_VALUE_BYTES) return null;
    const v = hexBytes(m.value);
    if (!v || !accepts(label, v)) return null;
    if (label === 'set-owner' && !isP256(v)) return null;
    // a yes to a reset: the whole reset or one opening's let-go, never the 80 bytes a reset can carry (iOS 64b732e3, H4)
    if (label === 'reset' && v.length > 1) return null;
    return { label, value: v };
  }
  if (label === 'set-card') {
    if (typeof m.mint !== 'string' || m.mint.length < 1 || utf8(m.mint) > 77 || !/^[!-~]+$/.test(m.mint)) return null;
    if (m.units !== undefined && !(Array.isArray(m.units) && m.units.length >= 1 && m.units.length <= 2 && m.units.every((u) => u === 'sat' || u === 'usd'))) return null;
    if (m.keep === true && m.card === undefined) return null;
    return { label, mint: m.mint };
  }
  // set-limit; `rate` (Build 27): a whole number of sats per dollar, 100 to 20,000 ($1,000,000 to $5,000 for one bitcoin, iOS f54e2b2a),
  // and with no figures the rate alone
  const whole = (n) => typeof n === 'number' && Number.isInteger(n) && n >= 0 && n < 2 ** 32;
  if (m.rate !== undefined && !(whole(m.rate) && m.rate >= 100 && m.rate <= 20000)) return null;
  if (m.rate !== undefined && m.figures === undefined) {
    return (m.lift === undefined && m.off === undefined && m.numbers === undefined && m.unit === undefined) ? { label, rate: m.rate } : null;
  }
  // `off` (a935dcbb): those of the figures set to no limit, each one of them, once, and never with the lift alone
  if (m.lift === true && m.figures === undefined) return m.off === undefined ? { label, lift: true } : null;
  const f = m.figures;
  if (!Array.isArray(f) || !f.length || f.length > 3 || new Set(f).size !== f.length || !f.every((x) => ['day', 'tap', 'noPin'].includes(x))) return null;
  if (m.off !== undefined && !(Array.isArray(m.off) && m.off.length <= f.length && new Set(m.off).size === m.off.length && m.off.every((x) => f.includes(x)))) return null;
  // `numbers` (Build 27): the number each figure set is set to, and no other, 0 exactly where named in `off`; `unit` sat or usd
  const n = m.numbers;
  if (!n || typeof n !== 'object' || Array.isArray(n) || Object.keys(n).length !== f.length) return null;
  if (!f.every((x) => whole(n[x]) && ((n[x] === 0) === (m.off || []).includes(x)))) return null;
  if (m.unit !== 'usd' && m.unit !== 'sat') return null;
  return m.off && m.off.length ? { label, figures: f, off: m.off, numbers: n } : { label, figures: f, numbers: n };
}

/* A P-256 public key, uncompressed (CardOwner.isOwnerKey). */
function isP256(v) {
  try { crypto.createPublicKey({ key: { kty: 'EC', crv: 'P-256', x: v.subarray(1, 33).toString('base64url'), y: v.subarray(33, 65).toString('base64url') }, format: 'jwk' }); return true; } catch (e) { return false; }
}

/* cardOwnerC (Build 27, CardOwnerC.kt): s, never answered; the envelope sealed to a PIN key; the check; c of an n. */
const C_LABEL = Buffer.from('CashuCard/c');
function ownerS(seed, key) { return crypto.createHmac('sha256', seed).update(Buffer.concat([C_LABEL, Buffer.from([0]), key])).digest(); }
function ownerC(s, n) { const b = Buffer.alloc(4); b.writeUInt32BE(n); return crypto.createHash('sha256').update(Buffer.concat([C_LABEL, s, b])).digest(); }
function cCheck(s) { return crypto.createHash('sha256').update(Buffer.concat([C_LABEL, s])).digest().subarray(0, 16); }
function envelope(s, pinKey, e) {
  const ecdh = crypto.createECDH('secp256k1');
  if (e) ecdh.setPrivateKey(e); else ecdh.generateKeys();
  const E = ecdh.getPublicKey(null, 'uncompressed');
  const x = ecdh.computeSecret(pinKey);
  const block = (i, more) => crypto.createHash('sha256').update(Buffer.concat([C_LABEL, Buffer.from([i]), x, E, more])).digest();
  const one = block(1, Buffer.alloc(0));
  const sealed = Buffer.from(s.map((b, i) => b ^ one[i]));
  return Buffer.concat([E, sealed, block(0, sealed).subarray(0, 16)]);
}
/* The bridge's answer to cardOwnerC: the shapes CardOwnerC.cRequest takes. The PIN key's BIP-340 signature by the card key
 * is held to its shape here (128 hex) and checked by the Kotlin (CardOwnerCTest), Node having no BIP-340 of its own. */
function ownerCAnswer(m, seed) {
  const key = cardKey(m.key);
  if (!key) return [null, 'bad request'];
  const has = (k) => m[k] !== undefined;
  let shape;
  if (has('n')) shape = (!has('c') && !has('pinKey') && !has('pinSig') && Number.isInteger(m.n) && m.n >= 1 && m.n <= 256) ? 'derive' : null;
  else if (typeof m.c === 'string') shape = (!has('pinKey') && !has('pinSig') && /^[0-9a-fA-F]{64}$/.test(m.c)) ? 'find' : null;
  else shape = (!has('c') && cardKey(m.pinKey) && typeof m.pinSig === 'string' && /^[0-9a-fA-F]{128}$/.test(m.pinSig)) ? 'seal' : null;
  if (!shape) return [null, 'bad request'];
  if (!seed) return [null, 'no seed'];
  const s = ownerS(seed, key);
  if (shape === 'derive') return [JSON.stringify({ c: ownerC(s, m.n).toString('hex') }), null];
  if (shape === 'find') {
    const c = Buffer.from(m.c, 'hex');
    for (let n = 1; n <= 256; n++) if (ownerC(s, n).equals(c)) return [JSON.stringify({ n }), null];
    return [JSON.stringify({ n: 0 }), null];
  }
  return [JSON.stringify({ envelope: envelope(s, cardKey(m.pinKey)).toString('hex'), check: cCheck(s).toString('hex') }), null];
}

module.exports = {
  ownerS, ownerC, cCheck, envelope, ownerCAnswer,
  N, LABELS, cardKey, signRequest, seedOf, scalar, publicKey, sign, verify, message,
  ownerKey, ownerSign, approval, accepts, isP256,
};
