'use strict';
/* host.js — a fake native side, built from contract.json.
 *
 * It is the Android app's half of the bridge as the contract writes it, and
 * nothing looser: every message the page posts is
 *
 *   1. carried the way the Android shim must carry it — serialised to JSON and
 *      parsed again (androidx.webkit's WebMessageListener takes strings), so a
 *      message that does not survive that is a failure here, not a mystery on
 *      a phone;
 *   2. classified as the iOS dispatch does it (FoxyBridge.dispatch): a
 *      `haptic`, an action with an id, or a message that is neither, which must
 *      be one the contract lists as ignored;
 *   3. checked against its payloadSchema;
 *   4. answered through FoxyWallet._scanResult, as native answers, with an
 *      answer that is itself checked against the contract's reply.
 *
 * Anything else — an action the contract does not name, a field it does not
 * list, a missing one — is a violation, and the run fails.
 *
 * The answers are a phone's, made up: Tor up, a seed saved, counters kept in
 * memory, secrets that are HMACs of a fixed seed (no stub turns them into
 * spendable ecash anywhere but the fake mint), a mint made of cashu-ts.
 */
const crypto = require('crypto');
const { check } = require('./schema');
const TapRules = require('./tap-rules');
const CardOwner = require('./card-owner');
const CardHost = require('./card-host');
const { makeGate } = require('./card-gate');
const { nprofile, readNprofile } = require('./nprofile');
const CONTRACT = require('../contract.json');
const seedCounters = require('./seed-counters');

const BY_NAME = new Map(CONTRACT.map((e) => [e.name, e]));

/* The fake phone's onion service id: 56 characters of base32, the last a "d". */
const ONION_ID = 'abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd';

/* The relays a Nostr inbox listens on and its nprofile names (NostrInbox.RELAYS, the first four
 * of NostrDelivery.FALLBACK_RELAYS), and the fallbacks a payment goes to when a request names none:
 * three since Build 26 (NostrDelivery.swift `fallbackRelays`: nos.lol is gone, Tor's exits could not
 * reach it). */
const FALLBACK_RELAYS = ['wss://relay.damus.io', 'wss://relay.primal.net', 'wss://relay.minibits.cash'];
const INBOX_RELAYS = FALLBACK_RELAYS.slice(0, 4);

/* What the payer hears for the page's word, as InboxAnswers.answerBody writes it:
 * {"ok":true}, or {"error":…} escaped as Apple's JSONSerialization escapes (the slash too). */
function appleJson(text) {
  let out = '"';
  for (const ch of String(text)) {
    const c = ch.codePointAt(0);
    if (ch === '"') out += '\\"';
    else if (ch === '\\') out += '\\\\';
    else if (ch === '/') out += '\\/';
    else if (ch === '\b') out += '\\b';
    else if (ch === '\f') out += '\\f';
    else if (ch === '\n') out += '\\n';
    else if (ch === '\r') out += '\\r';
    else if (ch === '\t') out += '\\t';
    else if (c < 0x20) out += '\\u' + c.toString(16).padStart(4, '0');
    else out += ch;
  }
  return out + '"';
}
function answerBody(status, text) { return status === 200 ? '{"ok":true}' : '{"error":' + appleJson(text) + '}'; }
const ACTIONS = new Map(CONTRACT.filter((e) => e.kind === 'action').map((e) => [e.name, e]));

/* secp256k1, for the Ecash ID's keys (Node's own curve: a public key, and x(d·P) by ECDH). */
const SECP_N = BigInt('0xfffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141');
function secpScalar(bytes) {
  const d = BigInt('0x' + Buffer.from(bytes).toString('hex')) % (SECP_N - 1n) + 1n;
  return Buffer.from(d.toString(16).padStart(64, '0'), 'hex');
}
function secpPublic(d) {
  const e = crypto.createECDH('secp256k1');
  e.setPrivateKey(d);
  return e.getPublicKey(null, 'compressed');
}
/* x(d·P) for a compressed point P, or null when P is no point. */
function secpShared(d, pointHex) {
  try {
    const e = crypto.createECDH('secp256k1');
    e.setPrivateKey(d);
    return e.computeSecret(Buffer.from(pointHex, 'hex'));
  } catch (x) { return null; }
}
/* A compressed point as the page hands one over: 66 hex, 02 or 03, on the curve (NativeSeedBridge.swift `pointText`). */
function isPointHex(v) {
  if (typeof v !== 'string' || !/^0[23][0-9a-fA-F]{64}$/.test(v)) return false;
  try { crypto.ECDH.convertKey(v.toLowerCase(), 'secp256k1', 'hex', 'hex', 'uncompressed'); return true; } catch (e) { return false; }
}
/* A NUT-10 P2PK secret of at most 1,024 characters that does not ask for SIG_ALL (CashuID.lockOf, roughly). */
function isLockSecret(s) {
  if (typeof s !== 'string' || !s.length || s.length > 1024) return false;
  try {
    const j = JSON.parse(s);
    if (!Array.isArray(j) || j[0] !== 'P2PK' || !j[1] || !isPointHex(String(j[1].data || ''))) return false;
    return !(j[1].tags || []).some((t) => Array.isArray(t) && t[0] === 'sigflag' && t[1] === 'SIG_ALL');
  } catch (e) { return false; }
}
const isHex = (v, n) => typeof v === 'string' && new RegExp('^[0-9a-fA-F]{' + n + '}$').test(v);
const MESSAGES = CONTRACT.filter((e) => e.kind === 'message');

/* (Build 34) The bridge's answer to a watch's lookup not sent (ProblemReports.swift `replyWatchEnded`, the page's
 * PROBLEM_REPLY_WATCH_ENDED). */
const REPLY_WATCH_ENDED = "Not sent: the screen's watch stopped.";

/* ProblemReports.swift `ReplyWatches` at fe25a351, in memory: a watch (16 lowercase hex) bound to one case code
 * (FX-XXXXXX), its circuit `reply-w-<watch>`; ended watches never asked on again; at most `most` / 2 of each kept. */
function makeReplyWatches(most = 256) {
  const bound = new Map();
  const ended = new Set();
  const isLabel = (s) => /^[0-9a-f]{16}$/.test(s);
  const isCase = (s) => /^FX-[0-9A-HJKMNP-TV-Z]{6}$/.test(s);
  return {
    circuit(label, caseCode) {
      if (!isLabel(label) || !isCase(caseCode) || ended.has(label)) return null;
      if (bound.has(label)) return bound.get(label) === caseCode ? 'reply-w-' + label : null;
      bound.set(label, caseCode);
      while (bound.size > most / 2) bound.delete(bound.keys().next().value);
      return 'reply-w-' + label;
    },
    end(label) {
      if (!isLabel(label) || !bound.has(label)) return null;
      bound.delete(label);
      ended.add(label);
      if (ended.size > most / 2) ended.delete(ended.values().next().value);
      return 'reply-w-' + label;
    },
  };
}

/* The phases in the order Android ships them; STORE, the native store's own doors, only to a page that asks for .store.js. */
const PHASE_ORDER = ['P1', 'P2', 'P3', 'LATER', 'STORE'];
function laterThan(phase, host) {
  const a = PHASE_ORDER.indexOf(phase), b = PHASE_ORDER.indexOf(host);
  if (a < 0 || b < 0) throw new Error('unknown phase: ' + (a < 0 ? phase : host));
  return a > b;
}

function snapshot(s) {
  return { tor: s.tor, progress: s.tor === 'up' ? 100 : s.progress, everUp: s.everUp, unprotected: s.unprotected,
    transport: 'direct', orbot: 'none', firstSetup: false, vpn: false, orbotKey: false, captive: false, network: 'wifi' };
}

/* Is a value plain JSON all the way down (what a string bridge can carry)? */
function plainJson(v, at, out) {
  if (v === null || typeof v === 'string' || typeof v === 'boolean') return;
  if (typeof v === 'number') { if (!Number.isFinite(v)) out.push(at + ' is ' + v); return; }
  if (Array.isArray(v)) { v.forEach((x, i) => plainJson(x, at + '[' + i + ']', out)); return; }
  if (typeof v === 'object') {
    const proto = Object.getPrototypeOf(v);
    if (proto !== null && proto.constructor && proto.constructor.name !== 'Object') out.push(at + ' is a ' + proto.constructor.name);
    for (const [k, x] of Object.entries(v)) if (x !== undefined) plainJson(x, at + '.' + k, out);
    return;
  }
  out.push(at + ' is a ' + typeof v);
}

/* Does an answer fit the contract's reply for that action? */
function replyProblems(entry, text, error) {
  const r = entry.reply || {};
  if (error !== null && error !== undefined) return typeof error === 'string' ? [] : ['error is not a string'];
  if (typeof text !== 'string') return ['text is not a string'];
  const parse = () => { try { return JSON.parse(text); } catch (e) { return undefined; } };
  switch (r.format) {
    case 'text': {
      /* a value is the text itself, or a shape the contract names in angle brackets: "<32 lowercase hex>" (cardAuthNonce) is
       * that many lowercase hex digits */
      const fits = (v) => {
        const hexOf = /^<(\d+) lowercase hex>$/.exec(v);
        return hexOf ? new RegExp('^[0-9a-f]{' + hexOf[1] + '}$').test(text) : v === text;
      };
      return r.values && !r.values.some(fits) ? ['"' + text + '" is not one of ' + JSON.stringify(r.values)] : [];
    }
    case 'json': { const j = parse(); return j === undefined ? ['not JSON'] : check(r.json, j); }
    case 'json-array': {
      const j = parse();
      if (!Array.isArray(j)) return ['not a JSON array'];
      if (r.items && typeof r.items === 'object') return j.flatMap((x, i) => check(r.items, x).map((p) => '[' + i + '] ' + p));
      return [];
    }
    case 'json-or-text': {
      if (r.values && r.values.includes(text)) return [];
      const j = parse();
      return j === undefined ? ['neither one of ' + JSON.stringify(r.values) + ' nor JSON'] : check(r.json, j);
    }
    case 'status-body': return /^\d{3}\n/.test(text) ? [] : ['not "status\\nbody"'];
    case 'none': return ['an answer to a message that takes none'];
    default: return ['the contract gives no reply format'];
  }
}

