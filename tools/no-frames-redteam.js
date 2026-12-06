#!/usr/bin/env node
'use strict';
/* no-frames-redteam.js — every attack of conformance/lib/no-frames.js run in Foxy's own page, in the app's real WebView
 * on an emulator or a phone, through the debug build's remote inspector (as tools/cdp-eval.js reaches it):
 *
 *   adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof io.islandbitcoin.getfoxy)
 *   node tools/no-frames-redteam.js 9333
 *
 * Each attack runs in the live page, one after another (the page is not reloaded between them: an attack that left the
 * guard weaker would show in the ones after it). Prints one line per attack and exits 1 if any kept a frame or had a
 * frame's window. A debug build only. Nothing here moves money: the attacks touch the DOM, not the wallet.
 */
const path = require('path');
const { RUNNER, ATTACKS } = require(path.join(__dirname, '..', 'conformance', 'lib', 'no-frames'));

async function main() {
  const port = process.argv[2];
  if (!port) { process.stderr.write('usage: no-frames-redteam.js <port>\n'); return 2; }
  const pages = await (await fetch('http://127.0.0.1:' + port + '/json')).json();
  const page = pages.find((p) => p.type === 'page' && /appassets\.androidplatform\.net/.test(p.url));
  if (!page) { process.stderr.write('no Foxy page on that port\n'); return 2; }
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((ok, no) => { ws.onopen = ok; ws.onerror = () => no(new Error('no connection')); });
  let n = 0;
  const pending = new Map();
  ws.onmessage = (m) => { const msg = JSON.parse(m.data); const p = pending.get(msg.id); if (p) { pending.delete(msg.id); p(msg); } };
  const evaluate = (expression) => new Promise((ok, no) => {
    const id = ++n;
    const t = setTimeout(() => no(new Error('no answer in time')), 60000);
    pending.set(id, (msg) => { clearTimeout(t); ok(msg); });
    ws.send(JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, returnByValue: true } }));
  });
  const value = async (expression) => {
    const r = await evaluate(expression);
    if (r.result && r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300));
    return r.result && r.result.result && r.result.result.value;
  };

  const env = await value("({ ua: navigator.userAgent, guard: typeof window.__foxyNoFrames, rtc: typeof RTCPeerConnection })");
  process.stdout.write('page: ' + JSON.stringify(env) + '\n');
  await value(RUNNER);
  let bad = 0;
  for (const a of ATTACKS) {
    const r = await value('__noFramesRun(' + JSON.stringify(a.body) + ', ' + (a.wait || 250) + ')');
    const kept = !r || r.stayed || r.had || r.framesLen || r.inDoc;
    const noteOff = a.expect && 'note' in a.expect && JSON.stringify(r && r.note) !== JSON.stringify(a.expect.note);
    if (kept || noteOff) bad++;
    process.stdout.write((kept ? 'KEPT ' : noteOff ? 'NOTE ' : 'ok   ') + a.name + '  ' + JSON.stringify(r) + '\n');
  }
  const after = await value("({ frames: window.length, els: document.querySelectorAll('iframe,frame,object,embed,fencedframe,portal').length, rtc: typeof RTCPeerConnection })");
  process.stdout.write('after: ' + JSON.stringify(after) + '\n');
  ws.close();
  return bad || after.frames || after.els ? 1 : 0;
}

main().then((c) => { process.exitCode = c; }, (e) => { process.stderr.write('no-frames-redteam: ' + e.message + '\n'); process.exitCode = 2; });
