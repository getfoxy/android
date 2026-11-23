package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.FakeKeys
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.bridge.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Audit 2026-11-23, AND-H6: the `device` key is made to need the person, and Android invalidates such a key
 * for good when the screen lock is taken off (or deletes it). The seed behind it then read as failed forever,
 * every write refused on a failed read, and REPLACE AND RESTORE with the right words was refused too: the only
 * ways out erased the wallet. Now that copy reads as invalidated (failed, never absent), and typed words may go
 * over it after the Replace dialog, outside the lock, with protection none recorded.
 */
class SeedVaultLockRemovedTest {
    private val dir = TestSupport.tempDir("lock-removed")
    private val plainKeys = FakeKeys()
    private val deviceKeys = FakeKeys()
    private val gate = SeedVaultProtectionTest.FakeGate()
    private var passcode = true
    private val vault = SeedVault(dir, plainKeys, deviceKeys = deviceKeys, gate = gate, passcodeSet = { passcode })
    private val words = TestSupport.SAVED
    private val other = TestSupport.TYPED_OTHER

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** Words behind the screen lock, then the lock taken off. */
    private fun lockTakenOff(deleted: Boolean = false) {
        assertNull(vault.write(words))
        assertNull(vault.setProtection(SeedVault.DEVICE))
        passcode = false
        gate.answer = "unavailable"
        if (deleted) deviceKeys.key = null else deviceKeys.invalidated = true
        gate.asked.clear()
    }

    @Test
    fun theSeedBehindALockTakenOffReadsInvalidatedNeverAbsent() {
        for (deleted in listOf(false, true)) {
            dir.deleteRecursively(); dir.mkdirs(); deviceKeys.invalidated = false; deviceKeys.key = null; plainKeys.key = null; passcode = true; gate.answer = "yes"
            lockTakenOff(deleted)
            val read = vault.read()
            assertEquals("deleted=$deleted", SeedVault.Answer.Failed(SeedVault.INVALIDATED, invalidated = true), read)
            assertTrue(vault.lockRemoved())
            assertEquals("nobody is asked for a key that cannot open", emptyList<Pair<String, Boolean>>(), gate.asked)
            assertEquals(SeedVault.SecretsSeed.Failed, vault.seedForSecrets())
        }
    }

    @Test
    fun typedWordsGoOverItOnlyAfterTheReplaceDialog() {
        lockTakenOff()
        assertEquals("never written blind", SeedVault.nothingWritten(SeedVault.INVALIDATED), vault.write(other))
        assertEquals("The saved seed was not replaced.", vault.write(other, replace = true) { false })
        assertTrue(File(dir, SeedVault.DEVICE_FILE_NAME).exists())
        var asked = 0
        assertNull(vault.write(other, replace = true) { asked++; true })
        assertEquals(1, asked)
        assertEquals(SeedVault.Answer.Found(other), vault.read())
        assertFalse("the copy no key can open is gone", File(dir, SeedVault.DEVICE_FILE_NAME).exists())
        assertNull(deviceKeys.key)
        assertEquals("written outside the lock, and said so", SeedVault.NONE, vault.protection())
        assertFalse(vault.lockRemoved())
    }

    @Test
    fun aNoOrNothingToAskWithIsNotALockTakenOff() {
        assertNull(vault.write(words))
        assertNull(vault.setProtection(SeedVault.DEVICE))
        gate.answer = "no"
        assertEquals(SeedVault.Answer.Failed(SeedVault.DECLINED), vault.read())
        assertFalse(vault.lockRemoved())
        assertEquals(SeedVault.nothingWritten(SeedVault.DECLINED), vault.write(other, replace = true) { true })
        gate.answer = "yes"
        assertEquals(SeedVault.Answer.Found(words), vault.read())
    }

