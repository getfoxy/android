package io.islandbitcoin.foxy.debug

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import io.islandbitcoin.foxy.bridge.Json
import io.islandbitcoin.foxy.network.NetworkKind

/**
 * REPORT A PROBLEM's facts about the phone (iOS FoxyBridge+Problem.swift `info` and `helpFacts`), Android's own honest
 * equivalents of iOS's fields and nothing iOS would not send: no name, no carrier, no network name, no address, no
 * identifier, and no free storage (iOS leaves it out; so does this).
 *
 *   - `build`, `ios`, `phone`: "other", all three (review M2 of p3). The page and the collector know only iOS's shapes
 *     (`build` 1 to 6 digits, `ios` 1 or 2 digits, `phone` an iPhone's model or "simulator", else "other"), and Android's
 *     build number, version or model in them would be read as an iPhone's. Until a platform field exists, nothing.
 *   - `screenW`, `screenH` (dp, as iOS's points), `scale` (the density), `zoomed` (Display size changed from the phone's
 *     own, as Display Zoom), `textSize` (the font scale, two places: Android has no iOS size names);
 *   - `memMB` (memory free), `battery` (%), `lowPower` (Battery Saver), `heat` (the thermal status in iOS's four words);
 *   - `net` (NetworkKind's word, as Route.network), `gen` on cellular ("unknown": reading the generation needs a phone
 *     permission Foxy does not ask for), `lowData` (Data Saver restricting Foxy, as Low Data Mode);
 *   - `beta`: the beta steps held, none (beta reports are not built on Android: keeper's D5).
 */
object ProblemFacts {
    /** Android's thermal status in iOS's words (BetaReports.heatWord). */
    fun heatWord(status: Int): String = when {
        status <= 0 -> "nominal"
        status == 1 -> "fair"
        status <= 3 -> "serious"
        else -> "critical"
    }

    /** `info`'s three fields: "other", each (see above). */
    fun info(): Map<String, String> = mapOf("build" to "other", "ios" to "other", "phone" to "other")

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
        facts["beta"] = DiagnosticsApp.shared?.recent(200) ?: emptyList<Any>()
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
