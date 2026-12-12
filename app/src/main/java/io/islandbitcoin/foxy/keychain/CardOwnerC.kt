package io.islandbitcoin.foxy.keychain

import fr.acinq.secp256k1.Secp256k1
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The card's c from the owner's words (Cashu Card 2.3, SET_OWNER P1 = 1): the port of
 * Foxy/Keychain/CardOwnerC.swift (getfoxy/iOS ca41d6c9, Build 27).
 *
 * A card's c is the secret every date's keys are drawn from. A card claimed with the
 * owner's c takes it from the owner's s, which only these words make:
 *
 *     s = HMAC-SHA256(the 64-byte BIP-39 seed, "CashuCard/c" || 00 || P)       P the card's key, 33 bytes
 *     c = SHA-256("CashuCard/c" || s || n)                                       n the card's count of owners' c taken, 4 bytes, from 1
 *
 * so a phone restored from the words works out the c of every card that took it, with
 * no card. s never leaves this side: the page is given s sealed to the card's PIN key Q
 * (the envelope the card opens) and the sixteen bytes that check it, and asks here which
 * n a c the card gave back is.
 *
 * The envelope: E = e·G (65, uncompressed, for this one message), then s XOR block 1,
 * then block 0's first sixteen bytes, where block i = SHA-256("CashuCard/c" || i ||
 * x(e·Q) || E [|| the 32 sealed bytes, for block 0]). Q is the card's PIN key, which the
 * card key signs (BIP-340, over SHA-256("CashuCard/pinkey" || Q)): checked here before
 * anything is sealed to it, so a page that had been got at cannot have s sealed to a key
 * of its own. The vector is the card program's spec/vectors/owner-c.json
 * (fixtures/cashucard-owner-c.json).
 */
object CardOwnerC {
    val C_LABEL: ByteArray = "CashuCard/c".toByteArray(Charsets.US_ASCII)
    val PIN_KEY_LABEL: ByteArray = "CashuCard/pinkey".toByteArray(Charsets.US_ASCII)

    /** The most n a c is tried at: a card takes one owner's c at each claim and hand-over, so a card's n is small. */
    const val MOST_C_NUMBER: Long = 256

