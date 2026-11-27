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
        assertTrue(js.contains("FEWEST = ${SeedPhraseShape.FEWEST}, EXACT = ${SeedPhraseShape.FEWEST_EXACT}, WINDOW = ${SeedPhraseShape.WINDOW};"))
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

    @Test
    fun theWebHostInstallsItInEveryFrameBeforeThePage() {
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue(src.contains("WebViewCompat.addDocumentStartJavaScript(view, PagePasteGuard.script(services.wordlist), setOf(\"*\"))"))
    }
}
