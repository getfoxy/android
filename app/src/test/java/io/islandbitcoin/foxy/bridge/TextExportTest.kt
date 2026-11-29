package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.concurrent.Executor

/**
 * `exportText` (Build 26): TextExport.swift's rules (TextExportTests:
 * testTheNameSaysWhatItIsAndTheDayAndNothingElse, testNothingEmptyOrBoundlessIsExported),
 * and the bridge's answers in iOS's order (FoxyBridge.swift `presentTextExport`):
 * nothing to show it on, nothing to save, then what the person did in the save
 * screen. Never the clipboard. The save screen itself (the storage access
 * framework) needs a phone: docs/DEVICE-TESTS.md.
 */
class TextExportTest {
    private val host = FakeHost()
    private val dir = TestSupport.tempDir("export")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent },
        seedPresent = { false },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
    )
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)
    private var ids = 0

    private fun export(text: Any?, label: Any? = "unclaimed tokens"): Pair<String?, String?> {
        val id = "x" + ids++
        bridge.onMessage(Json.write(mapOf("action" to "exportText", "id" to id, "text" to text, "label" to label)), true, FoxyBridge.ORIGIN)
        @Suppress("UNCHECKED_CAST")
        return host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
            Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        }.last { it[0] == id }.let { it[1] to it[2] }
    }

    @Test
    fun theNameSaysWhatItIsAndTheDayAndNothingElse() {
        val day = Date(1_778_000_000_000L) // 2026-05-05 UTC
        assertEquals("Foxy unclaimed tokens 2026-05-05.txt", TextExport.fileName("unclaimed tokens", day))
        assertEquals("Foxy tokens 2026-05-05.txt", TextExport.fileName("  ../tokens/: ", day))
        assertEquals("Foxy export 2026-05-05.txt", TextExport.fileName("../\u0000\n", day))
        assertEquals("Foxy export 2026-05-05.txt", TextExport.fileName("", day))
        assertEquals("letters of any script and numbers stay", "Foxy fichas café ½ 2026-05-05.txt", TextExport.fileName("fichas café ½", day))
    }

    @Test
    fun nothingEmptyOrBoundlessIsExported() {
        assertEquals(TextExport.Refusal.EMPTY, TextExport.check(""))
        assertEquals(TextExport.Refusal.EMPTY, TextExport.check(" \n\t "))
        assertEquals(null, TextExport.check("cashuB"))
        assertEquals(null, TextExport.check("a".repeat(TextExport.MAX_CHARACTERS)))
        assertEquals(TextExport.Refusal.TOO_LONG, TextExport.check("a".repeat(TextExport.MAX_CHARACTERS + 1)))
    }

    @Test
    fun theBridgeAnswersInIOSsOrderAndNeverTouchesTheClipboard() {
        assertTrue("exportText" in FoxyBridge.P3_ACTIONS)
        // nothing to show it on comes first, even for an empty text
        host.exportShows = false
        assertEquals(null to TextExport.NO_SHEET, export(""))
        assertEquals(null to TextExport.NO_SHEET, export("cashuBtoken"))
        host.exportShows = true
        assertEquals(null to TextExport.NOTHING, export("   "))
        assertEquals(null to TextExport.NOTHING, export(5))
        assertTrue("nothing asked of the host for a refusal", host.exports.isEmpty())
        assertEquals("saved" to null, export("cashuBtoken"))
        val (name, text) = host.exports.single()
        assertTrue(name, name.startsWith("Foxy unclaimed tokens ") && name.endsWith(".txt"))
        assertEquals("cashuBtoken", text)
        host.exportAnswer = "cancelled" to null
        assertEquals("cancelled" to null, export("cashuBtoken", label = null))
        assertTrue("no label is an export", host.exports.last().first.startsWith("Foxy export "))
        host.exportAnswer = null to TextExport.BUSY
        assertEquals(null to TextExport.BUSY, export("cashuBtoken"))
        host.exportAnswer = null to TextExport.NOT_WRITTEN
        assertEquals(null to TextExport.NOT_WRITTEN, export("cashuBtoken"))
        assertTrue("never the clipboard", host.copies.isEmpty())
    }

    /** iOS 438a52c6 (F8): an export asked for just before Foxy went to the background is never shown after it. */
    @Test
    fun anExportAskedBeforeTheBackgroundIsNotShownAfterIt() {
        host.exportShows = true
        host.front = false
        assertEquals("cancelled" to null, export("cashuBtoken"))
        assertTrue("no save screen", host.exports.isEmpty())
        host.front = true
        assertEquals("saved" to null, export("cashuBtoken"))
    }

    @Test
    fun theLabelIsBoundedAndKeepsNoDirectionOrFormatCharacter() {
        val day = Date(0)
        assertEquals("Foxy " + "a".repeat(TextExport.LABEL_MOST) + " 1970-01-01.txt", TextExport.fileName("a".repeat(10_000), day))
        assertEquals(64, TextExport.LABEL_MOST)
        // counted after what a name does not keep is taken out
        assertEquals("Foxy " + "b".repeat(64) + " 1970-01-01.txt", TextExport.fileName("/".repeat(100) + "b".repeat(100), day))
        // right-to-left override, zero-width joiner, a byte-order mark, control characters
        assertEquals("Foxy tokens txt 1970-01-01.txt", TextExport.fileName("tokens\u202E\u200D\uFEFF\u0000\n txt", day))
    }
}
