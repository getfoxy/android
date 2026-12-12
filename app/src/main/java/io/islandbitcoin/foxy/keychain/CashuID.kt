package io.islandbitcoin.foxy.keychain

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.bridge.Json
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * An Ecash ID: a name another wallet can pay, which the payer learns once and
 * keeps in its contacts (a port of Foxy/Keychain/CashuID.swift; the iOS app's
 * docs/FOXY-ID.md).
 *
 * The words give a phone many IDs, one at each index k, and four kinds of key,
 * each at a path of its own that no other key of Foxy's uses:
 *
 *     m/129373'/20'/0'/0'/k'    ID k's ID key d: what payments to ID k are locked to, blinded
 *     m/129373'/20'/1'/0'/k'    ID k's delivery key: NIP-17 messages for ID k, nothing else
 *     m/129373'/20'/2'/0'/0'    the paying key: this phone's own throwaway keys, for what it pays others
 *     m/129373'/20'/3'/0'/0'    the recovery key: a copy of each payment this phone makes, to itself
 *
 * Index 0 is the one ID of every build before there were several, byte for
 * byte. Every level is hardened, so no public key and chain code of these paths
 * gives any other key. The same twelve words give the same keys on any phone.
 *
 * Payments are NUT-28's pay-to-blinded-key, as cashu-ts makes them: a payer
 * makes a throwaway key e for each piece, E = e·G, and blinds every key of the
 * lock by its slot i (0 the lock key, 1 the refund key):
 *
 *     Zx = x(e·P) = x(p·E)
 *     rᵢ = SHA-256("Cashu_P2BK_v1" ‖ Zx ‖ i)      (once more with 0xFF appended if not 0 < rᵢ < n)
 *     P′ = P + rᵢ·G
 *
 * Here, with the ID key d: the one-time key is d + r₀ when P′ = ID + r₀·G, or
 * −d + r₀ when the payer blinded the other point with the same x.
 *
 * **The one-time key never leaves this file.** The page could choose an e of its
 * own, work r₀ out from the public ID, and with the one-time key recover
 * d = k − r₀: one call would hand it the ID key itself. So nothing here answers
 * a private key. The page gets the public keys, a signature binding the
 * delivery key to the ID, and signatures: NUT-11's Schnorr signature over
 * SHA-256 of each proof's secret, for secrets whose lock key is the blinding of
 * this ID by that proof's own E, and for nothing else. The delivery and
 * recovery keys' private halves go only to the inboxes ([io.islandbitcoin.foxy.bridge.CashuIdBridge]).
 *
 * The curve is libsecp256k1's, through secp256k1-kmp, as NUT13.kt's.
 */
object CashuID {
    sealed class Failure(message: String) : Exception(message) {
        /** An E or a key that is not a point on the curve. */
        class BadPoint : Failure("bad point")
        /** No rᵢ in range after the retry, or a one-time key of 0: about 1 in 2^256. */
        class BadTweak : Failure("bad tweak")
        /** A secret that is not a NUT-10 P2PK secret locked to this E's blinding of the ID. */
        class NotLocked : Failure("not locked")
    }

    const val PURPOSE: Long = 129373
    const val ACCOUNT: Long = 20

    /** The most indexes there are: BIP-32's hardened children, 0 to 2^31 − 1. */
    const val INDEX_LIMIT: Long = 0x8000_0000L

    /** ID k's ID key path below the account, and its delivery key's: the last level is the index. */
    fun idPath(index: Long): LongArray = longArrayOf(0, 0, index)
    fun deliveryPath(index: Long): LongArray = longArrayOf(1, 0, index)
    val ID_PATH: LongArray get() = idPath(0)
    val DELIVERY_PATH: LongArray get() = deliveryPath(0)
    val PAY_PATH: LongArray get() = longArrayOf(2, 0, 0)

    /**
     * The recovery key's: NIP-17 copies of this phone's own payments to contacts,
     * sent to itself so that the words find an uncollected payment again. Never in
     * the ID string, never a lock key, never the delivery key.
     */
    val RECOVERY_PATH: LongArray get() = longArrayOf(3, 0, 0)

