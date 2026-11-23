package io.islandbitcoin.foxy.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * What the three payment deliveries let the page send ([DeliveryRules]; iOS FoxyTests/DeliveryRulesTests.swift at 69108290,
 * red team 2026-11-22 NET-H2): a website Foxy has not contacted is asked about before anything is posted to it, as a mint is;
 * an onion post is one payment and nothing else; a Nostr send is held to the page's own largest. The dialog itself
 * (HostApprovals.ask) is HttpsPostTest's.
 */
class DeliveryRulesTest {
    private fun proof(n: Int): String =
        """{"id":"00ad268c4d1f5826","amount":${1 shl (n % 10)},"secret":"${"a".repeat(64)}","C":"02${"b".repeat(64)}"}"""

    private fun proofs(count: Int): String = (0 until count).joinToString(",", "[", "]") { proof(it) }

    // MARK: httpsPost: HostApprovals first

    @Test
    fun aNewWebsiteIsAskedAboutAndNothingIsPostedBeforeTheAnswer() {
        val asked = mutableListOf<String>()
        var answer: ((Boolean) -> Unit)? = null
        var sent = 0
        val refused = mutableListOf<String>()
        DeliveryRules.askBeforePosting("Shop.Example.com", "shop.example.com", { false },
            { h, done -> asked.add(h); answer = done }, { sent += 1 }, { refused.add(it) })
        assertEquals("the host is asked about", listOf("Shop.Example.com"), asked)
        assertEquals("nothing is posted while the dialog is up", 0, sent)
        answer!!(true)
        assertEquals("Allow: the payment is posted, once", 1, sent)
        assertTrue(refused.isEmpty())
    }

    @Test
    fun dontAllowPostsNothingAndSaysSoInTheMintRequestsWords() {
        var sent = 0
        val refused = mutableListOf<String>()
        DeliveryRules.askBeforePosting("evil.example", "evil.example", { false }, { _, done -> done(false) }, { sent += 1 }, { refused.add(it) })
        assertEquals(0, sent)
        assertEquals(listOf("You did not allow Foxy to contact evil.example."), refused)
    }

    @Test
    fun aWebsiteAlreadyAllowedIsPostedToWithNoDialog() {
        var asked = 0
        var sent = 0
        DeliveryRules.askBeforePosting("pay.example.com", "pay.example.com", { it == "pay.example.com" },
            { _, _ -> asked += 1 }, { sent += 1 }, { fail("refused") })
        assertEquals(0, asked)
        assertEquals(1, sent)
    }

    // MARK: onionPost: one payment, nothing else

    @Test
    fun aPaymentAsThePageMakesItGoes() {
        val payment = """{"id":"abc","mint":"https://mint.example","unit":"sat","proofs":${proofs(64)}}"""
        assertNull(DeliveryRules.onionPaymentProblem(payment.toByteArray()))
        assertNull("the receiver's most, 500 proofs", DeliveryRules.onionPaymentProblem("""{"proofs":${proofs(500)}}""".toByteArray()))
    }

    @Test
    fun anythingThatIsNotAPaymentIsRefused() {
        val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        for (bad in listOf(
            words,
            """{"seed":"$words"}""",
            """{"proofs":[]}""",
            """{"proofs":[{"id":"x","secret":"s"}]}""",
            """{"proofs":["cashuB..."]}""",
            """{"proofs":${proofs(501)}}""",
            "[1,2,3]",
        )) {
            assertEquals(bad.take(60), DeliveryRules.NOT_A_PAYMENT, DeliveryRules.onionPaymentProblem(bad.toByteArray()))
        }
        assertEquals("That is not a payment Foxy will send.", DeliveryRules.NOT_A_PAYMENT)
    }

    @Test
    fun anOnionPostIsNoLargerThanTheReceiversInbox() {
        assertEquals(256 * 1024, DeliveryRules.ONION_LARGEST)
        assertEquals("That payment is too large to send.", DeliveryRules.onionPaymentProblem(ByteArray(0)))
        val huge = """{"proofs":[${proof(0)}],"memo":"${"x".repeat(DeliveryRules.ONION_LARGEST)}"}"""
        assertEquals("That payment is too large to send.", DeliveryRules.onionPaymentProblem(huge.toByteArray()))
    }

    // MARK: nostrSend: the page's own largest

    @Test
    fun aNostrSendIsHeldToThePagesOwnLargest() {
        assertEquals("the page's CID_SEND_MAX", 32767, DeliveryRules.NOSTR_LARGEST)
        assertNull(DeliveryRules.nostrProblem("x".repeat(32767)))
        assertNotNull(DeliveryRules.nostrProblem("x".repeat(32768)))
        assertNotNull(DeliveryRules.nostrProblem(""))
    }
}
