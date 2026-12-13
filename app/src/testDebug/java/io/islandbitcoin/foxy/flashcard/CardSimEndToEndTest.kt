package io.islandbitcoin.foxy.flashcard

import io.islandbitcoin.foxy.bridge.CardBridge
import io.islandbitcoin.foxy.keychain.CardOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Cashu Card of protocol 3.2 from its packet to its payments: the bridge, CardGate and
 * the debug build's SimCardLink against the real applet (tools/cardsim.PIN) in jCardSim.
 *
 * What is sent is what the page at core/PIN sends such a card, command for command and in
 * its order (core/web/foxy-wallet.js; the function is named at each step), and everything
 * the phone's native side does for the page is asked of the bridge: the owner's key and its
 * signatures, the keeper's yes, the card's c, the refund key, the nonce the card proves its
 * key over. Only the page's own sums are done here (the sealed PIN, the secrets, the mint:
 * [CardSimMint]), so every signature of the card is checked over the text a mint would check.
 */
class CardSimEndToEndTest : CardSimSession() {
    private val select = "00a404000bf04341534855434152440100"
    private val mintUrl = "https://mint.example.com/Bitcoin"
    private val mint = CardSimMint()

    /** Bitcoin's block 971,100 (cashucard spec/vectors/headers.json): real work, which the applet asks of a header. */
    private val tip = "00c0982393d11d01ce3623e775eb87f8f29d9e607bc98779db0602000000000000000000939a3be21aa361da579fa2578895413d925c780a5667f7b9fcf7a4c279648496a8eccc6af01e021776150c1e"
    private val tipTime = 1791814824L

    /** A month after the card's clock: the locktime of every piece here, as a load is dated. */
    private val date = tipTime + 30 * 86_400

    private val pin = "31323334"
    private lateinit var cardKey: String
    private lateinit var keys: CardKeys

    // ---- the page's steps

    /** The sheet, the applet chosen, what it is, the phone's time, its key, its proof of it and its record (`cardLook`). */
    private fun tap() {
        assertEquals("ok" to null, ask("cardBegin", mapOf("text" to "Tap behind the phone.")))
        assertEquals("the applet answers its version, 3.2", "0302", card(select, "SELECT"))
        assertEquals("0302", info().take(4))
        card(command("37", 0, u32(tipTime + 600), null), "TELL_TIME")
        cardKey = card(command("10", 0, "", 0), "GET_PUBKEY")
        val (nonce, error) = ask("cardAuthNonce")
        assertEquals(null, error)
        val proof = Sim.bytes(card(command("15", 0, nonce!!, 80), "AUTH"))
        val tag = Sim.sha256(Sim.ascii("CashuCard/auth"))
        val said = Sim.sha256(tag, tag, Sim.bytes(nonce), proof.copyOfRange(0, 16), Sim.bytes(cardKey))
        assertTrue("the card holds its key", Sim.schnorr(proof.copyOfRange(16, 80), said, Sim.bytes(cardKey)))
        card(command("16", 0, "", 0), "GET_CARD")
    }

    private fun done() = assertEquals("ok" to null, ask("cardEnd", mapOf("outcome" to "done", "text" to "Done.")))

    /** GET_INFO P1 = 4: 59 bytes. */
    private fun info(): String = card(command("01", 4, "", 0), "GET_INFO").also { assertEquals(59, it.length / 2) }
    private fun String.u32(at: Int): Long = substring(at * 2, at * 2 + 8).toLong(16)

    private fun balance(): Long {
        val said = card(command("11", 1, "", 0), "GET_BALANCE, each unit")
        return if (said == "00") 0 else said.also { assertEquals("sats alone", "0100", it.take(4)) }.u32(3)
    }