    private val curve: Secp256k1 get() = Secp256k1.get()

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        for (p in parts) d.update(p)
        return d.digest()
    }

    /** s for the card whose key is `cardKey`. The caller wipes it. */
    fun ownerS(seed: NUT13.Seed, cardKey: ByteArray): ByteArray {
        val key = seed.bytes()
        val mac = try {
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        } catch (e: Exception) {
            throw NUT13.Failure.Platform()
        }
        return mac.doFinal(C_LABEL + byteArrayOf(0x00) + cardKey)
    }

    private fun count(n: Long): ByteArray =
        byteArrayOf((n shr 24 and 0xff).toByte(), (n shr 16 and 0xff).toByte(), (n shr 8 and 0xff).toByte(), (n and 0xff).toByte())

    /** c = SHA-256("CashuCard/c" || s || n). */
    fun ownerC(s: ByteArray, n: Long): ByteArray = sha256(C_LABEL, s, count(n))

    /** The sixteen bytes a claim or hand-over ends with: SHA-256("CashuCard/c" || s), the first sixteen. */
    fun cCheck(s: ByteArray): ByteArray = sha256(C_LABEL, s).copyOfRange(0, 16)

    /** The n from 1 to [MOST_C_NUMBER] whose c is `c`, or null. */
    fun cNumber(s: ByteArray, c: ByteArray): Long? {
        if (c.size != 32) return null
        for (n in 1..MOST_C_NUMBER) if (MessageDigest.isEqual(ownerC(s, n), c)) return n
        return null
    }

    /** Whether `sig` (64 bytes) is the card key's BIP-340 signature over SHA-256("CashuCard/pinkey" || `pinKey`). */
    fun pinKeySigned(cardKey: ByteArray, pinKey: ByteArray, sig: ByteArray): Boolean {
        if (!CardOwner.isCardKey(cardKey) || !CardOwner.isCardKey(pinKey) || sig.size != 64) return false
        val digest = sha256(PIN_KEY_LABEL, pinKey)
        return try {
            curve.pubkeyParse(cardKey)
            curve.verifySchnorr(sig, digest, cardKey.copyOfRange(1, 33))
        } catch (e: Exception) {
            false
        }
    }

    private fun isSecretKey(e: ByteArray): Boolean = e.size == 32 && try {
        curve.secKeyVerify(e)
    } catch (_: Exception) {
        false
    }

    /**
     * The envelope for `s`, sealed to the PIN key `pinKey` (compressed): E (65) || s XOR block 1 (32) || block 0's
     * first sixteen. `given`, where given (a test's vector), is the one-message key; otherwise a fresh one. Throws for
     * a PIN key that is no key.
     */
    fun envelope(s: ByteArray, pinKey: ByteArray, given: ByteArray? = null, random: SecureRandom = SecureRandom()): ByteArray {
        if (s.size != 32 || !CardOwner.isCardKey(pinKey)) throw NUT13.Failure.InvalidKey()
        val e = ByteArray(32)
        try {
            if (given != null) {
                if (given.size != 32 || !isSecretKey(given)) throw NUT13.Failure.InvalidKey()
                given.copyInto(e)
            } else {
                do random.nextBytes(e) while (!isSecretKey(e))
            }
            val big = try {
                curve.pubkeyCreate(e)
            } catch (x: Exception) {
                throw NUT13.Failure.InvalidKey()
            }
            if (big.size != 65) throw NUT13.Failure.Platform()
            val shared = try {
                CashuID.multiply(pinKey, e)
            } catch (x: Exception) {
                throw NUT13.Failure.InvalidKey()
            }
            val x = shared.copyOfRange(1, 33)
            Bytes.wipe(shared)
            fun block(i: Int, more: ByteArray): ByteArray = sha256(C_LABEL, byteArrayOf(i.toByte()), x, big, more)
            val one = block(1, ByteArray(0))
            val sealed = ByteArray(32) { (s[it].toInt() xor one[it].toInt()).toByte() }
            // the pad is s to anyone holding the envelope: gone once used (outside audit #3, LOW zeroising)
            Bytes.wipe(one)
            val tag = block(0, sealed).copyOfRange(0, 16)
            Bytes.wipe(x)
            return big + sealed + tag
        } finally {
            Bytes.wipe(e)
        }
    }

    /** cardOwnerC's three shapes: the envelope and check for a card's PIN key, which n a c is, and the c of an n. */
    sealed class CRequest {
        abstract val card: ByteArray

        class Seal(override val card: ByteArray, val pinKey: ByteArray, val sig: ByteArray) : CRequest()
        class Find(override val card: ByteArray, val c: ByteArray) : CRequest()
        class Derive(override val card: ByteArray, val n: Long) : CRequest()

        /** Whether the card must be the one held in this tap: the envelope and the check of a c the card gave, yes; the c of an n, no. */
        val needsCard: Boolean get() = this !is Derive
    }

    /**
     * cardOwnerC {key, pinKey, pinSig}, {key, c} or {key, n}: the card's key (66 hex); the PIN key (66 hex) and the card
     * key's signature over it (128 hex), checked here; or a c (64 hex); or an n from 1 to [MOST_C_NUMBER]. Nothing else.
     */
    fun cRequest(body: Map<String, Any?>): CRequest? {
        val card = CardOwner.key(body["key"]) ?: return null
        if (body.containsKey("n")) {
            if (body.containsKey("c") || body.containsKey("pinKey") || body.containsKey("pinSig")) return null
            val v = body["n"] as? Double ?: return null
            if (!v.isFinite() || v != Math.floor(v) || v < 1 || v > MOST_C_NUMBER) return null
            return CRequest.Derive(card, v.toLong())
        }
        val text = body["c"]
        if (text is String) {
            if (body.containsKey("pinKey") || body.containsKey("pinSig") || text.length != 64) return null
            val c = Bytes.fromHex(text)?.takeIf { it.size == 32 } ?: return null
            return CRequest.Find(card, c)
        }
        if (body.containsKey("c")) return null
        val pinKey = CardOwner.key(body["pinKey"]) ?: return null
        val sigText = body["pinSig"] as? String ?: return null
        if (sigText.length != 128) return null
        val sig = Bytes.fromHex(sigText)?.takeIf { it.size == 64 } ?: return null
        if (!pinKeySigned(card, pinKey, sig)) return null
        return CRequest.Seal(card, pinKey, sig)
    }
}
