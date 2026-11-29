package io.islandbitcoin.foxy.web

/**
 * The scripts installed at document start, before any page script runs
 * (Foxy/FoxyWebView.swift:137-203, :394; docs/BRIDGE.md §1). The page itself is
 * never edited: these are the only native words in the page.
 */
object Scripts {
    /** The name of the object addWebMessageListener puts in the page. */
    const val NATIVE_OBJECT = "foxyNative"

    /**
     * The shim: `window.webkit.messageHandlers.foxy.postMessage(m)` posts
     * `JSON.stringify(m)` to native, so core/web runs unchanged. Locked, so a
     * later script cannot swap it.
     */
    val shim = """
        (function () {
          if (window.top !== window) return;
          var n = window.$NATIVE_OBJECT;
          if (!n || (window.webkit && window.webkit.messageHandlers)) return;
          var foxy = Object.freeze({ postMessage: function (m) {
            var s = JSON.stringify(m);
            if (typeof s === 'string') n.postMessage(s);
          } });
          Object.defineProperty(window, 'webkit', {
            value: Object.freeze({ messageHandlers: Object.freeze({ foxy: foxy }) }),
            writable: false, configurable: false
          });
        }());
    """.trimIndent()

    /**
     * No WebRTC in any frame: its STUN traffic is UDP no request block sees
     * (FoxyWebView.swift `noWebRTC`). Every RTC* constructor is defined as
     * undefined, non-writable and non-configurable before any page script runs.
     *
     * Android's document-start scripts do not reach a same-origin `about:blank`
     * or `srcdoc` frame (checked on the Pixel, PageBootTest), where iOS's do. So
     * the same removal is carried into every child frame from its parent: when
     * its window or document is read through `contentWindow`/`contentDocument`,
     * and when it fires `load`, which an `about:blank` frame does inside the
     * appendChild that adds it, before the script that added it can reach
     * `frames[0]`. Each child gets the same guard for its own children.
     */
    val noWebRTC: String get() = frameGuards(null)

    /**
     * [noWebRTC], and with it `perWindow` (a script whose value is a function of a window, or null), run once for each
     * document the guard reaches: the first window's, and every child frame's as it is reached, before the page's script
     * has it. So a guard that must be in every frame (the paste guard, [PagePasteGuard]) reaches the same-origin
     * `about:blank` and `srcdoc` frames Android's document-start scripts do not (review of ab4/host, M2). The function is
     * taken at document start, as every built-in here is, run after the window's own frames are guarded, and a throw from
     * it is swallowed. Each is put up on its own (review of ab4/f-guard, G-2): a throw while `perWindow` is evaluated
     * leaves WebRTC removed, and the frame guards' own built-ins missing at document start still leave the first window
     * with WebRTC removed and `perWindow` run for it.
     */
    fun frameGuards(perWindow: String?): String = FRAME_GUARDS.replace("@ALSO@", perWindow ?: "null")