    /** Sealed to the card's PIN key for the command `ins` (`cardSealKey`, `cardSeal`): E, the bytes under the keystream, the tag. */
    private fun sealed(ins: String, clear: String, sealKey: String = card(command("44", 1, "", 113), "its PIN key")): String {
        val nonce = Sim.bytes(sealKey.take(32))
        val pinKey = Sim.bytes(sealKey.substring(32, 98))
        assertTrue(
            "the PIN key is the card's",
            Sim.schnorr(Sim.bytes(sealKey.substring(98)), Sim.sha256(Sim.ascii("CashuCard/pinkey"), pinKey), Sim.bytes(cardKey)),
        )
        val once = Sim.named("one message $ins $sealKey")
        val mine = Sim.whole(Sim.point(once))
        val head = Sim.times(pinKey, once).copyOfRange(1, 33) + mine + nonce + Sim.bytes(ins)
        fun block(i: Int, more: ByteArray = ByteArray(0)) = Sim.sha256(Sim.ascii("CashuCard/seal"), byteArrayOf(i.toByte()), head, more)
        val out = Sim.bytes(clear).toList().chunked(32).flatMapIndexed { i, part ->
            val pad = block(1 + i)
            part.mapIndexed { k, b -> (b.toInt() xor pad[k].toInt()).toByte() }
        }.toByteArray()
        return Sim.hex(mine + out + block(0, out).copyOfRange(0, 16))
    }

    /** The PIN as it is sealed: its length, the PIN, zeros to eight (`cardPinBlock`). */
    private fun pinBlock(pin: String) = "%02x".format(pin.length / 2) + pin.padEnd(16, '0')
    private fun verify(pin: String): String = command("40", 1, sealed("40", pinBlock(pin)), null)

    /** The owner's signature from the phone over a nonce the card gave (`cardProof`); null where the phone says no. */
    private fun ownerSign(label: String, nonce: String, value: String): String? {
        val (text, error) = ask("cardOwnerSign", mapOf("key" to cardKey, "label" to label, "nonce" to nonce, "value" to value))
        if (text == null) assertEquals(CardOwner.DECLINED, error)
        return text?.let { Regex("\"sig\":\"([0-9a-f]+)\"").find(it)!!.groupValues[1] }
    }

    /** An owner's command's data: the proof's length, the proof, the value (`cardOwned`). */
    private fun owned(label: String, value: String): String? =
        ownerSign(label, card(command("44", 0, "", 16), "a nonce for its owner"), value)?.let { "%02x".format(it.length / 2) + it + value }

    /** The owner's grant for this tap (`cardGrantSaid`): 6200 on a card of 2.3 and on. */
    private fun grant() = assertEquals("the owner's grant", "6200", sw(command("45", 0, owned("load", "")!!, null)))

    /** The card's figures as SET_LIMIT and SET_LIMIT_PIN carry them (`cardLimitValue`). */
    private fun limits(day: Long, tap: Long, noPin: Long) = u32(day) + u32(tap) + u32(noPin) + "07" + u32(RATE)

