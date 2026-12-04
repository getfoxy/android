package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.network.MintCircuit
import io.islandbitcoin.foxy.network.MintPush
import io.islandbitcoin.foxy.network.MintPushes
import io.islandbitcoin.foxy.network.Route

/**
 * `mintQuoteSubscribe` and `mintQuoteUnsubscribe` (PERF-APP-06, instant pay;
 * Foxy/Bridge/FoxyBridge+MintPush.swift at iOS 439258b6): a mint quote's state
 * pushed by its mint over NUT-17, on a socket over Tor alone, on the quote's own
 * circuit, and told to the page (`FoxyWallet._quotePushed(quote, state, mint)`),
 * which only asks the mint now, over `mintRequest`; `CLOSED` when the socket
 * ends. Refused while [MintPush.ENABLED] is off, before anything opens. The
 * sockets themselves are [MintPushes].
 *
 * Nothing here touches a request: the page's polls go through `mintRequest` as
 * they did with no socket, and a PAID from a socket is never an answer to
 * anything the page asked.
 */
class MintPushBridge(
    private val env: NetEnvironment,
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
) {
    companion object {
        val ACTIONS = setOf("mintQuoteSubscribe", "mintQuoteUnsubscribe")

        const val OFF = "Foxy does not open a mint's socket yet."
        const val NOT_A_QUOTE = "That is not a quote of a mint Foxy uses."
        const val NOT_OPENED = "The mint's socket could not be opened."
    }

    private val pushes: MintPushes get() = env.mintPushes

    fun handle(action: String, id: String, body: Map<String, Any?>) {
        when (action) {
            "mintQuoteSubscribe" -> subscribe(id, body)
            "mintQuoteUnsubscribe" -> unsubscribe(id, body)
            else -> resolve(id, null, "Unknown action: $action")
        }
    }

    private fun subscribe(id: String, body: Map<String, Any?>) {
        if (!MintPush.ENABLED) return resolve(id, null, OFF)
        // Tor, or the open connection if the person chose it, or refused; the socket itself goes over Tor alone (MintPushes.overTor)
        if (!env.available()) return resolve(id, null, Route.REFUSAL)
        val mint = body["url"] as? String
        val url = mint?.let { MintPush.socketUrl(it) }
        val quote = body["quote"] as? String
        // a host already approved, never asked about: the page names only the watch's own mint; and never Foxy's own site or
        // a block explorer, which the approvals also let through and which are no mint (iOS HostApprovals.mayHoldMintSocket)
        val socketHost = url?.let { Route.parse("https://" + it.removePrefix("wss://"))?.host }
        if (mint == null || url == null || quote == null || !MintPush.quoteOk(quote) || socketHost == null ||
            !env.approvals.isApproved(socketHost) || !env.approvals.mayHoldMintSocket(socketHost)
        ) {
            return resolve(id, null, NOT_A_QUOTE)
        }
        // a mint quote (the default), or a melt quote the mint answered PENDING (`kind: "melt"`, told to `_meltPushed`, Build 30)
        val kind = MintPush.Kind.named(body["kind"]) ?: return resolve(id, null, NOT_A_QUOTE)
        val told = if (kind == MintPush.Kind.MELT) "_meltPushed" else "_quotePushed"
        val circuit = MintCircuit.label(body["circuit"])
        pushes.open(url, quote, circuit, said = { state ->
            val js = "window.FoxyWallet && window.FoxyWallet.$told(${FoxyBridge.literal(quote)}, ${FoxyBridge.literal(state)}, ${FoxyBridge.literal(mint)})"
            host.post { host.evaluate(js) }
        }, kind = kind) { opened ->
            resolve(id, if (opened) "ok" else null, if (opened) null else NOT_OPENED)
        }
    }

    private fun unsubscribe(id: String, body: Map<String, Any?>) {
        // by mint and quote; a page that names no mint lets every socket for the quote go
        val quote = body["quote"] as? String
        val kind = MintPush.Kind.named(body["kind"])
        if (quote != null && kind != null) {
            val url = (body["url"] as? String)?.let { MintPush.socketUrl(it) }
            when {
                url != null -> pushes.close(url, quote, kind)
                // a melt's socket is let go by its mint only
                kind == MintPush.Kind.MELT -> {}
                else -> pushes.close(quote)
            }
        }
        resolve(id, "ok", null)
    }

    /** Foxy is being put away: every socket goes, each told to its page as CLOSED (FoxyWebView.swift `appEnteredBackground`). */
    fun putAway() = pushes.endAll()

    /** The page is gone, or loads again: every socket goes, told nothing (FoxyBridge.swift `pageGone`). */
    fun pageGone() = pushes.endAllSilently()
}
