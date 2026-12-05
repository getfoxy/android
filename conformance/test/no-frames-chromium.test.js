'use strict';
/* no-frames-chromium.test.js — Scripts.noFrames in a real Chromium (headless; Android's WebView is Chromium), where jsdom
 * cannot say: the window a frame has the moment it is added, the parser's microtask checkpoint before the next script,
 * declarative shadow roots in the markup, fenced frames, the streaming markup calls, blob: and data: frames. Every attack
 * of lib/no-frames.js, each in a fresh page on a local server, the guard the page's first script (so, as on Android, it
 * does NOT run in an about:blank, srcdoc, data: or blob: frame: the strictest case); the markup pages; the control with
 * no guard; and the real page (core/web) with the guard put in as a document-start script, booting the same.
 *
 * Skipped where no Chromium is installed (CHROME=path names one). */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const http = require('http');
const path = require('path');
const { noFramesScript, frameGuardsScript, RUNNER, ATTACKS, CONTROL, MARKUP_PAGES, KNOWN_LIMIT } = require('../lib/no-frames');
const { launch, findChromium } = require('../lib/chromium');
const { WEB } = require('../lib/page');

const GUARD = noFramesScript();
const CLEAN = { stayed: 0, had: 0, framesLen: 0, inDoc: 0 };

function attackPage(guard, head, body) {
  return '<!doctype html><html><head><meta charset="utf-8">' + (guard ? '<script>' + guard + '</script>' : '')
    + (head || '') + '</head><body>' + (body || '<p>x</p>') + '</body></html>';
}

/* The local server: /assets/web/ as the app's asset loader serves it. index.html is a page that does nothing (a frame
 * that loads it gets no guard, the worst case); foxy-i18n-de.js stands in for a language pack. */
function serve() {
  const pages = new Map();
  const server = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://x');
    const p = u.pathname;
    if (pages.has(p)) { res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }); return res.end(pages.get(p)); }
    if (p === '/assets/web/index.html') { res.writeHead(200, { 'Content-Type': 'text/html' }); return res.end('<p>the page</p>'); }
    if (p === '/assets/web/foxy-i18n-de.js') { res.writeHead(200, { 'Content-Type': 'text/javascript' }); return res.end('window.__packRan = true;'); }
    if (p.startsWith('/real/')) {
      const f = path.join(WEB, p.slice('/real/'.length));
      if (f.startsWith(WEB) && fs.existsSync(f) && fs.statSync(f).isFile()) {
        const types = { '.html': 'text/html', '.js': 'text/javascript', '.png': 'image/png', '.webp': 'image/webp', '.jpg': 'image/jpeg', '.mp4': 'video/mp4', '.woff2': 'font/woff2', '.svg': 'image/svg+xml' };
        res.writeHead(200, { 'Content-Type': types[path.extname(f)] || 'application/octet-stream' });
        return res.end(fs.readFileSync(f));
      }
    }
    res.writeHead(404); res.end();
  });
  return new Promise((ok) => server.listen(0, '127.0.0.1', () => ok({ server, pages, base: 'http://127.0.0.1:' + server.address().port })));
}

const CHROMIUM = findChromium();