    /** The first set-up (`cardFirstSetUp`, `cardClaimSend`, `cardTeachAtSetUp`, `cardSetUpAfter`), in one tap. */
    private fun setUp() {
        tap()
        val out = info()
        assertEquals("no PIN", "00", out.substring(14, 16))
        assertEquals("no owner", "00", out.substring(32, 34))
        val owner = answer("cardOwnerKey", mapOf("key" to cardKey))["pub"] as String
        val reserved = answer("p2pkReserve", mapOf("count" to 1))
        val refund = (reserved["pubkeys"] as List<*>).single() as String
        val sealKey = card(command("44", 1, "", 113), "its PIN key")
        card(command("41", 1, sealed("41", pinBlock(pin), sealKey), null), "SET_PIN, sealed")
        val wrongSig = "%02x".format(sealKey.substring(98, 100).toInt(16) xor 1) + sealKey.substring(100)
        assertEquals("a PIN key the card did not sign gets no c", null, ask("cardOwnerC", mapOf("key" to cardKey, "pinKey" to sealKey.substring(32, 98), "pinSig" to wrongSig)).first)
        val c = answer("cardOwnerC", mapOf("key" to cardKey, "pinKey" to sealKey.substring(32, 98), "pinSig" to sealKey.substring(98)))
        assertEquals("its first clock is the block's", u32(tipTime), card(command("36", 0, tip, 4), "SET_HEADER"))
        // no VERIFY_PIN: from 3.1 a card's first PIN stands as given for the tap (`cardFirstPinGiven`)
        val url = Sim.hex(Sim.ascii(mintUrl))
        card(command("32", 0, "00" + refund + "00".repeat(65) + "%02x".format(url.length / 2) + url + Sim.hex(Sim.ascii("001")), null), "SET_CARD")
        // 50 sats a payment before it waits, 40 with no PIN, and the no-PIN window off
        card(command("33", 0, limits(0, 50, 40) + "01", null), "SET_LIMIT_PIN")
        card(command("43", 1, c["envelope"] as String, null), "SET_OWNER P1 = 1, the owner's c")
        // a key that is not this phone's for the card never reaches it
        assertEquals(
            "a claim for another's key is not sent", null,
            ask("cardSend", mapOf("apdu" to command("43", 0, "04" + "11".repeat(64) + tip + c["check"], null))).first,
        )
        card(command("43", 0, owner + tip + c["check"], null), "SET_OWNER with its anchor and the check of c, at the first asking")
        teach()

        // the read after it: the owner's grant, what it took, and its c held to this phone's words (`cardSecretTake`)
        grant()
        val after = info()
        assertEquals("a PIN", "01", after.substring(14, 16))
        assertEquals("an owner", "01", after.substring(32, 34))
        assertEquals("the clock", tipTime, after.u32(17))
        assertEquals("the limit on one payment, said to the grant", 50L, after.u32(30))
        assertEquals("the no-PIN allowance", 40L, after.u32(34))
        assertEquals("the rate", RATE, after.u32(44))
        assertEquals("the profiles the page needs (`cardProfilesOk`)", "f503", "%02x%02x".format(after.substring(110, 112).toInt(16) and 0xf5, after.substring(112, 114).toInt(16) and 0x03))
        val record = card(command("16", 0, "", 0), "GET_CARD")
        assertEquals("its mint and its design", "%02x".format(url.length / 2) + url + Sim.hex(Sim.ascii("001")), record.substring(210))
        assertEquals("its refund key", refund, record.substring(14, 80))
        val nonce = card(command("44", 1, "", 113), "its PIN key").take(32)
        val given = Sim.bytes(card(command("16", 3, "", 97), "GET_CARD P1 = 3, its c sealed"))
        val mine = Sim.bytes(answer("p2pkKey", mapOf("index" to (reserved["start"] as Number).toLong()))["privkey"] as String)
        val k = given.copyOfRange(0, 65)
        val pad = Sim.sha256(Sim.ascii("CashuCard/seal"), byteArrayOf(1), Sim.times(k, mine).copyOfRange(1, 33), k, Sim.bytes(nonce), byteArrayOf(0x16))
        val secret = ByteArray(32) { (given[65 + it].toInt() xor pad[it].toInt()).toByte() }
        assertEquals("the c the card took is the one these words give", 1, (answer("cardOwnerC", mapOf("key" to cardKey, "c" to Sim.hex(secret)))["n"] as Number).toInt())
        keys = CardKeys(cardKey, secret, refund, date)
        assertEquals("nothing on it", 0L, balance())
        done()
    }

    /** The mint's keys taught (`cardTeachOne`), six to a command and the commands in one batch. */
    private fun teach() {
        card(command("38", 0, mint.keyset, null), "KEYSET_KEYS begun")
        val (said, error) = ask("cardSendMany", mapOf("apdus" to mint.wire.chunked(6).map { command("38", 1, it.joinToString(""), null) }))
        assertEquals(null, error)
        assertEquals("9000,9000", said)
        assertEquals("the ID the card worked out", mint.keyset, card(command("38", 2, "", 0), "KEYSET_KEYS finished"))
    }

    /** 128 sats put on it under the PIN and the grant (`cardWriteKeys`, `cardProvedApdu`, `cardLoadApdu`). */
    private fun load(): List<Piece> {
        tap()
        grant()
        assertEquals("a load wants the PIN, not the grant alone", "6982", sw(command("30", 0, "00" + mint.piece(64, "early", keys).wire(), 1, p2 = 3)))
        card(verify(pin), "VERIFY_PIN, sealed")
        assertEquals("its keys for the date are the ones worked out here", keys.t + keys.key + keys.refund, card(command("1d", 0, u32(date), 98), "GROUP_KEYS"))
        val pieces = listOf(64L, 32L, 16L, 8L, 8L).mapIndexed { i, n -> mint.piece(n, "load $i", keys) }
        assertEquals("with the mint's proof, C whole", "0001", card(command("30", 1, "00" + pieces[0].wire(whole = true) + pieces[0].proof, 2, p2 = 0x0b), "LOAD_PROOF"))
        val batch = listOf(
            command("30", 1, "00" + pieces[1].wire() + pieces[1].proof, 2, p2 = 3),
            command("30", 0, "00" + pieces.drop(2).joinToString("") { it.wire() }, 3, p2 = 3),
        )
        assertEquals("two more commands in a batch", "01019000,0203049000" to null, ask("cardSendMany", mapOf("apdus" to batch)))
        assertEquals(128L, balance())
        done()
        return pieces
    }

