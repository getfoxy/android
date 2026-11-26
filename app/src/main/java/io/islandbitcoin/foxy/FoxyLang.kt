package io.islandbitcoin.foxy

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.View
import androidx.annotation.StringRes
import io.islandbitcoin.foxy.bridge.CardBridge
import io.islandbitcoin.foxy.bridge.SeedBridge
import io.islandbitcoin.foxy.flashcard.CardGate
import io.islandbitcoin.foxy.flashcard.CardSheetModel
import io.islandbitcoin.foxy.flashcard.NfcCardLink
import io.islandbitcoin.foxy.keychain.SeedVault
import io.islandbitcoin.foxy.web.StoreStopView
import io.islandbitcoin.foxy.webstore.StoreLaunch
import io.islandbitcoin.foxy.webstore.StoreStop
import java.util.Locale

/**
 * Active UI language for native Android screens, dialogs, biometrics, notifications,
 * and card sheets (port of Foxy/FoxyLang.swift for Android).
 *
 * Follows the device's preferred language by default (`"auto"`), or honours an explicit
 * override synced passively from `NativeStore` (`foxy.lang`) through `StoreLangLink`.
 * Translations load from standard Android `res/values-*` resources via
 * `Configuration.setLocales` + `createConfigurationContext` (no AppCompat dependency and
 * no SharedPreferences writes).
 *
 * Pure JVM tests without an installed Android `Context` deterministically resolve `"en"`
 * and fall back to the English string literal so existing unit tests stay unchanged.
 */
object FoxyLang {
    const val AUTO = "auto"
    const val MAX_TAG_LENGTH = 64
    const val SEED_WORDS_ALWAYS_ENGLISH_FALLBACK = "The 12 recovery words are always in English."

    /** All 35 Foxy language codes, matching `core/web/foxy-i18n.js` and `Foxy/FoxyLang.swift`. */
    val SUPPORTED_CODES: List<String> = listOf(
        "en", "es", "pt-BR", "pt-PT", "fr", "it", "de", "nl",
        "ru", "uk", "pl", "cs", "sv", "fi",
        "ha", "yo", "ig", "af", "zu", "xh", "sw",
        "ja", "ko", "zh-Hans", "vi", "th", "km",
        "hi", "id", "ms", "tl", "tr",
        "ar", "fa", "ur",
    )

    val RTL_CODES: Set<String> = setOf("ar", "fa", "ur")

    private val BY_LOWER: Map<String, String> = SUPPORTED_CODES.associateBy { it.lowercase(Locale.ROOT) }
    private val PT_PT_TAGS: List<String> = listOf("pt-pt", "pt-ao", "pt-mz", "pt-cv", "pt-gw", "pt-st", "pt-tl")

    private val lock = Any()
    private var appContext: Context? = null
    private var overrideCode: String? = null
    private var testOsLanguages: List<String>? = null
    private var cachedCode: String? = null
    private var cachedContext: Context? = null

    /** Installs the application context once in [FoxyApplication.onCreate]. */
    fun install(context: Context) {
        synchronized(lock) {
            appContext = context.applicationContext ?: context
            cachedCode = null
            cachedContext = null
        }
    }

    /** Resolves any BCP-47 / Android locale tag to a supported Foxy language code (or `"en"`). */
    fun resolveCode(raw: String?): String {
        if (raw == null || raw.length > MAX_TAG_LENGTH) return "en"
        return resolveNormalized(normalizeTag(raw))
    }

    /**
     * Android `res/values-<qualifier>` suffix for a supported Foxy code (empty for `"en"`).
     * Maps `pt-BR` -> `pt-rBR`, `pt-PT` -> `pt-rPT`, `zh-Hans` -> `b+zh+Hans`, and `id` -> `in`
     * (Android's legacy resource qualifier required by Lint's `LocaleFolder` check).
     */
    fun androidResQualifier(code: String): String = when (val resolved = resolveCode(code)) {
        "en" -> ""
        "pt-BR" -> "pt-rBR"
        "pt-PT" -> "pt-rPT"
        "zh-Hans" -> "b+zh+Hans"
        "id" -> "in"
        else -> resolved
    }

    /** Android resource folder name (`"values"` or `"values-<qualifier>"`) for a supported Foxy code. */
    fun androidResDir(code: String): String = androidResQualifier(code).let { if (it.isEmpty()) "values" else "values-$it" }

