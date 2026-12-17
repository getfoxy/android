package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.bridge.FoxyBridge
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class DiagnosticsTest {
    private fun tempDir(): File = File.createTempFile("foxy-diag-", "").apply {
        delete()
        mkdirs()
    }

    private fun makeDiag(dir: File, nowMs: () -> Long = { 1_700_000_000_000L }, torUp: () -> Boolean = { true }): Pair<Diagnostics, MutableList<ByteArray>> {
        val sent = ArrayList<ByteArray>()
        val env = Diagnostics.Env(
            enabled = true,
            build = "35",
            ios = "15",
            phone = "simulator",
            network = { "wifi" },
            torUp = torUp,
            nowMs = nowMs,
            platform = "android",
        )
        val d = Diagnostics(dir, env) { _, body, _, _, done ->
            sent.add(body)
            done(Diagnostics.Outcome.TOOK)
        }
        return d to sent
    }

    @Test
    fun envelopeAndBatchCarryPlatformAndroidAndValidPow() {
        val dir = tempDir()
        try {
            var now = 1_700_000_000_000L
            val (d, sent) = makeDiag(dir, nowMs = { now })
            d.markSeen()
            assertTrue(d.record(mapOf("step" to "mint.swap", "ms" to 5635, "outcome" to "ok", "mint" to "minibits", "code" to "http.200")))

            val envMap = Json.parse(d.envelopeText) as Map<*, *>
            assertEquals("android", envMap["platform"])
            assertEquals("35", envMap["build"])
            assertEquals("15", envMap["ios"])
            assertEquals("simulator", envMap["phone"])
            assertEquals(1.0, envMap["v"])

            // Advance 7 hours so event is due
            now += 7L * 3_600_000L
            var flushed = false
            d.flushIfDue { flushed = it }
            assertTrue(flushed)
            assertEquals(1, sent.size)
            val body = sent[0]
            assertEquals(Diagnostics.SMALL_BLOCK, body.size)

            val parsed = Json.parse(String(body, Charsets.UTF_8)) as Map<*, *>
            assertEquals("android", parsed["platform"])
            assertEquals(1.0, parsed["v"])
            val batchId = parsed["batch"] as String
            val pow = parsed["pow"] as String
            val digest = MessageDigest.getInstance("SHA-256").digest("foxy-beta-1:$batchId:$pow".toByteArray(Charsets.UTF_8))
            assertTrue(Diagnostics.leadingZeroBits(digest) >= Diagnostics.POW_BITS)

            val events = parsed["events"] as List<*>
            assertEquals(1, events.size)
            val ev = events[0] as Map<*, *>
            assertEquals("mint.swap", ev["step"])
            assertEquals(5600.0, ev["ms"]) // rounded to 2 sig figs
            assertEquals("minibits", ev["mint"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun schemaRefusesUnknownFieldsStepsAndFreeText() {
        val dir = tempDir()
        try {
            val (d, _) = makeDiag(dir)
            // Before markSeen: refused
            assertFalse(d.record(mapOf("step" to "mint.swap", "ms" to 100, "outcome" to "ok")))

            d.markSeen()
            // Unknown field -> dropped
            assertFalse(d.record(mapOf("step" to "mint.swap", "ms" to 100, "outcome" to "ok", "amount" to 500)))
            // Unknown step -> dropped
            assertFalse(d.record(mapOf("step" to "free.text", "ms" to 100, "outcome" to "ok")))
            // Unknown mint -> dropped
            assertFalse(d.record(mapOf("step" to "mint.swap", "ms" to 100, "outcome" to "ok", "mint" to "evil.example")))
            // Unknown code -> dropped
            assertFalse(d.record(mapOf("step" to "mint.swap", "ms" to 100, "outcome" to "ok", "code" to "invoice lnbc1...")))
            assertEquals(0, d.waiting.size)

            // Long step > 10s uses logBandMs
            assertTrue(d.record(mapOf("step" to "receive.ln", "ms" to 34_000, "outcome" to "ok")))
            assertEquals(20_000, d.waiting.single().ms)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bridgeBetaStepAndBetaReportsWorkEndToEnd() {
        val dir = tempDir()
        try {
            val (d, _) = makeDiag(dir)
            val host = FakeHost()
            val bridge = FoxyBridge(
                host = host,
                seedEnvironment = { error("no seed") as SeedEnvironment },
                seedExecutor = { it.run() },
                isDebug = true,
                diagnostics = { d },
                diagnosticsExecutor = { it.run() },
            )

            fun replyText(id: String): String {
                val js = host.evaluated.last { it.contains("_scanResult(\"$id\",") }
                val args = js.substringAfter("_scanResult(").substringBeforeLast(")")
                val list = Json.parse("[$args]") as List<*>
                return list[1] as String
            }

            bridge.onMessage(Json.write(mapOf("action" to "betaReports", "id" to "1", "op" to "seen")), true, FoxyBridge.ORIGIN)
            val stateAfterSeen = Json.parse(replyText("1")) as Map<*, *>
            assertEquals(true, stateAfterSeen["beta"])
            assertEquals(true, stateAfterSeen["on"])
            assertEquals(true, stateAfterSeen["seen"])

            bridge.onMessage(Json.write(mapOf("action" to "betaStep", "id" to "2", "step" to "app.launch.home", "ms" to 420, "outcome" to "ok")), true, FoxyBridge.ORIGIN)
            assertEquals("queued", replyText("2"))
            assertEquals(1, d.waiting.size)

            bridge.onMessage(Json.write(mapOf("action" to "betaReports", "id" to "3", "op" to "off")), true, FoxyBridge.ORIGIN)
            val stateAfterOff = Json.parse(replyText("3")) as Map<*, *>
            assertEquals(false, stateAfterOff["on"])
            assertEquals(0.0, stateAfterOff["count"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun destinationUrlAcceptsOnlyV3OnionOnPort80PathR() {
        assertNotNull(Diagnostics.destinationURL(Diagnostics.DESTINATION))
        assertNull(Diagnostics.destinationURL("https://example.com/r"))
        assertNull(Diagnostics.destinationURL("http://x27dyh5ij5keg2vyp4nom7e3k4rxn62ne7tscxvw2qbsb7rikxbcjiid.onion/other"))
        assertNull(Diagnostics.destinationURL("http://short.onion/r"))
    }
}
