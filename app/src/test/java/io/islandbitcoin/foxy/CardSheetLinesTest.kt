package io.islandbitcoin.foxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.text.Normalizer
import javax.xml.parsers.DocumentBuilderFactory

/**
 * iOS build 4's native lines (3a68270b, b4/i18n-complete) on Android: the card sheet's tap steps the page sends ("Keep
 * holding.", "Asking the mint", …) and its joined line "Hold to pay {0}" are Android's own lines too, each in the 35 packs
 * as iOS has it; and the lines iOS reworded that Android shows (the sheet's, the scanner's mint prompt, two biometric
 * reasons) read as iOS's now. fixtures/ios-native-lines-ab06cacd.json is iOS's Localizable.strings at ab06cacd (3a68270b
 * with i18n batch 5's corrections to the tap lines in 12 packs), by Android resource name ({0} written %1$s, NFC); English
 * keeps Android's own wording where it had the line already.
 */
@Suppress("UNCHECKED_CAST")
class CardSheetLinesTest {
    private val res = File(System.getProperty("foxy.res") ?: "src/main/res")
    private val ios = TestSupport.fixture("ios-native-lines-ab06cacd.json") as Map<String, Map<String, String>>

    @Test
    fun thePagesTapStepsAreLinesOfTheSheet() {
        val steps = mapOf(
            "Asking the mint" to R.string.card_sheet_asking_mint,
            "Keep holding." to R.string.card_sheet_keep_holding,
            "Putting change back on the card" to R.string.card_sheet_putting_change,
            "Hold for the rest." to R.string.card_sheet_hold_rest,
            "Hold to finish paying" to R.string.card_sheet_hold_finish,
            "Tap to put back signatures." to R.string.card_sheet_put_back_signatures,
            "The card was not tapped." to R.string.card_sheet_not_tapped,
            "Nothing was changed on the card." to R.string.card_sheet_nothing_changed,
            // iOS writes the apostrophe curly now; either reads as the line
            "Enter the card’s PIN on the screen." to R.string.card_sheet_pin_needed,
            "Enter the card's PIN on the screen." to R.string.card_sheet_pin_needed,
        )
        for ((line, id) in steps) assertEquals(line, id to emptyList<String>(), FoxyLang.cardSheetLine(line))
        assertNull("a line Foxy has no translation of is shown as it is", FoxyLang.cardSheetLine("Keep the card there"))
    }

    @Test
    fun holdToPayCarriesItsAmountIsolatedInARightToLeftLanguage() {
        assertEquals(R.string.card_sheet_hold_to_pay to listOf("$ 5.00"), FoxyLang.cardSheetLine("Hold to pay $ 5.00"))
        assertEquals(R.string.card_sheet_hold_to_pay to listOf("5,000 sats"), FoxyLang.cardSheetLine("Hold to pay 5,000 sats"))
        assertNull("no amount, no line", FoxyLang.cardSheetLine("Hold to pay "))
        assertNull(FoxyLang.cardSheetLine("Hold to pay"))
        assertEquals(listOf("Hold to pay ", ""), FoxyLang.templatePieces("Hold to pay {0}"))
        assertEquals(listOf("Up to ", " leaves ", "."), FoxyLang.templatePieces("Up to {0} leaves {1}."))
        assertEquals(listOf("$ 1", "Swap"), FoxyLang.capture("Up to $ 1 leaves Swap.", FoxyLang.templatePieces("Up to {0} leaves {1}.")))
        assertNull(FoxyLang.capture("Up to  leaves Swap.", FoxyLang.templatePieces("Up to {0} leaves {1}.")))
        assertEquals(listOf("⁨$ 5.00⁩"), FoxyLang.isolated(listOf("$ 5.00"), rtl = true))
        assertEquals(listOf("$ 5.00"), FoxyLang.isolated(listOf("$ 5.00"), rtl = false))
    }

    @Test
    fun everyPackHasIOSsWordsForThem() {
        assertEquals(21, ios.size)
        var checked = 0
        for (code in FoxyLang.SUPPORTED_CODES) {
            val pack = parse(File(res, FoxyLang.androidResDir(code) + "/strings.xml"))
            for ((name, byLang) in ios) {
                val want = byLang.getValue(code)
                // English keeps Android's own wording for a line it had (the apostrophe straight)
                if (code == "en" && name in ANDROID_ENGLISH) continue
                assertEquals("$code/$name", Normalizer.normalize(want, Normalizer.Form.NFC), unescape(pack.getValue(name)))
                checked++
            }
        }
        assertTrue(checked > 700)
    }

