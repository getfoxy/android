package io.islandbitcoin.foxy.webstore

import java.util.UUID

/**
 * Which loads of the main frame the app started, for a page that asks for the
 * store (Foxy/WebStore/WebSchemeHandler.swift, PageNavigation).
 *
 * Every load the app starts carries a mark of its own in its address
 * (`?load=`), made at random for that load and used once. The WebView asks
 * nothing before a reload or a refresh the page starts itself, but it tells
 * the host that a load of the main frame started, with its address. A start
 * whose mark the app did not give, or gave and saw start already, is the
 * page's own (a reload, a refresh, a step back in its history): the host stops
 * it and loads the page again its own way, so every page starts after
 * `pageGone`, the seed's `pageWillLoad` and a store prepared for it, never
 * with the page before's state or without its store.
 */
class PageLoads(private val mark: () -> String = { UUID.randomUUID().toString() }) {

    companion object {
        const val PARAM = "load"

        /** The address without its query and fragment. */
        fun page(url: String): String = url.substringBefore('#').substringBefore('?')

        /** The mark a load's address carries, or null. */
        fun markOf(url: String): String? {
            val query = url.substringBefore('#').substringAfter('?', "")
            if (query.isEmpty()) return null
            return query.split('&').firstOrNull { it.startsWith("$PARAM=") }?.removePrefix("$PARAM=")?.takeIf { it.isNotEmpty() }
        }
    }

    /** The marks given and not yet seen start, oldest first, each with the page it was given for. */
    private val given = ArrayList<Pair<String, String>>()

    /** The address of a load the app starts now: the page, with a new mark. */
    @Synchronized
    fun address(page: String): String {
        val m = mark()
        given.add(m to page)
        return "$page?$PARAM=$m"
    }

    /**
     * A load of the main frame started at `url`: true when the app started it. Its mark is used, and so is every
     * mark given before it (those loads were replaced before they started), so none of them lets a later load in.
     */
    @Synchronized
    fun started(url: String?): Boolean {
        if (url == null) return false
        val m = markOf(url) ?: return false
        val i = given.indexOfFirst { it.first == m }
        if (i < 0 || given[i].second != page(url)) return false
        repeat(i + 1) { given.removeAt(0) }
        return true
    }
}
