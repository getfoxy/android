package io.islandbitcoin.foxy.keychain

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.nostr.NostrCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Ecash ID's keys, NUT-28's blinding, a payment's one-time key, the payer's
 * proved name and the payer's throwaway keys ([CashuID]), held to
 * fixtures/cashu-id-vectors.json, the iOS app's own vectors: NUT-28's from the
 * spec, and Foxy's made by BigInt arithmetic that shares no code with
 * libsecp256k1. Ported case for case from FoxyTests/CashuIDTests.swift.
 */
@Suppress("UNCHECKED_CAST")
class CashuIDTest {
    /** The phrase the iOS harness gives a phone. */
    private val phone = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    /** m/129373'/20'/1'/0'/0' of that phrase. */
    private val q = "25f4589423e0743eab93d96ab27d7de24fdb0ddf382405e6ca7c892321b990f7"

    private val all = TestSupport.fixture("cashu-id-vectors.json") as Map<String, Any?>
    private val nut28 = all["nut28"] as Map<String, Any?>
    private val foxy = all["foxy"] as Map<String, Any?>
    private val drop = all["drop"] as Map<String, Any?>
    private val several = all["several"] as List<Map<String, Any?>>

    private fun Map<String, Any?>.s(key: String): String = this[key] as String
    private fun Map<String, Any?>.n(key: String): Long = (this[key] as Double).toLong()
    private fun b(hex: String): ByteArray = Bytes.fromHex(hex)!!
    private fun h(bytes: ByteArray): String = Bytes.hex(bytes)
    private fun seed(): NUT13.Seed = NUT13.seed(phone)