/* A payment as one Foxy's onion inbox takes it (DeliveryRules.onionPaymentProblem): a JSON object whose `proofs` is 1 to 500
 * proofs, each with a string id, secret and C. */
function onionPayment(text) {
  let o;
  try { o = JSON.parse(text); } catch (e) { return false; }
  const proofs = o && !Array.isArray(o) && typeof o === 'object' ? o.proofs : null;
  return Array.isArray(proofs) && proofs.length >= 1 && proofs.length <= 500
    && proofs.every((p) => p && typeof p === 'object' && !Array.isArray(p) && typeof p.id === 'string' && typeof p.secret === 'string' && typeof p.C === 'string');
}

/**
 * makeHost(o)
 *   o.seed      true: a seed is saved (default); false: a fresh install
 *   o.tor       'up' (default) | 'connecting' | 'failed'
 *   o.answers   { action: (msg, host) => [text, error] | undefined } overrides
 *   o.silent    a Set of actions to leave unanswered
 *   o.phase     'P1' | 'P2' | 'P3': the host Android ships in that phase. Every
 *               action of that phase or an earlier one is served as above; an
 *               action of a later phase answers its contract `p1` stub, and one
 *               with no stub answers as iOS answers an action it does not serve
 *               ("Unknown action: …") and is a violation ('unserved'), so a boot
 *               that leans on one fails here. Unset: everything is served (the
 *               iOS app's table).
 *   o.ownerWords the BIP-39 phrase a card's owner key is derived from while a
 *               seed is saved (default: abandon … about, the first case of the
 *               iOS card-owner vectors)
 *   o.notifications the phone's notification permission for `reminder`
 *               (Build 26): 'notDetermined' (default), 'authorized' or 'denied'
 *   o.website   an https site a payment request names (`httpsPost`, Build 26):
 *               (url, body) => [status, body] or [status, body, 'redirected'];
 *               unset, nobody answers
 *   o.card      the card a card session finds (ENG-667): a model of lib/flashcard-card.js
 *               (`makeCard`), or 'away' for a sheet nobody holds a card to; unset, a phone
 *               that cannot read one. Also `host.state.card`, set by a flow once the page
 *               has loaded (the model needs the page's CashuTS).
 *   o.seedLabel what this phone's made-up seed is derived from (default
 *               'conformance seed'): a second phone in the same flow gets its
 *               own, so the two never make the same secrets at a shared mint
 *   o.onionPeer another session's host (makeHost) that `onionPost` delivers to,
 *               as Tor carries a post to the receiving phone's onion inbox: its
 *               `deliver(url, body)` pushes `_requestPaid` into that page and
 *               answers with what the page told `inboxAnswer`. Without one, a
 *               post is answered as an address nobody publishes.
 *   o.nostrPeer another session's host whose Nostr inbox the relays carry this
 *               phone's `nostrSend` to (ENG-677): a gift wrap for the key its
 *               request named reaches its page as `_requestPaid(body, "")`. The
 *               relays take any event, so without one (or for a key nobody
 *               listens on) a send is still taken by every relay it names.
 *   o.nostrDeaf true: no relay will listen, so `inboxOpen` answers the onion
 *               alone, as Android and iOS do then
 *   o.bluetooth the phone's Bluetooth, as Android's TapBridge reads it (ENG-670):
 *               'unsupported' (default: no Bluetooth LE peripheral, the ENG-656
 *               answers), or a phone with one whose state is 'allowed', 'off' or
 *               'denied'. With one, bluetoothAsk answers that state, and a new
 *               receiver says `searching` ('allowed') or the state after its
 *               reply; host.tap drives a payer over its link (below).
 *   o.unknown   a Set of later-phase actions with no stub that this host answers
 *               "Unknown action: …" without a violation, as the Kotlin bridge
 *               answers them today: for a flow about something else that has to
 *               stand on a screen which also asks them. Naming an action the
 *               host's phase serves, or one with a stub, is itself a violation.
 */