    /** SPEND_ALL_BEGIN for `slots`, and the date's t and refund key held to the ones known here (`cardSignGroup`). */
    private fun begin(slots: List<Int>, sum: Long) = assertEquals(
        "what they come to, and their keys", u32(sum) + keys.t + keys.refund,
        card(command("22", 2, slots.joinToString("") { "%02x".format(it) }, 0x45), "SPEND_ALL_BEGIN"),
    )

    /** An output of the payment's, to somebody else. */
    private fun out(amount: Long): Pair<Long, String> = amount to Sim.hex(Sim.point(Sim.named("output $amount")))
    private fun outputs(outs: List<Pair<Long, String>>) =
        card(command("23", 0, outs.joinToString("") { (n, b) -> u32(n) + b }, null), "SPEND_ALL_OUTPUTS")

    /** SPEND_ALL_SIGN until it signs: how many times the card said "not yet", and its signature held to the payment (NUT-11, SIG_ALL). */
    private fun sign(inputs: List<Piece>, outs: List<Pair<Long, String>>): Int {
        for (waits in 0..20) {
            val said = card(command("24", 0, "", 64), "SPEND_ALL_SIGN")
            if (said == "0001") continue
            val message = inputs.joinToString("") { keys.secret(it.nonce) + it.c } + outs.joinToString("") { (n, b) -> "$n$b" }
            assertEquals("one signature", 64, said.length / 2)
            assertTrue("the card's, over this payment", Sim.schnorr(Sim.bytes(said), Sim.sha256(Sim.ascii(message)), Sim.bytes(keys.key)))
            return waits
        }
        throw AssertionError("the card never signed")
    }

    // ---- the tests

