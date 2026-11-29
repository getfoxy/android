package io.islandbitcoin.foxy.tap

import io.islandbitcoin.foxy.tap.TapSession.Role
import io.islandbitcoin.foxy.tap.TapSession.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Each side of a tap hears a sealed kind only where the conversation has got to (FoxyTests/TapOrderTests.swift, ported;
 * iOS 288fb87a, 2b86491a). Change with no payment, a result before the payment went, a second offer, or a payment before
 * the offer stop the link. Terms and a person deciding come at any point after the offer (a late invoice, ask-first
 * rounds, the price card before the payment).
 */
class TapOrderTest {
    private val offer = "{\"v\":2,\"inv\":\"lnbc10n1pn9\",\"req\":\"creqAabcdefghijklmnop\"}"
    private val quiet: (String) -> Unit = {}

    /** A payer and a receiver with the keys agreed (M1 to M3), nothing sealed yet. */
    private fun linked(): Pair<TapSession, TapSession> {
        val service = TapCrypto.newService()
        val payer = TapSession(Role.PAYER, service, diary = quiet)
        val receiver = TapSession(Role.RECEIVER, service, diary = quiet)
        val m1 = payer.begin() as Step.Send
        val m2 = receiver.received(m1.bytes) as Step.Send
        val m3 = payer.received(m2.bytes) as Step.Send
        assertTrue(receiver.received(m3.bytes) is Step.Linked)
        return payer to receiver
    }

    private fun stops(step: Step) = step is Step.Stop

    private inline fun <reified T : Step> expect(step: Step, what: String): T =
        step as? T ?: run { fail("$what: $step") } as T

