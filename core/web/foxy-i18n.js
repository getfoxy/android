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
      meta: pack.meta || {},
      rtl: isRtl(code),
      code: code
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

  /* A value put into a translated sentence. In a right-to-left language (ar, fa, ur) it is wrapped in a first-strong
   * isolate (U+2068 ... U+2069), so an amount, a name or a mint inside an Arabic sentence keeps its own direction and
   * does not pull the words around it ("$ 10.00" keeps its sign on the left). A value already isolated is left as it
   * is, as is one the pack's own template isolates, and left-to-right languages get the value unchanged. */
  function fmt(tpl, args, iso) {
    if (!tpl) return '';
    return tpl.replace(/\{(\d+)\}/g, function (ph, idx, at) {
      var n = Number(idx);
      if (!(n >= 0 && n < args.length && args[n] != null)) return '';
      var v = String(args[n]);
      if (!iso || !v || /^[\u2066-\u2068][\s\S]*\u2069$/.test(v)) return v;
      // (a pack that isolates the value in its own template, "\u2066{0}\u2069", is left as it is)
      if (/[\u2066-\u2068]$/.test(tpl.slice(0, at)) && tpl.charAt(at + ph.length) === '\u2069') return v;
      return '\u2068' + v + '\u2069';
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
    // (a card's change, the rest of it waiting for the card's PIN: REST OF THE CHANGE NEEDS THE PIN and its LATER, 26f-flashcard.js `fcChangeTail`)
    [/^(.+) of the change is already back on the card\. The other (.+) goes on with the card's PIN\.$/, 'card_change_tail', function (m) { return [m[1], m[2]]; }],
    [/^(.+) is kept for that card\. It goes on with the PIN, here or on the holder's own phone\.$/, 'card_tail_kept', function (m) { return [m[1]]; }],
    // (the same, on a phone with drop-offs off, where it goes on here alone)
    [/^(.+) is kept for that card\. It goes on with the PIN, here\.$/, 'card_tail_kept_here', function (m) { return [m[1]]; }],
    [/^Neither balance covers this\. You hold (.+) and (.+?)\.?$/, 'neither_balance', function (m) { return [m[1], m[2]]; }],
    [/^(\d+) of (\d+) shared$/, 'n_of_m_shared', function (m) { return [m[1], m[2]]; }],
    [/^(\d+) of (\d+)$/, 'n_of_m', function (m) { return [m[1], m[2]]; }],
    [/^You pay (.+)$/, 'you_pay', function (m) { return [m[1]]; }],
    [/^Waiting for (.+)$/, 'waiting_for', function (m) { return [m[1]]; }],
    [/^Checking (.+)$/, 'checking', function (m) { return [m[1]]; }],
    [/^Restored on (.+)$/, 'restored_on', function (m) { return [m[1]]; }],
    [/^(.+) PENDING$/, 'pending_amt', function (m) { return [m[1]]; }],
    [/^(\d+) (minute|minutes|hour|hours|day|days) ago$/, 'rel_ago', function (m, pack) { return [m[1], unitWord(pack, m[2], m[1])]; }],
    [/^(\d+) (sat|sats|cent|cents|person|people|minute|minutes|hour|hours|day|days|week|weeks|mint|mints|card|cards|payment|payments|tap|taps|piece|pieces|token|tokens)$/, 'unit_count', function (m, pack) { return [m[1], unitWord(pack, m[2], m[1])]; }]
  ];

  /* Joined sentences of the app ("Pay " + amount + " from"), one entry each: [pattern key, English template, flags].
   * Written by tools/i18n/extract.js from the code; the template is the pattern (each {n} matches any text) and
   * catalog.json web.patterns has the same template for the translators. Flags, one letter per {n} in order:
   * r = put in as it is (an amount, a name), t = translated first (Foxy's own words chosen in the code); a final
   * e = tried before the hand-written patterns above, where one of them would take the sentence and leave words. */
  /* BEGIN GENERATED PATTERNS (tools/i18n/extract.js; edit the catalog, not these lines) */
  var GEN_PATTERNS = [
    ["g_this_card_pays_up_to_0_straight_18s","This card pays up to {0} straight away, change or no change. Over it, the card has to be held about {1} seconds, and {2} seconds more for every {3} beyond that. It is kept at this many dollars: this phone sets the card again when the price has moved. {4}Only this phone, or a phone restored from its seed phrase, can change or remove it.","ttttt"],
    ["g_this_card_pays_up_to_0_straight_1mj","This card pays up to {0} straight away, change or no change. Over it, the card has to be held about {1} seconds, and {2} second more for every {3} beyond that. It is kept at this many dollars: this phone sets the card again when the price has moved. {4}Only this phone, or a phone restored from its seed phrase, can change or remove it.","ttttt"],
    ["g_this_card_will_pay_up_to_this_juk","This card will pay up to this much without its PIN, until it next visits your phone. Over it, the PIN is asked for the whole payment. It is kept at this many dollars: this phone sets the card again when the price has moved. Only this phone, or a phone restored from its seed phrase, can change or remove it.{0}","t"],
    ["g_the_mint_says_the_0_this_card_2zd","The mint says the {0} this card paid while you were offline was already spent before this phone could settle it. That card, or a copy of it, spent the same money twice. It is not in your balance, and the payment is marked failed in your history. The share of the bill it paid is open again.","t"],
    ["g_this_card_will_pay_up_to_this_6oi","This card will pay up to this much a day without its PIN. Over it, the PIN is asked for the whole payment. It is kept at this many dollars: this phone sets the card again when the price has moved. Only this phone, or a phone restored from its seed phrase, can change or remove it.{0}","t"],
    ["g_this_phone_could_not_settle_the_0_3j8","This phone could not settle the {0} a card paid while you were offline before its date{1}. After that date the money goes back to the card’s owner, and it has. It is not in your balance, and the payment is marked failed in your history. The share of the bill it paid is open again.","tt"],
    ["g_the_0_you_accepted_while_you_were_j4h","The {0} you accepted while you were both offline had already been spent by the time this phone could check. The mint would not honour them, so they have come off your balance and the payment is marked failed in your history. Nothing else of yours is affected.","t"],
    ["g_0_pieces_of_ecash_this_phone_handed_yil","{0} pieces of ecash this phone handed on are still on payments waiting to be claimed, and Foxy keeps the only note that stops each going out twice. It will not hand on more until some of them have been claimed: connect, let them finish, and try again.","t"],
    ["g_0_shares_still_owed_on_it_pick_vai","{0} shares still owed on it. Pick it up where you left off, or stop collecting it and start a new bill. Shares already paid stay in your history, and if someone pays their share later it still reaches your wallet — you just will not see it here.","t"],
    ["g_the_mint_says_the_0_this_card_rlx","The mint says the {0} this card paid while you were offline was already spent before this phone could settle it. That card, or a copy of it, spent the same money twice. It is not in your balance, and the payment is marked failed in your history.","t"],
    ["g_0_share_still_owed_on_it_pick_t5b","{0} share still owed on it. Pick it up where you left off, or stop collecting it and start a new bill. Shares already paid stay in your history, and if someone pays their share later it still reaches your wallet — you just will not see it here.","t"],
    ["g_this_card_pays_up_to_0_straight_o5h","This card pays up to {0} straight away, change or no change. Over it, the card has to be held about {1} seconds, and {2} seconds more for every {3} beyond that. {4}Only this phone, or a phone restored from its seed phrase, can change or remove it.","ttttt"],
    ["g_this_card_pays_up_to_0_straight_b78","This card pays up to {0} straight away, change or no change. Over it, the card has to be held about {1} seconds, and {2} second more for every {3} beyond that. {4}Only this phone, or a phone restored from its seed phrase, can change or remove it.","ttttt"],
    ["g_this_phone_could_not_settle_the_0_aca","This phone could not settle the {0} a card paid while you were offline before its date{1}. After that date the money goes back to the card’s owner, and it has. It is not in your balance, and the payment is marked failed in your history.","tt"],
    ["g_0_foxy_keeps_a_copy_here_for_4it","{0}Foxy keeps a copy here for that. Erasing Foxy or deleting the app deletes it. Write your current words down first. Foxy couldn’t check the payments marked not checked, so their amounts may not be real. They aren’t counted above.","t"],
    ["g_0_has_not_answered_since_1_2_lmd","{0} has not answered since {1}. {2} sats of your balance are there, and ecash can only ever be redeemed at the mint that issued it. It may come back, and if it does, the ecash is still good. If it never does, nothing else can recover it.","rrt"],
    ["g_0_shares_still_owed_this_screen_goes_j0v","{0} shares still owed. This screen goes away and the bill stops being tracked. Shares already paid stay in your history, and if someone pays their share later it still reaches your wallet — you just will not see it here.","t"],
    ["g_this_card_will_pay_up_to_this_zsl","This card will pay up to this much without its PIN, until it next visits your phone. Over it, the PIN is asked for the whole payment. Only this phone, or a phone restored from its seed phrase, can change or remove it.{0}","t"],
    ["g_0_share_still_owed_this_screen_goes_sqy","{0} share still owed. This screen goes away and the bill stops being tracked. Shares already paid stay in your history, and if someone pays their share later it still reaches your wallet — you just will not see it here.","t"],
    ["g_the_balance_and_history_shown_are_the_24i","The balance and history shown are the ones on this phone. Receiving by Lightning, paying, swapping and anything else that needs {0} waits until it answers. Ecash locked to this phone can still be taken by tap.{1}","rt"],
    ["g_the_payment_of_0_was_made_but_z6o","The payment of {0} was made, but Foxy’s storage on this phone is full, so its token could not be written down. It is kept on record and comes back as a token to hand over once there is room. {1} Then reopen Foxy.","tt"],
    ["g_the_mint_changed_its_keys_or_its_8um","The mint changed its keys or its fee after a card paid you {0} while you were offline, and it will not take the card’s signature now. It is not in your balance.{1} The share of the bill it paid is open again.","tt"],
    ["g_this_card_holds_0_this_phone_cant_g6t","This card holds {0} this phone can’t check. It may be from an older load or another phone. Remove it so the card can be emptied? If it’s real, RESTORE LOST CARD in the menu brings it back after its date.","t"],
    ["g_the_mint_would_not_take_the_cards_5g1","The mint would not take the card’s signature for the {0} it paid you while you were offline, so this phone cannot settle it. It is not in your balance.{1} The share of the bill it paid is open again.","tt"],
    ["g_this_card_will_pay_up_to_this_ozv","This card will pay up to this much a day without its PIN. Over it, the PIN is asked for the whole payment. Only this phone, or a phone restored from its seed phrase, can change or remove it.{0}","t"],
    ["g_0_issued_1_proofs_whose_signature_does_qsh","{0} issued {1} proofs whose signature does not match the keys it publishes. The ecash is kept, but a mint doing this may be marking this wallet. Consider moving your balance to another mint.","rt"],
    ["g_0_sats_the_mint_called_spent_could_ioq","{0} sats the mint called spent could not be rebuilt from your seed, so Foxy set them aside instead of deleting them. If you know this ecash is still good, put it back; otherwise leave it.","t"],
    ["g_0_issued_1_proof_whose_signature_does_jh4","{0} issued {1} proof whose signature does not match the keys it publishes. The ecash is kept, but a mint doing this may be marking this wallet. Consider moving your balance to another mint.","rt"],
    ["g_0_this_card_keeps_its_time_by_aq0","{0}This card keeps its time by Bitcoin blocks, which no terminal can set. Each tap is shown at the time the phone that tapped it told the card, with the block the card had beside it.","t"],
    ["g_foxy_connection_diary_0_lines_newest_first_4uv","Foxy connection diary, {0} lines, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_foxy_connection_diary_0_line_newest_first_6wi","Foxy connection diary, {0} line, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_send_at_least_0_sats_less_than_uxu","Send at least {0} sats. Less than that is lost, not returned. {1}This address keeps working on this phone. Foxy checks it less often as it gets older, about once a week after a month.","tt"],
    ["g_foxy_could_not_save_ecash_this_phones_i4o","Foxy could not save ecash: this phone’s storage refused the write (it is full). Nothing is lost; it is on record and comes back when Foxy reopens with room. {0} Then reopen Foxy.","t"],
    ["g_0_1_are_still_waiting_to_finish_0a9","{0} {1} are still waiting to finish, and Foxy keeps the only way to claim each. It will not start another until some of them have finished: connect, let them finish, and try again.","tt"],
    ["g_0_sats_of_set_aside_ecash_also_2tp","{0} sats of set-aside ecash also have no record of which mint issued them, so Foxy keeps them aside rather than guess. They are not in your balance and nothing has been deleted.","t"],
    ["g_0_it_is_kept_at_this_many_w16","{0}It is kept at this many dollars: this phone sets the card again when the price has moved. {1}Only this phone, or a phone restored from its seed phrase, can change or remove it.","tt"],
    ["g_0_on_this_card_failed_its_check_5iq","{0} on this card failed its check, and {1} couldn’t be checked. Remove both so the card can be emptied? If it’s real, RESTORE LOST CARD in the menu brings it back after its date.","tt"],
    ["g_you_have_0_cashier_codes_that_counts_ms0","You have {0} cashier codes. That counts the ones in use and the ones ended or run out in the last week. Their cashiers may still send sales with them. You can make a new one {1}.","tt"],
    ["g_this_phone_is_offline_and_paying_0_2fy","This phone is offline, and paying {0} from this card would leave more than {1} of change for this phone to send back later. Pay another amount, or pay when this phone is online.","tt"],
    ["g_0_sent_signatures_that_do_not_match_dut","{0} sent signatures that do not match the keys it publishes. The invoice was paid, but Foxy will not collect ecash it cannot verify, and will not ask this mint for it again.","r"],
    ["g_this_card_holds_0_the_mint_didnt_00y","This card holds {0} the mint didn’t make. It can’t be spent. Remove it so the card can be emptied? If it’s real, RESTORE LOST CARD in the menu brings it back after its date.","t"],
    ["g_0_sats_of_set_aside_ecash_have_kli","{0} sats of set-aside ecash have no record of which mint issued them, so Foxy keeps them aside rather than guess. They are not in your balance and nothing has been deleted.","t"],
    ["g_foxy_errors_0_lines_newest_first_tokens_mel","Foxy errors, {0} lines, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_this_card_will_pay_up_to_this_j4g","This card will pay up to this straight away, change or no change. Over it, the card has to be held about {0} seconds, and {1} seconds more for every limit’s worth beyond that.","tt"],
    ["g_foxy_errors_0_line_newest_first_tokens_yos","Foxy errors, {0} line, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_it_holds_0_in_pieces_larger_than_ycc","It holds {0} in pieces larger than that. On a card that holds both currencies they are not recut: they stay as they are, and a till holds the card longer to pay with them.","t"],
    ["g_this_card_will_pay_up_to_this_omv","This card will pay up to this straight away, change or no change. Over it, the card has to be held about {0} seconds, and {1} second more for every limit’s worth beyond that.","tt"],
    ["g_foxy_log_0_lines_newest_first_tokens_d0g","Foxy log, {0} lines, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_foxys_storage_on_this_phone_is_full_0z9","Foxy’s storage on this phone is full, so the token could not be written down and was not made. Your ecash is back in your balance (less the mint’s fee for the swap). {0}","t"],
    ["g_foxy_log_0_line_newest_first_tokens_ubt","Foxy log, {0} line, newest first. Tokens, invoices, payment requests, Lightning addresses, onion addresses and keys are already removed; mint hosts and amounts are not.","t"],
    ["g_0_does_not_pay_bitcoin_addresses_so_6a4","{0} does not pay bitcoin addresses, so a Foxy Card cannot pay one from here. Ask them for a Lightning invoice, or WITHDRAW to this phone and pay from a mint that does.","r"],
    ["g_this_phone_is_offline_so_it_cannot_7ts","This phone is offline, so it cannot give change, and this card does not hold pieces that make exactly {0}. Pay an amount it can make, or pay when this phone is online.","t"],
    ["g_the_mint_refused_it_and_the_card_1ty","The mint refused it, and the card had already signed for it, so {0} can’t go back onto the card. It comes back to this phone after its date, with RESTORE LOST CARD.","t"],
    ["g_this_cards_money_was_put_on_it_rfp","This card’s money was put on it at two different times, and one payment can use only one of them. The most it can pay at once is {0}: take the payment in two parts.","t"],
    ["g_this_ecash_is_locked_to_the_person_gp2","This ecash is locked to the person you sent it to, so only they can take it. It is waiting for them. If they don’t take it by {0}, it comes back to you by itself.","r"],
    ["g_the_mint_changed_its_keys_or_its_180","The mint changed its keys or its fee after a card paid you {0} while you were offline, and it will not take the card’s signature now. It is not in your balance.{1}","tt"],
    ["g_your_balance_is_0_the_payments_below_7zd","Your balance is {0}. The payments below account for {1}. {2} more is here than they explain. A restore from your words, or a swap whose record was lost, can do this.","ttt"],
    ["g_your_balance_is_0_the_payments_below_ru5","Your balance is {0}. The payments below account for {1}. {2} less is here than they explain. A restore from your words, or a swap whose record was lost, can do this.","ttt"],
    ["g_a_card_paid_this_while_this_phone_ph8","A card paid this while this phone was offline. The card signed it over to this phone, and Foxy settles it with the mint the next time this phone is online.{0}","t"],
    ["g_it_will_be_ready_once_this_phone_tcv","It will be ready once this phone is back online, and goes on your card the next time you tap it on any Foxy phone. You can’t spend this change until then.{0}","t"],
    ["g_the_mint_refused_this_payment_and_the_79d","The mint refused this payment, and the card had already signed for it, so {0} can’t go back onto the card. It comes back to the card’s owner after its date.","t"],
    ["g_0_is_being_recovered_from_the_mint_w17","{0} is being recovered from the mint: it took that piece for a swap after Foxy was put away, and the new pieces are collected the next time Foxy is online.","t"],
    ["g_for_0_share_it_with_them_they_5x7","For {0}. Share it with them: they paste it into Foxy to send money to this card. Keep it between the two of you: whoever has it can send money to the card.","r"],
    ["g_the_balance_and_history_shown_are_the_691","The balance and history shown are the ones on this phone. Receiving by Lightning, paying, swapping and anything else that needs {0} waits until it answers.{1}","rt"],
    ["g_this_phone_is_offline_and_already_owes_tir","This phone is offline and already owes this card {0} of change, and it can owe one card {1} at the most. Pay another amount, or pay when this phone is online.","tt"],
    ["g_this_card_holds_0_this_phone_cant_l46","This card holds {0} this phone can’t check. It may be from an older load or another phone. Remove it so the card can be emptied? If it’s real, it’s lost.","t"],
    ["g_this_cards_money_was_put_on_it_xjb","This card’s money was put on it at two different times, and one payment can use only one of them. The most it can pay at once is {0}. Nothing was taken.","t"],
    ["g_the_mint_would_not_take_the_cards_v0t","The mint would not take the card’s signature for the {0} it paid you while you were offline, so this phone cannot settle it. It is not in your balance.{1}","tt"],
    ["g_0_sent_signatures_that_do_not_match_az6","{0} sent signatures that do not match the keys it publishes. The payment went through; the change it sent back could not be verified and was not kept.","r"],
    ["g_0_was_paid_to_your_invoice_at_m38","{0} was paid to your invoice at {1}, but this phone could not match all of what the mint made. Its record is kept. Report it so Foxy can look into it.","tr"],
    ["g_the_mint_refused_it_and_the_card_w8q","The mint refused it, and the card had already signed for it, so {0} can’t go back onto the card. It comes back to the card’s owner after its date.","t"],
    ["g_this_phone_is_offline_and_this_card_636","This phone is offline, and this card can’t make {0} with its change in 4 pieces or fewer. Pay another amount, or pay when this phone is online.","t"],
    ["g_the_0_payments_you_accepted_at_risk_5lx","The {0} payments you accepted at risk have been claimed.<br><strong>{1}</strong> and <strong>{2}</strong> is now yours and nobody else can spend it.","ttt"],
    ["g_this_phone_is_offline_and_this_card_u67","This phone is offline, and this card can’t make {0} with its change in {1} pieces or fewer. Pay another amount, or pay when this phone is online.","tt"],
    ["g_to_pay_this_the_card_would_have_9es","To pay this the card would have to be held for {0} seconds, which is longer than a tap lasts. Its per tap limit is {1}: take {2} or less at a time.","ttt"],
    ["g_the_smallest_you_can_make_is_0_923","The smallest you can make is {0} sats for a {1}-sat payment. You are both offline, so they cannot give you the extra {2} sats back — they keep it.","ttt"],
    ["g_the_payment_you_accepted_at_risk_has_ovo","The payment you accepted at risk has been claimed.<br><strong>{0}</strong> and <strong>{1}</strong> is now yours and nobody else can spend it.","tt"],
    ["g_this_ecash_is_from_0_not_your_g72","This ecash is from {0}, not your mint. Offline, Foxy cannot check it or bring it home, so it was not accepted. Reconnect and scan it again.","r"],
    ["g_0_spent_pieces_let_go_which_the_hqp","{0} spent pieces let go, which the mint had already spent. The card signs to let a piece go, and writes that as a payment; no money moved.","t"],
    ["g_not_enough_on_this_card_0_of_blh","Not enough on this card. {0} of change is still waiting from an earlier payment. It can be added once that payment’s phone is back online.","t"],
    ["g_0_sats_of_yours_are_at_1_7n6","{0} sats of yours are at {1}, which is their mint, not {2}. Bringing the payment home left it there, and it is yours to move whenever you like.","trr"],
    ["g_cashier_codes_can_still_take_payments_and_pz0","Cashier codes can still take payments, and those only open with your current words. Replace works {0}. See POINT OF SALE > CASHIER CODES.","t"],
    ["g_foxy_checked_its_records_from_0_to_4vz","Foxy checked its records from {0} to now: no payment out, no money held, no step left open and no fall in a balance they do not explain.","t"],
    ["g_0_of_change_from_1_has_not_bnj","{0} of change from {1} has not reached this phone. Ask the receiver to open that payment in their history and show its code, then scan it.{2}","ttt"],
    ["g_foxys_storage_on_this_phone_is_full_qhj","Foxy’s storage on this phone is full, so the token could not be written down and was not made. Your ecash is back in your balance. {0}","t"],
    ["g_0_says_the_money_paid_to_this_ei3","{0} says the money paid to this invoice was already collected, by this phone or another with your words. Look for it in your history.","r"],
    ["g_this_cards_money_was_put_on_it_myy","This card’s money was put on it at two different times, and one payment can use only one of them. The most it can pay at once is {0}.","t"],
    ["g_0_was_paid_to_your_invoice_at_cgu","{0} was paid to your invoice at {1}, and the mint has made the ecash. Its answer did not reach this phone. ASK THE MINT brings it back.","tr"],
    ["g_0_sats_of_your_balance_are_at_jha","{0} sats of your balance are at {1}. A mint holds the real bitcoin behind the ecash it issues, and a mint can fail or stop paying out.","tr"],
    ["g_this_request_wants_0_you_are_on_4pi","This request wants {0}. You are on {1}. Ecash from a mint you do not know may not be worth anything, and only that mint can redeem it.","rt"],
    ["g_your_mint_has_not_said_whether_the_hv5","Your mint has not said whether the payment to {0} went. Foxy is holding the sats until it says either way. They have not been paid.","t"],
    ["g_0_the_mint_did_not_make_its_axp","{0}The mint did not make its {1} of change. This phone tries again whenever it connects, and then a tap of the card here receives it.","tt"],
    ["g_ask_the_receiver_to_scan_this_qr_li3","Ask the receiver to scan this QR code. Their phone will then show a code for your <strong>{0}</strong> change: scan it to collect.","t"],
    ["g_the_smallest_you_can_make_is_0_coq","The smallest you can make is {0} sats for a {1}-sat payment. They are online, so the extra {2} sats come straight back to you as change.","ttt"],
    ["g_0_cashier_payments_wait_on_this_phone_urs","{0} cashier payments wait on this phone for the words their codes were made with. Foxy takes them in if you put those words back.","t"],
    ["g_high_risk_these_0_are_locked_to_ms4","HIGH RISK: these {0} are locked to them, so only they can take them and you cannot take them back. Show them the token to finish.","t"],
    ["g_foxy_could_not_use_this_wallets_seed_ihk","Foxy could not use this wallet’s seed on this phone ({0}). Nothing has been created or changed — unlock the phone and try again.","t"],
    ["g_foxy_has_no_secret_from_the_phone_8vn","Foxy has no secret from the phone for counter {0} on keyset {1}, and will not make one from the placeholder seed. Nothing was sent.","tt"],
    ["g_the_card_holds_0_and_1_of_chz","The card holds {0}, and {1} of {2} was still to pay.{3} What it signed for this payment goes back on it once this phone reaches the mint.","tttt"],
    ["g_0_does_not_lock_payments_to_a_91w","{0} does not lock payments to a key, so tips cannot be passed on from it. Keep them yourself, or open the till at another mint.","r"],
    ["g_receipts_kept_on_this_phone_0_of_j3d","Receipts kept on this phone: {0} of {1}. Each names the swap its money went into, which can be matched to the wallet that took it.{2}","ttt"],
    ["g_this_is_0_ecash_foxy_cannot_move_r75","This is {0} ecash. Foxy cannot move it to your mint, so redeeming keeps it at {1} as {2} ecash. Reject and the token stays as it is.","rrr"],
    ["g_0_came_off_the_card_into_this_r2g","{0} came off the card into this phone. {1} the mint says is already spent is still on the card: WITHDRAW ALL or RESET clears it.","tt"],
    ["g_0_on_this_card_failed_its_check_ajn","{0} on this card failed its check, and {1} couldn’t be checked. Remove both so the card can be emptied? If it’s real, it’s lost.","tt"],
    ["g_this_ecash_can_be_taken_back_by_xyp","This ecash can be taken back by the sender after {0}, which is too soon to be safe. Ask them to send it without a time lock.","t"],
    ["g_0_has_not_been_seen_on_this_qi3","{0} has not been seen on this phone yet, so the till cannot take payments there until there is a connection to ask it once.","r"],
    ["g_the_payment_is_leaving_0_for_1_ywk","The payment is leaving {0} for {1}, and their mint has not said it is done. Foxy is holding it until the mint says either way.","rr"],
    ["g_this_card_holds_0_the_mint_didnt_ger","This card holds {0} the mint didn’t make. It can’t be spent. Remove it so the card can be emptied? If it’s real, it’s lost.","t"],
    ["g_keyset_0_is_a_legacy_base64_keyset_m7n","keyset {0} is a legacy (base64) keyset, and the phone derives secrets only for 00 and 01 keysets, so it cannot be restored","t"],
    ["g_the_sats_left_your_mint_for_0_m2m","The sats left your mint for {0}, and {1} has not handed them over yet. Foxy collects them by itself. They have not been paid.","tt"],
    ["g_this_ecash_can_be_taken_back_by_rd0","This ecash can be taken back by the sender after {0}, so it cannot be accepted offline. Take it when this phone is online.","t"],
    ["g_that_token_came_to_0_sats_after_5xz","That token came to {0} sats after the mint’s fee; this share is {1} sats. It is in your wallet, and the share is still owed.","tt"],
    ["g_the_0_payments_you_accepted_at_risk_ved","The {0} payments you accepted at risk have been claimed.<br><strong>{1}</strong> is now yours and nobody else can spend it.","tt"],
    ["g_clearing_history_would_free_only_0_most_mp1","Clearing history would free only {0}. Most of the room is held by {1}. A small payment, a receive or a claim can still go.","tt"],
    ["g_the_card_was_taken_away_before_it_yx1","The card was taken away before it had signed for all of it. {0} came off it into this phone; tap it again for the rest.","t"],
    ["g_0_kept_by_the_card_itself_no_sss","{0}Kept by the card itself. No phone or terminal can change it. Shown as a guest: nothing of it is kept on this phone.","t"],
    ["g_the_card_holds_0_and_1_of_dv8","The card holds {0}, and {1} of {2} was still to pay.{3} What it signed for this payment goes back on it: tap it to put it back.","tttt"],
    ["g_this_card_can_pay_0_at_once_xj3","This card can pay {0} at once, and no more: its money is in more pieces than it signs for in one go. Take it in parts.","t"],
    ["g_0_foxy_keeps_a_copy_here_for_g7p","{0}Foxy keeps a copy here for that. Erasing Foxy or deleting the app deletes it. Write your current words down first.","t"],
    ["g_that_is_not_the_card_on_the_78i","That is not the card on the screen. Nothing was put on it. {0} waits for the card on the screen. Tap it to put it on.","t"],
    ["g_the_payment_you_accepted_at_risk_has_0cn","The payment you accepted at risk has been claimed.<br><strong>{0}</strong> is now yours and nobody else can spend it.","t"],
    ["g_you_already_have_a_contact_called_0_usq","You already have a contact called {0}, with a different Ecash ID. Check the two before you pay. The new one is first.","r"],
    ["g_0_are_in_your_wallet_again_at_0qp","{0} are in your wallet again, at risk until Foxy has swapped them for new pieces. Foxy will keep trying. They said: {1}","tt"],
    ["g_that_token_holds_0_ecash_which_foxy_1vi","That token holds {0} ecash, which Foxy never sends, so there is nothing to take back. Receive it as a token instead.","t"],
    ["g_0_is_in_your_wallet_again_at_7d3","{0} is in your wallet again, at risk until Foxy has swapped them for new pieces. Foxy will keep trying. They said: {1}","tt"],
    ["g_an_ended_cashier_code_can_still_take_ngs","An ended cashier code can still take late payments, and those only open with your current words. Replace works {0}.","t"],
    ["g_it_holds_0_in_pieces_larger_than_1ms","It holds {0} in pieces larger than that: with your PIN they are recut under the new limit, in two taps of the card.","t"],
    ["g_the_card_no_longer_lists_this_change_w0j","The card no longer lists this change. The {0} of this change will be gone for good: nothing can put it on the card.","t"],
    ["g_the_mint_has_your_0_and_has_tr6","The mint has your {0} and has not finished the swap yet. Foxy finishes it by itself the next time the mint answers.{1}","tt"],
    ["g_the_mints_fee_went_up_this_transfer_ii7","The mint’s fee went up. This transfer now needs {0} with the mint’s fees, not the {1} you confirmed. Nothing was sent.","tt"],
    ["g_the_mints_price_moved_this_transfer_now_cla","The mint’s price moved. This transfer now needs {0} with the mint’s fees, not the {1} you confirmed. Nothing was sent.","tt"],
    ["g_the_payment_to_0_has_not_finished_gk0","The payment to {0} has not finished. Foxy holds the money until the mint says either way. Nothing went on the card.","t"],
    ["g_they_can_only_be_paid_ecash_from_tq1","They can only be paid ecash from {0}, and Foxy is paying from {1}. You do hold money at {2} — switch to it and tap again.","ttr"],
    ["g_0_are_in_your_wallet_again_at_o0g","{0} are in your wallet again, at risk until Foxy has swapped it for new pieces. Foxy will keep trying. They said: {1}","tt"],
    ["g_foxys_money_journal_has_no_earlier_balance_u7h","Foxy’s money journal has no earlier balance at {0} to start from, so these come from history and what is held now.","r"],
    ["g_the_mints_fee_went_up_this_payment_k0g","The mint’s fee went up: this payment now needs {0} with the mint’s fees, not the {1} you confirmed. Nothing was sent.","tt"],
    ["g_the_mints_price_moved_this_payment_now_hsx","The mint’s price moved: this payment now needs {0} with the mint’s fees, not the {1} you confirmed. Nothing was sent.","tt"],
    ["g_0_is_in_your_wallet_again_at_1qu","{0} is in your wallet again, at risk until Foxy has swapped it for new pieces. Foxy will keep trying. They said: {1}","tt"],
    ["g_0_is_turning_requests_away_for_now_ma8","{0} is turning requests away for now: too many have reached it this way. Nothing was done. Try again in a minute.","r"],
    ["g_this_phone_alone_asks_for_the_pin_8bh","This phone alone asks for the PIN above {0}; a phone restored from the seed phrase, or any other phone, does not.","t"],
    ["g_0_a_terminal_told_this_card_the_jrg","{0}A terminal told this card the time twice in one tap, more than two minutes apart. No phone’s clock does that.","t"],
    ["g_0_comes_off_the_list_a_cashier_yvu","{0} comes off the list. A cashier already working by it is not told, and anything they still send is taken here.","r"],
    ["g_that_tokens_signatures_do_not_match_the_gca","That token’s signatures do not match the keys {0} publishes, so it was not accepted. Nothing was taken from you.","r"],
    ["g_the_payers_phone_last_saw_the_bitcoin_ztx","The payer’s phone last saw the Bitcoin price {0}. Foxy does not take a payment worked out from a price that old.","t"],
    ["g_their_website_said_no_and_your_ecash_mng","Their website said no, and your ecash has been redeemed all the same: {0}. Its entry in your history says paid.","t"],
    ["g_0_does_not_pay_invoices_that_name_hm2","{0} does not pay invoices that name no amount. Ask for one with the amount on it, or move to a mint that does.","r"],
    ["g_high_risk_they_have_seen_these_0_hef","HIGH RISK: they have seen these {0} and can still redeem them. Foxy takes them back when it has a connection.","t"],
    ["g_that_invoice_is_at_0_and_this_zz2","That invoice is at {0}, and this phone is on another mint just now. Foxy asks {1} for it again on its next look.","rr"],
    ["g_the_card_pays_at_most_0_in_tu2","The card pays at most {0} in one tap, and this payment is more than that. Charge it in parts, a tap for each.","t"],
    ["g_clearing_history_on_the_history_screen_frees_8i4","Clearing history on the History screen frees {0}, which is enough, and keeps every token nobody has claimed.","t"],
    ["g_this_phone_is_offline_so_at_0_95l","This phone is offline, so at {0} it can only take ecash locked to it. Try again when either phone is online.","r"],
    ["g_your_balance_at_0_fell_by_1_7ox","Your balance at {0} fell by {1} {2}, and no record explains it. That is a bug in Foxy’s records: please report it.","rtt"],
    ["g_it_holds_0_1_is_waiting_for_65h","It holds {0}. {1} is waiting for your card. Add it now with the card’s PIN, then pay again. Nothing was taken.","tt"],
    ["g_the_cards_mint_charges_0_on_the_ydf","The card’s mint charges {0} on the pieces this card would pay with, more than was shown. Nothing was taken.","t"],
    ["g_your_balance_at_0_fell_by_1_slz","Your balance at {0} fell by {1}, and no record explains it. That is a bug in Foxy’s records: please report it.","rt"],
    ["g_0_says_this_invoice_has_not_been_swg","{0} says this invoice has not been paid. The money has not left the payer: ask them to check their wallet.","r"],
    ["g_another_0_sats_a_card_paid_while_x2a","Another {0} sats a card paid while this phone was offline cannot be spent until the mint has settled them.","t"],
    ["g_if_this_is_the_id_of_an_9ye","If this is the ID of an invoice made with your words, Foxy can ask {0} about it and collect what was paid.","r"],
    ["g_this_phone_tried_to_pay_this_0_8yo","This phone tried to pay this: {0} at {1}. It did not go, and the money stayed. It is in Foxy’s older records.","tr"],
    ["g_0_did_not_answer_the_proof_is_qfy","{0} did not answer. The proof is this phone’s record of the payment; ask again later for the mint’s word.","r"],
    ["g_0_the_rest_of_the_cards_change_42e","{0}The rest of the card’s change goes on the next time the card is opened with VIEW AS GUEST and its PIN.","t"],
    ["g_this_phone_is_holding_0_of_payments_9vw","This phone is holding {0} of payments that are not settled yet, so it cannot take more until it connects.","t"],
    ["g_0_holds_dollars_and_bitcoin_for_you_b84","{0} holds dollars and bitcoin for you. The one you pick is what leaves; bitcoin lands at the other mint.","r"],
    ["g_back_to_you_whole_0_its_collaborators_id8","Back to you whole: {0}. Its collaborators’ shares are in it: pay them by hand, from the old orders page.","t"],
    ["g_the_payment_is_at_0_bringing_it_ct5","The payment is at {0}. Bringing it to {1} now costs more than the payer paid for: {2} sats would arrive, not {3}.","rrtt"],
    ["g_this_phone_takes_up_to_0_from_qyj","This phone takes up to {0} from one payer while it is offline, so it cannot take this until it connects.","r"],
    ["g_0_1_goes_back_on_the_card_bdv","{0} {1} goes back on the card once this phone reaches the mint, and the card’s next tap here puts it back.","tt"],
    ["g_0_the_rest_of_the_cards_change_4s0","{0}The rest of the card’s change goes on at your phone. Open the card there and tap FINISH THIS CHANGE.","t"],
    ["g_this_phone_does_not_have_the_keys_rwf","this phone does not have the keys of a keyset of {0} to check it by, and it cannot be kept for later ({1})","rt"],
    ["g_0_came_off_the_card_and_is_l9l","{0} came off the card and is in this phone. Tap the card to put it back on, or leave it in this phone.","t"],
    ["g_0_has_not_finished_this_payment_your_kuz","{0} has not finished this payment. Your money is held for it, not lost. CHECK AGAIN asks the mint now.","r"],
    ["g_0_the_rest_of_the_cards_change_ctl","{0}The rest of the card’s change goes on at your phone, the next time you add money to the card there.","t"],
    ["g_and_0_sats_a_card_paid_while_4b2","And {0} sats a card paid while this phone was offline cannot be spent until the mint has settled them.","t"],
    ["g_the_mint_refused_it_and_the_card_umo","The mint refused it, and the card had already signed for it. Tap the card again to put {0} back on it.","t"],
    ["g_they_said_no_and_your_ecash_has_7nj","They said no, and your ecash has been redeemed all the same: {0}. Its entry in your history says paid.","t"],
    ["g_you_are_holding_0_of_payments_that_vqp","You are holding {0} of payments that are not settled yet. Connect to settle them before you take more.","t"],
    ["g_0_says_this_invoice_was_never_paid_3sr","{0} says this invoice was never paid, and it has expired. Nothing left the payer. Make a new invoice.","r"],
    ["g_there_was_more_than_foxy_could_keep_e73","There was more than Foxy could keep. The rest is still at {0}, and a later restore can find it again.","r"],
    ["g_if_0_has_not_collected_it_in_exl","If {0} has not collected it in {1} days it comes back to you, here or wherever your words are restored.","rt"],
    ["g_0_does_not_say_it_honours_a_2gv","{0} does not say it honours a lock (NUT-11), so a contact cannot be paid from it. Nothing was sent.","r"],
    ["g_you_are_both_offline_so_this_phone_zt1","You are both offline, so this phone cannot give change. Send exactly {0}, or one of you get online.","t"],
    ["g_0_is_still_handing_over_money_you_3up","{0} is still handing over money you received. Foxy is waiting for its answer, and nothing is lost.","r"],
    ["g_that_token_holds_an_amount_0_does_78i","That token holds an amount {0} does not issue, so it was not accepted. Nothing was taken from you.","r"],
    ["g_the_fee_went_up_while_the_card_ed3","The fee went up while the card was read, so the card’s {0} sats do not cover it. Nothing was paid.","t"],
    ["g_the_money_is_in_this_phone_at_d2n","The money is in this phone, at {0}. The card is empty. Finish the transfer from the card’s screen.","t"],
    ["g_this_phone_last_saw_the_bitcoin_price_2bq","This phone last saw the Bitcoin price {0}. That is too old to work out what to take from the card.","t"],
    ["g_0_at_1_foxy_asked_for_them_h93","{0} at {1}. Foxy asked for them {2} times and the mint never answered{3}, so it stopped asking on its own.","trtt"],
    ["g_0_says_these_pieces_were_spent_by_0w8","{0} says these pieces were spent by another wallet with your words. This phone did not send them.","r"],
    ["g_if_this_phone_never_gets_back_online_qd6","If this phone never gets back online, the card’s owner can take the whole payment back after {0}.","t"],
    ["g_your_0_in_1_is_too_little_82j","Your {0} in {1} is too little to swap after the mint’s fee. It stays, and home shows it under your {2}.","ttt"],
    ["g_0_came_off_the_card_into_this_u0f","{0} came off the card into this phone, and could not be kept for this payment. Nothing was paid.","t"],
    ["g_0_is_still_swapping_pieces_of_your_bek","{0} is still swapping pieces of your money. Foxy is waiting for its answer, and nothing is lost.","r"],
    ["g_0_paid_you_without_blinding_the_key_ozu","{0} paid you without blinding the key. Taking it would let the mint link your payments together.","r"],
    ["g_checked_the_money_journal_from_0_to_7am","Checked the money journal from {0} to now: no fall in a balance that its records do not explain.","t"],
    ["g_do_not_pay_again_if_they_are_ake","Do not pay again. If they are sending it back, they will show you a code to scan. They said: {0}","t"],
    ["g_0_came_off_the_card_and_is_zt7","{0} came off the card and is in this phone. Put it back on the card, or leave it in this phone.","t"],
    ["g_0_doesnt_send_the_proof_a_card_abb","{0} doesn’t send the proof a card needs to check its money, so this card can’t be loaded there.","r"],
    ["g_0_sats_of_your_ecash_had_already_fto","{0} sats of your ecash had already been spent elsewhere, so they are no longer in your balance.","t"],
    ["g_0_went_to_the_mint_in_fees_x42","{0} went to the mint in fees for making small change, or for a payment that did not go through.","t"],
    ["g_the_fee_went_up_while_the_card_cju","The fee went up while the card was read, so the card’s {0} does not cover it. Nothing was paid.","t"],
    ["g_the_payment_is_at_0_and_has_bws","The payment is at {0} and has not reached {1} yet. {2} Foxy tries again when it can reach both mints.","rrt"],
    ["g_0_is_held_back_for_a_swap_2h5","{0} is held back for a swap the mint has not answered; it is not in the balance until it does.","t"],
    ["g_foxy_could_not_get_the_secrets_for_bwr","Foxy could not get the secrets for this from the phone ({0}), so nothing was sent to the mint.","t"],
    ["g_the_card_was_taken_away_too_soon_n5n","The card was taken away too soon. Nothing was paid, and {0} sats are waiting to go back on it.","t"],
    ["g_those_words_may_have_been_saved_but_vk6","Those words may have been saved, but nothing was restored. Restore them again to finish. ({0})","t"],
    ["g_to_take_0_off_the_card_for_uc0","To take {0} off the card for the swap. Then tap the card again to put on what the swap brings.","t"],
    ["g_your_balance_isnt_enough_to_cover_the_k1w","Your balance isn't enough to cover the payment and its fee: this needs {0} sats and you hold {1}.","tt"],
    ["g_0_only_this_phone_or_a_phone_6bv","{0}Only this phone, or a phone restored from its seed phrase, can change or remove the limit.","t"],
    ["g_0_says_this_ecash_was_already_used_0gi","{0} says this ecash was already used, and not by this phone. Ask the sender to send it again.","r"],
    ["g_0_uses_more_than_one_set_of_sqw","{0} uses more than one set of keys for the same currency, so it can give each wallet its own.","r"],
    ["g_a_payment_they_refused_was_redeemed_65u","A payment they refused was redeemed afterwards: {0}. Its entry in your history now says paid.","t"],
    ["g_they_could_not_bring_your_payment_to_kjr","They could not bring your payment to their own mint, and sent back {0} of the {1} sats you paid.","tt"],
    ["g_0_did_not_answer_this_phones_record_lgh","{0} did not answer. This phone’s record is all that is known until it does. Try again later.","r"],
    ["g_foxy_closed_in_the_middle_of_a_bum","Foxy closed in the middle of a step at {0}. ASK THE MINT brings back anything the mint made.","r"],
    ["g_the_card_paid_0_and_the_mint_sai","The card paid {0}, and the mint did not turn it into dollars.{1} It is in your bitcoin balance.","tt"],
    ["g_0_at_1_the_mint_refused_to_sxg","{0} at {1}. The mint refused to hand them over three times{2}, so Foxy stopped asking on its own.","trt"],
    ["g_0_at_1_the_mint_sent_invalid_nev","{0} at {1}. The mint sent invalid signatures for it, so Foxy will not collect it or ask again.","tr"],
    ["g_0_of_your_balance_is_currently_pending_p80","{0} of your balance is currently pending with the mint. Please wait a minute and try again.","t"],
    ["g_0_sent_signatures_that_do_not_match_p44","{0} sent signatures that do not match the keys it publishes. Nothing it sent back was kept.","r"],
    ["g_foxy_can_only_send_sats_as_ecash_o5l","Foxy can only send sats as ecash. Sending {0} ecash is not supported yet; nothing was sent.","t"],
    ["g_the_card_paid_0_and_the_mint_12v","The card paid {0}, and the mint did not turn it into bitcoin.{1} It is in your dollar balance.","tt"],
    ["g_the_card_was_taken_away_before_it_pqt","The card was taken away before it had signed for all of {0}. Tap it again to finish paying.","t"],
    ["g_the_payment_has_left_0_for_1_nqx","The payment has left {0} for {1}, and {2} has not handed it over yet. Foxy collects it by itself.","rrr"],
    ["g_this_phone_does_not_have_the_keys_obu","this phone does not have the keys of {0} to check it by, and it cannot be kept for later ({1})","rt"],
    ["g_this_phone_last_saw_the_bitcoin_price_dik","This phone last saw the Bitcoin price {0}. That is too old to work out what they asked for.","t"],
    ["g_you_have_0_cashier_codes_in_use_cpa","You have {0} cashier codes in use. END one you no longer need, or wait for one to run out {1}.","tt"],
    ["g_0_name_it_as_you_named_them_6mt","{0} Name it as you named them in your contacts, and what you send them comes from this ID.","t"],
    ["g_they_asked_for_dollars_and_must_agree_15v","They asked for dollars, and must agree to this phone’s Bitcoin price before continuing.{0}","t"],
    ["g_this_card_would_have_to_be_held_xqc","This card would have to be held for {0} seconds to pay this. Take it in parts of {1} or less.","tt"],
    ["g_this_cards_clock_is_0_ahead_of_iu5","This card’s clock is {0} ahead of this phone’s: it has been told a time that had not come.","t"],
    ["g_this_phone_received_this_0_at_1_s13","This phone received this: {0} at {1}. It is in Foxy’s older records, past what HISTORY shows.","tr"],
    ["g_this_receiver_is_offline_and_must_agree_wkp","This receiver is offline and must agree to the current Bitcoin price before continuing.{0}","t"],
    ["g_0_came_off_the_card_into_this_9hv","{0} came off the card into this phone. The card is not reset yet: tap it again to finish.","t"],
    ["g_the_wallet_is_on_0_not_on_y7w","The wallet is on {0}, not on {1}, the mint this move pays from. Nothing was sent. Try again.","rr"],
    ["g_this_payment_needs_0_with_the_mints_m2l","This payment needs {0} with the mint’s fees. Nothing was sent. Check the total, then pay.","t"],
    ["g_your_balance_isnt_enough_to_cover_the_mo5","Your balance isn't enough to cover the payment and its fee: this needs {0} and you hold {1}.","tt"],
    ["g_it_holds_0_1_is_waiting_for_67g","It holds {0}. {1} is waiting for your card. Add it now with the card’s PIN, then pay again.","tt"],
    ["g_that_ecashs_signatures_do_not_match_the_kx4","That ecash’s signatures do not match the keys {0} publishes, so none of it was imported.","r"],
    ["g_that_is_not_a_lightning_invoice_in_ux3","That is not a Lightning invoice. In {0}, copy the Lightning invoice, then paste it here.","r"],
    ["g_the_card_was_taken_away_too_soon_5gk","The card was taken away too soon. Nothing was paid, and {0} is waiting to go back on it.","t"],
    ["g_the_keys_of_0_could_not_be_a59","The keys of {0} could not be kept on this phone, so the till cannot take payments there.","r"],
    ["g_this_page_still_holds_the_seed_of_bbs","this page still holds the seed of an older Foxy, and the phone has not taken it yet: {0}","t"],
    ["g_to_put_0_of_change_on_the_25v","To put {0} of change on the card. Hold the card still for a few seconds when you tap it.","t"],
    ["g_that_token_is_from_0_and_this_sbw","That token is from {0} and this phone is offline, so it cannot switch mints to take it.","r"],
    ["g_they_can_only_be_paid_ecash_from_s1g","They can only be paid ecash from {0}, and you hold nothing there. Foxy is paying from {1}.","tt"],
    ["g_this_card_can_pay_0_at_once_y3r","This card can pay {0} at once. Its money is in more pieces than it signs for in one go.","t"],
    ["g_0_does_not_issue_dollars_reset_this_4h0","{0} does not issue dollars. RESET this card and set it up again to hold bitcoin there.","r"],
    ["g_0_only_this_phone_or_a_phone_f4q","{0}Only this phone, or a phone restored from its seed phrase, can change or remove it.","t"],
    ["g_another_0_sats_were_accepted_at_risk_c1s","Another {0} sats were accepted at risk and cannot be spent until this phone is online.","t"],
    ["g_foxy_found_0_at_1_that_it_3ou","Foxy found {0} at {1} that it can’t check yet. It’s kept apart and isn’t in your balance.{2}","trt"],
    ["g_the_mint_says_0_of_it_was_kr9","The mint says {0} of it was already spent. If this phone spent it, it comes back here.","t"],
    ["g_the_payment_is_yours_at_0_it_9lu","The payment is yours, at {0}. It could not be brought to {1} and could not be sent back. {2}","rrt"],
    ["g_the_seed_is_not_ready_yet_so_8zq","The seed is not ready yet, so {0} ecash cannot be taken safely. Try again in a moment.","t"],
    ["g_this_phone_paid_this_0_at_1_o7m","This phone paid this: {0} at {1}. It is in Foxy’s older records, past what HISTORY shows.","tr"],
    ["g_0_has_not_seen_this_deposit_confirmed_g4w","{0} has not seen this deposit confirmed yet. It counts once enough blocks confirm it.","r"],
    ["g_0_only_the_keeper_can_spend_it_9td","{0} Only the keeper can spend it, so it went to the keeper. It doesn’t pay this sale.","t"],
    ["g_those_words_were_saved_but_nothing_was_5ju","Those words were saved, but nothing was restored. Restore them again to finish. ({0})","t"],
    ["g_on_chain_this_mint_takes_0_sats_qj2","On chain this mint takes {0} sats or more. Anything less is swallowed, not returned.","t"],
    ["g_that_payment_would_be_0_worth_1_3g0","That payment would be {0}, worth {1} at this till’s bitcoin price. The request is for {2}.","ttt"],
    ["g_the_mint_says_0_of_it_is_fl9","The mint says {0} of it is being spent right now. Tap RESTORE LOST CARD again later.","t"],
    ["g_0_and_cannot_check_ecash_from_that_5r9","{0} and cannot check ecash from that keyset. Try again when either phone is online.","t"],
    ["g_0_is_still_making_a_payment_foxy_q8u","{0} is still making a payment. Foxy is waiting for its answer, and nothing is lost.","r"],
    ["g_0_so_it_can_only_take_ecash_fdz","{0}, so it can only take ecash locked to it. Try again when either phone is online.","t"],
    ["g_tamper_a_terminal_tried_0_times_to_hy2","TAMPER: a terminal tried {0} times to take more than this card’s limit. Press here.","t"],
    ["g_their_late_invoice_asks_0_sats_far_omd","their late invoice asks {0} sats, far from the {1} this phone makes of what they asked","tt"],
    ["g_0_more_than_you_asked_for_so_v48","{0} more than you asked for, so the card holds fewer pieces and is quicker to use.","t"],
    ["g_if_it_goes_through_the_money_is_twb","If it goes through, the money is in this phone at {0}. If not, it comes back here.","t"],
    ["g_it_is_at_0_a_mint_this_zmk","it is at {0}, a mint this phone does not use, which no request of this phone names","r"],
    ["g_it_is_paid_to_the_id_key_4ra","it is paid to the ID key itself, unblinded, at {0}, a mint this phone does not use","r"],
    ["g_that_token_holds_0_ecash_import_takes_l8j","That token holds {0} ecash. Import takes sats only; receive it as a token instead.","t"],
    ["g_this_phone_is_offline_the_card_pays_293","This phone is offline. The card pays {0} and gets {1} back once this phone is online.{2}","ttt"],
    ["g_this_phone_is_offline_the_card_pays_ebj","This phone is offline. The card pays {0} and gets {1} back once this phone is online.","tt"],
    ["g_0_it_signed_as_it_was_taken_kv3","{0} it signed as it was taken away never reached this phone, and cannot be spent.","t"],
    ["g_0_of_change_for_1_was_made_3z1","{0} of change for {1} was made and has not reached them. Show them its code to scan.{2}","ttt"],
    ["g_0_of_it_waits_so_that_a_6k1","{0} of it waits, so that a restore from your words still finds all of your money.","t"],
    ["g_that_tokens_signatures_do_not_match_the_sgm","That token’s signatures do not match the keys {0} publishes, so it was not taken.","r"],
    ["g_the_mint_did_not_make_this_swap_rdg","The mint did not make this swap. Nothing moved, and your {0} are where they were.","t"],
    ["g_this_phone_is_offline_and_has_no_2wi","This phone is offline and has no {0} pieces that make {1} exactly. Nothing was sent.","tt"],
    ["g_you_are_holding_0_of_payments_that_8sf","You are holding {0} of payments that are not settled yet. Connect to settle them.","t"],
    ["g_0_cannot_lock_a_payment_to_this_ep9","{0} cannot lock a payment to this phone, so the till cannot take payments there.","r"],
    ["g_0_cannot_lock_a_payment_to_this_o1p","{0} cannot lock a payment to this phone, so it cannot run a till with a cashier.","r"],
    ["g_that_is_0_drop_offs_for_this_w7p","That is {0} drop-offs for this card today. Try again tomorrow. Nothing was sent.","t"],
    ["g_the_card_paid_0_the_mint_has_xgu","The card paid {0}. The mint has not answered yet; the dollars land when it does.","t"],
    ["g_the_mint_did_not_make_the_swap_vu3","The mint did not make the swap. Nothing moved, and your {0} are where they were.","t"],
    ["g_this_phone_could_not_check_whether_that_0s3","This phone could not check whether that token is yours ({0}). Nothing was taken.","t"],
    ["g_to_give_up_0_of_change_hold_g7i","To give up {0} of change. Hold the card still for a few seconds when you tap it.","t"],
    ["g_you_are_both_offline_so_they_cannot_bdq","You are both offline, so they cannot give you the extra {0} back — they keep it.","t"],
    ["g_0_is_set_aside_while_1_answers_afa","{0} is set aside while {1} answers about an earlier step. CHECK AGAIN asks it now.","tr"],
    ["g_0_more_change_goes_on_at_the_eyc","{0} more change goes on at the card’s next tap with its PIN, on any Foxy phone.","t"],
    ["g_that_payment_is_0_worth_1_at_won","That payment is {0}, worth {1} at this till’s bitcoin price. The request was for {2}.","ttt"],
    ["g_it_cannot_be_taken_now_and_has_c64","it cannot be taken now and has no locktime far enough out to keep it for ({0})","t"],
    ["g_this_request_is_in_0_you_hold_u4g","This request is in {0}. You hold no {1} here, and paying it from {2} needs the mint.","ttt"],
    ["g_this_till_has_no_fresh_bitcoin_price_o4p","This till has no fresh bitcoin price, so it can’t count {0} toward a sale in {1}.","tt"],
    ["g_0_of_change_is_back_on_the_4re","{0} of change is back on the card, and {1} from a payment that was not finished.","tt"],
    ["g_0_told_this_wallet_to_use_keys_k7c","{0} told this wallet to use keys, or a fee, that it doesn’t give anyone else.","r"],
    ["g_money_left_0_and_is_on_its_rqv","Money left {0} and is on its way. Foxy will finish claiming it automatically.","r"],
    ["g_named_on_this_card_before_0_if_4xc","Named on this card before: {0}. If you paid them then, do not pay them again.","r"],
    ["g_the_0_of_this_change_will_be_q4z","The {0} of this change will be gone for good: nothing can put it on the card.","t"],
    ["g_this_ecash_is_0_at_1_a_x3d","This ecash is {0} at {1}, a mint this phone does not use. Ask {2} about this ecash?","trr"],
    ["g_this_phone_has_no_keys_for_it_j2r","this phone has no keys for it on file, and it could not be written down ({0})","t"],
    ["g_this_phone_holds_the_customers_change_until_v4d","This phone holds the customer’s change until it’s online. Connect it soon.{0}","t"],
    ["g_0_stays_at_1_until_you_add_zcg","{0} stays at {1} until you add it again. HISTORY still lists it with its mints.","tr"],
    ["g_0_would_not_issue_an_invoice_at_17p","{0} would not issue an invoice at all. Its lightning node is not answering: {1}","rt"],
    ["g_sales_the_old_shop_engine_still_holds_gu8","Sales the old shop engine still holds for {0} can be taken only by Build 26.","t"],
    ["g_0_is_in_this_phone_tap_the_lp2","{0} is in this phone. Tap the card to put it on, or leave it in this phone.{1}","tt"],
    ["g_0_it_is_kept_for_the_card_xwl","{0} It is kept for the card: nothing is lost, and it cannot be written yet.","t"],
    ["g_nothing_is_at_risk_it_spends_at_gf9","Nothing is at risk. It spends at {0}, or moves to your mint over Lightning.","r"],
    ["g_that_request_asks_for_0_ecash_foxy_29z","That request asks for {0} ecash. Foxy sends only sats and dollars as ecash.","t"],
    ["g_the_payment_could_not_be_brought_to_ohl","The payment could not be brought to {0}, so it was sent back to the payer. {1}","rt"],
    ["g_this_card_can_spend_0_in_this_qet","This card can spend {0} in this tap, and this payment needs more than that.","t"],
    ["g_no_connection_to_0_now_the_proof_vqm","No connection to {0} now. The proof is this phone’s record of the payment.","r"],
    ["g_the_ecash_ids_inbox_holds_0_payments_koq","the Ecash ID’s inbox holds {0} payments from other wallets waiting already","t"],
    ["g_this_card_can_spend_0_more_today_qvz","This card can spend {0} more today, and this payment needs more than that.","t"],
    ["g_it_did_not_reach_their_website_0_9d9","It did not reach their website ({0}). The token is kept; Foxy watches it.","t"],
    ["g_scan_with_foxy_money_they_take_is_d6u","Scan with Foxy. Money they take is locked to this phone and sent here.{0}","t"],
    ["g_that_token_is_from_0_ask_for_2q3","That token is from {0}. Ask for one from {1}, or for the invoice to be paid.","rr"],
    ["g_the_mint_did_not_answer_for_0_b5j","The mint did not answer for {0} of it. Tap RESTORE LOST CARD again later.","t"],
    ["g_what_arrived_is_too_little_to_put_mkc","What arrived is too little to put on a card. It is in this phone, at {0}.","r"],
    ["g_foxy_could_not_reach_0_where_this_rk7","Foxy could not reach {0}, where this card’s money is. Nothing was taken.","r"],
    ["g_foxy_is_not_back_on_0_yet_tik","Foxy is not back on {0} yet, so nothing was done. Try again in a moment.","r"],
    ["g_that_token_says_0_but_holds_another_42m","That token says {0} but holds another unit’s ecash, so it was not taken.","t"],
    ["g_that_token_says_0_but_holds_another_t6x","That token says {0} but holds another unit’s ecash, so it was not taken.{1}","tt"],
    ["g_0_is_the_only_mint_on_your_93q","{0} is the only mint on your list. Add another mint before removing it.","r"],
    ["g_that_token_has_more_pieces_than_0_80u","That token has more pieces than {0} takes at once, so it was not taken.{1}","rt"],
    ["g_they_are_online_so_the_extra_0_bk2","They are online, so the extra {0} comes straight back to you as change.","t"],
    ["g_this_mint_sent_a_key_that_0_seh","This mint sent a key that {0} (keyset {1}, amount {2}). Foxy will not use it.","ttt"],
    ["g_this_phone_has_no_keys_on_file_bew","This phone has no keys on file for {0}, so it cannot read that payment.","r"],
    ["g_with_the_fee_that_is_0_more_vaa","With the fee that is {0}, more than the card holds. Swap a little less.","t"],
    ["g_0_of_it_waits_the_mint_turned_7y5","{0} of it waits: the mint turned down pieces in it that it never made.","t"],
    ["g_0_says_this_ecash_is_being_spent_l6l","{0} says this ecash is being spent right now. Check again in a minute.","r"],
    ["g_0_tokens_of_1_you_sent_are_5xx","{0} tokens of {1} you sent are still unclaimed; they stay on their notes.","tt"],
    ["g_0_will_invoice_64_sats_but_not_4gn","{0} will invoice 64 sats but not {1}, so it is the amount, not the node: {2}","rtt"],
    ["g_foxy_could_not_get_back_to_0_xz3","Foxy could not get back to {0}. You are on {1} until the next connection.","rr"],
    ["g_that_token_is_in_a_unit_foxy_13u","That token is in a unit Foxy does not know ({0}), so it was not taken.","t"],
    ["g_the_seed_was_not_removed_from_this_fcn","The seed was not removed from this phone ({0}). Nothing was forgotten.","t"],
    ["g_0_and_has_no_key_on_file_27u","{0} and has no key on file for that request. Show them a new request.","t"],
    ["g_0_cannot_lock_a_payment_to_the_mcr","{0} cannot lock a payment to the keeper, so this till cannot take it.","r"],
    ["g_0_gave_an_invoice_for_1_sats_d0q","{0} gave an invoice for {1} sats, not the {2} asked for. Nothing was moved.","rtt"],
    ["g_0_holds_money_in_a_currency_foxy_pxm","{0} holds money in a currency Foxy cannot move. Spend it there first.","r"],
    ["g_0_made_its_invoice_for_1_sats_ywa","{0} made its invoice for {1} sats, not the {2} asked for. Nothing was paid.","rtt"],
    ["g_0_says_this_payment_went_through_its_kf6","{0} says this payment went through. Its proof shows whoever was paid.","r"],
    ["g_0_withdrawal_did_not_finish_tap_the_yo4","{0} withdrawal did not finish. Tap the card to finish the withdrawal.","t"],
    ["g_everything_at_0_moves_to_the_mint_tun","Everything at {0} moves to the mint you pick. Then {1} leaves your list.","rr"],
    ["g_it_is_yours_at_0_and_on_ycr","It is yours at {0} and on its way home. Foxy finishes it when it can.","t"],
    ["g_moving_0_sats_costs_up_to_1_mnx","Moving {0} sats costs up to {1} with the mint’s fees, and you hold {2} at {3}.","tttr"],
    ["g_that_is_more_than_one_tap_puts_uo7","That is more than one tap puts on the card. Send up to {0} at a time.","t"],
    ["g_the_keys_of_0_could_not_be_ga4","the keys of {0} could not be had, and it could not be written down ({1})","rt"],
    ["g_the_mint_would_not_accept_that_ecash_5rn","The mint would not accept that ecash, so none of it was imported: {0}","t"],
    ["g_the_swap_into_0_is_still_going_gxp","The swap into {0} is still going through. Foxy finishes it by itself.","t"],
    ["g_this_phone_could_not_write_the_payment_ro0","This phone could not write the payment down, so nothing was sent. {0}","t"],
    ["g_this_till_has_no_keys_on_file_h0x","This till has no keys on file for {0}, so it cannot check that ecash.","r"],
    ["g_0_sent_for_pickup_it_goes_on_k42","{0} sent for pickup. It goes on at the card’s next tap with its PIN.","t"],
    ["g_0_will_invoice_1_sats_but_not_cn2","{0} will invoice {1} sats but not {2}, so it is the amount, not the node: {3}","rttt"],
    ["g_a_card_payment_of_0_is_not_2un","A card payment of {0} is not settled yet: the mint is not answering.{1}","tt"],
    ["g_not_enough_0_with_the_mints_fee_nir","Not enough {0}: with the mint’s fee this swap needs {1}, and you hold {2}.{3}","tttt"],
    ["g_tap_your_card_then_tap_it_again_jwo","Tap your card, then tap it again when asked. Its money moves to {0}.","r"],
    ["g_the_card_can_spend_0_in_a_y1b","The card can spend {0} in a day, and this payment is more than that.","t"],
    ["g_their_website_sent_the_payment_elsewhere_0_oxt","Their website sent the payment elsewhere ({0}), so it was not taken.","t"],
    ["g_this_card_is_owed_0_from_an_4pa","This card is owed {0} from an earlier payment. Hold it to the phone.","t"],
    ["g_0_does_not_issue_1_ecash_now_7ax","{0} does not issue {1} ecash now, so this card cannot be loaded there.","rt"],
    ["g_0_listed_two_fee_choices_under_the_am9","{0} listed two fee choices under the same number. Nothing was paid.","r"],
    ["g_be_online_before_0_after_that_the_50f","Be online before {0}: after that the card’s owner can take it back.","t"],
    ["g_clearing_history_would_free_only_0_most_l9l","Clearing history would free only {0}. Most of the room is held by {1}.","tt"],
    ["g_foxy_pays_your_0_account_by_its_3sl","Foxy pays your {0} account by its username. {1} turns it into dollars.","rr"],
    ["g_it_did_not_reach_their_website_0_edw","It did not reach their website ({0}). Show them this token instead.","t"],
    ["g_that_ecash_is_in_0_and_the_vs4","That ecash is in {0} and the request was for {1}, so it was not taken.{2}","ttt"],
    ["g_0_more_change_goes_on_at_the_m23","{0} more change goes on at the card’s next tap here, with its PIN.","t"],
    ["g_0_the_card_signed_as_it_was_cxs","{0} the card signed as it was taken away never reached this phone.","t"],
    ["g_an_ecash_token_you_made_for_0_877","An ecash token you made for {0} sats may not have been claimed yet","t"],
    ["g_foxy_brought_in_what_the_previous_version_kdb","Foxy brought in what the previous version left on this phone: {0}.{1}","tt"],
    ["g_you_handed_this_card_over_on_0_wy9","You handed this card over on {0}. It belongs to another phone now.","t"],
    ["g_your_0_sats_came_back_locked_to_jkh","Your {0} sats came back, locked to this phone. Nothing is at risk.","t"],
    ["g_0_does_not_issue_bitcoin_ecash_so_0yj","{0} does not issue bitcoin ecash, so a bill cannot be split here.","r"],
    ["g_0_does_not_issue_dollars_now_so_1sf","{0} does not issue dollars now, so this card cannot be used here.","r"],
    ["g_0_does_not_issue_dollars_so_a_cq2","{0} does not issue dollars, so a card here can hold bitcoin only.","r"],
    ["g_0_is_not_answering_yet_so_this_f6a","{0} is not answering yet, so this has to wait. Foxy keeps trying.","r"],
    ["g_0_was_paid_to_your_invoice_at_0x7","{0} was paid to your invoice at {1}. The mint is holding it for you.","tr"],
    ["g_a_token_of_0_you_sent_is_3g9","A token of {0} you sent is still unclaimed; it stays on its note.","t"],
    ["g_bringing_0_sats_here_from_1_costs_9st","Bringing {0} sats here from {1} costs {2} on top, and they hold {3} there.","tttt"],
    ["g_lets_you_send_money_to_0_card_t4x","Lets you send money to {0} card. Give it a name to find it again.","r"],
    ["g_moving_this_card_to_0_is_not_icu","Moving this card to {0} is not finished. Press here, then tap it.","r"],
    ["g_that_money_is_at_0_switch_this_97l","That money is at {0}. Switch this phone to it, then tap the card.","r"],
    ["g_that_token_is_worth_nothing_after_0_vse","That token is worth nothing after {0}’s fee, so it was not taken.{1}","rt"],
    ["g_the_card_paid_0_foxy_is_confirming_hw9","The card paid {0}. Foxy is confirming the payment with your mint.","t"],
    ["g_they_hold_no_0_here_and_paying_fs9","They hold no {0} here, and paying from {1} needs both of you online.","tt"],
    ["g_this_card_holds_nothing_and_is_set_vms","This card holds nothing, and is set up at {0}. This phone is at {1}.","tt"],
    ["g_this_phone_is_offline_and_its_0_c74","This phone is offline and its {0} cannot make {1}. Nothing was sent.","tt"],
    ["g_0_made_its_invoice_for_1_not_zmp","{0} made its invoice for {1}, not the {2} asked for. Nothing was paid.","rtt"],
    ["g_0_says_all_1_pieces_of_this_9b4","{0} says all {1} pieces of this payment are spent: they were taken.","rt"],
    ["g_added_0_to_this_card_its_the_g7e","Added {0} to this card. It’s the card’s money, not this phone’s.","t"],
    ["g_checked_the_first_0_pieces_of_1_akz","Checked the first {0} pieces of {1}. The rest were not asked about.","tt"],
    ["g_foxy_could_not_swap_the_0_into_6rp","Foxy could not swap the {0} into {1} just now. It stays as dollars.","tt"],
    ["g_foxy_could_not_swap_the_0_into_83i","Foxy could not swap the {0} into {1} just now. It stays as bitcoin.","tt"],
    ["g_it_did_not_reach_them_0_the_0iu","It did not reach them ({0}). The token is kept; Foxy watches it.","t"],
    ["g_the_ecash_ids_inbox_holds_0_paid_sir","the Ecash ID’s inbox holds {0} paid to the ID key itself already","t"],
    ["g_0_does_not_send_on_chain_move_10d","{0} does not send on chain. Move your sats to a mint that does.","r"],
    ["g_0_kept_by_the_card_itself_no_f5s","{0}Kept by the card itself. No phone or terminal can change it.","t"],
    ["g_0_stays_on_this_phone_open_the_5p5","{0} stays on this phone. Open the card it was for to put it on.","t"],
    ["g_0_there_is_no_room_for_the_vd7","{0}There is no room for the rest. Take some money off it first.","t"],
    ["g_the_card_has_0_left_in_this_vwp","The card has {0} left in this tap. Tap it again in ten seconds.","t"],
    ["g_they_say_they_are_online_and_will_7pw","They say they are online and will send the extra {0} sats back.","t"],
    ["g_0_did_not_answer_so_the_till_fbv","{0} did not answer, so the till cannot take payments there. ({1})","rt"],
    ["g_0_of_change_goes_back_to_the_fok","{0} of change goes back to the card once this phone is online.","t"],
    ["g_0_s_price_is_over_2_from_06u","{0}’s price is over 2% from the market. Try again in a minute.","r"],
    ["g_0_sats_have_no_record_of_their_pov","{0} sats have no record of their mint, so they stay set aside.","t"],
    ["g_0_says_1_of_2_pieces_are_3aw","{0} says {1} of {2} pieces are not spent: nobody has taken them yet.","rtt"],
    ["g_change_the_fee_hands_back_stays_at_s3q","Change the fee hands back stays at {0} until you add it again.","r"],
    ["g_every_cent_of_your_0_is_accounted_uda","Every cent of your {0} is accounted for by the payments above.","t"],
    ["g_it_is_not_locked_to_the_key_iyb","it is not locked to the key this phone works out from it ({0})","t"],
    ["g_this_cards_money_is_in_0_so_nw9","This card’s money is in {0}, so it pays in {1}. Nothing was paid.","tt"],
    ["g_0_has_no_invoice_with_this_id_11r","{0} has no invoice with this ID. It may be from another mint.","r"],
    ["g_0_says_this_ecash_was_taken_whoever_0dw","{0} says this ecash was taken. Whoever holds it now was paid.","r"],
    ["g_0_what_the_mint_says_is_already_m1z","{0}What the mint says is already spent is cleared off it too.","t"],
    ["g_every_sat_of_your_0_is_accounted_dn6","Every sat of your {0} is accounted for by the payments above.","t"],
    ["g_foxy_had_moved_to_another_mint_so_1vm","Foxy had moved to another mint, so nothing was sent from {0}.","r"],
    ["g_no_connection_this_phones_own_records_found_cyi","No connection: this phone’s own records found {0} to look at.","t"],
    ["g_the_payer_holds_no_0_here_and_1lf","The payer holds no {0} here, and paying from {1} needs the mint.","tt"],
    ["g_the_phone_derives_secrets_only_for_00_25i","the phone derives secrets only for 00 and 01 keysets, not {0}","t"],
    ["g_this_answer_could_not_be_made_safely_rfh","This answer could not be made safely ({0}). Nothing was sent.","t"],
    ["g_this_answer_could_not_be_sent_safely_3z4","This answer could not be sent safely ({0}). Nothing was sent.","t"],
    ["g_your_0_came_back_locked_to_this_adk","Your {0} came back, locked to this phone. Nothing is at risk.","t"],
    ["g_0_at_1_was_set_aside_because_rx8","{0} at {1} was set aside because the mint refused those pieces.","tr"],
    ["g_0_it_signed_as_it_was_taken_g7g","{0} it signed as it was taken away never reached this phone.","t"],
    ["g_0_the_invoice_is_asked_about_again_ul8","{0} The invoice is asked about again on the next connection.","t"],
    ["g_foxy_has_no_secret_from_the_phone_bzi","Foxy has no secret from the phone for counter {0} on keyset {1}","tt"],
    ["g_you_chose_0_so_foxy_is_swapping_gak","You chose {0}, so Foxy is swapping the {1} you were paid into {2}.","ttt"],
    ["g_your_0_are_in_your_wallet_nothing_amx","Your {0} are in your wallet. Nothing is at risk. They said: {1}","tt"],
    ["g_0_of_the_mints_fee_was_not_id7","{0} of the mint’s fee was not used and is back on the card.","t"],
    ["g_0_sent_a_quote_for_a_different_6oy","{0} sent a quote for a different address. Nothing was paid.","r"],
    ["g_foxy_is_not_using_tor_now_so_vlp","Foxy is not using Tor now, so {0} will see your IP address.","r"],
    ["g_making_0_for_this_card_tap_the_1eu","Making {0} for this card. Tap the card once more to finish.","t"],
    ["g_that_address_asked_for_0_sats_instead_4a7","That address asked for {0} sats instead of {1}. Not paying it.","tt"],
    ["g_the_card_holds_0_and_1_of_vfc","The card holds {0}, and {1} of this payment were still to pay.","tt"],
    ["g_the_counter_for_keyset_0_is_too_20r","the counter for keyset {0} is too far behind {1} to move there","tt"],
    ["g_the_phone_derives_no_secrets_for_counters_au1","the phone derives no secrets for counters {0} + {1} on keyset {2}","ttt"],
    ["g_this_card_still_holds_money_at_0_fgj","This card still holds money at {0}. Take that off it first.","r"],
    ["g_your_0_is_in_your_wallet_nothing_9p5","Your {0} is in your wallet. Nothing is at risk. They said: {1}","tt"],
    ["g_0_issues_only_bitcoin_so_there_is_48b","{0} issues only bitcoin, so there is nothing to swap with.","r"],
    ["g_0_sats_will_be_yours_at_1_6oy","{0} sats will be yours at {1}. Tap again once they are there.","tt"],
    ["g_a_payment_is_still_being_delivered_0_ce1","A payment is still being delivered{0}. Wait for it to end.","t"],
    ["g_foxy_kept_0_ecash_out_of_the_exe","Foxy kept {0} ecash out of the {1} balance; nothing was lost.","tt"],
    ["g_it_did_not_reach_them_0_show_lu5","It did not reach them ({0}). Show them this token instead.","t"],
    ["g_more_than_your_balance_short_by_0_0u4","More than your balance — short by {0} with the mint’s fees","te"],
    ["g_that_request_asks_for_0_which_foxy_iy4","That request asks for {0}, which Foxy cannot pay over tap.","t"],
    ["g_the_card_holds_0_and_1_of_x88","The card holds {0}, and {1} of this payment was still to pay.","tt"],
    ["g_the_money_is_in_this_phone_at_5z6","The money is in this phone, at {0}. The card is as it was.","t"],
    ["g_the_smallest_you_can_make_is_0_4e0","The smallest you can make is {0} sats for a {1}-sat payment. {2}","ttt"],
    ["g_they_say_they_are_online_and_will_c9z","They say they are online and will send the extra {0} back.","t"],
    ["g_this_card_must_be_renewed_by_0_jh9","This card must be renewed by {0}. Press here, then tap it.","t"],
    ["g_this_phone_last_saw_the_bitcoin_price_bq1","This phone last saw the Bitcoin price {0}. That is too old","t"],
    ["g_those_words_were_not_saved_so_nothing_dik","Those words were not saved, so nothing was restored. ({0})","t"],
    ["g_0_wasnt_picked_up_take_it_back_vr0","{0} wasn’t picked up. Take it back from RESTORE LOST CARD","t"],
    ["g_make_an_account_with_0_then_come_2i2","Make an account with {0}, then come back to BANK ACCOUNT.","r"],
    ["g_that_on_chain_payment_did_not_go_ejb","That on-chain payment did not go. Your {0} sats are back.","t"],
    ["g_the_mint_says_0_of_it_was_bgt","The mint says {0} of it was spent, and not by this phone.","t"],
    ["g_those_pieces_are_not_all_0_ecash_yzw","Those pieces are not all {0} ecash, so no token was made.","t"],
    ["g_0_of_the_mints_fee_was_not_8gp","{0} of the mint’s fee was not used. It is in this phone.","t"],
    ["g_0_s_price_is_over_2_off_acj","{0}’s price is over 2% off, so this is the market price.","r"],
    ["g_0_they_stay_on_this_phone_to_ajn","{0}. They stay on this phone, to hand over or take back.","t"],
    ["g_0_worth_1_at_this_tills_bitcoin_3lh","{0}, worth {1} at this till’s bitcoin price. This sale asks","tt"],
    ["g_its_pieces_do_not_name_a_keyset_x0m","its pieces do not name a keyset of {0}’s by its whole id","r"],
    ["g_the_card_was_taken_away_too_soon_iz7","The card was taken away too soon. Nothing was taken. {0}","t"],
    ["g_the_phone_reserves_0_to_1000_counters_pk3","the phone reserves 0 to 1000 counters at a time, not {0}","t"],
    ["g_the_shares_add_up_to_0_of_nsp","The shares add up to {0}% of 100%. Tap one to change it.","t"],
    ["g_0_it_stays_on_this_phone_to_v0r","{0}. It stays on this phone, to hand over or take back.","t"],
    ["g_0_quoted_1_sats_not_the_2_r1x","{0} quoted {1} sats, not the {2} asked for. Nothing was paid.","rtt"],
    ["g_foxy_is_still_connecting_to_0_try_ezi","Foxy is still connecting to {0}. Try again in a moment.","r"],
    ["g_it_is_not_received_until_it_is_ea0","It is not received until it is at {0}. Nothing is lost.","r"],
    ["g_it_was_paid_to_0_and_is_sud","It was paid to {0} and is still being collected there: {1}","rt"],
    ["g_loads_on_your_cards_kept_to_take_496","Loads on your cards, kept to take a lost card back: {0}","t"],
    ["g_nothing_was_waiting_for_this_card_0_5hb","Nothing was waiting for this card. {0} is waiting for {1}.","tr"],
    ["g_the_card_was_taken_away_too_soon_vhi","The card was taken away too soon. Nothing was paid. {0}","t"],
    ["g_the_shares_have_to_add_up_to_sx5","The shares have to add up to 100%. They add up to {0}%.","t"],
    ["g_0_are_on_the_card_more_is_q59","{0} are on the card. More is waiting for its next tap.","t"],
    ["g_0_gave_this_wallet_keys_it_doesnt_pth","{0} gave this wallet keys it doesn’t show anyone else.","r"],
    ["g_0_is_ready_for_the_card_it_s79","{0} is ready for the card. It goes on at the next tap.","t"],
    ["g_foxy_beta_reports_waiting_0_as_they_f7o","Foxy beta reports waiting, {0}, as they would be sent.","t"],
    ["g_nobody_has_taken_this_ecash_yet_0_7aw","Nobody has taken this ecash yet: {0} at {1}. Take it now.","tr"],
    ["g_the_card_can_still_spend_0_today_p0e","The card can still spend {0} today. Its day turns at {1}.","tt"],
    ["g_this_card_is_at_0_other_mints_3i4","This card is at {0}. Other mints cost a Lightning fee.","r"],
    ["g_up_to_0_ecash_ids_each_with_ild","Up to {0} Ecash IDs, each with its share of every tip.","t"],
    ["g_you_have_this_ecash_id_as_0_b96","You have this Ecash ID as {0}. A new name replaces it.","t"],
    ["g_0_ecash_tokens_you_sent_that_nobody_i60","{0} ecash tokens you sent that nobody has claimed yet","t"],
    ["g_0_is_on_the_card_more_is_mqf","{0} is on the card. More is waiting for its next tap.","t"],
    ["g_0_stays_on_this_phone_deposit_puts_9oq","{0} stays on this phone. DEPOSIT puts it on the card.","t"],
    ["g_0_the_payers_phone_sent_nothing_to_7vf","{0}The payer’s phone sent nothing to send it back to.","t"],
    ["g_each_share_is_a_whole_percentage_from_4po","Each share is a whole percentage from 1 to 100 ({0}).","r"],
    ["g_foxy_diagnostics_waiting_0_as_they_would_whf","Foxy diagnostics waiting, {0}, as they would be sent.","t"],
    ["g_the_0_they_refused_came_back_locked_0vj","The {0} they refused came back, locked to this phone.","t"],
    ["g_the_phone_answered_0_about_the_words_1cn","the phone answered {0} about the words this page held","t"],
    ["g_the_phone_moved_to_0_while_1_y5p","The phone moved to {0} while {1} was being connected to.","rr"],
    ["g_0_it_goes_on_at_the_cards_k7h","{0}. It goes on at the card’s next tap with its PIN.","t"],
    ["g_0_please_scan_the_qr_code_on_ftv","{0}Please scan the QR code on the receiver’s screen.","t"],
    ["g_0_was_chosen_for_you_your_1_jkr","{0} was chosen for you: your {1} cannot cover this one.","tt"],
    ["g_that_payment_would_be_0_sats_the_zt7","That payment would be {0} sats; the request is for {1}.","tt"],
    ["g_this_card_holds_0_so_it_is_bpg","This card holds {0}, so it is paid with the {1} wallet.","tt"],
    ["g_what_came_is_too_small_to_send_an7","What came is too small to send back after {0}’s fee.","r"],
    ["g_you_paid_this_0_their_phone_has_oeu","You paid this {0}. Their phone has not shown it yet.","t"],
    ["g_0_card_found_1_s_after_the_jr7","{0}: card found {1} s after the sheet, in the field {2} s","ttt"],
    ["g_money_written_off_when_you_replaced_your_xhf","Money written off when you replaced your words: {0}","t"],
    ["g_the_money_for_this_card_has_not_xzl","The money for this card has not arrived at {0} yet.","r"],
    ["g_they_sent_back_0_of_the_1_97k","They sent back {0} of the {1} of change you were owed.","tt"],
    ["g_warning_this_is_based_on_the_price_xil","WARNING: This is based on the price of Bitcoin {0}.","t"],
    ["g_0_1_goes_back_on_the_card_rhy","{0} {1} goes back on the card: tap it to put it back.","tt"],
    ["g_0_failed_a_moment_ago_and_is_oyb","{0} failed a moment ago and is not asked again yet","r"],
    ["g_0_is_back_on_the_card_the_m42","{0} is back on the card. The payment was not made.{1}","tt"],
    ["g_0_only_what_came_to_this_ecash_gh7","{0}Only what came to this Ecash ID is listed here.","t"],
    ["g_at_this_phones_bitcoin_price_seen_0_ouh","At this phone’s Bitcoin price, seen {0}, that is {1}.","tt"],
    ["g_foxy_could_not_save_the_pin_so_y6j","Foxy could not save the PIN, so no PIN is set. {0}","t"],
    ["g_its_money_is_at_0_waiting_to_zzj","Its money is at {0}, waiting to go onto this card.","r"],
    ["g_its_money_is_good_until_0_renew_084","Its money is good until {0}. Renew it for {1} days: {2}.","ttt"],
    ["g_only_the_history_shown_changes_foxy_stays_h66","Only the history shown changes. Foxy stays at {0}.","r"],
    ["g_that_ecash_is_from_0_this_till_lxf","That ecash is from {0}; this till takes ecash at {1}.","rr"],
    ["g_that_payment_would_be_in_0_the_44j","That payment would be in {0}; the request is for {1}.","tt"],
    ["g_the_0_they_did_not_take_are_u9c","The {0} they did not take are back in your wallet.","t"],
    ["g_the_cards_mint_could_not_say_what_w4a","The card’s mint could not say what this costs: {0}","t"],
    ["g_the_money_goes_back_to_the_cards_m8n","The money goes back to the card’s owner after {0}.","t"],
    ["g_their_late_invoice_asks_0_sats_not_e32","their late invoice asks {0} sats, not the {1} offered","tt"],
    ["g_0_1_in_all_bring_it_home_438","{0}, {1} in all: BRING IT HOME brings them together.","tt"],
    ["g_0_enter_the_words_on_the_phone_l5j","{0} Enter the words on the phone to restore them.","t"],
    ["g_0_has_no_dollars_so_the_money_not","{0} has no dollars, so the money becomes bitcoin.","r"],
    ["g_0_tap_the_card_again_to_receive_zgy","{0}Tap the card again to receive its {1} of change. {2}","ttt"],
    ["g_0_wasnt_picked_up_it_comes_back_zrp","{0} wasn’t picked up. It comes back to you after {1}","tt"],
    ["g_oldest_money_journal_entries_left_out_to_so5","Oldest money journal entries left out to fit: {0}","t"],
    ["g_the_0_they_did_not_take_is_bmu","The {0} they did not take is back in your wallet.","t"],
    ["g_the_card_holds_0_and_this_needs_oc4","The card holds {0}, and this needs {1} with its fee.","tt"],
    ["g_the_keys_of_a_keyset_of_0_pst","the keys of a keyset of {0} it is in did not come","r"],
    ["g_the_smallest_you_can_make_is_0_krg","The smallest you can make is {0} for a {1} payment. {2}","ttt"],
    ["g_this_card_is_at_0_pick_the_lm5","This card is at {0}. Pick the mint to move it to.","r"],
    ["g_to_put_0_waiting_for_this_card_zkf","To put {0} waiting for this card on it, then pay.","t"],
    ["g_your_price_is_0_a_bitcoin_which_b82","Your price is $ {0} a bitcoin, which makes it ₿ {1}.","tt"],
    ["g_0_and_its_outputs_could_not_be_u3f","{0} (and its outputs could not be asked about: {1})","tt"],
    ["g_0_invoices_that_can_still_be_paid_8si","{0} invoices that can still be paid or collected","t"],
    ["g_its_money_is_good_until_0_renew_sew","Its money is good until {0}. Renew it for {1} days.","tt"],
    ["g_tap_it_again_to_put_back_the_0v1","Tap it again to put back the {0} it signed for. {1}","tt"],
    ["g_that_cards_money_is_at_0_switch_stw","That card’s money is at {0}. Switch to it first.","r"],
    ["g_that_token_is_for_0_sats_this_gu6","That token is for {0} sats; this share is {1} sats.","tt"],
    ["g_the_answer_for_index_0_was_not_zjd","the answer for index {0} was not that lock’s key","t"],
    ["g_the_keys_of_0_could_not_be_qae","The keys of {0} could not be kept on this phone.","r"],
    ["g_the_price_fell_the_same_sats_are_9lu","The price fell: the same sats are worth {0} less","t"],
    ["g_the_words_stay_on_the_phone_0_iqk","the words stay on the phone ({0} is never asked)","t"],
    ["g_they_priced_0_at_1_a_bitcoin_lju","They priced {0} at $ {1} a bitcoin, so they ask ₿ {2}.","ttt"],
    ["g_this_card_holds_0_so_it_is_d1y","This card holds {0}, so it is loaded from your {1}.","tt"],
    ["g_this_payment_is_in_your_balance_it_8ks","This payment is in your balance. It arrived {0}.","t"],
    ["g_this_phone_is_not_at_0_now_4ar","This phone is not at {0} now. Nothing was taken.","r"],
    ["g_to_pay_0_the_cards_owner_types_2ei","To pay {0}. The card’s owner types its PIN here.{1}","tr"],
    ["g_your_0_at_1_cannot_cover_the_5cx","Your {0} at {1} cannot cover the swap with its fee.","tr"],
    ["g_0_arrived_at_your_address_and_is_6ff","{0} arrived at your address and is waiting at {1}.","tr"],
    ["g_0_more_can_be_taken_back_from_y6r","{0} more can be taken back from the card later.","t"],
    ["g_0_says_1_of_2_pieces_are_k8c","{0} says {1} of {2} pieces are being spent right now.","rtt"],
    ["g_0_the_card_is_set_up_with_xkd","{0} The card is set up, with nothing on it yet.","t"],
    ["g_it_goes_to_0_as_soon_as_fsr","It goes to {0} as soon as a relay will take it.","r"],
    ["g_since_this_phone_last_looked_0_1_0oy","Since this phone last looked: {0}, {1} signed for{2}.","ttt"],
    ["g_that_ecash_is_in_0_not_1_5sz","That ecash is in {0}, not {1}, so it was not kept.","tt"],
    ["g_that_lnurl_points_at_an_insecure_address_oxq","That LNURL points at an insecure address ({0}).","r"],
    ["g_that_payment_would_be_0_the_request_rza","That payment would be {0}; the request is for {1}.","tt"],
    ["g_this_cards_money_is_at_0_this_i83","This card’s money is at {0}. This phone is at {1}.","rr"],
    ["g_this_till_cannot_give_change_send_exactly_ddh","This till cannot give change. Send exactly {0}.","t"],
    ["g_tor_0_was_up_tunnel_yes_orbot_pi7","tor {0} (was up), tunnel yes, orbot {1} (key held){2}","ttt"],
    ["g_0_does_not_pay_invoices_that_name_f6h","{0} does not pay invoices that name no amount.","r"],
    ["g_it_could_not_be_sent_back_0_8do","It could not be sent back{0}. It is yours at {1}.","tt"],
    ["g_it_is_larger_than_any_payment_0_u04","it is larger than any payment ({0} characters)","t"],
    ["g_it_is_less_than_the_smallest_amount_2bt","It is less than the smallest amount {0} takes.","r"],
    ["g_one_for_each_mint_and_currency_fee_dbj","One for each mint and currency. Fee about {0}.","t"],
    ["g_the_card_makes_no_change_in_this_fwb","the card makes no change in this payment ({0})","t"],
    ["g_the_same_ecash_id_is_in_the_hlw","The same Ecash ID is in the group twice ({0}).","r"],
    ["g_this_phone_takes_that_payment_at_0_6fh","This phone takes that payment at {0}, not at {1}.","rr"],
    ["g_tor_0_was_up_tunnel_no_orbot_ue5","tor {0} (was up), tunnel no, orbot {1} (key held){2}","ttt"],
    ["g_0_less_than_asked_their_rate_differs_qsc","{0} less than asked: their rate differs from {1}","tt"],
    ["g_0_more_than_asked_their_rate_differs_zko","{0} more than asked: their rate differs from {1}","tt"],
    ["g_0_sats_are_yours_again_they_were_ejn","{0} sats are yours again. They were not paid.","t"],
    ["g_counter_0_for_keyset_1_was_already_f20","Counter {0} for keyset {1} was already issued ({2})","ttt"],
    ["g_go_ahead_pays_0_which_is_1_038","GO AHEAD pays ₿ {0}, which is {1} at your price.","tt"],
    ["g_the_mint_refused_it_0_is_back_dhh","The mint refused it. {0} is back on the card.","t"],
    ["g_their_website_did_not_take_the_payment_oge","Their website did not take the payment ({0}).","t"],
    ["g_this_phone_is_not_at_0_where_84e","This phone is not at {0}, where the money is.","r"],
    ["g_you_are_receiving_0_less_in_terms_8cb","You are receiving {0}% less in terms of sats.","t"],
    ["g_you_are_receiving_0_more_in_terms_caf","You are receiving {0}% more in terms of sats.","t"],
    ["g_0_is_not_answering_yet_foxy_keeps_egi","{0} is not answering yet. Foxy keeps trying.","r"],
    ["g_foxy_could_not_find_out_what_this_dq1","Foxy could not find out what this costs: {0}","t"],
    ["g_the_0_on_it_comes_off_to_0ju","The {0} on it comes off to this phone first.","t"],
    ["g_the_phones_answer_to_0_was_not_egh","the phone’s answer to {0} was not understood","t"],
    ["g_their_wallet_did_not_take_the_payment_5o8","Their wallet did not take the payment ({0}).","t"],
    ["g_this_phone_has_no_exact_change_for_ars","This phone has no exact change for {0} sats.","t"],
    ["g_your_money_journal_from_0_to_1_wi2","Your money journal from {0} to {1} (no balance)","tt"],
    ["g_0_to_work_out_what_to_take_d4l","{0} to work out what to take from the card.","t"],
    ["g_a_till_takes_payments_at_0_mints_lhb","A till takes payments at {0} mints at most.","r"],
    ["g_all_of_it_moves_then_0_leaves_4rb","All of it moves, then {0} leaves your list.","r"],
    ["g_could_not_reach_0_to_check_it_998","Could not reach {0} to check it. Try again.","r"],
    ["g_foxy_forgets_it_0_days_after_it_5g8","Foxy forgets it {0} days after it is saved.","t"],
    ["g_foxy_is_on_0_move_to_another_gog","Foxy is on {0}. Move to another mint first.","r"],
    ["g_foxy_took_back_0_sats_they_had_e79","Foxy took back {0} sats they had not spent.","t"],
    ["g_it_is_in_this_phone_at_0_ql7","It is in this phone at {0}, not moved to {1}: {2}","rrt"],
    ["g_no_bitcoin_price_yet_amounts_stay_in_m4b","No bitcoin price yet — amounts stay in {0}.","t"],
    ["g_nothing_was_sent_your_sats_are_at_o47","Nothing was sent. Your sats are at {0} now.","t"],
    ["g_that_backup_is_from_a_different_mint_bco","That backup is from a different mint ({0}).","r"],
    ["g_that_ecash_is_at_0_and_this_jx5","That ecash is at {0}, and this card is at {1}.","rr"],
    ["g_that_money_is_in_0_and_this_3l4","That money is in {0}, and this card holds {1}.","tt"],
    ["g_the_0_on_it_come_off_to_83j","The {0} on it come off to this phone first.","t"],
    ["g_the_way_home_from_0_could_not_2np","The way home from {0} could not be quoted: {1}","rt"],
    ["g_this_mint_sends_at_least_0_sats_l8m","This mint sends at least {0} sats on chain.","t"],
    ["g_your_ecash_arrives_after_0_confirmations_ldx","Your ecash arrives after {0} confirmations.","t"],
    ["g_0_could_not_say_what_this_invoice_aka","{0} could not say what this invoice costs.","r"],
    ["g_0_did_not_say_what_became_of_6zq","{0} did not say what became of every piece","r"],
    ["g_a_counter_moves_to_a_whole_number_1v6","a counter moves to a whole number, not {0}","t"],
    ["g_that_payment_is_0_the_request_was_ifz","That payment is {0}; the request was for {1}.","tt"],
    ["g_that_token_is_from_a_different_mint_rrx","That token is from a different mint ({0}).","r"],
    ["g_the_fees_are_now_0_more_than_vii","The fees are now {0}, more than was shown.","t"],
    ["g_the_shares_add_up_to_0_make_bi5","The shares add up to {0}%. Make them 100%.","t"],
    ["g_their_wallet_did_not_take_the_payment_igl","Their wallet did not take the payment: {0}","t"],
    ["g_this_mint_sends_at_most_0_sats_2t0","This mint sends at most {0} sats on chain.","t"],
    ["g_you_are_paying_0_less_in_terms_kgf","You are paying {0}% less in terms of sats.","t"],
    ["g_you_are_paying_0_more_in_terms_mff","You are paying {0}% more in terms of sats.","t"],
    ["g_0_wasnt_picked_up_and_came_back_gxr","{0} wasn’t picked up and came back to you","t"],
    ["g_checked_the_0_newest_open_invoices_of_hoy","Checked the {0} newest open invoices of {1}.","tt"],
    ["g_kept_at_0_it_is_one_of_3x1","Kept at {0}. It is one of your mints now.","t"],
    ["g_the_dollars_leave_0_bitcoin_lands_at_nke","The dollars leave {0}; bitcoin lands at {1}.","rr"],
    ["g_0_and_it_could_not_be_written_uie","{0}, and it could not be written down ({1})","tt"],
    ["g_0_gave_no_keys_for_the_keyset_uym","{0} gave no keys for the keyset it names","r"],
    ["g_0_old_invoices_that_may_have_been_2sz","{0} old invoices that may have been paid","t"],
    ["g_0_sent_you_1_at_2_a_uk2","{0} sent you {1} at {2}, a mint you don’t use.","rtt"],
    ["g_0_of_them_went_into_no_swap_299","{0} of them went into no swap: they are","t"],
    ["g_moved_to_one_mint_first_fee_about_52h","Moved to one mint first. Fee about {0}.","te"],
    ["g_that_payment_is_0_and_this_sale_og4","That payment is {0}, and this sale is {1}.","tt"],
    ["g_this_phone_has_no_exact_change_for_a3r","This phone has no exact change for {0}.","t"],
    ["g_your_0_need_a_connection_to_pay_6ep","Your {0} need a connection to pay this.","t"],
    ["g_your_0_sat_payment_confirmed_on_chain_1h6","Your {0} sat payment confirmed on chain","t"],
    ["g_foxy_does_not_bring_money_home_in_o30","Foxy does not bring money home in {0}.","t"],
    ["g_foxy_took_back_0_they_had_not_x18","Foxy took back {0} they had not spent.","t"],
    ["g_it_is_not_received_until_it_is_nvj","It is not received until it is at {0}.","r"],
    ["g_that_is_more_than_your_0_you_o51","That is more than your {0}: you hold {1}.","tt"],
    ["g_this_card_can_be_taken_back_after_y4r","This card can be taken back after {0}.","t"],
    ["g_to_get_your_0_back_ask_the_74i","To get your {0} back, ask the cashier.","t"],
    ["g_to_take_0_off_the_card_and_7s5","To take {0} off the card and reset it.","t"],
    ["g_too_many_wrong_pins_try_again_in_m04","Too many wrong PINs. Try again in {0}.","t"],
    ["g_tor_0_tunnel_yes_orbot_1_key_sr4","tor {0}, tunnel yes, orbot {1} (key held){2}","ttt"],
    ["g_0_change_owed_to_the_card_given_pg1","{0}: change owed to the card given up","t"],
    ["g_0_could_not_say_what_paying_1_zqc","{0} could not say what paying {1} costs.","rr"],
    ["g_0_stays_at_1_until_you_add_f59","{0} stays at {1} until you add it again.{2}","trt"],
    ["g_how_much_to_send_to_your_0_9rc","How much to send to your {0} account?","r"],
    ["g_it_holds_an_amount_0_does_not_cj7","it holds an amount {0} does not issue","r"],
    ["g_that_address_needs_at_least_0_sats_85p","That address needs at least {0} sats.","t"],
    ["g_this_phone_is_still_a_cashier_at_4l9","This phone is still a cashier at {0}.","t"],
    ["g_this_till_takes_payments_at_0_only_e2b","This till takes payments at {0} only.","r"],
    ["g_tokens_you_sent_not_yet_claimed_0_17j","Tokens you sent, not yet claimed: {0}","t"],
    ["g_tor_0_tunnel_no_orbot_1_key_dxo","tor {0}, tunnel no, orbot {1} (key held){2}","ttt"],
    ["g_your_ecash_token_for_0_was_redeemed_04d","Your ecash token for {0} was redeemed","t"],
    ["g_0_kept_for_taking_a_lost_card_d2t","{0} kept for taking a lost card back","t"],
    ["g_0_sats_you_moved_have_arrived_at_zki","{0} sats you moved have arrived at {1}.","tt"],
    ["g_0_the_rest_is_still_waiting_for_ytc","{0}The rest is still waiting for it.","t"],
    ["g_from_your_dollars_at_0_fee_about_m4r","From your dollars at {0}, fee about {1}","rt"],
    ["g_its_pieces_are_not_of_0_s_qbw","its pieces are not of {0}’s {1} keysets","rt"],
    ["g_still_owed_0_pay_them_from_send_r6v","Still owed: {0}. Pay them from SEND.","r"],
    ["g_tap_your_card_to_put_0_back_3f1","Tap your card to put {0} back on it.","t"],
    ["g_that_address_takes_at_most_0_sats_48w","That address takes at most {0} sats.","t"],
    ["g_the_0_they_refused_are_safe_again_zzo","The {0} they refused are safe again.","t"],
    ["g_this_needs_0_with_the_mints_fees_hzd","This needs {0} with the mint’s fees.","t"],
    ["g_this_report_could_not_be_made_0_b7t","This report could not be made ({0}).","t"],
    ["g_this_report_could_not_be_sent_0_ysm","This report could not be sent ({0}).","t"],
    ["g_to_put_its_money_on_the_card_g6d","To put its money on the card at {0}.","r"],
    ["g_tor_0_was_up_tunnel_yes_orbot_jpg","tor {0} (was up), tunnel yes, orbot {1}","tt"],
    ["g_0_not_found_check_the_spelling_mna","{0} — not found, check the spelling","r"],
    ["g_0_says_this_invoice_was_not_paid_7m1","{0} says this invoice was not paid.","r"],
    ["g_in_all_0_1_signed_for_2_wcr","In all: {0}, {1} signed for, {2} refused.{3}","tttt"],
    ["g_its_pieces_are_not_of_0_s_nph","its pieces are not of {0}’s keysets","r"],
    ["g_set_aside_the_mint_refused_it_0_ism","Set aside, the mint refused it: {0}","t"],
    ["g_spent_elsewhere_the_mint_says_0_p17","Spent elsewhere, the mint says: {0}","t"],
    ["g_that_ecash_id_is_there_twice_0_hxn","That Ecash ID is there twice ({0}).","r"],
    ["g_the_0_they_refused_is_safe_again_o6k","The {0} they refused is safe again.","t"],
    ["g_the_phone_did_not_sign_for_it_htr","the phone did not sign for it ({0})","t"],
    ["g_tor_0_was_up_tunnel_no_orbot_96q","tor {0} (was up), tunnel no, orbot {1}","tt"],
    ["g_your_0_cannot_cover_this_payment_r8p","Your {0} cannot cover this payment.","t"],
    ["g_0_1_tamper_told_a_false_time_5zg","{0}: {1} — TAMPER — TOLD A FALSE TIME{2}","ttt"],
    ["g_0_could_not_quote_that_payment_1_ejw","{0} could not quote that payment: {1}","rt"],
    ["g_0_gave_no_price_for_the_way_6zx","{0} gave no price for the way home","r"],
    ["g_0_of_change_is_back_on_the_z4g","{0} of change is back on the card.","t"],
    ["g_0_spent_pieces_let_go_no_swap_m49","{0}, spent pieces let go (no swap)","t"],
    ["g_could_not_reach_0_1_still_on_ujq","Could not reach {0} ({1}). Still on {2}.","rtr"],
    ["g_history_and_balance_differ_by_0_g3e","History and balance differ by {0}.","t"],
    ["g_history_which_clearing_frees_0_xjv","History, which clearing frees: {0}","t"],
    ["g_it_could_not_be_written_down_0_rrk","it could not be written down ({0})","t"],
    ["g_that_address_did_not_answer_0_9o4","That address did not answer ({0}).","t"],
    ["g_that_is_more_than_the_0_balance_10q","That is more than the {0} balance.","r"],
    ["g_the_mint_says_0_is_already_spent_x0x","The mint says {0} is already spent","t"],
    ["g_this_phone_cant_unlock_0_of_it_r1h","This phone can’t unlock {0} of it.","t"],
    ["g_to_finish_moving_this_card_to_0_woj","To finish moving this card to {0}.","r"],
    ["g_0_being_recovered_from_the_mint_ump","{0} being recovered from the mint","t"],
    ["g_0_is_worth_1_this_sale_is_n1o","{0} is worth {1}. This sale is paid.","tt"],
    ["g_0_they_sent_back_1_of_the_m5o","{0} They sent back {1} of the {2} sats.{3}","tttt"],
    ["g_a_group_is_0_ecash_ids_at_ou4","A group is {0} Ecash IDs at most.","t"],
    ["g_already_have_an_account_with_0_uu3","ALREADY HAVE AN ACCOUNT WITH {0}?","r"],
    ["g_change_owed_to_this_card_0_1_9f4","CHANGE OWED TO THIS CARD · {0} — {1}","tt"],
    ["g_from_your_sats_at_0_fee_about_3vz","From your sats at {0}, fee about {1}","rt"],
    ["g_it_will_take_0_seconds_to_pay_363","It will take {0} seconds to pay {1}.","tt"],
    ["g_its_0_in_bitcoin_is_not_enough_5pk","Its {0} in bitcoin is not enough.","t"],
    ["g_moved_to_your_other_balances_0_dgm","Moved to your other balances: {0}","t"],
    ["g_the_proof_lock_held_by_0_for_a9v","the proof lock, held by {0} for {1}s","tt"],
    ["g_this_mint_charges_0_sats_a_swap_v74","this mint charges {0} sats a swap","t"],
    ["g_to_put_0_of_change_on_the_cjn","To put {0} of change on the card.","t"],
    ["g_0_from_the_card_to_this_phone_0rk","{0} from the card to this phone.","t"],
    ["g_0_of_change_did_not_come_back_2yg","{0} of change did not come back.","t"],
    ["g_0_stays_on_your_list_for_now_3v2","{0} stays on your list for now. {1}","rt"],
    ["g_could_not_read_the_clipboard_0_8oz","Could not read the clipboard.{0}","t"],
    ["g_deleted_its_box_is_free_on_0_342","Deleted · its box is free on {0}","t"],
    ["g_foxy_asks_0_for_the_fee_first_tja","Foxy asks {0} for the fee first.","t"],
    ["g_foxy_does_not_know_the_unit_0_m9o","Foxy does not know the unit {0}.","t"],
    ["g_held_while_the_mint_answers_0_fs2","Held while the mint answers: {0}","t"],
    ["g_it_holds_0_nothing_was_taken_lqi","It holds {0}. Nothing was taken.","t"],
    ["g_keep_holding_adding_0_change_ydd","Keep holding. Adding {0} change.","t"],
    ["g_not_explained_by_any_record_0_bt7","Not explained by any record: {0}","t"],
    ["g_paying_0_over_per_tap_limit_1_q0d","Paying {0}. Over per tap limit ×{1}","tt"],
    ["g_0_says_this_invoice_was_paid_9p2","{0} says this invoice was paid.","r"],
    ["g_0_waiting_for_a_connection_y4j","{0} — waiting for a connection.","t"],
    ["g_at_this_phones_price_seen_0_dir","at this phone’s price, seen {0}","t"],
    ["g_paste_is_not_available_here_0_cjb","Paste is not available here.{0}","t"],
    ["g_restored_0_sats_across_1_mints_pyg","Restored {0} sats across {1} mints","tt"],
    ["g_still_asking_0_what_it_costs_fiw","Still asking {0} what it costs.","r"],
    ["g_the_keys_of_0_did_not_come_7y8","the keys of {0} did not come ({1})","rt"],
    ["g_you_received_this_ecash_on_0_nuj","You received this ecash on {0}.","t"],
    ["g_your_ecash_and_its_records_0_l9y","Your ecash and its records: {0}","t"],
    ["g_0_let_go_at_1_s_2_yby","{0}, let go at {1} s, {2} s after it","ttt"],
    ["g_paying_0_over_per_tap_limit_vsz","Paying {0}. Over per tap limit","t"],
    ["g_the_pile_is_0_pieces_under_1_w6v","the pile is {0} pieces, under {1}","tt"],
    ["g_you_hold_0_at_1_this_needs_hah","You hold {0} at {1}. This needs {2}.","trt"],
    ["g_0_nothing_went_on_the_card_lyn","{0} Nothing went on the card.","t"],
    ["g_0_press_here_then_tap_it_2se","{0}. Press here, then tap it.","t"],
    ["g_0_proofs_in_1_proofs_out_6fj","{0} proofs in  ·  {1} proofs out","tt"],
    ["g_0_s_drop_off_id_is_deleted_u96","{0}’s Drop Off ID is deleted.","r"],
    ["g_0_waiting_for_a_connection_38j","{0}, waiting for a connection","t"],
    ["g_0_waiting_for_pickup_until_1_z0j","{0} waiting for pickup until {1}","tt"],
    ["g_at_0_that_is_1_with_its_zcv","At {0} that is {1} with its fee.","tt"],
    ["g_at_their_bitcoin_price_0_3vo","At their bitcoin price, $ {0}","t"],
    ["g_couldnt_send_the_report_0_ig1","Couldn't send the report. {0}","t"],
    ["g_did_not_go_stayed_yours_0_uo0","Did not go, stayed yours: {0}","t"],
    ["g_this_needs_0_and_you_hold_1_w2p","This needs {0} and you hold {1}.","tt"],
    ["g_this_phone_is_not_at_0_now_aa6","This phone is not at {0} now.","r"],
    ["g_to_transfer_this_card_to_0_2vh","To transfer this card to {0}.","r"],
    ["g_type_your_0_username_first_gzt","Type your {0} username first.","r"],
    ["g_0_1_have_not_been_claimed_i31","{0}, {1}, have not been claimed","tt"],
    ["g_0_did_not_answer_within_1_s_stl","{0} did not answer within {1}s.","rt"],
    ["g_0_more_payments_wait_there_pp5","{0} more payments wait there","t"],
    ["g_0_payments_may_be_waiting_syw","{0} payments may be waiting.","t"],
    ["g_0_sats_owed_1_sats_over_z2x","{0} sats owed  ·  {1} sats over","tt"],
    ["g_0_they_sent_back_1_of_the_i7j","{0} They sent back {1} of the {2}.{3}","tttt"],
    ["g_it_has_to_settle_before_0_oqk","It has to settle before {0}.","t"],
    ["g_no_mint_named_for_0_ecash_8kr","No mint named for {0} ecash.","t"],
    ["g_per_second_limit_removed_0_xbg","Per second limit removed.{0}","t"],
    ["g_that_address_belongs_to_0_9ui","That address belongs to {0}.","r"],
    ["g_this_cards_money_is_at_0_uvl","This card’s money is at {0}.","r"],
    ["g_wrong_pin_try_again_in_0_52g","Wrong PIN. Try again in {0}.","t"],
    ["g_you_use_0_while_they_use_1_8ev","You use {0} while they use {1}.","rr"],
    ["g_0_1_has_not_been_claimed_e9l","{0}, {1}, has not been claimed","tt"],
    ["g_0_does_not_issue_dollars_c9m","{0} does not issue dollars.","r"],
    ["g_0_gave_no_price_for_this_p42","{0} gave no price for this.","r"],
    ["g_0_loads_on_your_cards_are_rkw","{0} loads on your cards are","t"],
    ["g_0_sats_were_not_returned_ze6","{0} sats were not returned.","t"],
    ["g_moving_your_dollars_to_0_enz","Moving your dollars to {0}…","t"],
    ["g_paid_0_of_1_the_sale_is_0ph","Paid {0} of {1}. The sale is {2}.{3}","tttt"],
    ["g_that_is_not_a_0_username_lh3","That is not a {0} username.","r"],
    ["g_that_payment_is_not_in_0_841","That payment is not in {0}.","t"],
    ["g_tor_0_tunnel_yes_orbot_1_n1x","tor {0}, tunnel yes, orbot {1}","tt"],
    ["g_0_and_they_are_now_at_1_51n","{0}, and they are now at {1}.","tr"],
    ["g_0_arriving_from_the_mint_m9f","{0} arriving from the mint","t"],
    ["g_0_cannot_be_reached_now_68u","{0} cannot be reached now.","r"],
    ["g_0_does_not_divide_1_ways_r2e","{0} does not divide {1} ways.","tt"],
    ["g_0_does_not_issue_1_ecash_2wi","{0} does not issue {1} ecash.","rt"],
    ["g_0_in_all_at_every_mint_imk","{0} in all, at every mint.","t"],
    ["g_0_is_waiting_to_go_onto_1_rd1","{0} is waiting to go onto {1}","tr"],
    ["g_0_payments_still_to_send_cxm","{0} payments still to send","t"],
    ["g_0_sats_in_your_balance_cjh","{0} sats, in your balance.","t"],
    ["g_0_the_sats_are_safe_at_1_oxl","{0} The sats are safe at {1}.","tr"],
    ["g_no_pin_maximum_removed_0_yfk","No PIN maximum removed.{0}","t"],
    ["g_received_0_in_1_ecash_at_2_vtq","Received {0} in {1} ecash at {2}","ttr"],
    ["g_this_card_holds_0_not_1_2c6","This card holds {0}, not {1}.","tt"],
    ["g_tip_not_sent_to_0_kept_a9a","Tip not sent to {0} · kept","t"],
    ["g_tor_0_tunnel_no_orbot_1_m7l","tor {0}, tunnel no, orbot {1}","tt"],
    ["g_what_is_your_0_username_lb2","What is your {0} username?","r"],
    ["g_wrong_pin_0_tries_left_g2c","Wrong PIN. {0} tries left.","t"],
    ["g_0_1_told_a_false_time_2_rwj","{0}: {1} — TOLD A FALSE TIME{2}","ttt"],
    ["g_0_pending_with_the_mint_n1m","{0} pending with the mint","t"],
    ["g_0_so_nothing_was_taken_0ol","{0}, so nothing was taken","t"],
    ["g_0_this_cannot_be_undone_zeh","{0}This cannot be undone.","t"],
    ["g_0_this_phones_price_1_a8n","{0} · THIS PHONE’S PRICE {1}","tt"],
    ["g_0_waiting_newest_first_rfj","{0} waiting, newest first","t"],
    ["g_foxy_keeps_asking_it_0_aa0","Foxy keeps asking it: {0}","t"],
    ["g_give_up_this_change_0_7d1","GIVE UP THIS CHANGE ({0})","t"],
    ["g_its_money_will_be_at_0_8ks","Its money will be at {0}.","r"],
    ["g_paid_in_dollars_0_for_1_iw2","Paid in dollars: {0} for {1}","tt"],
    ["g_per_tap_limit_removed_0_i9h","Per tap limit removed.{0}","t"],
    ["g_this_till_takes_0_only_dn1","This till takes {0} only.","t"],
    ["g_0_and_1_in_other_units_ixu","{0}, and {1} in other units","tt"],
    ["g_0_asks_again_next_time_o6k","{0} asks again next time","r"],
    ["g_0_came_back_as_change_qhj","{0} came back as change.","t"],
    ["g_0_is_back_on_the_card_6p5","{0} is back on the card.","t"],
    ["g_0_not_sent_to_1_kept_k5q","{0} · not sent to {1}, kept","tt"],
    ["g_a_new_name_replaces_0_cr5","A new name replaces {0}.","r"],
    ["g_as_of_0_at_this_phone_wig","As of {0}, at this phone","t"],
    ["g_as_of_0_from_a_pickup_0ds","As of {0}, from a pickup","t"],
    ["g_at_0_its_fee_included_8nx","at {0}, its fee included","t"],
    ["g_at_the_mints_rate_0_gyv","At the mint’s rate · {0}","t"],
    ["g_finish_this_change_0_mxa","FINISH THIS CHANGE ({0})","t"],
    ["g_from_your_dollars_at_0_b8b","From your dollars at {0}","r"],
    ["g_how_much_to_send_to_0_j9i","How much to send to {0}?","r"],
    ["g_moving_your_sats_to_0_quj","Moving your sats to {0}…","r"],
    ["g_per_second_limit_set_0_jfy","Per second limit set.{0}","t"],
    ["g_scan_for_your_0_change_ed7","SCAN FOR YOUR {0} CHANGE","t"],
    ["g_the_card_has_signed_0_wsj","The card has signed {0}.","t"],
    ["g_the_card_refused_0_1_mfh","The card refused {0} ({1}).","tt"],
    ["g_the_server_answered_0_xnf","The server answered {0}.","t"],
    ["g_waiting_for_0_payments_onj","Waiting for {0} payments","te"],
    ["g_wrong_pin_0_try_left_2k6","Wrong PIN. {0} try left.","t"],
    ["g_you_have_no_0_to_swap_n7a","You have no {0} to swap.","t"],
    ["g_0_and_this_sale_asks_ipi","{0}, and this sale asks","t"],
    ["g_0_asked_by_the_page_2x6","({0} asked by the page)","t"],
    ["g_0_at_1_per_bitcoin_1aq","₿ {0} at $ {1} per bitcoin","tt"],
    ["g_0_is_in_your_contacts_f43","{0} is in your contacts","r"],
    ["g_0_is_now_the_default_cuc","{0} is now the default.","t"],
    ["g_0_lines_newest_first_xap","{0} lines, newest first","t"],
    ["g_0_went_onto_the_card_zq5","{0} went onto the card.","t"],
    ["g_adding_0_change_1_of_2_dxf","Adding {0} change: {1} of {2}","ttt"],
    ["g_asking_0_for_the_fee_rh1","Asking {0} for the fee…","t"],
    ["g_more_than_your_0_at_1_cbn","More than your {0} at {1}.","tr"],
    ["g_not_answering_since_0_2jd","not answering since {0}","r"],
    ["g_opening_the_till_at_0_iz3","Opening the till at {0}","r"],
    ["g_sending_it_back_to_0_1y1","Sending it back to {0}…","r"],
    ["g_the_card_is_now_at_0_kxg","The card is now at {0}.","r"],
    ["g_to_add_0_to_the_card_nae","To add {0} to the card.","t"],
    ["g_to_put_0_on_the_card_sws","To put {0} on the card.","t"],
    ["g_waiting_for_0_payment_02s","Waiting for {0} payment","te"],
    ["g_you_can_swap_up_to_0_2aq","You can swap up to {0}.","t"],
    ["g_0_line_newest_first_lti","{0} line, newest first","t"],
    ["g_0_nothing_was_taken_ssp","{0} Nothing was taken.","t"],
    ["g_0_waiting_to_settle_7ep","{0}, waiting to settle","t"],
    ["g_0_was_also_restored_1m6","{0} was also restored.","t"],
    ["g_always_do_this_for_0_i5v","Always do this for {0}","t"],
    ["g_at_0_and_1_more_mints_1l9","At {0} and {1} more mints","rt"],
    ["g_at_0_tap_to_decide_8bm","At {0} · tap to decide","t"],
    ["g_checked_0_ecash_ids_6y7","Checked {0} Ecash IDs.","t"],
    ["g_hold_to_add_0_change_sq3","Hold to add {0} change","t"],
    ["g_it_came_home_from_0_p2o","It came home from {0}.","t"],
    ["g_it_was_not_taken_0_l13","it was not taken ({0})","t"],
    ["g_making_change_0_of_1_scd","Making change {0} of {1}.","tt"],
    ["g_moved_0_1_still_left_a07","moved {0}, {1} still left","tt"],
    ["g_no_pin_maximum_set_0_fte","No PIN maximum set.{0}","t"],
    ["g_not_enough_up_to_0_d30","NOT ENOUGH · UP TO {0}","t"],
    ["g_tap_again_to_clear_0_ydp","Tap again to clear {0}","t"],
    ["g_the_mint_answered_0_s3e","The mint answered {0}.","t"],
    ["g_this_phone_saw_it_0_vn4","This phone saw it {0}.","t"],
    ["g_this_phones_seen_0_svx","this phone’s, seen {0}","t"],
    ["g_you_can_get_up_to_0_flt","You can get up to {0}.","t"],
    ["g_0_is_due_in_change_ubx","{0} is due in change.","t"],
    ["g_0_is_off_your_list_pw2","{0} is off your list.","r"],
    ["g_0_its_fee_included_ux6","{0}, its fee included","t"],
    ["g_0_payments_received_yfw","{0} PAYMENTS RECEIVED","t"],
    ["g_0_was_not_returned_rxf","{0} was not returned.","t"],
    ["g_at_0_and_1_more_mint_p9i","At {0} and {1} more mint","rt"],
    ["g_checked_0_ecash_id_w0q","Checked {0} Ecash ID.","t"],
    ["g_forgotten_in_0_days_2dg","forgotten in {0} days","t"],
    ["g_found_0_to_look_at_qa1","Found {0} to look at.","t"],
    ["g_from_your_sats_at_0_8zb","From your sats at {0}","r"],
    ["g_per_tap_limit_set_0_wfr","Per tap limit set.{0}","t"],
    ["g_signing_piece_0_of_1_y2r","Signing piece {0} of {1}","tt"],
    ["g_0_are_on_the_card_bbm","{0} are on the card.","t"],
    ["g_0_at_1_not_checked_mxg","{0} at {1}, not checked","tr"],
    ["g_0_is_not_answering_omx","{0} IS NOT ANSWERING","r"],
    ["g_0_they_asked_for_1_2_j18","{0}They asked for {1}. {2}","ttt"],
    ["g_cards_0_other_1_hej","Cards: {0} · Other: {1}","tt"],
    ["g_could_not_reach_0_9bz","Could not reach {0}.","t"],
    ["g_it_did_not_send_0_d3f","It did not send. {0}","t"],
    ["g_keep_it_and_hold_0_lyi","KEEP IT AND HOLD {0}","t"],
    ["g_paid_0_of_1_2_of_3_iaf","Paid {0} of {1} ({2} of {3}).{4}","ttttt"],
    ["g_that_payment_is_0_3u1","That payment is {0}.","t"],
    ["g_unprotected_tor_0_qja","UNPROTECTED, tor {0}","t"],
    ["g_0_did_not_answer_9wq","{0} did not answer.","t"],
    ["g_0_is_on_the_card_l8s","{0} is on the card.","t"],
    ["g_0_its_fee_included_z9y","{0}its fee included","t"],
    ["g_0_pieces_worth_1_euj","{0} pieces, worth ₿{1}","tt"],
    ["g_0_then_try_again_8xq","{0} Then try again.","t"],
    ["g_0_tokens_you_sent_srr","{0} tokens you sent","t"],
    ["g_0_unpaid_invoices_27d","{0} unpaid invoices","t"],
    ["g_between_0_1_sats_9mr","between {0} – {1} sats","tt"],
    ["g_from_0_1_there_lf7","From {0} · ₿ {1} there","tt"],
    ["g_includes_a_0_tip_36b","Includes a ${0} tip","t"],
    ["g_more_than_your_0_mrj","More than your {0}.","t"],
    ["g_show_token_1_of_0_zp4","SHOW TOKEN 1 OF {0}","te"],
    ["g_swapping_0_into_1_79o","Swapping {0} into {1}…","tt"],
    ["g_taken_back_from_0_u0i","Taken back from {0}","r"],
    ["g_the_card_holds_0_7n7","The card holds {0}.","t"],
    ["g_tips_split_0_ways_dqi","Tips split {0} ways","r"],
    ["g_0_from_1_pieces_2_jhz","{0}from {1} pieces ({2})","ttt"],
    ["g_0_owed_1_over_rtx","{0} owed  ·  {1} over","tt"],
    ["g_0_piece_worth_1_d2c","{0} piece, worth ₿{1}","tt"],
    ["g_0_their_price_1_3t5","{0} · THEIR PRICE {1}","tt"],
    ["g_0_when_last_seen_ltj","{0} when last seen","t"],
    ["g_already_sent_0_91o","Already sent: {0}.","r"],
    ["g_also_here_0_in_1_2er","Also here: {0} in {1}","tt"],
    ["g_at_0_1_2_now_3_xcb","At {0}, {1}: {2}. Now: {3}.","rttt"],
    ["g_checking_with_0_hsi","Checking with {0}…","re"],
    ["g_foxy_moves_to_0_8yf","Foxy moves to {0}.","r"],
    ["g_handed_over_on_0_1y9","Handed over on {0}","t"],
    ["g_keeping_it_at_0_dcp","Keeping it at {0}…","r"],
    ["g_not_enough_for_0_nou","NOT ENOUGH FOR {0}","t"],
    ["g_report_0_sent_1_jju","REPORT {0} SENT · {1}","tt"],
    ["g_took_back_0_sats_owl","Took back {0} sats","t"],
    ["g_up_to_0_leaves_1_d6b","Up to {0} leaves {1}.","tr"],
    ["g_you_have_0_and_1_k73","You have {0} and {1}.","tt"],
    ["g_0_from_1_piece_2_5f6","{0}from {1} piece ({2})","ttt"],
    ["g_0_more_went_on_3hy","{0} more went on.","t"],
    ["g_0_not_picked_up_5va","{0} NOT PICKED UP","t"],
    ["g_0_sats_put_back_f5f","{0} sats put back","t"],
    ["g_0_up_to_1_fits_sxx","{0}: up to {1} fits.","tt"],
    ["g_at_least_0_sats_r2h","at least {0} sats","t"],
    ["g_from_0_1_there_v84","From {0} · {1} there","tt"],
    ["g_it_now_holds_0_bsh","It now holds {0}.","t"],
    ["g_kept_0_sats_at_1_7qr","Kept {0} sats at {1}","tr"],
    ["g_moving_it_to_0_59c","Moving it to {0}…","r"],
    ["g_rate_held_for_0_rae","Rate held for {0}","t"],
    ["g_sent_back_to_0_ufu","Sent back to {0}.","r"],
    ["g_taking_it_at_0_h2q","Taking it at {0}…","t"],
    ["g_0_1_unanswered_ukr","{0}, {1} unanswered","tt"],
    ["g_0_did_not_load_x9o","{0} did not load","t"],
    ["g_0_incomplete_ewr","{0} (incomplete)","t"],
    ["g_0_unprotected_7ll","{0}, unprotected","t"],
    ["g_about_0_blocks_bw1","ABOUT {0} BLOCKS","te"],
    ["g_cashier_code_0_kfm","Cashier code {0}","t"],
    ["g_market_price_0_hgt","MARKET PRICE {0}","t"],
    ["g_move_0_instead_r5n","MOVE {0} INSTEAD","t"],
    ["g_moving_from_0_ui2","Moving from {0}.","r"],
    ["g_new_code_in_0_1_fvx","NEW CODE IN {0}:{1}","tt"],
    ["g_sats_left_at_0_sld","SATS LEFT AT {0}","r"],
    ["g_swapped_into_0_ka4","Swapped into {0}","t"],
    ["g_your_0_account_k7c","YOUR {0} ACCOUNT","r"],
    ["g_0_at_the_mint_p9i","{0} at the mint","t"],
    ["g_0_delivered_ruz","₿ {0} delivered","t"],
    ["g_0_in_dollars_n94","{0}, in dollars","r"],
    ["g_0_is_arriving_kvm","{0} is arriving","r"],
    ["g_0_seconds_ago_oeo","{0} seconds ago","t"],
    ["g_0_tries_left_i94","{0} tries left.","t"],
    ["g_about_0_hours_2jo","ABOUT {0} HOURS","te"],
    ["g_add_0_to_card_2se","ADD {0} TO CARD","t"],
    ["g_all_of_it_0_hwe","ALL OF IT ({0})","t"],
    ["g_br_expires_0_op6","<br>Expires {0}","t"],
    ["g_hold_to_pay_0_5sc","Hold to pay {0}","t"],
    ["g_moving_0_to_1_1cq","Moving {0} to {1}…","tt"],
    ["g_put_0_on_card_s88","PUT {0} ON CARD","t"],
    ["g_sending_to_0_g59","Sending to {0}…","r"],
    ["g_theirs_from_0_8op","theirs from {0}","t"],
    ["g_verified_at_0_377","Verified At {0}","t"],
    ["g_writing_0_of_1_wwq","Writing {0} of {1}","tt"],
    ["g_0_to_pick_up_unh","{0} TO PICK UP","t"],
    ["g_back_after_0_v57","BACK AFTER {0}","t"],
    ["g_bring_0_home_o2t","BRING {0} HOME","t"],
    ["g_counted_as_0_c98","counted as {0}","t"],
    ["g_keep_it_at_0_nth","KEEP IT AT {0}","r"],
    ["g_keep_it_at_0_tbp","Keep it at {0}","r"],
    ["g_moved_0_to_1_q87","Moved {0} to {1}.","tr"],
    ["g_they_said_0_9z5","They said: {0}","t"],
    ["g_0_1_refused_grf","{0}, {1} refused","tt"],
    ["g_collected_0_0gh","Collected {0}","t"],
    ["g_dollars_0_eow","dollars ({0})","t"],
    ["g_fee_about_0_wbf","fee about {0}","t"],
    ["g_found_0_at_1_1hs","Found {0} at {1}","tr"],
    ["g_it_holds_0_ftz","It holds {0}.","t"],
    ["g_minimum_0_ned","Minimum ₿ {0}","t"],
    ["g_paid_out_0_xvs","Paid out: {0}","t"],
    ["g_reaching_0_y9b","Reaching {0}…","r"],
    ["g_received_0_old","Received: {0}","t"],
    ["g_split_0_of_1_3rw","Split {0} of {1}","tt"],
    ["g_stopped_0_som","stopped ({0})","t"],
    ["g_switch_to_0_snj","SWITCH TO {0}","t"],
    ["g_token_0_of_1_8pp","TOKEN {0} OF {1}","tte"],
    ["g_took_back_0_060","Took back {0}","t"],
    ["g_yes_send_0_tbf","YES, SEND {0}","t"],
    ["g_yesterday_0_qa2","Yesterday {0}","t"],
    ["g_you_have_0_gl9","You have {0}.","t"],
    ["g_0_went_on_mez","{0} went on.","t"],
    ["g_amount_0_bjz","Amount ₿ {0}","t"],
    ["g_in_0_hours_dks","in {0} hours","t"],
    ["g_pay_0_from_eze","Pay {0} from","t"],
    ["g_received_0_2eh","Received {0}","t"],
    ["g_renew_by_0_4cy","Renew by {0}","t"],
    ["g_sending_0_qdf","SENDING {0}%","t"],
    ["g_stayed_0_l9z","STAYED · {0}","re"],
    ["g_take_0_off_ndq","TAKE {0} OFF","t"],
    ["g_transfer_0_o5v","TRANSFER {0}","t"],
    ["g_withdraw_0_diq","WITHDRAW {0}","t"],
    ["g_0_found_5jy","{0} — found","r"],
    ["g_0_modules_4bz","{0} modules","t"],
    ["g_0_refused_1vc","{0} refused","t"],
    ["g_0_removed_nc8","{0} REMOVED","r"],
    ["g_0_seconds_yp3","{0} seconds","t"],
    ["g_expires_0_bss","Expires {0}","t"],
    ["g_free_on_0_buj","FREE ON {0}","r"],
    ["g_give_up_0_icy","GIVE UP {0}","t"],
    ["g_in_0_days_7t6","in {0} days","t"],
    ["g_in_0_hour_21j","in {0} hour","t"],
    ["g_next_is_0_mfz","next is {0}","t"],
    ["g_tips_to_0_wx7","Tips to {0}","r"],
    ["g_0_payers_s7q","{0} payers","t"],
    ["g_0_put_on_1wo","{0} put on","t"],
    ["g_0_s_rate_zy6","{0}’s rate","r"],
    ["g_0_second_zd8","{0} second","t"],
    ["g_0_so_far_y7f","{0} so far","t"],
    ["g_amount_0_15s","Amount {0}","t"],
    ["g_card_0_qjc","CARD ··{0}","t"],
    ["g_finish_0_juj","FINISH {0}","t"],
    ["g_market_0_imc","Market {0}","t"],
    ["g_now_at_0_30l","NOW AT {0}","r"],
    ["g_order_0_1_75p","order {0} {1}","tt"],
    ["g_paying_0_h4y","Paying {0}","t"],
    ["g_sale_0_gli","sale {0} ·","t"],
    ["g_set_to_0_io1","Set to {0}","t"],
    ["g_tip_0_1_6kh","Tip {0} · {1}","tt"],
    ["g_tip_to_0_sdk","Tip to {0}","r"],
    ["g_0_fee_ldl","{0} + fee","t"],
    ["g_0_fee_wux","{0} + FEE","t"],
    ["g_0_rate_p1r","{0}’ rate","r"],
    ["g_0_sec_1e0","{0} / sec","t"],
    ["g_also_0_anz","Also {0}.","r"],
    ["g_asked_0_esg","Asked {0}","t"],
    ["g_auto_0_1_7z2","auto {0} {1}","tt"],
    ["g_block_0_p6d","block {0}","t"],
    ["g_fees_0_t11","Fees: {0}","t"],
    ["g_named_0_vk1","Named {0}","r"],
    ["g_order_0_9me","order {0}","t"],
    ["g_paid_0_1_ri3","paid {0} {1}","tt"],
    ["g_paid_0_qai","Paid {0}.","t"],
    ["g_payer_0_90d","Payer {0}","t"],
    ["g_payer_0_rtp","PAYER {0}","t"],
    ["g_price_0_11t","Price {0}","t"],
    ["g_still_0_lbk","STILL {0}","t"],
    ["g_0_and_uaj","{0}, and","t"],
    ["g_0_d_ago_7ut","{0}D AGO","t"],
    ["g_0_h_ago_e89","{0}H AGO","t"],
    ["g_0_m_ago_d72","{0}M AGO","t"],
    ["g_ends_0_oow","Ends {0}","t"],
    ["g_from_0_aj6","FROM {0}","t"],
    ["g_from_0_bg2","From {0}","r"],
    ["g_from_0_rpu","from {0}","r"],
    ["g_now_0_k8c","Now: {0}","t"],
    ["g_open_0_cdu","OPEN {0}","r"],
    ["g_page_0_anr","page {0}","t"],
    ["g_paid_0_al0","Paid {0}","t"],
    ["g_seen_0_72b","Seen {0}","t"],
    ["g_0_fee_mby","{0} FEE","t"],
    ["g_and_0_av3","and {0}","t"],
    ["g_bal_0_rth","BAL {0}","t"],
    ["g_fee_0_3ri","Fee {0}","t"],
    ["g_fee_0_u4u","FEE {0}","t"],
    ["g_use_0_l3j","USE {0}","r"]
  ];
  /* END GENERATED PATTERNS */
  var GEN_EARLY = [];
  var GEN_LATE = [];
  /* A sentence end inside a value: ". ", "? " or "! " and then a capital. A blank may hold one only where its template
   * has a sentence end there too: the blank starts the template or follows a sentence end (or a colon), and it ends the
   * template or a new sentence follows it ("{0}Only this phone", "yet. {2} Foxy tries again", "They said: {0}").
   * Anywhere else ("Up to {0} leaves {1}.") the value cannot run across a sentence end and take the next sentence. */
  // (a short capitalised abbreviation in a name, "St. John", "U.S. Mint", "A. B. Coffee", is not a sentence end)
  // The abbreviation branch counts only where a capital follows it. Without that, "A. a" matched both branches, a text of
  // "A. a " repeated had two ways to match at every repeat, and a failed match tried them all: 27 s at 145 characters
  // (outside audit B4-H03; a mint's error text reaches here). With it, each place has one way.
  var IN_SENTENCE = '(?:\\b[A-Z][a-z]?\\.\\s+(?=[A-Z\\u00C0-\\u00DE])|(?![.?!]\\s+[A-Z\\u00C0-\\u00DE])[\\s\\S])';
  // the longest run of sentences a template has: `sentences` tries no longer run
  var GEN_MAX_SENTENCES = 1;
  // the first word a template opens with, and the specs of each list by it (those that open with a value are under '')
  var FIRST_WORD = /^[A-Za-z0-9À-ɏ]+(?=[^A-Za-z0-9À-ɏ])/;
  (function () {
    var esc = function (t) {
      return t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
        .replace(/'/g, "['‘’]").replace(/…/g, '(?:…|\\.\\.\\.)');
    };
    for (var gi = 0; gi < GEN_PATTERNS.length; gi++) {
      var g = GEN_PATTERNS[gi];
      var tpl = normKey(g[1]);
      var pieces = tpl.split(/\{\d+\}/);
      var n = pieces.length - 1;
      var src = '^';
      var needle = '';
      for (var pi = 0; pi < pieces.length; pi++) {
        src += esc(pieces[pi]);
        var bare = pieces[pi].replace(/['…]/g, ' ').trim();
        if (bare.length > needle.length) needle = bare.split(' ').sort(function (a, b) { return b.length - a.length; })[0];
        if (pi < n) {
          // a value glued to the words with no space ("{0}They asked", "here.{1}") is one the app may leave empty
          var glued = (pi === 0 && pieces[0] === '') || (pi === n - 1 && pieces[n] === '')
            || /[^\s]$/.test(pieces[pi]) || /^[^\s]/.test(pieces[pi + 1]);
          var opens = (pi === 0 && pieces[0] === '') || /[.?!…:]\s*$/.test(pieces[pi]);
          var closes = (pi === n - 1 && pieces[n] === '') || /^[.?!…]?\s*[A-ZÀ-Þ](?![A-Z])/.test(pieces[pi + 1]);
          var ch = opens && closes ? '[\\s\\S]' : IN_SENTENCE;
          src += (pi === n - 1 && pieces[n] === '') ? (glued ? '(' + ch + '*)' : '(' + ch + '+)') : (glued ? '(' + ch + '*?)' : '(' + ch + '+?)');
        }
      }
      var fw = FIRST_WORD.exec(pieces[0]);
      var spec = { re: new RegExp(src + '$'), key: g[0], n: n, flags: g[2] || '', needle: needle, first: fw ? fw[0] : '', at: gi };
      (/e$/.test(spec.flags) ? GEN_EARLY : GEN_LATE).push(spec);
      var ns = tpl.split(/[.?!…:]\s+(?=[A-ZÀ-ɏ0-9$₿(“"'{])/).length;
      if (ns > GEN_MAX_SENTENCES) GEN_MAX_SENTENCES = ns;
    }
    var index = function (list) {
      var by = Object.create(null), open = [];
      for (var i = 0; i < list.length; i++) {
        if (!list[i].first) { open.push(list[i]); continue; }
        (by[list[i].first] || (by[list[i].first] = [])).push(list[i]);
      }
      list.byFirst = by; list.open = open; list.merged = Object.create(null);
    };
    index(GEN_EARLY);
    index(GEN_LATE);
  })();
  /* The specs of a list a text can match, in the list's own order: those opening with its first word, and those opening
   * with a value. A text whose first word opens no template is tried against the second group alone. */
  function genCandidates(list, core) {
    var fw = FIRST_WORD.exec(core);
    var w = fw && list.byFirst[fw[0]] ? fw[0] : '';
    if (!w) return list.open;
    var got = list.merged[w];
    if (got) return got;
    var a = list.byFirst[w], b = list.open, out = [], i = 0, j = 0;
    while (i < a.length || j < b.length) out.push(j >= b.length || (i < a.length && a[i].at < b[j].at) ? a[i++] : b[j++]);
    list.merged[w] = out;
    return out;
  }
  function genMatch(list, core, pack) {
    list = genCandidates(list, core);
    for (var i = 0; i < list.length; i++) {
      var g = list[i];
      if (g.needle && core.indexOf(g.needle) === -1) continue;
      var tpl = pack.patterns[g.key];
      if (!tpl) continue;
      var m = core.match(g.re);
      if (!m) continue;
      var args = [];
      for (var j = 0; j < g.n; j++) {
        var a = m[j + 1];
        if (g.flags.charAt(j) === 't' && a.trim()) {
          var lead = a.slice(0, a.length - a.replace(/^\s+/, '').length), trail = a.slice(a.replace(/\s+$/, '').length);
          var core1 = a.trim(), t1 = txSingle(core1, pack);
          // a value that is itself sentences glued together ("Wrong PIN. 2" before "tries left.")
          if (t1 === core1) { var s1 = sentences(core1, pack); if (s1 !== null) t1 = s1; }
          a = lead + t1 + trail;
        }
        args.push(a);
      }
      return fmt(tpl, args, pack.rtl);
    }
    return null;
  }

  function txSingle(core, pack) {
    if (hasOwn.call(pack.exact, core)) return pack.exact[core];
    var nk = normKey(core);
    if (hasOwn.call(pack.norm, nk)) return pack.norm[nk];
    if (looksLikeData(core)) return core;
    var g = genMatch(GEN_EARLY, core, pack);
    if (g !== null) return g;
    for (var i = 0; i < PATTERN_SPECS.length; i++) {
      var spec = PATTERN_SPECS[i];
      var m = nk.match(spec[0]);
      if (m) {
        var patKey = typeof spec[1] === 'function' ? spec[1](m) : spec[1];
        var tpl = pack.patterns[patKey];
        if (tpl) return fmt(tpl, spec[2](m, pack), pack.rtl);
      }
    }
    g = genMatch(GEN_LATE, core, pack);
    if (g !== null) return g;
    if (core.length > 1 && core === core.toUpperCase() && hasOwn.call(pack.upper, core)) {
      return pack.upper[core];
    }
    if (core.length > 3 && core === core.toUpperCase() && /[A-Z]{2}/.test(core) && !pack._caps) {
      // the same words in small letters, through the patterns only, then shouted again
      pack._caps = true;
      try {
        var low = core.toLowerCase();
        var lt = txSingle(low, pack);
        if (lt !== low) {
          try { return lt.toLocaleUpperCase(pack.code); } catch (eU) { return lt.toUpperCase(); }
        }
      } finally { pack._caps = false; }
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

    // what this pack made of the same text before (a screen draws its lines again on every render)
    // (a text over 2,000 characters is not remembered: 600 long texts from a mint would hold a great deal)
    if (str.length > TX_MEMO_LONGEST) return txCore(str, core, pre, post, pack);
    var memo = pack._memo || (pack._memo = new Map());
    if (memo.has(str)) return memo.get(str);
    var done = txCore(str, core, pre, post, pack);
    if (memo.size >= TX_MEMO_SIZE) memo.delete(memo.keys().next().value);
    memo.set(str, done);
    return done;
  }
  // how many texts each pack remembers, the oldest forgotten first
  var TX_MEMO_SIZE = 600;
  var TX_MEMO_LONGEST = 2000;
  function txCore(str, core, pre, post, pack) {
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
    var sent = sentences(core, pack);
    if (sent !== null) return pre + sent + post;
    return str;
  }

  /* Text the app glues together from whole sentences ("The card has $ 0.19 left in this tap." + " Nothing was
   * taken."), with no key or pattern for the whole: each run of sentences is translated on its own, longest first,
   * so a pattern that spans two sentences still wins. Null when no part of it is known. */
  var SENTENCE_END = /([.?!\u2026:])\s+(?=[A-Z\u00C0-\u024F0-9$\u20bf(\u201c"'])/g;
  /* A text of more sentences than this (13 or more) is left as it is (no screen of Foxy's joins so many on one line; a
   * mint's long error text can), and no run is longer than the longest template has sentences: the work stays bounded. */
  var SENTENCES_MAX = 12;
  function sentences(core, pack) {
    if (core.length < 12 || core.length > 900) return null;
    var parts = [];
    var last = 0, m;
    SENTENCE_END.lastIndex = 0;
    while ((m = SENTENCE_END.exec(core)) !== null) {
      parts.push(core.slice(last, m.index + 1));
      last = SENTENCE_END.lastIndex;
      if (parts.length >= SENTENCES_MAX) return null;
    }
    if (!parts.length) return null;
    parts.push(core.slice(last));
    var out = [], changed = false;
    for (var i = 0; i < parts.length;) {
      var took = false;
      for (var j = Math.min(parts.length, i + Math.max(GEN_MAX_SENTENCES, packMaxSentences(pack))); j > i; j--) {
        if (i === 0 && j === parts.length) continue;
        var run = parts.slice(i, j).join(' ');
        var t = txSingle(run, pack);
        if (t !== run) { out.push(t); changed = true; i = j; took = true; break; }
      }
      if (!took) { out.push(parts[i]); i++; }
    }
    if (!changed) return null;
    var joined = out[0];
    for (var k = 1; k < out.length; k++) joined += (/[\u3002\uff01\uff1f]$/.test(joined) ? '' : ' ') + out[k];
    return joined;
  }

  // the longest run of sentences one of the pack's own whole keys has
  function packMaxSentences(pack) {
    if (pack._maxSentences) return pack._maxSentences;
    var most = 1;
    for (var k in pack.exact) {
      if (!hasOwn.call(pack.exact, k) || k.length < 12) continue;
      SENTENCE_END.lastIndex = 0;
      var c = 1;
      while (SENTENCE_END.exec(k) !== null) c++;
      if (c > most) most = c;
    }
    pack._maxSentences = most;
    return most;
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
