package io.islandbitcoin.foxy.keychain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FOXY-HIGH-24, the launch order: the migration window is noted in FoxyApplication.onCreate, before anything can
 * make a WebView (the one place one is made is WebHost.create, from MainActivity, which only starts after the
 * application). A WebView started first could write Chromium's own storage files, which a later look would read as
 * an old install's. Read from the sources, as ReleaseBuildTest does; whether a fresh WebView writes those files at
 * all needs a phone (one look at app_webview after a first launch).
 */
class SeedMigrationLaunchOrderTest {
    private val main = File(System.getProperty("foxy.mainSrc") ?: "src/main/java", "io/islandbitcoin/foxy")

    private fun source(path: String) = File(main, path).readText()

    @Test
    fun theWindowIsNotedAtTheProcessStartBeforeAnyWebView() {
        val app = source("FoxyApplication.kt")
        // the code alone: a comment may name a WebView
        val onCreate = app.substringAfter("override fun onCreate()").lines().joinToString("\n") { it.substringBefore("//") }
        val noted = onCreate.indexOf("migrationWindow.noteLaunch(")
        assertTrue("FoxyApplication.onCreate notes the window", noted >= 0)
        assertTrue("nothing before it in onCreate makes a WebView", !onCreate.substring(0, noted).contains("WebView"))
    }

    @Test
    fun theOnlyWebViewIsMadeInWebHostCreate() {
        val makers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            Regex("""(QuietKeyboardWebView|[^.\w]WebView)\(\s*(activity|context|this)""").findAll(f.readText()).map { f.name to it.value.trim() }
        }.toSet()
        // the class's own header and super call, and the one construction
        assertEquals(setOf("QuietKeyboardWebView.kt" to "QuietKeyboardWebView(context", "QuietKeyboardWebView.kt" to "WebView(context", "WebHost.kt" to "QuietKeyboardWebView(activity"), makers)
    }
}
