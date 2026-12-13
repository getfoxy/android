package io.islandbitcoin.foxy.debug

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

/**
 * Foxy seal v1 (debug/FoxySeal.kt), held to FoxyOps' shared vectors (fixtures/foxy-seal-v1.json, the part iOS's
 * HelpTeamTests.swift reads): every seal made again byte for byte from its fixed randomness, opened by each recipient, and
 * each refusal refused with iOS's words; and the audit M20 rules. Fails at 31e766e (no FoxySeal on Android).
 */
class FoxySealTest {
    @Suppress("UNCHECKED_CAST")
    private val v = TestSupport.fixture("foxy-seal-v1.json") as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private val keys = v["keys"] as Map<String, Map<String, String>>

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun sk(who: String) = hex(keys.getValue(who).getValue("sk"))
    private fun pk(who: String) = hex(keys.getValue(who).getValue("pk"))

    @Suppress("UNCHECKED_CAST")
    private val seals = v["seals"] as List<Map<String, Any?>>

    @Test
    fun theKeysAndTheirIdsAreTheVectors() {
        for ((who, k) in keys) {
            assertEquals(who, k["pk"], ProblemReports.hex(FoxySeal.publicKey(sk(who))))
            assertEquals(who, k["id"], ProblemReports.hex(FoxySeal.keyId(pk(who))))
        }
    }

    @Test
    fun everySealIsMadeAgainByteForByte() {
        for (s in seals) {
            val name = s["name"] as String
            @Suppress("UNCHECKED_CAST")
            val body = hex((s["body"] as Map<String, String>).getValue("hex"))
            @Suppress("UNCHECKED_CAST")
            val recipients = (s["recipients"] as List<String>).map { pk(it) }
            @Suppress("UNCHECKED_CAST")
            val eph = (s["ephemeral"] as List<String>).map { hex(it) }
            val sealed = FoxySeal.sealForVectors(
                s["kind"] as String, body, recipients,
                senderPrivateKey = (s["sender"] as String?)?.let { sk(it) },
                context = (s["context"] as String?)?.let { hex(it) },
                fixed = FoxySeal.Testing(hex(s["cek"] as String), eph),
            )
            assertEquals(name, s["sealed"], ProblemReports.hex(sealed))
            assertEquals(name, (s["sealed_length"] as Double).toInt(), sealed.size)
            assertEquals(name, s["sealed_sha256"], ProblemReports.hex(MessageDigest.getInstance("SHA-256").digest(sealed)))
            assertEquals(name, s["body_sha256"], ProblemReports.hex(MessageDigest.getInstance("SHA-256").digest(body)))
        }
    }

    @Test
    fun everySealOpensForEachOfItsRecipients() {
        for (s in seals) {
            val name = s["name"] as String
            @Suppress("UNCHECKED_CAST")
            val body = hex((s["body"] as Map<String, String>).getValue("hex"))
            val ctx = (s["context"] as String?)?.let { hex(it) }
            val senders = (s["sender"] as String?)?.let { listOf(pk(it)) }
            @Suppress("UNCHECKED_CAST")
            for (who in s["open_with"] as List<String>) {
                assertArrayEquals("$name opens with $who", body,
                    FoxySeal.open(hex(s["sealed"] as String), s["kind"] as String, sk(who), senders, ctx))
            }
            if (ctx != null) {
                // bound to its context: not opened as another's, nor with none
                expect("not opened") { FoxySeal.open(hex(s["sealed"] as String), s["kind"] as String, sk("main"), null, ctx + byteArrayOf(1)) }
                expect("not opened") { FoxySeal.open(hex(s["sealed"] as String), s["kind"] as String, sk("main")) }
            }
        }
    }

    @Test
    fun everyRefusalIsRefusedWithItsWords() {
        @Suppress("UNCHECKED_CAST")
        for (r in v["refusals"] as List<Map<String, String>>) {
            expect(r.getValue("error")) { FoxySeal.open(hex(r.getValue("sealed")), r.getValue("kind"), sk(r.getValue("open_with"))) }
        }
    }

    @Test
    fun whatItSealsOpensAndNothingIsReadable() {
        val body = "{\"case\":\"FX-7K3Q9P\",\"ok\":true}".toByteArray()
        val sealed = FoxySeal.seal("problem", body, listOf(pk("main"), pk("spare")), context = "foxy-answer-1:FX-7K3Q9P".toByteArray())
        assertEquals(FoxySeal.bucket(body.size), FoxySeal.inspect(sealed).bucket)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("FX-7K3Q9P"))
        assertArrayEquals(body, FoxySeal.open(sealed, "problem", sk("spare"), context = "foxy-answer-1:FX-7K3Q9P".toByteArray()))
        expect("not for this key") { FoxySeal.open(sealed, "problem", sk("outsider"), context = "foxy-answer-1:FX-7K3Q9P".toByteArray()) }
        // two seals of one body never match: a fresh content key and fresh ephemeral keys each time
        assertFalse(sealed.contentEquals(FoxySeal.seal("problem", body, listOf(pk("main"), pk("spare")), context = "foxy-answer-1:FX-7K3Q9P".toByteArray())))
    }

    /** Audit M20: a key ID only of a 32-byte key, HKDF-Expand at most 8,160 bytes, the commitment compared in constant time. */
    @Test
    fun theAuditM20Rules() {
        for (n in listOf(0, 31, 33, 65)) {
            try {
                FoxySeal.keyId(ByteArray(n))
                fail("a key ID of $n bytes")
            } catch (e: IllegalArgumentException) {
            }
        }
        assertEquals(8160, FoxySeal.expand(ByteArray(32) { 1 }, ByteArray(0), 8160).size)
        try {
            FoxySeal.expand(ByteArray(32) { 1 }, ByteArray(0), 8161)
            fail("HKDF-Expand past 255 blocks")
        } catch (e: IllegalArgumentException) {
        }
        assertTrue(FoxySeal.constantTimeEqual(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(FoxySeal.constantTimeEqual(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(FoxySeal.constantTimeEqual(byteArrayOf(1, 2, 3), byteArrayOf(1, 2)))
        // and a sender key of another length is left out, never given a key ID (open's `senders`)
        val s = seals.first { it["sender"] != null }
        expect("unknown sender") { FoxySeal.open(hex(s["sealed"] as String), "reply", sk("phone"), listOf(ByteArray(31), ByteArray(33))) }
    }

    @Test
    fun aLowOrderKeyIsRefused() {
        // the all-zero point: its shared secret is all zero (RFC 9180 7.1.4)
        expect("bad public key") { FoxySeal.seal("problem", ByteArray(1), listOf(ByteArray(32))) }
    }

    private fun expect(code: String, work: () -> Unit) {
        try {
            work()
            fail("expected $code")
        } catch (e: FoxySealError) {
            assertEquals(code, e.code)
        }
    }
}
