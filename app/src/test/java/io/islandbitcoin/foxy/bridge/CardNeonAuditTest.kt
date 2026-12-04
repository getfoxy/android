package io.islandbitcoin.foxy.bridge

import fr.acinq.secp256k1.Secp256k1
import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardLink
import io.islandbitcoin.foxy.flashcard.CardLinkError
import io.islandbitcoin.foxy.keychain.Bytes
import io.islandbitcoin.foxy.keychain.CardOwner
import io.islandbitcoin.foxy.keychain.CardOwner.Figure
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.NUT13
import io.islandbitcoin.foxy.keychain.P2PK
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executor

/**
 * The neon audit's card and lock-key highs on Android (2026-11-25), each with the reviewer's proof turned round
 * (NeonCardProofTest, scratch): FOXY-HIGH-16 (an unproved read's figures and record), -17 (a REFRESH header far from the
 * clock), -18 (a claim for another owner key, PIN tries) and -19 (lock keys past what a restore walks). Ported in
 * intent from the iOS builder's b32/ios-native.
 */
class CardNeonAuditTest {
    private val ok = byteArrayOf(0x90.toByte(), 0x00)
    private val secret = ByteArray(31) { 0x11 } + byteArrayOf(0x01)
    private val cardKey: ByteArray = NUT13.publicKey(secret)
    private val k = ByteArray(33) { 0x11 }.also { it[0] = 0x02 }
    private val nonce = ByteArray(16) { 7 }

