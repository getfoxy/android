package io.islandbitcoin.foxy.r3probe

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.ClipboardFilter
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.bridge.PageHost
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.web.PhraseInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

/** Outside audit #3, Part B: fail-first probes for MEDIUM 7, 8, 9 and the UI LOWs (ver-ui, 2026-12-12, at 4fd3538). */
class R3UiProbeTest {
    private val dir = TestSupport.tempDir("r3ui")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val host = FakeHost()
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, false, clock = { 1_000_000L })
    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)
    private fun main() = File("src/main/java/io/islandbitcoin/foxy/MainActivity.kt").readText()

    // MEDIUM 8: previewStart / scan queued before a trip to the background run after it
    @Test
    fun m8_aPreviewStartQueuedBeforeFoxyWentAwayDoesNotBindTheCamera() {
        host.holdPosts = true
        send("""{"action":"previewStart","id":"p","x":20,"y":400,"w":300,"h":200}""")
        host.front = false // onStop ran first: FOXY IS LOCKED is what the page shows on the way back
        host.runPosts()
        assertTrue("camera pane shown while away: ${host.previews}", host.previews.isEmpty())
    }

    @Test
    fun m8_aScanQueuedBeforeFoxyWentAwayDoesNotOpenTheScanner() {
        host.holdPosts = true
        send("""{"action":"scan","id":"s","prompt":"x"}""")
        host.front = false
        host.runPosts()
        assertTrue("scanner opened while away: ${host.scans.size} time(s)", host.scans.isEmpty())
    }

    // MEDIUM 7: FRESH_TASK forwards the external intent; the per-question waiting lists jam on a launcher throw
    @Test
    fun m7_freshTaskStartsAFreshExplicitIntentNotACopyOfTheCallers() {
        val block = main().substringAfter("QuestionLeft.Act.FRESH_TASK ->").substringBefore("QuestionLeft.Act.CLEAR_ABOVE")
        assertFalse("the caller's intent (flags, data, clipData, extras) is copied", "Intent(intent" in block)
    }

    @Test
    fun m7_aLauncherThatThrowsLeavesNoOneWaitingOnTheQuestion() {
        val m = main()
        for (q in listOf("camera", "notifications", "bluetooth")) {
            val body = m.substringAfter("override fun $q(").substringBefore("\n    }\n")
            assertTrue("$q(): a throwing launch leaves ${q}Asked non-empty (no catch clears it)", "${q}Asked.clear()" in body || "${q}Asked.remove" in body)
        }
    }

    @Test
    fun m7_theIntentExtrasAreReadSafely() {
        val create = main().substringAfter("override fun onCreate(").substringBefore("splash.setKeepOnScreenCondition")
        assertTrue("getBooleanExtra(CLEANED) unguarded: a bad Parcelable extra crashes onCreate on API 30-32", "BadParcelableException" in create || "safeExtras" in create)
        // (builder) the intent is replaced by a readable one before any read past FLAG_SECURE, and every read is guarded
        val m = main()
        assertTrue("onCreate replaces an unreadable intent", "intent = readable(intent)" in create)
        val readable = m.substringAfter("private fun readable(").substringBefore("private fun string(")
        assertTrue("readable() catches BadParcelableException and falls back to an empty Intent",
            "catch (e: android.os.BadParcelableException)" in readable && "catch (e: RuntimeException)" in readable && "Intent()" in readable)
        assertFalse("no unguarded extra read is left", Regex("""intent\??\.get(String|Boolean)Extra""").containsMatchIn(m))
    }

    // MEDIUM 9
    @Test
    fun m9_thePageWebViewOptsOutOfAutofillAndContentCapture() {
        val v = File("src/main/java/io/islandbitcoin/foxy/web/QuietKeyboardWebView.kt").readText() +
            File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertTrue("no autofill opt-out", "IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS" in v)
        assertTrue("no content-capture opt-out", "IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS" in v)
    }

    // LOW: SHORTEST is measured before NFKC, which can lengthen the text
    @Test
    fun low_aPhraseWrittenInLigaturesShorterThanShortestIsStillRefused() {
        val t = "ﬁt ﬁx ﬂy ﬁle ﬁlm ﬁne ﬂag ﬂat ﬂee ﬁnd"
        assertTrue(t.length < PhraseInput.SHORTEST)
        assertTrue("the clipboard rule holds it a phrase", ClipboardFilter.holdsSeedPhrase(t, TestSupport.wordlist))
        assertTrue("the keyboard's path passes it", PhraseInput.refuses(t, TestSupport.wordlist))
    }

    // LOW: NameField's 300 ms raise outlives the page
    @Test
    fun low_theNameFieldRaiseDoesNotOutliveThePage() {
        send("""{"action":"nameFieldStart","id":"n","x":24,"y":200,"w":300,"h":40,"bx":16,"by":190,"bw":320,"bh":60,"max":24}""")
        bridge.pageGone() // the page's process ended (WebHost.recreate): a new WebView comes up in its place
        val due = host.later.toList(); host.later.clear(); due.forEach { it.second.run() }
        assertEquals("the keyboard raised for the page made again", 0, host.keyboardRaised)
    }

    // LOW: exportText's answer outlives the page
    @Test
    fun low_anExportAnsweredAfterThePageWentIsNotAnsweredToTheNextPage() {
        var held: ((String?, String?) -> Unit)? = null
        val h = object : PageHost by host {
            override fun exportReady() = true
            override fun exportText(name: String, text: String, done: (String?, String?) -> Unit) { held = done }
        }
        val b = FoxyBridge(h, { env }, Executor { it.run() }, false, clock = { 1_000_000L })
        b.onMessage(Json.write(mapOf("action" to "exportText", "id" to "x0", "text" to "cashuBtoken", "label" to "t")), true, FoxyBridge.ORIGIN)
        b.pageGone()
        val before = host.evaluated.size
        held!!("saved", null)
        assertTrue("the gone page's answer evaluated into whatever page is up now: ${host.evaluated.drop(before)}",
            host.evaluated.drop(before).none { it.contains("\"x0\"") })
    }
}
