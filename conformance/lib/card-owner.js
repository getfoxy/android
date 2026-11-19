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
 * The owner key: d = HMAC-SHA256(key = the 64-byte BIP-39 seed,
 * "FoxyCard/owner" || 0x00 || the card's compressed key [|| counter]) mod n, P-256.
 * The proof: ECDSA P-256 / SHA-256, DER, over "FoxyCard/" + label || nonce || value,
 * for six labels only, each with its value shape.
 */
const crypto = require('crypto');

const N = BigInt('0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551');
const NONCE_LENGTH = 16;
const MOST_VALUE_BYTES = 180;
const LABELS = ['change-pin', 'set-limit', 'set-owner', 'set-card', 'load', 'reset'];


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
    // 16: and the rate, sats per dollar, for a card of software 1.23 (Build 26)
    case 'set-limit': return v.length === 4 || v.length === 8 || v.length === 12 || v.length === 16;
    case 'set-owner': return v.length === 65 && v[0] === 4;
    case 'set-card': {
      if (v.length < 100) return false;
      if (v[34] !== 4 && [...v.subarray(34, 99)].some((b) => b !== 0)) return false;
      const mint = v[99];
      if (mint >= 1 && mint <= 80 && v.length === 100 + mint) return true;
      // or the card's design after the mint (Build 26): three capital letters or digits, or three zeros, after a mint of 77 at most
      if (!(mint >= 1 && mint <= 77 && v.length === 103 + mint)) return false;
      const design = [...v.subarray(100 + mint)];
      return design.every((b) => b === 0) || design.every((b) => (b >= 0x41 && b <= 0x5a) || (b >= 0x30 && b <= 0x39));
    }
    case 'load': return v.length === 0;
    // or the let-go of one opening of change, its number 0 to 7 (card software 1.22, Build 26)
    case 'reset': return v.length === 0 || (v.length === 1 && v[0] <= 7);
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
    const parts = [Buffer.from('FoxyCard/owner'), Buffer.from([0]), key];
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

function message(label, nonce, value) { return Buffer.concat([Buffer.from('FoxyCard/' + label), nonce, value]); }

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
  if (typeof label !== 'string' || !LABELS.includes(label) || label === 'load') return null;
  if (m.card !== undefined && !cardKey(m.card)) return null;
  if (m.lift !== undefined && !(m.lift === true && ['reset', 'set-card', 'set-limit'].includes(label))) return null;
  if (label === 'change-pin' || label === 'reset' || label === 'set-owner') {
    if (typeof m.value !== 'string' || utf8(m.value) > 2 * MOST_VALUE_BYTES) return null;
    const v = hexBytes(m.value);
    if (!v || !accepts(label, v)) return null;
    if (label === 'set-owner' && !isP256(v)) return null;
    return { label, value: v };
  }
  if (label === 'set-card') {
    if (typeof m.mint !== 'string' || m.mint.length < 1 || utf8(m.mint) > 80 || !/^[!-~]+$/.test(m.mint)) return null;
    if (m.units !== undefined && !(Array.isArray(m.units) && m.units.length >= 1 && m.units.length <= 2 && m.units.every((u) => u === 'sat' || u === 'usd'))) return null;
    if (m.keep === true && m.card === undefined) return null;
    return { label, mint: m.mint };
  }
  // set-limit; `off` (a935dcbb): those of the figures set to no limit, each one of them, once, and never with the lift alone
  if (m.lift === true && m.figures === undefined) return m.off === undefined ? { label, lift: true } : null;
  const f = m.figures;
  if (!Array.isArray(f) || !f.length || f.length > 3 || new Set(f).size !== f.length || !f.every((x) => ['day', 'tap', 'noPin'].includes(x))) return null;
  if (m.off !== undefined && !(Array.isArray(m.off) && m.off.length <= f.length && new Set(m.off).size === m.off.length && m.off.every((x) => f.includes(x)))) return null;
  return m.off && m.off.length ? { label, figures: f, off: m.off } : { label, figures: f };
}

/* A P-256 public key, uncompressed (CardOwner.isOwnerKey). */
function isP256(v) {
  try { crypto.createPublicKey({ key: { kty: 'EC', crv: 'P-256', x: v.subarray(1, 33).toString('base64url'), y: v.subarray(33, 65).toString('base64url') }, format: 'jwk' }); return true; } catch (e) { return false; }
}

module.exports = {
  N, LABELS, cardKey, signRequest, seedOf, scalar, publicKey, sign, verify, message,
  ownerKey, ownerSign, approval, accepts, isP256,
};
