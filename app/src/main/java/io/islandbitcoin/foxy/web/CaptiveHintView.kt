package io.islandbitcoin.foxy.web

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R

/**
 * One line at the top of the page, in the page's own colours, while the Wi-Fi
 * needs a sign-in ([io.islandbitcoin.foxy.network.CaptiveHint]). The page's own
 * connection banner is the pinned page's and takes no such state, so this is the
 * smallest thing beside it: a line, no button, no new screen. Main thread.
 */
class CaptiveHintView(private val activity: Activity, private val container: ViewGroup) {
    companion object {
        const val WORDS = "This Wi-Fi may need you to sign in. Open your browser."
    }

    private var line: TextView? = null

    val showing: Boolean get() = line != null

    fun show() {
        if (line != null) return
        val density = activity.resources.displayMetrics.density
        val pad = Math.round(10 * density)
        val view = TextView(activity).apply {
            text = FoxyLang.string(activity, R.string.captive_wifi_hint)
            setTextColor(activity.getColor(R.color.ink))
            setBackgroundColor(activity.getColor(R.color.dialog_background))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(pad * 2, pad, pad * 2, pad)
            layoutDirection = FoxyLang.layoutDirection()
            // above the page, below the intro cover's own height
            translationZ = 900f
            isClickable = false
            // under the status bar, as the page is
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(pad * 2, pad + insets.systemWindowInsetTop, pad * 2, pad)
                insets
            }
        }
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        line = view
    }

    fun hide() {
        line?.let { container.removeView(it) }
        line = null
    }
}
