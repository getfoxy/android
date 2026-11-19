package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The hard fixed point. The pinned page (iOS a935dcbb) asks for the store: its
 * shell loads `.store.js` and `foxy-store.js`, and the build says so
 * (BuildConfig.PAGE_ASKS_STORE). This build still keeps the whole store asleep
 * (StoreHost.WAKES): no StoreHost, no check page, no `.store.js`, no thread,
 * no file, no seed note. The page's store object then runs as plain
 * localStorage, exactly (Web/foxy-store.js, mode 1 with no store given), so
 * the money stays where the earlier Android builds keep it, in the WebView's
 * localStorage. The store wakes with the native-only port, after the iPhone
 * test; and should a build wake it before that, it can only copy (BUILD = 1).
 */
class StoreAsleepTest {
    private val index = File(TestSupport.core, "web/index.html")

    @Test
    fun thePinnedPageAsksForTheStoreAndThisBuildKeepsItAsleep() {
        assertTrue("core/web/index.html loads .store.js", StoreHost.asks(index.readBytes()))
        assertEquals(StoreHost.asks(index.readBytes()), BuildConfig.PAGE_ASKS_STORE)
        assertFalse("this build wakes no store", StoreHost.WAKES)
        assertFalse(StoreHost.wakes(BuildConfig.PAGE_ASKS_STORE))
        assertFalse(StoreHost.wakes(true))
        // and what would wake it later only copies: the WebView's store stays the truth (mode 1)
        assertEquals(1, StoreStages.BUILD)
        // one script of the page posts a batch, its store object, and only while native gave it a store
        val posting = File(TestSupport.core, "web").listFiles()!!
            .filter { (it.name.endsWith(".js") || it.name.endsWith(".html")) && it.readText().contains("'storePut'") }
            .map { it.name }
        assertEquals(listOf("foxy-store.js"), posting)
        val store = File(TestSupport.core, "web/foxy-store.js").readText()
        assertTrue(store.contains("var copying = wired && mode === 1 && !!(given && given.gen === gen && given.mode === 1);"))
        assertTrue(store.contains("function batching() { return copying || mode !== 1; }"))
        assertTrue(store.contains("var wired = !!(boot && gen > 0);"))
    }

    @Test
    fun aPageThatLoadsTheStoreScriptAsksForIt() {
        val shell = "<!doctype html><html><head><meta charset=\"utf-8\">\n  <script src=\".store.js\"></script>\n  <script src=\"foxy-store.js\"></script>\n</head></html>"
        assertTrue(StoreHost.asks(shell.toByteArray()))
        assertFalse("a mention in a comment or a string is not the tag", StoreHost.asks("// the page's .store.js is refused twice".toByteArray()))
    }

    @Test
    fun theWebHostWakesTheStoreOnlyInABuildThatWakesItForAPageThatAsks() {
        // read from the source: every way into the store goes through `store`, made only behind StoreHost.wakes
        val src = File("src/main/java/io/islandbitcoin/foxy/web/WebHost.kt").readText()
        assertEquals("one place makes the store", 1, Regex("StoreHost\\(storePage").findAll(src).count())
        val load = src.substringAfter("private fun loadOnce()").substringBefore("// MARK: The native store")
        assertTrue(load.indexOf("if (!StoreHost.wakes(BuildConfig.PAGE_ASKS_STORE))") in 0 until load.indexOf("StoreHost(storePage"))
        assertFalse("nothing else decides it", load.contains("if (!BuildConfig.PAGE_ASKS_STORE)"))
        assertTrue("the page loads as before", load.contains("webView?.loadUrl(PAGE_URL)\n            return"))
        // asleep, `.store.js` is no asset: the loader answers it 404, and the request never leaves (the four walls)
        assertFalse(File(TestSupport.core, "web/.store.js").exists())
        assertTrue(src.contains("store?.let { s ->"))
        // the seed's note is made only by a store that wakes: the hooks are installed by wakeStoreSeed alone
        val services = File("src/main/java/io/islandbitcoin/foxy/FoxyServices.kt").readText()
        assertEquals(1, Regex("wakeStoreSeed\\(\\)").findAll(src).count())
        assertTrue(services.contains("fun wakeStoreSeed()"))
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
