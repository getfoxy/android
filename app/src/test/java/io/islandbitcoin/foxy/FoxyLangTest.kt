package io.islandbitcoin.foxy

import android.view.View
import io.islandbitcoin.foxy.bridge.PlatformRules
import io.islandbitcoin.foxy.bridge.PromptQueue
import io.islandbitcoin.foxy.bridge.SeedBridge
import io.islandbitcoin.foxy.keychain.SeedVault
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
import java.text.Normalizer
import java.util.Locale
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
            assertEquals(code, FoxyLang.resolveCode(code.lowercase(Locale.ROOT)))
            assertEquals(code, FoxyLang.resolveCode(code.uppercase(Locale.ROOT)))
        }
    }

    @Test
    fun regionalLegacyAndUnicodeExtensionTagsMapToCanonicalCodes() {
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-PT"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt_PT"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-PT-u-fw-mon"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-AO"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-AO-u-fw-mon"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-MZ"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-MZ-x-custom"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-CV"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-GW"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-ST"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-TL"))
        assertEquals("pt-PT", FoxyLang.resolveCode("pt-TL-u-ca-gregory"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt-BR"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt_BR"))
        assertEquals("pt-BR", FoxyLang.resolveCode("pt-BR-u-fw-mon"))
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
        // Oversized values (> MAX_TAG_LENGTH) are rejected cleanly without allocations
        assertEquals("en", FoxyLang.resolveCode("es-" + "a".repeat(FoxyLang.MAX_TAG_LENGTH)))
        assertEquals("en", FoxyLang.resolveCode("a".repeat(10_000)))
    }

    @Test
    fun androidResourceQualifiersAndLocaleForHandleAllThirtyFiveCodes() {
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

        for (code in FoxyLang.SUPPORTED_CODES) {
            val loc = FoxyLang.localeFor(code)
            assertEquals("localeFor($code) round-trips", code, FoxyLang.resolveCode(loc.toLanguageTag()))
        }
        assertEquals("zh", FoxyLang.localeFor("zh-Hans").language)
        assertEquals("Hans", FoxyLang.localeFor("zh-Hans").script)
        assertEquals("BR", FoxyLang.localeFor("pt-BR").country)
        assertEquals("PT", FoxyLang.localeFor("pt-PT").country)
        assertEquals("İ", "i".uppercase(FoxyLang.localeFor("tr")))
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

        // oversized override restores auto cleanly
        FoxyLang.setOsLanguagesForTesting(listOf("es-MX"))
        assertTrue(FoxyLang.setPreferredMode("fr-" + "x".repeat(FoxyLang.MAX_TAG_LENGTH)))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("es", FoxyLang.currentCode())

        // explicit English beats Spanish OS language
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
    fun bip39NoticeAndAuthReasonsBehaveCleanlyInJvmTests() {
        assertEquals("", FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("es")
        assertEquals(FoxyLang.SEED_WORDS_ALWAYS_ENGLISH_FALLBACK, FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("ar")
        assertEquals(FoxyLang.SEED_WORDS_ALWAYS_ENGLISH_FALLBACK, FoxyLang.seedWordsAreEnglishNotice())
        FoxyLang.setPreferredMode("en")
        assertEquals("", FoxyLang.seedWordsAreEnglishNotice())

        val authReasons = PlatformRules.BIOMETRIC_REASONS + listOf(
            SeedVault.OPEN_REASON,
            SeedVault.SHOW_REASON,
            SeedVault.SAVE_REASON,
            SeedVault.GUARD_ON_REASON,
            SeedVault.GUARD_OFF_REASON,
            SeedBridge.REPLACE_REASON,
            SeedBridge.DELETE_REASON,
            "Change a card's PIN",
            "Give a card to another wallet",
            "Move a card to another mint",
            "Reset a card",
            "Give up a card's change",
        )
        for (reason in authReasons) {
            assertEquals(reason, FoxyLang.localizeAuthReason(reason))
        }
        // Curly apostrophes also normalize cleanly and unknown strings pass through unchanged
        assertEquals("Show your wallet\u2019s seed", FoxyLang.localizeAuthReason("Show your wallet\u2019s seed"))
        assertEquals("Custom reason", FoxyLang.localizeAuthReason("Custom reason"))
    }

    @Test
    fun passiveStoreSyncPreservesOrderingAcrossOpenPutViewAndStoreLink() {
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

        // Re-opening with notifyLang = false must NOT notify StoreLangLink
        val silent = (NativeStore.open(folder, FakeDisk.OPENER, notifyLang = false) as NativeStore.Opened.Good).store
        assertEquals("es", silent.lang)
        assertEquals("fr", FoxyLang.currentCode())
        silent.close()

        // Re-opening unlocked restores persisted "es" from the store
        val reopened = (NativeStore.open(folder, FakeDisk.OPENER) { true } as NativeStore.Opened.Good).store.also { stores.add(it) }
        assertEquals("es", reopened.lang)
        assertEquals("es", FoxyLang.currentCode())

        // StoreLink.storePut multi-op batch takes the last value for foxy.lang
        val writer = StoreWriter(reopened).also { writers.add(it) }
        val link = StoreLink(StoreGate.Mode.THREE, writer, evaluate = {})
        val gen = link.newPage()
        link.storePut(
            mapOf(
                "gen" to gen.toDouble(),
                "seq" to 1.0,
                "ops" to listOf(listOf(StoreLangLink.KEY, "de"), listOf(StoreLangLink.KEY, "ar")),
            ),
        )
        assertEquals("ar", FoxyLang.currentCode())
        assertTrue(FoxyLang.isRtl)

        // Rapid sequential storePut batches: background drain commit of batch 1 must never revert batch 2
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 2.0, "ops" to listOf(listOf(StoreLangLink.KEY, "ja"))))
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 3.0, "ops" to listOf(listOf(StoreLangLink.KEY, "ko"))))
        writer.settle()
        assertEquals("ko", FoxyLang.currentCode())
        assertEquals("ko", reopened.lang)

        // Stale snapshot epoch is ignored after a newer update
        val staleEpoch = StoreLangLink.epoch()
        StoreLangLink.notify("tr")
        assertEquals("tr", FoxyLang.currentCode())
        assertFalse(StoreLangLink.notifyIfUnchanged("de", staleEpoch))
        assertEquals("tr", FoxyLang.currentCode())

        // Unrelated storePut ops keep "tr"
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 4.0, "ops" to listOf(listOf("foxy.other", "1"))))
        assertEquals("tr", FoxyLang.currentCode())

        // Oversized storePut value restores auto cleanly
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 5.0, "ops" to listOf(listOf(StoreLangLink.KEY, "x".repeat(500)))))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("en", FoxyLang.currentCode())

        // Removing foxy.lang restores "auto"
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 6.0, "ops" to listOf(listOf(StoreLangLink.KEY, "uk"))))
        assertEquals("uk", FoxyLang.currentCode())
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 7.0, "ops" to listOf(listOf(StoreLangLink.KEY, null))))
        assertEquals("auto", FoxyLang.mode())
        assertEquals("en", FoxyLang.currentCode())

        // StoreWriter.storeScriptMaker notifies from view when no newer update raced it
        link.storePut(mapOf("gen" to gen.toDouble(), "seq" to 8.0, "ops" to listOf(listOf(StoreLangLink.KEY, "pt-BR"))))
        writer.settle()
        FoxyLang.setPreferredMode("en")
        val done = CountDownLatch(1)
        val maker = writer.storeScriptMaker(3, gen, false, emptyList())
        maker { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("pt-BR", FoxyLang.currentCode())
    }

    @Test
    fun hostApprovalsAllowsExactGetfoxyIoOnlyAndCarryOverCannotWidenIt() {
        val prompts = PromptQueue { _, _ -> null }
        val approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts)
        assertTrue(HostApprovals.isOwnSite("getfoxy.io"))
        assertTrue(HostApprovals.isOwnSite("GETFOXY.IO."))
        assertTrue(approvals.isApproved("getfoxy.io"))
        assertFalse(HostApprovals.isOwnSite("evil.getfoxy.io"))
        assertFalse(approvals.isApproved("evil.getfoxy.io"))
        assertFalse(approvals.isApproved("sub.getfoxy.io"))
        assertFalse(approvals.isApproved("getfoxy.io.evil.com"))

        approvals.carryOver(listOf("getfoxy.io"))
        assertTrue(approvals.isApproved("getfoxy.io"))
        assertFalse(approvals.isApproved("evil.getfoxy.io"))
        assertFalse(approvals.isApproved("sub.getfoxy.io"))
    }

    @Test
    fun allThirtyFiveStringResourcePacksMatchKeysPlaceholdersAndEscaping() {
        val enFile = File(res, "values/strings.xml")
        val en = parseStrings(enFile)
        // 162 less the paste button's (iOS 36b8a82b), and nine card sheet lines of iOS build 4 (3a68270b); then the six
        // hold-through card sheet lines (iOS 76377ef8) in, and the words screen's two HOLD TO DELETE lines out (iOS 15aed91c);
        // then iOS Build 34's three: SEND ALL's "Send everything", "Scan what they sent" and SOMETHING NEW's notification line;
        // then Android's own SOMETHING NEW channel name (P4), the page's own word for the switch in each language
        // +1 iOS Build 35: "Scan an Ecash ID" (scan_prompt_ecash_id)
        assertEquals("values/strings.xml has 179 keys", 179, en.size)
        assertEquals("The 12 recovery words are always in English.", en["seed_words_always_english"])

        val placeholder = Regex("""%(?:\d+\$)?[sd]|%%""")
        val bareQuote = Regex("""(?<!\\)'""")
        val rawTag = Regex("""<string\s+name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val sampleArgs: Map<String, Array<Any>> = mapOf(
            "scan_progress" to arrayOf<Any>(42),
            "seed_wrong_word" to arrayOf<Any>(3),
            "seed_word_label" to arrayOf<Any>(7),
            "seed_word_invalid" to arrayOf<Any>(5),
            "host_allow_title" to arrayOf<Any>("mint.example.com"),
            "host_allow_message" to arrayOf<Any>("mint.example.com"),
            "card_key_begins" to arrayOf<Any>("a1b2c3d4"),
            "card_rate_words" to arrayOf<Any>("\$65,000"),
            "card_limit_day_changes" to arrayOf<Any>("\$50"),
            "card_limit_tap_changes" to arrayOf<Any>("\$20"),
            "card_limit_nopin_changes" to arrayOf<Any>("\$10"),
            "card_limit_off_one" to arrayOf<Any>("its daily limit"),
            "card_limit_off_many" to arrayOf<Any>("its daily limit and its limit on one payment"),
            "card_list_two" to arrayOf<Any>("A", "B"),
            "card_list_three" to arrayOf<Any>("A", "B", "C"),
            "card_pin_message" to arrayOf<Any>(6),
            "card_owner_message" to arrayOf<Any>("abcd ef01 2345 6789 abcd ef01"),
            "card_move_message" to arrayOf<Any>("bitcoin", "mint.example.com"),
            "card_give_up_message" to arrayOf<Any>(2),
            "card_sheet_hold_to_pay" to arrayOf<Any>("\$ 5.00"),
        )

        for (code in FoxyLang.SUPPORTED_CODES) {
            val dir = FoxyLang.androidResDir(code)
            val file = File(res, "$dir/strings.xml")
            assertTrue("$dir/strings.xml exists", file.isFile)
            val raw = file.readText(Charsets.UTF_8)
            assertTrue("$dir/strings.xml is NFC normalized", Normalizer.isNormalized(raw, Normalizer.Form.NFC))
            for (m in rawTag.findAll(raw)) {
                val key = m.groupValues[1]
                val body = m.groupValues[2]
                assertFalse("$dir/$key has unescaped apostrophe", bareQuote.containsMatchIn(body))
            }

            val pack = parseStrings(file)
            assertEquals("$dir key set matches values/strings.xml", en.keys, pack.keys)
            assertEquals("$dir app_name", "Foxy", pack["app_name"])
            assertTrue("$dir host_allow_message keeps pay.%1\$s", pack.getValue("host_allow_message").contains("pay.%1\$s"))
            if (code != "en") {
                val notice = pack.getValue("seed_words_always_english")
                assertTrue("$dir seed_words_always_english non-empty", notice.isNotBlank())
                assertNotEquals("$dir seed_words_always_english translated", en["seed_words_always_english"], notice)
            }

            for ((key, enVal) in en) {
                val valText = pack.getValue(key)
                assertFalse("$dir/$key must not start with unescaped @ or ?", valText.startsWith("@") || valText.startsWith("?"))
                val enPh = placeholder.findAll(enVal).map { it.value }.sorted().toList()
                val packPh = placeholder.findAll(valText).map { it.value }.sorted().toList()
                assertEquals("placeholders for $dir/$key", enPh, packPh)

                sampleArgs[key]?.let { args ->
                    val formatted = String.format(Locale.ROOT, unescapeAndroid(valText), *args)
                    if (key == "scan_progress") {
                        assertTrue("$dir/scan_progress contains 42", formatted.contains("42"))
                        assertTrue("$dir/scan_progress contains %", formatted.contains("%"))
                    }
                }
            }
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

    private fun unescapeAndroid(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                i++
                when (val n = s[i]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    else -> sb.append(n)
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }
}