    private fun u32(n: Long) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun sha(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    // MARK: FOXY-HIGH-17

    private val now = 1_790_000_000L

    /** A block header (80 bytes) whose time (bytes 68 to 71, little-endian) is `time`; 81 bytes with the back form's 01. */
    private fun header(time: Long, back: Boolean = false): ByteArray {
        val h = ByteArray(80) { 0x33 }
        for (i in 0 until 4) h[68 + i] = (time shr (8 * i)).toByte()
        return if (back) h + byteArrayOf(0x01) else h
    }

    @Test
    fun aRefreshHeaderMoreThanThreeHoursFromTheClockIsNotSignedUnasked() {
        val seen = CardOwner.Seen(owned = true, key = k)
        fun unasked(value: ByteArray) = CardOwner.signsUnasked(CardOwner.SignRequest(k, CardOwner.Label.REFRESH, nonce, value), seen, nowS = now)
        for (back in listOf(false, true)) {
            assertTrue("a fresh header ($back)", unasked(header(now - 600, back)))
            assertTrue("three hours back, the edge", unasked(header(now - 3 * 3600, back)))
            assertTrue("three hours ahead, the edge", unasked(header(now + 3 * 3600, back)))
            assertFalse("a day back: a rewind (the reviewer's proof)", unasked(header(now - 86_400, back)))
            assertFalse("three hours and a second back", unasked(header(now - 3 * 3600 - 1, back)))
            assertFalse("far ahead", unasked(header(now + 86_400, back)))
        }
        // the reviewer's own bytes: 0x33 everywhere, a time decades off
        assertFalse(unasked(ByteArray(81) { 0x33 }.also { it[80] = 0x01 }))
        // and through way(): no yes, nothing signs it
        assertNull(CardOwner.way(CardOwner.SignRequest(k, CardOwner.Label.REFRESH, nonce, header(now - 86_400)), seen, emptyList(), emptyList(), emptyList(), now))
    }

    // MARK: FOXY-HIGH-16

    @Test
    fun anUnprovedReadAdoptsNoFiguresAndRaisesNothingUnasked() {
        val big = CardOwner.MOST_FIGURE
        val rogue = CardOwner.Seen(owned = true, granted = true, key = k, limits = mapOf(Figure.DAY to big, Figure.TAP to big, Figure.NO_PIN to big))
        assertNull("no figures adopted from a read with no proof", CardOwner.figuresAdopted(k, rogue, emptyList(), lifted = false))
        val proved = rogue.copy().also { it.proved = true }
        assertEquals(mapOf(Figure.DAY to big, Figure.TAP to big, Figure.NO_PIN to big), CardOwner.figuresAdopted(k, proved, emptyList(), lifted = false))
        // and the rate is taken as agreed only from a card that proved its key
        val said = CardOwner.Seen(owned = true, granted = true, key = k, said = 1000L)
        assertFalse(CardOwner.seedsAgreed(k, said, emptyList()))
        assertTrue(CardOwner.seedsAgreed(k, said.copy().also { it.proved = true }, emptyList()))
    }

    /** A record (SET_CARD's value): unit, refund key, 65 zero bytes, the mint. */
    private fun record(unit: Int, mint: String): ByteArray =
        byteArrayOf(unit.toByte()) + (byteArrayOf(0x02) + ByteArray(32) { 0x44 }) + ByteArray(65) + byteArrayOf(mint.length.toByte()) + mint.toByteArray()

    @Test
    fun aRecordUnaskedIsHeldToTheKeptMintNeverToAnUnprovedRead() {
        val mintA = "https://a.example"
        val mintB = "https://b.example"
        val unproved = CardOwner.Seen(owned = true, key = k, unit = 0, mint = mintB.toByteArray())
        val toB = CardOwner.SignRequest(k, CardOwner.Label.SET_CARD, nonce, record(0, mintB))
        assertFalse("an unproved device's mint is not the card's", CardOwner.signsUnasked(toB, unproved))
        assertTrue("a proved card's own", CardOwner.signsUnasked(toB, unproved.copy().also { it.proved = true }))
        // a kept record wins over what any tap says, proved or not
        val peg = CardOwner.Peg(k, unit = 0, mint = mintA.toByteArray())
        assertFalse(CardOwner.signsUnasked(toB, unproved.copy().also { it.proved = true }, listOf(peg)))
        assertTrue(CardOwner.signsUnasked(CardOwner.SignRequest(k, CardOwner.Label.SET_CARD, nonce, record(0, mintA)), unproved, listOf(peg)))
        assertFalse("its unit kept with its mint", CardOwner.signsUnasked(CardOwner.SignRequest(k, CardOwner.Label.SET_CARD, nonce, record(1, mintA)), unproved, listOf(peg)))
    }

    @Test
    fun theProofTestsRaiseNoLongerSigns() {
        val big = CardOwner.MOST_FIGURE
        val rogue = CardOwner.Seen(owned = true, granted = true, key = k, limits = mapOf(Figure.DAY to big, Figure.TAP to big, Figure.NO_PIN to big))
        val adopted = CardOwner.figuresAdopted(k, rogue, emptyList(), lifted = false)
        assertNull(adopted)
        val peg = CardOwner.Peg(k, rate = 1000L)
        val real = CardOwner.Seen(owned = true, granted = true, key = k, limits = mapOf(Figure.DAY to 10_000L, Figure.TAP to 10_000L, Figure.NO_PIN to 1_000L),
            rate = 1000L, said = 1000L, budget = 7, window = 0)
        val value = u32(big) + u32(big) + u32(big) + byteArrayOf(7) + u32(1000L) + byteArrayOf(0)
        assertFalse(CardOwner.signsUnasked(CardOwner.SignRequest(k, CardOwner.Label.SET_LIMIT, nonce, value), real, listOf(peg)))
    }

    @Test
    fun aPegKeepsItsRecordAndSettingsTogetherOnDisk() {
        val peg = CardOwner.Peg(k, 0, 20_000, 5_000, 1_000, null, 1, "https://a.example".toByteArray(), 9, 1)
        // through the JSON the store writes and reads (numbers read back as doubles)
        fun disk(m: Map<String, Any?>) = Json.parse(Json.write(m)) as Map<*, *>
        assertEquals(peg, CardOwnerGate.pegOf(disk(CardOwnerGate.pegMap(peg))))
        val older = CardOwner.Peg(k, 0, 20_000, 5_000, 1_000)
        assertEquals("a peg kept before them reads with none", older, CardOwnerGate.pegOf(disk(CardOwnerGate.pegMap(older))))
        assertNull("a unit with no mint is no peg", CardOwnerGate.pegOf(disk(CardOwnerGate.pegMap(peg) - "mint")))
        assertNull("a mint with no unit is no peg", CardOwnerGate.pegOf(disk(CardOwnerGate.pegMap(peg) - "unit")))
    }

    // the gate: a proved tap keeps the record, a later tap's answer does not move it

    private fun auth(key: ByteArray, mine: ByteArray): Pair<ByteArray, ByteArray> {
        val theirs = ByteArray(16) { 0x5A }
        val tag = sha(CardOwner.AUTH_LABEL)
        val sig = Secp256k1.signSchnorr(sha(tag + tag + mine + theirs + key), secret, ByteArray(32) { 3 })
        return (byteArrayOf(0xB0.toByte(), 0x15, 0, 0, 16) + mine + byteArrayOf(0x50)) to (theirs + sig)
    }

    /** GET_CARD's answer: unit at 2, budget at 77, window at 87, the mint at 106. */
    private fun cardRecord(unit: Int, mint: String, budget: Int = 7, window: Int = 0): ByteArray =
        ByteArray(106 + mint.length).also {
            it[2] = unit.toByte(); it[77] = budget.toByte(); it[87] = window.toByte(); it[105] = mint.length.toByte()
            mint.toByteArray().copyInto(it, 106)
        }

    private val owned = ByteArray(51).also { it[0] = 1; it[1] = 23; it[16] = 1 }

    @Test
    fun aProvedTapKeepsTheRecordAndALaterUnprovedOneCannotMoveIt() {
        val kept = CardKept.Memory()
        val gate = CardOwnerGate(kept) { 1_000_000L }
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), cardKey + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), owned + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), cardRecord(0, "https://a.example") + ok)
        assertTrue("nothing kept before the proof", gate.keptPegs().none { it.mint != null })
        val n = gate.authNonce { it.fill(0x42) }!!
        val a = auth(cardKey, n)
        gate.saw(a.first, a.second + ok)
        val peg = gate.keptPegs().single()
        assertEquals(0, peg.unit)
        assertEquals("https://a.example", String(peg.mint!!))
        assertEquals(7, peg.budget)
        assertEquals(0, peg.window)
        gate.sessionEnded()
        // a device answering as the card, with another mint and no proof
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), cardKey + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), owned + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), cardRecord(0, "https://b.example", budget = 30) + ok)
        assertEquals("the kept record stands", "https://a.example", String(gate.keptPegs().single().mint!!))
        val toB = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_CARD, ByteArray(16) { 1 }, record(0, "https://b.example"))
        assertFalse("not signed unasked to the device's mint", gate.allows(toB))
        val toA = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_CARD, ByteArray(16) { 1 }, record(0, "https://a.example"))
        assertTrue("its own mint, as kept: only the refund key changes", gate.allows(toA))
    }

    // MARK: FOXY-HIGH-18, through the bridge

    private class Card(val answer: (ByteArray) -> ByteArray?) : CardLink {
        val sent = ArrayList<ByteArray>()
        override var onGone: (() -> Unit)? = null
        override var onProgress: ((String, String) -> Unit)? = null
        override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
        override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
            sent.add(apdu)
            val a = answer(apdu)
            if (a == null) done(null, CardLinkError.LOST) else done(a, null)
        }
        override fun say(text: String) {}
        override fun end(error: String?, text: String?) {
            onGone?.let { onGone = null; it() }
        }
        override fun putAway() = end(null, null)
    }

    private val host = FakeHost()
    private val dir = TestSupport.tempDir("card-neon")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Found(NUT13.seed(TestSupport.ABANDON_ABOUT)) }, seedPresent = { true }, write = { null },
        counters = CounterStore(dir), candidates = SeedCandidates(), wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE }, migrationWindowOpen = { false }, closeMigrationWindow = {}, flags = Flags(dir),
    )
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false, clock = { 0L }, cardKept = CardKept.Memory(), cardOwnerExecutor = Executor { it.run() })
    private var ids = 0

    private fun ask(action: String, extra: Map<String, Any?> = emptyMap()): String {
        val id = "c" + ids++
        bridge.onMessage(Json.write(mapOf("action" to action, "id" to id) + extra), true, FoxyBridge.ORIGIN)
        return id
    }

    private fun reply(id: String): Pair<String?, String?>? = host.evaluated.filter { it.contains("._scanResult(") }.associate { js ->
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[" + js.substringAfter("_scanResult(").removeSuffix(")") + "]") as List<String?>
        list[0]!! to (list[1] to list[2])
    }[id]

    private fun send(hex: String) = reply(ask("cardSend", mapOf("apdu" to hex)))

    private fun begin(answers: (ByteArray) -> ByteArray?): Card {
        val card = Card(answers)
        host.cardLinks = { card }
        assertEquals("ok" to null, reply(ask("cardBegin", mapOf("text" to "Hold the card"))))
        send("00a404000bf04341534855434152440100")
        send("b010000000")
        return card
    }

    private fun answers(wrongPin: Boolean = false): (ByteArray) -> ByteArray? = { apdu ->
        when (apdu[1].toInt() and 0xff) {
            0xA4 -> byteArrayOf(0x02, 0x03) + ok
            0x10 -> cardKey + ok
            0x40 -> if (wrongPin) byteArrayOf(0x63, 0xC2.toByte()) else ok
            else -> ok
        }
    }

    @Test
    fun aClaimForAnOwnerKeyThatIsNotThisPhonesIsNeverSent() {
        val ours = CardOwner.publicKey(NUT13.seed(TestSupport.ABANDON_ABOUT), cardKey)
        reply(ask("cardOwnerKey", mapOf("key" to Bytes.hex(cardKey))))
        val card = begin(answers())
        val theirs = byteArrayOf(0x04) + ByteArray(64) { 0x55 }
        assertEquals(null to CardOwnerGate.CLAIM_REFUSED, send("b0430000" + "41" + Bytes.hex(theirs)))
        assertTrue("nothing went to the card", card.sent.none { it[1] == 0x43.toByte() })
        assertEquals("9000", send("b0430000" + "41" + Bytes.hex(ours))!!.first)
        assertEquals(1, card.sent.count { it[1] == 0x43.toByte() })
        // a change of owner (P1 = 1) is the card's own owner proof's business, not this check's
        assertEquals("9000", send("b0430100" + "41" + Bytes.hex(theirs))!!.first)
    }

    @Test
    fun aClaimBeforeThisPhoneDerivedTheCardsOwnerKeyIsNotSent() {
        val card = begin(answers())
        val ours = CardOwner.publicKey(NUT13.seed(TestSupport.ABANDON_ABOUT), cardKey)
        assertEquals(null to CardOwnerGate.CLAIM_REFUSED, send("b0430000" + "41" + Bytes.hex(ours)))
        assertTrue(card.sent.none { it[1] == 0x43.toByte() })
    }

    @Test
    fun noMoreWrongPinsInASessionThanAPersonTypes() {
        val card = begin(answers(wrongPin = true))
        repeat(CardGate.MOST_WRONG_PINS) { assertEquals("63c2", send("b040000004" + "31323334")!!.first) }
        assertEquals(null to CardOwnerGate.TOO_MANY_PINS, send("b040000004" + "31323334"))
        assertEquals(CardGate.MOST_WRONG_PINS, card.sent.count { it[1] == 0x40.toByte() })
        // another command still goes
        assertEquals("9000", send("b001030000")!!.first)
        reply(ask("cardEnd", mapOf("text" to "Done")))
        // a new session starts the count again
        begin(answers(wrongPin = true))
        assertEquals("63c2", send("b040000004" + "31323334")!!.first)
    }

    @Test
    fun aRightPinIsNotCounted() {
        begin(answers())
        repeat(CardGate.MOST_WRONG_PINS + 2) { assertEquals("9000", send("b040000004" + "31323334")!!.first) }
    }

    // MARK: FOXY-HIGH-19

    @Test
    fun noLockKeyIsReservedPastWhatARestoreWalks() {
        val d = TestSupport.tempDir("p2pk-cap")
        try {
            val counters = CounterStore(d)
            assertEquals(0L, counters.p2pkReserve(64))
            try {
                counters.p2pkReserve(65)
                fail("more than 64 in one call")
            } catch (e: CounterStore.Failure.OutOfRange) {}
            // a scan to the walk's end, and its last key asked for: next never moves within one reservation of 20,000
            counters.noteP2PKServed(P2PK.LAST_SCANNED)
            // (a restore the person started: outside one, a far find moves nothing, B4-H13)
            counters.restoreStarted()
            assertFalse(counters.p2pkConfirm(P2PK.LAST_SCANNED - 1))
            assertFalse(counters.p2pkConfirm(CounterStore.P2PK_CONFIRM_LAST))
            assertTrue(counters.p2pkConfirm(CounterStore.P2PK_CONFIRM_LAST - 1))
            assertEquals(CounterStore.P2PK_CONFIRM_LAST, counters.p2pkNext())
            // one more reservation fits, the next is refused out loud, and next stays below 20,000
            assertEquals(CounterStore.P2PK_CONFIRM_LAST, counters.p2pkReserve(64))
            assertEquals(P2PK.LAST_SCANNED, counters.p2pkNext())
            try {
                counters.p2pkReserve(1)
                fail("past the walk's end")
            } catch (e: CounterStore.Failure.PastLockKeys) {}
            assertEquals(P2PK.LAST_SCANNED, counters.p2pkNext())
        } finally {
            d.deleteRecursively()
        }
    }

    /**
     * Review of b32/android, R4: 312 calls of 64 reached 20,000 and refused every later request for good. Now a burst of
     * RESERVE_BURST, one more every RESERVE_REFILL_S seconds, and MOST_RESERVED_PER_DAY in a UTC day, the day's count kept in
     * the index file, so launching again starts nothing over (round 2).
     */
    @Test
    fun reservingOverAndOverIsHeldToAPaceAndCannotUseUpTheWalk() {
        val d = TestSupport.tempDir("p2pk-loop")
        try {
            val dayStart = 20_000L * 86_400
            var t = dayStart
            val counters = CounterStore(d) { t }
            var calls = 0
            while (true) {
                try {
                    counters.p2pkReserve(64)
                    calls++
                } catch (e: CounterStore.Failure.TooManyLockKeys) {
                    break
                }
                if (calls > 400) fail("never held")
            }
            assertEquals("the burst", CounterStore.RESERVE_BURST / 64, calls)
            assertEquals(CounterStore.RESERVE_BURST.toLong(), counters.p2pkNext())
            // what the page's pool asks (8) comes back with time
            t += 8 * CounterStore.RESERVE_REFILL_S - 1
            try {
                counters.p2pkReserve(8)
                fail("not yet earned")
            } catch (e: CounterStore.Failure.TooManyLockKeys) {}
            t += 1
            assertEquals(CounterStore.RESERVE_BURST.toLong(), counters.p2pkReserve(8))
            // ten launches in one day, each with a fresh burst and a clock run on as far as the day allows: the day's most
            var total = CounterStore.RESERVE_BURST + 8
            repeat(10) {
                val launch = CounterStore(d) { t }
                while (true) {
                    t += 64 * CounterStore.RESERVE_REFILL_S
                    if (t >= dayStart + 86_400) fail("the day ran out first")
                    try {
                        launch.p2pkReserve(64)
                        total += 64
                    } catch (e: CounterStore.Failure.TooManyLockKeys) {
                        break
                    }
                }
            }
            assertTrue("one day, ten launches: $total", total <= CounterStore.MOST_RESERVED_PER_DAY)
            assertEquals(total.toLong(), CounterStore(d) { t }.p2pkNext())
            assertEquals("kept with the index, sealed with it", 20_000L to total, CounterStore.parseP2PKDay(File(d, CounterStore.P2PK_FILE_NAME).readBytes()))
            // a clock set back a day carries the count, it does not start it over
            t -= 86_400
            try {
                CounterStore(d) { t }.p2pkReserve(64)
                fail("the day's most, clock set back")
            } catch (e: CounterStore.Failure.TooManyLockKeys) {}
            t += 86_400
            // a real restore is never held back, and leaves the day's count as it was
            val restoring = CounterStore(d) { t }
            restoring.noteP2PKServed(P2PK.LAST_SCANNED)
            // (one the person started on the phone's own restore screen, B4-H13)
            restoring.restoreStarted()
            assertTrue(restoring.p2pkConfirm(15_000))
            assertEquals(15_001L, restoring.p2pkNext())
            assertEquals(20_000L to total, CounterStore.parseP2PKDay(File(d, CounterStore.P2PK_FILE_NAME).readBytes()))
            // the next day, the next launch reserves again from there
            t = dayStart + 86_400
            assertEquals(15_001L, CounterStore(d) { t }.p2pkReserve(8))
            // a count that cannot be read is no count of 0 (it is that day full); an older file with none is a day not begun
            assertNull(CounterStore.parseP2PKDay("""{"next":15009,"day":"x","dayReserved":3}""".toByteArray()))
            assertNull(CounterStore.parseP2PKDay("""{"next":15009,"day":20000}""".toByteArray()))
            assertEquals(0L to 0, CounterStore.parseP2PKDay("""{"next":15009}""".toByteArray()))
        } finally {
            d.deleteRecursively()
        }
    }

    // MARK: Review of b32/android, R2: PIN checks sent without waiting

    @Test
    fun pipelinedPinChecksCannotGetPastTheCap() {
        val held = ArrayList<() -> Unit>()
        var deferring = false
        val card = object : CardLink {
            val sent = ArrayList<ByteArray>()
            override var onGone: (() -> Unit)? = null
            override var onProgress: ((String, String) -> Unit)? = null
            override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
            override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
            override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
                sent.add(apdu)
                val a = when (apdu[1].toInt() and 0xff) {
                    0xA4 -> byteArrayOf(0x02, 0x03) + ok
                    0x10 -> cardKey + ok
                    0x40 -> byteArrayOf(0x63, 0xC2.toByte())
                    else -> ok
                }
                if (deferring) held.add { done(a, null) } else done(a, null)
            }
            override fun say(text: String) {}
            override fun end(error: String?, text: String?) { onGone?.let { onGone = null; it() } }
            override fun putAway() = end(null, null)
        }
        host.cardLinks = { card }
        assertEquals("ok" to null, reply(ask("cardBegin", mapOf("text" to "Hold the card"))))
        send("00a404000bf04341534855434152440100")
        send("b010000000")
        deferring = true
        // the page sends 20 without waiting, as an NFC link queues them on its own thread
        val asked = (1..20).map { ask("cardSend", mapOf("apdu" to "b040000004" + "31323334")) }
        assertEquals("only as many as the cap go", CardGate.MOST_WRONG_PINS, card.sent.count { it[1] == 0x40.toByte() })
        assertEquals("the rest are refused at once", 20 - CardGate.MOST_WRONG_PINS, asked.count { reply(it) == (null to CardOwnerGate.TOO_MANY_PINS) })
        held.forEach { it() }
        held.clear()
        deferring = false
        assertEquals("answered wrong: still none", null to CardOwnerGate.TOO_MANY_PINS, send("b040000004" + "31323334"))
        assertEquals(CardGate.MOST_WRONG_PINS, card.sent.count { it[1] == 0x40.toByte() })
    }

    @Test
    fun aRightPinAnsweredFreesItsPlace() {
        val held = ArrayList<() -> Unit>()
        var deferring = false
        val card = object : CardLink {
            val sent = ArrayList<ByteArray>()
            override var onGone: (() -> Unit)? = null
            override var onProgress: ((String, String) -> Unit)? = null
            override fun begin(text: String, found: (CardLinkError?) -> Unit) = found(null)
            override fun again(text: String, found: (CardLinkError?) -> Unit) = found(null)
            override fun send(apdu: ByteArray, done: (ByteArray?, CardLinkError?) -> Unit) {
                sent.add(apdu)
                val a = when (apdu[1].toInt() and 0xff) { 0xA4 -> byteArrayOf(0x02, 0x03) + ok; 0x10 -> cardKey + ok; else -> ok }
                if (deferring) held.add { done(a, null) } else done(a, null)
            }
            override fun say(text: String) {}
            override fun end(error: String?, text: String?) { onGone?.let { onGone = null; it() } }
            override fun putAway() = end(null, null)
        }
        host.cardLinks = { card }
        reply(ask("cardBegin", mapOf("text" to "Hold the card")))
        send("00a404000bf04341534855434152440100")
        send("b010000000")
        deferring = true
        repeat(CardGate.MOST_WRONG_PINS) { ask("cardSend", mapOf("apdu" to "b040000004" + "31323334")) }
        assertEquals(null to CardOwnerGate.TOO_MANY_PINS, send("b040000004" + "31323334"))
        held.forEach { it() }
        held.clear()
        deferring = false
        assertEquals("right PINs answered: their places are free again", "9000", send("b040000004" + "31323334")!!.first)
    }

    // MARK: Review of b32/android, R3: what a device that never proved the card's key says is never kept

    @Test
    fun aRecordOrLimitTakenByAnUnprovedDeviceSettlesNothing() {
        val kept = CardKept.Memory()
        val gate = CardOwnerGate(kept) { 1_000_000L }
        // the keeper's yes to a new mint and to new figures, in a tap where the card never proved its key
        gate.approved(CardOwner.approval(mapOf("label" to "set-card", "mint" to "https://b.example", "units" to listOf("sat")), 1_000_000L)!!)
        gate.approved(CardOwner.approval(mapOf("label" to "set-limit", "figures" to listOf("tap"), "numbers" to mapOf("tap" to 700.0), "unit" to "sat"), 1_000_000L)!!)
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), cardKey + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x45, 0, 0), byteArrayOf(0x62, 0x00))
        val info = ByteArray(59).also { it[0] = 2; it[1] = 3; it[6] = 15; it[16] = 1 }
        for ((at, n) in listOf(12 to 1000L, 30 to 200L, 34 to 50L, 44 to 9_700L)) u32(n).copyInto(info, at)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), info + ok)
        // the device says a rollover budget of 30 and its switch on
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), cardRecord(0, "https://a.example", budget = 30, window = 1) + ok)
        assertFalse(gate.seen.proved)
        // the yes's limit carrying the device's budget: the dialog never showed it, so it is not signed
        val withThirty = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, u32(1000) + u32(700) + u32(50) + byteArrayOf(30) + u32(9_700) + byteArrayOf(1))
        assertFalse("the keeper's yes is not to the device's budget", gate.allows(withThirty))
        // the record the keeper said yes to is signed, and the device's 9000 to it keeps nothing
        val toB = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_CARD, ByteArray(16) { 1 }, record(0, "https://b.example"))
        assertTrue(gate.allows(toB))
        gate.saw(byteArrayOf(0xB0.toByte(), 0x32, 0, 0, 1, 0), ok)
        val limit = CardOwner.SignRequest(cardKey, CardOwner.Label.SET_LIMIT, ByteArray(16) { 7 }, u32(1000) + u32(700) + u32(50) + byteArrayOf(30) + u32(9_700))
        // a limit this phone signed (as under a yes that carried no budget of the device's), then the device's 9000 to it
        gate.seen.limitSigned = limit.value
        gate.saw(byteArrayOf(0xB0.toByte(), 0x34, 0, 0, 17) + limit.value, ok)
        assertTrue("no mint, budget or switch kept from an unproved device", gate.keptPegs().none { it.mint != null || it.budget != null || it.window != null })
        gate.sessionEnded()
        // a later tap of the real card, proved: a limit carrying budget 30 asks, and its own record is what is kept
        gate.sessionBegan()
        gate.saw(byteArrayOf(0xB0.toByte(), 0x10, 0, 0, 0), cardKey + ok)
        val n = gate.authNonce { it.fill(0x42) }!!
        val a = auth(cardKey, n)
        gate.saw(a.first, a.second + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x01, 0x03, 0, 0), owned + ok)
        gate.saw(byteArrayOf(0xB0.toByte(), 0x16, 0, 0, 0), cardRecord(0, "https://a.example") + ok)
        assertEquals(7, gate.keptPegs().single().budget)
        assertEquals("https://a.example", String(gate.keptPegs().single().mint!!))
        gate.sessionEnded()
    }

    // MARK: iOS cc1c88a7 (review of b32/ios-native R2): cardOwnerNeedsProof

    @Test
    fun aWithdrawalsReadProvesTheKeyOnlyWhereNothingIsKeptForTheCard() {
        val seen = CardOwner.Seen(owned = true, key = cardKey)
        val old = CardOwner.Peg(cardKey, 1000, 200, 50, 9_700)
        assertTrue("a peg kept before this build", CardOwner.needsProof(cardKey, seen, listOf(old)))
        assertTrue("none kept", CardOwner.needsProof(cardKey, seen, emptyList()))
        assertTrue("pegs that could not be read", CardOwner.needsProof(cardKey, seen, null))
        assertTrue("a budget and switch with no record", CardOwner.needsProof(cardKey, seen, listOf(CardOwner.Peg(cardKey).settled(null, 7, 1))))
        val full = old.settled(0 to "https://a.example".toByteArray(), 7, 1)
        assertFalse("all kept: no second spent", CardOwner.needsProof(cardKey, seen, listOf(full)))
        val proved = seen.copy().also { it.proved = true }
        assertFalse("proved in this tap", CardOwner.needsProof(cardKey, proved, listOf(old)))
        val other = NUT13.publicKey(ByteArray(31) + byteArrayOf(9))
        assertTrue("another card's proof is not this one's", CardOwner.needsProof(other, proved, listOf(CardOwner.Peg(other))))
    }

    @Test
    fun cardOwnerNeedsProofThroughTheBridgeIsReadOnly() {
        // bad requests: no key, the wrong length, not 02 or 03
        assertEquals(null to "bad request", reply(ask("cardOwnerNeedsProof")))
        assertEquals(null to "bad request", reply(ask("cardOwnerNeedsProof", mapOf("key" to Bytes.hex(cardKey).dropLast(2)))))
        assertEquals(null to "bad request", reply(ask("cardOwnerNeedsProof", mapOf("key" to "04" + Bytes.hex(cardKey).drop(2)))))
        // nothing kept for the card, no session: yes
        assertEquals("""{"needs":true}""" to null, reply(ask("cardOwnerNeedsProof", mapOf("key" to Bytes.hex(cardKey)))))
        // a tap in which the card proves its key over the phone's nonce: no
        val card = begin { apdu ->
            when (apdu[1].toInt() and 0xff) {
                0xA4 -> byteArrayOf(0x02, 0x03) + ok
                0x10 -> cardKey + ok
                0x15 -> {
                    val mine = apdu.copyOfRange(5, 21)
                    val theirs = ByteArray(16) { 0x5A }
                    val tag = sha(CardOwner.AUTH_LABEL)
                    theirs + Secp256k1.signSchnorr(sha(tag + tag + mine + theirs + cardKey), secret, ByteArray(32) { 3 }) + ok
                }
                else -> ok
            }
        }
        val nonce = reply(ask("cardAuthNonce"))!!.first!!
        assertEquals(160 + 4, send("b0150000" + "10" + nonce + "50")!!.first!!.length)
        assertEquals("""{"needs":false}""" to null, reply(ask("cardOwnerNeedsProof", mapOf("key" to Bytes.hex(cardKey)))))
        val other = Bytes.hex(NUT13.publicKey(ByteArray(31) + byteArrayOf(9)))
        assertEquals("""{"needs":true}""" to null, reply(ask("cardOwnerNeedsProof", mapOf("key" to other))))
        // and it sent nothing to the card
        val before = card.sent.size
        reply(ask("cardOwnerNeedsProof", mapOf("key" to Bytes.hex(cardKey))))
        assertEquals(before, card.sent.size)
    }
}