test('Scripts.noFrames in a real Chromium', { skip: CHROMIUM ? false : 'no Chromium installed (CHROME=path names one)' }, async (t) => {
  const c = await launch();
  const { server, pages, base } = await serve();
  t.diagnostic('Chromium ' + c.version);
  try {
    pages.set('/assets/web/guarded.html', attackPage(GUARD));
    pages.set('/assets/web/bare.html', attackPage(null));

    for (const a of ATTACKS) {
      await t.test(a.name, async () => {
        const page = await c.open(base + '/assets/web/guarded.html');
        try {
          await page.eval(RUNNER);
          const r = await page.eval('__noFramesRun(' + JSON.stringify(a.body) + ', ' + (a.wait || 250) + ')');
          const { refused, note, ...judged } = r;
          assert.deepEqual(judged, CLEAN, JSON.stringify(r));
          if (a.expect && 'note' in a.expect) assert.deepEqual(note, a.expect.note, JSON.stringify(r));
        } finally { await page.close(); }
      });
    }

    await t.test(CONTROL.name, async () => {
      const page = await c.open(base + '/assets/web/bare.html');
      try {
        await page.eval(RUNNER);
        const r = await page.eval('__noFramesRun(' + JSON.stringify(CONTROL.body) + ')');
        assert.ok(r.stayed > 0 && r.had > 0 && r.framesLen > 0 && r.inDoc > 0, JSON.stringify(r));
        // and with no guard a fenced frame and the streaming markup calls are there to be refused (where this Chromium has them)
        const offered = await page.eval("({ fenced: typeof HTMLFencedFrameElement, unsafe: typeof Element.prototype.setHTMLUnsafe })");
        t.diagnostic('this Chromium offers: ' + JSON.stringify(offered));
      } finally { await page.close(); }
    });

    for (let i = 0; i < MARKUP_PAGES.length; i++) {
      const m = MARKUP_PAGES[i];
      await t.test(m.name, async () => {
        pages.set('/assets/web/m' + i + '.html', attackPage(GUARD, m.head, m.body));
        const page = await c.open(base + '/assets/web/m' + i + '.html');
        try {
          await page.eval('new Promise(function (ok) { setTimeout(ok, 300); })');
          if (m.after) await page.eval(m.after);
          const out = await page.eval('window.__out');
          assert.deepEqual(out, m.expect);
          assert.equal(await page.eval("window.length + '/' + document.querySelectorAll('iframe,frame,object,embed').length"), '0/0');
        } finally { await page.close(); }
      });
      // the same page with no guard keeps a frame: the page has teeth
      {
        await t.test('control: ' + m.name + ', with no guard', async () => {
          pages.set('/assets/web/m' + i + 'bare.html', attackPage(null, m.head, m.body));
          const page = await c.open(base + '/assets/web/m' + i + 'bare.html');
          try {
            await page.eval('new Promise(function (ok) { setTimeout(ok, 300); })');
            if (m.after) await page.eval(m.after);
            const out = await page.eval('window.__out');
            t.diagnostic('with no guard, ' + m.name + ': ' + JSON.stringify(out));
            assert.notDeepEqual(out, m.expect);
          } finally { await page.close(); }
        });
      }
    }

    /* The review of android-frame-guard, L1: the frame guards are the second layer under noFrames. A frame that gets past
     * noFrames (here made with the WebView's own createElement and appendChild, kept by a script before the guards: what a
     * bypass would hand a page) fires its load inside the append; the frame guards find its window by frameElement (every
     * contentWindow answers null) and remove WebRTC and put in what they carry before the append returns. */
    const BYPASS = "window.__raw = { make: Document.prototype.createElement, add: Node.prototype.appendChild };";
    const CARRY = "(function (w) { try { Object.defineProperty(w, '__carried', { value: true }); } catch (e) {} })";
    const PROBE = "(function () { var f = __raw.make.call(document, 'iframe'); __raw.add.call(document.body, f); var w = window[window.length - 1];"
      + " var r = { rtc: w ? typeof w.RTCPeerConnection : 'no window', carried: !!(w && w.__carried), cw: f.contentWindow === null }; f.remove(); return r; })()";
    for (const [label, scripts, expect] of [
      ['second layer: a frame past noFrames has WebRTC removed and the paste guard\'s place carried in, by frameElement',
        [BYPASS, GUARD, frameGuardsScript(CARRY)], { rtc: 'undefined', carried: true, cw: true }],
      ['second layer, control: the same frame with noFrames and no frame guards keeps WebRTC',
        [BYPASS, GUARD], { rtc: 'function', carried: false, cw: true }],
    ]) {
      await t.test(label, async () => {
        const path0 = '/assets/web/layer' + scripts.length + '.html';
        pages.set(path0, '<!doctype html><html><head>' + scripts.map((x) => '<script>' + x + '</script>').join('') + '</head><body><p>x</p></body></html>');
        const page = await c.open(base + path0);
        try {
          assert.deepEqual(await page.eval(PROBE), expect);
        } finally { await page.close(); }
      });
    }

    await t.test('parseFromString gets only its first two arguments', async () => {
      pages.set('/assets/web/dp.html', attackPage(GUARD, '', '<p>x</p>').replace('<script>', '<script>var realDP = DOMParser.prototype.parseFromString; window.__given = [];'
        + ' DOMParser.prototype.parseFromString = function () { __given.push(arguments.length); return realDP.apply(this, [arguments[0], arguments[1]]); };</script><script>'));
      const page = await c.open(base + '/assets/web/dp.html');
      try {
        const got = await page.eval("(function () { var d = new DOMParser().parseFromString('<div><template shadowrootmode=\"closed\"><iframe></iframe></template></div>', 'text/html', { includeShadowRoots: true });"
          + " return { given: __given.join(','), root: d.body.firstChild && d.body.firstChild.shadowRoot !== null }; })()");
        assert.deepEqual(got, { given: '2', root: false });
      } finally { await page.close(); }
    });

    await t.test(KNOWN_LIMIT.name, async () => {
      pages.set('/assets/web/limit.html', attackPage(GUARD, '', KNOWN_LIMIT.body));
      const page = await c.open(base + '/assets/web/limit.html');
      try {
        await page.eval('new Promise(function (ok) { setTimeout(ok, 300); })');
        await page.eval(KNOWN_LIMIT.after);
        assert.deepEqual(await page.eval('window.__out'), KNOWN_LIMIT.expect);
      } finally { await page.close(); }
    });

    await t.test('the real page, the guard put in at document start, boots its bundle as before with no frame and no refusal', async () => {
      const page = await c.open(null, { atStart: GUARD });
      try {
        await page.go(base + '/real/index.html');
        // the bundle unpacks (the page's React tree is in place) whether or not the app's native side is there
        await page.eval("new Promise(function (ok) { var n = 0; (function look() { if (document.querySelector('#root, [data-foxy-root], body > div') || ++n > 100) ok(); else setTimeout(look, 50); }()); })");
        await page.eval('new Promise(function (ok) { setTimeout(ok, 1500); })');
        const got = await page.eval("({ guard: typeof window.__foxyNoFrames, frames: window.length, els: document.querySelectorAll('iframe,frame,object,embed').length, unpack: (document.getElementById('__bundler_loading') || {}).textContent || '' })");
        assert.equal(got.guard, 'object');
        assert.equal(got.frames, 0);
        assert.equal(got.els, 0);
        assert.ok(!/Error unpacking/.test(got.unpack), JSON.stringify(got));
      } finally { await page.close(); }
    });
  } finally {
    server.close();
    await c.close();
  }
});
