package io.islandbitcoin.foxy.web

import io.islandbitcoin.foxy.tap.TapBluetooth

/**
 * `window.__foxyLaunch` (Foxy/FoxyWebView.swift `launchFacts`, iOS b19/first-run): what the opening screen has to know
 * before the wallet exists, set before any page script runs, frozen and fixed on the window (not writable, not
 * configurable), so a later script cannot change what the opening screen and Foxy's Bluetooth question believe.
 *
 * - `beta`: whether this is a beta build, which alone may say anything about beta reports. Android has no TestFlight:
 *   it is `BuildConfig.BETA`, false for every build this repository makes (a closed-testing build would set it, and
 *   needs beta reports ported first: `betaReports` is still the contract's stub, which answers `beta: false`). False,
 *   the opening screen carries no reports paragraph and no "seen" is ever sent.
 * - `betaSeen`: whether the notice for beta reports was seen; false when `beta` is (iOS: `beta && seen`).
 * - `bluetooth`: Foxy's Bluetooth question answered already, read without asking anything and without starting the
 *   radio ([bluetooth]).
 */
object LaunchFacts {
    const val ALLOWED = "allowed"
    const val DENIED = "denied"
    const val RESTRICTED = "restricted"
    const val NOT_DETERMINED = "notDetermined"

    /**
     * iOS reads `CBManager.authorization`. Android's word: no adapter, `restricted` (there is nothing to ask about, and
     * tap to pay answers `unsupported`); a yes for Bluetooth ([TapBluetooth.consented]: Foxy's question approved on
     * this install, or the system's permissions granted already, API 31+), `allowed`, or `denied` where the system's
     * own question was refused since and nothing is granted; no yes but a system refusal kept from an older build,
     * `denied`; otherwise `notDetermined`, and the page asks Foxy's question at the first RECEIVE or SEND.
     */
    fun bluetooth(b: TapBluetooth?): String {
        if (b == null || !b.adapter) return RESTRICTED
        val refusedNow = b.refused() && !b.permitted()
        return when {
            b.consented() -> if (refusedNow) DENIED else ALLOWED
            refusedNow -> DENIED
            else -> NOT_DETERMINED
        }
    }

    /** The script: top frame only, as every fact this app sets is. */
    fun script(beta: Boolean, betaSeen: Boolean, bluetooth: String): String {
        val said = if (bluetooth in setOf(ALLOWED, DENIED, RESTRICTED, NOT_DETERMINED)) bluetooth else "unknown"
        return "if (window.top === window) Object.defineProperty(window, '__foxyLaunch', {value: Object.freeze({beta: $beta, " +
            "betaSeen: ${beta && betaSeen}, bluetooth: '$said'}), writable: false, configurable: false, enumerable: true});"
    }
}
