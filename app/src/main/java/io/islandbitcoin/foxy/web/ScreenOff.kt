package io.islandbitcoin.foxy.web

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/**
 * The screen going off, heard on the application's context (FOXY-HIGH-27): PutAway is told at once ([PutAway.screenOff]),
 * where ProcessLifecycleOwner's stop comes 700 ms after the activity's, and a person who woke the phone inside that wait
 * found the wallet as it was left. Registered with PutAway's observer and let go with it (MainActivity); delivered on the
 * main looper, where PutAway lives.
 */
class ScreenOff(private val heard: () -> Unit) {
    private var receiver: BroadcastReceiver? = null
    private var on: Context? = null

    /** What the receiver does with a broadcast: the screen off, and nothing else, is heard. */
    fun take(action: String?) {
        if (action == Intent.ACTION_SCREEN_OFF) heard()
    }

    fun register(context: Context) {
        if (receiver != null) return
        val app = context.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = take(intent.action)
        }
        /* ACTION_SCREEN_OFF is a protected broadcast that only the system sends, and only to receivers registered in code.
         * EXPORTED as AndroidTapBluetooth's: before API 33 ContextCompat's NOT_EXPORTED is a permission only this app holds. */
        ContextCompat.registerReceiver(app, r, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED)
        receiver = r
        on = app
    }

    fun unregister() {
        val r = receiver ?: return
        receiver = null
        val app = on
        on = null
        try {
            app?.unregisterReceiver(r)
        } catch (_: IllegalArgumentException) {
            // already gone with its context
        }
    }
}
