package io.islandbitcoin.foxy.flashcard

/**
 * A card held to the phone, on its way to the page: one message, kept until the page
 * can take it, and told once (getfoxy/iOS `Foxy/Flashcard/CardTapDelivery.swift`, ENG-668).
 *
 * Android hands Foxy the card's address ([CardAddress]) and nothing else, and Foxy
 * passes on that a card was tapped. The page decides what to do with it, by what is on
 * its screen (`cardTapRule`); this only gets the message there, and it must not do it
 * too early or twice:
 *
 *  - Kept. The address often arrives before the page can take it: a launch from the
 *    card brings it in onCreate, before the page has even loaded. It waits, and is
 *    told when the page is up.
 *  - Not under a cover. While the splash cover is over the page (SplashCover), nobody
 *    is looking at it. Android has no app-switcher cover (FLAG_SECURE blanks the
 *    Recents thumbnail instead), so the splash is the only one.
 *  - Not before the return is told. When Foxy comes back from the background the page
 *    raises its lock on hearing so (`_resumed`), and a card heard of before that would
 *    find no lock to wait behind. After a trip to the background nothing is told
 *    until the return has been ([cameBack], from PutAway after `_resumed`).
 *  - Asked again. A page that has loaded has not booted: the question is asked every
 *    [RETRY_AFTER_MS] until the answer is yes, one chain of asks at a time (FOXY-LOW-33:
 *    each event that asked began a chain of its own). A page that says it is ready
 *    (`cardTapReady`, [pageReady], PERF-CARD-13) is asked at once instead of at the next
 *    ask; the asks stay as the fallback for a page that never says so. It is given up
 *    [LAPSE_MS] after the latest address arrived, so a phone opened by hand much later is
 *    never sent to a card.
 *  - Once. Addresses that arrive while one waits are the same tap, and a yes ends it.
 *    A question is never given up on while its page lives: as on iOS there is no
 *    timer on the answer, so a page slow to answer (blocked at boot) is not asked a
 *    second time and cannot act twice. A page whose process ended never answers;
 *    [pageGone] forgets that question (its answer, if one ever comes, is ignored) and
 *    the reloaded page is asked afresh.
 *
 * The page is told a fixed message ([CardAddress.PAGE_CALL]), or, for a Cashu Card 2.3 whose
 * tag rotates, one of three fixed messages naming its route ([RotatingTag]: set-up, one of this
 * phone's cards by its key, or someone else's card; iOS d7a00a41). Nothing else of the address
 * is here, and nothing of it, nor the route, is logged. One per MainActivity (its page); main
 * thread only.
 */
