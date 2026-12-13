package io.islandbitcoin.foxy.flashcard

import fr.acinq.secp256k1.Secp256k1
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** secp256k1 for the card simulator's test: compressed points (33 bytes) and scalars (32), the sums the page does with cashu-ts. */
internal object Sim {
    private val curve = Secp256k1.get()
    private val n = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        parts.forEach { update(it) }
        digest()
    }

    fun ascii(text: String): ByteArray = text.toByteArray(StandardCharsets.US_ASCII)
    fun bytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun hex(b: ByteArray): String = CardGate.hex(b)

    /** A number as a scalar, mod n. */
    fun scalar(v: BigInteger): ByteArray {
        val b = v.mod(n).toByteArray()
        return ByteArray(32).also { out -> b.takeLast(32).forEachIndexed { i, x -> out[32 - minOf(32, b.size) + i] = x } }
    }

    /** A scalar from a name: the same at every run. */
    fun named(name: String): ByteArray = scalar(BigInteger(1, sha256(ascii(name))))
    fun add(a: ByteArray, b: ByteArray): ByteArray = scalar(BigInteger(1, a) + BigInteger(1, b))
    fun mul(a: ByteArray, b: ByteArray): ByteArray = scalar(BigInteger(1, a) * BigInteger(1, b))

    private fun small(p: ByteArray) = curve.pubKeyCompress(p)
    fun point(secret: ByteArray): ByteArray = small(curve.pubkeyCreate(secret))
    fun plus(a: ByteArray, b: ByteArray): ByteArray = small(curve.pubKeyCombine(arrayOf(a, b)))
    fun minus(a: ByteArray, b: ByteArray): ByteArray = plus(a, small(curve.pubKeyNegate(curve.pubkeyParse(b))))
    fun times(p: ByteArray, k: ByteArray): ByteArray = small(curve.pubKeyTweakMul(p, k))

    /** 04, x and y. */
    fun whole(p: ByteArray): ByteArray = curve.pubkeyParse(p)
    fun schnorr(sig: ByteArray, digest: ByteArray, key: ByteArray): Boolean = curve.verifySchnorr(sig, digest, key.copyOfRange(1, 33))

    /** NUT-00's hash_to_curve. */
    fun toCurve(message: ByteArray): ByteArray {
        val m = sha256(ascii("Secp256k1_HashToCurve_Cashu_"), message)
        for (i in 0..255) {
            val p = byteArrayOf(2) + sha256(m, byteArrayOf(i.toByte(), 0, 0, 0))
            try {
                curve.pubkeyParse(p)
                return p
            } catch (e: Exception) {
                // no such x: the next count
            }
        }
        error("no point")
    }
}

/**
 * A mint of one keyset, for money a card can really hold: a version 00 keyset of 1 to 512 sats (NUT-02), its blind
 * signatures (NUT-00) and their proofs (NUT-12). In the test's own memory; it has no address anybody could reach.
 */
internal class CardSimMint {
    val amounts: List<Long> = (0 until 10).map { 1L shl it }
    private val secrets = amounts.associateWith { Sim.named("mint key $it") }
    private val keys = secrets.mapValues { Sim.point(it.value) }
    val keyset: String = "00" + Sim.hex(Sim.sha256(*amounts.map { keys.getValue(it) }.toTypedArray())).take(14)

    fun key(amount: Long): String = Sim.hex(keys.getValue(amount))

    /** Its keys as KEYSET_KEYS P1 = 1 takes them: the amount in eight bytes, then the key. */
    val wire: List<String> = amounts.map { "%016x".format(it) + key(it) }

