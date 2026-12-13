'use strict';
/* chromium.js — a headless Chromium driven over the DevTools protocol, for the suites that must see what a real Chromium
 * does (no-frames-chromium.test.js). Test-only. Node's own WebSocket; no package.
 *
 *   const c = await launch();          // null when no Chromium is installed (CHROME=path to name one)
 *   const page = await c.open(url, { atStart })   // atStart: a script run first in every new document, as
 *                                                  // WebViewCompat.addDocumentStartJavaScript runs one
 *   await page.eval('1 + 1')           // an expression, awaited, its value returned
 *   await page.cdp(method, params)     // a DevTools command in the page's session
 *   await page.close(); await c.close();
 */
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawn } = require('child_process');

function findChromium() {
  const named = process.env.CHROME;
  if (named) return fs.existsSync(named) ? named : null;
  const fixed = ['/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/Applications/Chromium.app/Contents/MacOS/Chromium'];
  for (const f of fixed) if (fs.existsSync(f)) return f;
  for (const dir of (process.env.PATH || '').split(path.delimiter)) {
    for (const n of ['google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser']) {
      const f = path.join(dir, n);
      try { fs.accessSync(f, fs.constants.X_OK); return f; } catch (e) { /* not here */ }
    }
  }
  return null;
}

const wait = (ms) => new Promise((ok) => setTimeout(ok, ms));

async function launch() {
  const bin = findChromium();
  if (!bin) return null;
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'foxy-chromium-'));
  const proc = spawn(bin, ['--headless=new', '--remote-debugging-port=0', '--user-data-dir=' + profile, '--no-first-run',
    '--no-default-browser-check', '--disable-gpu', '--disable-extensions', '--disable-background-networking',
    '--disable-component-update', '--disable-sync', 'about:blank'], { stdio: 'ignore' });
  let port = null;
  for (let i = 0; i < 200 && !port; i++) {
    try { port = fs.readFileSync(path.join(profile, 'DevToolsActivePort'), 'utf8').split('\n')[0].trim(); } catch (e) { await wait(50); }
  }
  if (!port) { proc.kill(); throw new Error('Chromium did not open its DevTools port'); }
  const version = await (await fetch('http://127.0.0.1:' + port + '/json/version')).json();
  const ws = new WebSocket(version.webSocketDebuggerUrl);
  await new Promise((ok, no) => { ws.onopen = ok; ws.onerror = () => no(new Error('no DevTools connection')); });
  let n = 0;
  const pending = new Map();
  const events = [];
  ws.onmessage = (m) => {
    const msg = JSON.parse(m.data);
    if (msg.id && pending.has(msg.id)) {
      const p = pending.get(msg.id);
      pending.delete(msg.id);
      if (msg.error) p.no(new Error(msg.error.message)); else p.ok(msg.result);
    } else if (msg.method) {
      events.push(msg);
    }
  };
  const send = (method, params, sessionId) => new Promise((ok, no) => {
    const id = ++n;
    pending.set(id, { ok, no });
    ws.send(JSON.stringify({ id, method, params: params || {}, sessionId }));
  });

  async function open(url, o) {
    const opts = o || {};
    const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
    await send('Page.enable', {}, sessionId);
    await send('Runtime.enable', {}, sessionId);
    if (opts.atStart) await send('Page.addScriptToEvaluateOnNewDocument', { source: opts.atStart }, sessionId);
    const page = {
      version: version.Browser,
      async eval(expression, timeoutMs) {
        const r = await Promise.race([
          send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true }, sessionId),
          wait(timeoutMs || 30000).then(() => { throw new Error('no answer in time: ' + expression.slice(0, 80)); }),
        ]);
        if (r.exceptionDetails) throw new Error((r.exceptionDetails.exception && r.exceptionDetails.exception.description) || r.exceptionDetails.text);
        return r.result.value;
      },
      async loaded(ms) {
        const end = Date.now() + (ms || 15000);
        for (;;) {
          try { if (await page.eval('document.readyState') === 'complete') return; } catch (e) { /* navigating */ }
          if (Date.now() > end) throw new Error('the page did not load');
          await wait(20);
        }
      },
      async go(u) {
        await send('Page.navigate', { url: u }, sessionId);
        await page.loaded();
      },
      /* a DevTools command in this page's session (Input.dispatchDragEvent, Input.insertText, ...) */
      cdp: (method, params) => send(method, params, sessionId),
      close: () => send('Target.closeTarget', { targetId }).catch(() => {}),
    };
    if (url) await page.go(url);
    return page;
  }

  return {
    version: version.Browser,
    open,
    events,
    async close() {
      try { ws.close(); } catch (e) { /* gone */ }
      proc.kill();
      await new Promise((ok) => { if (proc.exitCode !== null) ok(); else { proc.once('exit', ok); setTimeout(ok, 3000); } });
      try { fs.rmSync(profile, { recursive: true, force: true }); } catch (e) { /* left for the system's own cleaning */ }
    },
  };
}

module.exports = { launch, findChromium };
