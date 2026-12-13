package io.islandbitcoin.foxy.web

import androidx.webkit.WebViewFeature
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The walls the page will not load without (docs/ROUTE.md §4): the dead-end
 * proxy is one of them, so a WebView without PROXY_OVERRIDE gets no page rather
 * than a page behind fewer walls.
 */
class WebHostTest {
    @Test
    fun thePageIsNotLoadedWithoutTheDeadEndProxy() {
        assertTrue(WebViewFeature.PROXY_OVERRIDE in WebHost.REQUIRED_FEATURES)
        assertTrue(WebViewFeature.WEB_MESSAGE_LISTENER in WebHost.REQUIRED_FEATURES)
        assertTrue(WebViewFeature.DOCUMENT_START_SCRIPT in WebHost.REQUIRED_FEATURES)
    }

    /**
     * The page tells Android from iOS as 26f-flashcard.js does (iOS 803dbb05: foxy-legal.js `noDiagnostics`,
     * 26x-something-new.js `newRow`): `window.FoxyPlatform` if the phone set one, else "Android" in the user agent. Android
     * sets no FoxyPlatform and leaves the WebView's own user agent ("Mozilla/5.0 (Linux; Android …; wv) …"), so the
     * privacy text shows no SHARE DIAGNOSTICS block and SOMETHING NEW's note names no Apple and no server
     * (conformance/test/flows-platform-text.test.js). A user agent set here, or a FoxyPlatform other than "android", would
     * bring iOS's words back on Android.
     */
    @Test
    fun theWebViewKeepsItsOwnUserAgentSoThePageKnowsItIsOnAndroid() {
        val src = File(System.getProperty("foxy.mainSrc") ?: "src/main/java")
        val files = src.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        assertTrue("the sources were read", files.size > 50)
        for (f in files) {
            val text = f.readText()
            assertFalse(f.name + " sets the WebView's user agent", Regex("userAgentString\\s*=|setUserAgentString\\(").containsMatchIn(text))
            assertFalse(f.name + " sets window.FoxyPlatform", text.contains("FoxyPlatform"))
        }
    }
}
