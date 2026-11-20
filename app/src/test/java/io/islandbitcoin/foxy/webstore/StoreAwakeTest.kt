package io.islandbitcoin.foxy.webstore

import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The hard fixed point, Build 27. The pinned page (iOS ca41d6c9) asks for the store and cannot run without it: with the
 * app's bridge and no store given, its store object refuses to start (Web/foxy-store.js), so this build wakes the store
 * (StoreHost.WAKES) for a page that asks (BuildConfig.PAGE_ASKS_STORE), and its launch is native-only
 * (StoreStages.NATIVE_ONLY): mode 3, the file the wallet's only store, the WebView's old store brought in once.
 */
class StoreAwakeTest {
    private val index = File(TestSupport.core, "web/index.html")

    @Test
    fun thePinnedPageAsksForTheStoreAndThisBuildWakesIt() {
        assertTrue("core/web/index.html loads .store.js", StoreHost.asks(index.readBytes()))
        assertEquals(StoreHost.asks(index.readBytes()), BuildConfig.PAGE_ASKS_STORE)
        assertTrue("this build wakes the store", StoreHost.WAKES)
        assertTrue(StoreHost.wakes(BuildConfig.PAGE_ASKS_STORE))
        assertFalse("never for a page that does not ask", StoreHost.wakes(false))
        assertTrue("and its launch is native-only", StoreStages.NATIVE_ONLY)
        // one script of the page posts a batch, its store object
        val posting = File(TestSupport.core, "web").listFiles()!!
            .filter { (it.name.endsWith(".js") || it.name.endsWith(".html")) && it.readText().contains("'storePut'") }
            .map { it.name }
        assertEquals(listOf("foxy-store.js"), posting)
        // the page knows two modes: none at all (a browser, a test), and the file alone; with the app's bridge it needs the file
        val store = File(TestSupport.core, "web/foxy-store.js").readText()
        assertTrue(store.contains("var wired = !!(boot && boot.mode === 3 && gen > 0);"))
        assertTrue(store.contains("if (!wired && (boot || handler())) {"))
        assertTrue("the mode script the app gives is mode 3", StoreScript.modeScript(3, 1).contains("\"mode\":3"))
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
        // the store's link (the file following the seed, a read refused, ERASE) is attached by wakeStoreSeed alone; the
        // seed's note is kept store or no store, as iOS keeps it (FoxyServices.seedTag, review 2026-11-20 android-2 M1)
        val services = File("src/main/java/io/islandbitcoin/foxy/FoxyServices.kt").readText()
        assertEquals(1, Regex("wakeStoreSeed\\(\\)").findAll(src).count())
        assertTrue(services.contains("fun wakeStoreSeed()"))
        val wake = services.substringAfter("fun wakeStoreSeed()").substringBefore("fun environment()")
        assertTrue(wake.contains("StoreSeedLink.of(seedTag)"))
        assertFalse("the vault's hooks are not the store's", wake.contains("seedItemWritten"))
        assertTrue(services.substringBefore("fun wakeStoreSeed()").contains("vault.seedItemWritten = { words -> tag.writtenWords(words) }"))
        assertTrue(services.contains("currentTag = { seedTag.current() }"))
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
