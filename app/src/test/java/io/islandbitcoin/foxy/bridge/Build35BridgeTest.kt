package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.debug.FieldLog
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.TextStore
import io.islandbitcoin.foxy.network.HostApprovals
import io.islandbitcoin.foxy.network.RelayListener
import io.islandbitcoin.foxy.network.RelaySocket
import io.islandbitcoin.foxy.nostr.IdInbox
import io.islandbitcoin.foxy.nostr.NostrCrypto
import io.islandbitcoin.foxy.nostr.NostrEvent
import io.islandbitcoin.foxy.nostr.NostrInbox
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

        // OldStore.exported() must use rowHoldsMoney so empty or confirmed-only outbox does not falsely set old.money = true
        val (oldEmpty, _) = OldStore.exported(mapOf("items" to listOf(listOf("foxy.till.outbox", "[]"))))
        assertFalse(oldEmpty.money)
        val (oldConfirmed, _) = OldStore.exported(mapOf("items" to listOf(listOf("foxy.till.outbox", "[{\"sentAt\":1700000000,\"confirmedAt\":1700000050}]"))))
        assertFalse(oldConfirmed.money)
        val (oldUnconfirmed, _) = OldStore.exported(mapOf("items" to listOf(listOf("foxy.till.outbox", "[{\"sentAt\":1700000000}]"))))
        assertTrue(oldUnconfirmed.money)
        val (oldStranded, _) = OldStore.exported(mapOf("items" to listOf(listOf("foxy.till.outbox", "[{\"confirmedAt\":1700000050,\"stranded\":true}]"))))
        assertTrue(oldStranded.money)
    }

    @Test
    fun reqInboxOpenReturnsZeroAndOpensNothingWhileAway() {
        val host = FakeHost()
        val rk = io.islandbitcoin.foxy.keychain.RequestKeys.memory()
        val sec = NostrCrypto.newKey()
        val pub = NostrEvent.hex(NostrCrypto.publicKey(sec))
        assertTrue(rk.keep("deadbeef01", pub, NostrEvent.hex(sec)))

        var relaysOpened = 0
        val env = DeliveryEnvironment.none().let { base ->
            DeliveryEnvironment(
                torRunning = base.torRunning,
                newInbox = base.newInbox,
                post = base.post,
                after = base.after,
                relays = { _, _, _ ->
                    relaysOpened++
                    null
                },
                requestKeys = rk,
            )
        }
        val replies = ArrayList<Triple<String, String?, String?>>()
        val answers = InboxAnswers(host) { id, text, err -> replies.add(Triple(id, text, err)) }
        val bridge = DeliveryBridge(env, host, { id, text, err -> replies.add(Triple(id, text, err)) }, answers)

        bridge.closeForBackground()
        bridge.handle("reqInboxOpen", "req-away", mapOf("ids" to listOf("deadbeef01")))
        assertEquals(listOf(Triple("req-away", "0", null)), replies)
        assertEquals(0, relaysOpened)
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

    @Test
    fun savedRequestInboxReconnectsAllDroppedRelaysAndOnRouteReturn() {
        val secret = NostrCrypto.newKey()
        val listeners = ArrayList<RelayListener>()
        val socketsMade = ArrayList<String>()
        val timers = ArrayList<() -> Unit>()
        val inbox = IdInbox.make(
            wanted = listOf(IdInbox.Wanted(listOf(secret), since = 1_700_000_000L)),
            label = "request inbox",
            pages = 4,
            everyRelay = true,
            stablePads = true,
            onPayment = {},
            connect = { url, _, listener ->
                socketsMade.add(url)
                listeners.add(listener)
                object : RelaySocket {
                    override fun send(text: String): Boolean = true
                    override fun close() {}
                }
            },
            main = { it.run() },
            after = { _, run -> timers.add(run) },
        )!!
        inbox.listenOn = listOf("wss://r1.example", "wss://r2.example", "wss://r3.example")
        inbox.reconnects = true
        inbox.random = java.util.Random(7L)

        var openedOk: Boolean? = null
        inbox.open { openedOk = it }
        assertEquals(3, socketsMade.size)

        // Answer 1 relay, then drop all 3 (2 before opening, 1 after opening)
        listeners[0].opened()
        assertEquals(true, openedOk)
        listeners[0].ended("eof")
        listeners[1].ended("connect failed")
        listeners[2].ended("connect failed")

        assertTrue("all 3 dropped relays should schedule reconnect timers", timers.size >= 3)
        assertTrue("inbox stays waiting for a relay after answering open", inbox.waitsForARelay)

        // Run scheduled timers — all 3 relays reconnect
        val firstWave = timers.toList()
        timers.clear()
        firstWave.forEach { it() }
        assertTrue("more than 3 sockets must be made after reconnects", socketsMade.size > 3)
        assertEquals(6, socketsMade.size)
        assertEquals(3, inbox.reconnected)

        // Drop all 3 again and verify routeOpened() redials immediately
        listeners[3].opened()
        listeners[3].ended("eof")
        listeners[4].ended("fail")
        listeners[5].ended("fail")
        NostrInbox.routeOpened()
        assertEquals(9, socketsMade.size)
        assertEquals(6, inbox.reconnected)

        inbox.close()
    }

    @Test
    fun savedRequestInboxRememberedDedupsAcrossOpensAndEnforcesEventBudget2000() {
        val secret = NostrCrypto.newKey()
        val pub = NostrCrypto.publicKey(secret)
        val wrap = NostrEvent.giftWrapped("{\"token\":\"cashuA1\"}", pub)
        val wrapJson = NostrEvent.json(wrap)
        val remembered = IdInbox.Remembered(5000)
        val delivered = ArrayList<String>()

        fun makeInbox(): IdInbox = IdInbox.make(
            wanted = listOf(IdInbox.Wanted(listOf(secret), since = 1_700_000_000L)),
            label = "request inbox",
            pages = 4,
            everyRelay = true,
            stablePads = true,
            onPayment = { delivered.add(it) },
            connect = { _, _, _ -> null },
            main = { it.run() },
            after = { _, _ -> },
        )!!.also {
            it.remembered = remembered
            it.eventBudget = 2000
        }

        // First open: wrap opens and is remembered
        val first = makeInbox()
        val sub1 = first.asks[0].subscription
        first.took("[\"EVENT\",\"$sub1\",$wrapJson]", relay = 0)
        assertEquals(1, delivered.size)
        first.close()

        // Second open with the same Remembered: duplicate wrap is ignored
        val second = makeInbox()
        val sub2 = second.asks[0].subscription
        second.took("[\"EVENT\",\"$sub2\",$wrapJson]", relay = 0)
        assertEquals("remembered wrap must not redeliver across opens", 1, delivered.size)

        // Exhaust eventBudget = 2000 (1 already used above -> 1999 more)
        val dummyEvent = "[\"EVENT\",\"$sub2\",{}]"
        for (i in 0 until 1999) {
            second.took(dummyEvent, relay = -1)
        }
        // 2001st event (a brand-new valid wrap) must be ignored by eventBudget
        val wrap2 = NostrEvent.giftWrapped("{\"token\":\"cashuA2\"}", pub)
        second.took("[\"EVENT\",\"$sub2\",${NostrEvent.json(wrap2)}]", relay = -1)
        assertEquals("event past eventBudget=2000 must be ignored", 1, delivered.size)
        second.close()
    }

    @Test
    fun webHostBoundedStreamSlicesExactByteRange() {
        val data = ByteArray(100) { it.toByte() }
        val raw = java.io.ByteArrayInputStream(data)
        assertTrue(WebHost.skipFully(raw, 25))
        val slice = WebHost.BoundedInputStream(raw, 10).use { it.readBytes() }
        assertEquals(10, slice.size)
        for (i in 0 until 10) assertEquals((25 + i).toByte(), slice[i])
    }
}
