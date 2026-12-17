package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.SeedPhraseShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The page's paste guard (PagePasteGuard; iOS PagePasteGuard.swift, 36b8a82b, and 34355f0e and dee69b50 for B4-H15): the
 * script carries the pinned list and the rule's numbers, closes the WebView's own clipboard reads and stops a phrase
 * pasted or dropped into the page; WebHost installs it at document start in every frame. What it does in a page is
 * conformance/test/paste-guard.test.js (jsdom) and, against a page that replaces the built-ins it uses, in every frame,
 * `test/resources/web/paste-guard-harness.js` (node, run here).
 */
class PagePasteGuardTest {
    @Test
    fun theScriptCarriesTheListAndTheRulesNumbers() {
        val js = PagePasteGuard.script(TestSupport.wordlist)
        assertFalse("every value put in", js.contains("@"))
        assertTrue(js.contains("var LIST = [\"abandon\",\"ability\","))
        assertTrue(js.contains("\"zoo\"]"))
        assertTrue(js.contains("FEWEST = ${SeedPhraseShape.FEWEST}, EXACT = ${SeedPhraseShape.FEWEST_EXACT}, WINDOW = ${SeedPhraseShape.WINDOW}, OFF = ${SeedPhraseShape.longestOff},"))
        // iOS Build 30: text refused outright (a Nostr secret key, or too long), by the same numbers as SeedPhraseShape's
        assertTrue(js.contains("LONGEST = ${SeedPhraseShape.LONGEST_TEXT}, NOSTR = ${SeedPhraseShape.NOSTR_KEY_LETTERS},"))
        // iOS Build 32 (M8, LOW-1, L8): both lists of characters deleted before reading, as ranges, and the label's length
        assertTrue(js.contains("SPLIT = " + SeedPhraseShape.pairs(SeedPhraseShape.NOSTR_KEY_IGNORED_RANGES) +
            ", FORMAT = " + SeedPhraseShape.pairs(SeedPhraseShape.FORMAT_IGNORED_RANGES) + ", LABEL = ${SeedPhraseShape.LABEL_LONGEST};"))
        assertTrue("the controls, the breaks and the space are one range", js.contains("SPLIT = [[0,32],"))
        assertTrue("a few dozen ranges, not thousands of code points", js.substringAfter("SPLIT = ").substringBefore(";").length < 2000)
        // iOS c8c8faf1: one letter off only for a part of four to nine letters
        assertTrue(js.contains("if (p.length >= 4 && p.length <= OFF) {"))
        for (piece in listOf(
            "['read', 'readText'].forEach", "writable: false, configurable: false", "Foxy reads the clipboard through the phone.",
            "if (lower(c) !== 'copy') return false;", "outright(data) || looksLikeOne(data)",
            "window.addEventListener('paste'", "window.addEventListener('drop'", "window.addEventListener('beforeinput'",
            "insertFromPaste", "insertFromDrop", "prevent(e);", "stopNow(e);",
        )) assertTrue(piece, js.contains(piece))
        // without the pinned list every paste is stopped (looksLikeOne answers true with no list)
        val none = PagePasteGuard.script(null)
        assertTrue(none.contains("var LIST = [],"))
        assertTrue(none.contains("if (LIST.length !== 2048) return true;"))
        assertEquals(none, PagePasteGuard.script(TestSupport.wordlist.take(100)))
    }

