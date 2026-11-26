package io.islandbitcoin.foxy.bridge

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import java.security.MessageDigest

/** The card key whose secret is 1 (the generator), as most gate tests hold. */
internal val G_KEY: ByteArray = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

/**
 * The card held proves its key in this tap, as the page asks in every owner's tap (FOXY-HIGH-16): for G, a real AUTH over the
 * gate's own nonce (so what the gate adopts at the proof is adopted); for a key with no known secret, the proof is taken as given.
 */
internal fun CardOwnerGate.proveKey() {
    val key = seen.key ?: return
    if (!key.contentEquals(G_KEY)) {
        seen.proved = true
        return
    }
    val mine = authNonce { it.fill(0x42) } ?: return
    val theirs = ByteArray(16) { 0x5A }
    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    val tag = sha(CardOwner.AUTH_LABEL)
    val sig = Secp256k1.signSchnorr(sha(tag + tag + mine + theirs + key), ByteArray(31) + byteArrayOf(1), ByteArray(32) { 3 })
    saw(byteArrayOf(0xB0.toByte(), 0x15, 0, 0, 16) + mine + byteArrayOf(0x50), theirs + sig + byteArrayOf(0x90.toByte(), 0x00))
    check(seen.proved) { "the AUTH did not prove the key" }
}
