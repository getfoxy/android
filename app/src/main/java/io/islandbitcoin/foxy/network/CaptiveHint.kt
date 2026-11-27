package io.islandbitcoin.foxy.network

import android.net.NetworkCapabilities
import io.islandbitcoin.foxy.debug.Log

/**
 * Whether Android itself says the Wi-Fi the phone is on needs a sign-in (a
 * captive portal: a hotel, an airport). Tor cannot connect until the person
 * has signed in, so the page of Foxy shows a short hint meanwhile
 * (the keeper, 2026-11-26). Nothing is sent anywhere: this reads only the
 * network status the system already holds for the default network.
 *
 * Captive means the system flags the network CAPTIVE_PORTAL, it is Wi-Fi, and
 * it is not validated. A validated network, a different network, or no network
 * is not captive, and the hint goes at once.
 */
object CaptiveHint {
    /** The rule, apart from Android. */
    fun of(wifi: Boolean, captivePortal: Boolean, validated: Boolean): Boolean = wifi && captivePortal && !validated

    fun of(caps: NetworkCapabilities?): Boolean {
        if (caps == null) return false
        return of(
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
    }

    /**
     * The flag went [on]/off. When it goes off with a network still there, the person has signed in (Android marked it
     * validated): Tor was trying behind the portal and may have given up, and Wi-Fi to Wi-Fi is no network change, so Tor
     * is asked to try again. Off because the network went is the network monitor's own business.
     */
    fun retryAfter(on: Boolean, hasNetwork: Boolean): Boolean = !on && hasNetwork

    @Volatile private var up = false
    private var networkId: Long? = null

    /** Told when the hint should show (true) or go (false), only on a change. */
    @Volatile var onChange: ((Boolean) -> Unit)? = null

    /** Whether the hint is showing now. */
    val captive: Boolean get() = up

    /** The default network [id] reported its capabilities: a different network clears the hint before its own answer is taken. */
    @Synchronized
    fun seen(id: Long, captive: Boolean) {
        if (networkId != null && networkId != id) set(false)
        networkId = id
        set(captive)
    }

    /** The default network was lost, or there is none. */
    @Synchronized
    fun gone() {
        networkId = null
        set(false)
    }

    private fun set(now: Boolean) {
        if (up == now) return
        up = now
        Log.line("[foxy] network: captive portal ${if (now) "reported" else "cleared"}")
        onChange?.invoke(now)
    }
}
