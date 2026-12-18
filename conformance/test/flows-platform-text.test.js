'use strict';
/* flows-platform-text.test.js — the page's words for the phone it is on (iOS cb18bc73 and a48b96f8, pinned at 803dbb05).
 *
 * Android keeps and sends no diagnostics (the keeper's D5) and has no push and no server for SOMETHING NEW (D8). From
 * 803dbb05 the page says so itself: the in-app privacy text (foxy-legal.js `noDiagnostics`/`shownHere`) leaves out every
 * block that names SHARE DIAGNOSTICS, and SOMETHING NEW's note (26x-something-new.js `newRow`) drops "Apple and our
 * server only learn that this is on." Both read the platform as 26f-flashcard.js does: `window.FoxyPlatform` if the phone
 * set one, else "Android" in the user agent. Android sets no FoxyPlatform (web/LaunchFacts.kt sets only __foxyLaunch) and
 * never changes the WebView's user agent (WebHostTest), so it is the user agent that tells the page, as here (ANDROID_UA).
 * The same page under jsdom's own user agent, which names no platform, stands for iOS and shows every block.
 *
 * Fails on the page pinned at d149cb04: the privacy text and the note were the same on every phone. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { record, flow } = require('../lib/flows');
const { ANDROID_UA } = require('../lib/page');

record(__filename);

const APPLE = 'Apple and our server only learn that this is on.';

/* The privacy text as foxy-legal.js draws it, and SOMETHING NEW's row as SETTINGS draws it. */
function shown(s) {
  const w = s.window;
  assert.equal(w.FoxyLegal.show('privacy'), true, 'the privacy text opens');
  const text = w.document.getElementById('foxy-legal-text').textContent;
  w.FoxyLegal.hide();
  const rows = s.logic().newRow('', (on) => ({ on }));
  return { text, rows };
}

test('Android (its WebView\'s user agent, no FoxyPlatform): shows diagnostics & SHARE DIAGNOSTICS (D5 override), Android wording, no Apple and no server', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'authorized', userAgent: ANDROID_UA }, async (s) => {
    const W = s.W;
    await s.until(() => W.connected === true, 30000, 'connected');
    assert.equal(s.window.FoxyPlatform, undefined, 'Android sets no FoxyPlatform: the user agent tells the page');
    assert.match(s.window.navigator.userAgent, /Android/);
    const { text, rows } = shown(s);
    assert.match(text, /SHARE DIAGNOSTICS/, 'Android sends diagnostics (D5 override) and shows opt-out');
    assert.match(text, /Diagnostics from the app/, 'Android shows diagnostics section (D5 override)');
    assert.match(text, /Android version/, 'Android-aware legal text says Android version');
    assert.match(text, /no push service and no server of ours/, 'Android legal text states no push service and no server');
    assert.doesNotMatch(text, /iOS version/, 'no iOS version wording on Android');
    assert.doesNotMatch(text, /Apple/, 'no Apple wording on Android');
    assert.match(text, /When you report a problem/, 'the rest of the text is there');
    assert.match(text, /Don't keep my questions/, "the chat's opt-out is still there");
    assert.equal(rows.length, 1, 'the SOMETHING NEW row');
    assert.equal(rows[0].note, 'Foxy checks your mints every 6 hours and tells you if something arrived.');
    assert.ok(!rows[0].note.includes('Apple'), 'no Apple, no server');
  });
});

test('every language pack carries Android\'s shorter line', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'authorized', userAgent: ANDROID_UA }, async (s) => {
    const w = s.window;
    await s.until(() => s.W.connected === true, 30000, 'connected');
    const short = 'Foxy checks your mints every 6 hours and tells you if something arrived.';
    const fs = require('fs');
    const path = require('path');
    const web = path.join(__dirname, '..', '..', 'core', 'web');
    const packs = fs.readdirSync(web).filter((f) => /^foxy-i18n-[A-Za-z-]+\.js$/.test(f));
    assert.equal(packs.length, 34, 'every language pack');
    for (const f of packs) {
      const src = fs.readFileSync(path.join(web, f), 'utf8');
      assert.ok(src.includes(JSON.stringify(short) + ':'), f + ' has the Android line');
    }
    assert.ok(w.FoxyI18n, 'the translator is loaded');
  });
});

test('iOS (a user agent that names no Android): every block shown, the note names Apple and the server, as before', async () => {
  await flow({ seed: true, tor: 'up', phase: 'P3', notifications: 'authorized' }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    assert.doesNotMatch(s.window.navigator.userAgent, /Android/);
    const { text, rows } = shown(s);
    assert.match(text, /Diagnostics from the app/);
    assert.equal((text.match(/SHARE DIAGNOSTICS/g) || []).length, 2, 'the diagnostics sentence and the opt-out');
    assert.ok(rows[0].note.endsWith(APPLE));
  });
});

test('the phone\'s own word wins over the user agent: FoxyPlatform "ios" on an Android user agent shows every block', async () => {
  await flow({
    seed: true, tor: 'up', phase: 'P3', notifications: 'authorized', userAgent: ANDROID_UA,
    beforeScripts: (w) => { w.FoxyPlatform = 'ios'; },
  }, async (s) => {
    await s.until(() => s.W.connected === true, 30000, 'connected');
    const { text, rows } = shown(s);
    assert.match(text, /SHARE DIAGNOSTICS/);
    assert.ok(rows[0].note.endsWith(APPLE));
  });
});