    private val P2BK_PREFIX = "Cashu_P2BK_v1".toByteArray(Charsets.US_ASCII)
    private val FROM_PREFIX = "foxy-cashu-id-from-v1".toByteArray(Charsets.US_ASCII)
    private val BIND_PREFIX = "foxy-cashu-id-bind-v1".toByteArray(Charsets.US_ASCII)
    private val PAY_PREFIX = "foxy-cashu-id-e-v1".toByteArray(Charsets.US_ASCII)
    private val DROP_PREFIX = "foxy-cashu-id-drop-v1".toByteArray(Charsets.US_ASCII)
    private val ANY_PREFIX = "foxy-cashu-id-any-v1".toByteArray(Charsets.US_ASCII)

    /** The most secrets one `cashuIdSign` signs: the most pieces a payment carries. */
    const val MOST_SECRETS = 100

    /** The longest secret signed, as cashu-ts's MAX_SECRET_LENGTH. */
    const val LONGEST_SECRET = 1024

    /** The keys of one day's drop boxes. */
    const val DROP_SLOTS = 16

    private val curve: Secp256k1 get() = Secp256k1.get()
    private val random = SecureRandom()

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (p in parts) digest.update(p)
        return digest.digest()
    }

    // MARK: Keys

    /** The secret key at purpose' / account' / path' (hardened throughout). The caller wipes it. */
    fun secret(seed: NUT13.Seed, path: LongArray): ByteArray {
        // a level at or past 2^31 would wrap into another hardened child: never asked
        if (path.any { it < 0 || it >= INDEX_LIMIT }) throw Failure.BadPoint()
        var node = NUT13.master(seed)
        try {
            for (level in longArrayOf(PURPOSE, ACCOUNT) + path) {
                val next = NUT13.child(node, level or 0x8000_0000L)
                node.wipe()
                node = next
            }
            Bytes.wipe(node.chain)
            return node.key
        } catch (e: Exception) {
            node.wipe()
            throw e
        }
    }

    /** The digest the ID key signs to bind its delivery key: SHA-256(bind prefix ‖ ID ‖ delivery key). */
    fun bindDigest(id: ByteArray, nostr: ByteArray): ByteArray = sha256(BIND_PREFIX, id, nostr)

    /** ID k's public half: the ID (33 bytes), the delivery key (32, x-only), the binding signature and the recovery key (32). */
    class Keys(val id: ByteArray, val nostr: ByteArray, val sig: ByteArray, val recovery: ByteArray)

    /**
     * The ID public key, the delivery public key, the ID key's BIP-340 signature
     * over [bindDigest] made with no auxiliary randomness (so the ID string is the
     * same every time it is shown), and the recovery key's x-only public key.
     */
    fun publicKeys(seed: NUT13.Seed, index: Long = 0): Keys {
        val d = secret(seed, idPath(index))
        val q = try {
            secret(seed, deliveryPath(index))
        } catch (e: Exception) {
            Bytes.wipe(d)
            throw e
        }
        val c = try {
            secret(seed, RECOVERY_PATH)
        } catch (e: Exception) {
            Bytes.wipe(d)
            Bytes.wipe(q)
            throw e
        }
        try {
            val id = NUT13.publicKey(d)
            val nostr = xOnly(q)
            val recovery = xOnly(c)
            val sig = schnorr(bindDigest(id, nostr), d, ByteArray(32))
            return Keys(id, nostr, sig, recovery)
        } finally {
            Bytes.wipe(d)
            Bytes.wipe(q)
            Bytes.wipe(c)
        }
    }

    /** `cashuIdPublic`: {"id": <66 hex>, "nostr": <64 hex>, "sig": <128 hex>, "recovery": <64 hex>}. */
    fun publicReply(keys: Keys): String =
        "{\"id\":\"${Bytes.hex(keys.id)}\",\"nostr\":\"${Bytes.hex(keys.nostr)}\",\"sig\":\"${Bytes.hex(keys.sig)}\"," +
            "\"recovery\":\"${Bytes.hex(keys.recovery)}\"}"

    // MARK: The curve

    /** Whether `bytes` is shaped like a compressed point: 33 bytes starting 02 or 03 (the curve is checked when it is parsed). */
    fun isPoint(bytes: ByteArray): Boolean = bytes.size == 33 && (bytes[0].toInt() == 2 || bytes[0].toInt() == 3)

    private fun onCurve(point: ByteArray): Boolean = isPoint(point) && try {
        curve.pubkeyParse(point)
        true
    } catch (e: Exception) {
        false
    }

    private fun isScalar(k: ByteArray): Boolean = k.size == 32 && try {
        curve.secKeyVerify(k)
    } catch (e: Exception) {
        false
    }

    private fun compressed(full: ByteArray): ByteArray = try {
        curve.pubKeyCompress(full)
    } catch (e: Exception) {
        throw Failure.BadPoint()
    }

    /** scalar·point, uncompressed (65 bytes: 04, x, y). */
    fun multiply(point: ByteArray, scalar: ByteArray): ByteArray {
        if (!onCurve(point)) throw Failure.BadPoint()
        if (!isScalar(scalar)) throw Failure.BadTweak()
        return try {
            curve.pubKeyTweakMul(curve.pubkeyParse(point), scalar)
        } catch (e: Exception) {
            throw Failure.BadTweak()
        }
    }

    /** point + t·G, compressed. */
    private fun addTweak(point: ByteArray, t: ByteArray): ByteArray {
        if (!onCurve(point)) throw Failure.BadPoint()
        val full = try {
            curve.pubKeyTweakAdd(curve.pubkeyParse(point), t)
        } catch (e: Exception) {
            throw Failure.BadTweak()
        }
        return compressed(full)
    }

    private fun negatedPoint(point: ByteArray): ByteArray = compressed(curve.pubKeyNegate(curve.pubkeyParse(point)))

    private fun negatedScalar(k: ByteArray): ByteArray = try {
        curve.privKeyNegate(k.copyOf())
    } catch (e: Exception) {
        throw Failure.BadTweak()
    }

    private fun addScalar(a: ByteArray, b: ByteArray): ByteArray = try {
        curve.privKeyTweakAdd(a.copyOf(), b)
    } catch (e: Exception) {
        throw Failure.BadTweak()
    }

    /** The x-only public key of a secret key (BIP-340, as Nostr's). */
    private fun xOnly(k: ByteArray): ByteArray = NUT13.publicKey(k).copyOfRange(1, 33)

    /** BIP-340 over a 32-byte digest, with `aux` (fresh randomness when none is given), checked before it is used. */
    private fun schnorr(digest: ByteArray, key: ByteArray, aux: ByteArray? = null): ByteArray {
        val rand = aux ?: ByteArray(32).also { random.nextBytes(it) }
        val sig = try {
            curve.signSchnorr(digest, key, rand)
        } catch (e: Exception) {
            throw Failure.BadTweak()
        }
        if (sig.size != 64 || !curve.verifySchnorr(sig, digest, xOnly(key))) throw Failure.BadTweak()
        return sig
    }

    // MARK: NUT-28's blinding

    /** SHA-256(message), or SHA-256(message ‖ 0xFF) when that is 0 or not below n. The caller wipes it. */
    private fun hashedTweak(message: ByteArray): ByteArray {
        val t = sha256(message)
        if (isScalar(t)) return t
        Bytes.wipe(t)
        val again = sha256(message, byteArrayOf(0xFF.toByte()))
        if (isScalar(again)) return again
        Bytes.wipe(again)
        throw Failure.BadTweak()
    }

    /** rᵢ from the shared x coordinate and the slot, as cashu-ts's deriveP2BKBlindingTweakFromECDH. The caller wipes it. */
    fun tweak(sharedX: ByteArray, slot: Int): ByteArray {
        if (sharedX.size != 32 || slot !in 0..255) throw Failure.BadTweak()
        return hashedTweak(P2BK_PREFIX + sharedX + byteArrayOf(slot.toByte()))
    }

    /** rᵢ for `point` times `scalar` (e·P on the payer's side, p·E on the receiver's). */
    fun tweak(point: ByteArray, scalar: ByteArray, slot: Int): ByteArray {
        val z = multiply(point, scalar)
        try {
            return tweak(z.copyOfRange(1, 33), slot)
        } finally {
            Bytes.wipe(z)
        }
    }

    /** The payer's side, for the vectors: P′ = P + rᵢ·G with rᵢ from e·P. */
    fun blind(p: ByteArray, e: ByteArray, slot: Int): ByteArray {
        val r = tweak(p, e, slot)
        try {
            return addTweak(p, r)
        } finally {
            Bytes.wipe(r)
        }
    }

    /**
     * The one-time key for a lock key P′ (slot 0) blinded from the ID by E:
     * d + r₀ when P′ = ID + r₀·G, −d + r₀ when P′ = −ID + r₀·G, and [Failure.NotLocked]
     * for any other key. The caller wipes it.
     */
    fun oneTime(d: ByteArray, id: ByteArray, e: ByteArray, lock: ByteArray): ByteArray {
        val r = tweak(e, d, 0)
        try {
            if (addTweak(id, r).contentEquals(lock)) return addScalar(d, r)
            if (addTweak(negatedPoint(id), r).contentEquals(lock)) {
                val minus = negatedScalar(d)
                try {
                    return addScalar(minus, r)
                } finally {
                    Bytes.wipe(minus)
                }
            }
            throw Failure.NotLocked()
        } finally {
            Bytes.wipe(r)
        }
    }

    // MARK: Signing

    /**
     * The key a NUT-10 P2PK secret is locked to, as its `data` names it, as
     * bytes; null for any other secret, or one that asks for a signature over the
     * whole transaction (SIG_ALL), which this signs for nothing.
     */
    fun lockOf(secret: String): ByteArray? {
        if (secret.toByteArray(Charsets.UTF_8).size > LONGEST_SECRET) return null
        val parts = try {
            Json.parse(secret) as? List<*>
        } catch (e: Json.Malformed) {
            null
        } ?: return null
        if (parts.size != 2 || parts[0] != "P2PK") return null
        val body = parts[1] as? Map<*, *> ?: return null
        val key = body["data"] as? String ?: return null
        if (key.length != 66) return null
        val bytes = Bytes.fromHex(key) ?: return null
        if (!isPoint(bytes)) return null
        (body["tags"] as? List<*>)?.forEach { tag ->
            val pair = tag as? List<*> ?: return@forEach
            val name = pair.firstOrNull() as? String ?: return@forEach
            if (name.lowercase() == "sigflag" && pair.size > 1 && (pair[1] as? String)?.uppercase() == "SIG_ALL") return null
        }
        return bytes
    }

    /** One piece to sign: its secret, and the E it carried (`p2pk_e`). */
    class Piece(val secret: String, val e: ByteArray)

    /**
     * `cashuIdSign`'s work: one signature for each piece, in order. Every piece's
     * lock key must be this ID blinded by that piece's own E; one that is not
     * refuses the whole request ([Failure.NotLocked]) and nothing is signed. Each
     * one-time key is wiped before this returns.
     */
    fun sign(seed: NUT13.Seed, pieces: List<Piece>, index: Long = 0): List<ByteArray> {
        if (pieces.isEmpty() || pieces.size > MOST_SECRETS) throw Failure.NotLocked()
        val d = secret(seed, idPath(index))
        val keys = ArrayList<ByteArray>()
        try {
            val id = NUT13.publicKey(d)
            for (piece in pieces) {
                val lock = lockOf(piece.secret) ?: throw Failure.NotLocked()
                keys.add(oneTime(d, id, piece.e, lock))
            }
            return pieces.zip(keys).map { (piece, k) -> schnorr(sha256(piece.secret.toByteArray(Charsets.UTF_8)), k) }
        } finally {
            Bytes.wipe(d)
            keys.forEach { Bytes.wipe(it) }
        }
    }

    /**
     * `cashuIdSignUnblinded`'s work, and only on the receiver's TAKE IT ANYWAY: one
     * signature by the ID key itself for each secret, in order. Every secret's lock
     * key must be the ID as it is (its x, either parity), not a blinding of it; one
     * that is anything else refuses the whole request and nothing is signed. A payer
     * who locked to the bare ID showed the mint the ID at the claim, so the page
     * asks first. The key is wiped before this returns, and never answered.
     */
    fun signUnblinded(seed: NUT13.Seed, secrets: List<String>, index: Long = 0): List<ByteArray> {
        if (secrets.isEmpty() || secrets.size > MOST_SECRETS) throw Failure.NotLocked()
        val d = secret(seed, idPath(index))
        try {
            val x = NUT13.publicKey(d).copyOfRange(1, 33)
            for (text in secrets) {
                val lock = lockOf(text) ?: throw Failure.NotLocked()
                if (!lock.copyOfRange(1, 33).contentEquals(x)) throw Failure.NotLocked()
            }
            return secrets.map { schnorr(sha256(it.toByteArray(Charsets.UTF_8)), d) }
        } finally {
            Bytes.wipe(d)
        }
    }

    /** `cashuIdSign`: {"sigs": [...]}. */
    fun signReply(sigs: List<ByteArray>): String = "{\"sigs\":[" + sigs.joinToString(",") { "\"" + Bytes.hex(it) + "\"" } + "]}"

    // MARK: The payer's name, proved

    /** SHA-256(from prefix ‖ x(d·peer) ‖ E): the same on both sides. */
    fun tag(seed: NUT13.Seed, peer: ByteArray, e: ByteArray, index: Long = 0): ByteArray {
        if (!isPoint(peer) || !isPoint(e)) throw Failure.BadPoint()
        if (!onCurve(peer) || !onCurve(e)) throw Failure.BadPoint()
        val d = secret(seed, idPath(index))
        try {
            val z = multiply(peer, d)
            try {
                return sha256(FROM_PREFIX, z.copyOfRange(1, 33), e)
            } finally {
                Bytes.wipe(z)
            }
        } finally {
            Bytes.wipe(d)
        }
    }

    /** `cashuIdTag`: {"tag": <64 hex>}. */
    fun tagReply(tag: ByteArray): String = "{\"tag\":\"${Bytes.hex(tag)}\"}"

    // MARK: The payer's throwaway keys

    /**
     * The base a payment's throwaway keys come from: HMAC-SHA256 keyed by the
     * paying key, over the pay prefix ‖ the receiver's ID (33) ‖ the payment's
     * index (4, big-endian) ‖ its locktime (8, big-endian). The page makes piece
     * j's key from it. The same words, contact, index and locktime give the same keys.
     */
    fun payBase(seed: NUT13.Seed, id: ByteArray, index: Long, locktime: Long): ByteArray {
        if (!isPoint(id) || index < 0 || index > 0xFFFF_FFFFL || locktime < 0) throw Failure.BadPoint()
        val k = secret(seed, PAY_PATH)
        try {
            val message = PAY_PREFIX + id + ByteArray(4) { (index ushr (8 * (3 - it))).toByte() } +
                ByteArray(8) { (locktime ushr (8 * (7 - it))).toByte() }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(k, "HmacSHA256"))
            return mac.doFinal(message)
        } finally {
            Bytes.wipe(k)
        }
    }

    /** `cashuIdEphemeral`: {"base": <64 hex>}. */
    fun baseReply(base: ByteArray): String = "{\"base\":\"${Bytes.hex(base)}\"}"

    // MARK: Listening on every ID at once

    /** What one listen asks, for every ID it asks: the ID's index and the oldest day it is asked for. */
    data class ListenID(val index: Long, val oldest: Int)

    /** One REQ of a listen: the (index, day) pairs whose sixteen keys it names, the three-day group it belongs to, and its `since`. */
    data class ListenAsk(val pairs: List<Pair>, val group: Int, val since: Long) {
        data class Pair(val index: Long, val day: Int)
    }

    /** The days one listen covers: today and the thirty-two before it. */
    const val WINDOW_DAYS = 33

    /** Days of keys in one group, and one REQ's worth of pairs: three days of sixteen keys fill 48. */
    const val DAYS_PER_GROUP = 3
    const val PAIRS_PER_ASK = 3

    /** The window's groups: eleven. */
    const val GROUPS = (WINDOW_DAYS + DAYS_PER_GROUP - 1) / DAYS_PER_GROUP

    /** The most (index, day) pairs one listen carries; past it the front of the list, the IDs that can wait, is left out. */
    const val MOST_PAIRS = 6144

    /**
     * Every REQ of one listen on `today`, in the order they are to be sent
     * (CashuID.swift `listenAsks`). Each ID's days fall in the window's
     * three-day groups. Group g gets one REQ when it holds nothing, and otherwise
     * the next power of two at or above the REQs its pairs fill, three to a REQ;
     * the rest are filler. One ID alone is the eleven REQs every listen of one ID
     * always was. Every REQ of a group reaches back two days (NIP-59's
     * backdating) before its oldest day.
     *
     * (outside audit #3 M6; iOS 2fa3039a, Build 30) Sent today's group first: a
     * payment made while Foxy was away is on today's keys, and is read in the
     * first seconds of the listen, not after every older day. Each group is its
     * filler first and then its real REQs in the order of the IDs given (the page
     * puts the IDs that matter most last). Of today's group, its last
     * [TODAY_KEPT_OPEN] REQs go first, and the inbox keeps them open ([todayFirst],
     * IdInbox.stayOpen) to hear payments made while Foxy is in front; then the
     * older groups, newest first; then the rest of today's group, last, where the
     * REQs sent last stay open as before.
     */
    fun listenAsks(given: List<ListenID>, today: Int): List<ListenAsk> {
        val first = today - (WINDOW_DAYS - 1)
        val ids = ArrayList<ListenID>()
        val seen = HashSet<Long>()
        for (one in given) {
            if (one.index < 0 || one.index >= INDEX_LIMIT || one.oldest > today || one.index in seen) continue
            seen.add(one.index)
            ids.add(ListenID(one.index, maxOf(first, one.oldest)))
        }
        // past the most a listen carries, the front of the list waits for the next one
        var count = ids.sumOf { today - it.oldest + 1 }
        while (count > MOST_PAIRS && ids.isNotEmpty()) count -= today - ids.removeAt(0).oldest + 1
        val out = ArrayList<ListenAsk>()
        for (group in GROUPS - 1 downTo 0) {
            val days = (0 until DAYS_PER_GROUP).map { today - group * DAYS_PER_GROUP - it }
            val since = days.min() * 86_400L - 172_800L
            val pairs = ArrayList<ListenAsk.Pair>()
            for (one in ids) for (day in days) if (day >= one.oldest) pairs.add(ListenAsk.Pair(one.index, day))
            val real = (pairs.size + PAIRS_PER_ASK - 1) / PAIRS_PER_ASK
            var asks = 1
            while (asks < real) asks *= 2
            repeat(asks - real) { out.add(ListenAsk(emptyList(), group, since)) }
            for (at in pairs.indices step PAIRS_PER_ASK) out.add(ListenAsk(pairs.subList(at, minOf(pairs.size, at + PAIRS_PER_ASK)).toList(), group, since))
        }
        // (built oldest group first, as before; sent as the doc comment says)
        val todays = out.filter { it.group == 0 }
        val kept = todays.takeLast(TODAY_KEPT_OPEN)
        val rest = todays.dropLast(kept.size)
        // the older groups newest first, each in its own order
        val older = (1 until GROUPS).flatMap { g -> out.filter { it.group == g } }
        return kept + older + rest
    }

    /**
     * How many of today's REQs go first and stay open: half of the sixteen an
     * Ecash ID's inbox holds open at once (IdInbox.MOST_OPEN_ASKS), so the older
     * groups still go eight at a time (iOS 2fa3039a `todayKeptOpen`).
     */
    const val TODAY_KEPT_OPEN = 8

    /** The REQs at the head of a listen's plan that are today's ([listenAsks]): the ones the inbox keeps open. */
    fun todayFirst(plan: List<ListenAsk>): Int = plan.takeWhile { it.group == 0 }.size

    // MARK: The drop boxes: the delivery key's rotating children

    /**
     * tⱼ for the delivery key's x-only half, a UTC day and a slot:
     * SHA-256("foxy-cashu-id-drop-v1" ‖ Q ‖ day (4, big-endian) ‖ j), once more
     * with 0xFF appended if not 0 < t < n. A payment is wrapped to one of a day's
     * sixteen keys x(lift_x(Q) + tⱼ·G), never to Q, so the relays are asked for a
     * day's keys and never for Q. The caller wipes it.
     */
    fun dropTweak(nostr: ByteArray, day: Long, slot: Int): ByteArray {
        if (nostr.size != 32 || slot !in 0 until DROP_SLOTS || day < 0 || day > 0xFFFF_FFFFL) throw Failure.BadPoint()
        return hashedTweak(DROP_PREFIX + nostr + ByteArray(4) { (day ushr (8 * (3 - it))).toByte() } + byteArrayOf(slot.toByte()))
    }

    /** An ANY WALLET request's tweak, by its 4-byte id: a key no other request names, and not Q. */
    fun anyTweak(nostr: ByteArray, id: ByteArray): ByteArray {
        if (nostr.size != 32 || id.size != 4) throw Failure.BadPoint()
        return hashedTweak(ANY_PREFIX + nostr + id)
    }

    /** x(lift_x(Q) + t·G): what a payer wraps to. */
    private fun moved(nostr: ByteArray, tweak: ByteArray): ByteArray {
        if (nostr.size != 32) throw Failure.BadPoint()
        return addTweak(byteArrayOf(2) + nostr, tweak).copyOfRange(1, 33)
    }

    /** q′ + t, the secret of x(lift_x(Q) + t·G) for the delivery key's secret q (q′ is q or n − q, whichever has the even point). */
    private fun movedSecret(q: ByteArray, tweak: ByteArray): ByteArray {
        val odd = NUT13.publicKey(q)[0].toInt() == 3
        val even = if (odd) negatedScalar(q) else q.copyOf()
        try {
            return addScalar(even, tweak)
        } finally {
            Bytes.wipe(even)
        }
    }

    /** key(day, j), x-only: the payer's half. */
    fun dropKey(nostr: ByteArray, day: Long, slot: Int): ByteArray {
        val t = dropTweak(nostr, day, slot)
        try {
            return moved(nostr, t)
        } finally {
            Bytes.wipe(t)
        }
    }

    /** An ANY WALLET request's key, x-only. */
    fun anyKey(nostr: ByteArray, id: ByteArray): ByteArray {
        val t = anyTweak(nostr, id)
        try {
            return moved(nostr, t)
        } finally {
            Bytes.wipe(t)
        }
    }

    /** The secrets of every slot of every day named, day by day in the order given, slot 0 first. The caller wipes them. */
    fun dropSecrets(q: ByteArray, days: List<Long>): List<ByteArray> {
        val nostr = xOnly(q)
        val out = ArrayList<ByteArray>()
        try {
            for (day in days) for (slot in 0 until DROP_SLOTS) {
                val t = dropTweak(nostr, day, slot)
                try {
                    out.add(movedSecret(q, t))
                } finally {
                    Bytes.wipe(t)
                }
            }
        } catch (e: Exception) {
            out.forEach { Bytes.wipe(it) }
            throw e
        }
        return out
    }

    /** The secret of each ANY WALLET request's key, in the order given. The caller wipes them. */
    fun anySecrets(q: ByteArray, ids: List<ByteArray>): List<ByteArray> {
        val nostr = xOnly(q)
        val out = ArrayList<ByteArray>()
        try {
            for (id in ids) {
                val t = anyTweak(nostr, id)
                try {
                    out.add(movedSecret(q, t))
                } finally {
                    Bytes.wipe(t)
                }
            }
        } catch (e: Exception) {
            out.forEach { Bytes.wipe(it) }
            throw e
        }
        return out
    }
}