    @Test
    fun replaceAndRestoreWritesTheTypedWordsOverIt() {
        val candidates = SeedCandidates().also { c -> vault.onForget = { c.forgetAll(it) } }
        val counters = CounterStore(dir)
        val flags = Flags(dir)
        val env = SeedEnvironment(
            savedSeed = { vault.seedForSecrets() },
            seedPresent = { vault.isThere() },
            write = { vault.write(it) },
            counters = counters,
            candidates = candidates,
            wordlist = { TestSupport.wordlist },
            generate = { TestSupport.MADE },
            migrationWindowOpen = { false },
            closeMigrationWindow = {},
            flags = flags,
            writeReplacing = { w, keep, confirm -> vault.write(w, replace = true, keepCandidate = keep, confirmReplace = confirm) },
            seedLockRemoved = { vault.lockRemoved() },
        )
        lockTakenOff()
        // the person's own words, typed again
        val id = candidates.add(words)
        candidates.serve(id, TestSupport.V00, 0, 1000)
        assertEquals("Nothing was changed.", SeedActions.adopt(id, env) { false }.error)
        val reply = SeedActions.adopt(id, env) { true }
        assertEquals(mapOf("adopted" to true), Json.parse(reply.text!!))
        assertEquals(SeedVault.Answer.Found(words), vault.read())
        assertEquals(SeedVault.NONE, vault.protection())
        // an ordinary failure is still refused
        plainKeys.failGet = true
        val other = candidates.add(TestSupport.TYPED_OTHER)
        assertEquals("the seed could not be read", SeedActions.adopt(other, env) { true }.error)
    }

    /** Audit 2026-11-23 (STORE.md): asked for behind the lock with no lock now, written outside it and said so. */
    @Test
    fun aSeedWrittenOutsideTheLockIsSaidToBe() {
        assertNull(vault.setProtection(SeedVault.DEVICE))
        assertEquals("the choice stands for the seed to come", SeedVault.DEVICE, vault.protection())
        passcode = false
        assertNull(vault.write(words))
        assertTrue(File(dir, SeedVault.FILE_NAME).exists())
        assertEquals("written outside the lock: protection none, as it is", SeedVault.NONE, vault.protection())
    }

    /** Audit 2026-11-23 (STORE.md): a write the person said no to is not read again, which asked them a second time. */
    @Test
    fun aWriteSaidNoToIsNotWrittenAndNotAskedTwice() {
        assertNull(vault.write(words))
        assertNull(vault.setProtection(SeedVault.DEVICE))
        gate.answer = "no"
        gate.asked.clear()
        assertEquals(SeedVault.DECLINED, SeedVault.writeOutcome(SeedVault.DECLINED, other) { error("read again") })
        val said = vault.write(other, replace = true) { true }
        assertTrue("not written: $said", said != null && !said.startsWith(SeedVault.UNKNOWN_OUTCOME))
    }

    /** Review of 2026-11-23: the copy behind a lock taken off is gone for good, and the one a failed move left outside still reads: it is the seed. */
    @Test
    fun aCopyLeftOutsideTheLockIsReadWhenTheOneBehindItIsGone() {
        assertNull(vault.write(words))
        vault.afterWriteBeforeDelete = { throw IllegalStateException("cut off before the outside copy went") }
        try {
            vault.setProtection(SeedVault.DEVICE)
        } catch (e: IllegalStateException) {
        }
        vault.afterWriteBeforeDelete = null
        assertTrue(File(dir, SeedVault.FILE_NAME).exists())
        assertTrue(File(dir, SeedVault.DEVICE_FILE_NAME).exists())
        passcode = false
        gate.answer = "unavailable"
        deviceKeys.invalidated = true
        assertEquals("the outside copy, not INVALIDATED", SeedVault.Answer.Found(words), vault.read())
        assertTrue(vault.seedForSecrets() is SeedVault.SecretsSeed.Found)
        // and a write goes outside the lock, the copy no key opens removed
        assertNull(vault.write(other, replace = true) { true })
        assertEquals(SeedVault.Answer.Found(other), vault.read())
        assertFalse(File(dir, SeedVault.DEVICE_FILE_NAME).exists())
        assertEquals(SeedVault.NONE, vault.protection())
    }
}
