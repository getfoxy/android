package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.web.WebHost
import io.islandbitcoin.foxy.webstore.OldStore
import io.islandbitcoin.foxy.webstore.StoreStages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Build35BridgeTest {
    @Test
    fun hostApprovalPushesHostPromptTrueAndFalse() {
        val host = FakeHost()
        var pendingAnswer: ((Boolean) -> Unit)? = null
        val prompts = PromptQueue { _, done ->
            pendingAnswer = done
            PromptQueue.Shown { pendingAnswer = null }
        }
        val approvals = HostApprovals(TextStore.Memory(), TextStore.Memory(), prompts)
        val noRoute = NetEnvironment.noRoute()
        FoxyBridge(
            host = host,
            seedEnvironment = { error("no seed") as SeedEnvironment },
            seedExecutor = { it.run() },
            isDebug = true,
            netEnvironment = NetEnvironment(
                torRunning = noRoute.torRunning,
                bridged = noRoute.bridged,
                snapshot = noRoute.snapshot,
                restartTor = noRoute.restartTor,
                unprotected = noRoute.unprotected,
                setUnprotected = noRoute.setUnprotected,
                available = noRoute.available,
                approvals = approvals,
                prompts = prompts,
                send = noRoute.send,
                after = noRoute.after,
            ),
        )

        var allowedResult: Boolean? = null
        approvals.ask("new-mint.example") { allowedResult = it }
        assertTrue(host.evaluated.any { it.contains("_hostPrompt(true)") })
        assertNotNull(pendingAnswer)

        pendingAnswer!!.invoke(true)
        assertEquals(true, allowedResult)
        assertTrue(host.evaluated.any { it.contains("_hostPrompt(false)") })
    }

    @Test
    fun scannerPromptsIncludeBuild35Titles() {
        assertEquals("Scan what they sent", PlatformRules.scannerPrompt("Scan what they sent"))
        assertEquals("Scan an Ecash ID", PlatformRules.scannerPrompt("Scan an Ecash ID"))
        assertEquals("", PlatformRules.scannerPrompt("Scan my phishing text"))
    }

    @Test
    fun parseByteRangeHandlesStandardVideoRanges() {
        assertEquals(0L to 1023L, WebHost.parseByteRange("bytes=0-1023", 10_000))
        assertEquals(100L to 9999L, WebHost.parseByteRange("bytes=100-", 10_000))
        assertEquals(9500L to 9999L, WebHost.parseByteRange("bytes=-500", 10_000))
        assertEquals(0L to 9999L, WebHost.parseByteRange("bytes=0-99999", 10_000))
        assertNull(WebHost.parseByteRange("bytes=10000-", 10_000))
        assertNull(WebHost.parseByteRange("items=0-5", 10_000))
    }

    @Test
    fun tillOutboxCountsAsMoneyUntilConfirmedAtOrWhileStranded() {
        // Sent to relay (sentAt) but not confirmed by keeper -> still money
        assertTrue(OldStore.rowHoldsMoney("foxy.till.outbox", "[{\"sentAt\":1700000000}]"))
        assertTrue(StoreStages.holdsMoney(listOf("foxy.till.outbox" to "[{\"sentAt\":1700000000,\"confirmedAt\":0}]")))
        // Confirmed by keeper and not stranded -> not money
        assertFalse(OldStore.rowHoldsMoney("foxy.till.outbox", "[{\"sentAt\":1700000000,\"confirmedAt\":1700000050}]"))
        assertFalse(StoreStages.holdsMoney(listOf("foxy.till.outbox" to "[{\"confirmedAt\":1700000050,\"stranded\":false}]")))
        // Confirmed but stranded -> still money
        assertTrue(OldStore.rowHoldsMoney("foxy.till.outbox", "[{\"confirmedAt\":1700000050,\"stranded\":true}]"))
    }

    @Test
    fun counterStoreFlagsUnreadableQuoteIndexInSetAside() {
        val dir = File.createTempFile("cs-b35-", "").apply { delete(); mkdirs() }
        try {
            val tag = "abcdef0123456789"
            CounterStore.replacedP2PKFile(dir, 1000L, tag).writeText("{\"v\":1,\"next\":10,\"quote\":\"not-a-number\"}")
            val store = CounterStore(dir)
            store.markSeed(tag)
            // Lock index brought back to 10, while unreadable quote marks quoteBad instead of falling back to 10
            assertEquals(10L, store.p2pkNext())
            var threw = false
            try {
                store.p2pkQuoteReserve(1)
            } catch (_: CounterStore.Failure) {
                threw = true
            }
            assertTrue("unreadable set-aside quote index must block quote reservation", threw)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deliveryRulesAcceptsMkHex64AndRejectsBadMk() {
        val ok = "{\"v\":2,\"type\":\"foxy-cashu-id\",\"token\":\"cashuAeyJ0b2tlbiI6W119\",\"mk\":\"${"a".repeat(64)}\"}"
        assertNull(DeliveryRules.nostrProblem(ok))
        val bad = "{\"v\":2,\"type\":\"foxy-cashu-id\",\"token\":\"cashuAeyJ0b2tlbiI6W119\",\"mk\":\"not-64-hex\"}"
        assertNotNull(DeliveryRules.nostrProblem(bad))
    }

    @Test
    fun copySecretAndCustomWrapKeyProduceExpectedOuterPubkey() {
        val mark = ByteArray(32) { (it + 1).toByte() }
        val wrapSec = NostrCrypto.copySecret(mark, day = 20_000L, kind = 0)
        val wrapPub = NostrCrypto.copyPublicKey(mark, day = 20_000L, kind = 0)
        assertArrayEquals(NostrCrypto.publicKey(wrapSec), wrapPub)

        val recvSec = NostrCrypto.newKey()
        val recvPub = NostrCrypto.publicKey(recvSec)
        val wrap = NostrEvent.giftWrapped("{\"ok\":true}", recvPub, customWrapKey = wrapSec)
        assertEquals(NostrEvent.hex(wrapPub), wrap.pubkey)
        assertEquals("{\"ok\":true}", NostrEvent.unwrap(wrap, recvSec)?.content)
    }
}
