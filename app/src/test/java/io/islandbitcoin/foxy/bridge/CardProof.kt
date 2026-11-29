package io.islandbitcoin.foxy.bridge

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.NUT13
import java.security.MessageDigest

/** The secret `n` (1 to [MOST_KNOWN]) as 32 bytes: test cards whose keys can really prove themselves. */
private fun secretOf(n: Int): ByteArray = ByteArray(28) + byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
private const val MOST_KNOWN = 16

/** The card key whose secret is 1 (the generator), as most gate tests hold. */
internal val G_KEY: ByteArray = Bytes.fromHex("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")!!

/** A test card's key whose secret is `n` (1 is [G_KEY]): one that can prove itself with [proveKey]. */
internal fun cardKeyOf(n: Int): ByteArray {
    require(n in 1..MOST_KNOWN)
    return NUT13.publicKey(secretOf(n))
}

/**
 * The card held proves its key in this tap with a real AUTH over the gate's own nonce, as the page asks in every owner's tap
 * (FOXY-HIGH-16), so what the gate adopts at the proof is adopted and the AUTH path itself is what is tested. A key whose
 * secret is not one of [cardKeyOf]'s fails the test: nothing is ever taken as proved.
 */
internal fun CardOwnerGate.proveKey() {
    val key = seen.key ?: throw AssertionError("no key given in this tap")
    val n = (1..MOST_KNOWN).firstOrNull { cardKeyOf(it).contentEquals(key) }
        ?: throw AssertionError("a test card with no known secret cannot prove its key: use cardKeyOf")
    val mine = authNonce { it.fill(0x42) } ?: throw AssertionError("no AUTH nonce for this tap")
    val theirs = ByteArray(16) { 0x5A }
    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    val tag = sha(CardOwner.AUTH_LABEL)
    val sig = Secp256k1.signSchnorr(sha(tag + tag + mine + theirs + key), secretOf(n), ByteArray(32) { 3 })
    saw(byteArrayOf(0xB0.toByte(), 0x15, 0, 0, 16) + mine + byteArrayOf(0x50), theirs + sig + byteArrayOf(0x90.toByte(), 0x00))
    check(seen.proved) { "the AUTH did not prove the key" }
}

/**
 * The recorded flows only (card-gate-flows.json, made by iOS's model before the proof): their card keys have no secret here,
 * so a GET_KEY there is taken as followed by the proof the page now asks for. A G card in them still proves for real.
 */
internal fun CardOwnerGate.proofOfARecordedFlow() {
    val key = seen.key ?: return
    if ((1..MOST_KNOWN).any { cardKeyOf(it).contentEquals(key) }) proveKey() else seen.proved = true
}
