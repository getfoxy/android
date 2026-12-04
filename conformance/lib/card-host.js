'use strict';
/* card-host.js — the fake host's card session, as Android answers it (ENG-667).
 *
 * The five actions (cardBegin, cardSend, cardSay, cardAgain, cardEnd) and the
 * `_card` push, by the rules of bridge/CardBridge.kt and flashcard/CardGate.kt
 * (FoxyBridge+Flashcard.swift and CardGate.swift at the pin): one session at a
 * time; the page's line cut to one printable line of 120; every command read
 * by the gate before it is carried (the Cashu Card's applet chosen by its whole
 * name first, and only a card that answers 02 03 or later, or 03 at any minor, is chosen; then only
 * the 36 instructions under class B0: CardGate.swift's at Build 27); the
 * applet chosen again after a card comes back; progress pushed only from the
 * session in hand, before the reply it goes with; and the link's words for
 * each way a session ends.
 *
 * Behind it is a card: `host.state.card`, a model of iOS's tests/flashcard-card.js
 * (lib/flashcard-card.js, `makeCard`), or null for a phone that cannot read
 * one, or 'away' for a sheet nobody holds a card to (it times out).
 * `host.state.cardPull` set to N lets N more commands through and then takes
 * the card away, as getfoxy/card's simulator does (`ctl pull N`).
 */

/* flashcard/CardGate.kt: CASHU_APPLET, the Cashu Card's, alone (Build 27) */
const CASHU_APPLET = 'f043415348554341524401';
const APPLETS = [CASHU_APPLET];
const APPLET_CLASS = 0xb0;
const LEAST_MINOR = 0x03;
/* flashcard/CardGate.kt: MAJOR_THREE, software 3.0 at any minor (iOS 34c5ee64, D205) */
const MAJOR_THREE = 0x03;
const INSTRUCTIONS = new Set([0x01, 0x10, 0x11, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1c, 0x1d, 0x1e, 0x1f, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27,
  0x28, 0x29, 0x2a, 0x2b, 0x2c, 0x30, 0x31, 0x32, 0x33, 0x34, 0x36, 0x37, 0x38, 0x40, 0x41, 0x42, 0x43, 0x44, 0x45, 0x51, 0x53]);
/* cardEnd's outcomes that end the sheet with the tick (CardGate.END_MARKS); every other is the "!" */
const CHECK_OUTCOMES = new Set(['done', 'released']);
/* cardSendMany (CardGate.batch, PERF-CARD-08): at most this many, or BATCH_MOST_READS where every one only reads; each
 * one of BATCH_INSTRUCTIONS, KEYSET_KEYS (38) only with P1 = 1 or 3 */
const BATCH_MOST = 16;
const BATCH_MOST_READS = 32;
const BATCH_INSTRUCTIONS = new Set([0x01, 0x10, 0x16, 0x17, 0x19, 0x1a, 0x23, 0x26, 0x27, 0x30, 0x38]);
const BATCH_READS = new Set([0x01, 0x10, 0x16, 0x17, 0x19, 0x1a]);
const batchable = (b) => b && BATCH_INSTRUCTIONS.has(read(b)) && (read(b) !== 0x38 || b[2] === 0x01 || b[2] === 0x03);
const LONGEST = 4 + 1 + 255 + 1;
const SCANNING = 'Reading the card';
const STAGES = new Set(['connected', 'say', 'end', 'lost']);
/* flashcard/CardLink.kt `CardLinkError` (CardLink.swift's words) */
const WORDS = { unavailable: 'NFC is not available on this phone', cancelled: 'the session was cancelled', timedOut: 'the session timed out', lost: 'the tag was lost' };
/* bridge/CardBridge.kt */
const NOT_A_COMMAND = 'That is not a command for a card.';
const NOT_FOXYS = 'That is not a command Foxy sends to a card.';
const BEGIN_LINE = 'Hold the card to the back of the phone';
const AGAIN_LINE = 'Hold the card here again';

