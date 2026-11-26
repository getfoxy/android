package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PERF-APP-11: a batch derived with one HMAC for the whole call (keyed again
 * for each BIP-32 child, keyed once with the seed for a version 01 keyset) is
 * what each counter derived alone is, byte for byte, at the restore's batch of
 * 100, and the time a batch takes is printed for the report.
 */
class NUT13ReuseTest {
    @Suppress("UNCHECKED_CAST")
    private fun obj(v: Any?) = v as Map<String, Any?>

    @Test
    fun aBatchIsEachCounterAloneForBothKeysetVersions() {
        val vectors = obj(TestSupport.fixture("nut13-vectors.json"))
        val seed = NUT13.seed(vectors["mnemonic"] as String)
        for (keysetId in obj(vectors["keysets"]).keys) {
            val batch = NUT13.derive(seed, keysetId, 37, 100)
            for (k in 0 until 100) {
                val one = NUT13.derive(seed, keysetId, 37L + k, 1).single()
                assertEquals("$keysetId secret at ${37 + k}", Bytes.hex(one.secret), Bytes.hex(batch[k].secret))
                assertEquals("$keysetId blinding factor at ${37 + k}", Bytes.hex(one.blindingFactor), Bytes.hex(batch[k].blindingFactor))
            }
            // and, for 01, as hmacPair makes it with a fresh HMAC of its own
            if (keysetId.startsWith("01")) {
                val alone = NUT13.hmacPair(seed, Bytes.fromHex(keysetId)!!, 42)
                assertEquals(Bytes.hex(alone.secret), Bytes.hex(batch[5].secret))
                assertEquals(Bytes.hex(alone.blindingFactor), Bytes.hex(batch[5].blindingFactor))
            }
            val t0 = System.nanoTime()
            NUT13.derive(seed, keysetId, 0, 100)
            println("[bench] NUT-13 $keysetId: 100 counters in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
    }
}