    /**
     * iOS 76377ef8's hold-through lines (the card held after SIGN while the mint swaps, then the change written in the
     * same session): six joined lines, longest template first as iOS reads them, each in the 35 packs as iOS has it
     * (fixtures/ios-native-lines-76377ef8.json, from iOS's Localizable.strings at 76377ef8).
     */
    @Test
    fun theHoldThroughLinesCarryTheirValuesLongestTemplateFirst() {
        assertEquals(R.string.card_sheet_paying to listOf("$10.00"), FoxyLang.cardSheetLine("Paying $10.00"))
        assertEquals(R.string.card_sheet_paying_over_limit to listOf("$10.00"), FoxyLang.cardSheetLine("Paying $10.00. Over per tap limit"))
        assertEquals(R.string.card_sheet_paying_over_limit_times to listOf("$10.00", "3"),
            FoxyLang.cardSheetLine("Paying $10.00. Over per tap limit \u00d73"))
        assertEquals(R.string.card_sheet_hold_add_change to listOf("$0.53"), FoxyLang.cardSheetLine("Hold to add $0.53 change"))
        assertEquals(R.string.card_sheet_keep_holding_adding to listOf("$0.53"), FoxyLang.cardSheetLine("Keep holding. Adding $0.53 change."))
        assertEquals(R.string.card_sheet_adding_change to listOf("$0.53", "2", "5"), FoxyLang.cardSheetLine("Adding $0.53 change: 2 of 5"))
        assertEquals(R.string.card_sheet_hold_to_pay to listOf("5,000 sats"), FoxyLang.cardSheetLine("Hold to pay 5,000 sats"))
        assertEquals("still a line of its own", R.string.card_sheet_keep_holding to emptyList<String>(), FoxyLang.cardSheetLine("Keep holding."))
        assertNull("no amount, no line", FoxyLang.cardSheetLine("Paying "))
        // the order iOS tries them in: the most words between the values first
        val order = FoxyLang.CARD_SHEET_PATTERNS.map { it.first }
        assertTrue(order.indexOf("Paying {0}. Over per tap limit ×{1}") < order.indexOf("Paying {0}. Over per tap limit"))
        assertTrue(order.indexOf("Paying {0}. Over per tap limit") < order.indexOf("Paying {0}"))
        assertEquals(7, order.size)
    }

    @Test
    fun everyPackHasIOSsWordsForTheHoldThroughLines() {
        val lines = TestSupport.fixture("ios-native-lines-76377ef8.json") as Map<String, Map<String, String>>
        assertEquals(6, lines.size)
        var checked = 0
        for (code in FoxyLang.SUPPORTED_CODES) {
            val pack = parse(File(res, FoxyLang.androidResDir(code) + "/strings.xml"))
            for ((name, byLang) in lines) {
                val want = Normalizer.normalize(byLang.getValue(code), Normalizer.Form.NFC)
                assertEquals("$code/$name", want, unescape(pack.getValue(name)))
                // the values as Android's: {0} is %1$s, {1} %2$s, {2} %3$s, each kept
                val template = byLang.getValue("ios")
                for (k in 0..2) assertEquals("$code/$name {$k}", template.contains("{$k}"), want.contains("%${k + 1}\$s"))
                checked++
            }
        }
        assertEquals(35 * 6, checked)
    }

    private val ANDROID_ENGLISH = setOf(
        "card_sheet_done_see_screen", "card_sheet_pin_needed", "card_sheet_limit_reached", "card_sheet_payment_failed",
        "card_sheet_tap_behind", "card_sheet_tap_again", "card_sheet_wrong_pin", "card_sheet_reading", "card_sheet_see_screen",
        "scan_prompt_mint", "bio_set_pin", "bio_unlock_foxy",
    )

    private fun parse(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { (nodes.item(it) as Element).let { e -> e.getAttribute("name") to e.textContent } }
    }

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                i++
                sb.append(if (s[i] == 'n') '\n' else s[i])
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }
}