function bytes(hex) {
  if (typeof hex !== 'string' || !hex.length || hex.length % 2 || hex.length > LONGEST * 2 || !/^[0-9a-fA-F]*$/.test(hex)) return null;
  return Buffer.from(hex, 'hex');
}

/* 'select', the instruction byte, or null: CardGate.read */
function read(b) {
  if (!b || b.length < 4 || b.length > LONGEST) return null;
  const after = b.length - 4;
  let data = Buffer.alloc(0);
  if (after > 1) {
    const lc = b[4];
    if (lc <= 0 || !(after === 1 + lc || after === 2 + lc)) return null;
    data = b.subarray(5, 5 + lc);
  }
  if (b[0] === 0x00 && b[1] === 0xa4) return (b[2] === 0x04 && b[3] === 0x00 && APPLETS.includes(data.toString('hex'))) ? 'select' : null;
  return (b[0] === APPLET_CLASS && INSTRUCTIONS.has(b[1])) ? b[1] : null;
}

const allows = (b, selected) => { const c = read(b); return c === 'select' || (c !== null && selected); };
const succeeded = (answer) => /9000$/i.test(answer);
/* CardGate.chosen: 02 and a minor of LEAST_MINOR or more, or MAJOR_THREE and any minor, then 9000 */
const chosen = (answer) => {
  const b = Buffer.from(String(answer), 'hex');
  if (b.length !== 4 || b[2] !== 0x90 || b[3] !== 0) return false;
  return (b[0] === 2 && b[1] >= LEAST_MINOR) || b[0] === MAJOR_THREE;
};

/* CardGate.line: control and format characters and line breaks out, then 120 characters as a person counts them */
function line(text) {
  const kept = Array.from(String(text == null ? '' : text)).filter((c) => !/[\p{Cc}\p{Cf}\u2028\u2029]/u.test(c)).join('');
  const seg = new Intl.Segmenter(undefined, { granularity: 'grapheme' });
  return Array.from(seg.segment(kept)).slice(0, 120).map((s) => s.segment).join('');
}

