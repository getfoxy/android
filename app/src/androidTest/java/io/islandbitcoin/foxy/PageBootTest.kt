package io.islandbitcoin.foxy

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.islandbitcoin.foxy.debug.FieldLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The unmodified page, from the APK, boots to the Tor gate (S26, S16, S17,
 * S15): the shim is there, the page hash is core/PIN's, no action the page asks
 * is unknown, navigation and new windows go nowhere, and WebRTC is gone. In P2
 * Tor starts with the page, so the gate is connecting, connected or failed,
 * whichever the phone's network makes it; the claims are the same in each.
 *
 * This is also the device check of ANDROID-MAPPING decision 2: the page loads
 * through the asset loader with setBlockNetworkLoads(true) and the dead-end proxy on.
 */
@RunWith(AndroidJUnit4::class)
class PageBootTest {
    private fun pinPageHash(): String {
        val pin = InstrumentationRegistry.getInstrumentation().targetContext.assets.open("PIN").bufferedReader().readText()
        return pin.lines().first { it.startsWith("page-hash=") }.removePrefix("page-hash=").trim()
    }

    @Test
    fun theUnmodifiedPageBootsToTheTorGateAndAsksNothingUnknown() {
        val began = System.currentTimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            assertTrue("the page boots to the Tor gate or past it", Page.until(s, Page.STARTED, 90_000))

            // the shim, locked, before the page's scripts: the page's bridge calls reached native and were answered
            assertEquals("true", Page.eval(s, "(function () { var d = Object.getOwnPropertyDescriptor(window, 'webkit');" +
                " return !!d && d.configurable === false && d.writable === false && typeof window.webkit.messageHandlers.foxy.postMessage === 'function'; })()"))
            // the page hash (S26)
            assertEquals("\"${BuildConfig.PAGE_HASH}\"", Page.eval(s, "window.__foxyPageHash"))
            assertEquals(pinPageHash(), BuildConfig.PAGE_HASH)
            // the debug flags and the clock
            assertEquals(BuildConfig.DEBUG.toString(), Page.eval(s, "window.FOXY_DEBUG === true"))
            assertTrue(Page.eval(s, "typeof window.__foxyClock24") == "\"boolean\"")
            // S17: no WebRTC
            assertEquals("\"undefined\"", Page.eval(s, "typeof RTCPeerConnection"))
            // no frames (Scripts.noFrames, iOS Build 30's rule): none is made, none put in by markup is kept, no frame's
            // window is had the instant it is added (the window Android's document-start scripts never reach)
            assertEquals("\"refused\"", Page.eval(s, "(function () { try { document.createElement('iframe'); return 'made'; }" +
                " catch (e) { return /Foxy makes no frames/.test(e.message) ? 'refused' : 'threw ' + e.message; } })()"))
            assertEquals("\"0 0 none\"", Page.eval(s, "(function () { var d = document.createElement('div'); document.body.appendChild(d);" +
                " d.innerHTML = '<iframe srcdoc=\"x\"></iframe><iframe></iframe><object type=\"text/html\" data=\"index.html\"></object><embed src=\"index.html\">';" +
                " var w = window[0]; var r = window.length + ' ' + d.querySelectorAll('iframe,object,embed').length + ' ' + (w ? typeof w.RTCPeerConnection : 'none');" +
                " d.remove(); return r; })()"))
            assertEquals("null", Page.eval(s, "Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentWindow').get.call(document.body)"))

            // nothing the page asked on this boot was an unknown action (the P1 and P2 tables and the later
            // stubs cover the boot); the field log also holds an earlier run's lines ("last run · …") and
            // earlier tests' in this process, which are not this boot's
            val unknown = FieldLog.lines().filter { it.at >= began && !it.text.startsWith("last run") && it.text.contains("Unknown action") }
            assertTrue("unknown actions on boot: ${unknown.map { it.text }}", unknown.isEmpty())

            // S16: navigation and new windows go nowhere
            // the page's address without the query: each load the app starts carries its own `?load=` (PageLoads)
            val href = Page.eval(s, "location.origin + location.pathname")
            assertEquals("\"https://appassets.androidplatform.net/assets/web/index.html\"", href)
            Page.eval(s, "setTimeout(function () { location.href = 'https://example.com/'; }, 0); 0")
            Page.eval(s, "setTimeout(function () { window.__opened = String(window.open('https://example.com/')); }, 0); 0")
            Thread.sleep(3_000)
            assertEquals(href, Page.eval(s, "location.origin + location.pathname"))
            assertEquals("\"null\"", Page.eval(s, "window.__opened"))
            assertTrue("still the page that booted", Page.until(s, Page.STARTED, 5_000))
        }
    }

    /**
     * The page can make no subframe to post from any more (Scripts.noFrames): the markup that made one before makes none,
     * and the main frame is answered. The bridge still refuses a message from a subframe (FoxyBridge.onMessage's
     * isMainFrame), which no page script can now reach.
     */
    @Test
    fun aSubframeIsNotAnsweredAndTheMainFrameIs() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            assertTrue(Page.until(s, Page.STARTED, 90_000))
            val result = Page.async(s, """
                var heard = {};
                var real = window.FoxyWallet._scanResult;
                window.FoxyWallet._scanResult = function (id) { heard[id] = true; return real.apply(this, arguments); };
                // a subframe of the page, posting as the page would: made by markup, as createElement refuses
                var holder = document.createElement('div');
                document.body.appendChild(holder);
                holder.innerHTML = '<iframe srcdoc="<p>frame</p>"></iframe>';
                await new Promise(function (ok) { setTimeout(ok, 2000); });
                var w = window[0] || null;
                var offered = !!(w && w.foxyNative);
                if (offered) w.foxyNative.postMessage(JSON.stringify({ action: 'seedStatus', id: 'frame-1', quiet: true }));
                // and the main frame, which must be answered (the control)
                window.webkit.messageHandlers.foxy.postMessage({ action: 'isDebug', id: 'main-1' });
                await new Promise(function (ok) { setTimeout(ok, 3000); });
                holder.remove();
                window.FoxyWallet._scanResult = real;
                return (heard['frame-1'] ? 'frame answered' : 'frame not answered') + ', ' + (heard['main-1'] ? 'main answered' : 'main not answered');
            """.trimIndent(), 15_000)
            assertEquals("\"frame not answered, main answered\"", result)
        }
    }
}
