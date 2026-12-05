package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * No frames in the page ([Scripts.noFrames]): iOS Build 30's rule, ported by the keeper's decision of 2026-12-04 (d6, A).
 *
 * The JVM has no JavaScript and no browser: the attacks themselves run in node (conformance/test/no-frames.test.js, jsdom,
 * and conformance/test/no-frames-chromium.test.js, a real headless Chromium) and on a device (PageBootTest). This class
 * runs the jsdom suite where node and the conformance packages are there, and holds what can be read from the Kotlin:
 * the script is iOS's, line for line, with only the Chromium additions; it is installed first, in every frame of every
 * origin; and the native backstop refuses a frame's document.
 */
class NoFramesGuardTest {
    private val guard = Scripts.noFrames

    @Test
    fun theAllowedSetIsEmptyAndEveryFrameElementIsNamed() {
        // the card pictures are images: nothing is allowed, as on iOS
        assertTrue(guard.contains("var FRAMES = 'iframe,frame,object,embed,fencedframe,portal';"))
        assertTrue(guard.contains("iframe: 1, frame: 1, object: 1, embed: 1, fencedframe: 1, portal: 1"))
        for (kind in listOf("HTMLIFrameElement", "HTMLFrameElement", "HTMLObjectElement", "HTMLEmbedElement", "HTMLFencedFrameElement", "HTMLPortalElement")) {
            assertTrue(kind, guard.contains("'$kind'"))
        }
    }

    @Test
    fun theRefusalsAreIossRefusals() {
        for (said in listOf("Foxy makes no frames (", "Foxy makes no shadow root from a frame no live watcher sees", "Foxy makes no clonable shadow root",
            "Foxy writes no markup into the page", "Foxy runs no XSLT", "Foxy defines no custom elements", "Foxy parses no HTML with shadow roots")) {
            assertTrue(said, guard.contains(said))
        }
        // window.open answers null; contentWindow, contentDocument and getSVGDocument answer null
        assertTrue(guard.contains("lock(window, 'open', function open() { return null; });"))
        assertTrue(guard.contains("var names = ['contentWindow', 'contentDocument'];"))
        assertTrue(guard.contains("lock(proto, 'getSVGDocument', nothing)"))
        // DOMParser.parseFromString gets its first two arguments only (review of android-frame-guard, L2)
        assertTrue(guard.contains("[DP, 'parseFromString', 'two']"))
        assertTrue(guard.contains("node === 'two' && arguments.length > 2 ? [arguments[0], arguments[1]] : arguments"))
        // only the language pack may be written, only while the page loads
        assertTrue(guard.contains("""var PACK = /^<script src="foxy-i18n-[A-Za-z]{2,3}(?:-[A-Za-z]{2,4})?\.js"><\/script>${'$'}/;"""))
    }

    @Test
    fun theGuardTakesItsBuiltInsBeforeThePageRuns() {
        val start = guard.substringBefore("function put(")
        for (taken in listOf("var apply = Reflect.apply", "defineProperty = Object.defineProperty", "getDesc = Object.getOwnPropertyDescriptor",
            "var makeEl = D.createElement", "var attach = E.attachShadow", "var removeChild = Node.prototype.removeChild",
            "var MO = MutationObserver", "var addListener = EventTarget.prototype.addEventListener")) {
            assertTrue(taken, start.contains(taken))
        }
    }

    /**
     * Parity with iOS: where the iOS repository is beside this one (FOXY_IOS, or ~/Desktop/Foxy), its `noFrames` is read
     * from FoxyWebView.swift and every line of it must be here, but for the nine this port widens (the frame names, the
     * prototypes, the windows answered null, parseFromString's two arguments). A change to iOS's rule that Android has not taken fails here.
     */
    @Test
    fun theScriptIsIossLineForLine() {
        val ios = listOfNotNull(System.getenv("FOXY_IOS"), System.getProperty("user.home") + "/Desktop/Foxy")
            .map { File(it, "Foxy/FoxyWebView.swift") }.firstOrNull { it.isFile }
        assumeTrue("the iOS repository is not beside this one", ios != null)
        val swift = ios!!.readText()
        val body = swift.substringAfter("static let noFrames = \"\"\"\n").substringBefore("\n    \"\"\"")
        val iosLines = body.split('\n').map { it.trim().replace("\\\\", "\\") }.filter { it.isNotEmpty() }
        val here = guard.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val missing = iosLines.filter { it !in here }
        assertEquals(listOf(
            "var getProto = Object.getPrototypeOf;",
            "var FRAMES = 'iframe,frame,object,embed';",
            "var isFrame = { __proto__: null, iframe: 1, frame: 1, object: 1, embed: 1 };",
            "var frameProtos = [], frameKinds = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement'];",
            "var FP0 = frameProtos[0], FP1 = frameProtos[1], FP2 = frameProtos[2], FP3 = frameProtos[3];",
            "if (isFrame[name] === 1 || pr === FP0 || pr === FP1 || pr === FP2 || pr === FP3) out(el);",
            "var r = apply(orig, this, arguments);",
            "var answers = [[DP, 'parseFromString', null], [RG, 'createContextualFragment', null],",
            "var kinds = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement'];",
        ), missing)
    }

