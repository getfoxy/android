package io.islandbitcoin.foxy.web

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R
import io.islandbitcoin.foxy.webstore.StoreStop

/**
 * The native store's stop screen instead of the page (FoxyWebView.swift
 * `showFatal`): its words, its one button, and under the button one line of
 * what the button could not do. START EMPTY is put behind the system's own
 * confirmation first. What each button does is StoreStop's.
 */
class StoreStopView(private val activity: Activity, private val container: ViewGroup) {

    companion object {
        const val CONFIRM_TITLE = "Start with an empty wallet?"
        const val CONFIRM_MESSAGE = "The store that could not be used stays on this phone, set aside. Foxy then opens as on a new phone, and you restore your money with your words."
        const val CONFIRM = "Start empty"
    }

    private var shown: FrameLayout? = null
    private var column: LinearLayout? = null
    private var lineView: TextView? = null
    /** START EMPTY's question, kept so [hide] takes it down with the screen (audit 2026-11-23). */
    private var confirm: AlertDialog? = null

    @SuppressLint("DiscouragedApi")
    fun show(words: String, button: String?, tapped: () -> Unit) {
        hide()
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = Math.round(v * density)
        val ink = activity.getColor(R.color.ink)
        val frame = FrameLayout(activity).apply {
            layoutDirection = FoxyLang.layoutDirection()
            setBackgroundColor(activity.getColor(R.color.page))
            isClickable = true
        }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), 0, dp(28), 0)
        }
        col.addView(TextView(activity).apply {
            text = FoxyLang.localizeStoreText(activity, words)
            setTextColor(ink)
            textSize = 15f
            gravity = Gravity.CENTER
        })
        if (button != null) {
            col.addView(Button(activity).apply {
                text = FoxyLang.localizeStoreText(activity, button)
                isAllCaps = false
                setTextColor(ink)
                background = GradientDrawable().apply {
                    setStroke(dp(1), ink)
                    cornerRadius = dp(8).toFloat()
                }
                setPadding(dp(22), dp(10), dp(22), dp(10))
                setOnClickListener {
                    if (button != StoreStop.START_EMPTY) return@setOnClickListener tapped()
                    confirm?.dismiss()
                    val cancelLabel = FoxyLang.string(activity, R.string.common_cancel)
                    val confirmLabel = FoxyLang.localizeStoreText(activity, CONFIRM)
                    val dialog = AlertDialog.Builder(activity)
                        .setTitle(FoxyLang.localizeStoreText(activity, CONFIRM_TITLE))
                        .setMessage(FoxyLang.localizeStoreText(activity, CONFIRM_MESSAGE))
                        .setNegativeButton(cancelLabel, null)
                        .setPositiveButton(confirmLabel) { _, _ -> tapped() }
                        .create()
                    // as PromptQueue's: as secure as the activity's window (S19), and no touch through another app's window
                    dialog.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                    dialog.window?.decorView?.filterTouchesWhenObscured = true
                    dialog.window?.decorView?.layoutDirection = FoxyLang.layoutDirection()
                    dialog.setOnDismissListener { if (confirm === dialog) confirm = null }
                    confirm = dialog
                    dialog.show()
                    val locale = FoxyLang.localeFor()
                    val yes = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                    val no = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
                    yes?.let {
                        it.isAllCaps = false
                        it.text = confirmLabel.uppercase(locale)
                        it.filterTouchesWhenObscured = true
                    }
                    no?.let {
                        it.isAllCaps = false
                        it.text = cancelLabel.uppercase(locale)
                        it.filterTouchesWhenObscured = true
                    }
                    if (FoxyLang.isRtl) {
                        val titleId = activity.resources.getIdentifier("alertTitle", "id", "android")
                        if (titleId != 0) (dialog.findViewById<View>(titleId) as? TextView)?.letterSpacing = 0f
                        yes?.letterSpacing = 0f
                        no?.letterSpacing = 0f
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(28) })
        }
        frame.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        container.addView(frame, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shown = frame
        column = col
    }

    /** One more line under the button; a second one takes the first one's place. */
    fun line(text: String) {
        val col = column ?: return
        val localized = FoxyLang.localizeStoreText(activity, text)
        lineView?.let { it.text = localized; return }
        val density = activity.resources.displayMetrics.density
        lineView = TextView(activity).apply {
            this.text = localized
            setTextColor(activity.getColor(R.color.ink))
            textSize = 13f
            gravity = Gravity.CENTER
        }.also {
            col.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Math.round(18 * density) })
        }
    }

    fun hide() {
        confirm?.let { if (it.isShowing) it.dismiss() }
        confirm = null
        shown?.let { container.removeView(it) }
        shown = null
        column = null
        lineView = null
    }
}
