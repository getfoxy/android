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
         * How many of Foxy's activities are resumed now (main thread): none is the background SOMETHING NEW's job runs in
         * (iOS audit L4: only in the background, never while Foxy is merely in front with a system sheet over it).
         */
        @Volatile var resumedActivities = 0
            private set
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
        // (Build 34) SOMETHING NEW: its switch, kept file and job; the job looked at off the main thread (speed)
        io.islandbitcoin.foxy.notify.SomethingNewAndroid.install(this)
        io.islandbitcoin.foxy.notify.SomethingNewAndroid.settleJob()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) { resumedActivities++ }
            override fun onActivityPaused(activity: android.app.Activity) { resumedActivities = maxOf(0, resumedActivities - 1) }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
    }
}