    /** Java/Android [Locale] for a supported Foxy code. */
    fun localeFor(code: String = currentCode()): Locale = Locale.forLanguageTag(resolveCode(code))

    /**
     * Updates the in-memory language override from `foxy.lang` (`null`, blank, `"auto"`, or
     * unknown tags restore `"auto"`). Returns `true` if the stored override changed.
     */
    fun setPreferredMode(raw: String?): Boolean {
        val next = parseOverride(raw)
        synchronized(lock) {
            if (overrideCode == next) return false
            overrideCode = next
            cachedCode = null
            cachedContext = null
            return true
        }
    }

    /** Current stored mode: `"auto"` or an explicit supported language code. */
    fun mode(): String = synchronized(lock) { overrideCode ?: AUTO }

    /** Active resolved language code (one of [SUPPORTED_CODES], defaulting to `"en"`). */
    fun currentCode(): String {
        val ov: String?
        val testList: List<String>?
        val ctx: Context?
        synchronized(lock) {
            ov = overrideCode
            testList = testOsLanguages
            ctx = appContext
        }
        if (ov != null) return ov
        val prefs = testList ?: osPreferredLanguages(ctx)
        for (pref in prefs) {
            if (pref.length > MAX_TAG_LENGTH) continue
            val tag = normalizeTag(pref)
            if (tag.isEmpty()) continue
            val resolved = resolveNormalized(tag)
            if (resolved == "en" && !isEnglishTag(tag)) continue
            return resolved
        }
        return "en"
    }

    /** Whether [code] reads right-to-left (`ar`, `fa`, `ur`). */
    fun isRtl(code: String): Boolean = resolveCode(code) in RTL_CODES

    /** Whether the active language reads right-to-left (`ar`, `fa`, `ur`). */
    val isRtl: Boolean get() = isRtl(currentCode())

