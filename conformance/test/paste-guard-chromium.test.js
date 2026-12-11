'use strict';
/* paste-guard-chromium.test.js — the page's paste guard (PagePasteGuard.script, iOS PagePasteGuard.swift at 9c904b80) in a
 * real Chromium (headless; Android's WebView is Chromium), where jsdom cannot say: Chromium's own NFKC, DataTransfer and
 * event getters, and what Chromium itself does with rich text. iOS's PagePasteGuardTests run Build 32's rich-text, invisible-
 * character and look-alike cases in a WKWebView; these are the same cases (lib/paste-guard.js) in Chromium, as a paste event
 * with its clipboard data, and as a real drop (DevTools' Input.dispatchDragEvent, a trusted event) of rich text alone.
 *
 * What Chromium does with rich text, unlike WebKit (where the guard's reading says "as WebKit makes text of it in a field"):
 * an <input> or <textarea> takes a drop's (and a paste's) plain text only, never text made from its rich text, so rich text
 * reaches only a contenteditable, and any listener that reads the event's clipboard data. The guard reads the rich text for
 * every paste and drop all the same.
 *
 * Skipped where no Chromium is installed (CHROME=path names one). */
const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const { launch, findChromium } = require('../lib/chromium');
const { LIST, script, seed, HIDDEN, STILL_FINE } = require('../lib/paste-guard');

const PAGE = '<!doctype html><html><head><meta charset="utf-8"></head><body>'
  + '<input id="f" style="position:absolute;left:10px;top:10px;width:600px;height:30px">'
  + '<div id="e" contenteditable style="position:absolute;left:10px;top:100px;width:600px;height:100px"></div>'
  + '<script>window.heard = 0; document.addEventListener("paste", function () { window.heard += 1; });'
  + 'document.addEventListener("drop", function () { window.heard += 1; });</script></body></html>';

function serve() {
  const server = http.createServer((req, res) => { res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }); res.end(PAGE); });
  return new Promise((ok) => server.listen(0, '127.0.0.1', () => ok({ server, base: 'http://127.0.0.1:' + server.address().port + '/' })));
}

/* A paste event with this clipboard data at the field, as iOS's WKWebView tests make one: [went, heard]. */
const pasteAt = (type, text) => `(function () {
  var d = new DataTransfer(); d.setData(${JSON.stringify(type)}, ${JSON.stringify(text)});
  var before = window.heard;
  var went = document.getElementById('f').dispatchEvent(new ClipboardEvent('paste', { clipboardData: d, bubbles: true, cancelable: true }));
  return [went, window.heard - before];
}())`;

const CHROMIUM = findChromium();

test('the paste guard in a real Chromium', { skip: CHROMIUM ? false : 'no Chromium installed (CHROME=path names one)' }, async (t) => {
  const c = await launch();
  const { server, base } = await serve();
  t.diagnostic('Chromium ' + c.version);
  try {
    const page = await c.open(base, { atStart: script(LIST) });

    // Build 32's cases (iOS PagePasteGuardTests and tests/paste-prompt.js): each hidden one stopped before the page hears it
    for (const [what, [type, text]] of Object.entries(HIDDEN)) {
      assert.deepEqual(await page.eval(pasteAt(type, text)), [false, 0], 'stopped: ' + what);
    }
    for (const [what, [type, text]] of Object.entries(STILL_FINE)) {
      assert.deepEqual(await page.eval(pasteAt(type, text)), [true, 1], 'goes through: ' + what);
    }

    // a real drop of rich text alone: Chromium puts none of it in an <input>, and all of its text in a contenteditable
    const drop = async (id, x, y, html) => {
      await page.eval(`(function () { var f = document.getElementById('${id}'); if ('value' in f) f.value = ''; else f.innerHTML = ''; window.heard = 0; return 1; }())`);
      const data = { items: [{ mimeType: 'text/html', data: html }], dragOperationsMask: 1 };
      for (const type of ['dragEnter', 'dragOver', 'drop']) await page.cdp('Input.dispatchDragEvent', { type, x, y, data });
      return page.eval(`(function () { var f = document.getElementById('${id}'); return ['value' in f ? f.value : f.innerText, window.heard]; }())`);
    };
    const note = '<p>Lunch at <b>noon</b> &amp; then the bank</p>';
    assert.deepEqual(await drop('f', 100, 25, note), ['', 1], 'an <input> takes no text from rich text alone (WebKit makes text of it)');
    assert.deepEqual(await drop('e', 100, 150, note), ['Lunch at noon & then the bank', 1], 'a contenteditable takes its text');
    const spans = seed.map((x) => '<span>' + x.slice(0, 2) + '</span><span>' + x.slice(2) + '</span>').join(' ');
    assert.deepEqual(await drop('e', 100, 150, spans), ['', 0], 'a phrase split across spans, dropped for real, is stopped');
    const shy = seed.map((x) => x.slice(0, 3) + '&shy;' + x.slice(3)).join(' ');
    assert.deepEqual(await drop('e', 100, 150, shy), ['', 0], 'and one with a &shy; in every word');

    /* Known limit, the same on iOS (both engines read markup by the HTML standard): an abruptly closed comment, `<!-->` or
     * `<!--->`, ends there for Chromium (and WebKit), but the guard's reading skips to the next `-->`, so a phrase written
     * with one after every word shows whole in a contenteditable while the guard reads every other word. Said here, not
     * relied on: see docs/NEXT-PIN.md. */
    const abrupt = seed.map((x) => x + '<!-->').join(' ');
    const shown = await drop('e', 100, 150, abrupt);
    t.diagnostic('known limit, <!--> after every word: dropped text ' + JSON.stringify(shown[0]) + ', heard ' + shown[1]);
    await page.close();
  } finally {
    server.close();
    await c.close();
  }
});