    @Test
    fun aNewCardIsSetUpLoadedReadPaidFromAndHeldToItsLimits() {
        newCard()
        // ---- nothing of the applet's before it is chosen, and no other applet ever
        assertEquals("ok" to null, ask("cardBegin", mapOf("text" to "Tap behind the phone.")))
        assertEquals(listOf("connected: Reading the card"), pushes())
        for (early in listOf(command("11", 0, "", 4), "00a404000af0434153485543415244", "00a404000af0464f5859434152440100")) {
            assertEquals(early, null to CardBridge.NOT_FOXYS, ask("cardSend", mapOf("apdu" to early)))
        }
        done()

        setUp()
        val loaded = load()

        // ---- read: its pieces short and whole, and the mint's proof kept with each
        tap()
        val short = card(command("17", 0, "", 0, p2 = 3), "GET_PIECES, the short listing")
        assertEquals("80" + "80" + mint.keyset + u32(date) + "06" + "0105" + "0204" + "0303" + "0403", short)
        assertEquals("a place whole", "01" + loaded[2].wire(), card(command("17", 0, "02", 0, p2 = 2), "GET_PIECES, by place"))
        assertEquals("the mint's proofs, as given", "01" + loaded[0].proof + "01" + loaded[1].proof, card(command("1a", 0, "", 0, p2 = 1), "GET_DLEQ"))
        // what the applet has and this app never sends
        for (refused in listOf(command("50", 0, "00", null), command("52", 0, "00", null), command("12", 0, "", 1))) {
            assertEquals(refused, null to CardBridge.NOT_FOXYS, ask("cardSend", mapOf("apdu" to refused)))
        }
        done()
        assertEquals("nothing is carried once the sheet has closed", null to CardLinkError.LOST.words, ask("cardSend", mapOf("apdu" to select)))

        // ---- 20 paid with the 32 and no PIN; the card makes the 12 of change itself, and takes it back once the mint has signed
        tap()
        begin(listOf(1), 32)
        val outs = mutableListOf(out(4), out(16))
        outputs(outs)
        for (n in listOf(8L, 4L)) outs += n to card(command("26", 0, u32(n) + mint.key(n) + mint.keyset, 33), "SPEND_ALL_CHANGE")
        assertEquals("within its limits: signed at once", 0, sign(listOf(loaded[1]), outs))
        assertEquals("the 32 gone, its change owed", 96L, balance())
        val owed = card(command("19", 0, "", 0), "GET_CHANGE")
        assertEquals("02", owed.take(2))
        for ((i, change) in outs.drop(2).withIndex()) {
            val (n, b) = change
            val opening = owed.substring(2 + i * 166, 168 + i * 166)
            assertEquals("the opening of $n", u32(n) + mint.keyset + u32(date) + b + mint.key(n), opening.drop(2))
            val number = opening.take(2).toInt(16)
            card(command("38", 3, opening.take(2) + mint.path(n), null), "KEYSET_KEYS P1 = 3, the key shown")
            val signed = mint.sign(Sim.bytes(b), n)
            val data = Sim.hex(Sim.whole(signed.c) + Sim.whole(Sim.bytes(mint.key(n))) + signed.e + signed.s)
            val back = card(command("27", number, data, 83, p2 = 2), "LOAD_CHANGE")
            assertEquals("$n, dated as the payment", mint.keyset + u32(n), back.substring(4, 28))
            assertTrue("money the mint takes", mint.holds(n, keys.secret(back.substring(28, 92)), back.substring(92, 158)))
        }
        assertEquals("128 less 20", 108L, balance())
        assertEquals("the whole 32 counts against what goes with no PIN", 32L, info().u32(38))
        done()

        // ---- 16 more is over the 40 with no PIN: refused, nothing spent; then the same payment with the PIN
        tap()
        begin(listOf(2), 16)
        outputs(listOf(out(16)))
        assertEquals("over the no-PIN allowance", "6a9e", sw(command("24", 0, "", 64)))
        assertEquals(108L, balance())
        assertEquals("a wrong PIN, two tries left", "63c2", sw(verify("39393939")))
        card(verify(pin), "VERIFY_PIN, sealed")
        begin(listOf(2), 16)
        outputs(listOf(out(16)))
        assertEquals("with the PIN, within its limit: signed at once", 0, sign(listOf(loaded[2]), listOf(out(16))))
        assertEquals(92L, balance())
        done()

        // ---- 64 is over the 50 a payment goes without waiting: the card says "not yet" first
        tap()
        card(verify(pin), "VERIFY_PIN, sealed")
        begin(listOf(0), 64)
        outputs(listOf(out(64)))
        assertEquals("twice asked to wait", 2, sign(listOf(loaded[0]), listOf(out(64))))
        assertEquals(28L, balance())
        done()

        // ---- the owner's limits and PIN: signed by the phone only for what the keeper said yes to
        val figures = mapOf("label" to "set-limit", "figures" to listOf("day"), "numbers" to mapOf("day" to 10), "unit" to "sat", "card" to cardKey)
        tap()
        grant()
        info()
        assertEquals("a day's limit nobody said yes to is not signed", null, owned("set-limit", limits(10, 50, 40)))
        assertEquals("nor an old block's time", null, owned("refresh", tip))
        assertEquals("a proof that is not the owner's changes nothing", "6a91", sw(command("34", 0, "40" + "11".repeat(64) + limits(0, 0, 0), null)))
        done()
        assertEquals("""{"approved":true}""" to null, ask("cardOwnerApprove", figures))
        assertEquals("""{"approved":true}""" to null, ask("cardOwnerApprove", mapOf("label" to "change-pin", "value" to "34333231")))
        assertEquals("asked in the phone's own dialog, and the screen lock for the PIN", listOf(2, 1), listOf(host.prompts.size, host.ownerReasons.size))
        tap()
        grant()
        info()
        assertEquals("not a number the keeper did not say", null, owned("set-limit", limits(11, 50, 40)))
        card(command("34", 0, owned("set-limit", limits(10, 50, 40))!!, null), "SET_LIMIT, as the keeper said")
        assertEquals("the day's limit", 10L, info().u32(12))
        // one nonce for the owner's proof and the seal (`cardNewPin`)
        val sealKey = card(command("44", 1, "", 113), "its PIN key")
        val sig = ownerSign("change-pin", sealKey.take(32), "34333231")!!
        card(command("42", 1, sealed("42", "%02x".format(sig.length / 2) + sig + pinBlock("34333231"), sealKey), null), "CHANGE_PIN, sealed")
        done()

        // ---- 8 of the day's 10, and then no more of it, PIN or not
        tap()
        assertEquals("the old PIN", "63c2", sw(verify(pin)))
        card(verify("34333231"), "VERIFY_PIN, the new one")
        begin(listOf(3), 8)
        outputs(listOf(out(8)))
        assertEquals(0, sign(listOf(loaded[3]), listOf(out(8))))
        done()
        tap()
        card(verify("34333231"), "VERIFY_PIN, the new one")
        begin(listOf(4), 8)
        outputs(listOf(out(8)))
        assertEquals("over the day's limit", "6a8f", sw(command("24", 0, "", 64)))
        assertEquals("nothing spent", 20L, balance())
        done()
    }

