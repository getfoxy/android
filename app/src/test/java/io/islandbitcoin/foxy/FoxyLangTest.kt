package io.islandbitcoin.foxy

import android.view.View
import io.islandbitcoin.foxy.bridge.PromptQueue
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.webstore.FakeDisk
import io.islandbitcoin.foxy.webstore.NativeStore
import io.islandbitcoin.foxy.webstore.StoreGate
import io.islandbitcoin.foxy.webstore.StoreLangLink
import io.islandbitcoin.foxy.webstore.StoreLink
import io.islandbitcoin.foxy.webstore.StoreWriter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

class FoxyLangTest {
    private val res = File(System.getProperty("foxy.res") ?: "src/main/res")
    private val tempDirs = ArrayList<File>()
    private val writers = ArrayList<StoreWriter>()
    private val stores = ArrayList<NativeStore>()

    @Before
    fun setUp() {
        FoxyLang.resetForTesting()
        StoreLangLink.attach(null)
        FakeDisk.reset()
    }

    @After
    fun tearDown() {
        writers.forEach { it.shutdown() }
        writers.clear()
        stores.forEach { it.close() }
        stores.clear()
        StoreLangLink.attach(null)
        FoxyLang.resetForTesting()
        FakeDisk.reset()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    @Test
    fun allThirtyFiveLanguagesResolveCleanly() {
        val expected = listOf(
            "en", "es", "pt-BR", "pt-PT", "fr", "it", "de", "nl",
            "ru", "uk", "pl", "cs", "sv", "fi",
            "ha", "yo", "ig", "af", "zu", "xh", "sw",
            "ja", "ko", "zh-Hans", "vi", "th", "km",
            "hi", "id", "ms", "tl", "tr",
            "ar", "fa", "ur",
        )
        assertEquals(35, FoxyLang.SUPPORTED_CODES.size)
        assertEquals(expected, FoxyLang.SUPPORTED_CODES)
        for (code in expected) {
            assertEquals(code, FoxyLang.resolveCode(code))
            assertEquals(code, FoxyLang.resolveCode(code.lowercase()))
            assertEquals(code, FoxyLang.resolveCode(code.uppercase()))
        }
    }

    @Test
    fun regionalAndLegacyTagsMapToCanonicalCodes() {
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-PT"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt_PT"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-AO"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-MZ"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-CV"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-GW"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-ST"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-TL"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt-BR"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt_BR"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt-US"))

        assertEquals("zh-Hans", FoxyLang.resolveCode("zh"))
        assertEquals("zh-Hans", FoxyLang.resolveCode("zh-CN"))
        assertEquals("zh-Hans", FoxyLang.resolveCode("zh_SG"))
        assertEquals("zh-Hans", FoxyLang.resolveCode("zh-Hans"))
        assertEquals("zh-Hans", FoxyLang.resolveCode("zh-Hans-CN"))
        assertEquals("en", FoxyLang.resolveCode("zh-Hant"))
        assertEquals("en", FoxyLang.resolveCode("zh-TW"))
        assertEquals("en", FoxyLang.resolveCode("zh-HK"))

        assertEquals("tl", FoxyLang.resolveCode("fil"))
        assertEquals("tl", FoxyLang.resolveCode("fil-PH"))
        assertEquals("id", FoxyLang.resolveCode("in"))
        assertEquals("id", FoxyLang.resolveCode("in-ID"))
        assertEquals("id", FoxyLang.resolveCode("id-ID"))
        assertEquals("fa", FoxyLang.resolveCode("per"))
        assertEquals("fa", FoxyLang.resolveCode("fa-IR"))
        assertEquals("es", FoxyLang.resolveCode("es_MX"))
        assertEquals("es", FoxyLang.resolveCode("es-419"))
        assertEquals("ar", FoxyLang.resolveCode("ar-SA"))
        assertEquals("ur", FoxyLang.resolveCode("ur-PK"))

        assertEquals("en", FoxyLang.resolveCode(null))
        assertEquals("en", FoxyLang.resolveCode(""))
        assertEquals("en", FoxyLang.resolveCode("   "))
        assertEquals("en", FoxyLang.resolveCode("eo"))
        assertEquals("en", FoxyLang.resolveCode("xx-YY"))
    }

    @Test
    fun androidResourceQualifiersHandleSpecialLocales() {
        assertEquals("", FoxyLang.androidResQualifier("en"))
        assertEquals("values", FoxyLang.androidResDir("en"))
        assertEquals("es", FoxyLang.androidResQualifier("es"))
        assertEquals("values-es", FoxyLang.androidResDir("es"))
        assertEquals("pt-rBR", FoxyLang.androidResQualifier("pt-BR"))
        assertEquals("values-pt-rBR", FoxyLang.androidResDir("pt-BR"))
        assertEquals("pt-rPT", FoxyLang.androidResQualifier("pt-PT"))
        assertEquals("values-pt-rPT", FoxyLang.androidResDir("pt-PT"))
        assertEquals("b+zh+Hans", FoxyLang.androidResQualifier("zh-Hans"))
        assertEquals("values-b+zh+Hans", FoxyLang.androidResDir("zh-Hans"))
        assertEquals("in", FoxyLang.androidResQualifier("id"))
        assertEquals("values-in", FoxyLang.androidResDir("id"))
        assertEquals("tl", FoxyLang.androidResQualifier("fil-PH"))
        assertEquals("ar", FoxyLang.androidResQualifier("ar"))
        assertEquals("fa", FoxyLang.androidResQualifier("fa"))
        assertEquals("ur", FoxyLang.androidResQualifier("ur"))

        val dirs = FoxyLang.SUPPORTED_CODES.map { FoxyLang.androidResDir(it) }
        assertEquals("all 35 languages map to unique resource directories", 35, dirs.toSet().size)
    }

    @Test
    fun jvmDefaultIsEnglishAndAutoFollowsOsPreferenceOrder() {
        assertEquals("auto", FoxyLang.mode())
        assertEquals("en", FoxyLang.currentCode())

        FoxyLang.setOsLanguagesForTesting(listOf("ca-ES", "es-MX", "fr-FR"))
        assertEquals("es", FoxyLang.currentCode())

        FoxyLang.setOsLanguagesForTesting(listOf("zh-Hant-TW", "ja-JP"))
        assertEquals("ja", FoxyLang.currentCode())

        FoxyLang.setOsLanguagesForTesting(listOf("eo", "en-GB", "es-ES"))
        assertEquals("en", FoxyLang.currentCode())

        FoxyLang.setOsLanguagesForTesting(listOf("xx-YY"))
        assertEquals("en", FoxyLang.currentCode())

        // explicit override beats OS language
        assertTrue(FoxyLang.setPreferredMode("ar"))
        assertEquals("ar", FoxyLang.mode())
        assertEquals("ar", FoxyLang.currentCode())
        assertFalse("repeating the same override returns false", FoxyLang.setPreferredMode("ar"))

        // explicit English beats Spanish OS language
        FoxyLang.setOsLanguagesForTesting(listOf("es-MX"))
        assertTrue(FoxyLang.setPreferredMode("en"))
        assertEquals("en", FoxyLang.mode())
        assertEquals("en", FoxyLang.currentCode())

        // auto / null / unknown restores OS language resolution
        assertTrue(FoxyLang.setPreferredMode("auto"))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("es", FoxyLang.currentCode())

        assertTrue(FoxyLang.setPreferredMode("fr"))
        assertTrue(FoxyLang.setPreferredMode(null))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("es", FoxyLang.currentCode())

        assertTrue(FoxyLang.setPreferredMode("de"))
        assertTrue(FoxyLang.setPreferredMode("zz-ZZ"))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("es", FoxyLang.currentCode())
    }

    @Test
    fun rtlDetectionMatchesArabicFarsiAndUrduOnly() {
        for (code in FoxyLang.SUPPORTED_CODES) {
            val rtl = code == "ar" || code == "fa" || code == "ur"
            assertEquals("isRtl($code)", rtl, FoxyLang.isRtl(code))
            assertEquals(
                "layoutDirection($code)",
                if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,
                FoxyLang.layoutDirection(code),
            )
        }
        FoxyLang.setPreferredMode("ar")
        assertTrue(FoxyLang.isRtl)
        FoxyLang.setPreferredMode("es")
        assertFalse(FoxyLang.isRtl)
    }

    @Test
    fun bip39NoticeIsEmptyInEnglishAndPresentInNonEnglish() {
        assertEquals("", FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("es")
        assertEquals(FoxyLang.SEED_WORDS_ALWAYS_ENGLISH_FALLBACK, FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("ar")
        assertEquals(FoxyLang.SEED_WORDS_ALWAYS_ENGLISH_FALLBACK, FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("en")
        assertEquals("", FoxyLang.seedWordsAreEnglishNotice())
    }

    @Test
    fun passiveStoreSyncUpdatesFoxyLangAcrossOpenPutViewAndStoreLink() {
        StoreLangLink.attach { raw -> FoxyLang.setPreferredMode(raw) }

        val dir = TestSupport.tempDir("lang-store").also { tempDirs.add(it) }
        val folder = File(dir, NativeStore.FOLDER_NAME)
        val store = (NativeStore.open(folder, FakeDisk.OPENER) as NativeStore.Opened.Good).store.also { stores.add(it) }
        assertEquals("auto", FoxyLang.mode())

        // Direct NativeStore.put updates lang and notifies StoreLangLink
        store.put(listOf(NativeStore.Change(StoreLangLink.KEY, "es")))
        assertEquals("es", store.lang)
        assertEquals("es", FoxyLang.currentCode())

        // Unrelated key does not reset foxy.lang
        store.put(listOf(NativeStore.Change("foxy.theme", "dark")))
        assertEquals("es", store.lang)
        assertEquals("es", FoxyLang.currentCode())

        // Re-opening on a locked phone must NOT notify StoreLangLink
        store.close()
        FoxyLang.setPreferredMode("fr")
        val locked = NativeStore.open(folder, FakeDisk.OPENER) { false }
        assertTrue(locked is NativeStore.Opened.Unreadable)
        assertEquals("fr", FoxyLang.currentCode())

        // Re-opening unlocked restores persisted "es" from the store
        val reopened = (NativeStore.open(folder, FakeDisk.OPENER) { true } as NativeStore.Opened.Good).store.also { stores.add(it) }
        assertEquals("es", reopened.lang)
        assertEquals("es", FoxyLang.currentCode())

        // StoreLink.storePut updates FoxyLang immediately in memory
        val writer = StoreWriter(reopened).also { writers.add(it) }
        val link = StoreLink(StoreGate.Mode.THREE, writer, evaluate = {})
        val gen = link.newPage()
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 1.0, "ops" to listOf(listOf(StoreLangLink.KEY, "ar"))))
        assertEquals("ar", FoxyLang.currentCode())
        assertTrue(FoxyLang.isRtl)

        // Unrelated storePut ops keep "ar"
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 2.0, "ops" to listOf(listOf("foxy.other", "1"))))
        assertEquals("ar", FoxyLang.currentCode())

        // Removing foxy.lang restores "auto"
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 3.0, "ops" to listOf(listOf(StoreLangLink.KEY, null))))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("en", FoxyLang.currentCode())

        // StoreWriter.storeScriptMaker notifies from view
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 4.0, "ops" to listOf(listOf(StoreLangLink.KEY, "pt-BR"))))
        writer.settle()
        FoxyLang.setPreferredMode("en")
        val done = CountDownLatch(1)
        val maker = writer.storeScriptMaker(3, gen, false, emptyList())
        maker { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("pt-BR", FoxyLang.currentCode())
    }

    @Test
    fun hostApprovalsAllowsExactGetfoxyIoOnly() {
        val prompts = PromptQueue { _, _ -> null }
        val approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts)
        assertTrue(HostApprovals.isOwnSite("getfoxy.io"))
        assertTrue(HostApprovals.isOwnSite("GETFOXY.IO."))
        assertTrue(approvals.isApproved("getfoxy.io"))
        assertFalse(HostApprovals.isOwnSite("evil.getfoxy.io"))
        assertFalse(approvals.isApproved("evil.getfoxy.io"))
        assertFalse(approvals.isApproved("sub.getfoxy.io"))
        assertFalse(approvals.isApproved("getfoxy.io.evil.com"))
    }

    @Test
    fun englishAndSpanishStringResourcesHaveMatchingKeysAndPlaceholders() {
        val en = parseStrings(File(res, "values/strings.xml"))
        val es = parseStrings(File(res, "values-es/strings.xml"))
        assertTrue("values/strings.xml has keys", en.size >= 100)
        assertEquals("values/strings.xml and values-es/strings.xml key sets match", en.keys, es.keys)
        assertEquals("The 12 recovery words are always in English.", en["seed_words_always_english"])
        assertNotEquals(en["seed_words_always_english"], es["seed_words_always_english"])

        val placeholder = Regex("""%(?:\d+\$)?[sd]|%%""")
        for ((key, enVal) in en) {
            val esVal = es.getValue(key)
            val enPh = placeholder.findAll(enVal).map { it.value }.sorted().toList()
            val esPh = placeholder.findAll(esVal).map { it.value }.sorted().toList()
            assertEquals("placeholders for $key", enPh, esPh)
        }
    }

    private fun parseStrings(file: File): Map<String, String> {
        assertTrue("$file exists", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            out[el.getAttribute("name")] = el.textContent
        }
        return out
    }
}