    private val FRAME_GUARDS = """
        (function () {
          // FOXY-HIGH-26: every built-in the guard calls is taken here, before any page script runs, and called through
          // Reflect.apply, so a page that replaces Array.prototype.forEach, WeakSet.prototype.has, Object.defineProperty,
          // Function.prototype.call, Event.prototype.target or Element.prototype.tagName cannot turn the guard off. Descriptors have no prototype,
          // so a page's Object.prototype.get or .value cannot spoil them.
          // Review of ab4/f-guard, G-2: the WebRTC removal and the guard it carries are each put up on their own, so a throw
          // while either is being put up never takes the other down.
          var apply = Reflect.apply, defineProperty = Object.defineProperty, getDesc = Object.getOwnPropertyDescriptor;
          var names = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'RTCIceCandidate',
            'RTCSessionDescription', 'RTCRtpSender', 'RTCRtpReceiver', 'RTCRtpTransceiver',
            'RTCIceTransport', 'RTCDtlsTransport', 'RTCSctpTransport', 'RTCCertificate',
            'RTCPeerConnectionIceEvent', 'RTCDataChannelEvent', 'RTCTrackEvent'];
          function noRtc(w) {
            for (var i = 0; i < names.length; i++) {
              try { defineProperty(w, names[i], { __proto__: null, value: undefined, writable: false, configurable: false }); } catch (e) {}
            }
          }
          // what else each document the guard reaches gets (Scripts.frameGuards), taken before any page script runs
          var also = null;
          try { also = @ALSO@; } catch (e) { also = null; }
          try {
            var has = WeakSet.prototype.has, add = WeakSet.prototype.add;
            var listen = EventTarget.prototype.addEventListener;
            var tagName = getDesc(Element.prototype, 'tagName').get, target = getDesc(Event.prototype, 'target').get;
            var frames = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement'];
            var guarded = new WeakSet();
          } catch (e) {
            // the frame guards cannot be put up: the first window still has WebRTC removed and gets what else it carries
            noRtc(window);
            if (also) {
              try { apply(also, undefined, [window]); } catch (x) {}
            }
            return;
          }
          // the first window's own contentWindow getters, which a load handler calls on the frame it heard
          var windowOf = { __proto__: null };
          function strip(w) {
            if (!w) return;
            try {
              noRtc(w);
              guard(w);
            } catch (e) {}
          }
          function guard(w) {
            var doc = w.document;
            if (!doc || apply(has, guarded, [doc])) return;
            apply(add, guarded, [doc]);
            for (var i = 0; i < frames.length; i++) {
              try {
                var c = w[frames[i]];
                var proto = c && c.prototype;
                if (!proto) continue;
                var win = getDesc(proto, 'contentWindow');
                if (win && win.get && win.configurable) {
                  (function (get) {
                    defineProperty(proto, 'contentWindow', { __proto__: null, configurable: false, enumerable: win.enumerable,
                      get: function () { var x = apply(get, this, []); strip(x); return x; } });
                  }(win.get));
                }
                var d = getDesc(proto, 'contentDocument');
                if (d && d.get && d.configurable) {
                  (function (get) {
                    defineProperty(proto, 'contentDocument', { __proto__: null, configurable: false, enumerable: d.enumerable,
                      get: function () { var x = apply(get, this, []); if (x) strip(x.defaultView); return x; } });
                  }(d.get));
                }
                var own = getDesc(proto, 'contentWindow');
                if (w === window && own && own.get) windowOf[frames[i] === 'HTMLIFrameElement' ? 'IFRAME' : frames[i] === 'HTMLFrameElement' ? 'FRAME' : 'OBJECT'] = own.get;
              } catch (e) {}
            }
            try {
              apply(listen, doc, ['load', function (e) {
                var t, tag;
                try { t = apply(target, e, []); tag = apply(tagName, t, []); } catch (x) { return; }
                var get = windowOf[tag];
                if (get) {
                  try { strip(apply(get, t, [])); } catch (x) {}
                }
              }, true]);
            } catch (e) {}
            // last, once this window's own frames are guarded: whatever runs inside it cannot reach a frame of this window first
            if (also) {
              try { apply(also, undefined, [w]); } catch (e) {}
            }
          }
          strip(window);
        }());
    """.trimIndent()

    /**
     * No long-press callout or text selection outside text fields: Translate,
     * Search and the like hand selected text to services on the open network.
     * Document end on iOS; here it waits for DOMContentLoaded so there is a head.
     */
    val noCallout = """
        (function () {
          if (window.top !== window) return;
          function add() {
            var s = document.createElement('style');
            s.textContent = 'html{-webkit-touch-callout:none;-webkit-user-select:none;user-select:none}'
              + 'input,textarea,[contenteditable]{-webkit-user-select:text;user-select:text}';
            (document.head || document.documentElement).appendChild(s);
          }
          if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', add, { once: true });
          else add();
        }());
    """.trimIndent()

    /** The phone's 12/24-hour setting. */
    fun clock24(is24: Boolean) = "if (window.top === window) window.__foxyClock24 = $is24;"

    /** Debug builds: the page's synchronous debug flag. */
    const val foxyDebug = "if (window.top === window) window.FOXY_DEBUG = true;"

    /** Debug builds launched with the FOXY_SHOW_WARNING extra: the first-launch warning again. */
    const val showWarning = "if (window.top === window) window.FOXY_SHOW_WARNING = true;"

    /** Release builds: the page's console says nothing but errors. */
    val consoleSilence = """
        (function () {
          if (window.top !== window) return;
          var noop = function () {};
          console.log = noop;
          console.warn = noop;
          console.info = noop;
          console.debug = noop;
        }());
    """.trimIndent()

    /** sha256(core/SHA256SUMS), hex only, for the drawer (S26). */
    fun pageHash(hash: String) = "if (window.top === window) window.__foxyPageHash = '${hash.filter { it in '0'..'9' || it in 'a'..'f' }}';"
}
