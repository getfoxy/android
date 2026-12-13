package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * belongTo's table against iOS's own: fixtures/seed-order-vectors.json, written by tools/seed-order-vectors/generate.sh
 * from getfoxy/iOS's CounterStore.swift at the commit in core/PIN, compiled unchanged. Each case builds the same folder
 * here (the record of some kind naming some files, those files set aside under some naming and stamp, other set-asides,
 * files written again after the record, a reach), asks belongTo with the same tag, and must come to what iOS came to:
 * the same refusal, counter, index, quote keys' index, reach, record tag and names (stamps as S).
 */
@Suppress("UNCHECKED_CAST")
class SeedOrderVectorsTest {
    private val v = TestSupport.fixture("seed-order-vectors.json") as Map<String, Any?>
    private val ks = v["ks"] as String
    private val tags = v["tags"] as Map<String, String>

    private fun write(o: Map<String, Any?>, f: File) = AtomicWrite.write(f, Json.write(o).toByteArray(Charsets.UTF_8))
    private fun pause() = Thread.sleep(4)

    @Test
    fun theSourceIsThePinnedCommit() {
        val pinned = TestSupport.core.resolve("PIN").readLines().first { it.startsWith("commit=") }.removePrefix("commit=")
        assertTrue(v["source"] as String, (v["source"] as String).endsWith(pinned))
    }

    @Test
    fun everyCaseComesToWhatIosCameTo() {
        val cases = v["cases"] as List<Map<String, Any?>>
        assertTrue(cases.size > 300)
        val root = TestSupport.tempDir("seed-order-vectors")
        try {
            for ((i, c) in cases.withIndex()) {
                val dir = File(root, "$i").apply { mkdirs() }
                val record = c["record"] as String
                val r = c["R"] as String
                val use = c["use"] as String
                val named = c["named"] as List<String>
                val move = c["move"] as String
                val rewrite = c["rewrite"] as String
                val extra = c["extra"] as String
                val counterFile = File(dir, CounterStore.FILE_NAME)
                val indexFile = File(dir, CounterStore.P2PK_FILE_NAME)
                val seedFile = File(dir, CounterStore.SEED_FILE_NAME)
                write(mapOf(ks to 5000L), counterFile)
                write(mapOf("next" to 10L, "quote" to 50L), indexFile)
                pause()
                when (record) {
                    "malformed" -> seedFile.writeText("not json")
                    "first" -> write(mapOf("seed" to tags[r]), seedFile)
                    "empty" -> write(mapOf("seed" to tags[r], "files" to emptyMap<String, String>()), seedFile)
                    "record" -> {
                        val files = HashMap<String, String>()
                        if ("counters" in named) files[CounterStore.FILE_NAME] = CounterStore.fingerprint(counterFile)!!
                        if ("index" in named) files[CounterStore.P2PK_FILE_NAME] = CounterStore.fingerprint(indexFile)!!
                        write(mapOf("seed" to tags[r], "files" to files), seedFile)
                    }
                }
                pause()
                val recSec = CounterStore.mtime(seedFile)?.seconds ?: (System.currentTimeMillis() / 1000)
                val nowSec = System.currentTimeMillis() / 1000
                if (move != "none") {
                    for (f in named) {
                        val from = if (f == "counters") counterFile else indexFile
                        val prefix = if (f == "counters") "foxy-counters.replaced." else "foxy-p2pk.replaced."
                        val name = when (move) {
                            "untagged-now" -> "$prefix$recSec.json"
                            "untagged-before" -> "$prefix${recSec - 5000}.json"
                            "untagged-future" -> "$prefix${nowSec + 3 * 86400}.json"
                            "tagged-R" -> "$prefix$recSec.${tags[r]}.json"
                            else -> "$prefix$recSec.unknown.json"
                        }
                        assertTrue(from.renameTo(File(dir, name)))
                    }
                }
                when (extra) {
                    "untagged-now-other" -> write(mapOf(ks to 7000L), File(dir, "foxy-counters.replaced.${recSec + 1}.json"))
                    "tagged-use" -> {
                        write(mapOf(ks to 6000L), File(dir, "foxy-counters.replaced.100.${tags[use]}.json"))
                        write(mapOf("next" to 30L, "quote" to 70L), File(dir, "foxy-p2pk.replaced.100.${tags[use]}.json"))
                    }
                }
                pause()
                if (rewrite == "counters" || rewrite == "both") write(mapOf(ks to 900L), counterFile)
                if (rewrite == "index" || rewrite == "both") write(mapOf("next" to 3L), indexFile)
                if (c["reachWanted"] == true) write(mapOf(CounterRules.slot(ks)!! to 20000L), File(dir, CounterStore.REACH_FILE_NAME))
                val refused = try {
                    CounterStore(dir).belongTo(tags.getValue(use))
                    null
                } catch (e: CounterStore.Failure) {
                    e.text
                }
                val fresh = CounterStore(dir)
                val label = "case $i $c"
                assertEquals(label, c["refused"], refused)
                assertEquals(label, (c["counter"] as Double?)?.toLong(), try { fresh.next(ks) } catch (e: CounterStore.Failure) { null })
                assertEquals(label, (c["index"] as Double?)?.toLong(), try { fresh.p2pkNext() } catch (e: CounterStore.Failure) { null })
                assertEquals(label, (c["quote"] as Double?)?.toLong(), try { fresh.p2pkQuoteNext() } catch (e: CounterStore.Failure) { null })
                assertEquals(label, (c["reach"] as Double).toLong(), fresh.reach(ks))
                val tag = try { fresh.seedTag() } catch (e: CounterStore.Failure) { null }
                assertEquals(label, c["seedTag"], tag?.let { t -> tags.entries.firstOrNull { it.value == t }?.key ?: t })
                val names = (dir.list() ?: emptyArray()).filter { !it.startsWith(".") && it != CounterStore.SEED_FILE_NAME }.map { n ->
                    var s = n
                    for ((k, t) in tags) s = s.replace(t, k)
                    s.replace(Regex("\\.[0-9]+\\."), ".S.")
                }.sorted()
                assertEquals(label, c["names"], names)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
