package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * FOXY-MED-76: numbers written into files and keys are ASCII whatever the phone's language. With the default locale one
 * that writes its own digits (Arabic here), `"%09d".format(n)` wrote ٠٠٠٠٠٠٠٠١, so a counter file's fingerprint, compared
 * byte for byte with the one recorded, changed with the phone's language; and `report.%08d` keys no longer sorted or
 * read back. Both now format with Locale.ROOT.
 */
class LocaleDigitsTest {
    private val was = Locale.getDefault()

    @After
    fun restore() = Locale.setDefault(was)

    private val arabicDigits = Locale.forLanguageTag("ar-EG-u-nu-arab")

    @Test
    fun aDefaultLocaleWithItsOwnDigitsWouldWriteThem() {
        Locale.setDefault(arabicDigits)
        assertTrue("the trap is real on this JDK", "%09d".format(1).any { it !in '0'..'9' })
    }

    @Test
    fun aCounterFilesFingerprintIsAsciiInAnyLocale() {
        val dir = TestSupport.tempDir("locale-digits")
        try {
            val f = File(dir, "foxy-counters.json").apply { writeText("{}") }
            Locale.setDefault(Locale.ROOT)
            val plain = CounterStore.fingerprint(f)!!
            Locale.setDefault(arabicDigits)
            val local = CounterStore.fingerprint(f)!!
            assertTrue(local, local.all { it.code < 128 })
            assertTrue("the same file, the same fingerprint", plain == local)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun noNumberIsFormattedForAFileOrKeyWithoutLocaleRoot() {
        val main = File(System.getProperty("foxy.mainSrc") ?: "src/main/java")
        val bare = Regex(""""[^"]*%0\d+d[^"]*"\.format\((?!\s*(java\.util\.)?Locale\.ROOT)""")
        val found = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().filter { bare.containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" }
        }.toList()
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }
}