    /**
     * The frame guards stay a second layer under noFrames (review of android-frame-guard, L1): with every contentWindow
     * answering null, their load handler finds the frame it heard among the window's frames by frameElement, with getters
     * taken before the page runs. Proved in Chromium by no-frames-chromium.test.js ("second layer").
     */
    @Test
    fun theFrameGuardsFindAFrameWithoutContentWindow() {
        val g = Scripts.noWebRTC
        assertTrue(g.contains("var countGet = (getDesc(window, 'length') || {}).get, ownerGet = (getDesc(window, 'frameElement') || {}).get;"))
        assertTrue(g.contains("if (c && apply(ownerGet, c, []) === el) return c;"))
        assertTrue(g.contains("try { strip(windowFor(w, t, tag)); } catch (x) {}"))
        // taken with the other built-ins, before the guard can be reached
        assertTrue(g.substringBefore("function strip").contains("ownerGet = (getDesc(window, 'frameElement') || {}).get"))
    }

    @Test
    fun webHostInstallsItFirstInEveryFrameOfEveryOrigin() {
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        val installs = Regex("""WebViewCompat\.addDocumentStartJavaScript\(view,\s*([A-Za-z.]+)""").findAll(src).map { it.groupValues[1] }.toList()
        assertEquals("Scripts.noFrames", installs.first())
        assertTrue(src.contains("WebViewCompat.addDocumentStartJavaScript(view, Scripts.noFrames, setOf(\"*\"))"))
        // the frame guards (carrying the paste guard) after it: their contentWindow wrap is then a no-op, its null stays
        assertTrue(installs.indexOf("PagePasteGuard.script") > 0)
    }

    @Test
    fun aFramesDocumentIsRefusedNatively() {
        // the main frame's page loads
        assertFalse(WebHost.framesDocument(true, "/assets/web/index.html", "text/html,application/xhtml+xml"))
        // a frame's page, by its path or by what it asks for, is refused
        assertTrue(WebHost.framesDocument(false, "/assets/web/index.html", null))
        assertTrue(WebHost.framesDocument(false, "/assets/web/INDEX.HTM", "*/*"))
        assertTrue(WebHost.framesDocument(false, "/assets/web/x.xhtml", null))
        assertTrue(WebHost.framesDocument(false, "/assets/web/", null))
        assertTrue(WebHost.framesDocument(false, "/assets/web/img/card.svg", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"))
        assertTrue(WebHost.framesDocument(false, "/assets/web/foxy-fur.webp", " TEXT/HTML"))
        // what the page asks for itself goes on: scripts, images, fonts, the store's script
        assertFalse(WebHost.framesDocument(false, "/assets/web/foxy-wallet.js", "*/*"))
        assertFalse(WebHost.framesDocument(false, "/assets/web/img/card.svg", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8"))
        assertFalse(WebHost.framesDocument(false, "/assets/web/satsymbol.woff2", null))
        assertFalse(WebHost.framesDocument(false, "/assets/web/.store.js", "*/*"))
        assertFalse(WebHost.framesDocument(false, null, null))
    }

    /** The attacks, in jsdom (conformance/test/no-frames.test.js). Skipped where node or the conformance packages are not there. */
    @Test
    fun theAttacksKeepNoFrameInJsdom() {
        val conformance = TestSupport.contract.parentFile
        val path = (System.getenv("PATH") ?: "").split(File.pathSeparator) + listOf("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin")
        val node = path.map { File(it, "node") }.firstOrNull { it.canExecute() }
        assumeTrue("node is needed to run the page script", node != null)
        assumeTrue("the conformance packages are not installed (cd conformance && npm ci)", File(conformance, "node_modules/jsdom").isDirectory)
        val out = File.createTempFile("noframes", ".txt").apply { deleteOnExit() }
        val p = ProcessBuilder(node!!.path, "--test", "--test-reporter=tap", "test/no-frames.test.js")
            .directory(conformance).redirectErrorStream(true).redirectOutput(out).start()
        assertTrue("node answered in time", p.waitFor(240, TimeUnit.SECONDS))
        val said = out.readText()
        assertEquals(said.takeLast(4000), 0, p.exitValue())
        assertTrue(said.takeLast(4000), Regex("""# fail 0""").containsMatchIn(said))
    }
}
