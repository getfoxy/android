package io.islandbitcoin.foxy.keychain

import android.hardware.biometrics.BiometricManager.Authenticators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Red team A4: the owner's yes to a card command, a seed replace or wipe, and the
 * PIN lock took a Class 2 (weak) biometric. Every ask now takes a Class 3
 * (strong) one, or the screen lock where the use allows it, and nothing weak.
 */
class DeviceAuthUseTest {
    /** The bits BIOMETRIC_WEAK has beyond BIOMETRIC_STRONG: a Class 2 biometric. */
    private val weakOnly = Authenticators.BIOMETRIC_WEAK and Authenticators.BIOMETRIC_STRONG.inv()

    @Test
    fun everyUseTakesAStrongBiometricAndNoWeakOne() {
        for (use in DeviceAuth.Use.entries) {
            val allowed = DeviceAuth.allowed(use)
            assertEquals("$use takes no Class 2 biometric", 0, allowed and weakOnly)
            assertEquals("$use takes a Class 3 biometric", Authenticators.BIOMETRIC_STRONG, allowed and Authenticators.BIOMETRIC_STRONG)
        }
    }

    @Test
    fun theScreenLockWhereTheUseAllowsIt() {
        assertTrue(DeviceAuth.takesScreenLock(DeviceAuth.Use.OWNER_YES))
        assertTrue(DeviceAuth.takesScreenLock(DeviceAuth.Use.SEED_KEY_OR_LOCK))
        assertTrue(DeviceAuth.takesScreenLock(DeviceAuth.Use.PIN_LOCK_OR_PASSCODE))
        assertFalse(DeviceAuth.takesScreenLock(DeviceAuth.Use.SEED_KEY))
        assertFalse(DeviceAuth.takesScreenLock(DeviceAuth.Use.PIN_LOCK))
    }

    /** And no ask in the app names a weak biometric at all, here or anywhere else. */
    @Test
    fun noCodeNamesAWeakBiometric() {
        val hits = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("BIOMETRIC_WEAK") }.map { it.path }.toList()
        assertTrue("BIOMETRIC_WEAK in $hits", hits.isEmpty())
    }

    /** FOXY-MED-78: no KeyguardManager to ask is a screen lock to ask for, never a yes with nobody asked. */
    @Test
    fun noKeyguardToAskIsALockNotAYes() {
        assertTrue(DeviceAuth.deviceSecure(null))
        assertTrue(DeviceAuth.deviceSecure(true))
        assertFalse(DeviceAuth.deviceSecure(false))
    }
}
