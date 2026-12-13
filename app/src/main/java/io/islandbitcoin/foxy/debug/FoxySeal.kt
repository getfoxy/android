package io.islandbitcoin.foxy.debug

import com.google.crypto.tink.subtle.X25519
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a seal would not be made or opened: the same words as iOS's FoxySealError codes. */
class FoxySealError(val code: String) : Exception("foxy-seal: $code")

/**
 * Foxy seal v1 (FoxyOps seal/SPEC.md), the port of iOS Foxy/Debug/FoxySeal.swift at fe25a351, with its audit M20 rules:
 * a key ID is only ever of a 32-byte X25519 public key, HKDF-Expand gives at most 8,160 bytes, and the content key's
 * commitment is compared in constant time.
 *
 *   [seal] (kind, body, recipients, senderPrivateKey, context) -> the sealed item
 *   [open] (sealed, kind, privateKey, senders, context)        -> the body (throws [FoxySealError] on anything wrong)
 *   [inspect] (sealed)                                         -> the header, opening nothing
 *
 * HPKE (RFC 9180, DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-GCM) is written out here from its primitives, as iOS does,
 * so the shared vectors' fixed ephemeral keys can be given ([sealForVectors]). X25519 is Tink's (the platform has XDH only
 * from API 33, minSdk is 28); HMAC-SHA256, SHA-256 and AES-GCM are the platform's. Every byte is held to FoxyOps' vectors
 * (fixtures/foxy-seal-v1.json, FoxySealTest).
 */
object FoxySeal {
    val MAGIC: ByteArray = "FXS1".toByteArray(Charsets.US_ASCII)
    const val MODE_BASE: Int = 0x00
    const val MODE_AUTH: Int = 0x02
    val KINDS = listOf("problem", "reply", "order", "custom", "chatlog", "note", "feed")
    val BUCKETS = listOf(4096, 16384, 65536)
    const val BODY_MAX = 16 * 1024 * 1024
    const val RECIPIENTS_MAX = 8
    const val CONTEXT_MAX = 255
    private const val STANZA = 8 + 32 + 48
    private const val COMMIT_LENGTH = 32
    private const val INFO_PREFIX = "foxy-seal-v1:"

    private val random = SecureRandom()

    /** Fixed randomness, for the shared vectors and tests only ([sealForVectors]). */
    class Testing(val cek: ByteArray, val ephemeral: List<ByteArray>, val padded: ByteArray? = null)

    class Header(
        val mode: Int,
        val kind: String,
        val sender: ByteArray?,
        val recipients: List<Triple<ByteArray, ByteArray, ByteArray>>,
        val bucket: Int,
        internal val commit: ByteArray,
        internal val header: ByteArray,
        internal val body: ByteArray,
    )

    // keys

    fun publicKey(privateKey: ByteArray): ByteArray {
        if (privateKey.size != 32) throw FoxySealError("bad private key")
        return try {
            X25519.publicFromPrivate(privateKey)
        } catch (e: GeneralSecurityException) {
            throw FoxySealError("bad private key")
        } catch (e: IllegalArgumentException) {
            throw FoxySealError("bad private key")
        }
    }

    fun generateKeyPair(): Pair<ByteArray, ByteArray> {
        val sk = X25519.generatePrivateKey()
        return sk to publicKey(sk)
    }

    /** RFC 9180 7.1.3 for X25519. */
    fun deriveKeyPair(ikm: ByteArray): Pair<ByteArray, ByteArray> {
        val prk = labeledExtract(KEM_SUITE, ByteArray(0), "dkp_prk", ikm)
        val sk = labeledExpand(KEM_SUITE, prk, "sk", ByteArray(0), 32)
        return sk to publicKey(sk)
    }