    /** The card pulled away after two commands, then put back and found again by the same sheet. */
    @Test
    fun aCardPulledAwayIsFoundAgainAndChosenAgain() {
        newCard()
        assertEquals("ok", ctl("pull 2"))
        assertEquals("ok" to null, ask("cardBegin", mapOf("text" to "Tap behind the phone.")))
        card(select, "SELECT")
        info()
        assertEquals(null to CardLinkError.LOST.words, ask("cardSend", mapOf("apdu" to command("11", 1, "", 0))))
        assertEquals("lost: the tag was lost", pushes().last())
        val again = post("cardAgain", mapOf("text" to "Hold the card here again"))
        main.settle(1_000)
        assertEquals("the card is not on the reader yet", null, reply(again))
        // the simulator serves one connection at a time: the control is heard between the sheet's looks
        assertEquals("ok", ctl("on"))
        main.pump("the card found again") { reply(again) != null }
        assertEquals("ok" to null, reply(again))
        assertEquals("the applet is chosen again first", null to CardBridge.NOT_FOXYS, ask("cardSend", mapOf("apdu" to command("11", 1, "", 0))))
        assertEquals("0302", card(select, "SELECT"))
        assertEquals(0L, balance())
        assertEquals("ok" to null, ask("cardEnd", mapOf("outcome" to "gone", "error" to "Card taken away too soon.")))
        assertEquals("end: Card taken away too soon.", pushes().last())
    }

    /** A card that is on no reader: the sheet waits, and the page takes it down. */
    @Test
    fun aSheetWithNoCardIsTakenDownByThePage() {
        newCard()
        assertEquals("ok", ctl("off"))
        val begun = post("cardBegin", mapOf("text" to "Tap behind the phone."))
        main.settle(500)
        assertEquals(null, reply(begun))
        assertEquals("ok" to null, ask("cardEnd", mapOf("error" to "Cancelled")))
        main.pump("the begin answered") { reply(begun) != null }
        assertEquals(null to CardLinkError.CANCELLED.words, reply(begun))
        assertEquals("ok", ctl("on"))
    }

    /**
     * Cards this app does not speak to, by stand-in answers: Foxy's 1.20 and protocol 2.0, 2.1 and 2.2, a major it was not
     * built for, the card's opener (9000 and no version) and a card with no such applet. Each is asked its name and then
     * carried nothing more, its PIN least of all.
     */
    @Test
    fun anOldCardIsChosenAndThenCarriedNothing() {
        for (said in listOf("01149000", "02009000", "02019000", "02029000", "04009000", "9000", "6a82")) {
            FakeCardServer().use { old ->
                old.answer = { apdu -> if (apdu == select) said else "9000" }
                host.cardLinks = { SimCardLink(main, listOf(old.port)) }
                assertEquals("ok" to null, ask("cardBegin", mapOf("text" to "Tap behind the phone.")))
                assertEquals("the page hears what it is", said to null, ask("cardSend", mapOf("apdu" to select)))
                for (apdu in listOf(command("01", 4, "", 0), command("40", 0, pin, null), command("22", 2, "00", 0x45))) {
                    assertEquals("$said, then $apdu", null to CardBridge.NOT_FOXYS, ask("cardSend", mapOf("apdu" to apdu)))
                }
                assertEquals("$said, a batch", null to CardBridge.NOT_FOXYS, ask("cardSendMany", mapOf("apdus" to listOf(command("01", 4, "", 0)))))
                assertEquals("ok" to null, ask("cardEnd", mapOf("outcome" to "error", "error" to "This card runs older software.")))
                main.pump("the end said to the card") { "end" in old.heard }
                assertEquals(listOf("tap", "apdu $select", "end"), old.heard)
            }
        }
    }

    private companion object {
        /** Sats to the dollar. */
        const val RATE = 1400L
    }
}
