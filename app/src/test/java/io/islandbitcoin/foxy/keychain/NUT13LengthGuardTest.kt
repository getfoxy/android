package io.islandbitcoin.foxy.keychain

import fr.acinq.secp256k1.Secp256k1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * iOS 9b291834 (red team FSV-H3, FSV-L2), ported from NUT13LengthGuardTests.swift. On iOS a key that was not 32 bytes was
 * read or written past its end by libsecp256k1. Here BIP-32's two helpers refuse it as invalid before anything is copied,
 * and the library under the Ecash ID's helpers (secp256k1-kmp) refuses a wrong length itself, which CashuID turns into
 * its own failure: this test holds that.
 */
class NUT13LengthGuardTest {
    private val one = ByteArray(31) + byteArrayOf(1)

    private fun invalid(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what: not refused")
        } catch (e: NUT13.Failure.InvalidKey) {
        }
    }

    @Test
    fun bip32sHelpersRefuseAKeyThatIsNot32Bytes() {
        for (bad in listOf(ByteArray(0), one.copyOf(16), one.copyOf(31), one + byteArrayOf(0))) {
            invalid("publicKey ${bad.size}") { NUT13.publicKey(bad) }
            invalid("child key ${bad.size}") { NUT13.child(NUT13.ExtendedKey(bad, one.copyOf()), 0) }
            invalid("child key hardened ${bad.size}") { NUT13.child(NUT13.ExtendedKey(bad, one.copyOf()), 0x8000_0000L) }
            invalid("child chain ${bad.size}") { NUT13.child(NUT13.ExtendedKey(one.copyOf(), bad), 0) }
        }
        // a public key handed to `child` is 33 bytes or it is refused
        invalid("child point") { NUT13.child(NUT13.ExtendedKey(one.copyOf(), one.copyOf()), 0, byteArrayOf(2) + one.copyOf(16)) }
    }

    @Test
    fun theLibraryRefusesAWrongLengthItself() {
        for (bad in listOf(ByteArray(0), one.copyOf(16), one.copyOf(31), one + byteArrayOf(0))) {
            val tries = listOf<Pair<String, () -> Unit>>(
                "pubkeyCreate" to { Secp256k1.pubkeyCreate(bad) },
                "privKeyNegate" to { Secp256k1.privKeyNegate(bad) },
                "privKeyTweakAdd a" to { Secp256k1.privKeyTweakAdd(bad, one) },
                "privKeyTweakAdd b" to { Secp256k1.privKeyTweakAdd(one.copyOf(), bad) },
                "signSchnorr" to { Secp256k1.signSchnorr(one, bad, ByteArray(32)) },
            )
            for ((what, call) in tries) {
                val refused = try {
                    call()
                    false
                } catch (e: Exception) {
                    true
                }
                assertTrue("$what ${bad.size}", refused)
            }
        }
    }

    @Test
    fun thirtyTwoBytesStillWork() {
        assertEquals("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798", Bytes.hex(NUT13.publicKey(one)))
        assertEquals(32, NUT13.child(NUT13.ExtendedKey(one.copyOf(), one.copyOf()), 0).key.size)
        assertEquals(32, NUT13.child(NUT13.ExtendedKey(one.copyOf(), one.copyOf()), 0x8000_0000L).key.size)
    }

    /**
     * FSV-L2: the words are counted by Unicode scalar, as @scure/bip39 splits them: a space followed by a combining mark is
     * still a space. Kotlin's split on " " already counts that way (iOS's Character split did not).
     */
    @Test
    fun wordsAreCountedAsBIP39Does() {
        val twelve = List(11) { "abandon" } + "about"
        val odd = twelve[0] + " ́" + twelve.drop(1).joinToString(" ")
        NUT13.seed(odd)
        try {
            NUT13.seed(twelve.take(11).joinToString(" "))
            fail("eleven words")
        } catch (e: NUT13.Failure.BadMnemonic) {
        }
    }
}