    /** The path that shows `amount`'s key to the card (KEYSET_KEYS P1 = 3): its index, the depth, and its siblings from the leaf up. */
    fun path(amount: Long): String {
        var level = wire.map { Sim.sha256(byteArrayOf(0), Sim.bytes(it)) }
        while (Integer.bitCount(level.size) != 1) level = level + Sim.sha256(byteArrayOf(2))
        var i = amounts.indexOf(amount)
        val index = i
        val siblings = ArrayList<String>()
        while (level.size > 1) {
            siblings.add(Sim.hex(level[i xor 1]))
            level = level.chunked(2).map { (a, b) -> Sim.sha256(byteArrayOf(1), a, b) }
            i = i shr 1
        }
        return "%02x%02x".format(index, siblings.size) + siblings.joinToString("")
    }

    /** C_ and its proof (e, s) for a blinded message. */
    class Signed(val c: ByteArray, val e: ByteArray, val s: ByteArray)

    fun sign(blinded: ByteArray, amount: Long): Signed {
        val k = secrets.getValue(amount)
        val c = Sim.times(blinded, k)
        val w = Sim.named("proof nonce " + Sim.hex(blinded))
        val e = Sim.sha256(Sim.ascii(listOf(Sim.point(w), Sim.times(blinded, w), keys.getValue(amount), c).joinToString("") { Sim.hex(Sim.whole(it)) }))
        return Signed(c, e, Sim.add(w, Sim.mul(e, k)))
    }

    /** A piece of `amount` locked to the card's keys for `date`, swapped for here: blinded, signed, unblinded, with its proof (e, s, r). */
    fun piece(amount: Long, name: String, keys: CardKeys): Piece {
        val nonce = Sim.sha256(Sim.ascii("piece $name"))
        val r = Sim.named("blinding $name")
        val y = Sim.toCurve(Sim.ascii(keys.secret(Sim.hex(nonce))))
        val signed = sign(Sim.plus(y, Sim.point(r)), amount)
        val c = Sim.minus(signed.c, Sim.times(this.keys.getValue(amount), r))
        return Piece(keyset, amount, Sim.hex(nonce), Sim.hex(c), keys.date, Sim.hex(signed.e + signed.s + r))
    }

    /** Whether C is this mint's for the secret. */
    fun holds(amount: Long, secret: String, c: String): Boolean =
        Sim.hex(Sim.times(Sim.toCurve(Sim.ascii(secret)), secrets.getValue(amount))) == c
}

/** A piece as the card keeps it. `proof`: e, s and r. */
internal data class Piece(val keyset: String, val amount: Long, val nonce: String, val c: String, val date: Long, val proof: String = "") {
    /** The 81 bytes of LOAD_PROOF: keyset, amount, nonce, C (33), date; or 113 with C whole (04, x, y). */
    fun wire(whole: Boolean = false): String =
        keyset + "%08x".format(amount) + nonce + (if (whole) Sim.hex(Sim.whole(Sim.bytes(c))) else c) + "%08x".format(date)
}

/** The card's keys for one date, worked out from its key, its secret c and its refund key as the page does (`cardKeysFrom`). */
internal class CardKeys(cardKey: String, c: ByteArray, refundKey: String, val date: Long) {
    private fun tweak(label: String, c: ByteArray) =
        Sim.scalar(BigInteger(1, Sim.sha256(Sim.ascii(label), c, Sim.bytes("%08x".format(date)))))

    val t: String = Sim.hex(tweak("CashuCard/key", c))
    val key: String = Sim.hex(Sim.plus(Sim.bytes(cardKey), Sim.point(Sim.bytes(t))))
    val refund: String = if (date == 0L) "00".repeat(33) else Sim.hex(Sim.plus(Sim.bytes(refundKey), Sim.point(tweak("CashuCard/refund-key", c))))

    /** A piece's secret (NUT-11, SIG_ALL), the text the card rebuilds and signs over. */
    fun secret(nonce: String): String = "[\"P2PK\",{\"nonce\":\"$nonce\",\"data\":\"$key\",\"tags\":[" +
        (if (date == 0L) "" else "[\"locktime\",\"$date\"],[\"refund\",\"$refund\"],") + "[\"sigflag\",\"SIG_ALL\"]]}]"
}
