/* foxy-legal.js — the Terms and the Privacy page, inside the app.
 *
 * The same words as getfoxy.io/terms and getfoxy.io/privacy, kept here so they can be read with no connection and
 * before Tor is up: the opening screen (foxy-tor-gate.js, `showWarning`) asks the person to agree to them, and that
 * screen comes first. Nothing here reaches the network or opens a browser. A link on the website is plain text here.
 *
 * The texts between the BEGIN and END marks are written by `python3 tools/legal-from-site.py tools/legal-source` from
 * the website's own pages, kept in this repository (tools/legal-source), and `--check` says whether they still match.
 * Edit the pages, then run it; do not edit the texts by hand. tests/legal-texts.js holds what each must contain, and
 * compares them with those pages every run.
 *
 * One screen for both, drawn over whatever is up (the opening screen, or home from the menu), in the app's own screen
 * style: the round back button and the title, then the text scrolling under them. */
(function () {
  'use strict';
  var w = window;
  if (w.FoxyLegal) return;

/* BEGIN TEXTS (tools/legal-from-site.py writes this part) */
var TEXTS = {
  terms: {
    blocks: [
      ["h1", "Terms"],
      ["p", "Last updated: November 19, 2026"],
      ["p", "You're trusting a Cashu mint while you hold money in Foxy."],
      ["p", "Foxy and Cashu are new technologies that are still maturing."],
      ["p", "Security changes fast in this new world. A hack is always possible, even when best practices are followed."],
      ["p", "By using Foxy, you're testing new technologies."],
      ["p", "You will break things, and we'll do our best to fix them quickly."],
      ["p", "So always keep a small balance, and back up your words in case you lose your device."],
      ["p", "These terms are the agreement between you and Foxy (\"we\") for the Foxy app, the Foxy Card, this website and its shop. If you don't agree with them, please don't use Foxy."],
      ["h2", "1. What Foxy is"],
      ["li", [["b", "Foxy runs on your device."], " The app is a wallet that works on your phone. Your money and your recovery words stay there. We never hold your money, and we can't see, move, freeze or recover it."]],
      ["li", [["b", "We don't run the mints."], " Ecash is issued and redeemed by Cashu mints, which other people run. Foxy suggests some mints, including the one it starts with, but choosing a mint and trusting it is between you and that mint. None of the mints Foxy lists is run by us. A mint can fail, close, be hacked or refuse to pay, and we can't make it pay you."]],
      ["li", [["b", "A Foxy Card holds ecash on its chip."], " Whoever holds the card and knows its PIN can spend what's on it. A lost card is like lost cash, unless you set it up so its money can be taken back."]],
      ["li", [["b", "Foxy is open source."], " Anyone can read, copy and run the code. We aren't responsible for copies of Foxy that other people run or change."]],
      ["h2", "2. What you're responsible for"],
      ["li", "Keeping your recovery words, your PINs and your device safe. If you lose your words and your device, your money is gone, and nobody can restore it, including us."],
      ["li", "The mints you choose and every payment you make. Bitcoin and ecash payments can't be reversed."],
      ["li", "Finding out whether using bitcoin and ecash is legal where you live, and paying any taxes you owe."],
      ["li", "Using Foxy only for lawful purposes. Don't use it to break the law, to commit fraud, or to launder money."],
      ["h2", "3. Not a bank, and not advice"],
      ["p", "Foxy is software. It isn't a bank, an exchange or a regulated payment service, and money in Foxy isn't insured by anyone. Nothing we publish is financial, legal or tax advice."],
      ["h2", "4. The shop"],
      ["li", [["b", "Pre-orders."], " Cards are sold as pre-orders. The ship date on the page is our best estimate and can move."]],
      ["li", [["b", "Prices and payment."], " Prices are in US dollars and paid in bitcoin: Lightning, Cashu ecash or on-chain. The amount in bitcoin is set from the market price when your order is made. An on-chain payment counts once it has confirmed."]],
      ["li", [["b", "Shipping."], " Shipping is free in the United States. We ship to other countries too, and there you pay the shipping and any customs fees. We'll email you for your shipping address before your order ships."]],
      ["li", [["b", "Refunds and cancelling."], " You can cancel a pre-order any time before it ships. We refund in bitcoin, the same number of sats you paid, to an address or invoice you give us."]],
      ["li", [["b", "Lost or damaged cards."], " If a card arrives damaged or doesn't arrive, write to us within 30 days and we'll replace it. We never replace money that was on a card."]],
      ["h2", "5. No warranty"],
      ["p", "Foxy is provided as it is. We don't promise it will be free of bugs, always available, or safe from attack."],
      ["p", "THE SOFTWARE IS PROVIDED “AS IS”, WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."],
      ["h2", "6. Limits on what we owe"],
      ["p", "As far as the law allows, we aren't liable for lost money, lost profits, lost data or any indirect loss that comes from using Foxy, from a mint, from a lost or stolen device or card, or from someone else's actions. Where we are liable for an order from the shop, our liability is limited to what you paid for that order."],
      ["p", "Nothing in these terms takes away rights the law gives you that can't be given up, such as consumer rights where you live."],
      ["h2", "7. Changes"],
      ["p", "We may change these terms. The date at the top shows the latest version. If you keep using Foxy after a change, you accept the new terms."],
      ["h2", "8. Contact"],
      ["p", "Questions about these terms? Write to hello@getfoxy.io."],
      ["p", "How we handle your information is on the Privacy page."],
      ["end", "The latest version is at getfoxy.io/terms"],
    ],
  },
  privacy: {
    blocks: [
      ["h1", "Privacy"],
      ["p", "Last updated: December 14, 2026"],
      ["p", "The Foxy app has no account and never asks who you are. This page says what Foxy (\"we\") collects through the app, this website and its shop, and what we don't."],
      ["h2", "What stays on your device"],
      ["p", "These never reach us. Your payment history reaches us only inside a report you choose to send:"],
      ["li", "your recovery words and keys;"],
      ["li", "your ecash and your balance;"],
      ["li", "your contacts and Ecash IDs;"],
      ["li", "your card PINs."],
      ["p", "The app talks over Tor straight to the mints and services you pay through. We run no server the app needs to make a payment."],
      ["h2", "When you order a card"],
      ["p", "We keep your email, and later your shipping address, only for as long as we need them to send your order and answer questions about it. We also keep what you ordered and what you paid. Payment is in bitcoin, so we never see a bank card or a bank account."],
      ["p", "If you ask about custom cards, we keep the email, quantity and country you send us so we can reply."],
      ["h2", "Questions and diagnostics"],
      ["p", "We collect a little to make Foxy better:"],
      ["li", "Questions asked in the chat on this site, with sensitive details stripped out. We keep them for 30 days, with no IP address and nothing that says who asked."],
      ["li", ["Diagnostics from the app (on after a notice at first launch): how long steps take and whether they worked, such as Tor reliability and payment speed. Reports also say which screens you open (from a fixed list) and how long you stay on each. They say whether a payment taken offline cleared later, and how a wallet restore or FIND LOST MONEY ended. They count wrong PIN tries in a row, never the digits. They note the phone's heat, the network generation on cellular (2G to 5G, never the carrier), whether low data mode is on, and the seconds since the app opened. Each report also carries the Foxy build, iOS version, phone model, network type, and a random tag that changes every week. Reports go over Tor and never include amounts, addresses, keys, recovery words or names. Times are kept only to the hour. When the notice changes, the app shows you the new notice again, and it keeps and sends nothing new until you tap PROCEED. Turn diagnostics off with ", ["b", "SHARE DIAGNOSTICS"], " in the menu."]],
      ["h2", "When you report a problem"],
      ["p", "A report leaves your phone only when you press SEND, and you read every word first on the screen WHAT'S SENT. It goes over Tor to our server, which keeps it 90 days. You get a case code, like FX-7K3Q9M. Quote it when you write to us, because that's how we find your report. A report holds:"],
      ["li", "the app's language (for example \"en\") and the build of the app's web page (a short stamp, for example \"bb803277\");"],
      ["li", "the Foxy build, iOS version and phone model;"],
      ["li", "the payment it is about (amount, fee, mint and time) and that payment's proof references: the payment hash, the quote and the pieces' public references;"],
      ["li", "no money journal is sent in a first report;"],
      ["li", "if you turn on SOMETHING NEW alerts, the push server keeps only your device push token so it can send a silent wake when a payment arrives, with no balance, amount, or sender;"],
      ["li", "the steps you took through FIND LOST MONEY before you reported (fixed step names, for example \"q1.no\" or \"q2.receive\"; empty when the report comes from the menu or a payment);"],
      ["li", "the few words you write, and your FIND LOST MONEY answers if the report came from there."],
      ["p", "Foxy checks every word and answer you type and leaves out anything that looks like recovery words or a key. The check can miss, so WHAT'S SENT shows you exactly what goes before you send it. A report is not built to hold your recovery words, keys, ecash, balance or contacts."],
      ["h2", "ASK FOXY in the app"],
      ["p", "ASK FOXY in the app answers from your phone using stored answers. Nothing you type leaves your phone, and no AI is used. The app keeps the conversation only until it closes."],
      ["h2", "You can opt out at any time"],
      ["li", ["In the website chat, tap the ", ["b", "!"], " button and turn on ", ["b", "Don't keep my questions"], "."]],
      ["li", ["In the app, open the menu and turn off ", ["b", "SHARE DIAGNOSTICS"], "."]],
      ["h2", "This website"],
      ["p", "We use no cookies for tracking, no advertising and no analytics. Our web server keeps no log of visitors. The site remembers your cart and your chat in your own browser, not on our servers."],
      ["h2", "Who else sees anything"],
      ["li", [["b", "The website chat's AI provider."], " The chat on this site is answered by an AI model run by Anthropic. Your question is sent to it to get the answer, without your IP address. Never type your recovery words, keys or tokens into the chat."]],
      ["li", [["b", "The mint."], " When you pay for an order, the mint that handles the payment sees the payment, as it does for any payment."]],
      ["li", [["b", "Nostr relays."], " When you show a Cashu code, Foxy keeps that code's Nostr inbox key in your iPhone's Keychain for up to 24 hours (erased once paid, after 24 hours, on Replace Seed, or on DELETE ALL DATA) and checks relays when Foxy opens again. Relays can tell that keys asked for together belong to one phone."]],
      ["li", [["b", "The post."], " The carrier that delivers your card sees your name and address."]],
      ["li", [["b", "The law."], " We'd hand over what we hold only when the law requires it."]],
      ["p", "We never sell your information."],
      ["h2", "Your rights"],
      ["p", "Write to hello@getfoxy.io to see what we hold about your order, or to have it deleted. For a problem report, quote its case code and we can show it to you or delete it. We can't find chat questions or diagnostics that came from you, because nothing in them says who sent them."],
      ["h2", "Security"],
      ["p", "We protect what we hold, but nothing kept on a computer or sent over the internet is perfectly safe. That's why we collect so little."],
      ["h2", "Children"],
      ["p", "We don't knowingly collect information from children."],
      ["h2", "Changes"],
      ["p", "We may update this page. The date at the top shows the latest version."],
      ["p", "The app's full privacy policy is here (github.com/getfoxy/iOS/blob/main/docs/PRIVACY.md)."],
      ["p", "Questions? Write to hello@getfoxy.io."],
      ["end", "The latest version is at getfoxy.io/privacy"],
    ],
  },
};
/* END TEXTS */

  var shown = null;

  function node(tag, style, text) {
    var d = document.createElement(tag);
    if (style) d.style.cssText = style;
    if (text != null) d.textContent = text;
    return d;
  }

  // a block's words: a string, or runs of strings and ['b', words] for bold
  function fill(into, runs) {
    runs = adaptRuns(runs);
    if (typeof runs === 'string') { into.appendChild(document.createTextNode(runs)); return; }
    for (var i = 0; i < runs.length; i++) {
      var r = runs[i];
      if (typeof r === 'string') into.appendChild(document.createTextNode(r));
      else into.appendChild(node('b', 'font-weight:700', String(r[1])));
    }
  }

  function words(runs) {
    runs = adaptRuns(runs);
    if (typeof runs === 'string') return runs;
    return runs.map(function (r) { return typeof r === 'string' ? r : String(r[1]); }).join('');
  }

  /* A text by its name, and only by a name of its own: 'constructor', '__proto__' and the like are no text. */
  function textOf(which) {
    var name = String(which);
    return Object.prototype.hasOwnProperty.call(TEXTS, name) ? TEXTS[name] : null;
  }

  function isLocalized() {
    return typeof window !== 'undefined' && !!window.FoxyI18n && window.FoxyI18n.lang() !== 'en';
  }

  /* The platform as the page learns it elsewhere (26f-flashcard.js, 26x-something-new.js): what the phone says
   * (FoxyPlatform), else its user agent. Both iOS and Android keep and send diagnostics (keeper D5 override), so every
   * block is shown on both platforms; on Android, iOS-specific wording is adapted for Android while iOS stays unchanged. */
  function isAndroid() {
    var said = String(w.FoxyPlatform || '').toLowerCase();
    return said ? said === 'android' : /Android/.test(String((w.navigator && w.navigator.userAgent) || ''));
  }

  function adaptString(s) {
    if (!isAndroid()) return s;
    return s
      .replace(/iOS version/g, 'Android version')
      .replace(/your iPhone's Keychain/g, "your phone's secure storage")
      .replace(
        /if you turn on SOMETHING NEW alerts, the push server keeps only your device push token so it can send a silent wake when a payment arrives, with no balance, amount, or sender;/g,
        'if you turn on SOMETHING NEW alerts, Foxy checks your mints and relays over Tor from your phone with no push service and no server of ours;'
      )
      .replace(/github\.com\/getfoxy\/iOS\b/g, 'github.com/getfoxy/android')
      .replace(/\bFace ID\b/g, 'biometrics')
      .replace(/\biPhone\b/g, 'phone')
      .replace(/\biOS\b/g, 'Android');
  }

  function adaptRuns(runs) {
    if (!isAndroid()) return runs;
    if (typeof runs === 'string') return adaptString(runs);
    return runs.map(function (r) {
      return typeof r === 'string' ? adaptString(r) : [r[0], adaptString(String(r[1]))];
    });
  }

  function isRtl() {
    return typeof window !== 'undefined' && !!window.FoxyI18n && !!window.FoxyI18n.isRtl && window.FoxyI18n.isRtl();
  }

  function title(which) {
    var t = textOf(which);
    var h = t && t.blocks.filter(function (b) { return b[0] === 'h1'; })[0];
    var s = h ? words(h[1]).toUpperCase() : '';
    return (s && isLocalized()) ? window.FoxyI18n.tx(s) : s;
  }

  function hide() {
    var going = shown;
    shown = null;
    if (!going) return;
    if (going.el.parentNode) going.el.parentNode.removeChild(going.el);
    if (going.done) { try { going.done(); } catch (e) {} }
  }

  /* The text named ('terms' or 'privacy') on a screen of its own, over everything; the back button closes it and
   * `done` is called. Opening another first closes the one that is up. */
  function show(which, done) {
    var t = textOf(which);
    if (!t) return false;
    hide();
    var root = node('div', 'position:fixed;inset:0;z-index:2147483610;display:flex;flex-direction:column;' +
      'background:var(--bg,#050505);color:var(--ink,#fff);font-family:SatSymbol,Figtree,system-ui,sans-serif;' +
      '-webkit-font-smoothing:antialiased');
    root.id = 'foxy-legal';
    root.setAttribute('role', 'dialog');
    root.setAttribute('aria-label', title(which));

    var head = node('div', 'background:var(--bg,#050505);padding:calc(16px + max(40px, env(safe-area-inset-top))) 22px 0;' +
      'box-sizing:border-box;flex:none');
    var row = node('div', 'display:flex;align-items:center;gap:12px');
    var back = node('div', 'flex:none;width:52px;height:52px;border-radius:50%;' +
      'background:linear-gradient(180deg,var(--lift,rgba(255,255,255,.07)),var(--sink,rgba(0,0,0,.2))),var(--chip,#1C1C1E);' +
      'border-top:1px solid var(--lift-edge,rgba(255,255,255,.16));' +
      'box-shadow:inset 0 2px 0 var(--lift-edge,rgba(255,255,255,.16)),inset 0 -3px 0 var(--sink-edge,rgba(0,0,0,.34)),0 8px 16px rgba(0,0,0,.34);' +
      'box-sizing:border-box;display:flex;align-items:center;justify-content:center;cursor:pointer;' +
      '-webkit-tap-highlight-color:transparent;touch-action:manipulation');
    back.id = 'foxy-legal-back';
    back.setAttribute('role', 'button');
    back.setAttribute('aria-label', isLocalized() ? window.FoxyI18n.tx('Back') : 'Back');
    back.innerHTML = '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" ' +
      'stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M15 5 8 12l7 7"></path></svg>';
    row.appendChild(back);
    row.appendChild(node('div', 'flex:1'));
    row.appendChild(node('div', 'flex:none;width:52px'));
    head.appendChild(row);
    head.appendChild(node('div', 'font-size:22px;font-weight:800;letter-spacing:-0.022em;text-align:center;' +
      'white-space:nowrap;padding:0 0 12px', title(which)));
    root.appendChild(head);

    var body = node('div', 'flex:1;min-height:0;overflow-y:auto;-webkit-overflow-scrolling:touch;' +
      'padding:4px 22px calc(28px + env(safe-area-inset-bottom));box-sizing:border-box;' +
      'font-family:Figtree,system-ui,sans-serif;font-size:17px;line-height:1.5;font-weight:500');
    body.id = 'foxy-legal-text';
    if (isLocalized()) {
      var notice = window.FoxyI18n.legalNotice ? window.FoxyI18n.legalNotice() : '';
      if (notice) {
        body.appendChild(node('div',
          'margin:0 0 18px;padding:12px 14px;border-radius:14px;' +
          'background:rgba(242,128,46,.12);border:1px solid rgba(242,128,46,.45);' +
          'color:#F5F1EC;font-size:15px;font-weight:600;line-height:1.4',
          notice));
      }
    }
    var content = body;
    if (isRtl()) {
      content = node('div', 'direction:ltr;text-align:left;unicode-bidi:isolate');
      content.setAttribute('dir', 'ltr');
      content.setAttribute('data-ltr', '1');
      body.appendChild(content);
    }
    var list = null;
    for (var i = 0; i < t.blocks.length; i++) {
      var kind = t.blocks[i][0], runs = t.blocks[i][1];
      if (kind === 'h1') continue;                    // it is the title above
      if (kind !== 'li') list = null;
      var b;
      if (kind === 'h2') {
        b = node('div', 'margin:24px 0 8px;font-family:Sora,system-ui,sans-serif;font-size:19px;font-weight:800;line-height:1.3');
        b.setAttribute('role', 'heading');
        b.setAttribute('aria-level', '2');
      } else if (kind === 'li') {
        if (!list) { list = node('ul', 'margin:0 0 12px;padding:0 0 0 22px'); content.appendChild(list); }
        b = node('li', 'margin:0 0 8px');
        fill(b, runs);
        list.appendChild(b);
        continue;
      } else if (kind === 'end') {
        b = node('div', 'margin:28px 0 0;padding:14px 0 0;border-top:1px solid rgba(var(--ink-rgb,255,255,255),.12);' +
          'font-size:15px;color:rgba(var(--ink-rgb,255,255,255),.6)');
      } else {
        b = node('div', 'margin:0 0 12px');
      }
      fill(b, runs);
      content.appendChild(b);
    }
    root.appendChild(body);

    var pressed = function (e) {
      if (e && e.preventDefault) e.preventDefault();
      if (shown && shown.el === root) hide();
    };
    back.addEventListener('touchend', pressed, { passive: false });
    back.addEventListener('click', pressed);
    shown = { el: root, which: which, done: done || null };
    (document.body || document.documentElement).appendChild(root);
    return true;
  }

  w.FoxyLegal = {
    names: function () { return Object.keys(TEXTS); },
    // the text's blocks as they are kept: [kind, words], kind one of h1, h2, p, li, end
    blocks: function (which) {
      var t = textOf(which);
      if (!t) return [];
      return t.blocks.map(function (b) { return [b[0], JSON.parse(JSON.stringify(adaptRuns(b[1])))]; });
    },
    // every word of it, one block a line
    text: function (which) { var t = textOf(which); return t ? t.blocks.map(function (b) { return words(b[1]); }).join('\n') : ''; },
    title: title,
    show: show,
    hide: hide,
    visible: function () { return !!shown; },
    showing: function () { return shown ? shown.which : ''; },
  };
})();
