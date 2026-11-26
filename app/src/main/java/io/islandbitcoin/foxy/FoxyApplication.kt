package io.islandbitcoin.foxy

import android.app.Application
import android.os.Build
import io.islandbitcoin.foxy.debug.DebugConsole
import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.notify.Notifier
import io.islandbitcoin.foxy.webstore.StoreLangLink

/** Starts the field log, then the services the activity hands the page. */
class FoxyApplication : Application() {
    companion object {
        /** The WebView's own folder in the app's data folder (Chromium's `app_webview`). */
        const val WEBVIEW_DIR = "app_webview"
    }

    lateinit var services: FoxyServices
        private set

    override fun onCreate() {
        super.onCreate()
        FoxyLang.install(this)
        StoreLangLink.attach { raw ->
            if (FoxyLang.setPreferredMode(raw)) {
                runCatching { Notifier.createChannel(FoxyLang.localizedContext(this)) }
            }
        }
        DebugConsole.install()
        // the field log's phrase check reads the bundled wordlist, only if it is the pinned one
        val noWords = FieldLog.useWords(
            try {
                assets.open(io.islandbitcoin.foxy.keychain.BIP39.ASSET).use { io.islandbitcoin.foxy.keychain.BIP39.wordlist(it.readBytes()) }
            } catch (e: Exception) {
                null
            },
        )
        FieldLog.begin(
            noBackupFilesDir,
            FieldLog.banner(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, Build.VERSION.RELEASE),
            testing = BuildConfig.DEBUG,
        )
        // never off in silence (review 2026-11-24, L1)
        noWords?.let { io.islandbitcoin.foxy.debug.Log.line(it) }
        services = FoxyServices(this)
        // FOXY-HIGH-24: before any WebView is made, whose start could leave storage files that read as an old install's
        services.migrationWindow.noteLaunch(java.io.File(dataDir, WEBVIEW_DIR))
        // the one notification channel, made with the process (P3)
        Notifier.createChannel(FoxyLang.localizedContext(this))
    }
}
