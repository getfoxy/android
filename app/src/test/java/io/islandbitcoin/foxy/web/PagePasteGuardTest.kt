package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.SeedPhraseShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The page's paste guard (PagePasteGuard; iOS PagePasteGuard.swift, 36b8a82b): the script carries the pinned list and the
 * rule's numbers, closes the WebView's own clipboard reads and stops a phrase pasted or dropped into the page; WebHost
 * installs it at document start in every frame. What it does in a page is conformance/test/paste-guard.test.js (jsdom).
 */
class PagePasteGuardTest {
    @Test
    fun theScriptCarriesTheListAndTheRulesNumbers() {
        val js = PagePasteGuard.script(TestSupport.wordlist)
        assertFalse("every value put in", js.contains("@"))
        assertTrue(js.contains("var LIST = [\"abandon\",\"ability\","))
        assertTrue(js.contains("\"zoo\"]"))
        assertTrue(js.contains("FEWEST = ${SeedPhraseShape.FEWEST}, EXACT = ${SeedPhraseShape.FEWEST_EXACT}, WINDOW = ${SeedPhraseShape.WINDOW}, OFF = ${SeedPhraseShape.longestOff};"))
        // iOS c8c8faf1: one letter off only for a part of four to nine letters
        assertTrue(js.contains("if (p.length >= 4 && p.length <= OFF) {"))
        for (piece in listOf(
            "['read', 'readText'].forEach", "writable: false, configurable: false", "Foxy reads the clipboard through the phone.",
            "if (String(command).toLowerCase() === 'paste') return false;",
            "window.addEventListener('paste'", "window.addEventListener('drop'", "window.addEventListener('beforeinput'",
            "insertFromPaste", "insertFromDrop", "e.stopImmediatePropagation();",
        )) assertTrue(piece, js.contains(piece))
        // without the pinned list every paste is stopped (looksLikeOne answers true with no list)
        val none = PagePasteGuard.script(null)
        assertTrue(none.contains("var LIST = [],"))
        assertTrue(none.contains("if (LIST.length !== 2048) return true;"))
        assertEquals(none, PagePasteGuard.script(TestSupport.wordlist.take(100)))
    }

    /**
     * Review of ab4/host, M2: the paste guard is carried by the frame guards (the no-WebRTC script) into each window they
     * reach, as iOS's own text run with that window's `window` and `Document`; the WebView gets the one script, in every frame.
     */
    @Test
    fun theFrameGuardsCarryItIntoEveryWindowTheyReach() {
        val js = PagePasteGuard.script(TestSupport.wordlist)
        assertEquals(PagePasteGuard.fill(Scripts.frameGuards(PagePasteGuard.WRAP_OPEN + PagePasteGuard.TEMPLATE + PagePasteGuard.WRAP_CLOSE), TestSupport.wordlist), js)
        assertTrue(js.contains("var also = function (w) { (function (window, Document) {\n(function () {"))
        assertTrue(js.contains("}());\n}(w, w.Document)); };"))
        assertTrue("the guard keeps every RTC name out as well", js.contains("'RTCPeerConnection'"))
        assertTrue("the no-WebRTC script alone carries nothing", Scripts.noWebRTC.contains("var also = null;"))
        assertEquals(Scripts.noWebRTC, Scripts.frameGuards(null))
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue(src.contains("WebViewCompat.addDocumentStartJavaScript(view, PagePasteGuard.script(services.wordlist), setOf(\"*\"))"))
        assertFalse("not the no-WebRTC script again beside it", src.contains("addDocumentStartJavaScript(view, Scripts.noWebRTC"))
    }
}
