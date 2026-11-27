package io.islandbitcoin.foxy.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import io.islandbitcoin.foxy.debug.Log
import io.islandbitcoin.foxy.tor.TorReturn
import java.util.concurrent.atomic.AtomicReference

/**
 * What kind of network the phone is on (Foxy/Network/NetworkKind.swift and
 * Route.swift's path monitor): wifi, cellular, wired, other, none, or unknown
 * before the first answer.
 *
 * "none" is the answer everything turns on: with it Tor is taken off the
 * network and the transport ladder learns nothing. So a network that is not one
 * must not be called one: a VPN whose tunnel is up with no network under it is
 * none. On Android a VPN's NetworkCapabilities carry TRANSPORT_VPN, and its
 * underlying transports when it has any (TRANSPORT_WIFI beside it); a VPN with
 * nothing else is the tunnel alone.
 */
object NetworkKind {
    /**
     * The rule, apart from Android: the default network's transports. `captive`: Android found a captive portal on it
     * (hotel or airport Wi-Fi before its sign-in page is done), which is no network either (REL-CONN-08): every
     * connection Tor made through it reached the portal, each counted against a guard, and the ladder walked obfs4 and
     * Snowflake for minutes against a sign-in page. A positive captive-portal flag, not a missing VALIDATED: a phone
     * that does not check (GrapheneOS, a private DNS) never validates and is still online.
     */
    fun of(hasNetwork: Boolean, validatedOrInternet: Boolean, wifi: Boolean, cellular: Boolean, wired: Boolean, vpn: Boolean, other: Boolean, captive: Boolean = false): String {
        if (!hasNetwork || !validatedOrInternet || captive) return "none"
        if (wifi) return "wifi"
        if (cellular) return "cellular"
        if (wired) return "wired"
        // a tunnel and nothing under it: there is no network
        if (vpn && !other) return "none"
        return "other"
    }

    // TRANSPORT_USB is API 31; on an older phone the constant is a transport it never reports
    @SuppressLint("InlinedApi")
    fun of(caps: NetworkCapabilities?): String {
        if (caps == null) return "none"
        return of(
            hasNetwork = true,
            validatedOrInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            wired = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            other = caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_USB) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_LOWPAN),
            captive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        )
    }

    /**
     * Which network this is, beyond its kind: Android's network (its handle, a new one for every network joined and
     * for a VPN put on top) and whether a VPN is up. Another Wi-Fi, a VPN on or off, is a move between networks with
     * the kind unchanged (REL-CONN-08). Kept in memory only, never logged.
     */
    fun fingerprint(kind: String, network: String, vpn: Boolean): String = "$kind|$network|$vpn"

    private val kind = AtomicReference("unknown")
    private val print = AtomicReference("")
    /** The last network there was, and when the phone last went to none, for a move through a short gap (review L5). */
    @Volatile private var lastKind = ""
    @Volatile private var lastPrint = ""
    @Volatile private var noneAtMs = Long.MIN_VALUE / 2
    @Volatile private var vpnUp = false
    @Volatile private var vpnSaid = false

    /** Told on a change of kind, with whether there is a network now; and when only a VPN came or went, so the page hears it. */
    @Volatile var onChange: ((String) -> Unit)? = null

    /** Told when the phone moved from one network to another, with one on both sides ([TorReturn.isHandoff]). */
    @Volatile var onHandoff: (() -> Unit)? = null

    /** wifi, cellular, wired, other, none, or unknown before the first answer. */
    val network: String get() = kind.get()

    /** 'unknown' counts as yes: only a definite 'none' is no network (Route.swift `hasNetwork`). */
    val hasNetwork: Boolean get() = network != "none"

    /** Whether a VPN is up now, asked every time (Route.snapshot `vpn`). */
    val vpn: Boolean get() = vpnUp

    private var started = false

    /** Starts watching the default network, once per process. */
    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                vpnUp = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                CaptiveHint.seen(network.networkHandle, CaptiveHint.of(caps))
                val now = of(caps)
                became(now, fingerprint(now, network.toString(), vpnUp))
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {}

            override fun onLost(network: Network) {
                vpnUp = false
                CaptiveHint.gone()
                became("none")
            }

            override fun onUnavailable() {
                CaptiveHint.gone()
                became("none")
            }
        })
        // the callback answers at once when there is a default network; none at all is said by nothing
        if (cm.activeNetwork == null) became("none")
    }

    /**
     * Said, and acted on, only when it changed: its kind, a VPN coming or going (pushed, so the page's VPN flag is
     * right: it was set quietly before), and a move between networks ([onHandoff], REL-CONN-08).
     */
    fun became(now: String, fingerprint: String = "", atMs: Long = System.nanoTime() / 1_000_000) {
        val was = kind.getAndSet(now)
        val wasPrint = print.getAndSet(fingerprint)
        val gapKind = lastKind
        val gapPrint = lastPrint
        val gapMs = atMs - noneAtMs
        if (now == "none") {
            if (was != "none") noneAtMs = atMs
        } else if (now != "unknown") {
            lastKind = now
            lastPrint = fingerprint
        }
        val vpnNow = vpnUp
        val vpnChanged = vpnNow != vpnSaid
        vpnSaid = vpnNow
        if (was != now) {
            Log.line("[foxy] network: $now")
            onChange?.invoke(now)
        } else if (vpnChanged) {
            Log.line("[foxy] network: $now, a VPN " + (if (vpnNow) "on" else "off"))
            onChange?.invoke(now)
        }
        // Wi-Fi to none to cellular inside the 1.5 s Tor waits before leaving the network: a move all the same (review L5)
        if (TorReturn.isHandoff(was, now, wasPrint, fingerprint) ||
            (was == "none" && TorReturn.isHandoffAcrossGap(gapKind, gapPrint, now, fingerprint, gapMs))
        ) {
            onHandoff?.invoke()
        }
    }
}
