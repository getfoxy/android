package io.islandbitcoin.foxy.debug

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import io.islandbitcoin.foxy.BuildConfig
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.network.NetworkKind

/**
 * REPORT A PROBLEM's facts about the phone (iOS FoxyBridge+Problem.swift `info` and `helpFacts`), Android's own honest
 * equivalents of iOS's fields and nothing iOS would not send: no name, no carrier, no network name, no address, no
 * identifier, and no free storage (iOS leaves it out; so does this).
 *
 *   - `build`: this build's number (versionCode); `ios`: Android's major version, in the field the page and the collector
 *     name `ios`; `phone`: "simulator" on the emulator, as iOS says of its simulator, else the model (Build.MODEL, shared by
 *     every phone of it) where it is of the collector's shape. The page sends a model that is not an iPhone's as "other".
 *   - `screenW`, `screenH` (dp, as iOS's points), `scale` (the density), `zoomed` (Display size changed from the phone's
 *     own, as Display Zoom), `textSize` (the font scale, two places: Android has no iOS size names);
 *   - `memMB` (memory free), `battery` (%), `lowPower` (Battery Saver), `heat` (the thermal status in iOS's four words);
 *   - `net` (NetworkKind's word, as Route.network), `gen` on cellular ("unknown": reading the generation needs a phone
 *     permission Foxy does not ask for), `lowData` (Data Saver restricting Foxy, as Low Data Mode);
 *   - `beta`: the beta steps held, none (beta reports are not built on Android: keeper's D5).
 */
object ProblemFacts {
    /** 1 to 6 digits, else "other" (BetaSchema.buildField). */
    fun buildField(s: String): String = if (s.length in 1..6 && s.all { it in '0'..'9' }) s else "other"

    /** 1 or 2 digits, else "other" (BetaSchema.iosField): the major version alone. */
    fun osField(release: String): String {
        val major = release.substringBefore('.')
        return if (major.length in 1..2 && major.all { it in '0'..'9' }) major else "other"
    }

    /** The emulator's "simulator", or the model where it is of the collector's shape (`^[A-Za-z0-9,.-]{1,24}$`), else "other". */
    fun phoneField(model: String, emulator: Boolean): String {
        if (emulator) return "simulator"
        return if (Regex("^[A-Za-z0-9,.-]{1,24}$").matches(model)) model else "other"
    }

    /** Android's thermal status in iOS's words (BetaReports.heatWord). */
    fun heatWord(status: Int): String = when {
        status <= 0 -> "nominal"
        status == 1 -> "fair"
        status <= 3 -> "serious"
        else -> "critical"
    }

    /** `info`'s three fields. */
    fun info(): Map<String, String> = mapOf(
        "build" to buildField(BuildConfig.VERSION_CODE.toString()),
        "ios" to osField(Build.VERSION.RELEASE ?: ""),
        "phone" to phoneField(Build.MODEL ?: "", emulator()),
    )

    private fun emulator(): Boolean =
        Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || (Build.PRODUCT ?: "").startsWith("sdk_") ||
            (Build.FINGERPRINT ?: "").startsWith("generic")

    /** The facts as one JSON object, keys sorted (iOS `.sortedKeys`). */
    fun json(facts: Map<String, Any?>): String = Json.writeWire(facts.filterValues { it != null })

    /** The phone's facts now. Any thread; nothing is kept. */
    fun read(context: Context): String {
        val app = context.applicationContext
        val metrics: DisplayMetrics = app.resources.displayMetrics
        val density = metrics.density.toDouble()
        val facts = LinkedHashMap<String, Any?>()
        facts.putAll(info())
        facts["screenW"] = Math.round(metrics.widthPixels / density).toInt()
        facts["screenH"] = Math.round(metrics.heightPixels / density).toInt()
        facts["scale"] = Math.round(density * 100) / 100.0
        facts["zoomed"] = metrics.densityDpi != DisplayMetrics.DENSITY_DEVICE_STABLE
        facts["textSize"] = String.format(java.util.Locale.ROOT, "%.2f", app.resources.configuration.fontScale)
        val power = app.getSystemService(PowerManager::class.java)
        facts["lowPower"] = power?.isPowerSaveMode ?: false
        facts["heat"] = heatWord(if (power != null && Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0)
        val net = NetworkKind.network
        facts["net"] = net
        if (net == "cellular") facts["gen"] = "unknown"
        val cm = app.getSystemService(ConnectivityManager::class.java)
        facts["lowData"] = cm?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        facts["beta"] = emptyList<Any>()
        app.getSystemService(ActivityManager::class.java)?.let { am ->
            val mem = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mem)
            facts["memMB"] = (mem.availMem / 1_048_576).toInt()
        }
        val level = app.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level != null && level in 0..100) facts["battery"] = level
        return json(facts)
    }
}
