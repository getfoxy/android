package io.islandbitcoin.foxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FOXY-HIGH-28: the Play bundle keeps every language pack in the base APK.
 *
 * FoxyLang chooses the language inside the app, so a phone must hold all 35 packs, not only
 * the ones its system languages name. Play splits languages by default; app/build.gradle.kts
 * turns that off (`bundle { language { enableSplit = false } }`), and the test task hands over
 * the value Gradle evaluated (`foxy.bundleLanguageSplit`), so removing the block fails here.
 */
class BundleLanguageTest {
    private val res = File(System.getProperty("foxy.res") ?: "src/main/res")

    @Test
    fun theBundleDoesNotSplitLanguages() {
        assertEquals(
            "app/build.gradle.kts must say bundle { language { enableSplit = false } }",
            "false", System.getProperty("foxy.bundleLanguageSplit"),
        )
    }

    @Test
    fun everyFoxyLanguageHasItsPackInTheBase() {
        assertEquals(35, FoxyLang.SUPPORTED_CODES.size)
        for (code in FoxyLang.SUPPORTED_CODES) {
            val strings = File(res, FoxyLang.androidResDir(code) + "/strings.xml")
            assertTrue("$code: ${strings.path} is in main/res", strings.isFile)
        }
        val packs = res.listFiles { f -> f.isDirectory && (f.name == "values" || f.name.startsWith("values-")) && File(f, "strings.xml").isFile }!!
        assertEquals("one strings pack per Foxy language", 35, packs.size)
    }
}
