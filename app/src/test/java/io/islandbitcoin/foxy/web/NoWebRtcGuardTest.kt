package io.islandbitcoin.foxy.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * FOXY-HIGH-26: [Scripts.noWebRTC] holds against a page that shadows the built-ins it calls.
 *
 * The JVM has no JavaScript, so the script runs in node (`test/resources/web/nowebrtc-harness.js`): each window is its
 * own node:vm realm, with a stand-in DOM whose frame elements keep their contentWindow and contentDocument as
 * configurable prototype getters, and a `load` fired inside the add, as Chromium's about:blank frame does. The page
 * then shadows Array.prototype.forEach, WeakSet.prototype.has/add, Object.defineProperty, Function.prototype.call,
 * Reflect.apply, Object.prototype.get/value, EventTarget.prototype.addEventListener, Element.prototype.tagName and
 * Event.prototype.target (each alone, then all), and every RTC* name must still be undefined in the child and the
 * grandchild, by contentWindow, contentDocument.defaultView and frames[0]. The guard before this fix fails it.
 *
 * What only a phone shows: that Chromium's own frames behave as the stand-in does (the load inside appendChild, the
 * getters on HTMLIFrameElement.prototype), and that no WebRTC UDP leaves the phone (a page probe on the Pixel with a
 * packet capture, as PageBootTest's frame check was run). Skipped where there is no node; CI sets node up.
 */
class NoWebRtcGuardTest {
    private fun node(): String? {
        val path = (System.getenv("PATH") ?: "").split(File.pathSeparator) + listOf("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin")
        return path.map { File(it, "node") }.firstOrNull { it.canExecute() }?.path
    }

    @Test
    fun webRtcStaysOutOfEveryFrameWhenThePageShadowsTheBuiltIns() = runHarness(Scripts.noWebRTC)

    /** What WebHost installs: the same guard carrying the paste guard (review of ab4/host, M2) keeps WebRTC out just as well. */
    @Test
    fun webRtcStaysOutWithThePasteGuardCarriedToo() = runHarness(PagePasteGuard.script(io.islandbitcoin.foxy.TestSupport.wordlist))

    /**
     * Review of ab4/f-guard, G-2: a guard the frame guards carry that throws while it is put up at document start leaves
     * every RTC name out all the same, in every frame. Fails first at a69c357: the throw took the whole script down.
     */
    @Test
    fun webRtcStaysOutWhenTheGuardItCarriesThrows() =
        runHarness(Scripts.frameGuards("(function () { throw new Error('the carried guard could not be put up'); }())"))

    private fun runHarness(guard: String) {
        val node = node()
        assumeTrue("node is needed to run the page script", node != null)
        val harness = File(javaClass.getResource("/web/nowebrtc-harness.js")!!.toURI())
        val script = File.createTempFile("nowebrtc", ".js").apply { deleteOnExit(); writeText(guard) }
        val out = File.createTempFile("nowebrtc", ".txt").apply { deleteOnExit() }
        val p = ProcessBuilder(node, harness.path, script.path).redirectErrorStream(true).redirectOutput(out).start()
        assertTrue("node answered in time", p.waitFor(60, TimeUnit.SECONDS))
        val said = out.readText()
        assertEquals(said, 0, p.exitValue())
        assertEquals("ok", said.trim())
    }

    @Test
    fun theGuardTakesItsBuiltInsBeforeThePageRuns() {
        for (s in listOf(Scripts.noWebRTC, PagePasteGuard.script(io.islandbitcoin.foxy.TestSupport.wordlist))) takesItsBuiltIns(s)
    }

    private fun takesItsBuiltIns(s: String) {
        for (taken in listOf("Reflect.apply", "Object.defineProperty", "Object.getOwnPropertyDescriptor", "WeakSet.prototype.has",
            "WeakSet.prototype.add", "EventTarget.prototype.addEventListener", "'tagName'", "'target'")) {
            assertTrue(taken, s.substringBefore("function strip").contains(taken))
        }
        for (late in listOf(".forEach(", "guarded.has(", "guarded.add(", ".call(", "Object.defineProperty(", "e.target", ".tagName")) {
            assertTrue("no call-time $late", !s.substringAfter("function strip").contains(late))
        }
    }
}