class CardTapDelivery(
    /** The clock, ms; any monotonic one (SystemClock.elapsedRealtime in the app). */
    private val now: () -> Long,
    /** Runs `run` after `ms` on the main thread (a Handler post in the app). */
    private val wait: (ms: Long, run: () -> Unit) -> Unit,
    private val say: (String) -> Unit,
    /**
     * Runs `task` off the main thread: [ownedCards] opens up to 32 sealed files, a Keystore call each, which held the
     * main thread for 20 to 80 ms while Foxy was opening from a card (PERF-CARD-11). Only the route comes back, through
     * [toMain]. Both at once on the caller's thread by default (the tests).
     */
    private val offMain: (task: () -> Unit) -> Unit = { it() },
    /** Runs `task` on the main thread (a Handler post in the app). */
    private val toMain: (task: () -> Unit) -> Unit = { it() },
) {
    companion object {
        /** How long after the address arrived a tap is still told. */
        const val LAPSE_MS = 60_000L

        /** How long between one question to the page and the next. */
        const val RETRY_AFTER_MS = 300L

        /** What the page is asked for the cards' keys ([ownedKeys]). */
        const val KEYS_CALL = "window.FoxyWallet && window.FoxyWallet._cardTagKeys && window.FoxyWallet._cardTagKeys()"

        /**
         * The page's answer to [KEYS_CALL]: JSON text, a list of the cards' keys; anything that is not text is not yet,
         * and text that is not a list of text (or is longer than any list of cards could be) is unknown.
         */
        fun keys(fromPage: Any?): OwnedKeys {
            val text = fromPage as? String ?: return OwnedKeys.NotYet
            if (text.toByteArray(Charsets.UTF_8).size > 65_536) return OwnedKeys.Unknown
            val list = try {
                io.islandbitcoin.foxy.bridge.Json.parse(text) as? List<*>
            } catch (e: Exception) {
                null
            } ?: return OwnedKeys.Unknown
            val keys = list.mapNotNull { it as? String }
            return if (keys.size == list.size) OwnedKeys.Keys(keys) else OwnedKeys.Unknown
        }

        /**
         * The same, from what Android's evaluateJavascript hands back: the page's value as JSON text ("null" for none, a
         * quoted string for text). Text the page gave is read as [keys] reads it; anything else is not yet.
         */
        fun keysEvaluated(raw: String?): OwnedKeys {
            if (raw == null) return OwnedKeys.NotYet
            val value = try {
                io.islandbitcoin.foxy.bridge.Json.parse(raw)
            } catch (e: Exception) {
                return OwnedKeys.NotYet
            }
            return keys(value as? String)
        }

        const val ARRIVED = "a card's address arrived"
        const val TOLD = "told the page"
        const val GIVEN_UP = "given up, the page did not take it within a minute"
    }

    /** Asks the page, and calls back with whether it took the message. MainActivity sets it to the web view's. */
    var tell: ((done: (Boolean) -> Unit) -> Unit)? = null

    /** What the page says of the cards MY CARDS lists as this phone's now, for a rotating tag's check ([RotatingTag]). */
    sealed class OwnedKeys {
        /** The page cannot say yet (not loaded, not booted, the lock not decided): asked again. */
        object NotYet : OwnedKeys() { override fun toString() = "NotYet" }
        /** The page could not read its list: the address is the plain one, today's tap. */
        object Unknown : OwnedKeys() { override fun toString() = "Unknown" }
        /** The cards' keys, newest seen first. */
        data class Keys(val keys: List<String>) : OwnedKeys()
    }

    /**
     * Asks the page which cards MY CARDS lists as this phone's now ([KEYS_CALL]). Asked only for a tagged address, and
     * only once the page can be asked, so a launch from the card is checked against this phone's cards and not against
     * none. MainActivity sets it; with none, a tagged address is the plain one.
     */
    var ownedKeys: ((done: (OwnedKeys) -> Unit) -> Unit)? = null

    /**
     * Those cards, each with its c, for the check: MainActivity reads them from their sealed files by name
     * (CardSecrets.forTag), never the seed; none by default.
     */
    var ownedCards: (List<String>) -> RotatingTag.Mine = { RotatingTag.Mine(emptyList(), unsure = false) }

    /** The card's address not yet read for its route, in memory only, until the page is first asked. */
    private var unread: String? = null

    /** Where the address waiting to be told sends the person ([RotatingTag.Route]): a hint for the first screen. Back to plain once told or given up. */
    var route: RotatingTag.Route = RotatingTag.Route.Plain
        private set

    /** What the page is told for the address waiting: [CardAddress.PAGE_CALL] for a plain one. */
    val pageCall: String get() = RotatingTag.pageCall(route)

    /** When the tap that has not been told yet arrived, or null. */
    var since: Long? = null
        private set
    private var asking = false

    /** Which page a question went to: bumped by [pageGone], so a dead page's answer is not heard. */
    private var generation = 0

    /** Which ask again is the live one: every [attempt] moves it on, so an older one waiting does nothing (FOXY-LOW-33). */
    private var retries = 0

    /** The page said it is ready while a question was out to it: the answer, if not yes, is asked again at once. */
    private var readySaid = false
    private var loaded = false
    private var covered = true
    private var returning = false

    /**
     * An address arrived. Anything but the card's own is dropped without a word. The card's own is read for its route
     * ([RotatingTag]) when the page can be asked. (iOS reads none on a first run, where it is an arrival; Android has no
     * arrivals, so it is read always.)
     */
    fun received(url: String?) {
        if (!CardAddress.isCard(url)) return
        unread = url
        route = RotatingTag.Route.Plain
        cardTapped()
    }

    /** A card was tapped. Addresses while one waits are the same tap, and a later one renews how long it waits. */
    fun cardTapped() {
        if (since == null) say(ARRIVED)
        since = now()
        attempt()
    }

    /** The page has finished loading. It has not necessarily booted: the question is asked, and asked again, until it answers yes. */
    fun pageLoaded() {
        loaded = true
        attempt()
    }

    /**
     * The page is gone (its process ended) and is being loaded again. A question still
     * out to it will never be answered, or answered by a page that is no more: it is
     * forgotten, and the reloaded page is asked when it has loaded.
     */
    fun pageGone() {
        loaded = false
        asking = false
        readySaid = false
        generation++
    }

    /**
     * The page has put its door up (`cardTapReady`): it has loaded and booted, so a tap waiting is asked now, not at the
     * next [RETRY_AFTER_MS]. The cover and the return from the background still hold it back, and the page's own lock
     * decides what it does with it, as before.
     */
    fun pageReady() {
        loaded = true
        // a question already out is answered first: a no to it is asked again at once
        readySaid = asking
        attempt()
    }

    /** The next ask, [RETRY_AFTER_MS] on; or now, once, when the page said it is ready meanwhile. */
    private fun askAgain() {
        if (readySaid) {
            readySaid = false
            attempt()
            return
        }
        val mine = retries
        wait(RETRY_AFTER_MS) { if (mine == retries) attempt() }
    }

    /** The splash cover went up or came down. */
    fun coverChanged(up: Boolean) {
        covered = up
        if (!up) attempt()
    }

    /** Foxy went to the background: nothing is told until it is back and the page has been told so. */
    fun wentToBackground() {
        returning = true
    }

    /** Foxy is back and the page has been told it is (`_resumed`). */
    fun cameBack() {
        returning = false
        attempt()
    }

    /** Whether the page may be asked now. */
    val ready: Boolean get() = loaded && !covered && !returning

    private fun attempt() {
        // any ask now ends an ask again still waiting: one chain at a time
        retries++
        val began = since ?: return
        if (now() - began >= LAPSE_MS) {
            since = null
            unread = null
            route = RotatingTag.Route.Plain
            say(GIVEN_UP)
            return
        }
        val ask = tell
        if (!ready || asking || ask == null) return
        val url = unread
        if (url != null) {
            val keysAsk = ownedKeys
            if (RotatingTag.shape(url) is RotatingTag.Shape.Tagged && keysAsk != null) {
                // which cards are this phone's now is the page's to say: asked, then this is tried again
                asking = true
                val asked = generation
                keysAsk { answer ->
                    if (asked != generation) return@keysAsk
                    asking = false
                    if (since == null) return@keysAsk
                    // another address came while the page was asked: that one is read instead
                    if (unread != url) {
                        attempt()
                        return@keysAsk
                    }
                    when (answer) {
                        is OwnedKeys.NotYet -> {
                            askAgain()
                            return@keysAsk
                        }
                        is OwnedKeys.Unknown -> {
                            unread = null
                            route = RotatingTag.Route.Plain
                        }
                        is OwnedKeys.Keys -> {
                            /* The sealed files read off the main thread; only the route comes back to it, and nothing is asked
                             * meanwhile. The address stays unread until the route lands (iOS f3711872): a page gone during the
                             * read (pageGone) has the next page asked about it afresh, where it was told the address with no
                             * route, and the gone page's read moves nothing. */
                            asking = true
                            val reading = generation
                            offMain {
                                val found = RotatingTag.routeOf(url) { ownedCards(answer.keys) }
                                toMain {
                                    if (reading != generation) return@toMain
                                    asking = false
                                    if (since == null) return@toMain
                                    // another address came while the cards were read: that one is read instead
                                    if (unread != url) {
                                        attempt()
                                        return@toMain
                                    }
                                    unread = null
                                    route = found
                                    attempt()
                                }
                            }
                            return@keysAsk
                        }
                    }
                    attempt()
                }
                return
            }
            unread = null
            // plain, new, or a tagged address with nobody to ask which cards are this phone's: never somebody else's
            route = RotatingTag.routeOf(url) { RotatingTag.Mine(emptyList(), unsure = true) }
        }
        asking = true
        val asked = generation
        ask { taken ->
            // an answer from a page that has since gone is not this page's
            if (asked != generation) return@ask
            asking = false
            if (since == null) return@ask
            if (taken) {
                since = null
                // an address that came while this one was told is the same tap: nothing of it is kept
                unread = null
                route = RotatingTag.Route.Plain
                say(TOLD)
                return@ask
            }
            askAgain()
        }
    }
}
