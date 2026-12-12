package io.islandbitcoin.foxy

import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.RunListener

/**
 * What every instrumented run needs of the phone so that nothing but the test drives the activity. Set as the
 * runner's `listener` (app/build.gradle.kts), so it is on for the whole suite and for a single class run from the
 * command line or the IDE. Nothing of the app is changed.
 *
 * 1. Every page MainActivity loads is held still: each CSS animation and transition goes at once to its end, a
 *    single time. An endless animation draws a frame on every vsync, and the WebView draws through the activity's
 *    view tree, so the main thread is never idle while one is on screen; everything of androidx.test that waits for
 *    idle (`ActivityScenario.onActivity`, `moveToState`, `close`, `Instrumentation.waitForIdleSync`) then waits for
 *    good. The snow on home with a wallet on file did it (both the Build 31 page and Build 34's), as can the home
 *    price area's circuit loop while Foxy connects, the first-run warning's grain and the Bluetooth screen's rings.
 *    `Page.eval` posts to the main thread for the same reason; this covers the tests' own ActivityScenario calls. The
 *    sheet is the tests' own document-start script, added to MainActivity's WebView as the activity is created, before
 *    the page (or the store's check page) is loaded. The page writes its document over after it starts (the sheet and
 *    the document's listeners go with it), so the script puts the sheet back on a timer of the page's window, which
 *    outlives that, and adds nothing while it is there.
 *
 * 2. POST_NOTIFICATIONS is granted before the first test (API 33+). The first home screen asks SOMETHING NEW's one
 *    question by itself (`somethingNew` "first"), and the system's dialog over the page pauses the activity under
 *    whichever test first reaches home with a wallet: `Page.eval` then finds no resumed activity, and the test fails
 *    far from the cause. Granted, "first" answers "skip" and asks nothing, as on a phone that allowed it already.
 */
class InstrumentedRun : RunListener() {
    private val callback = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.CREATED && activity is MainActivity) holdStill(activity)
    }

    override fun testRunStarted(description: Description?) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
    }

    override fun testRunFinished(result: Result?) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback)
        }
    }

    @SuppressLint("RequiresFeature") // checked just before
    private fun holdStill(activity: MainActivity) {
        val view = activity.host?.webView
        if (view == null || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Log.w(TAG, "no WebView to hold still on this MainActivity: its animations run")
            return
        }
        WebViewCompat.addDocumentStartJavaScript(view, STILL_SCRIPT, setOf("*"))
        Log.i(TAG, "this MainActivity's pages are held still")
    }

    companion object {
        private const val TAG = "InstrumentedRun"
        const val STILL_ID = "foxy-test-still"

        /** No delay, no duration, once: each animation is at its end state at once and says so (animationend). */
        const val STILL_CSS = "*,*::before,*::after{animation-delay:0s!important;animation-duration:0s!important;" +
            "animation-iteration-count:1!important;transition-delay:0s!important;transition-duration:0s!important}"

        const val STILL_SCRIPT = "(function () {" +
            " function add() { if (document.getElementById('$STILL_ID') || !document.documentElement) return;" +
            " var s = document.createElement('style'); s.id = '$STILL_ID'; s.textContent = '$STILL_CSS';" +
            " (document.head || document.documentElement).appendChild(s); }" +
            " add(); document.addEventListener('DOMContentLoaded', add); setInterval(add, 250);" +
            "})();"
    }
}
