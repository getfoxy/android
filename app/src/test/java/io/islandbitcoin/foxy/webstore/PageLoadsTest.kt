package io.islandbitcoin.foxy.webstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which loads of the main frame the app started (PageLoads): every load the app starts carries a mark of its own,
 * used once; a reload repeats the address of the page loaded, so its mark is one already used; a step back, a load
 * with no mark, or one at another address is the page's own.
 */
class PageLoadsTest {
    private val page = "https://appassets.androidplatform.net/assets/web/index.html"
    private var n = 0
    private val loads = PageLoads { "m" + (++n) }

    @Test
    fun aLoadTheAppStartedStartsOnceAndAReloadOfItIsThePagesOwn() {
        val first = loads.address(page)
        assertEquals("$page?load=m1", first)
        assertTrue(loads.started(first))
        assertFalse("a reload: the same address again", loads.started(first))
        val second = loads.address(page)
        assertTrue(loads.started(second))
        assertFalse("a step back to the page before", loads.started(first))
        assertFalse("the reload of the second", loads.started(second))
    }

    @Test
    fun aLoadWithNoMarkOrAnotherAddressIsThePagesOwn() {
        val a = loads.address(page)
        assertFalse(loads.started(page))
        assertFalse(loads.started(null))
        assertFalse(loads.started("$page?load="))
        assertFalse(loads.started("$page?load=m9"))
        assertFalse("the mark on another address", loads.started("https://appassets.androidplatform.net/assets/web/other.html?load=m1"))
        assertTrue("still the app's own, unused", loads.started(a))
    }

    @Test
    fun aLoadReplacedBeforeItStartedLetsNothingInLater() {
        val a = loads.address(page)
        val b = loads.address(page)
        assertTrue(loads.started(b))
        assertFalse("the load b replaced", loads.started(a))
        // two loads that both start, in order
        val c = loads.address(page)
        val d = loads.address(page)
        assertTrue(loads.started(c))
        assertTrue(loads.started(d))
        assertFalse(loads.started(c))
    }

    @Test
    fun theAddressReadsBackAsThePage() {
        val a = loads.address(page)
        assertEquals(page, PageLoads.page(a))
        assertEquals(page, PageLoads.page("$a#send"))
        assertEquals("m1", PageLoads.markOf("$a#send"))
        assertEquals("m1", PageLoads.markOf("$page?x=1&load=m1"))
        assertNull(PageLoads.markOf(page))
        assertEquals("a fragment move keeps the mark the page was loaded with", "m1", PageLoads.markOf("$page?load=m1#x?load=m2"))
        val real = PageLoads()
        assertTrue(real.address(page) != real.address(page))
    }
}
