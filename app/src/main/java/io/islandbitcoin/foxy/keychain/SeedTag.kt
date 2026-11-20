package io.islandbitcoin.foxy.keychain

import java.security.MessageDigest

/**
 * A seed's tag: the first 8 bytes of SHA-256 over the compressed public key the seed derives at P2PK index
 * [INDEX], as 16 lowercase hex characters (Foxy/Keychain/StoreSeedTag.swift's `tag`, webstore/StoreSeedTag).
 *
 * Not a secret, and nothing that leads to one: a hash of a public key that is never handed out or locked to (the
 * index is far past any a lock key is reserved at). The native store already keeps it in plain in its file's meta.
 * Two uses: the store's file names the seed it was made under, and the counter files name the seed they count for
 * (CounterStore's `foxy-counters-seed.json`, docs/SEED-ADOPT-ORDER.md).
 */
object SeedTag {
    /** Far past any index a lock key is reserved at, and a normal child. */
    const val INDEX: Long = 0x7FFF_FF00L

    /** The tag of `seed`, or null in the 1-in-2^127 case of an invalid child. */
    fun of(seed: NUT13.Seed): String? {
        val pub = try { P2PK.publicKeys(seed, INDEX, 1).firstOrNull() } catch (_: Exception) { null } ?: return null
        return ofPublicKey(pub)
    }

    fun ofPublicKey(publicKey: ByteArray): String = Bytes.hex(MessageDigest.getInstance("SHA-256").digest(publicKey).copyOf(8))
}