function cardAnswers(host) {
  const state = host.state;
  /* the owner key's rule (lib/card-gate.js), told of every session and of every answer from the session in hand */
  const gate = () => host.cardGate || { begin() {}, again() {}, end() {}, saw() {} };
  let session = null;      // { card, selected, open }
  const progress = (s, stage, text) => {
    if (session !== s || !STAGES.has(stage)) return;
    host.cardSheet.push(stage + ': ' + line(text));
    // before the reply it goes with, as the link tells the page before it answers
    setTimeout(() => host.pushAs('_card', { stage, text: line(text) }), 0);
  };
  host.cardSheet = [];
  host.cardCarried = [];
  /* cardTimes (iOS b19/card-speed, CardTimes.kt): a debug build's list of each command of the session, [ins, p1, sw, ms,
   * kind], and how many times the sheet looked again; begun again at each cardBegin and after each answer. The fake card
   * takes no time: 0 ms. state.cardTimesOff answers as a release build does. */
  let times = { looks: 0, c: [] };
  const timeOf = (hex, answer) => {
    const b = Buffer.from(hex, 'hex');
    if (times.c.length >= 400 || b.length < 4) return;
    const a = answer ? String(answer) : '';
    const sw = a.length >= 4 ? a.slice(-4) : '';
    const kind = sw === '6a98' ? 'hold' : (b[1] === 0x24 && sw === '9000' && a.length === 8 ? 'not-yet' : 'work');
    times.c.push([(b[0] === 0 && b[1] === 0xa4) ? 0xa4 : b[1], b[2], sw, 0, kind]);
  };
  const cardTimes = () => {
    if (state.cardTimesOff) return [null, 'off'];
    const text = JSON.stringify({ c: times.c, looks: times.looks });
    times = { looks: 0, c: [] };
    return [text, null];
  };
  host.cardAgainAt = [];     // where in cardCarried each card found again by cardAgain begins

  const cardBegin = (m) => {
    const text = line(m.text);
    if (session) { const old = session; session = null; host.cardHeld = false; old.open = false; gate().end(); }
    const card = state.card;
    if (!card) return [null, WORDS.unavailable];
    if (card === 'away') return [null, WORDS.timedOut];
    const s = { card, selected: false, open: true };
    session = s;
    host.cardHeld = true;
    times = { looks: 0, c: [] };
    gate().begin();
    host.cardSheet.push('begin: ' + (text || BEGIN_LINE));
    card.tap();
    progress(s, 'connected', SCANNING);
    return ['ok', null];
  };

  const cardSend = (m) => {
    const b = bytes(m.apdu);
    if (!b) return [null, NOT_A_COMMAND];
    const s = session;
    if (!s || !s.card || s.gone) return [null, WORDS.lost];
    if (!allows(b, s.selected)) return [null, NOT_FOXYS];
    const choosing = read(b) === 'select';
    if (typeof state.cardPull === 'number') {
      if (state.cardPull <= 0) {
        state.cardPull = null;
        s.gone = true;
        progress(s, 'lost', WORDS.lost);
        return [null, WORDS.lost];
      }
      state.cardPull -= 1;
    }
    host.cardCarried.push(b.toString('hex'));
    return Promise.resolve(s.card.send(b.toString('hex'))).then((answer) => {
      const a = String(answer).toLowerCase();
      if (session === s) timeOf(b.toString('hex'), a);
      if (choosing && session === s) { s.selected = chosen(a); gate().selected(s.selected); }
      if (session === s) gate().saw(b.toString('hex'), a);
      return [a, null];
    }, () => {
      s.gone = true;
      progress(s, 'lost', WORDS.lost);
      return [null, WORDS.lost];
    });
  };

  /* Several LOADs back to back (Build 26, FoxyBridge+Flashcard.swift `handleCardSendMany`), as iOS answers them: refused
   * with nothing sent unless every one is a string, 1 to 16 of them, each LOAD (30) to the chosen applet; the answers
   * as hex joined by commas, stopping after the first that is not 9000, and `lost` last where the card left after
   * the first. Android serves it the same since stage 3 of the Build 26 catch-up (CardBridge.sendMany). */
  const cardSendMany = (m) => {
    const raw = Array.isArray(m.apdus) ? m.apdus : [];
    const s = session;
    if (!s || !s.card || s.gone) return [null, WORDS.lost];
    const list = raw.filter((x) => typeof x === 'string').map(bytes);
    const most = list.length === raw.length && list.every((b) => b && BATCH_READS.has(read(b))) ? BATCH_MOST_READS : BATCH_MOST;
    if (!s.selected || !raw.length || raw.length > most || list.length !== raw.length
      || !list.every((b) => batchable(b) && allows(b, s.selected))) return [null, NOT_FOXYS];
    const answers = [];
    const next = (i) => {
      if (i >= list.length) return Promise.resolve([answers.join(','), null]);
      if (typeof state.cardPull === 'number' && state.cardPull <= 0) {
        state.cardPull = null;
        s.gone = true;
        progress(s, 'lost', WORDS.lost);
        return Promise.resolve(answers.length ? [answers.concat('lost').join(','), null] : [null, WORDS.lost]);
      }
      if (typeof state.cardPull === 'number') state.cardPull -= 1;
      host.cardCarried.push(list[i].toString('hex'));
      return Promise.resolve(s.card.send(list[i].toString('hex'))).then((answer) => {
        const a = String(answer).toLowerCase();
        if (session === s) { gate().saw(list[i].toString('hex'), a); timeOf(list[i].toString('hex'), a); }
        answers.push(a);
        return succeeded(a) ? next(i + 1) : [answers.join(','), null];
      }, () => {
        s.gone = true;
        progress(s, 'lost', WORDS.lost);
        return answers.length ? [answers.concat('lost').join(','), null] : [null, WORDS.lost];
      });
    };
    return next(0);
  };

  const cardSay = (m) => {
    const text = line(m.text);
    if (session && text) { host.cardSheet.push('say: ' + text); progress(session, 'say', text); }
    return ['ok', null];
  };

  const cardAgain = (m) => {
    const s = session;
    if (!s) return [null, WORDS.cancelled];
    s.selected = false;
    gate().again();
    times.looks += 1;
    host.cardSheet.push('again: ' + (line(m.text) || AGAIN_LINE));
    if (!state.card || state.card === 'away') { session = null; host.cardHeld = false; gate().end(); return [null, WORDS.timedOut]; }
    s.card = state.card;
    s.gone = false;
    host.cardAgainAt.push(host.cardCarried.length);
    s.card.tap();
    progress(s, 'connected', SCANNING);
    return ['ok', null];
  };

  const cardEnd = (m) => {
    const s = session;
    if (s) {
      // the tick only where the page says the tap finished what it was for (CardGate.endMark, Build 27)
      const failed = typeof m.error === 'string';
      const said = line(failed ? m.error : m.text);
      const bang = (typeof m.outcome === 'string' && m.outcome) ? !CHECK_OUTCOMES.has(m.outcome) : failed;
      const error = bang ? (said || 'See the screen.') : null;
      progress(s, 'end', error || said);
      host.cardSheet.push(error ? 'error: ' + error : 'done: ' + said);
    }
    session = null;
    host.cardHeld = false;
    gate().end();
    return ['ok', null];
  };

  /* cardAuthNonce (iOS 35e29be8, B3-H7; Android: CardBridge.authNonce over CardOwnerGate.authNonce): sixteen random bytes, as 32
   * hex, for the card held to prove its key over in this tap, kept by the gate and used once by the AUTH answer it reads; refused
   * "the tag was lost" with no card session, or before the card gave its key in it */
  const cardAuthNonce = () => {
    const s = session;
    const g = host.cardGate;
    if (!s || !g || typeof g.nonce !== 'function') return [null, WORDS.lost];
    const nonce = g.nonce();
    return nonce ? [nonce, null] : [null, WORDS.lost];
  };

  /* cardOwnerNeedsProof (iOS cc1c88a7, review of b32/ios-native R2; Android: CardBridge.needsProof over CardOwner.needsProof): read
   * only, {"needs":false} where the card proved this key in this tap, else whether the kept peg lacks its unit, mint, budget or
   * switch (this model keeps none of them, so true); "bad request" for anything but 66 hex characters starting 02 or 03 */
  const cardOwnerNeedsProof = (body) => {
    const key = body && body.key;
    if (typeof key !== 'string' || !/^0[23][0-9a-fA-F]{64}$/.test(key)) return [null, 'bad request'];
    const g = host.cardGate;
    const seen = (g && g.seen) || {};
    if (seen.proved && seen.key === key.toLowerCase()) return ['{"needs":false}', null];
    const peg = ((g && g.pegs) || []).find((x) => x.card === key.toLowerCase());
    const full = peg && [peg.unit, peg.mint, peg.budget, peg.window].every((v) => v !== undefined && v !== null);
    return [full ? '{"needs":false}' : '{"needs":true}', null];
  };

  return { cardBegin, cardSend, cardSendMany, cardSay, cardAgain, cardEnd, cardTimes, cardAuthNonce, cardOwnerNeedsProof };
}

module.exports = { cardAnswers, read, allows, chosen, MAJOR_THREE, line, bytes, INSTRUCTIONS, BATCH_MOST, APPLETS, CASHU_APPLET, CHECK_OUTCOMES, WORDS, NOT_A_COMMAND, NOT_FOXYS, SCANNING };