    /** (audit M20) A key ID is only ever of a 32-byte X25519 public key ([open] leaves out any other sender key). */
    fun keyId(publicKey: ByteArray): ByteArray {
        require(publicKey.size == 32) { "keyId: a public key is 32 bytes" }
        val h = MessageDigest.getInstance("SHA-256")
        h.update("foxy-seal-v1/key-id".toByteArray(Charsets.UTF_8))
        h.update(publicKey)
        return h.digest().copyOf(8)
    }

    internal fun dh(sk: ByteArray, pk: ByteArray): ByteArray {
        if (sk.size != 32) throw FoxySealError("bad private key")
        if (pk.size != 32) throw FoxySealError("bad public key")
        val out = try {
            X25519.computeSharedSecret(sk, pk)
        } catch (e: GeneralSecurityException) {
            throw FoxySealError("bad public key")
        } catch (e: IllegalArgumentException) {
            throw FoxySealError("bad public key")
        }
        // RFC 9180 7.1.4: an all-zero shared secret (a low-order public key) is refused
        if (out.all { it == 0.toByte() }) throw FoxySealError("bad public key")
        return out
    }

    // HKDF, labeled (RFC 9180 4)

    internal fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // an empty key is HMAC's zero block; SecretKeySpec refuses one, which only `extract` could give (it never does)
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(64) else key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    internal fun extract(salt: ByteArray, ikm: ByteArray): ByteArray = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)

    /** (audit M20) RFC 5869: at most 255 blocks of 32 bytes (the one-byte counter would overflow past that). */
    internal fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..255 * 32) { "HKDF-Expand: at most 8160 bytes" }
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    /**
     * I2OSP (RFC 8017): `n` as `w` big-endian bytes. (Outside audit #3, M1) A shift of 32 or more gives 0: Kotlin's Int.ushr
     * takes the shift mod 32, so i2osp(seq, 12) had repeated seq three times (hidden while every caller used seq 0).
     */
    internal fun i2osp(n: Int, w: Int): ByteArray = ByteArray(w) {
        val shift = 8 * (w - 1 - it)
        if (shift >= 32) 0 else (n ushr shift).toByte()
    }
    private val HPKE_V1 = "HPKE-v1".toByteArray(Charsets.US_ASCII)
    private val KEM_SUITE = "KEM".toByteArray(Charsets.US_ASCII) + i2osp(0x0020, 2)

    internal fun labeledExtract(suite: ByteArray, salt: ByteArray, label: String, ikm: ByteArray): ByteArray =
        extract(salt, HPKE_V1 + suite + label.toByteArray(Charsets.US_ASCII) + ikm)

    internal fun labeledExpand(suite: ByteArray, prk: ByteArray, label: String, info: ByteArray, length: Int): ByteArray =
        expand(prk, i2osp(length, 2) + HPKE_V1 + suite + label.toByteArray(Charsets.US_ASCII) + info, length)

    // AES-GCM

    internal fun aeadSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, pt: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(pt)
    }

    internal fun aeadOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray): ByteArray {
        if (ct.size < 16) throw FoxySealError("bad ciphertext")
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(aad)
            c.doFinal(ct)
        } catch (e: GeneralSecurityException) {
            throw FoxySealError("not opened")
        }
    }

    // HPKE

    class Context internal constructor(
        val key: ByteArray,
        val baseNonce: ByteArray,
        val exporterSecret: ByteArray,
        val secret: ByteArray,
        val keyScheduleContext: ByteArray,
        private val suite: ByteArray,
    ) {
        fun nonce(seq: Int): ByteArray {
            val s = i2osp(seq, 12)
            return ByteArray(12) { (baseNonce[it].toInt() xor s[it].toInt()).toByte() }
        }

        fun seal(seq: Int, aad: ByteArray, pt: ByteArray): ByteArray = aeadSeal(key, nonce(seq), aad, pt)

        fun open(seq: Int, aad: ByteArray, ct: ByteArray): ByteArray = aeadOpen(key, nonce(seq), aad, ct)

        fun export(context: ByteArray, length: Int): ByteArray = labeledExpand(suite, exporterSecret, "sec", context, length)
    }

    internal fun keySchedule(mode: Int, sharedSecret: ByteArray, info: ByteArray, aeadId: Int): Context {
        if (aeadId != 1 && aeadId != 2) throw FoxySealError("bad suite")
        val suite = "HPKE".toByteArray(Charsets.US_ASCII) + i2osp(0x0020, 2) + i2osp(0x0001, 2) + i2osp(aeadId, 2)
        val pskIdHash = labeledExtract(suite, ByteArray(0), "psk_id_hash", ByteArray(0))
        val infoHash = labeledExtract(suite, ByteArray(0), "info_hash", info)
        val context = byteArrayOf(mode.toByte()) + pskIdHash + infoHash
        val secret = labeledExtract(suite, sharedSecret, "secret", ByteArray(0))
        return Context(
            key = labeledExpand(suite, secret, "key", context, if (aeadId == 1) 16 else 32),
            baseNonce = labeledExpand(suite, secret, "base_nonce", context, 12),
            exporterSecret = labeledExpand(suite, secret, "exp", context, 32),
            secret = secret,
            keyScheduleContext = context,
            suite = suite,
        )
    }

    private fun extractAndExpand(dh: ByteArray, kemContext: ByteArray): ByteArray {
        val prk = labeledExtract(KEM_SUITE, ByteArray(0), "eae_prk", dh)
        return labeledExpand(KEM_SUITE, prk, "shared_secret", kemContext, 32)
    }

    class Sender(val enc: ByteArray, val sharedSecret: ByteArray, val ctx: Context)

    fun setupS(mode: Int, pkR: ByteArray, info: ByteArray, skE: ByteArray? = null, skS: ByteArray? = null, aeadId: Int = 2): Sender {
        val e = skE ?: X25519.generatePrivateKey()
        val enc = publicKey(e)
        var dhv = dh(e, pkR)
        var kemContext = enc + pkR
        if (mode == MODE_AUTH) {
            val s = skS ?: throw FoxySealError("bad private key")
            dhv += dh(s, pkR)
            kemContext += publicKey(s)
        } else if (mode != MODE_BASE) {
            throw FoxySealError("bad mode")
        }
        val ss = extractAndExpand(dhv, kemContext)
        return Sender(enc, ss, keySchedule(mode, ss, info, aeadId))
    }

    fun setupR(mode: Int, enc: ByteArray, skR: ByteArray, info: ByteArray, pkS: ByteArray? = null, aeadId: Int = 2): Pair<ByteArray, Context> {
        val pkR = publicKey(skR)
        if (enc.size != 32) throw FoxySealError("bad enc")
        var dhv = dh(skR, enc)
        var kemContext = enc + pkR
        if (mode == MODE_AUTH) {
            val s = pkS?.takeIf { it.size == 32 } ?: throw FoxySealError("bad sender key")
            dhv += dh(skR, s)
            kemContext += s
        } else if (mode != MODE_BASE) {
            throw FoxySealError("bad mode")
        }
        val ss = extractAndExpand(dhv, kemContext)
        return ss to keySchedule(mode, ss, info, aeadId)
    }

    // padding

    fun bucket(n: Int): Int {
        val need = 4 + n
        for (b in BUCKETS) if (need <= b) return b
        return (need + 65535) / 65536 * 65536
    }

    internal fun pad(body: ByteArray): ByteArray {
        val out = ByteArray(bucket(body.size))
        val n = body.size
        out[0] = (n ushr 24).toByte()
        out[1] = (n ushr 16).toByte()
        out[2] = (n ushr 8).toByte()
        out[3] = n.toByte()
        System.arraycopy(body, 0, out, 4, n)
        return out
    }

    internal fun unpad(p: ByteArray): ByteArray {
        if (p.size < 4) throw FoxySealError("bad padding")
        val n = ((p[0].toLong() and 0xff) shl 24) or ((p[1].toLong() and 0xff) shl 16) or ((p[2].toLong() and 0xff) shl 8) or (p[3].toLong() and 0xff)
        if (n > BODY_MAX || n > p.size - 4 || bucket(n.toInt()) != p.size) throw FoxySealError("bad padding")
        for (i in (4 + n.toInt()) until p.size) if (p[i] != 0.toByte()) throw FoxySealError("bad padding")
        return p.copyOfRange(4, 4 + n.toInt())
    }

    // seal, inspect, open

    private val ZERO_NONCE = ByteArray(12)

    /** The caller's context (SPEC 3): bound into the body's aad, never written. */
    private fun contextBytes(c: ByteArray?): ByteArray {
        if (c == null) return ByteArray(0)
        if (c.size > CONTEXT_MAX) throw FoxySealError("bad context")
        return c
    }

    /** (audit M20) The same answer, in the same time, wherever the first difference is. */
    internal fun constantTimeEqual(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].toInt() xor b[i].toInt())
        return d == 0
    }

    /** The content key's commitment (SPEC 3). */
    internal fun commit(cek: ByteArray): ByteArray = hmac(cek, "foxy-seal-v1/commit".toByteArray(Charsets.US_ASCII))

    /**
     * `senderPrivateKey`: auth mode (replies), to one recipient only. `context`: optional bytes the opener must give again,
     * such as a report's case code.
     */
    fun seal(kind: String, body: ByteArray, recipients: List<ByteArray>, senderPrivateKey: ByteArray? = null, context: ByteArray? = null): ByteArray =
        sealWith(kind, body, recipients, senderPrivateKey, context, null)

    /** The vectors and tests only: a content key used twice under the fixed zero nonce breaks AES-GCM. */
    internal fun sealForVectors(
        kind: String,
        body: ByteArray,
        recipients: List<ByteArray>,
        senderPrivateKey: ByteArray? = null,
        context: ByteArray? = null,
        fixed: Testing,
    ): ByteArray = sealWith(kind, body, recipients, senderPrivateKey, context, fixed)

    private fun sealWith(
        kind: String,
        body: ByteArray,
        recipients: List<ByteArray>,
        senderPrivateKey: ByteArray?,
        context: ByteArray?,
        testing: Testing?,
    ): ByteArray {
        if (kind !in KINDS) throw FoxySealError("bad kind")
        val ctxBytes = contextBytes(context)
        if (body.size > BODY_MAX) throw FoxySealError("too large")
        if (recipients.size !in 1..RECIPIENTS_MAX) throw FoxySealError("bad recipients")
        // auth mode proves the sender only to a single recipient (SPEC 8)
        if (senderPrivateKey != null && recipients.size != 1) throw FoxySealError("bad recipients")
        val mode = if (senderPrivateKey == null) MODE_BASE else MODE_AUTH
        val cek = if (testing != null) {
            if (testing.cek.size != 32) throw FoxySealError("bad content key")
            testing.cek.copyOf()
        } else {
            ByteArray(32).also { random.nextBytes(it) }
        }
        val info = (INFO_PREFIX + kind).toByteArray(Charsets.US_ASCII)
        val header = java.io.ByteArrayOutputStream()
        header.write(MAGIC)
        header.write(mode)
        header.write(kind.length)
        header.write(kind.toByteArray(Charsets.US_ASCII))
        if (senderPrivateKey != null) header.write(keyId(publicKey(senderPrivateKey)))
        header.write(recipients.size)
        for ((i, pkR) in recipients.withIndex()) {
            if (pkR.size != 32) throw FoxySealError("bad public key")
            val id = keyId(pkR)
            val s = setupS(mode, pkR, info, testing?.ephemeral?.get(i), senderPrivateKey)
            header.write(id)
            header.write(s.enc)
            header.write(s.ctx.seal(0, id, cek))
        }
        header.write(commit(cek))
        val h = header.toByteArray()
        val padded = testing?.padded ?: pad(body)
        return h + aeadSeal(cek, ZERO_NONCE, h + ctxBytes, padded)
    }

    fun inspect(sealed: ByteArray): Header {
        val s = sealed
        if (s.size < 7 || !s.copyOfRange(0, 4).contentEquals(MAGIC)) throw FoxySealError("bad header")
        val mode = s[4].toInt() and 0xff
        if (mode != MODE_BASE && mode != MODE_AUTH) throw FoxySealError("bad header")
        val kl = s[5].toInt() and 0xff
        if (kl !in 1..16 || s.size < 6 + kl) throw FoxySealError("bad header")
        // as Latin-1, so no byte is lost before the kind is held to the list
        val kind = String(s, 6, kl, Charsets.ISO_8859_1)
        if (kind !in KINDS) throw FoxySealError("bad kind")
        var p = 6 + kl
        var sender: ByteArray? = null
        if (mode == MODE_AUTH) {
            if (s.size < p + 8) throw FoxySealError("bad header")
            sender = s.copyOfRange(p, p + 8)
            p += 8
        }
        if (s.size < p + 1) throw FoxySealError("bad header")
        val n = s[p].toInt() and 0xff
        p += 1
        // auth mode names exactly one recipient (SPEC 4, 8)
        if (n !in 1..RECIPIENTS_MAX || (mode == MODE_AUTH && n != 1) || s.size < p + n * STANZA + COMMIT_LENGTH) {
            throw FoxySealError("bad header")
        }
        val rs = ArrayList<Triple<ByteArray, ByteArray, ByteArray>>()
        repeat(n) {
            rs.add(Triple(s.copyOfRange(p, p + 8), s.copyOfRange(p + 8, p + 40), s.copyOfRange(p + 40, p + STANZA)))
            p += STANZA
        }
        val commit = s.copyOfRange(p, p + COMMIT_LENGTH)
        p += COMMIT_LENGTH
        val bodyLen = s.size - p - 16
        if (bodyLen < 4096 || !(bodyLen in BUCKETS || bodyLen % 65536 == 0) || bodyLen > bucket(BODY_MAX)) {
            throw FoxySealError("bad size")
        }
        return Header(mode, kind, sender, rs, bodyLen, commit, s.copyOfRange(0, p), s.copyOfRange(p, s.size))
    }

    /**
     * `kind`: the kind expected (any other is refused). `senders`: for a reply, the public keys it may come from (auth mode
     * required); without senders, base mode is required. `context`: what the sealer gave.
     */
    fun open(sealed: ByteArray, kind: String, privateKey: ByteArray, senders: List<ByteArray>? = null, context: ByteArray? = null): ByteArray {
        if (kind !in KINDS) throw FoxySealError("bad kind")
        val ctxBytes = contextBytes(context)
        val h = inspect(sealed)
        if (h.kind != kind) throw FoxySealError("wrong kind")
        var pkS: ByteArray? = null
        if (senders != null) {
            if (h.mode != MODE_AUTH) throw FoxySealError("not signed")
            pkS = senders.firstOrNull { it.size == 32 && keyId(it).contentEquals(h.sender) } ?: throw FoxySealError("unknown sender")
        } else if (h.mode != MODE_BASE) {
            throw FoxySealError("wrong mode")
        }
        val myId = keyId(publicKey(privateKey))
        val info = (INFO_PREFIX + kind).toByteArray(Charsets.US_ASCII)
        for ((id, enc, wrapped) in h.recipients) {
            if (!id.contentEquals(myId)) continue
            val cek = try {
                setupR(h.mode, enc, privateKey, info, pkS).second.open(0, id, wrapped)
            } catch (e: FoxySealError) {
                continue
            }
            if (!constantTimeEqual(commit(cek), h.commit)) throw FoxySealError("not opened")
            return unpad(aeadOpen(cek, ZERO_NONCE, h.header + ctxBytes, h.body))
        }
        throw FoxySealError("not for this key")
    }
}
