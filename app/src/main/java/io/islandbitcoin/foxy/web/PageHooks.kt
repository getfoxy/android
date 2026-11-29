package io.islandbitcoin.foxy.web

/**
 * What the page's activity hears of the page from WebHost (ENG-668): the page finished
 * loading ([loaded]), its process ended ([gone]), and reader mode went off at a card
 * session's end ([readerOff]). MainActivity passes them to its CardTapDelivery and
 * CardTapIntake (FoxyWebView.swift `pageLoaded`, `webViewWebContentProcessDidTerminate`).
 *
 * The order of a reload is here, where the JVM tests run it (PageHooksTest): [gone]
 * first, so a question still out to the dead page is forgotten, then the old page
 * dropped and the new one made.
 */
class PageHooks {
    var loaded: () -> Unit = {}
    var gone: () -> Unit = {}
    var readerOff: () -> Unit = {}

    /** The page has put its card-tap door up (`cardTapReady`, PERF-CARD-13). */
    var cardTapReady: () -> Unit = {}

    /**
     * The page's process ended: heard as [gone], then [destroy] and [create], in that order.
     * Not when the activity has gone meanwhile ([usable] false: the host was destroyed, or the
     * activity is finishing or destroyed): onRenderProcessGone posts this, and a Back or a
     * destroyed activity between the post and the run would otherwise make a WebView on a dead
     * activity and open the wallet's store a second time (audit 2026-11-23, WebHost Tier 1).
     */
    fun processEnded(usable: Boolean, destroy: () -> Unit, create: () -> Unit) {
        if (!usable) return
        gone()
        destroy()
        create()
    }
}