    /** Android layout direction constant for [code] (`View.LAYOUT_DIRECTION_RTL` or `View.LAYOUT_DIRECTION_LTR`). */
    fun layoutDirection(code: String = currentCode()): Int =
        if (isRtl(code)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR

    /** Returns a configuration-wrapped [Context] pinned to the active Foxy language. */
    fun localizedContext(base: Context): Context {
        val code = currentCode()
        synchronized(lock) {
            if (base === appContext && cachedCode == code && cachedContext != null) {
                return cachedContext!!
            }
        }
        val wrapped = try {
            val locale = localeFor(code)
            val config = Configuration(base.resources.configuration)
            config.setLocales(LocaleList(locale))
            config.setLayoutDirection(locale)
            base.createConfigurationContext(config)
        } catch (_: Throwable) {
            base
        }
        synchronized(lock) {
            if (base === appContext) {
                cachedCode = code
                cachedContext = wrapped
            }
        }
        return wrapped
    }

    /**
     * Looks up a localized string resource using the installed application context, falling back
     * cleanly to [fallback] (formatted with [Locale.ROOT]) in pure JVM tests.
     */
    fun string(@StringRes resId: Int, fallback: String, vararg args: Any): String {
        val ctx = synchronized(lock) { appContext }
        if (ctx != null) {
            try {
                val localized = localizedContext(ctx)
                return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
            } catch (_: Throwable) {
            }
        }
        return if (args.isEmpty()) fallback else String.format(Locale.ROOT, fallback, *args)
    }

    /** Looks up a localized string resource against [context]. */
    fun string(context: Context, @StringRes resId: Int, vararg args: Any): String {
        val localized = localizedContext(context)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    /** Localized notice clarifying that BIP-39 12-word recovery phrases are always English (empty in English). */
    fun seedWordsAreEnglishNotice(context: Context? = null): String {
        if (currentCode() == "en") return ""
        if (context != null) {
            return try {
                string(context, R.string.seed_words_always_english)
            } catch (_: Throwable) {
                SEED_WORDS_ALWAYS_ENGLISH_FALLBACK
            }
        }
        return string(R.string.seed_words_always_english, SEED_WORDS_ALWAYS_ENGLISH_FALLBACK)
    }

    /** Localizes a fixed biometric / screen-lock prompt reason at the [DeviceAuth] boundary. */
    fun localizeAuthReason(reason: String): String = when (normalizeKey(reason)) {
        "Unlock Foxy" -> string(R.string.bio_unlock_foxy, reason)
        "Leave POS mode" -> string(R.string.bio_leave_pos, reason)
        "To open the till" -> string(R.string.bio_open_till, reason)
        "To close the till" -> string(R.string.bio_close_till, reason)
        "To show the cashier codes" -> string(R.string.bio_cashier_codes, reason)
        "To work a till at a new mint" -> string(R.string.bio_till_new_mint, reason)
        "To add a mint" -> string(R.string.bio_add_mint, reason)
        "To add this mint" -> string(R.string.bio_add_this_mint, reason)
        "To use this mint" -> string(R.string.bio_use_this_mint, reason)
        "To keep it at a new mint" -> string(R.string.bio_keep_new_mint, reason)
        "To set a PIN" -> string(R.string.bio_set_pin, reason)
        "To change your PIN" -> string(R.string.bio_change_pin, reason)
        "To see your Ecash IDs" -> string(R.string.bio_ecash_ids, reason)
        SeedVault.OPEN_REASON -> string(R.string.seed_vault_open_reason, reason)
        SeedVault.SHOW_REASON -> string(R.string.seed_vault_show_reason, reason)
        SeedVault.SAVE_REASON -> string(R.string.seed_vault_save_reason, reason)
        SeedVault.GUARD_ON_REASON -> string(R.string.seed_vault_guard_on_reason, reason)
        SeedVault.GUARD_OFF_REASON -> string(R.string.seed_vault_guard_off_reason, reason)
        SeedBridge.REPLACE_REASON -> string(R.string.seed_replace_reason, reason)
        SeedBridge.DELETE_REASON -> string(R.string.seed_delete_reason, reason)
        SeedBridge.MIGRATE_REASON -> string(R.string.seed_migrate_reason, reason)
        "Change a card's PIN" -> string(R.string.card_pin_reason, reason)
        "Give a card to another wallet" -> string(R.string.card_owner_reason, reason)
        "Move a card to another mint" -> string(R.string.card_move_reason, reason)
        "Reset a card" -> string(R.string.card_reset_reason, reason)
        "Give up a card's change" -> string(R.string.card_give_up_reason, reason)
        else -> reason
    }

    /** Localizes a fixed scanner prompt at the [io.islandbitcoin.foxy.scanner.ScannerActivity] boundary. */
    fun localizeScannerPrompt(context: Context, prompt: String): String = when (prompt) {
        "Scan an ecash token" -> string(context, R.string.scan_prompt_token)
        "Scan the mint address" -> string(context, R.string.scan_prompt_mint)
        else -> prompt
    }

    /** Localizes fixed payment notification text at the [io.islandbitcoin.foxy.notify.Notifier] boundary. */
    fun localizeNotification(context: Context, text: String): String = when (text) {
        "Payment sent" -> string(context, R.string.notify_sent)
        "Payment received" -> string(context, R.string.notify_received)
        else -> text
    }

    /** Localizes fixed NFC card sheet lines at the [io.islandbitcoin.foxy.flashcard.CardSheetView] boundary. */
    fun localizeCardSheet(context: Context, text: String): String = when (normalizeKey(text)) {
        CardSheetModel.TITLE -> string(context, R.string.card_sheet_title)
        CardBridge.BEGIN_LINE -> string(context, R.string.card_sheet_begin)
        "Tap behind the phone." -> string(context, R.string.card_sheet_tap_behind)
        CardBridge.AGAIN_LINE -> string(context, R.string.card_sheet_again)
        NfcCardLink.ONE_CARD -> string(context, R.string.card_sheet_one_card)
        CardGate.SCANNING -> string(context, R.string.card_sheet_reading)
        NfcCardLink.PUT_AWAY -> string(context, R.string.card_sheet_put_away)
        "See the screen." -> string(context, R.string.card_sheet_see_screen)
        "Done. See the screen." -> string(context, R.string.card_sheet_done_see_screen)
        "Done" -> string(context, R.string.card_sheet_done)
        "Enter the card's PIN on the screen." -> string(context, R.string.card_sheet_pin_needed)
        "Limit reached. Enter the PIN on the screen." -> string(context, R.string.card_sheet_limit_reached)
        "Wrong PIN. Try again on the screen." -> string(context, R.string.card_sheet_wrong_pin)
        "Tap the card again." -> string(context, R.string.card_sheet_tap_again)
        "Payment did not go through." -> string(context, R.string.card_sheet_payment_failed)
        "Card taken away too soon." -> string(context, R.string.card_sheet_taken_away)
        "That did not work" -> string(context, R.string.card_sheet_failed)
        "Cancelled" -> string(context, R.string.card_sheet_cancelled)
        else -> text
    }

    /** Localizes fixed native store stop-screen copy at the [StoreStopView] boundary. */
    fun localizeStoreText(context: Context, text: String): String = when (text) {
        StoreLaunch.stopWords("twoWallets") -> string(context, R.string.store_stop_two_wallets)
        StoreLaunch.stopWords("seedChanged") -> string(context, R.string.store_stop_seed_changed)
        StoreLaunch.stopWords("seedUnknown") -> string(context, R.string.store_stop_seed_unknown)
        StoreLaunch.stopWords("cannotOpen") -> string(context, R.string.store_stop_cannot_open)
        StoreLaunch.stopWords("oldWords") -> string(context, R.string.store_stop_old_words)
        StoreLaunch.stopWords("newer") -> string(context, R.string.store_stop_newer)
        StoreLaunch.stopWords("damaged") -> string(context, R.string.store_stop_damaged)
        StoreStop.CHECK -> string(context, R.string.store_stop_check)
        StoreStop.START_EMPTY -> string(context, R.string.store_stop_start_empty)
        StoreStop.CHECK_FAILED_LINE -> string(context, R.string.store_stop_check_failed)
        StoreStop.START_EMPTY_READ_FAILED_LINE -> string(context, R.string.store_stop_start_empty_read_failed)
        StoreStop.START_EMPTY_FAILED_LINE -> string(context, R.string.store_stop_start_empty_failed)
        StoreStopView.CONFIRM_TITLE -> string(context, R.string.store_stop_confirm_title)
        StoreStopView.CONFIRM_MESSAGE -> string(context, R.string.store_stop_confirm_message)
        StoreStopView.CONFIRM -> string(context, R.string.store_stop_confirm_yes)
        else -> text
    }

    /** Test seam: forces the OS preferred languages list checked in `"auto"` mode. */
    fun setOsLanguagesForTesting(languages: List<String>?) {
        synchronized(lock) {
            testOsLanguages = languages?.toList()
            cachedCode = null
            cachedContext = null
        }
    }

    /** Test seam: restores clean default state (`"auto"`, no context, no test OS list). */
    fun resetForTesting() {
        synchronized(lock) {
            appContext = null
            overrideCode = null
            testOsLanguages = null
            cachedCode = null
            cachedContext = null
        }
    }

    private fun normalizeTag(raw: String): String =
        raw.trim().replace('_', '-').lowercase(Locale.ROOT)

    private fun resolveNormalized(tag: String): String {
        if (tag.isEmpty()) return "en"
        BY_LOWER[tag]?.let { return it }
        if (PT_PT_TAGS.any { tag == it || tag.startsWith("$it-") }) return "pt-PT"
        if (tag == "pt" || tag.startsWith("pt-")) return "pt-BR"
        if (tag == "zh-hans" || tag.startsWith("zh-hans-") ||
            tag == "zh-cn" || tag.startsWith("zh-cn-") ||
            tag == "zh-sg" || tag.startsWith("zh-sg-") ||
            tag == "zh"
        ) return "zh-Hans"
        if (tag == "fil" || tag.startsWith("fil-")) return "tl"
        if (tag == "in" || tag.startsWith("in-")) return "id"
        if (tag == "per" || tag.startsWith("per-")) return "fa"
        val primary = tag.substringBefore('-')
        BY_LOWER[primary]?.let { return it }
        return "en"
    }

    private fun isEnglishTag(tag: String): Boolean = tag == "en" || tag.startsWith("en-")

    private fun parseOverride(raw: String?): String? {
        if (raw == null || raw.length > MAX_TAG_LENGTH) return null
        val tag = normalizeTag(raw)
        if (tag.isEmpty() || tag == AUTO) return null
        val resolved = resolveNormalized(tag)
        if (resolved == "en" && !isEnglishTag(tag)) return null
        return resolved
    }

    private fun normalizeKey(text: String): String =
        text.replace('\u2018', '\'').replace('\u2019', '\'')

    private fun osPreferredLanguages(ctx: Context?): List<String> {
        if (ctx == null) return emptyList()
        return try {
            val locales = ctx.resources?.configuration?.locales
            if (locales != null && !locales.isEmpty) {
                List(locales.size()) { locales.get(it).toLanguageTag() }
            } else {
                val def = LocaleList.getDefault()
                List(def.size()) { def.get(it).toLanguageTag() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