function makeHost(o) {
  const opts = o || {};
  const state = {
    tor: opts.tor || 'up', progress: 0, everUp: (opts.tor || 'up') === 'up', unprotected: false,
    // the counters live on the phone, beside the seed: an app updated over its old self keeps them (o.counters)
    seed: opts.seed !== false, counters: opts.counters || new Map(), p2pkNext: 0, p2pkQuoteNext: null, candidates: new Set(), migrated: false,
    protection: 'none', imported: false, notifiedAt: 0, receiverHeld: false,
    bluetooth: opts.bluetooth || 'unsupported', linked: false, offered: '', early: false,
    shakeArmed: false, answers: new Map(), m6: [],
    pay: null, payLinked: false, paySent: [], payM6: JSON.stringify({ ok: true, code: 200 }),
    card: opts.card || null, cardPull: null,
    inbox: null, nostr: null,
    // Build 26's doors, served as iOS serves them (phase unset) and stubbed on a P3 host
    tor_return: { lastAsked: 0, rebuiltAt: 0, heard: false, restarted: false, times: [], lastNudge: 0 },
    notifications: opts.notifications || 'notDetermined', reminderOn: false, newOn: false,
    exportAnswer: 'saved', cardYes: true,
    cardSecrets: new Map(),
    tillKeys: new Map(), tillOpen: new Set(), cid: { open: false, copies: false, days: [], any: [], ids: [] },
  };
  if (!['unsupported', 'allowed', 'off', 'denied'].includes(state.bluetooth)) throw new Error('unknown o.bluetooth: ' + state.bluetooth);
  /* the phone's counter rules for an adoption (lib/seed-counters.js): served ends per candidate, the reach, the slot merge
   * and the 256 cap. `o.typedOther`: typed words are another seed's (a replace, which sets the counters aside first);
   * otherwise they are the saved seed's, as this host derives both alike. */
  state.seedCounters = seedCounters.makeCounters(state.counters);
  const SEED = crypto.createHash('sha256').update(opts.seedLabel || 'conformance seed').digest();
  const derive = (keysetId, counter, what) =>
    crypto.createHmac('sha256', SEED).update(keysetId + '|' + counter + '|' + what).digest('hex');
  const OWNER_SEED = CardOwner.seedOf(opts.ownerWords || 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about');
  /* a lock key and its private half (Build 27: real secp256k1 points, which a Cashu Card of 2.3 checks a record's refund key is) */
  const privOf = (i) => crypto.createHmac('sha256', SEED).update('p2pk-priv|' + i).digest();
  const pubOf = (i) => { const e = crypto.createECDH('secp256k1'); e.setPrivateKey(privOf(i)); return e.getPublicKey('hex', 'compressed'); };
  /* a mint quote's NUT-20 key (`use` "quote", iOS Build 33; Android P2b): its own path, so never a lock key of any index, and
   * its own index (`p2pkQuoteNext`; null until one is made: the lock keys' next stands for it), with no 20,000 and no pace */
  const quotePrivOf = (i) => crypto.createHmac('sha256', SEED).update('p2pk-quote-priv|' + i).digest();
  const quotePubOf = (i) => { const e = crypto.createECDH('secp256k1'); e.setPrivateKey(quotePrivOf(i)); return e.getPublicKey('hex', 'compressed'); };
  // SeedBridge.p2pkUseCheck: absent, null or "lock" a lock key, "quote" a quote key, anything else refused
  const useOf = (m) => (m.use === undefined || m.use === null || m.use === 'lock') ? 'lock' : (m.use === 'quote' ? 'quote' : null);
  const quoteNext = () => (state.p2pkQuoteNext === null ? state.p2pkNext : state.p2pkQuoteNext);
  const QUOTE_LAST = 0x7FFFFFFF;

  const host = {
    state,
    window: null,
    mint: null,
    posted: [],          // every message, as carried
    asked: new Map(),    // action/message name -> count
    cardHeld: false,     // a card session is open (cardBegin to cardEnd, lib/card-host.js)
    mintWhileHeld: [],   // the path of every mintRequest asked while one was
    violations: [],
    answered: [],        // [name, text, error]
    replyProblems: [],
    pushes: [],
    /* somethingNew 'lookDrop' asks heard (d149cb04) */
    lookDrops: 0,
    inboxAnswers: [],    // [status, body] each payer was answered, as Android writes it
    answersAsked: [],    // [answer, status] of every inboxAnswer the page asked, a Nostr payment's "" included
    exported: [],        // [label, characters] of every text handed to exportText
    approvals: [],       // every cardOwnerApprove body the keeper said yes to
    posts: [],           // [url, body] of every httpsPost that reached a website
    replyLookups: [],    // the circuit of every reply lookup that would have gone (problemReport reply)
    circuitsClosed: [],  // every watch circuit replyEnd closed
    /* the keeper's yeses and the card's own answers, as the phone holds them (lib/card-gate.js: CardOwnerGate.kt,
     * NativeSeedBridge.swift `cardOwnerAllows`): fed by cardOwnerApprove and the card session, asked by cardOwnerSign */
    cardGate: makeGate(),
  };
  const replyWatches = makeReplyWatches();
  const violate = (kind, detail) => host.violations.push({ kind, detail: String(detail).slice(0, 400) });
  for (const name of (opts.unknown || [])) {
    const e = ACTIONS.get(name);
    if (!e || e.p1 || !opts.phase || !laterThan(e.phase, opts.phase)) {
      violate('unknown', 'o.unknown names ' + name + ', which this host serves or stubs (or is no action)');
    }
  }
  const count = (name) => host.asked.set(name, (host.asked.get(name) || 0) + 1);

  function secrets(keysetId, start, n) {
    const out = { keysetId, start, secrets: [], blindingFactors: [] };
    for (let i = 0; i < n; i++) {
      out.secrets.push(derive(keysetId, start + i, 'secret'));
      out.blindingFactors.push(derive(keysetId, start + i, 'r'));
    }
    return out;
  }
  const J = (x) => [JSON.stringify(x), null];
  const NO = (why) => [null, why];
  const routeOk = () => state.tor === 'up' || state.unprotected;

  const answer = {
    covered: () => ['ok', null],
    log: () => ['ok', null],
    fieldLog: () => J([{ at: Date.now(), text: '[foxy] conformance', bad: false }]),
    fieldLogClear: () => ['ok', null],
    isDebug: () => ['no', null],
    awake: () => ['ok', null],
    captured: () => ['no', null],
    privacy: () => J(snapshot(state)),
    torRetry: () => J(snapshot(state)),
    unprotected: (m) => { state.unprotected = !!m.on && state.tor !== 'up'; host.push('_privacy', snapshot(state)); return J(snapshot(state)); },
    /* Build 26 (FoxyBridge.swift `handleTorRebuild`, TorService.silentAskings, TorReturn.Rebuild and Restart): the page's
     * count of askings unanswered since a return. Armed by host.returned(); any host answering (`host.hostAnswered`)
     * stops the second stage. */
    // iOS Build 29: nothing of this host's is ever out to stop
    mintStop: () => ['0', null],
    torRebuild: (m) => [torRebuild(Math.max(0, Math.min(Number(m.silent) || 0, 1000))), null],
    orbotRefresh: () => ['none', null],
    orbotAccess: () => ['no', null],
    hostsKnown: () => ['ok', null],
    /* Build 34: `source` asks one on its own (FoxyBridge.swift `priceOne`, NetBridge `priceOne`): Flash's as "<usd>
     * <seconds>", on the route as every price is (Tor, or the open connection once the person chose CONTINUE WITHOUT TOR;
     * Android the same since the keeper's 2026-12-11 decision); mempool's or Kraken's as the walk's figure; any other name
     * refused; a source that is not text is no source (the walk) */
    price: (m) => {
      if (!routeOk()) return NO('Foxy is not connected to Tor.');
      if (typeof m.source !== 'string') return ['65000.5', null];
      if (m.source === 'flash') return ['65010.25 ' + Math.floor(Date.now() / 1000), null];
      if (m.source === 'mempool' || m.source === 'kraken') return ['65000.5', null];
      return ['', 'No such price source.'];
    },
    candles: () => (routeOk() ? J([[1790000000, 64000.1], [1790003600, 65000.5]]) : NO('Foxy is not connected to Tor.')),
    mintRequest: (m) => {
      if (!routeOk()) return NO('Foxy is not connected to Tor.');
      const u = new URL(m.url);
      // the pickup order (iOS build 2, the keeper's rule of 2026-11-21): the page asks no mint while a card sheet is up
      if (host.cardHeld) host.mintWhileHeld.push(u.pathname);
      if (/\.onion$/.test(u.hostname) || /^(mempool\.space|blockstream\.info)$/.test(u.hostname)) return ['404\n{}', null];
      if (!host.mint) return ['503\n{"detail":"no mint yet"}', null];
      return [host.mint.handle(m), null];
    },
    seedStatus: () => J({ exists: state.seed }),
    seedCreate: () => { if (state.seed) return NO('a seed already exists'); state.seed = true; return J({ created: true }); },
    seedMigrate: () => { if (state.seed) return J({ migrated: false, same: true }); state.seed = true; state.migrated = true; return J({ migrated: true }); },
    countersImport: (m) => {
      if (state.imported) return NO('counters were already imported');
      state.imported = true;
      for (const [k, v] of Object.entries(m.counters || {})) state.counters.set(k.toLowerCase(), Math.max(state.counters.get(k.toLowerCase()) || 0, v));
      return J({ counters: Object.fromEntries(state.counters) });
    },
    counterReserve: (m) => {
      const k = String(m.keysetId).toLowerCase();
      const start = state.counters.get(k) || 0;
      if (m.count > 0 && !state.seed) return NO('no seed');
      state.counters.set(k, start + m.count);
      return J(secrets(k, start, m.count));
    },
    counterReserveAt: (m) => {
      const k = String(m.keysetId).toLowerCase();
      const next = state.counters.get(k) || 0;
      if (m.start < next) return NO('range already issued');
      if (m.start > next + 100) return NO('too far ahead');
      state.counters.set(k, m.start + m.count);
      return J(secrets(k, m.start, m.count));
    },
    counterAdvance: (m) => {
      const k = String(m.keysetId).toLowerCase();
      const next = Math.max(state.counters.get(k) || 0, m.next);
      state.counters.set(k, next);
      return J({ keysetId: k, next });
    },
    // (b19/money: the reach, how far adopted words were read, by slot)
    counterSnapshot: () => J({ counters: Object.fromEntries(state.counters), reach: state.seedCounters.snapshot().reach }),
    /* typed words only as far as SeedCandidates.serve allows (from 0, 1000 past the furthest served, none past 20,000, at
     * most 256 slots), and the saved seed only 1000 past the counter or the reach (RestoreWindow.savedSeedAllowed) */
    restoreSecrets: (m) => {
      const k = String(m.keysetId).toLowerCase();
      const start = BigInt(m.start), count = BigInt(m.count);
      if (typeof m.candidate === 'string') {
        const why = state.seedCounters.serve(m.candidate, k, start, count);
        if (why) return NO(why);
      } else {
        if (!state.seed) return NO('no seed');
        if (seedCounters.slot(k) === null || !state.seedCounters.savedSeedAllowed(k, start, count)) return NO('outside the restore window');
      }
      return J(secrets(k, m.start, m.count));
    },
    p2pkReserve: (m) => {
      const use = useOf(m);
      if (!use) return NO('bad request');
      if (use === 'quote') {
        const start = quoteNext();
        if (m.count > 0 && start + m.count - 1 > QUOTE_LAST) return NO('past the last quote key');
        state.p2pkQuoteNext = start + m.count;
        return J({ start, next: state.p2pkQuoteNext, pubkeys: Array.from({ length: m.count }, (_, i) => quotePubOf(start + i)), use: 'quote' });
      }
      const start = state.p2pkNext;
      state.p2pkNext += m.count;
      return J({ start, next: state.p2pkNext, pubkeys: Array.from({ length: m.count }, (_, i) => pubOf(start + i)) });
    },
    p2pkPubkeys: (m) => {
      const use = useOf(m);
      if (!use) return NO('bad request');
      if (use === 'quote') {
        if (m.start + m.count - 1 > QUOTE_LAST) return NO('bad request');
        return J({ start: m.start, next: quoteNext(), pubkeys: Array.from({ length: m.count }, (_, i) => quotePubOf(m.start + i)), use: 'quote' });
      }
      return J({ start: m.start, next: state.p2pkNext, pubkeys: Array.from({ length: m.count }, (_, i) => pubOf(m.start + i)) });
    },
    p2pkKey: (m) => {
      const use = useOf(m);
      if (!use) return NO('bad request');
      if (use === 'quote') {
        // CounterStore.p2pkQuoteConfirm: past a key found, by at most 100,000 (no restore the person started here)
        if (m.index >= quoteNext() && m.index + 1 - quoteNext() <= 100000) state.p2pkQuoteNext = m.index + 1;
        return J({ index: m.index, privkey: quotePrivOf(m.index).toString('hex'), pubkey: quotePubOf(m.index), use: 'quote' });
      }
      return J({ index: m.index, privkey: privOf(m.index).toString('hex'), pubkey: pubOf(m.index) });
    },
    seedShow: () => J({ verified: true, revealed: true }),
    seedEnter: () => {
      const c = crypto.randomBytes(16).toString('hex');
      state.candidates.add(c);
      state.seedCounters.candidates.set(c, new Map());
      return J({ candidate: c });
    },
    /* SeedBridge.seedAdopt then SeedActions.adopt: `counters` and `reach`, where sent, checked as the phone checks them,
     * then raised to no further than each slot was served */
    seedAdopt: (m) => {
      if (!state.candidates.has(m.candidate)) return NO('unknown candidate');
      let counters, reach;
      if ('counters' in m) { counters = seedCounters.adoptCheck(m.counters); if (!counters) return NO('bad request'); }
      if ('reach' in m) { reach = seedCounters.adoptCheck(m.reach); if (!reach) return NO('bad request'); }
      const same = !opts.typedOther;
      try {
        state.seedCounters.adopt(m.candidate, counters, reach, same);
      } catch (e) {
        return NO(same ? String(e.message) : 'the seed was replaced, but its counters could not be raised');
      }
      if (!same) { state.p2pkNext = 0; state.p2pkQuoteNext = null; }
      return J(same ? { adopted: false, same: true } : { adopted: true });
    },
    seedCandidateForget: (m) => { state.candidates.delete(m.candidate); state.seedCounters.candidates.delete(m.candidate); return J({ forgotten: true }); },
    seedWipe: () => { state.seedCounters.setAside(); state.p2pkNext = 0; state.p2pkQuoteNext = null; state.seed = true; return J({ wiped: true, created: true }); },
    seedProtection: () => J({ mode: state.protection, passcode: true }),
    seedProtect: (m) => { if (m.mode !== 'device' && m.mode !== 'none') return NO('bad request'); state.protection = m.mode; return J({ mode: m.mode }); },
    scan: () => ['cashuBconformance', null],
    previewStart: () => ['ok', null],
    previewStop: () => ['', null],
    clipboard: () => ['', null],
    copy: (m) => (m.text ? ['ok', null] : NO('nothing to copy')),
    share: (m) => (m.text ? ['ok', null] : NO('Nothing to share.')),
    notify: (m) => {
      if (m.kind !== 'sent' && m.kind !== 'received') return NO('unknown notification kind');
      if (Date.now() - state.notifiedAt <= 3000) return ['throttled', null];
      state.notifiedAt = Date.now();
      return ['ok', null];
    },
    biometric: () => ['yes', null],
    openSettings: () => ['ok', null],
    openCompany: (m) => (['cashapp', 'strike', 'river', 'flash', 'foxycard'].includes(m.which) ? ['ok', null] : NO('Not one of the listed sites.')),
    /* Build 26, as iOS answers them (Reminder.swift, TextExport.swift): o.notifications 'notDetermined' (default),
     * 'authorized' or 'denied'; a person who is asked says yes. */
    reminder: (m) => {
      if (m.cancel === true) { state.reminderOn = false; return ['ok', null]; }
      if (m.days !== 15) return NO('unknown reminder');
      if (state.notifications === 'authorized') { state.reminderOn = true; return ['ok', null]; }
      if (state.notifications === 'notDetermined') {
        if (m.ask === false) return ['needs', null];
        state.notifications = 'authorized';
        state.reminderOn = true;
        return ['ok', null];
      }
      state.reminderOn = false;
      return ['refused', null];
    },
    /* Build 34, as iOS answers them (SomethingNew.swift `handle`), the permission o.notifications says: 'first' is
     * "skip" where notifications are allowed already and otherwise asks (a person who is asked says yes); 'status' the switch;
     * 'lookDrop' (d149cb04, a new Ecash ID shown: the kept look's next-day REQs dropped) "ok" on or off, counted in
     * `host.lookDrops` (Android answers the same and drops nothing yet: LATER, r3-new) */
    somethingNew: (m) => {
      const op = m.op;
      if (!['first', 'on', 'off', 'status', 'lookDrop'].includes(op)) return ['', 'unknown op'];
      if (op === 'lookDrop') { host.lookDrops += 1; return ['ok', null]; }
      if (op === 'status') return [state.newOn ? 'on' : 'off', null];
      if (op === 'off') { state.newOn = false; return ['ok', null]; }
      if (state.notifications === 'authorized') {
        if (op === 'first') return ['skip', null];
        state.newOn = true;
        return ['ok', null];
      }
      if (state.notifications === 'notDetermined') { state.notifications = 'authorized'; state.newOn = true; return ['ok', null]; }
      return ['refused', null];
    },
    /* Builds 33 and 34 (FoxyBridge+Problem.swift): the phone's line and facts; a report, a reply's look and an answer go to
     * no collector here, so each is answered as an onion nobody publishes answers. A reply's `watch` (Build 34, 16
     * lowercase hex) is one screen's visit of one case (ProblemReports.swift `ReplyWatches`): its lookups on one circuit,
     * `reply-w-<watch>`, bound to the first case it names; another case, an ended watch or a name of another shape is
     * answered "Not sent: the screen's watch stopped." and nothing goes, as is a lookup while a card sheet is up.
     * `replyEnd` ends the watch (never asked on again), closes its circuit when it had begun, and answers "ok". */
    problemReport: (m) => {
      switch (m.op) {
        case 'info': return J({ build: '34', ios: '26', phone: 'iPhone17,1' });
        case 'facts': return J({ build: '34', ios: '26', phone: 'iPhone17,1', net: 'wifi', lowData: false, lowPower: false, heat: 'nominal', beta: [] });
        case 'reply': {
          if (!/^[0-9a-f]{64}$/.test(String(m.key || ''))) return NO("That is not a case's key.");
          const watch = typeof m.watch === 'string' ? m.watch : '';
          let circuit = 'reply-' + crypto.randomBytes(8).toString('hex');
          if (watch) {
            const c = replyWatches.circuit(watch, String(m.case || ''));
            if (!c) return NO(REPLY_WATCH_ENDED);
            if (host.cardHeld) return NO(REPLY_WATCH_ENDED);
            circuit = c;
          }
          host.replyLookups.push(circuit);
          return NO('Our server did not answer.');
        }
        case 'replyEnd': {
          const login = replyWatches.end(String(m.watch || ''));
          if (login) host.circuitsClosed.push(login);
          return ['ok', null];
        }
        case 'send': case 'answer':
          return NO('Our server did not answer.');
        default: return NO('Unknown problemReport step.');
      }
    },
    exportText: (m) => {
      const text = String(m.text || '');
      if (!text.trim() || [...text].length > 16 * 1024 * 1024) return NO('Nothing to save.');
      host.exported.push([String(m.label || ''), [...text].length]);
      return [state.exportAnswer, null];
    },
    /* A payment posted to a request's https address (FoxyBridge+Delivery.swift `handleHttpsPost`): https only, as
     * written (URL(string:) keeps the scheme's case), no user, password or fragment, never an onion, a host every mint
     * address may be; through the route; never redirected. iOS honours the open connection the person chose; a phased
     * (Android) host is Tor only (NetBridge.httpsPost, RouteRequest.torOnly), as its onionPost and nostrSend.
     * o.website(url, body) answers [status, body] or [status, body, 'redirected']; with none nobody answers. */
    httpsPost: (m) => {
      let u;
      if (!/^https:\/\/[^\s\u0000-\u001f\u007f-\uffff]*$/.test(String(m.url))) return NO('That is not an https address.');
      try { u = new URL(String(m.url)); } catch (e) { return NO('That is not an https address.'); }
      const h = u.hostname.toLowerCase().replace(/^\[|\]$/g, '').replace(/\.+$/, '');
      if (String(m.url).length > 2048 || u.protocol !== 'https:' || !h || /\.onion$/.test(h) || u.username || u.password || u.hash || String(m.url).includes('#')) return NO('That is not an https address.');
      if (h === 'localhost' || h.includes(':') || !h.includes('.') || /^[0-9x.]+$/.test(h)
        || /\.(local|localhost|localdomain|internal|lan|home|home\.arpa|corp)$/.test(h)) return NO('That is not an address Foxy will pay to.');
      const body = typeof m.body === 'string' ? m.body : '';
      if (!body || Buffer.byteLength(body, 'utf8') > 256 * 1024) return NO('That payment is too large to send.');
      if (opts.phase ? state.tor !== 'up' : !routeOk()) return NO('Foxy is not connected to Tor.');
      if (!opts.website) return NO('Their address could not be reached over Tor.');
      const got = opts.website(String(m.url), body);
      if (!got) return NO('Their address could not be reached over Tor.');
      host.posts.push([String(m.url), body]);
      return [(got[2] === 'redirected' ? 'redirected ' + got[0] : String(got[0])) + '\n' + (got[1] || ''), null];
    },
    /* As Android answers them since ENG-672 and ENG-677 (bridge/DeliveryBridge.kt): with Tor
     * up, an onion address and a Nostr key made for the request (an nprofile naming it and
     * the three relays it listens on), the same ones until they are closed, {"onion","nostr"}
     * in that order, or {"onion"} alone when no relay would listen (o.nostrDeaf); a post only
     * through Tor, only to a v3 onion, delivered to `o.onionPeer`. */
    inboxOpen: () => {
      if (state.tor !== 'up') return NO('No onion address: Tor is not ready.');
      if (!state.inbox) state.inbox = 'http://' + ONION_ID + '.onion/' + crypto.randomBytes(16).toString('hex');
      if (!state.nostr && !opts.nostrDeaf) {
        const key = crypto.randomBytes(32).toString('hex');
        state.nostr = { key, nprofile: nprofile(key, INBOX_RELAYS) };
      }
      return state.nostr ? J({ onion: state.inbox, nostr: state.nostr.nprofile }) : J({ onion: state.inbox });
    },
    // the onion address and the Nostr key alike end with the request (handleInboxClose)
    inboxClose: () => { state.inbox = null; state.nostr = null; return ['ok', null]; },
    /* The page's word on a payment it was handed, from the one table the onion's and the
     * tap's payments wait in (FoxyBridge+Delivery.swift `handleInboxAnswer`, InboxAnswers.kt):
     * taken out by its key, so it is answered once; the status clamped to 200, 409 or 422,
     * the text to 300 characters as a person counts them, and the payer's JSON written as
     * InboxAnswers.answerBody writes it. A tap's answer reads the reason back out of it. */
    inboxAnswer: (m) => {
      host.answersAsked.push([m.answer, m.status]);
      const tell = state.answers.get(m.answer);
      if (!tell) return NO('No payment is waiting on that answer.');
      state.answers.delete(m.answer);
      const status = [200, 409, 422].includes(m.status) ? m.status : 422;
      const text = [...new Intl.Segmenter('en', { granularity: 'grapheme' }).segment(String(m.text || ''))].slice(0, 300).map((x) => x.segment).join('');
      tell(status, answerBody(status, text));
      return ['ok', null];
    },
    onionPost: (m) => {
      if (state.tor !== 'up') return NO('Foxy is not connected to Tor.');
      if (!/^http:\/\/[a-z2-7]{55}d\.onion(\/[!-~]*)?$/.test(String(m.url))) return NO('That is not an onion address.');
      if (!m.body || Buffer.byteLength(String(m.body), 'utf8') > 256 * 1024) return NO('That payment is too large to send.');
      // one payment and nothing else, as the receiver reads one (DeliveryRules.onionPaymentProblem, iOS ecc4d0c3, NET-H2)
      if (!onionPayment(String(m.body))) return NO('That is not a payment Foxy will send.');
      if (!opts.onionPeer) return NO('Their phone could not be reached over Tor.');
      return opts.onionPeer.deliver(m.url, m.body).then((text) => [text, null]);
    },
    /* The way to a request's onion opened ahead of its payment (iOS a09bf299, built ahead of the next pin;
     * DeliveryBridge.onionOpen, OnionPost.open): an address of at most 512 characters, a name of 8 to 64 lower-case hex
     * characters, an onion address as onionPost takes one, Tor only; "connected" where a peer is there to reach. Nothing
     * of the payment goes, and the peer is told nothing. `onionDrop` lets one go, "ok" whatever it names. */
    onionOpen: (m) => {
      if (typeof m.url !== 'string' || m.url.length > 512) return NO('That is not an onion address.');
      if (typeof m.warm !== 'string' || !/^[0-9a-f]{8,64}$/.test(m.warm)) return NO('That way has no name.');
      if (!/^http:\/\/[a-z2-7]{55}d\.onion(\/[!-~]*)?$/.test(m.url)) return NO('That is not an onion address.');
      if (state.tor !== 'up') return NO('Foxy is not connected to Tor.');
      if (!opts.onionPeer) return NO('Their phone could not be reached over Tor.');
      return ['connected', null];
    },
    onionDrop: () => ['ok', null],
    /* The phone's own NUT-17 socket for a mint quote (iOS PERF-APP-06; DeliveryBridge's MintQuoteBridge on Android): a mint's address
     * and a quote it uses and a circuit's name are strings, Tor only, and the socket is "ok" once opened; `mintQuoteUnsubscribe` lets it
     * go, "ok" whether or not one was open. What the socket hears is pushed by a flow as `_quotePushed` (host.sockets). */
    mintQuoteSubscribe: (m) => {
      if (typeof m.url !== 'string' || typeof m.quote !== 'string' || typeof m.circuit !== 'string') return NO("That is not a quote of a mint Foxy uses.");
      if (state.tor !== 'up') return NO('Foxy is not connected to Tor.');
      host.sockets.set(m.quote, m.url);
      return ['ok', null];
    },
    mintQuoteUnsubscribe: (m) => { host.sockets.delete(String(m.quote)); return ['ok', null]; },
    /* As DeliveryBridge.nostrSend and NostrDelivery answer (ENG-677): a target, a body of at
     * most 32767 UTF-8 bytes, an nprofile that reads, and relays that are wss (each once, at
     * most five, the fallbacks when it names none); Tor only. Every relay takes the wrap, as
     * relays do, so the answer is how many there were; the receiver named by `o.nostrPeer`
     * gets it if its key is the one the request named and is still listening. */
    nostrSend: (m) => {
      if (typeof m.target !== 'string' || !m.target) return NO('That request names no Nostr address.');
      const body = typeof m.body === 'string' ? m.body : '';
      if (!body || Buffer.byteLength(body, 'utf8') > 32767) return NO('That payment is too large to send over Nostr.');
      const profile = readNprofile(m.target);
      if (!profile) return NO('The payment could not be sent over Nostr.');
      const named = profile.relays.length ? profile.relays : FALLBACK_RELAYS;
      const relays = [...new Set(named.map((r) => r.trim()).filter((r) => /^wss:\/\/[!-~]+$/.test(r)))].slice(0, 5);
      if (!relays.length) return NO('The payment could not be sent over Nostr.');
      if (state.tor !== 'up') return NO('No relay took the payment: Foxy is not connected to Tor.');
      if (opts.nostrPeer) opts.nostrPeer.deliverNostr(profile.pubkey, body);
      // every relay takes it; iOS answers at the first that does (since Build 26), Android still counts them all
      return [String(opts.phase ? relays.length : 1), null];
    },
    /* As Android's TapBridge answers (ENG-670; FoxyBridge+Tap.swift `handleTapReceiveStart`,
     * TapLink.swift `cbState`): a non-empty payload TapRules.kt (TapProtocol.isPayload)
     * would refuse is refused with its words, making no receiver; otherwise "ok", and
     * the receiver this makes says its radio after the reply: `unsupported` on a phone
     * without a Bluetooth LE peripheral (ENG-656), `searching` once on the air, or `off`
     * or `denied`. A receiver already held takes the payload and says nothing more. */
    tapReceiveStart: (m) => {
      const payload = typeof m.payload === 'string' ? m.payload : '';
      if (payload !== '' && !TapRules.isPayload(payload)) return NO(TapRules.NOT_PAYABLE);
      state.offered = payload;
      state.early = !!m.early;
      if (!state.receiverHeld) {
        state.receiverHeld = true;
        const stage = state.bluetooth === 'allowed' ? 'searching' : state.bluetooth;
        host.afterReply(() => host.pushAs('_tap', { side: 'receive', stage }));
      }
      return ['ok', null];
    },
    tapReceiveStop: () => { state.receiverHeld = false; state.linked = false; return ['ok', null]; },
    /* The payer's listen as Android's TapBridge serves it (ENG-671; FoxyBridge+Tap.swift
     * `handleTapPayStart`): `now` answered at once; otherwise the listen before is ended
     * ("Started again.") and this one is answered only with an offer (host.payer.link), or
     * by tapPayStop and the page going ("Stopped."). A phone whose Bluetooth cannot listen
     * says so as a stage, once, after the call, and the call stays open: nothing for the
     * page to ask again (ENG-658). */
    tapPayStart: (m) => {
      if (m.now) { if (state.pay) state.pay.nudged = true; return ['ok', null]; }
      endPay('Started again.');
      state.payLinked = false;
      return new Promise((resolve) => {
        state.pay = { resolve, nudged: false };
        if (state.bluetooth !== 'allowed') setTimeout(() => host.pushAs('_tap', { side: 'pay', stage: state.bluetooth }), 0);
      });
    },
    /* The payment over the held link (TapBridge.kt `tapSend`): the receiver's M6 as it
     * sealed it, which host.payer sets (state.payM6). */
    tapSend: (m) => {
      if (!m.body) return NO('There is nothing to hand over.');
      if (!state.payLinked) return NO('That phone is no longer connected.');
      state.paySent.push(m.body);
      return [state.payM6, null];
    },
    /* The receiving side's words over a link (TapBridge.kt): only a linked receiver
     * can send M7, M9 or M11; the payer of host.tap keeps any change at once. */
    tapChange: (m) => {
      if (!m.body) return NO('There is no change to send.');
      if (!state.linked) return NO('That phone is no longer connected.');
      return ['ok', null];
    },
    tapChangeKept: () => { if (!state.changeWaiting) return NO('No change is waiting to be kept.'); state.changeWaiting = false; return ['ok', null]; },
    tapAsking: () => [state.linked ? 'ok' : 'no link', null],
    tapChangeDue: () => ['ok', null],
    tapQuote: () => (state.payLinked ? ['ok', null] : NO('That phone is no longer connected.')),
    tapTerms: () => (state.linked ? ['ok', null] : NO('That phone is no longer connected.')),
    tapPayStop: () => { endPay('Stopped.'); state.payLinked = false; return ['ok', null]; },
    /* The gate's own global first, then the reply, in iOS's order (FoxyBridge+Tap.swift
     * `handleBluetoothAsk`): the first-install screen leaves only on the push. The
     * state is the phone's (o.bluetooth), "unsupported" without Bluetooth (ENG-656). */
    bluetoothAsk: () => { host.global('__foxyBluetoothAnswer', state.bluetooth); return [state.bluetooth, null]; },
    shakeStart: () => { state.shakeArmed = true; return ['ok', null]; },
    shakeStop: () => { state.shakeArmed = false; return ['ok', null]; },
    /* The card session as Android answers it since ENG-667 (lib/card-host.js: CardBridge.kt,
     * CardGate.kt): a card behind it when a flow puts one there (`o.card`, `state.card`), and
     * otherwise a phone that cannot read one ("NFC is not available on this phone"). */
    ...CardHost.cardAnswers(host),
    /* As Android answers them since ENG-666 (lib/card-owner.js, CardOwner.kt, CardTime.kt):
     * the owner key and signatures from the seed's words, "bad request" for anything but
     * the six labels and their shapes, and the clock signed by the interim time key. */
    /* the owner key answered is noted for its card in the gate before the page hears it: a claim is this phone's only where it
     * gives the card that key (SeedBridge.cardOwnerKey, CardOwnerGate.noteOwnerKey, iOS 8e70e8d6, B3-H7) */
    cardOwnerKey: (m) => {
      const answer = CardOwner.ownerKey(m, state.seed ? OWNER_SEED : null);
      if (answer[0]) {
        const pub = (() => { try { return JSON.parse(answer[0]).pub; } catch (e) { return null; } })();
        const key = CardOwner.cardKey(m.key);
        if (key && typeof pub === 'string' && /^04[0-9a-f]{128}$/.test(pub)) host.cardGate.ownerKey(key.toString('hex'), pub);
      }
      return answer;
    },
    /* Build 27 (NativeSeedBridge.swift `handleCardOwnerC`; Android: SeedBridge.cardOwnerC, CardOwnerC.kt): a card's c from the
     * words, the envelope and its check only for the card held, as it gave its key in this tap. */
    cardOwnerC: (m) => {
      const key = CardOwner.cardKey(m.key);
      if (key && m.n === undefined && host.cardGate.seen.key !== key.toString('hex')) return NO('bad request');
      return CardOwner.ownerCAnswer(m, state.seed ? OWNER_SEED : null);
    },
    /* Build 27 (FoxyBridge+Flashcard.swift; Android: bridge/CardSecrets.kt): a card's secrets c, kept on the phone by card. */
    cardSecretKeep: (m) => {
      const pt = (v) => typeof v === 'string' && /^0[23][0-9a-f]{64}$/.test(v);
      if (!pt(m.key) || !(m.refundKey === '' || pt(m.refundKey)) || typeof m.c !== 'string' || !/^[0-9a-f]{64}$/.test(m.c) || /^0+$/.test(m.c)) return NO('bad request');
      const list = (state.cardSecrets.get(m.key) || []).filter((x) => x.c !== m.c).concat([{ c: m.c, refundKey: m.refundKey }]);
      if (list.length > 64) return NO('too many secrets kept for that card');
      state.cardSecrets.set(m.key, list);
      return J({ kept: true });
    },
    cardSecretRead: (m) => {
      if (typeof m.key !== 'string' || !/^0[23][0-9a-f]{64}$/.test(m.key)) return NO('bad request');
      return J({ secrets: state.cardSecrets.get(m.key) || [] });
    },
    /* Build 26 (NativeSeedBridge.swift `handleCardOwnerSign`, SeedActions.swift `cardOwnerSign`; Android since stage 3:
     * SeedBridge.cardOwnerSign, CardOwnerGate.kt): a load signs as it always has; a new owner that is no point on P-256
     * is a bad request; every other label signs only by the owner key's rule (lib/card-gate.js), and a record only
     * with this phone's lock key at `refundIndex` as its refund key. */
    cardOwnerSign: (m) => {
      const r = CardOwner.signRequest(m);
      if (!r) return NO('bad request');
      // a load only for the card held, in a session open now (CardOwner.loadSigns, iOS 64b732e3, M5)
      if (r.label === 'load') {
        if (!host.cardGate.loadAllows(m)) return NO('Nothing was changed on the card.');
        return CardOwner.ownerSign(m, state.seed ? OWNER_SEED : null);
      }
      if (r.label === 'set-owner' && !CardOwner.isP256(r.value)) return NO('bad request');
      if (!host.cardGate.allows(m)) return NO('Nothing was changed on the card.');
      if (r.label === 'set-card') {
        if (r.refundIndex === undefined) return NO('Nothing was changed on the card.');
        if (!state.seed) return NO('no seed');
        if (r.value.subarray(1, 34).toString('hex') !== pubOf(r.refundIndex)) return NO('Nothing was changed on the card.');
      }
      return CardOwner.ownerSign(m, state.seed ? OWNER_SEED : null);
    },
    /* The keeper's yes before the tap (Build 26, NativeSeedBridge.swift `handleCardOwnerApprove`; Android since stage 3:
     * SeedBridge.cardOwnerApprove): the shapes CardOwner.approval takes (lib/card-owner.js `approval`), the keeper's
     * answer in the phone's own dialog (state.cardYes), and the yes kept for the next card session (lib/card-gate.js),
     * where the owner key's rule holds every signature to it. */
    cardOwnerApprove: (m) => {
      if (!CardOwner.approval(m)) return NO('bad request');
      if (!state.cardYes) return NO('Nothing was changed on the card.');
      host.approvals.push(m);
      host.cardGate.approve(m);
      return J({ approved: true });
    },
    /* The Ecash ID (Build 26, NativeSeedBridge.swift and CashuID.swift): the ID key, the delivery and recovery keys and
     * the paying key are HMACs of this phone's made-up seed, made into secp256k1 keys; the binding is a real BIP-340
     * signature (the page's own CashuTS signs it, as the page's cidBound checks it), the tag a real x(d·peer), the
     * base a real HMAC as CashuID.payBase makes it. What the one-time keys sign is made up, as the secrets are. */
    cashuIdPublic: (m = {}) => {
      // several IDs (iOS 29f02f26): `index`, a whole number, ID 0 where none is given
      const index = m.index === undefined ? 0 : m.index;
      if (!Number.isInteger(index) || index < 0 || index > 0x7fffffff) return NO('bad request');
      if (!state.seed) return NO('no seed');
      const k = cid(index);
      return J({ id: k.id.toString('hex'), nostr: k.nostr.toString('hex'), sig: k.sig(), recovery: k.recovery.toString('hex') });
    },
    cashuIdSign: (m) => {
      const list = Array.isArray(m.pieces) ? m.pieces : [];
      if (!list.length || list.length > 100 || !list.every((p) => p && isLockSecret(p.secret) && isPointHex(p.e))) return NO('bad request');
      if (!state.seed) return NO('no seed');
      return J({ sigs: list.map((p) => madeUp('sign|' + p.secret + '|' + p.e, 64)) });
    },
    cashuIdSignUnblinded: (m) => {
      const list = Array.isArray(m.secrets) ? m.secrets : [];
      if (!list.length || list.length > 100 || !list.every(isLockSecret)) return NO('bad request');
      if (!state.seed) return NO('no seed');
      return J({ sigs: list.map((x) => madeUp('unblinded|' + x, 64)) });
    },
    cashuIdTag: (m) => {
      if (!isPointHex(m.peer) || !isPointHex(m.e)) return NO('bad request');
      if (!state.seed) return NO('no seed');
      const x = secpShared(cid().d, m.peer.toLowerCase());
      if (!x) return NO('That is not a payment to this Ecash ID.');
      return J({ tag: crypto.createHash('sha256').update(Buffer.concat([Buffer.from('foxy-cashu-id-from-v1'), x, Buffer.from(m.e, 'hex')])).digest('hex') });
    },
    cashuIdEphemeral: (m) => {
      if (!isPointHex(m.to) || !Number.isInteger(m.index) || m.index < 0 || m.index > 0xffffffff
        || !Number.isInteger(m.locktime) || m.locktime < 0) return NO('bad request');
      if (!state.seed) return NO('no seed');
      const msg = Buffer.alloc(12);
      msg.writeUInt32BE(m.index, 0);
      msg.writeBigUInt64BE(BigInt(m.locktime), 4);
      return J({ base: crypto.createHmac('sha256', cid().pay).update(Buffer.concat([Buffer.from('foxy-cashu-id-e-v1'), Buffer.from(m.to, 'hex'), msg])).digest('hex') });
    },
    /* Its inbox (FoxyBridge+CashuID.swift): "1" once a relay listens, "0" when none would (o.nostrDeaf); what the relays
     * hand it is pushed by host.cashuId (below), only while it is open. */
    cashuIdInboxOpen: (m) => {
      if (!state.seed) return NO('no seed');
      state.cid.open = !opts.nostrDeaf;
      state.cid.days = Array.isArray(m.days) ? m.days : [];
      // several IDs: [[index, oldest day], …] (CashuIdBridge.listenIds)
      state.cid.ids = Array.isArray(m.ids) ? m.ids.filter((x) => Array.isArray(x) && x.length === 2 && x.every(Number.isInteger)) : [];
      state.cid.any = Array.isArray(m.any) ? m.any.filter((x) => /^[0-9a-fA-F]{8}$/.test(String(x))) : [];
      return [state.cid.open ? '1' : '0', null];
    },
    cashuIdCopiesOpen: () => {
      if (!state.seed) return NO('no seed');
      state.cid.copies = !opts.nostrDeaf;
      return [state.cid.copies ? '1' : '0', null];
    },
    cashuIdInboxClose: () => { state.cid.open = false; state.cid.copies = false; return ['ok', null]; },
    /* The till (FoxyBridge+Till.swift): the message's own id is the cashier code's id. */
    tillKeyMake: (m) => {
      if (!/^[0-9a-f]{16}$/.test(String(m.id))) return NO('That is not a cashier code.');
      if (!state.tillKeys.has(m.id)) state.tillKeys.set(m.id, crypto.randomBytes(32).toString('hex'));
      return [nprofile(state.tillKeys.get(m.id), INBOX_RELAYS), null];
    },
    tillKeyDrop: (m) => {
      if (!/^[0-9a-f]{16}$/.test(String(m.id))) return NO('That is not a cashier code.');
      state.tillOpen.delete(m.id);
      state.tillKeys.delete(m.id);
      return ['ok', null];
    },
    tillInboxOpen: (m) => {
      if (!Array.isArray(m.ids)) return NO('No cashier codes were named.');
      state.tillOpen = new Set();
      if (opts.nostrDeaf) return ['0', null];
      for (const id of m.ids) {
        if (state.tillOpen.size === 8) break;
        if (/^[0-9a-f]{16}$/.test(String(id)) && state.tillKeys.has(id)) state.tillOpen.add(id);
      }
      return [String(state.tillOpen.size), null];
    },
    tillInboxClose: () => { state.tillOpen = new Set(); return ['ok', null]; },
  };

  /* The Ecash ID's keys, made once from this phone's made-up seed: ID 0's as before there were several, each other index's
   * its own. */
  const cidKeysAt = new Map();
  function cid(index = 0) {
    if (cidKeysAt.has(index)) return cidKeysAt.get(index);
    const key = (what) => secpScalar(crypto.createHmac('sha256', SEED).update('cashu id|' + (index ? index + '|' : '') + what).digest());
    const d = key('id'), q = key('delivery'), r = key('recovery');
    const id = secpPublic(d), nostr = secpPublic(q).subarray(1), recovery = secpPublic(r).subarray(1);
    const digest = crypto.createHash('sha256').update(Buffer.concat([Buffer.from('foxy-cashu-id-bind-v1'), id, nostr])).digest('hex');
    const keys = { d, id, nostr, recovery, pay: key('pay'), sig: () => host.window.CashuTS.schnorrSignDigest(digest, d.toString('hex')) };
    cidKeysAt.set(index, keys);
    return keys;
  }
  const madeUp = (what, bytes) => {
    let out = Buffer.alloc(0), i = 0;
    while (out.length < bytes) out = Buffer.concat([out, crypto.createHmac('sha256', SEED).update(what + '|' + (i++)).digest()]);
    return out.subarray(0, bytes).toString('hex');
  };

  /* TorReturn's two stages, as TorService.silentAskings answers the page: from launch, at most once a minute, and
   * inside that minute the second stage decides (build 4, REL-CONN-23). */
  function torRebuild(silent) {
    const t = state.tor_return, now = Date.now();
    if (!(t.lastAsked && now - t.lastAsked < 60000)) {
      if (silent < 3) return 'counted';
      if (state.tor !== 'up') return 'no control link';
      t.lastAsked = now; t.rebuiltAt = now; t.times = []; t.heard = false; t.restarted = false;
      return 'rebuilding';
    }
    if (!t.rebuiltAt) return 'no new circuits asked for on this return';
    if (t.restarted) return 'already restarted on this return';
    if (t.heard) return 'a host answered since the return';
    t.times = t.times.concat(now).filter((x) => now - x <= 20000);
    if (t.times.length < 3) return 'counted after new circuits';
    if (t.lastNudge && now - t.lastNudge < 300000) return 'Tor\'s connections started again a moment ago';
    if (state.tor !== 'up') return 'no control link';
    t.restarted = true; t.lastNudge = now; t.times = [];
    return 'restarting';
  }
  /* Foxy came back from the background with Tor parked (TorService.resumed): both stages count afresh. */
  host.returned = () => {
    const t = state.tor_return;
    t.rebuiltAt = 0; t.heard = false; t.restarted = false; t.times = [];
  };
  /* A host answered through the route, whatever it said (Route.start's `counted`). */
  host.hostAnswered = () => { state.tor_return.heard = true; state.tor_return.times = []; };

  /* What the relays hand this phone's open inboxes (Build 26): a payment to the Ecash ID (`_cashuIdArrived`), one of its
   * own copies after a restore (`_cashuIdCopy`), the ANY WALLET requests heard to their end (`_cashuIdAnyHeard`), and a
   * cashier's payment to a till code (`_tillArrived`). Each only while that inbox is open, as a relay reaches only a
   * socket that is there; each returns what the page answered, or undefined when nothing was open. */
  host.cashuId = {
    arrive: (body) => (state.cid.open ? host.pushAs('_cashuIdArrived', body) : undefined),
    copy: (body) => (state.cid.copies ? host.pushAs('_cashuIdCopy', body) : undefined),
    anyHeard: () => (state.cid.open ? host.pushAs('_cashuIdAnyHeard', state.cid.any.join(',')) : undefined),
    // the IDs whose REQs have all ended at the relay listening, on UTC day `day` (several IDs, CashuIdBridge `_cashuIdHeard`)
    heard: (day, ids) => host.pushAs('_cashuIdHeard', day, ids),
  };
  host.till = { arrive: (id, body) => (state.tillOpen.has(id) ? host.pushAs('_tillArrived', id, body) : undefined) };
  /* A shake (Build 26, FoxyBridge+Tap.swift `shaken`): TAP while the receive screen armed it, else `_shaken()`. */
  host.shake = () => (state.shakeArmed ? host.pushAs('_tap', { side: 'receive', stage: 'shake' }) : host.pushAs('_shaken'));

  host.answerers = answer;
  /* Every `_tap` pushed through pushAs, its payload as said ({side, stage, …}). */
  host.taps = [];

  /* A listen waiting for an offer is answered with [why] and let go (TapBridge.kt `endTapPay`). */
  function endPay(why) {
    const p = state.pay;
    state.pay = null;
    if (p) p.resolve([null, why]);
  }
  host.endPay = endPay;

  /* Push into the page, as native does with evaluateJavaScript. */
  host.push = (name, arg) => {
    const w = host.window;
    host.pushes.push(name);
    // change handed over on a tap: native holds the answer until the page says it kept it (FoxyBridge+Tap.swift)
    if (name === '_tapChange') state.changeWaiting = true;
    const W = w && w.FoxyWallet;
    if (!W || typeof W[name] !== 'function') return undefined;
    return W[name](arg);
  };

  /* A push native makes after the reply it is answering (`afterReply`), as the
   * contract's push: refused, like `global`, when its phase is later than the host's. */
  let afterReplies = [];
  host.afterReply = (fn) => { afterReplies.push(fn); };
  /* the mint quotes the phone holds a socket for: quote -> the mint's address (`mintQuoteSubscribe`) */
  host.sockets = new Map();
  host.pushAs = (name, arg, ...more) => {
    const entry = BY_NAME.get(name);
    if (!entry || entry.kind !== 'push') { violate('unknown', 'native pushes ' + name + ', which is not a push in contract.json'); return undefined; }
    if (opts.phase && laterThan(entry.phase, opts.phase)) {
      violate('unserved', opts.phase + ' pushes ' + entry.phase + ' push "' + name + '"');
      return undefined;
    }
    // an object argument is the payload itself (`_tap({side, stage})`), and has the contract's shape
    if (arg && typeof arg === 'object') {
      const p = check(entry.payloadSchema, arg);
      if (p.length) violate('payload', name + ': ' + p.join('; '));
    }
    // each `_tap` as it was said, so a flow can tell the receiving side's from the paying side's (ENG-671)
    if (name === '_tap' && arg && typeof arg === 'object') host.taps.push(Object.assign({}, arg));
    if (!more.length) return host.push(name, arg);
    // positional arguments (`_requestPaid(body, answerId, "tap")`), each the type its field gives
    const fields = Object.entries(entry.payloadSchema.fields);
    const args = [arg, ...more];
    if (args.length > fields.length) violate('payload', name + ': ' + args.length + ' arguments for ' + fields.length + ' fields');
    const p = check(entry.payloadSchema, Object.fromEntries(fields.slice(0, args.length).map(([k], i) => [k, args[i]])));
    if (p.length) violate('payload', name + ': ' + p.join('; '));
    host.pushes.push(name);
    const W = host.window && host.window.FoxyWallet;
    if (!W || typeof W[name] !== 'function') return undefined;
    return W[name](...args);
  };

  /* A payer over a receiver's link, as Android's TapReceiver tells the page of one
   * (TapBridge.kt, TapGattServer.kt): `near` (the edge it chose), `link` (its first
   * word, then the four digits), `pay` (a payment that crossed the link, pushed as
   * `_requestPaid(body, key, "tap")`; resolves with the page's answer, as M6 carries
   * it: [status, why]), `shake` (pressed only while shake to TAP is armed), `gone`.
   * Needs a receiver on the air (o.bluetooth 'allowed' and a tapReceiveStart). */
  host.tap = {
    near: (edge) => host.pushAs('_tap', { side: 'receive', stage: 'nearby', edge }),
    link: (code) => {
      if (state.bluetooth !== 'allowed' || !state.receiverHeld) { violate('tap', 'a payer linked with no receiver on the air'); return; }
      host.pushAs('_tap', { side: 'receive', stage: 'connecting' });
      host.pushAs('_tap', { side: 'receive', stage: 'code', code });
      state.linked = true;
    },
    pay: (body) => new Promise((resolve) => {
      if (!state.linked) { violate('tap', 'a payment over no link'); resolve(null); return; }
      const key = crypto.randomBytes(16).toString('hex');
      state.answers.set(key, (status, said) => {
        // the reason alone, read back out of the payer's JSON (FoxyBridge+Tap.swift 107-110)
        const why = status === 200 ? '' : (JSON.parse(said).error || '');
        state.m6.push([status, why]);
        resolve([status, why]);
      });
      host.pushAs('_requestPaid', body, key, 'tap');
    }),
    shake: () => { if (state.shakeArmed) host.pushAs('_tap', { side: 'receive', stage: 'shake' }); },
    gone: () => { state.linked = false; host.pushAs('_tap', { side: 'receive', stage: 'gone' }); },
  };

  /* A receiver the payer's listen hears, as Android's TapPayer tells the page of one
   * (TapBridge.kt, TapPayer.kt; ENG-671): `nearby` (TAP TO PAY, with this screen's edge),
   * `far`, `link` (connecting, linked, and the listen answered {payload, code}), `change`
   * (`_tapChange`, answered with tapChangeKept), `terms` (`_tapTerms`), `asking`, and
   * `gone` (the held link went). Needs a listen (a tapPayStart on o.bluetooth 'allowed'). */
  host.payer = {
    nearby: (edge) => host.pushAs('_tap', { side: 'pay', stage: 'nearby', edge }),
    far: () => host.pushAs('_tap', { side: 'pay', stage: 'far' }),
    link: (payload, code) => {
      const p = state.pay;
      if (state.bluetooth !== 'allowed' || !p) { violate('tap', 'a receiver linked with no listen'); return; }
      host.pushAs('_tap', { side: 'pay', stage: 'connecting' });
      host.pushAs('_tap', { side: 'pay', stage: 'linked' });
      state.pay = null;
      state.payLinked = true;
      p.resolve([JSON.stringify({ payload, code }), null]);
    },
    change: (token) => { if (!state.payLinked) { violate('tap', 'change over no link'); return; } host.pushAs('_tapChange', token); },
    terms: (text) => { if (!state.payLinked) { violate('tap', 'terms over no link'); return; } host.pushAs('_tapTerms', text); },
    asking: () => host.pushAs('_tap', { side: 'pay', stage: 'asking' }),
    gone: () => { state.payLinked = false; },
  };

  /* A payment posted to this phone's onion inbox (OnionInbox → DeliveryBridge.paymentArrived):
   * `_requestPaid(body, key)` pushed into the page with a fresh 32-hex key, and the
   * payer answered "status\nbody" once the page says how it went (`inboxAnswer`), or
   * 404 for an address this phone is not answering. Refused, as a push, on a host
   * whose phase is earlier than the push's. */
  /* A gift wrap for `key` that a relay hands this phone's Nostr inbox (NostrInbox → DeliveryBridge.
   * nostrPaymentArrived): `_requestPaid(body, "")` pushed into the page when the key is the one
   * its request named and is still open, once per wrap. Nobody waits on the answer: the payer
   * published and walked away, so no key goes in the answers table. A key that was closed (or
   * never this phone's) hears nothing: the relay keeps the wrap, unread. Refused, as a push, on
   * a host whose phase is earlier than the push's. */
  host.deliverNostr = (key, body) => {
    if (!state.nostr || state.nostr.key !== key) return false;
    const entry = BY_NAME.get('_requestPaid');
    if (opts.phase && laterThan(entry.phase, opts.phase)) {
      violate('unserved', opts.phase + ' pushes ' + entry.phase + ' push "_requestPaid"');
      return false;
    }
    host.pushes.push('_requestPaid');
    setTimeout(() => {
      const W = host.window && host.window.FoxyWallet;
      if (W && typeof W._requestPaid === 'function') W._requestPaid(body, '');
    }, 0);
    return true;
  };

  host.deliver = (url, body) => new Promise((resolve) => {
    if (!state.inbox || url !== state.inbox) { resolve('404\n'); return; }
    const entry = BY_NAME.get('_requestPaid');
    if (opts.phase && laterThan(entry.phase, opts.phase)) {
      violate('unserved', opts.phase + ' pushes ' + entry.phase + ' push "_requestPaid"');
      resolve('404\n');
      return;
    }
    const key = crypto.randomBytes(16).toString('hex');
    // the same table a tap's payment waits in (InboxAnswers.onion)
    state.answers.set(key, (status, said) => {
      host.inboxAnswers.push([status, said]);
      resolve(status + '\n' + said);
    });
    host.pushes.push('_requestPaid');
    setTimeout(() => {
      const W = host.window && host.window.FoxyWallet;
      if (W && typeof W._requestPaid === 'function') W._requestPaid(body, key);
    }, 0);
  });

  /* Call a window global native defines no member for (`__foxyBluetoothAnswer`), as
   * native evaluates `window.X && window.X(arg)`: on a later turn, never inside the
   * page's own postMessage call, and before a reply scheduled after it. */
  host.global = (name, arg) => {
    const entry = BY_NAME.get(name);
    if (!entry || entry.kind !== 'global') { violate('unknown', 'native calls ' + name + ', which is not a global in contract.json'); return; }
    if (opts.phase && laterThan(entry.phase, opts.phase)) {
      violate('unserved', opts.phase + ' pushes ' + entry.phase + ' global "' + name + '"');
      return;
    }
    host.pushes.push(name);
    setTimeout(() => {
      const w = host.window;
      if (w && typeof w[name] === 'function') w[name](arg);
    }, 0);
  };

  function reply(entry, id, text, error) {
    const problems = replyProblems(entry, text, error);
    if (problems.length) host.replyProblems.push(entry.name + ': ' + problems.join('; '));
    host.answered.push([entry.name, text, error]);
    setTimeout(() => {
      const W = host.window && host.window.FoxyWallet;
      if (W && W._scanResult) W._scanResult(id, text === null ? null : text, error === null ? null : error);
    }, 0);
  }

  /* window.webkit.messageHandlers.foxy.postMessage */
  host.postMessage = (raw, w) => {
    if (w) host.window = w;
    // 1. the string bridge
    const notJson = [];
    plainJson(raw, 'message', notJson);
    if (notJson.length) violate('not-json', notJson.join('; '));
    let m;
    try { m = JSON.parse(JSON.stringify(raw)); } catch (e) { violate('not-json', String(e)); return; }
    host.posted.push(m);
    // 2. dispatch, as FoxyBridge.dispatch
    if (m === null || typeof m !== 'object' || Array.isArray(m)) { violate('unknown', 'a message that is not an object: ' + JSON.stringify(m)); return; }
    if (typeof m.haptic === 'string') {
      count('haptic');
      const p = check(BY_NAME.get('haptic').payloadSchema, m);
      if (p.length) violate('payload', 'haptic: ' + p.join('; '));
      return;
    }
    if (typeof m.action !== 'string' || typeof m.id !== 'string') {
      const fits = MESSAGES.filter((e) => e.name !== 'haptic' && !check(e.payloadSchema, m).length);
      if (!fits.length) violate('unknown', 'a message with no action/id the contract does not list: ' + JSON.stringify(m).slice(0, 200));
      else count(fits[0].name);
      return;
    }
    const entry = ACTIONS.get(m.action);
    if (!entry) {
      violate('unknown', 'action "' + m.action + '" is not in contract.json');
      // as iOS answers it: FoxyBridge.userContentController, `.unknown`
      reply({ name: m.action, reply: { format: 'text' } }, m.id, null, 'Unknown action: ' + m.action);
      return;
    }
    count(m.action);
    // the native store's batch (webstore/StoreLink): written to the file, then FoxyStore._durable on a later turn; never
    // answered. Served whatever the host's phase: from Build 27 the page cannot start without its store.
    if (m.action === 'storePut') {
      const p0 = check(entry.payloadSchema, m);
      if (p0.length) violate('payload', 'storePut: ' + p0.join('; '));
      if (!host.file) { violate('store', 'a batch posted with no store given'); return; }
      if (m.gen !== (host.gen || 1)) { violate('store', 'a batch from page ' + m.gen); return; }
      if (m.seq !== (host.storeSeq || 0) + 1) { violate('store', 'batch ' + m.seq + ' after ' + (host.storeSeq || 0)); return; }
      host.storeSeq = m.seq;
      for (const op of m.ops) {
        if (!Array.isArray(op) || typeof op[0] !== 'string') { violate('store', 'an op that is not [key, value]'); continue; }
        if (op[1] === null) host.file.delete(op[0]); else host.file.set(op[0], String(op[1]));
      }
      const gen = m.gen, seq = m.seq;
      setTimeout(() => {
        const w2 = host.window;
        host.pushes.push('_durable');
        if (w2 && w2.FoxyStore && typeof w2.FoxyStore._durable === 'function') w2.FoxyStore._durable(gen, seq);
      }, 0);
      return;
    }
    // the store's stamps on a gated message (w, wg, dl: foxy-store.js `post`), read and taken off by the gate before the
    // handler sees the message (webstore/StoreLink): each a whole number, wg this page's gen
    // (a free action is never stamped)
    if ('wg' in m) {
      if (!Number.isInteger(m.w) || m.wg !== (host.gen || 1) || !(m.dl === undefined || typeof m.dl === 'number')) violate('store', m.action + ': stamps ' + JSON.stringify([m.w, m.wg, m.dl]));
      delete m.w; delete m.wg; delete m.dl;
    }
    // 3. the payload
    const p = check(entry.payloadSchema, m);
    if (p.length) violate('payload', m.action + ': ' + p.join('; ') + ' — ' + JSON.stringify(m).slice(0, 200));
    // 4. the answer
    if (opts.silent && opts.silent.has(m.action)) return;
    if (opts.phase && laterThan(entry.phase, opts.phase)) {
      if (!entry.p1 && opts.unknown && opts.unknown.has(m.action)) {
        reply({ name: m.action, reply: { format: 'text' } }, m.id, null, 'Unknown action: ' + m.action);
        return;
      }
      if (!entry.p1) {
        violate('unserved', opts.phase + ' has no answer for ' + entry.phase + ' action "' + m.action + '" and the contract gives it no p1 stub');
        reply({ name: m.action, reply: { format: 'text' } }, m.id, null, 'Unknown action: ' + m.action);
        return;
      }
      reply(entry, m.id, entry.p1.text, entry.p1.error);
      return;
    }
    const over = opts.answers && opts.answers[m.action];
    afterReplies = [];
    const got = (over && over(m, host)) || answer[m.action](m, host);
    // an answer that takes a while (a card's, ENG-667; a post to another phone, ENG-672): replied when it comes, as native's
    if (got && typeof got.then === 'function') {
      const after = afterReplies.splice(0);
      got.then((g) => {
        reply(entry, m.id, g[0], g[1]);
        for (const fn of after) setTimeout(fn, 0);
      });
      return;
    }
    reply(entry, m.id, got[0], got[1]);
    // scheduled after the reply's own turn, so the page hears the answer first
    for (const fn of afterReplies.splice(0)) setTimeout(fn, 0);
  };

  /* the answers themselves, for a test that replays what a lying page would post */
  host.answer = answer;
  return host;
}

module.exports = { makeHost, snapshot, replyProblems, laterThan, answerBody, appleJson, ONION_ID, FALLBACK_RELAYS, INBOX_RELAYS, PHASE_ORDER, CONTRACT };
