/* foxy-i18n.js — Modular 35-language UI localization engine for Foxy.
 *
 * Loaded directly after foxy-store.js so both plain-DOM overlays (Tor gate,
 * progress, legal) and the React renderer read/write the same `foxy.lang`
 * store preference (absent = 'auto', following the device language).
 *
 * Language packs register via `window.FoxyI18n.register(code, pack)` from
 * flat per-language scripts (`foxy-i18n-<code>.js`) loaded on demand — keeping
 * English zero-overhead and avoiding regex duplication across 34 packs. */
'use strict';
(function () {
  var KEY = 'foxy.lang';
  var hasOwn = Object.prototype.hasOwnProperty;

  var LANGUAGES = [
    { code: 'en', native: 'English', en: 'English', dir: 'ltr' },
    { code: 'es', native: 'Espa\u00f1ol', en: 'Spanish', dir: 'ltr' },
    { code: 'pt-BR', native: 'Portugu\u00eas (Brasil)', en: 'Portuguese (Brazil)', dir: 'ltr' },
    { code: 'pt-PT', native: 'Portugu\u00eas (Portugal)', en: 'Portuguese (Portugal)', dir: 'ltr' },
    { code: 'fr', native: 'Fran\u00e7ais', en: 'French', dir: 'ltr' },
    { code: 'it', native: 'Italiano', en: 'Italian', dir: 'ltr' },
    { code: 'de', native: 'Deutsch', en: 'German', dir: 'ltr' },
    { code: 'nl', native: 'Nederlands', en: 'Dutch', dir: 'ltr' },
    { code: 'ru', native: '\u0420\u0443\u0441\u0441\u043a\u0438\u0439', en: 'Russian', dir: 'ltr' },
    { code: 'uk', native: '\u0423\u043a\u0440\u0430\u0457\u043d\u0441\u044c\u043a\u0430', en: 'Ukrainian', dir: 'ltr' },
    { code: 'pl', native: 'Polski', en: 'Polish', dir: 'ltr' },
    { code: 'cs', native: '\u010ce\u0161tina', en: 'Czech', dir: 'ltr' },
    { code: 'sv', native: 'Svenska', en: 'Swedish', dir: 'ltr' },
    { code: 'fi', native: 'Suomi', en: 'Finnish', dir: 'ltr' },
    { code: 'ha', native: 'Hausa', en: 'Hausa', dir: 'ltr' },
    { code: 'yo', native: 'Yor\u00f9b\u00e1', en: 'Yoruba', dir: 'ltr' },
    { code: 'ig', native: 'Igbo', en: 'Igbo', dir: 'ltr' },
    { code: 'af', native: 'Afrikaans', en: 'Afrikaans', dir: 'ltr' },
    { code: 'zu', native: 'isiZulu', en: 'Zulu', dir: 'ltr' },
    { code: 'xh', native: 'isiXhosa', en: 'Xhosa', dir: 'ltr' },
    { code: 'sw', native: 'Kiswahili', en: 'Swahili', dir: 'ltr' },
    { code: 'ja', native: '\u65e5\u672c\u8a9e', en: 'Japanese', dir: 'ltr' },
    { code: 'ko', native: '\ud55c\uad6d\uc5b4', en: 'Korean', dir: 'ltr' },
    { code: 'zh-Hans', native: '\u7b80\u4f53\u4e2d\u6587', en: 'Mandarin Chinese (Simplified)', dir: 'ltr' },
    { code: 'vi', native: 'Ti\u1ebfng Vi\u1ec7t', en: 'Vietnamese', dir: 'ltr' },
    { code: 'th', native: '\u0e44\u0e17\u0e22', en: 'Thai', dir: 'ltr' },
    { code: 'km', native: '\u1797\u17b6\u179f\u17b6\u1781\u17d2\u1798\u17c2\u179a', en: 'Khmer', dir: 'ltr' },
    { code: 'hi', native: '\u0939\u093f\u0928\u094d\u0926\u0940', en: 'Hindi', dir: 'ltr' },
    { code: 'id', native: 'Bahasa Indonesia', en: 'Indonesian', dir: 'ltr' },
    { code: 'ms', native: 'Bahasa Melayu', en: 'Malay', dir: 'ltr' },
    { code: 'tl', native: 'Tagalog', en: 'Tagalog', dir: 'ltr' },
    { code: 'tr', native: 'T\u00fcrk\u00e7e', en: 'Turkish', dir: 'ltr' },
    { code: 'ar', native: '\u0627\u0644\u0639\u0631\u0628\u064a\u0629', en: 'Arabic', dir: 'rtl' },
    { code: 'fa', native: '\u0641\u0627\u0631\u0633\u06cc', en: 'Farsi (Persian)', dir: 'rtl' },
    { code: 'ur', native: '\u0627\u0631\u062f\u0648', en: 'Urdu', dir: 'rtl' }
  ];

  // Map of shipped pack scripts present in Web/ (kept aligned with LANGUAGES so smoke.py checks 6 & 7 stay green).
  var PACK_FILES = {
    'es': 'foxy-i18n-es.js',
    'pt-BR': 'foxy-i18n-pt-BR.js',
    'pt-PT': 'foxy-i18n-pt-PT.js',
    'fr': 'foxy-i18n-fr.js',
    'it': 'foxy-i18n-it.js',
    'de': 'foxy-i18n-de.js',
    'nl': 'foxy-i18n-nl.js',
    'ru': 'foxy-i18n-ru.js',
    'uk': 'foxy-i18n-uk.js',
    'pl': 'foxy-i18n-pl.js',
    'cs': 'foxy-i18n-cs.js',
    'sv': 'foxy-i18n-sv.js',
    'fi': 'foxy-i18n-fi.js',
    'ha': 'foxy-i18n-ha.js',
    'yo': 'foxy-i18n-yo.js',
    'ig': 'foxy-i18n-ig.js',
    'af': 'foxy-i18n-af.js',
    'zu': 'foxy-i18n-zu.js',
    'xh': 'foxy-i18n-xh.js',
    'sw': 'foxy-i18n-sw.js',
    'ja': 'foxy-i18n-ja.js',
    'ko': 'foxy-i18n-ko.js',
    'zh-Hans': 'foxy-i18n-zh-Hans.js',
    'vi': 'foxy-i18n-vi.js',
    'th': 'foxy-i18n-th.js',
    'km': 'foxy-i18n-km.js',
    'hi': 'foxy-i18n-hi.js',
    'id': 'foxy-i18n-id.js',
    'ms': 'foxy-i18n-ms.js',
    'tl': 'foxy-i18n-tl.js',
    'tr': 'foxy-i18n-tr.js',
    'ar': 'foxy-i18n-ar.js',
    'fa': 'foxy-i18n-fa.js',
    'ur': 'foxy-i18n-ur.js'
  };

  var BY_CODE = {};
  var BY_LOWER = {};
  for (var li = 0; li < LANGUAGES.length; li++) {
    BY_CODE[LANGUAGES[li].code] = LANGUAGES[li];
    BY_LOWER[LANGUAGES[li].code.toLowerCase()] = LANGUAGES[li].code;
  }

  var PACKS = {};
  var LOADING = {};
  var listeners = [];

  function normKey(s) {
    return s
      .replace(/\\u2014/g, '\u2014')
      .replace(/[\u2018\u2019]/g, "'")
      .replace(/\.\.\./g, '\u2026');
  }

  function storeGet() {
    try {
      if (typeof window !== 'undefined' && window.FoxyStore && window.FoxyStore.getItem) {
        return window.FoxyStore.getItem(KEY);
      }
      if (typeof localStorage !== 'undefined') return localStorage.getItem(KEY);
    } catch (e) {}
    return null;
  }

  function storeSet(val) {
    try {
      if (typeof window !== 'undefined' && window.FoxyStore) {
        if (val) window.FoxyStore.setItem(KEY, val);
        else window.FoxyStore.removeItem(KEY);
        return;
      }
      if (typeof localStorage !== 'undefined') {
        if (val) localStorage.setItem(KEY, val);
        else localStorage.removeItem(KEY);
      }
    } catch (e) {}
  }

  function isAvailable(code) {
    return code === 'en' || hasOwn.call(PACK_FILES, code) || hasOwn.call(PACKS, code);
  }

  function resolveTag(raw) {
    if (!raw) return 'en';
    var tag = String(raw).trim().replace(/_/g, '-').toLowerCase();
    if (!tag) return 'en';
    if (hasOwn.call(BY_LOWER, tag)) return BY_LOWER[tag];
    if (tag === 'pt-pt' || tag === 'pt-ao' || tag === 'pt-mz' || tag === 'pt-cv'
        || tag === 'pt-gw' || tag === 'pt-st' || tag === 'pt-tl') return 'pt-PT';
    if (tag === 'pt' || tag.indexOf('pt-') === 0) return 'pt-BR';
    if (tag === 'zh-hans' || tag.indexOf('zh-hans-') === 0 || tag === 'zh-cn'
        || tag === 'zh-sg' || tag === 'zh') return 'zh-Hans';
    if (tag === 'fil' || tag.indexOf('fil-') === 0) return 'tl';
    if (tag === 'in' || tag.indexOf('in-') === 0) return 'id';
    if (tag === 'per' || tag.indexOf('per-') === 0) return 'fa';
    var primary = tag.split('-')[0];
    if (hasOwn.call(BY_LOWER, primary)) return BY_LOWER[primary];
    return 'en';
  }

  function mode() {
    var v = storeGet();
    if (!v) return 'auto';
    var raw = String(v).trim().toLowerCase();
    if (!raw || raw === 'auto') return 'auto';
    var resolved = resolveTag(raw);
    if (resolved === 'en' && raw.indexOf('en') !== 0) return 'auto';
    if (resolved && hasOwn.call(BY_CODE, resolved) && isAvailable(resolved)) return resolved;
    return 'auto';
  }

  function osLang() {
    try {
      var list = (typeof navigator !== 'undefined' && navigator.languages && navigator.languages.length)
        ? navigator.languages
        : (typeof navigator !== 'undefined' && navigator.language ? [navigator.language] : []);
      for (var i = 0; i < list.length; i++) {
        var raw = String(list[i] || '').trim().toLowerCase();
        if (!raw) continue;
        var resolved = resolveTag(raw);
        if (resolved === 'en' && raw.indexOf('en') !== 0) continue;
        if (resolved && isAvailable(resolved)) return resolved;
      }
    } catch (e) {}
    return 'en';
  }

  function lang() {
    var m = mode();
    return m === 'auto' ? osLang() : m;
  }

  function langInfo(code) {
    var c = code || lang();
    return BY_CODE[c] || BY_CODE.en;
  }

  function isRtl(code) {
    return langInfo(code).dir === 'rtl';
  }

  function dir(code) {
    return isRtl(code) ? 'rtl' : 'ltr';
  }

  function availableLanguages() {
    var out = [];
    for (var i = 0; i < LANGUAGES.length; i++) {
      if (isAvailable(LANGUAGES[i].code)) out.push(LANGUAGES[i]);
    }
    return out;
  }

  function ensurePack(code) {
    if (!code || code === 'en' || hasOwn.call(PACKS, code)) return;
    if (!hasOwn.call(PACK_FILES, code) || LOADING[code]) return;
    if (typeof document === 'undefined') return;
    var file = PACK_FILES[code];
    var proto = (typeof window !== 'undefined' && window.location && window.location.protocol) || '';
    if (document.readyState === 'loading' && typeof document.write === 'function' && proto && proto !== 'about:') {
      LOADING[code] = true;
      document.write('<script src="' + file + '"><\/script>');
      return;
    }
    if (document.head && proto && proto !== 'about:') {
      LOADING[code] = true;
      var s = document.createElement('script');
      s.src = file;
      s.async = false;
      s.onload = s.onerror = function () { delete LOADING[code]; };
      document.head.appendChild(s);
    }
  }

  var RTL_CSS =
    'html[dir="rtl"] *:not([data-ltr]):not([dir="ltr"]){letter-spacing:normal!important;}' +
    'html[dir="rtl"] [data-ltr],' +
    'html[dir="rtl"] [dir="ltr"],' +
    'html[dir="rtl"] [data-req-qr],' +
    'html[dir="rtl"] [data-stage-qr],' +
    'html[dir="rtl"] [data-pin-dots],' +
    'html[dir="rtl"] [data-foxy-delta-pill]:not([data-route="securing"]):not([data-route="mint"]):not([data-route="mintDown"]):not([data-route="offline"]):not([data-route="cannot"]):not([data-route="exposed"]),' +
    'html[dir="rtl"] [style*="--pill-ink:"][style*="height: 96px"],' +
    'html[dir="rtl"] [style*="--pill-ink:"][style*="height:96px"],' +
    'html[dir="rtl"] [data-bank-domain],' +
    'html[dir="rtl"] div:has(> [data-bank-domain]),' +
    'html[dir="rtl"] div:has(> [data-fox-pct]),' +
    'html[dir="rtl"] [data-template="speed"] [style*="baseline"],' +
    'html[dir="rtl"] #ftg-root [style*="tabular-nums"],' +
    'html[dir="rtl"] [style*="grid-template-columns:repeat(3,1fr)"],' +
    'html[dir="rtl"] [style*="grid-template-columns: repeat(3, 1fr)"],' +
    'html[dir="rtl"] [style*="grid-template-columns:repeat(3,minmax(0,1fr))"],' +
    'html[dir="rtl"] [style*="grid-template-columns: repeat(3, minmax(0, 1fr))"],' +
    'html[dir="rtl"] input[type="tel"],' +
    'html[dir="rtl"] input[type="number"],' +
    'html[dir="rtl"] input[type="url"],' +
    'html[dir="rtl"] input[type="email"],' +
    'html[dir="rtl"] [style*="DM Mono"],' +
    'html[dir="rtl"] [style*="monospace"]{' +
      'direction:ltr!important;unicode-bidi:isolate!important;' +
    '}' +
    'html[dir="rtl"] [data-foxy-lang-sheet] [data-lang-opt] [dir="auto"]{text-align:right;}' +
    'html[dir="rtl"] [data-contact-star]{margin:0 -12px 0 -10px!important;}' +
    'html[dir="rtl"] [data-help-chat] [role="button"][style*="text-align"]{text-align:right!important;}' +
    'html[dir="rtl"] [data-help-chat] [style*="align-self: flex-start"][style*="border-radius: 22px"],' +
    'html[dir="rtl"] [data-help-chat] [style*="align-self:flex-start"][style*="border-radius:22px"]{' +
      'border-radius:22px 22px 6px 22px!important;' +
    '}' +
    'html[dir="rtl"] [data-help-chat] [style*="align-self: flex-end"][style*="border-radius: 22px"],' +
    'html[dir="rtl"] [data-help-chat] [style*="align-self:flex-end"][style*="border-radius:22px"]{' +
      'border-radius:22px 22px 22px 6px!important;' +
    '}' +
    'html[dir="rtl"] svg:has(path[d^="M19.5 12H5"]),' +
    'html[dir="rtl"] svg:has(path[d="M15 5 8 12l7 7"]),' +
    'html[dir="rtl"] svg:has(path[d="M9 5l7 7-7 7"]),' +
    'html[dir="rtl"] svg:has(path[d="m9 6 6 6-6 6"]){' +
      'transform:scaleX(-1);' +
    '}' +
    'html[dir="rtl"] svg:has(path[d="M9 5l7 7-7 7"])[style*="rotate(0deg)"]{' +
      'transform:scaleX(-1)!important;' +
    '}' +
    'html[dir="rtl"] [style*="left: 0"][style*="top: 50%"] svg:has(path[d^="M19.5 12H5"]),' +
    'html[dir="rtl"] [style*="left:0"][style*="top:50%"] svg:has(path[d^="M19.5 12H5"]),' +
    'html[dir="rtl"] [data-home-button] svg:has(path[d^="M19.5 12H5"]){' +
      'transform:none;' +
    '}';

  function applyDoc() {
    try {
      if (typeof document === 'undefined' || !document.documentElement) return;
      var cur = lang();
      var rtl = isRtl(cur);
      if (document.documentElement.getAttribute('lang') !== cur) {
        document.documentElement.setAttribute('lang', cur);
      }
      if (rtl) {
        if (document.documentElement.getAttribute('dir') !== 'rtl') {
          document.documentElement.setAttribute('dir', 'rtl');
        }
        if (document.head && !document.getElementById('foxy-rtl-style')) {
          var st = document.createElement('style');
          st.id = 'foxy-rtl-style';
          st.textContent = RTL_CSS;
          document.head.appendChild(st);
        }
      } else {
        if (document.documentElement.getAttribute('dir')) {
          document.documentElement.removeAttribute('dir');
        }
        var existing = document.getElementById('foxy-rtl-style');
        if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
      }
    } catch (e) {}
  }

  // Fast idempotent guard: recovers lang / dir / #foxy-rtl-style if documentElement.replaceWith() replaced <head>/<html>.
  function ensureDoc(cur) {
    try {
      if (typeof document === 'undefined' || !document.documentElement) return;
      var de = document.documentElement;
      var rtl = isRtl(cur);
      if (de.getAttribute('lang') !== cur
          || (rtl && (de.getAttribute('dir') !== 'rtl' || (document.head && !document.getElementById('foxy-rtl-style'))))
          || (!rtl && (de.getAttribute('dir') || document.getElementById('foxy-rtl-style')))) {
        applyDoc();
      }
    } catch (e) {}
  }

  function notify() {
    var cur = lang();
    var snap = listeners.slice();
    for (var i = 0; i < snap.length; i++) {
      try { snap[i](cur); } catch (e) {}
    }
  }

  function setMode(next) {
    var raw = (next === 'auto' || !next) ? '' : String(next).trim().toLowerCase();
    var v = raw ? resolveTag(raw) : null;
    if (v === 'en' && raw.indexOf('en') !== 0) v = null;
    if (v && !isAvailable(v)) v = null;
    storeSet(v);
    var active = lang();
    ensurePack(active);
    applyDoc();
    notify();
    return active;
  }

  function onChange(fn) {
    if (typeof fn !== 'function') return function () {};
    listeners.push(fn);
    return function () {
      var idx = listeners.indexOf(fn);
      if (idx >= 0) listeners.splice(idx, 1);
    };
  }

  function langLabel(m) {
    var cur = m || mode();
    if (cur === 'auto') return tx('AUTO');
    var info = BY_CODE[cur];
    if (!info) return cur.toUpperCase();
    try { return info.native.toLocaleUpperCase(cur); } catch (e) { return info.native.toUpperCase(); }
  }

  function register(code, pack) {
    if (!code || !pack || typeof pack !== 'object') return;
    var exact = pack.exact || {};
    var norm = {};
    var upper = {};
    for (var k in exact) {
      if (hasOwn.call(exact, k)) {
        norm[normKey(k)] = exact[k];
        var up = k.toUpperCase();
        if (!hasOwn.call(upper, up)) {
          try { upper[up] = exact[k].toLocaleUpperCase(code); } catch (e) { upper[up] = exact[k].toUpperCase(); }
        }
      }
    }
    PACKS[code] = {
      exact: exact,
      norm: norm,
      upper: upper,
      patterns: pack.patterns || {},
      units: pack.units || {},
      meta: pack.meta || {}
    };
    delete LOADING[code];
    if (lang() === code) {
      applyDoc();
      notify();
    }
  }

  // User tokens, addresses, amounts and protocol payloads are never translated.
  function looksLikeData(s) {
    if (!s || s.length > 900) return true;
    if (/^(?:cashu[AB]|creq[AB]|lnbc|lntb|lnbcrt|lnurl|bc1|tb1|npub1|nsec1|ecashid1|foxyid1|https?:\/\/|wss?:\/\/|mailto:)/i.test(s)) return true;
    if (/^[0-9a-f]{24,}$/i.test(s)) return true;
    if (/\.onion\b/i.test(s)) return true;
    // Allow plain "1 sat" / "5 sats" to reach unit_count pattern while keeping signed/currency amounts ($10.00, ₿ 1,000) untouched.
    if (/^\d+\s+sats?$/i.test(s)) return false;
    if (/^[+\-\u2212]?\s*(?:\$|₿|USD|BTC)?\s*[\d,.]+(?:\s*(?:sats?|USD|BTC))?$/i.test(s)) return true;
    if (/^[\w.+-]+@[\w.-]+\.[a-z]{2,}$/i.test(s)) return true;
    return false;
  }

  function fmt(tpl, args) {
    if (!tpl) return '';
    return tpl.replace(/\{(\d+)\}/g, function (_, idx) {
      var n = Number(idx);
      return (n >= 0 && n < args.length && args[n] != null) ? String(args[n]) : '';
    });
  }

  function unitWord(pack, rawUnit, count) {
    var one = String(count) === '1';
    var u = String(rawUnit || '').toLowerCase();
    var base = u.replace(/s$/, '');
    if (u === 'people') base = 'person';
    var pair = pack.units && pack.units[base];
    if (Array.isArray(pair) && pair.length >= 2) return one ? pair[0] : pair[1];
    return rawUnit;
  }

  // Ordered pattern matchers: outer sentence wrappers (offlineNo) and specific prefixes MUST precede generic ones (e.g. SEND TO before SEND).
  var PATTERN_SPECS = [
    [/^([\s\S]+?) needs a connection\. One is on its way\.$/, function (m) { return m[1] === 'That' ? 'offline_coming_that' : 'offline_coming_what'; }, function (m, pack) { return [txSingle(m[1], pack)]; }],
    [/^([\s\S]+?) needs a connection\. Tap the banner to retry\.$/, function (m) { return m[1] === 'That' ? 'offline_retry_that' : 'offline_retry_what'; }, function (m, pack) { return [txSingle(m[1], pack)]; }],
    [/^SEND TO (.+)$/, 'send_to', function (m) { return [m[1]]; }],
    [/^SEND (.+)$/, 'send', function (m) { return [m[1]]; }],
    [/^PAY (.+)$/, 'pay', function (m) { return [m[1]]; }],
    [/^Remove (.+)$/, 'remove_lc', function (m) { return [m[1]]; }],
    [/^REMOVE (.+)$/, 'remove_uc', function (m) { return [m[1]]; }],
    [/^DELETE (.+)$/, 'delete_uc', function (m) { return [m[1]]; }],
    [/^WITHDRAW TO (.+)$/, 'withdraw_to', function (m) { return [m[1]]; }],
    [/^TRANSFER TO (.+)$/, 'transfer_to', function (m) { return [m[1]]; }],
    [/^UP TO (.+)$/, 'up_to', function (m) { return [m[1]]; }],
    [/^ABOUT (.+)$/, 'about_amt', function (m) { return [m[1]]; }],
    [/^CONNECTING TO (.+)$/, 'connecting_to', function (m) { return [m[1]]; }],
    [/^Switching to (.+)$/, 'switching_to', function (m) { return [m[1]]; }],
    [/^Filter, (\d+) on$/, function (m) { return m[1] === '1' ? 'filter_on_one' : 'filter_on_many'; }, function (m) { return [m[1]]; }],
    [/^(\d+) PERSON$/, 'person_one', function (m) { return [m[1]]; }],
    [/^(\d+) PEOPLE$/, 'person_many', function (m) { return [m[1]]; }],
    [/^(\d+) MATCH$/, 'match_one', function (m) { return [m[1]]; }],
    [/^(\d+) MATCHES$/, 'match_many', function (m) { return [m[1]]; }],
    [/^Split\s*[\u2014-]\s*(\d+) of (\d+) still owed$/, 'split_owed', function (m) { return [m[1], m[2]]; }],
    [/^Receiving ecash<br>(\d+)%$/, 'receiving_pct', function (m) { return [m[1]]; }],
    [/^at \$ (.+) per bitcoin$/, 'rate_per_btc', function (m) { return [m[1]]; }],
    [/^More than the card holds \u2014 short by (.+)$/, 'short_card', function (m) { return [m[1]]; }],
    [/^More than your balance \u2014 short by (.+)$/, 'short_balance', function (m) { return [m[1]]; }],
    [/^The card holds (.+)\. This needs (.+) with the mint's fees\.$/, 'card_needs_fees', function (m) { return [m[1], m[2]]; }],
    [/^Neither balance covers this\. You hold (.+) and (.+?)\.?$/, 'neither_balance', function (m) { return [m[1], m[2]]; }],
    [/^(\d+) of (\d+) shared$/, 'n_of_m_shared', function (m) { return [m[1], m[2]]; }],
    [/^(\d+) of (\d+)$/, 'n_of_m', function (m) { return [m[1], m[2]]; }],
    [/^You pay (.+)$/, 'you_pay', function (m) { return [m[1]]; }],
    [/^Waiting for (.+)$/, 'waiting_for', function (m) { return [m[1]]; }],
    [/^Checking (.+)$/, 'checking', function (m) { return [m[1]]; }],
    [/^Restored on (.+)$/, 'restored_on', function (m) { return [m[1]]; }],
    [/^(.+) PENDING$/, 'pending_amt', function (m) { return [m[1]]; }],
    [/^(\d+) (minute|minutes|hour|hours|day|days) ago$/, 'rel_ago', function (m, pack) { return [m[1], unitWord(pack, m[2], m[1])]; }],
    [/^(\d+) (sat|sats|cent|cents|person|people|minute|minutes|hour|hours|day|days|week|weeks|mint|mints|card|cards|payment|payments)$/, 'unit_count', function (m, pack) { return [m[1], unitWord(pack, m[2], m[1])]; }]
  ];

  function txSingle(core, pack) {
    if (hasOwn.call(pack.exact, core)) return pack.exact[core];
    var nk = normKey(core);
    if (hasOwn.call(pack.norm, nk)) return pack.norm[nk];
    if (looksLikeData(core)) return core;
    for (var i = 0; i < PATTERN_SPECS.length; i++) {
      var spec = PATTERN_SPECS[i];
      var m = nk.match(spec[0]);
      if (m) {
        var patKey = typeof spec[1] === 'function' ? spec[1](m) : spec[1];
        var tpl = pack.patterns[patKey];
        if (tpl) return fmt(tpl, spec[2](m, pack));
      }
    }
    if (core.length > 1 && core === core.toUpperCase() && hasOwn.call(pack.upper, core)) {
      return pack.upper[core];
    }
    return core;
  }

  function tx(str) {
    if (typeof str !== 'string' || !str) return str;
    var active = lang();
    ensureDoc(active);
    if (active === 'en') return str;
    var pack = PACKS[active];
    if (!pack) {
      ensurePack(active);
      return str;
    }
    // O(n) whitespace split — avoids quadratic backtracking on long whitespace runs
    var core = str.trim();
    if (!core) return str;
    var start = str.indexOf(core);
    var pre = str.slice(0, start);
    var post = str.slice(start + core.length);

    var out = txSingle(core, pack);
    if (out !== core) return pre + out + post;
    if (core.indexOf('\n\n') !== -1) {
      var paras = core.split('\n\n'), pChanged = false;
      for (var p = 0; p < paras.length; p++) {
        var tp = tx(paras[p]);
        if (tp !== paras[p]) { paras[p] = tp; pChanged = true; }
      }
      if (pChanged) return pre + paras.join('\n\n') + post;
    }
    if (core.indexOf('\n') !== -1) {
      var lines = core.split('\n'), lChanged = false;
      for (var l = 0; l < lines.length; l++) {
        var tl = tx(lines[l]);
        if (tl !== lines[l]) { lines[l] = tl; lChanged = true; }
      }
      if (lChanged) return pre + lines.join('\n') + post;
    }
    return str;
  }

  function legalNotice() {
    var active = lang();
    if (active === 'en') return '';
    var pack = PACKS[active];
    return (pack && pack.meta && pack.meta.legalNotice) || 'This legal document is shown in English for now.';
  }

  function recoveryWordsNotice() {
    var active = lang();
    if (active === 'en') return '';
    var pack = PACKS[active];
    return (pack && pack.meta && pack.meta.seedWordsNotice) || 'The 12 recovery words are always in English.';
  }

  var api = {
    KEY: KEY,
    LANGUAGES: LANGUAGES,
    PACK_FILES: PACK_FILES,
    resolveTag: resolveTag,
    mode: mode,
    osLang: osLang,
    lang: lang,
    langInfo: langInfo,
    dir: dir,
    isRtl: isRtl,
    availableLanguages: availableLanguages,
    setMode: setMode,
    onChange: onChange,
    langLabel: langLabel,
    register: register,
    legalNotice: legalNotice,
    recoveryWordsNotice: recoveryWordsNotice,
    tx: tx,
    t: function (en, translated) { return lang() === 'en' ? en : (translated || tx(en)); },
    applyDoc: applyDoc
  };

  if (typeof window !== 'undefined') window.FoxyI18n = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;

  var initial = lang();
  ensurePack(initial);
  applyDoc();
})();
