package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The hard fixed point: the pinned page never asks for the store, so with it
 * the whole store sleeps. The build decides once, from the index.html that
 * ships (BuildConfig.PAGE_ASKS_STORE), and WebHost makes no StoreHost, no
 * check page, no thread and no file unless it is true.
 */
class StoreAsleepTest {
    private val index = File(TestSupport.core, "web/index.html")

    @Test
    fun thePinnedPageDoesNotAskForTheStoreAndTheBuildSaysSo() {
        assertFalse("core/web/index.html loads .store.js", StoreHost.asks(index.readBytes()))
        assertEquals(StoreHost.asks(index.readBytes()), BuildConfig.PAGE_ASKS_STORE)
        assertFalse(BuildConfig.PAGE_ASKS_STORE)
        // nor does any of its scripts post a batch
        for (f in File(TestSupport.core, "web").listFiles()!!.filter { it.name.endsWith(".js") || it.name.endsWith(".html") }) {
            assertFalse("${f.name} posts storePut", f.readText().contains("'storePut'"))
        }
    }

    @Test
    fun aPageThatLoadsTheStoreScriptAsksForIt() {
        val shell = "<!doctype html><html><head><meta charset=\"utf-8\">\n  <script src=\".store.js\"></script>\n  <script src=\"foxy-store.js\"></script>\n</head></html>"
        assertTrue(StoreHost.asks(shell.toByteArray()))
        assertFalse("a mention in a comment or a string is not the tag", StoreHost.asks("// the page's .store.js is refused twice".toByteArray()))
    }

    @Test
    fun theWebHostWakesTheStoreOnlyForAPageThatAsks() {
        // read from the source: every way into the store goes through `store`, made only behind PAGE_ASKS_STORE
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertEquals("one place makes the store", 1, Regex("StoreHost\\(storePage").findAll(src).count())
        val load = src.substringAfter("private fun loadOnce()").substringBefore("// MARK: The native store")
        assertTrue(load.indexOf("if (!BuildConfig.PAGE_ASKS_STORE)") in 0 until load.indexOf("StoreHost(storePage"))
        assertTrue("the pinned page loads as before", load.contains("webView?.loadUrl(PAGE_URL)\n            return"))
    }

    @Test
    fun theStoresFilesAreNeverBackedUp() {
        // the file (noBackupFilesDir/FoxyStore), the seed's note and the launch's notes: every domain is excluded
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
            assertTrue("$domain is excluded", Regex("<exclude domain=\"$domain\" path=\"\\.\"\\s*/>").findAll(rules).count() >= 2)
        }
        val mapping = File("../docs/ANDROID-MAPPING.md").readText()
        assertTrue(mapping.contains("noBackupFilesDir/FoxyStore/wallet.sqlite"))
        assertTrue(mapping.contains(StoreSeedNotes.NOTE_NAME))
    }
}