    private fun env(words: String = phone): SeedEnvironment {
        val dir = TestSupport.tempDir("cashu-id")
        return SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Found(NUT13.seed(words)) },
            seedPresent = { true },
            write = { null },
            counters = CounterStore(dir),
            candidates = SeedCandidates(),
            wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE },
            migrationWindowOpen = { false },
            closeMigrationWindow = {},
            flags = Flags(dir),
        )
    }

    private fun throwsFailure(expected: Class<out CashuID.Failure>? = null, block: () -> Unit) {
        try {
            block()
        } catch (e: CashuID.Failure) {
            if (expected != null) assertEquals(expected, e.javaClass)
            return
        } catch (e: Exception) {
            if (expected != null) fail("$e, not ${expected.simpleName}")
            return
        }
        fail("nothing was thrown")
    }

    private fun secret(key: String, refund: String): String =
        "[\"P2PK\",{\"nonce\":\"00\",\"data\":\"$key\",\"tags\":[[\"locktime\",\"1900000000\"],[\"refund\",\"$refund\"]]}]"

    @Test
    fun theKeysAtTheirOwnPaths() {
        val s = seed()
        assertEquals(foxy.s("d"), h(CashuID.secret(s, CashuID.ID_PATH)))
        assertEquals(q, h(CashuID.secret(s, CashuID.DELIVERY_PATH)))
        assertEquals(foxy.s("pay"), h(CashuID.secret(s, CashuID.PAY_PATH)))
        // the recovery key, m/129373'/20'/3'/0'/0': its own path, and none of the others
        assertArrayEquals(longArrayOf(3, 0, 0), CashuID.RECOVERY_PATH)
        assertEquals(foxy.s("recoverySecret"), h(CashuID.secret(s, CashuID.RECOVERY_PATH)))
        assertEquals(foxy.s("recoverySecret"), h(SeedActions.cashuIdRecoverySecret(env())))
        val keys = CashuID.publicKeys(s)
        assertEquals(foxy.s("id"), h(keys.id))
        assertEquals(foxy.s("nostr"), h(keys.nostr))
        assertEquals(foxy.s("recovery"), h(keys.recovery))
        assertFalse(keys.recovery.contentEquals(keys.nostr))
        // the binding signature has no auxiliary randomness: the same every time, and the harness's own
        assertEquals(foxy.s("bindSig"), h(keys.sig))
        assertArrayEquals(keys.sig, CashuID.publicKeys(s).sig)
        assertEquals(
            "{\"id\":\"${foxy.s("id")}\",\"nostr\":\"${foxy.s("nostr")}\",\"sig\":\"${foxy.s("bindSig")}\",\"recovery\":\"${foxy.s("recovery")}\"}",
            CashuID.publicReply(keys),
        )
        // and none is a lock key a payment request takes (m/129373'/10'/0'/0'/i)
        val locks = P2PK.publicKeys(s, 0, 16).map { h(it) }
        assertFalse(foxy.s("id") in locks)
    }

    /** NUT-28's own vectors: the shared x, every slot's r and P′, and the one-time key for a receiver of the other parity. */
    @Test
    fun nut28Vectors() {
        val z = CashuID.multiply(b(nut28.s("P")), b(nut28.s("e")))
        assertEquals(nut28.s("Zx"), h(z.copyOfRange(1, 33)))
        // the receiver's side gives the same x
        val z2 = CashuID.multiply(b(nut28.s("E")), b(nut28.s("p")))
        assertEquals(nut28.s("Zx"), h(z2.copyOfRange(1, 33)))
        assertEquals(nut28.s("E"), h(NUT13.publicKey(b(nut28.s("e")))))
        assertEquals(nut28.s("pG"), h(NUT13.publicKey(b(nut28.s("p")))))
        val r = nut28["r"] as List<String>
        val blinded = nut28["blinded"] as List<String>
        for (slot in 0 until 11) {
            assertEquals("r$slot", r[slot], h(CashuID.tweak(b(nut28.s("Zx")), slot)))
            assertEquals("P′$slot", blinded[slot], h(CashuID.blind(b(nut28.s("P")), b(nut28.s("e")), slot)))
        }
        // P was blinded with the 02 parity of a key whose natural point is 03: −p + r₀
        val k = CashuID.oneTime(b(nut28.s("p")), b(nut28.s("pG")), b(nut28.s("E")), b(blinded[0]))
        assertEquals(nut28.s("skNeg0"), h(k))
        assertNotEquals(nut28.s("skStd0"), h(k))
        // a slot-1 key is not the lock key, and no one-time key comes of it
        throwsFailure(CashuID.Failure.NotLocked::class.java) {
            CashuID.oneTime(b(nut28.s("p")), b(nut28.s("pG")), b(nut28.s("E")), b(blinded[1]))
        }
    }

    /** Foxy's own: the ID blinded at slot 0 by e = 3, the refund key at slot 1, the one-time key both ways, the tag and the base. */
    @Test
    fun foxyVectors() {
        val v = foxy
        assertEquals(v.s("E"), h(NUT13.publicKey(b(v.s("e")))))
        assertEquals(v.s("L"), h(CashuID.blind(b(v.s("id")), b(v.s("e")), 0)))
        assertEquals(v.s("refundBlinded"), h(CashuID.blind(b(v.s("refund")), b(v.s("e")), 1)))
        assertEquals(v.s("r0"), h(CashuID.tweak(b(v.s("E")), b(v.s("d")), 0)))
        val k = CashuID.oneTime(b(v.s("d")), b(v.s("id")), b(v.s("E")), b(v.s("L")))
        assertEquals(v.s("k"), h(k))
        assertEquals(v.s("L"), h(NUT13.publicKey(k)))
        assertEquals(v.s("kOfNegatedId"), h(CashuID.oneTime(b(v.s("d")), b(v.s("id")), b(v.s("E")), b(v.s("lockOfNegatedId")))))
        // the ID key itself is not a lock this signs for
        throwsFailure { CashuID.oneTime(b(v.s("d")), b(v.s("id")), b(v.s("E")), b(v.s("id"))) }
        assertEquals(v.s("tag"), h(CashuID.tag(seed(), b(v.s("peer")), b(v.s("E")))))
        val index = v.n("baseIndex")
        val locktime = v.n("baseLocktime")
        assertEquals(v.s("base"), h(CashuID.payBase(seed(), b(v.s("peer")), index, locktime)))
        assertNotEquals(v.s("base"), h(CashuID.payBase(seed(), b(v.s("peer")), index + 1, locktime)))
        assertNotEquals(v.s("base"), h(CashuID.payBase(seed(), b(v.s("peer")), index, locktime + 1)))
        // the page's piece keys from it (08e-cashu-id.js cidPieceKey): SHA-256(base ‖ j as two bytes)
        assertEquals(v.s("piece0"), h(NostrCrypto.sha256(b(v.s("base")) + byteArrayOf(0, 0))))
        assertEquals(v.s("piece1"), h(NostrCrypto.sha256(b(v.s("base")) + byteArrayOf(0, 1))))
    }

    /** The drop boxes: the payer's key from the delivery key alone, the receiver's secret from q, both the vectors'. */
    @Test
    fun dropBoxVectors() {
        val nostr = b(foxy.s("nostr"))
        val base = b(q)
        val day = drop.n("day")
        val slots = drop["slots"] as List<Map<String, Any?>>
        assertEquals("the vectors' delivery key has the odd point", 3, NUT13.publicKey(base)[0].toInt())
        for (slot in slots) {
            val j = slot.n("slot").toInt()
            assertEquals(slot.s("tweak"), h(CashuID.dropTweak(nostr, day, j)))
            assertEquals(slot.s("key"), h(CashuID.dropKey(nostr, day, j)))
        }
        assertEquals(drop.s("nextDayKey0"), h(CashuID.dropKey(nostr, day + 1, 0)))
        val secrets = CashuID.dropSecrets(base, listOf(day))
        assertEquals(CashuID.DROP_SLOTS, secrets.size)
        for (slot in slots) assertEquals(slot.s("secret"), h(secrets[slot.n("slot").toInt()]))
        // every secret opens its own key; a day's sixteen keys are sixteen, none the delivery key, none the next day's
        val keys = secrets.map { h(NostrCrypto.publicKey(it)) }
        val next = (0 until CashuID.DROP_SLOTS).map { h(CashuID.dropKey(nostr, day + 1, it)) }
        for ((j, key) in keys.withIndex()) assertEquals(h(CashuID.dropKey(nostr, day, j)), key)
        assertEquals(CashuID.DROP_SLOTS, keys.toSet().size)
        assertFalse(h(nostr) in keys)
        assertTrue(keys.none { it in next })
        // an ANY WALLET request's key
        val id = b(drop.s("anyId"))
        assertEquals(drop.s("anyKey"), h(CashuID.anyKey(nostr, id)))
        val any = CashuID.anySecrets(base, listOf(id))
        assertEquals(listOf(drop.s("anySecret")), any.map { h(it) })
        assertEquals(drop.s("anyKey"), h(NostrCrypto.publicKey(any[0])))
        // refused: a slot past fifteen, a key of the wrong length, an id of the wrong length
        throwsFailure { CashuID.dropKey(nostr, day, 16) }
        throwsFailure { CashuID.dropKey(nostr.copyOf(31), day, 0) }
        throwsFailure { CashuID.anyKey(nostr, byteArrayOf(1, 2, 3)) }
    }

    /**
     * The phone's two refusals are words the pinned page reads (its `cidTake`: "not locked to this … ID|not a payment to
     * this … ID", then the payment is dropped rather than tried again for ever). Held to the page in core/web, whatever
     * the ID is called there: Android said "Ecash ID" up to b1bde18, which the page's test never matched.
     */
    @Test
    fun theRefusalsAreTheWordsThePageReads() {
        val page = java.io.File(io.islandbitcoin.foxy.TestSupport.core, "web/foxy-wallet.js").readText()
        val found = Regex("""if \(/(not locked to this [^/]*)/i\.test\(why\)\)""").find(page)
        assertNotNull("the page's test for the phone's no", found)
        val pageRule = Regex(found!!.groupValues[1], RegexOption.IGNORE_CASE)
        assertTrue(SeedActions.NOT_LOCKED, pageRule.containsMatchIn(SeedActions.NOT_LOCKED))
        assertTrue(SeedActions.NOT_A_PAYMENT, pageRule.containsMatchIn(SeedActions.NOT_A_PAYMENT))
    }

    /**
     * The keeper's 2026-11-19 rename: an ID is shown as `ecashid1…` and was `foxyid1…` up to Build 27. Both spellings of
     * one ID carry the same body (base64url, no padding), so they are one contact when the decoded bodies are compared,
     * and the body holds the ID's own keys and its binding signature.
     */
    @Test
    fun anIdsTwoPrefixesCarryOneBody() {
        fun body(text: String): ByteArray {
            val rest = when {
                text.startsWith("ecashid1") -> text.removePrefix("ecashid1")
                text.startsWith("foxyid1") -> text.removePrefix("foxyid1")
                else -> error("not an ID: ${text.take(10)}")
            }
            assertTrue(rest.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
            return java.util.Base64.getUrlDecoder().decode(rest)
        }
        for (v in several) {
            val old = v.s("text")
            val new = v.s("textEcash")
            assertTrue(old.startsWith("foxyid1") && new.startsWith("ecashid1"))
            val a = body(old)
            assertArrayEquals("one contact: the same body under both prefixes", a, body(new))
            assertEquals(v.s("id"), h(a.copyOfRange(1, 34)))
            assertEquals(v.s("nostr"), h(a.copyOfRange(34, 66)))
            assertEquals(v.s("sig"), h(a.copyOfRange(66, 130)))
        }
    }

    /** ID k at m/129373'/20'/0'/0'/k' and m/129373'/20'/1'/0'/k': index 0 is the one ID of every build before, byte for byte. */
    @Test
    fun severalIdsAtTheirOwnPaths() {
        val s = seed()
        assertEquals(listOf(0L, 1L, 7L, 1000L, 2_147_483_647L), several.map { it.n("index") })
        assertArrayEquals(CashuID.ID_PATH, CashuID.idPath(0))
        assertArrayEquals(CashuID.DELIVERY_PATH, CashuID.deliveryPath(0))
        assertEquals(foxy.s("d"), several[0].s("d"))
        assertEquals(foxy.s("bindSig"), several[0].s("sig"))
        val seen = HashSet<String>()
        for (v in several) {
            val index = v.n("index")
            assertEquals("d of $index", v.s("d"), h(CashuID.secret(s, CashuID.idPath(index))))
            assertEquals("q of $index", v.s("q"), h(CashuID.secret(s, CashuID.deliveryPath(index))))
            val keys = CashuID.publicKeys(s, index)
            assertEquals(v.s("id"), h(keys.id))
            assertEquals(v.s("nostr"), h(keys.nostr))
            assertEquals(v.s("sig"), h(keys.sig))
            assertEquals("one recovery key for every ID", foxy.s("recovery"), h(keys.recovery))
            for (part in listOf("d", "q", "id", "nostr", "sig")) assertTrue("nothing shared between IDs", seen.add(v.s(part)))
        }
        // past the last hardened child: no key
        throwsFailure { CashuID.secret(s, CashuID.idPath(CashuID.INDEX_LIMIT)) }
        throwsFailure { CashuID.publicKeys(s, CashuID.INDEX_LIMIT) }
        // none is a lock key a payment request takes, nor the paying or recovery key
        val locks = P2PK.publicKeys(s, 0, 16).map { h(it) }.toSet()
        assertTrue(several.none { it.s("id") in locks })
        val pay = h(CashuID.secret(s, CashuID.PAY_PATH))
        val rec = h(CashuID.secret(s, CashuID.RECOVERY_PATH))
        assertTrue(several.none { it.s("d") in listOf(pay, rec) || it.s("q") in listOf(pay, rec) })
        // the delivery keys of a hundred indexes: a hundred, none another's
        assertEquals(100, (0 until 100L).map { h(CashuID.publicKeys(s, it).nostr) }.toSet().size)
    }

    /** ID 7's payments are signed by ID 7's key and no other; the payer's name is proved with the ID it was paid to. */
    @Test
    fun signsByTheIndexItWasPaidTo() {
        val s = seed()
        val v = foxy
        val seven = b(several[2].s("id"))
        val lock = CashuID.blind(seven, b(v.s("e")), 0)
        val piece = CashuID.Piece(secret(h(lock), v.s("refundBlinded")), b(v.s("E")))
        assertEquals(1, CashuID.sign(s, listOf(piece), 7).size)
        for (other in listOf(0L, 1L, 1000L)) throwsFailure(CashuID.Failure.NotLocked::class.java) { CashuID.sign(s, listOf(piece), other) }
        // the tag from both sides: the payer (another seed, ID 0) over ID 7, and ID 7 over the payer's ID
        val payer = NUT13.seed("legal winner thank year wave sausage worth useful legal winner thank yellow")
        val payerId = CashuID.publicKeys(payer).id
        val fromPayer = CashuID.tag(payer, seven, b(v.s("E")))
        assertArrayEquals(fromPayer, CashuID.tag(s, payerId, b(v.s("E")), 7))
        assertFalse(fromPayer.contentEquals(CashuID.tag(s, payerId, b(v.s("E")), 0)))
        // the actions with an index, and none past the last
        val env = env()
        assertNotNull(SeedActions.cashuIdSign(listOf(piece), 7, env).text)
        assertEquals("That ecash is not locked to this Ecash ID.", SeedActions.cashuIdSign(listOf(piece), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdSign(listOf(piece), CashuID.INDEX_LIMIT, env).error)
        val k = several[3]
        assertEquals(
            "{\"id\":\"${k.s("id")}\",\"nostr\":\"${k.s("nostr")}\",\"sig\":\"${k.s("sig")}\",\"recovery\":\"${v.s("recovery")}\"}",
            SeedActions.cashuIdPublic(env, 1000).text,
        )
        assertEquals("bad request", SeedActions.cashuIdPublic(env, CashuID.INDEX_LIMIT).error)
        assertEquals("{\"tag\":\"${h(fromPayer)}\"}", SeedActions.cashuIdTag(payerId, b(v.s("E")), 7, env).text)
        val qs = SeedActions.cashuIdDeliverySecrets(env, listOf(0L, 7L, 1000L))
        assertEquals(listOf(several[0].s("q"), several[2].s("q"), several[3].s("q")), qs.map { h(it) })
    }

    /**
     * One listen of several IDs ([CashuID.listenAsks]): the counts the iOS suite prices the table by; (outside audit #3 M6,
     * iOS 2fa3039a CashuIDTests) today's group first (its last eight, the IDs given last, which stay open), then the older
     * groups newest first, then the rest of today's.
     */
    @Test
    fun listenAsksPackEveryIdTheWayTheDocSays() {
        val today = 20_770
        val one = CashuID.listenAsks(listOf(CashuID.ListenID(0, today)), today)
        assertEquals(11, one.size)
        assertEquals("today's group first, then the older ones newest first", (0 until 11).toList(), one.map { it.group })
        for (ask in one) assertEquals(((today - ask.group * 3 - 2) * 86_400L) - 172_800L, ask.since)
        assertEquals(listOf(CashuID.ListenAsk.Pair(0, today)), one.first().pairs)
        assertEquals(0, one.drop(1).count { it.pairs.isNotEmpty() })
        assertEquals("today's REQ is kept open", 1, CashuID.todayFirst(one))
        val away = CashuID.listenAsks(listOf(CashuID.ListenID(0, today - 40)), today)
        assertEquals("a month away: the same eleven", 11, away.size)
        assertEquals(33, away.flatMap { it.pairs }.size)
        assertEquals(one.map { it.since }, away.map { it.since })
        fun count(n: Int, oldest: Int) = CashuID.listenAsks((0 until n).map { CashuID.ListenID(it.toLong(), oldest) }, today).size
        assertEquals(12, count(5, today))
        assertEquals(42, count(50, today))
        assertEquals(704, count(50, today - 32))
        val fifty = CashuID.listenAsks((0 until 50).map { CashuID.ListenID((49 - it).toLong(), today) }, today)
        assertTrue(fifty.all { it.pairs.size <= CashuID.PAIRS_PER_ASK })
        val byGroup = fifty.groupingBy { it.group }.eachCount()
        assertTrue("a power of two a group", byGroup.values.all { it > 0 && (it and (it - 1)) == 0 })
        // today's group: 32 REQs; its last eight go first and stay open, the ID given last among them; the rest of it goes last
        assertEquals(CashuID.TODAY_KEPT_OPEN, CashuID.todayFirst(fifty))
        assertEquals("the ID given last is in the REQs kept open", 0L, fifty.take(CashuID.TODAY_KEPT_OPEN).last().pairs.last().index)
        assertEquals("the older groups, newest first", (1..10).toList(), fifty.drop(CashuID.TODAY_KEPT_OPEN).take(10).map { it.group })
        assertTrue("the rest of today's, last", fifty.takeLast(byGroup.getValue(0) - CashuID.TODAY_KEPT_OPEN).all { it.group == 0 })
        assertEquals(50, fifty.flatMap { it.pairs }.size)
        assertEquals("no pair twice", 50, fifty.flatMap { it.pairs }.toSet().size)
        // an index named twice, one past the last, a day after today: dropped
        val odd = CashuID.listenAsks(
            listOf(CashuID.ListenID(3, today), CashuID.ListenID(3, today - 5), CashuID.ListenID(CashuID.INDEX_LIMIT, today), CashuID.ListenID(4, today + 1)),
            today,
        )
        assertEquals(listOf(CashuID.ListenAsk.Pair(3, today)), odd.flatMap { it.pairs })
        // past the most one listen carries, the front of the list waits
        val capped = CashuID.listenAsks((0 until 300).map { CashuID.ListenID((299 - it).toLong(), today - 32) }, today)
        val indexes = capped.flatMap { it.pairs }.map { it.index }.toSet()
        assertEquals((CashuID.MOST_PAIRS / 33) * 33, capped.flatMap { it.pairs }.size)
        assertTrue(0L in indexes)
        assertFalse(299L in indexes)
    }

    @Test
    fun signsOnlyWhatIsLockedToItsBlindedKey() {
        val v = foxy
        val s = seed()
        val e = b(v.s("E"))
        val one = CashuID.Piece(secret(v.s("L"), v.s("refundBlinded")), e)
        val sigs = CashuID.sign(s, listOf(one, one))
        assertEquals(2, sigs.size)
        // each verifies under L′, over SHA-256 of its secret: NUT-11's witness
        val digest = NostrCrypto.sha256(one.secret.toByteArray(Charsets.UTF_8))
        for (sig in sigs) assertTrue(Secp256k1.verifySchnorr(sig, digest, b(v.s("L")).copyOfRange(1, 33)))
        // nothing signed when one piece is locked elsewhere: the ID key itself, or this key under another E
        throwsFailure(CashuID.Failure.NotLocked::class.java) { CashuID.sign(s, listOf(one, CashuID.Piece(secret(v.s("id"), v.s("refund")), e))) }
        throwsFailure(CashuID.Failure.NotLocked::class.java) { CashuID.sign(s, listOf(CashuID.Piece(one.secret, b(v.s("peer"))))) }
        // nor the refund key's slot
        throwsFailure { CashuID.sign(s, listOf(CashuID.Piece(secret(v.s("refundBlinded"), v.s("refund")), e))) }
        // never over the whole transaction, nor any other kind
        assertNull(CashuID.lockOf("[\"P2PK\",{\"nonce\":\"00\",\"data\":\"${v.s("L")}\",\"tags\":[[\"sigflag\",\"SIG_ALL\"]]}]"))
        assertNull(CashuID.lockOf("[\"HTLC\",{\"nonce\":\"00\",\"data\":\"${v.s("L")}\"}]"))
        // an E that is no point
        throwsFailure { CashuID.sign(s, listOf(CashuID.Piece(one.secret, byteArrayOf(2) + ByteArray(32)))) }
    }

    /** TAKE IT ANYWAY: the ID key's own signature, only over secrets locked to the ID as it is, either parity. */
    @Test
    fun signsUnblindedOnlyWhatIsLockedToTheIdItself() {
        val v = foxy
        val s = seed()
        val id = v.s("id")
        val bare = secret(id, v.s("refund"))
        val bareOther = secret((if (id.startsWith("02")) "03" else "02") + id.drop(2), v.s("refund"))
        val sigs = CashuID.signUnblinded(s, listOf(bare, bareOther))
        assertEquals(2, sigs.size)
        for ((sig, text) in sigs.zip(listOf(bare, bareOther))) {
            assertTrue(Secp256k1.verifySchnorr(sig, NostrCrypto.sha256(text.toByteArray(Charsets.UTF_8)), b(id).copyOfRange(1, 33)))
        }
        // a blinded key, the refund key, or one bare and one not: nothing is signed
        for (list in listOf(listOf(secret(v.s("L"), v.s("refundBlinded"))), listOf(secret(v.s("refund"), v.s("refund"))),
            listOf(bare, secret(v.s("L"), v.s("refundBlinded"))))) {
            throwsFailure(CashuID.Failure.NotLocked::class.java) { CashuID.signUnblinded(s, list) }
        }
        throwsFailure { CashuID.signUnblinded(s, emptyList()) }
        val env = env()
        val reply = SeedActions.cashuIdSignUnblinded(listOf(bare), 0, env)
        assertNotNull(reply.text)
        assertFalse(reply.text!!.contains(v.s("d")))
        assertEquals("That ecash is not locked to this Ecash ID.", SeedActions.cashuIdSignUnblinded(listOf(secret(v.s("L"), v.s("refundBlinded"))), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdSignUnblinded(listOf("[\"HTLC\",{\"nonce\":\"00\",\"data\":\"$id\"}]"), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdSignUnblinded(emptyList(), 0, env).error)
    }

    @Test
    fun theActionsAnswerNoPrivateKey() {
        val v = foxy
        val env = env()
        val pub = SeedActions.cashuIdPublic(env, 0)
        assertEquals("{\"id\":\"${v.s("id")}\",\"nostr\":\"${v.s("nostr")}\",\"sig\":\"${v.s("bindSig")}\",\"recovery\":\"${v.s("recovery")}\"}", pub.text)
        val piece = CashuID.Piece(secret(v.s("L"), v.s("refundBlinded")), b(v.s("E")))
        val signed = SeedActions.cashuIdSign(listOf(piece), 0, env)
        assertNotNull(signed.text)
        val tag = SeedActions.cashuIdTag(b(v.s("peer")), b(v.s("E")), 0, env)
        assertEquals("{\"tag\":\"${v.s("tag")}\"}", tag.text)
        val base = SeedActions.cashuIdEphemeral(b(v.s("peer")), v.n("baseIndex"), v.n("baseLocktime"), env)
        assertEquals("{\"base\":\"${v.s("base")}\"}", base.text)
        for (reply in listOf(pub.text!!, signed.text!!, tag.text!!, base.text!!)) {
            for (secret in listOf(v.s("d"), q, v.s("k"), v.s("r0"), v.s("pay"), v.s("recoverySecret"))) assertFalse(reply.contains(secret))
        }
        assertEquals("That ecash is not locked to this Ecash ID.",
            SeedActions.cashuIdSign(listOf(CashuID.Piece(secret(v.s("id"), v.s("refund")), b(v.s("E")))), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdSign(listOf(CashuID.Piece(piece.secret, byteArrayOf(1, 2, 3))), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdSign(emptyList(), 0, env).error)
        assertEquals("bad request", SeedActions.cashuIdTag(byteArrayOf(2, 3), b(v.s("E")), 0, env).error)
        // no seed: the seed actions' own words
        val none = SeedEnvironment(
            savedSeed = { SeedVault.SecretsSeed.Absent }, seedPresent = { false }, write = { null },
            counters = CounterStore(TestSupport.tempDir("cid-none")), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(TestSupport.tempDir("cid-none-f")),
        )
        assertEquals("no seed", SeedActions.cashuIdPublic(none, 0).error)
    }
}
