package io.islandbitcoin.foxy.keychain

import io.islandbitcoin.foxy.TestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The vault's refusal to write blind ("The keychain did not answer (…), so nothing was written.") is one of the answers
 * the pinned page takes as nothing replaced (core/web foxy-wallet.js KEYCHAIN_DID_NOT_ANSWER,
 * `^The keychain did not answer \([^)]*\), so nothing was written\.$`). A reason with a bracket inside it, as the
 * Keystore's were ("the keystore did not answer (KeyStoreException)"), failed the page's rule: the page then marked
 * every proof it held and told the person the words may have been saved (review 2026-11-20 android-2, L1).
 *
 * Every reason SeedVault gives a read that failed is taken from its source, and each, as the vault words its refusal,
 * must match the page's own rule, read from the pinned page. The answers are kept in
 * fixtures/keychain-not-written.json, which conformance/test/seed-adopt.test.js plays against the page itself.
 */
class KeychainNothingWrittenTest {
    private val pageRule: Regex by lazy {
        val js = File(TestSupport.core, "web/foxy-wallet.js").readText()
        val m = Regex("""var KEYCHAIN_DID_NOT_ANSWER = /(.+)/;""").find(js) ?: error("the page's rule is not in the pinned page")
        Regex(m.groupValues[1])
    }

    /** Every reason SeedVault.Answer.Failed is given, in source order, with a class name where the source names one. */
    private fun reasons(): List<String> {
        val src = File("src/main/java/io/islandbitcoin/foxy/keychain/SeedVault.kt").readText()
        val out = LinkedHashSet<String>()
        Regex("""Answer\.Failed\(\s*(?:"((?:[^"\\]|\\.)*)"|([A-Z_]+))\s*\)""").findAll(src).forEach { m ->
            val literal = m.groups[1]?.value
            if (literal != null) {
                // the class names a Keystore or a cipher throws are Java names: letters and digits only
                val sample = if (literal.contains("opened")) "AEADBadTagException" else "KeyStoreException"
                out.add(literal.replace("\${e.javaClass.simpleName}", sample))
            } else {
                out.add(
                    when (val name = m.groups[2]!!.value) {
                        "DECLINED" -> SeedVault.DECLINED
                        "UNAVAILABLE" -> SeedVault.UNAVAILABLE
                        else -> error("a reason by a name this test does not know: $name")
                    },
                )
            }
        }
        assertTrue("the source was read", out.size >= 8)
        return out.toList()
    }

    @Test
    fun everyReasonTheVaultGivesIsTakenByThePageAsNothingWritten() {
        for (why in reasons()) {
            assertFalse("no bracket in \"$why\"", why.contains('(') || why.contains(')'))
            val step = SeedVault.writeStep(SeedVault.Answer.Failed(why), TestSupport.SAVED, replace = true)
            val text = (step as SeedVault.WriteStep.Refuse).why
            assertTrue("the page takes \"$text\" as nothing written", pageRule.matches(text))
        }
    }

    @Test
    fun aBracketFromElsewhereIsTakenOutAndTheOldWordingFailsThePagesRule() {
        assertTrue(pageRule.matches(SeedVault.nothingWritten("the keystore did not answer (KeyStoreException)")))
        assertEquals(
            "The keychain did not answer (the keystore did not answer KeyStoreException), so nothing was written.",
            SeedVault.nothingWritten("the keystore did not answer (KeyStoreException)"),
        )
        // the control: what this build answered before, which the page took as maybe written
        assertFalse(pageRule.matches("The keychain did not answer (the keystore did not answer (KeyStoreException)), so nothing was written."))
    }

    /** The answers conformance plays against the page: the fixture is what the vault says now. */
    @Test
    fun theConformanceFixtureIsWhatTheVaultSays() {
        @Suppress("UNCHECKED_CAST")
        val fixture = (TestSupport.fixture("keychain-not-written.json") as Map<String, Any?>)
        val now = reasons().map { SeedVault.nothingWritten(it) }
        assertEquals("fixtures/keychain-not-written.json `answers`:\n" + now.joinToString(",\n") { "\"$it\"" }, now, fixture["answers"])
    }
}
