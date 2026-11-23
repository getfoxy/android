package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.network.OnionInbox
import io.islandbitcoin.foxy.nostr.NostrCrypto

/**
 * What the three payment deliveries let the page send, apart from the bridges so the rules are tested on their own: a port
 * of Foxy/Bridge/DeliveryRules.swift (iOS 69108290, red team 2026-11-22 NET-H2).
 *
 * A script that ran in the page could hand what the page holds to an address of its own through `httpsPost`, `onionPost` or
 * `nostrSend`, and nothing native asked. [io.islandbitcoin.foxy.network.HostApprovals] is the one native answer to "a script
 * ran in the page", and it guards `httpsPost` as it guards `mintRequest`: the first payment to a website Foxy has not
 * contacted asks in a native dialog ([askBeforePosting], [NetBridge]). `onionPost` and `nostrSend` are every payment between
 * two Foxys, so a dialog per peer or relay would be a new screen on most first payments: they get none, and what they carry
 * is held to a payment's shape and size instead ([onionPaymentProblem], [nostrProblem], [DeliveryBridge]).
 */
object DeliveryRules {
    /** The largest payment one Foxy's onion inbox takes ([OnionInbox.LARGEST_PAYMENT], 256 KiB). */
    const val ONION_LARGEST = OnionInbox.LARGEST_PAYMENT

    /** The most proofs one payment over an onion may carry: the receiver's own rule (07-request-delivery.js, 500). */
    const val ONION_MOST_PROOFS = 500

    /** The largest Nostr payment or message: half of NIP-44's longest (the page's `CID_SEND_MAX`). */
    const val NOSTR_LARGEST = NostrCrypto.LONGEST_MESSAGE / 2

    const val TOO_LARGE = "That payment is too large to send."
    const val NOT_A_PAYMENT = "That is not a payment Foxy will send."
    const val TOO_LARGE_FOR_NOSTR = "That payment is too large to send over Nostr."

    /**
     * Why a body is not one payment to another Foxy's onion, or null when it is one: a JSON object of at most
     * [ONION_LARGEST] bytes whose `proofs` is a list of 1 to [ONION_MOST_PROOFS] proofs, each an object with a string `id`,
     * `secret` and `C` (NUT-00), as the page makes it and the receiver reads it.
     */
    fun onionPaymentProblem(body: ByteArray): String? {
        if (body.isEmpty() || body.size > ONION_LARGEST) return TOO_LARGE
        val parsed = try { Json.parse(String(body, Charsets.UTF_8)) } catch (_: Json.Malformed) { null } catch (_: RuntimeException) { null }
        val proofs = (parsed as? Map<*, *>)?.get("proofs") as? List<*> ?: return NOT_A_PAYMENT
        if (proofs.isEmpty() || proofs.size > ONION_MOST_PROOFS) return NOT_A_PAYMENT
        val shaped = proofs.all { p -> p is Map<*, *> && p["id"] is String && p["secret"] is String && p["C"] is String }
        return if (shaped) null else NOT_A_PAYMENT
    }

    /** Why a Nostr body is not sent, or null: anything up to [NOSTR_LARGEST] bytes (an ID message is no payment; the page reads each kind). */
    fun nostrProblem(body: String): String? =
        if (body.isEmpty() || body.toByteArray(Charsets.UTF_8).size > NOSTR_LARGEST) TOO_LARGE_FOR_NOSTR else null

    /** The words when the person did not allow the website, as `mintRequest` says them. */
    fun notAllowed(host: String): String = "You did not allow Foxy to contact $host."

    /**
     * A payment to a website, asked about first where Foxy has not contacted it, exactly as `mintRequest`: [send] runs at
     * once for a host already approved, after an Allow for a new one, and never after a Don't Allow, which is [refuse] with
     * [notAllowed]. [shown] is the host as the dialog names it (HostApprovals.normal).
     */
    fun askBeforePosting(
        host: String,
        shown: String,
        isApproved: (String) -> Boolean,
        ask: (String, (Boolean) -> Unit) -> Unit,
        send: () -> Unit,
        refuse: (String) -> Unit,
    ) {
        if (isApproved(host)) return send()
        ask(host) { allowed -> if (allowed) send() else refuse(notAllowed(shown)) }
    }
}