    /**
     * iOS B4-H15 (34355f0e, dee69b50): the template is iOS's script at 803dbb05 (Build 34 after outside audit #3; 9c904b80's
     * with the numbered-entity change, which iOS took from Android in 98e7c98b; ab276d8b's, Build 31's, before) byte for byte, its ten interpolations written @LIST@, @FEWEST@, @EXACT@, @WINDOW@, @OFF@, @LONGEST@, @NOSTR@,
     * @SPLIT@, @FORMAT@ and @LABEL@ (the SHA-256 of that text, as iOS's string is at run time, its multi-line literal's
     * indent taken off). It
     * takes every built-in a paste or execCommand uses when it runs, finds the parts with no regular expression or array
     * method, keeps its maps without a prototype, and, a built-in missing then, stops every paste, drop and pasted input.
     */
    @Test
    fun theTemplateIsIOSsScriptThatTakesItsBuiltInsWhenItRuns() {
        val t = PagePasteGuard.TEMPLATE
        val sha = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        /* iOS's at 9c904b80 was f5e24a169e10f34858d609f9d39388715caea7c1d6cb13da5ee5071948e80dce. (Outside audit #3, M11) Android's
         * `entity` read a numbered entity with no ';' as HTML does, ahead of iOS; iOS took the same lines (bc606d5f, 98e7c98b),
         * so from 803dbb05 this is iOS's script byte for byte again. */
        assertEquals("iOS PagePasteGuard.swift at a7753ee3", "876b95041bdd06ce6c2147200fd80aef78062801e8cd487f8fa6d5f3a3e82389", sha)
        for (taken in listOf(
            "uncurry = Function.prototype.bind.bind(Function.prototype.call), apply = Reflect.apply",
            "normalize = uncurry(String.prototype.normalize)", "prevent = uncurry(Event.prototype.preventDefault)",
            "stopNow = uncurry(Event.prototype.stopImmediatePropagation)", "getter('InputEvent', 'inputType')",
            "var words = makeMap(null), prefixes = makeMap(null), dropped = makeMap(null), ORD = makeMap(null);",
        )) assertTrue(taken, t.contains(taken))
        // from looksLikeOne on, nothing a page can replace is looked up when a paste comes
        val atPaste = t.substringAfter("function looksLikeOne(t) {").substringBefore("} catch (failed) {")
        for (late in listOf(".normalize(", ".toLowerCase(", ".split(", ".replace(", ".filter(", ".map(", ".some(", "Math.min(",
            ".preventDefault(", ".stopImmediatePropagation(", "e.clipboardData", "e.inputType", "String(")) {
            assertFalse("no paste-time $late", atPaste.contains(late))
        }
        // review of 34355f0e: a lone '<' is kept and the walk goes on; and the install fails closed
        assertTrue(t.contains("if (j >= h.length) { shut = false; o += '<'; i += 1; continue; }"))
        assertTrue(t.contains("} catch (failed) {"))
        assertTrue(t.contains("window.addEventListener('paste', all, true);"))
    }

    /**
     * Review of ab4/host, M2 and M3: the paste guard is carried by the frame guards (the no-WebRTC script) into each window
     * they reach. iOS's text runs once, at document start, against a stand-in window, and what it puts on that window is put
     * on each window reached with built-ins taken at document start, so a child frame's guard is the first window's; the
     * WebView gets the one script, in every frame.
     */
    @Test
    fun theFrameGuardsCarryItIntoEveryWindowTheyReach() {
        val js = PagePasteGuard.script(TestSupport.wordlist)
        assertEquals(PagePasteGuard.fill(Scripts.frameGuards(PagePasteGuard.WRAP_OPEN + "\n" + PagePasteGuard.TEMPLATE + "\n" + PagePasteGuard.WRAP_CLOSE), TestSupport.wordlist), js)
        assertTrue("put up on its own (review of ab4/f-guard, G-2)", js.contains("var also = null;\n  try { also = (function () {\n  try {\n"))
        assertTrue("iOS's text runs against the stand-in, once", js.contains("    (function (window, Document) {\n(function () {"))
        assertTrue(js.contains("}());\n    }(stand, { __proto__: null, prototype: doc }));"))
        assertTrue(js.contains("    return function (w) {"))
        assertTrue("and fails closed if it cannot be", js.contains("  } catch (failed) {"))
        assertTrue("the guard keeps every RTC name out as well", js.contains("'RTCPeerConnection'"))
        assertTrue("the no-WebRTC script alone carries nothing", Scripts.noWebRTC.contains("try { also = null; } catch (e) { also = null; }"))
        assertEquals(Scripts.noWebRTC, Scripts.frameGuards(null))
        // what runs for each window uses only what was taken at document start
        val perWindow = PagePasteGuard.WRAP_CLOSE.substringAfter("return function (w) {").substringBefore("} catch (failed) {")
        for (late in listOf(".forEach(", ".push(", ".call(", ".apply(", "Object.", "Reflect.", "w.addEventListener", "{ value")) {
            assertFalse("no per-window $late", perWindow.contains(late))
        }
        for (taken in listOf("var apply = Reflect.apply, defineProperty = Object.defineProperty, getDesc = Object.getOwnPropertyDescriptor;",
            "var listen = EventTarget.prototype.addEventListener, exec0 = Document.prototype.execCommand;")) {
            assertTrue(taken, PagePasteGuard.WRAP_OPEN.contains(taken))
        }
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue(src.contains("WebViewCompat.addDocumentStartJavaScript(view, PagePasteGuard.script(services.wordlist), setOf(\"*\"))"))
        assertFalse("not the no-WebRTC script again beside it", src.contains("addDocumentStartJavaScript(view, Scripts.noWebRTC"))
    }

