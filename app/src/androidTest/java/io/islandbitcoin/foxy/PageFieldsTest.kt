package io.islandbitcoin.foxy

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Outside audit #3, M9: the page's WebView keeps autofill and content capture out of everything in it, and its own text fields
 * still take the keyboard's text (the input connection, commitText) as before.
 */
@RunWith(AndroidJUnit4::class)
class PageFieldsTest {
    private fun <T> onMain(block: (MainActivity) -> T): T? {
        val out = AtomicReference<T?>(null)
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull()
                if (a != null) out.set(block(a))
            } finally {
                done.countDown()
            }
        }
        done.await(10, TimeUnit.SECONDS)
        return out.get()
    }

    @Test
    fun noAutofillNoContentCaptureAndThePagesFieldsStillTakeTheKeyboard() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            assertTrue("the page boots", Page.until(s, Page.STARTED, 90_000))
            val flags = onMain { a ->
                val v = a.host!!.webView!!
                v.importantForAutofill to (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) v.importantForContentCapture else -1)
            }!!
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, flags.first)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                assertEquals(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS, flags.second)
            }

            // a field of the page's own, focused: the keyboard's input connection is there and what it commits reaches it
            Page.eval(s, "(function () { var i = document.createElement('input'); i.id = '__foxyFieldTest'; i.type = 'text';" +
                " i.style.position = 'fixed'; i.style.top = '10px'; i.style.left = '10px'; document.body.appendChild(i); return 1; })()")
            onMain { a -> a.host!!.webView!!.requestFocus() }
            assertTrue("the field takes the focus", Page.until(s, "(function () { var i = document.getElementById('__foxyFieldTest');" +
                " if (i && document.activeElement !== i) i.focus(); return document.activeElement === i; })()", 10_000))
            var committed = false
            val end = System.currentTimeMillis() + 10_000
            while (!committed && System.currentTimeMillis() < end) {
                committed = onMain { a ->
                    val c = a.host!!.webView!!.onCreateInputConnection(EditorInfo())
                    c != null && c.commitText("42 sats", 1)
                } == true
                if (!committed) Thread.sleep(250)
            }
            assertTrue("the keyboard's input connection took the text", committed)
            assertTrue("the page's field holds what the keyboard typed",
                Page.until(s, "document.getElementById('__foxyFieldTest').value === '42 sats'", 10_000))
            Page.eval(s, "document.getElementById('__foxyFieldTest').remove(); 1")
        }
    }
}
