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

        /**
         * Foxy's activities started now (main thread): none started is the background SOMETHING NEW's job runs in
         * (notify/Foreground; iOS audit L4, review of P4 M1: a paused activity, under a dialog or a sheet, is still on screen).
         */
        val foreground = io.islandbitcoin.foxy.notify.Foreground()
    }

    lateinit var services: FoxyServices
        private set

    /** The bundled wordlist, read once off the main thread (PERF-APP-15); FoxyServices answers from it. */
    lateinit var words: io.islandbitcoin.foxy.keychain.BundledWords
        private set

    /** Whether [words] was begun (a test's application may never have). */
    val wordsBegun: Boolean get() = this::words.isInitialized

    override fun onCreate() {
        super.onCreate()
        FoxyLang.install(this)
        StoreLangLink.attach { raw ->
            if (FoxyLang.setPreferredMode(raw)) {
                runCatching { Notifier.createChannel(FoxyLang.localizedContext(this)) }
            }
        }
        DebugConsole.install()
        /* The field log's phrase check reads the bundled wordlist, only if it is the pinned one: read off the main thread
         * (PERF-APP-15), the seed's actions answered from the same read, and lines written before it is here wait for it
         * on the log's own thread (FieldLog.expectWords), never kept without the check. */
        words = io.islandbitcoin.foxy.keychain.BundledWords(assets)
        FieldLog.expectWords()
        words.start()
        Thread({
            // whatever happens to the read, the log is told (no list): nothing waits on it for ever
            val noWords = FieldLog.useWords(try { words.get() } catch (_: Throwable) { null })
            // never off in silence (review 2026-11-24, L1)
            noWords?.let { io.islandbitcoin.foxy.debug.Log.line(it) }
        }, "foxy-words-log").apply { isDaemon = true }.start()
        FieldLog.begin(
            noBackupFilesDir,
            FieldLog.banner(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, Build.VERSION.RELEASE),
            testing = BuildConfig.DEBUG,
        )
        services = FoxyServices(this)
        // FOXY-HIGH-24: before any WebView is made, whose start could leave storage files that read as an old install's
        services.migrationWindow.noteLaunch(java.io.File(dataDir, WEBVIEW_DIR))
        // the one notification channel, made with the process (P3)
        Notifier.createChannel(FoxyLang.localizedContext(this))
        // (Build 35, keeper D5 override) Diagnostics: on after notice, Tor only, platform "android"
        io.islandbitcoin.foxy.debug.DiagnosticsApp.install(this)
        // (Build 34) SOMETHING NEW: its switch, kept file and job; the job looked at off the main thread (speed)
        io.islandbitcoin.foxy.notify.SomethingNewAndroid.install(this)
        // (outside audit #3 AND-H4) the seed's tag as known without a prompt: the look sends only what was kept under it
        io.islandbitcoin.foxy.notify.SomethingNew.seedTag = { services.seedTag.current() }
        io.islandbitcoin.foxy.notify.SomethingNewAndroid.settleJob()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {
                val wasBackground = foreground.started == 0
                foreground.activityStarted()
                if (wasBackground) io.islandbitcoin.foxy.debug.DiagnosticsApp.onForeground()
                // (outside audit #3 AND-H6; iOS 33c8587e) a SOMETHING NEW run under way gives the route back to the page now
                io.islandbitcoin.foxy.notify.SomethingNewWake.cameToFrontDuringRun()
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                foreground.activityStopped()
                if (foreground.started == 0) io.islandbitcoin.foxy.debug.DiagnosticsApp.onBackground()
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
    }
}