    /**
     * iOS B4-H15 and review of ab4/host M3, in every frame: the installed script in node realms (paste-guard-harness.js).
     * The page replaces the built-ins the guard uses (string, array, regular expression, call, Reflect, Object, Promise and
     * event methods, the events' and the transfer's getters, execCommand, addEventListener, WeakSet), each alone and then
     * all: after the guard is up in the first window (iOS's case); in the first window before it makes a frame, which it
     * then reaches by contentWindow or contentDocument, and that frame's own frame (Android's: the frame guards carry the
     * guard in after the page's scripts have run); and in the frame and the first window after the frame is reached. Each
     * time a phrase pasted, dropped, put in by a paste or a drop, or as rich text (also behind a lone '<') is stopped, a
     * token and a username go through, typing is never stopped, execCommand('paste') does nothing (nor a name that reads
     * "copy" then "paste"), and the clipboard reads refuse. Names put on every object are not list words, and a built-in
     * missing at install stops every paste, drop and pasted input, in the first window and a frame.
     *
     * Fails first: on the script at 7ba24e2 (iOS's text before H15), 547 checks; with iOS's new text in the old wrapping
     * (iOS's script run again in each frame as it is reached), 352, every one in a frame made after the page replaced the
     * first window's built-ins; with iOS's 34355f0e text, 181 (the lone '<' and the fail-closed install).
     */
    @Test
    fun thePageCannotTurnTheGuardOffInAnyFrame() = runHarness("paste-guard-harness.js", PagePasteGuard.script(TestSupport.wordlist))

    /**
     * Review of ab4/f-guard, G-2: the paste guard and the no-WebRTC removal it rides in are each put up on their own. With
     * no `Document` when the script runs (the paste guard's wrapping cannot be put up), WebRTC is still removed in the first
     * window and the frame it makes, and every paste, drop and pasted input there is stopped (it fails closed; typing goes).
     * With `Element.prototype.tagName`, `WeakSet` or `Event.prototype.target` missing (the frame guards cannot be put up),
     * the first window still has WebRTC removed and the paste guard whole. The harness's `own` mode.
     *
     * Fails first: at a69c357 the wrapping's throw at `var also = …` took the whole script down, 30 checks (WebRTC kept and
     * pastes through in every case).
     */
    @Test
    fun eachGuardIsPutUpOnItsOwn() = runHarness("paste-guard-harness.js", PagePasteGuard.script(TestSupport.wordlist), "own")

    private fun node(): String? {
        val path = (System.getenv("PATH") ?: "").split(File.pathSeparator) + listOf("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin")
        return path.map { File(it, "node") }.firstOrNull { it.canExecute() }?.path
    }

    private fun runHarness(name: String, guard: String, mode: String? = null) {
        val node = node()
        assumeTrue("node is needed to run the page script", node != null)
        val harness = File(javaClass.getResource("/web/$name")!!.toURI())
        val script = File.createTempFile("pasteguard", ".js").apply { deleteOnExit(); writeText(guard) }
        val out = File.createTempFile("pasteguard", ".txt").apply { deleteOnExit() }
        val p = ProcessBuilder(listOfNotNull(node, harness.path, script.path, mode)).redirectErrorStream(true).redirectOutput(out).start()
        assertTrue("node answered in time", p.waitFor(60, TimeUnit.SECONDS))
        val said = out.readText()
        assertEquals(said, 0, p.exitValue())
        assertEquals("ok", said.trim())
    }
}