    @Test
    fun changeWithNoPaymentStopsThePayer() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "no offer")
        assertTrue("change before any payment went", stops(payer.received(receiver.sealChange("cashuBchange")!!)))
    }

    @Test
    fun aResultBeforeThePaymentStopsThePayer() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "no offer")
        assertTrue("a result before M5", stops(payer.received(receiver.sealResult("{\"ok\":true}")!!)))
    }

    /** M9 goes before the payment during price talk (the price card): heard once the offer is in; before it, or after the result, it stops. */
    @Test
    fun askingIsHeardAfterTheOfferAndNotAfterTheResult() {
        val (payer, receiver) = linked()
        assertTrue("a person asked before the offer", stops(payer.received(receiver.sealAsking()!!)))
        val (p2, r2) = linked()
        p2.received(r2.sealOffer(offer)!!)
        assertEquals("a person asked before M5", Step.Asking, p2.received(r2.sealAsking()!!))
        expect<Step.Payment>(r2.received(p2.sealPayment("{\"proofs\":[]}")!!), "payment")
        expect<Step.Result>(p2.received(r2.sealResult("{\"ok\":true}")!!), "result")
        assertTrue("a person asked after the result", stops(p2.received(r2.sealAsking()!!)))
    }

    @Test
    fun aSecondOfferStopsThePayer() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "no offer")
        assertTrue(stops(payer.received(receiver.sealOffer(offer)!!)))
    }

    @Test
    fun aPaymentBeforeTheOfferStopsTheReceiver() {
        val (payer, receiver) = linked()
        assertEquals(Step.Stop("a payment out of order"), receiver.received(payer.sealPayment("{\"proofs\":[]}")!!))
    }

    @Test
    fun aChangeReceiptWithNoChangeStopsTheReceiver() {
        val (payer, receiver) = linked()
        payer.received(receiver.sealOffer(offer)!!)
        expect<Step.Payment>(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!), "no payment")
        assertEquals(Step.Stop("a changeTaken out of order"), receiver.received(payer.sealChangeTaken()!!))
    }

    /** Terms (M11) are never money, and come with no quote when the invoice is late; never before the offer. */
    @Test
    fun termsBeforeTheOfferStopThePayer() {
        val (payer, receiver) = linked()
        assertTrue(stops(payer.received(receiver.sealTerms(offer)!!)))
    }

    /** A same-mint sats tap whose invoice came after the offer, then the ask-first round (external audit 2026-11-23, TAP-H1). */
    @Test
    fun aLateInvoiceThenAskFirstGoesThrough() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "offer")
        expect<Step.Terms>(payer.received(receiver.sealTerms("{\"inv\":\"lnbc10n1pn9\"}")!!), "late invoice")
        expect<Step.Quote>(receiver.received(payer.sealQuote("{\"intend\":1}")!!), "intend")
        expect<Step.Terms>(payer.received(receiver.sealTerms("{\"intent\":1,\"go\":1}")!!), "go")
        expect<Step.Payment>(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!), "payment")
        expect<Step.Result>(payer.received(receiver.sealResult("{\"ok\":true}")!!), "result")
    }

    /** A cross-mint tap whose offer had no invoice: the invoice arrives as M11 with no quote, then the payment and the result. */
    @Test
    fun aCrossMintInvoiceWithNoQuoteGoesThrough() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer("{\"v\":2,\"req\":\"creqAabcdefghijklmnop\"}")!!), "offer")
        expect<Step.Terms>(payer.received(receiver.sealTerms("{\"inv\":\"lnbc10n1pn9\"}")!!), "invoice")
        expect<Step.Payment>(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!), "payment")
        expect<Step.Result>(payer.received(receiver.sealResult("{\"ok\":true}")!!), "result")
    }

    /** A dollar tap: price, the price card (M9 before any payment), price agreed, the ask-first round, payment, asking, result. */
    @Test
    fun aDollarTapWithThePriceCardAndTwoRoundsGoesThrough() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "offer")
        expect<Step.Quote>(receiver.received(payer.sealQuote("{\"rate\":1}")!!), "price")
        assertEquals("price card", Step.Asking, payer.received(receiver.sealAsking()!!))
        expect<Step.Terms>(payer.received(receiver.sealTerms("{\"req\":\"creqA\",\"sats\":10}")!!), "price agreed")
        expect<Step.Quote>(receiver.received(payer.sealQuote("{\"intend\":1}")!!), "intend")
        expect<Step.Terms>(payer.received(receiver.sealTerms("{\"intent\":1,\"go\":1}")!!), "go")
        expect<Step.Payment>(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!), "payment")
        assertEquals("asking", Step.Asking, payer.received(receiver.sealAsking()!!))
        expect<Step.Result>(payer.received(receiver.sealResult("{\"ok\":true}")!!), "result")
    }

    /** The whole conversation in its order still goes through, and a second result stops. */
    @Test
    fun everyKindInItsOrderGoesThrough() {
        val (payer, receiver) = linked()
        expect<Step.Offer>(payer.received(receiver.sealOffer(offer)!!), "offer")
        expect<Step.Quote>(receiver.received(payer.sealQuote("{\"rate\":1}")!!), "quote")
        expect<Step.Terms>(payer.received(receiver.sealTerms(offer)!!), "terms")
        expect<Step.PaymentSize>(receiver.received(payer.sealPaymentSize(10)!!), "size")
        expect<Step.Payment>(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!), "payment")
        assertEquals(Step.Asking, payer.received(receiver.sealAsking()!!))
        expect<Step.Result>(payer.received(receiver.sealResult("{\"ok\":true}")!!), "result")
        expect<Step.Change>(payer.received(receiver.sealChange("cashuBchange")!!), "change")
        assertEquals(Step.ChangeTaken, receiver.received(payer.sealChangeTaken()!!))
        expect<Step.Again>(receiver.received(payer.sealAgain()!!), "again")
        assertTrue("a second result", stops(payer.received(receiver.sealResult("{\"ok\":true}")!!)))
    }

    /** A payment in parts is heard only after the offer, and only once: a second payment after the first stops. */
    @Test
    fun aPaymentInPartsIsHeardOnceAfterTheOffer() {
        val (payer, receiver) = linked()
        payer.received(receiver.sealOffer(offer)!!)
        val big = "{\"proofs\":\"" + "p".repeat(TapCrypto.PART_BODY * 2) + "\"}"
        val frames = payer.sealPaymentFrames(big)!!
        assertTrue(frames.size > 1)
        frames.dropLast(1).forEach { assertEquals(Step.Waiting, receiver.received(it)) }
        assertEquals(big, expect<Step.Payment>(receiver.received(frames.last()), "payment").text)
        assertTrue("a second payment", stops(receiver.received(payer.sealPayment("{\"proofs\":[]}")!!)))
    }
}
