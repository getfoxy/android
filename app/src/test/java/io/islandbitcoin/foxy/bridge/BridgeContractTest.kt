package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.FakeHost
import io.islandbitcoin.foxy.TestSupport
import io.islandbitcoin.foxy.keychain.CounterStore
import io.islandbitcoin.foxy.keychain.Flags
import io.islandbitcoin.foxy.keychain.SeedCandidates
import io.islandbitcoin.foxy.keychain.SeedEnvironment
import io.islandbitcoin.foxy.keychain.SeedVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * S15: the bridge serves exactly the P3 contract. Every name in the table is in
 * conformance/contract.json; the 18 P1 actions, the 7 P2 actions, the 51 P3
 * actions (`bluetoothAsk`, `tapReceiveStart` and `tapReceiveStop` P3 since
 * ENG-656; `cardOwnerKey` and `cardOwnerSign` since ENG-666, with `cardTime` until
 * Build 26 took it out of the page and of iOS; the card
 * session's `cardBegin`, `cardSend`, `cardSay`, `cardAgain` and `cardEnd` since
 * ENG-667; tap to pay's receiving side, `tapChange`, `tapAsking`, `tapChangeDue`,
 * `tapTerms`, `shakeStart`, `shakeStop` and `inboxAnswer`, since ENG-670; the
 * payer's `tapPayStart`, `tapPayStop`, `tapSend`, `tapChangeKept` and `tapQuote`
 * since ENG-671; `inboxOpen`, `inboxClose` and `onionPost` since ENG-672; `nostrSend` since ENG-677; the Ecash ID's
 * eight since the Ecash ID job) and the `p1` stubs of the LATER
 * actions are all there (Build 26's `torRebuild` and `httpsPost` P3 since the
 * catch-up's network stage; its other new doors each answered by its stub until
 * it is built), and no P3 action is answered by its stub (`captured` and `seedProtection` have
 * one: the real handler wins); each LATER stub answers the contract's text or
 * error byte for byte; every P3 answer is one the contract lists; with no Tor,
 * each P2 action answers as its stub said P1 would; a LATER action with no stub
 * is "Unknown action: <name>" (since ENG-677 there is none, so an action outside the contract is asked); `{username}`, `{}`, a non-object and `{haptic}`
 * get no reply.
 */
class BridgeContractTest {
    companion object {
        /** Build 26's doors built in stage 3 of the catch-up: P3, each keeping its `p1` stub for a P1 or P2 host. */
        val BUILD_26_BUILT_STAGE_3 = setOf("cardOwnerApprove", "cardSendMany", "exportText")

        /** The Ecash ID's doors, built in the Ecash ID job: P3, each keeping its `p1` stub for a P1 or P2 host. */
        val FOXY_ID = setOf(
            "cashuIdPublic", "cashuIdSign", "cashuIdSignUnblinded", "cashuIdTag", "cashuIdEphemeral",
            "cashuIdInboxOpen", "cashuIdCopiesOpen", "cashuIdInboxClose",
        )

        /**
         * Build 26's doors Android has not built: each answered by the stub the contract
         * gives it (CATCHUP stage 1), named one by one so a door that is built, or one
         * added without a stub, has to be taken off or put here by hand.
         */
        val BUILD_26_LATER = setOf(
            "reminder",
            // (cashuIdShop is gone: neither the pinned page nor iOS's table at the pin has it)
            "tillKeyMake", "tillKeyDrop", "tillInboxOpen", "tillInboxClose",
        )

        /** Diagnostics (keeper D5 override, Build 35): `betaStep` and `betaReports` are now P3, none left LATER. */
        val D7A0_LATER = emptySet<String>()

        /**
         * iOS Build 34's new actions are both built on Android: REPORT A PROBLEM (the catch-up's P3) and SOMETHING NEW (P4),
         * each served on a P3 host and keeping its stub for a P1 or P2 one ([B34_BUILT]). None is left LATER.
         */
        val B34_LATER = emptySet<String>()

        /** iOS Build 34's actions Android serves since its catch-up: REPORT A PROBLEM (P3, ProblemBridge) and SOMETHING NEW (P4, PlatformBridge). */
        val B34_BUILT = setOf("problemReport", "somethingNew")
    }

    private val host = FakeHost()
    private val POINT = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val LOCKED = "[\"P2PK\",{\"nonce\":\"00\",\"data\":\"$POINT\",\"tags\":[]}]"
    private val dir = TestSupport.tempDir("contract")
    private val env = SeedEnvironment(
        savedSeed = { SeedVault.SecretsSeed.Absent },
        seedPresent = { false },
        write = { null },
        counters = CounterStore(dir),
        candidates = SeedCandidates(),
        wordlist = { TestSupport.wordlist },
        generate = { TestSupport.MADE },
        migrationWindowOpen = { false },
        closeMigrationWindow = {},
        flags = Flags(dir),
        // seedWipe's delete goes through, so its answer is the contract's {"wiped", "created"}
        delete = { true },
    )
    private val bridge = FoxyBridge(host, { env }, Executor { it.run() }, isDebug = false)

    private fun actions(phase: String) = entries.filter { it["kind"] == "action" && it["phase"] == phase }.map { it["name"] as String }.toSet()
    private val entries = TestSupport.contractEntries()

    private fun send(json: String) = bridge.onMessage(json, true, FoxyBridge.ORIGIN)

    /** What the page would be told: the (id, text, error) of every _scanResult evaluated. */
    private fun replies(): List<Triple<String?, String?, String?>> = host.evaluated.filter { it.contains("._scanResult(") }.map { js ->
        val args = js.substringAfter("_scanResult(").removeSuffix(")")
        @Suppress("UNCHECKED_CAST")
        val list = Json.parse("[$args]") as List<String?>
        Triple(list[0], list[1], list[2])
    }

    @Test
    fun everyNameInTheTableIsAnActionOfTheContract() {
        val actions = entries.filter { it["kind"] == "action" }.map { it["name"] as String }.toSet()
        for (name in bridge.handlers.keys) assertTrue("$name is not in contract.json", name in actions)
    }

    /** P1 to P3, and STORE: the native store's own doors, served while the store is awake (webstore/StoreLink). */
    private val served = setOf("P1", "P2", "P3", "STORE")

    @Test
    fun theP1P2AndP3ActionsAndTheLaterStubsAreAllThere() {
        val p1 = actions("P1")
        val p2 = actions("P2")
        val p3 = actions("P3")
        val stubs = entries.filter { it["kind"] == "action" && it["p1"] != null && it["phase"] !in setOf("P1", "P2") }.map { it["name"] as String }.toSet()
        val laterStubs = entries.filter { it["kind"] == "action" && it["p1"] != null && it["phase"] !in served }.map { it["name"] as String }.toSet()
        assertEquals(18, p1.size)
        assertEquals(setOf("privacy", "torRetry", "unprotected", "mintRequest", "price", "candles", "hostsKnown"), p2)
        // b32/android's cardOwnerNeedsProof and b4/radio's cardTapReady, both P3; iOS a09bf299's onionOpen and onionDrop, both P3;
        // instant pay's mintQuoteSubscribe and mintQuoteUnsubscribe; less pasteStart and pasteStop (iOS 36b8a82b)
        assertEquals(83, p3.size) // Build 34's problemReport/somethingNew + Build 35's reqKeyKeep/reqKeyDrop/reqInboxOpen/reqInboxClose + Diagnostics betaStep/betaReports
        assertTrue("REPORT A PROBLEM is P3 (Build 34 catch-up P3)", "problemReport" in p3 && "problemReport" in bridge.handlers)
        assertTrue("SOMETHING NEW is the platform's", p3.containsAll(B34_BUILT) && PlatformBridge.ACTIONS.contains("somethingNew"))
        assertTrue("a card's boxes are P3, behind the page's Drop Off switch (b18/delivery)", "cardMailLook" in p3 && "cardMailLook" in CardMailBridge.ACTIONS)
        assertTrue("stage 3's doors are P3", p3.containsAll(BUILD_26_BUILT_STAGE_3))
        assertTrue("the Ecash ID's doors are P3", p3.containsAll(FOXY_ID))
        assertEquals("the Ecash ID's keys are seed actions, its inboxes CashuIdBridge's", FOXY_ID, SeedBridge.CASHU_ID_ACTIONS + CashuIdBridge.ACTIONS)
        assertTrue("the keeper's yes is a seed bridge action", "cardOwnerApprove" in SeedBridge.CARD_ACTIONS)
        assertTrue("the batch is the card session's", "cardSendMany" in CardBridge.ACTIONS)
        assertTrue("the file export is the platform's", "exportText" in PlatformBridge.ACTIONS)
        assertEquals("Build 26's network doors are P3, served by the net bridge", NetBridge.P3_ACTIONS, p3.intersect(setOf("torRebuild", "httpsPost", "mintStop")))
        assertFalse("cardTime went with Build 26, as on iOS", "cardTime" in p3 || "cardTime" in bridge.handlers.keys)
        assertTrue("bluetoothAsk is P3 (ENG-656)", "bluetoothAsk" in p3)
        assertTrue(
            "tap to pay's receiving side is P3 (ENG-670)",
            p3.containsAll(setOf("tapChange", "tapAsking", "tapChangeDue", "tapTerms", "shakeStart", "shakeStop", "inboxAnswer")),
        )
        assertTrue(
            "tap to pay's paying side is P3 (ENG-671)",
            p3.containsAll(setOf("tapPayStart", "tapPayStop", "tapSend", "tapChangeKept", "tapQuote")),
        )
        assertEquals("exactly those are the tap bridge's", TapBridge.ACTIONS, p3.intersect(TapBridge.ACTIONS))
        assertTrue("a card's owner key is P3 (ENG-666)", p3.containsAll(setOf("cardOwnerKey", "cardOwnerSign")))
        assertTrue("the receive screen's TAP is P3 (ENG-656)", p3.containsAll(setOf("tapReceiveStart", "tapReceiveStop")))
        assertTrue("the card session is P3 (ENG-667)", p3.containsAll(setOf("cardBegin", "cardSend", "cardSay", "cardAgain", "cardEnd")))
        assertTrue("the onion inbox and post are P3 (ENG-672)", p3.containsAll(setOf("inboxOpen", "inboxClose", "inboxAnswer", "onionPost")))
        assertTrue("nostrSend is P3 (ENG-677)", "nostrSend" in p3)
        assertTrue("the way opened ahead of a payment is P3 (iOS a09bf299)", p3.containsAll(setOf("onionOpen", "onionDrop")))
        assertEquals(
            "the delivery bridge's are exactly the onion's and Nostr's",
            DeliveryBridge.ACTIONS,
            setOf("inboxOpen", "inboxClose", "inboxAnswer", "reqKeyKeep", "reqKeyDrop", "reqInboxOpen", "reqInboxClose", "onionPost", "onionOpen", "onionDrop", "nostrSend"),
        )
        assertEquals(
            setOf("captured", "seedProtection", "tapPayStart", "torRebuild", "httpsPost", "cardTapReady") + BUILD_26_BUILT_STAGE_3 +
                FOXY_ID + BUILD_26_LATER + D7A0_LATER + B34_LATER + "orbotRefresh" + "orbotAccess" + "cardMailLook" +
                // Build 31's printed code: served on a P3 host, stubbed for a P1 or P2 one
                setOf("qrBoxAsk", "qrNotePost", "cardViewKey") +
                // Build 34's REPORT A PROBLEM and SOMETHING NEW: served on a P3 host, stubbed for a P1 or P2 one
                B34_BUILT +
                // Build 35's Diagnostics (D5 override): served on a P3 host, stubbed for a P1 or P2 one
                setOf("betaStep", "betaReports"),
            stubs,
        )
        // tapPayStart keeps its stub for P1 and P2 hosts; a P3 host serves it (ENG-671, ENG-658)
        assertEquals(setOf("orbotRefresh", "orbotAccess") + BUILD_26_LATER + D7A0_LATER + B34_LATER, laterStubs)
        // the keeper's yes is built (stage 3); its stub, for a P1 or P2 host only, still declines, so no card flow that asks one goes on unasked there
        assertEquals("Nothing was changed on the card.", ContractStubs.p1.getValue("cardOwnerApprove").error)
        assertEquals(null, ContractStubs.p1.getValue("cardOwnerApprove").text)
        assertEquals(p1, FoxyBridge.P1_ACTIONS)
        assertEquals(p2, FoxyBridge.P2_ACTIONS)
        assertEquals(p3, FoxyBridge.P3_ACTIONS)
        val store = actions("STORE")
        assertEquals("the native store's batch is the one STORE action", setOf("storePut"), store)
        assertEquals(store, FoxyBridge.STORE_ACTIONS)
        // the generated table still carries the P3 stubs; the bridge skips them for the real handlers
        assertEquals(stubs, ContractStubs.p1.keys)
        assertEquals(p1 + p2 + p3 + laterStubs + store, bridge.handlers.keys)
    }

    @Test
    fun noP3ActionIsAnsweredByItsStub() {
        // each answer below differs from the stub's: a stub left in the table (or put after the real handler) fails it
        host.isCaptured = true
        env.passcodeSet = { false }
        send("""{"action":"captured","id":"c"}""")
        send("""{"action":"seedProtection","id":"s"}""")
        val got = replies().associateBy { it.first }
        assertEquals(Triple("c", "yes", null), got["c"])
        assertEquals(mapOf("mode" to "none", "passcode" to false), Json.parse(got.getValue("s").second!!))
        for (name in setOf("captured", "seedProtection")) {
            assertTrue("$name has a stub in the generated table", name in ContractStubs.p1.keys)
        }
    }

    /** Whether `error` is one the contract lists, where "<…>" or "(...)" in a listed error stands for any text. */
    private fun listed(error: String, errors: List<String>): Boolean = errors.any { e ->
        val cut = listOf(e.indexOf('<'), e.indexOf("(...)")).filter { it >= 0 }.minOrNull()
        if (cut == null) e == error else error.startsWith(e.substring(0, cut))
    }

    @Test
    fun everyP3AnswerIsOneTheContractLists() {
        val bodies = mapOf(
            "captured" to "", "scan" to ""","prompt":"Scan an ecash token"""",
            "previewStart" to ""","x":20,"y":400,"w":300,"h":200""", "previewStop" to "",
            "clipboard" to "", "copy" to ""","text":"cashuBx","sensitive":true""", "share" to ""","text":"cashuBx"""",
            "notify" to ""","kind":"received"""", "biometric" to ""","reason":"Unlock Foxy","passcode":true""",
            "openSettings" to "", "openCompany" to ""","which":"strike"""",
            "seedShow" to ""","verify":true""", "seedEnter" to "", "seedAdopt" to ""","candidate":"feed"""",
            "seedCandidateForget" to ""","candidate":"feed"""", "seedWipe" to "", "seedProtection" to "", "seedProtect" to ""","mode":"none"""",
            "bluetoothAsk" to "", "tapReceiveStart" to ""","payload":"","early":true""", "tapReceiveStop" to "",
            "cardOwnerKey" to ""","key":"0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"""",
            "cardOwnerSign" to ""","key":"0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798","label":"load","nonce":"000102030405060708090a0b0c0d0e0f","value":""""",
            // the card session (ENG-667) on a host that has no card link: a phone that cannot read a card
            "cardBegin" to ""","text":"Tap behind the phone."""", "cardSend" to ""","apdu":"00a404000bf04341534855434152440100"""",
            "cardSay" to ""","text":"Keep the card there"""", "cardAgain" to ""","text":"Hold the card here again"""",
            "cardEnd" to ""","text":"Done."""", "cardTimes" to "",
            // stage 3: the batch with no session; the keeper's yes to a limit (the dialog alone, answered yes); a file with nothing to show the screen on
            "cardSendMany" to ""","apdus":["b030000000"]""",
            "cardOwnerApprove" to ""","label":"set-limit","figures":["day"]""",
            "exportText" to ""","text":"cashuBx","label":"tokens"""",
            "tapChange" to ""","body":"cashuBx"""", "tapAsking" to "", "tapChangeDue" to "", "tapTerms" to ""","body":"{}"""",
            "shakeStart" to "", "shakeStop" to "", "inboxAnswer" to ""","answer":"00112233445566778899aabbccddeeff","status":200,"text":""""",
            // the payer's (ENG-671): a listen is answered only by an offer, so TAP TO PAY, which is answered at once
            "tapPayStart" to ""","now":true""", "tapPayStop" to "", "tapSend" to ""","body":"cashuBx"""",
            "tapChangeKept" to ""","kept":true""", "tapQuote" to ""","body":"{}"""",
            "inboxOpen" to "", "inboxClose" to ""","hold":30""",
            "onionPost" to ""","url":"http://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd.onion/0123456789abcdef0123456789abcdef","body":"{}","timeout":30000""",
            // ENG-677, on a host with no relay to reach (nothing wired): "No relay took the payment: …"; the body one of the
            // page's own messages, as nostrSend sends nothing else since B3-H11 (AND-H12)
            "nostrSend" to ""","target":"nprofile1qqsrhuxx8l9ex335q7he0f09aej04zpazpl0ne2cgukyawd24mayt8gpp4mhxue69uhhytnc9e3k7mgpz4mhxue69uhkg6nzv9ejuumpv34kytnrdaksjlyr9p","body":"{\"v\":2,\"type\":\"foxy-cashu-id\",\"token\":\"cashuBo2F0gaJhaUgA\"}"""",
            // Build 26's network doors on a host with no Tor: no control link to ask on, and the route's refusal
            "torRebuild" to ""","silent":3""",
            "mintStop" to ""","circuit":"0123456789abcdef"""",
            "httpsPost" to ""","url":"https://shop.example.com/pay","body":"{}","timeout":30000""",
            // the Ecash ID on a host with no seed: the seed actions' "no seed", and nothing to close
            "cashuIdPublic" to ""","index":3""", "cashuIdTag" to ""","peer":"$POINT","e":"$POINT"""",
            "cashuIdEphemeral" to ""","to":"$POINT","index":1,"locktime":1""",
            "cashuIdSign" to ""","pieces":[{"secret":${Json.quote(LOCKED)},"e":"$POINT"}]""",
            "cashuIdSignUnblinded" to ""","secrets":[${Json.quote(LOCKED)}]""",
            "cashuIdInboxOpen" to ""","ids":[[0,20400]],"any":[]""", "cashuIdCopiesOpen" to ""","since":0""", "cashuIdInboxClose" to "",
            // Build 27: a card's c from the words (no card held in this tap: "bad request"), and its secrets kept and read
            "cardOwnerC" to ""","key":"$POINT","n":1""",
            "cardSecretKeep" to ""","key":"$POINT","refundKey":"","c":"${"11".repeat(32)}"""", "cardSecretRead" to ""","key":"$POINT"""",
            // b18/delivery: a card's boxes, a look with no REQ (the page asks it only with Drop Off on)
            "cardMailLook" to ""","asks":[]""",
            // iOS a09bf299: the way ahead of a payment, on a host with no Tor (nothing wired): Route's refusal; let go: "ok"
            "onionOpen" to ""","url":"http://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwd.onion/0123456789abcdef0123456789abcdef","warm":"00112233"""",
            "onionDrop" to ""","warm":"00112233"""",
            // iOS build 3: the phone's nonce for a card's proof (no card session here: refused), NAME CARD's keyboard
            "cardAuthNonce" to "",
            // iOS cc1c88a7 (next pin): whether a withdrawal's read should prove the card's key (none kept here: yes)
            "cardOwnerNeedsProof" to ""","key":"$POINT"""",
            // PERF-CARD-13: the page's card-tap door is up (always "ok")
            "cardTapReady" to "",
            // iOS 439258b6 (next pin), instant pay: a quote's NUT-17 socket, on a host with no Tor (the route's refusal), and its letting go
            "mintQuoteSubscribe" to ""","url":"https://mint.minibits.cash/Bitcoin","quote":"q1","circuit":"0123456789abcdef"""",
            "mintQuoteUnsubscribe" to ""","url":"https://mint.minibits.cash/Bitcoin","quote":"q1"""",
            "nameFieldStart" to ""","x":24,"y":200,"w":300,"h":40,"bx":16,"by":190,"bw":320,"bh":60,"max":24""", "nameFieldStop" to "",
            // iOS Build 31, a 3.3 card's printed code: a box and a note that are none, and a card's viewing key read (none kept)
            "qrBoxAsk" to ""","box":"zz"""", "qrNotePost" to ""","box":"zz","inner":"x"""",
            "cardViewKey" to ""","op":"read","key":"$POINT"""",
            // iOS Build 34: SOMETHING NEW's switch, off here
            "somethingNew" to ""","op":"status"""",
            // Build 34's REPORT A PROBLEM: the phone's three fields (none on a host with nothing wired)
            "problemReport" to ""","op":"info"""",
            // Build 35's 24-hour saved request keys & Diagnostics (keeper D5 override)
            "reqKeyKeep" to ""","reqId":"deadbeef01","pub":"${"a".repeat(64)}"""",
            "reqKeyDrop" to ""","reqId":"deadbeef01"""",
            "reqInboxOpen" to ""","ids":[]""",
            "reqInboxClose" to "",
            "betaStep" to ""","step":"app.launch.home","ms":100,"outcome":"ok"""",
            "betaReports" to ""","op":"state"""",
        )
        assertEquals(FoxyBridge.P3_ACTIONS, bodies.keys)
        // and each again with what the page should not send, which must still be a listed answer
        val wrong = mapOf(
            "previewStart" to ""","x":0,"y":0,"w":1,"h":1""",
            "copy" to ""","text":""""", "share" to ""","text":""""", "notify" to ""","kind":"lure"""",
            "openCompany" to ""","which":"evil"""", "seedProtect" to ""","mode":"faceid"""", "seedAdopt" to "",
            "seedCandidateForget" to "", "tapReceiveStart" to ""","payload":"not an offer"""",
            "cardSend" to ""","apdu":"zz"""", "cardBegin" to ""","text":5""", "cardEnd" to ""","error":"x\u0000y"""",
            "tapChange" to ""","body":""""", "inboxAnswer" to ""","answer":5,"status":"x"""",
            "tapSend" to ""","body":""""", "tapChangeKept" to ""","kept":"yes"""", "tapQuote" to ""","body":5""",
            "cardOwnerKey" to ""","key":"04"""", "cardOwnerSign" to ""","key":"0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798","label":"lock","nonce":"000102030405060708090a0b0c0d0e0f","value":""""",
            "inboxClose" to ""","hold":"forever"""", "onionPost" to ""","url":"https://mint.example.com/v1/swap","body":""""",
            "nostrSend" to ""","target":5,"body":""""",
            "torRebuild" to ""","silent":"many"""", "httpsPost" to ""","url":"http://shop.example.com/pay","body":"{}"""",
            "cardSendMany" to ""","apdus":"b030000000"""", "cardOwnerApprove" to ""","label":"load"""", "exportText" to ""","text":"   """",
            "cashuIdPublic" to ""","index":-1""", "cashuIdTag" to ""","peer":"04"""", "cashuIdEphemeral" to ""","id":"$POINT","index":1,"locktime":1""",
            "cashuIdSign" to ""","pieces":[]""", "cashuIdSignUnblinded" to ""","secrets":"x"""", "cashuIdInboxOpen" to ""","ids":"x","any":5""",
            "cashuIdCopiesOpen" to ""","since":true""",
            "cardMailLook" to ""","asks":[{"secrets":["${"11".repeat(32)}"],"since":0}]""",
            "onionOpen" to ""","url":"http://x.onion/","warm":"ZZ"""", "onionDrop" to ""","warm":5""",
            "mintQuoteSubscribe" to ""","url":"http://mint.minibits.cash","quote":"q\"x"""", "mintQuoteUnsubscribe" to ""","quote":5""",
            "somethingNew" to ""","op":"always"""",
            "problemReport" to ""","op":"send","body":"[1]"""",
        )
        for (round in listOf(bodies, wrong)) {
            for ((name, extra) in round) {
                host.evaluated.clear()
                send("""{"action":"$name","id":"r"$extra}""")
                val entry = entries.single { it["name"] == name }
                @Suppress("UNCHECKED_CAST")
                val reply = entry["reply"] as Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val errors = reply["errors"] as List<String>
                assertEquals("$name ($extra) answered once", 1, replies().size)
                val r = replies().single()
                assertTrue("$name: exactly one of text and error", (r.second == null) != (r.third == null))
                if (r.third != null) {
                    assertTrue("$name: \"${r.third}\" is not in the contract's errors $errors", listed(r.third!!, errors))
                    continue
                }
                when (reply["format"]) {
                    "text" -> {
                        @Suppress("UNCHECKED_CAST")
                        val values = reply["values"] as List<String>?
                        if (values != null) assertTrue("$name: \"${r.second}\" is not in $values", r.second in values)
                    }
                    "json" -> {
                        @Suppress("UNCHECKED_CAST")
                        val fields = ((reply["json"] as Map<String, Any?>)["fields"] as Map<String, Any?>).keys
                        @Suppress("UNCHECKED_CAST")
                        val got = Json.parse(r.second!!) as Map<String, Any?>
                        assertTrue("$name: ${got.keys} not within $fields", fields.containsAll(got.keys))
                    }
                }
            }
        }
    }

    @Test
    fun withNoTorEachP2ActionAnswersAsP1Did() {
        val p2 = entries.filter { it["kind"] == "action" && it["phase"] == "P2" }
        for ((n, e) in p2.withIndex()) {
            val name = e["name"] as String
            @Suppress("UNCHECKED_CAST")
            val p1 = e["p1"] as Map<String, Any?>
            host.evaluated.clear()
            send("""{"action":"$name","id":"n$n","on":true,"url":"https://mint.example.com","method":"GET","hosts":["a.b"]}""")
            val r = replies().single()
            assertEquals(name, "n$n", r.first)
            assertEquals(name, p1["error"], r.third)
            val want = p1["text"] as String? ?: continue
            val got = r.second!!
            // the snapshot is the same object, its keys written in another order
            if (want.startsWith("{")) assertEquals(name, Json.parse(want), Json.parse(got)) else assertEquals(name, want, got)
        }
    }

    @Test
    fun eachLaterStubAnswersTheContractsTextOrErrorExactly() {
        val stubs = entries.filter { it["kind"] == "action" && it["p1"] != null && it["phase"] !in served }
        assertEquals(2 + BUILD_26_LATER.size + D7A0_LATER.size + B34_LATER.size, stubs.size)
        for ((n, e) in stubs.withIndex()) {
            val name = e["name"] as String
            @Suppress("UNCHECKED_CAST")
            val p1 = e["p1"] as Map<String, Any?>
            host.evaluated.clear()
            send("""{"action":"$name","id":"s$n","on":true,"url":"https://mint.example","method":"GET","hosts":["a.b"]}""")
            assertEquals(name, listOf(Triple("s$n", p1["text"] as String?, p1["error"] as String?)), replies())
        }
    }

    @Test
    fun newnymIsPushedToThePageAsIosPushesIt() {
        host.evaluated.clear()
        bridge.pushNewCircuits()
        assertEquals(listOf("window.FoxyWallet && window.FoxyWallet._newCircuits && window.FoxyWallet._newCircuits()"), host.evaluated)
        val e = entries.single { it["name"] == "_newCircuits" }
        assertEquals("the contract's target is the one evaluated", e["target"], host.evaluated.single())
    }

    @Test
    fun aLaterPhasesActionIsUnknown() {
        // narrowed in P3: the later actions are now the LATER phase's only (seedShow, which this asked before, is served);
        // narrowed again in ENG-656: bluetoothAsk is P3, answered "unsupported" with its push (BluetoothAskTest),
        // and tapReceiveStart and tapReceiveStop are P3, answered as an iPhone without Bluetooth answers (TapReceiveTest);
        // and in ENG-666: cardOwnerKey, cardOwnerSign and cardTime are P3, answered as iOS answers them (CardBridgeTest; cardTime gone with Build 26);
        // and in ENG-667: the card session (cardBegin, cardSend, cardSay, cardAgain, cardEnd) is P3 (CardSessionTest);
        // and in ENG-670: tap to pay's receiving side is P3 (TapBridgeTest);
        // and in ENG-671: the payer's side is P3 too (TapPayBridgeTest);
        // and in ENG-672: inboxOpen, inboxClose and onionPost are P3 (DeliveryBridgeTest);
        // and in ENG-677: nostrSend is P3 (DeliveryNostrTest): no LATER action is left without a stub.
        // Named one by one, so a later action that stops being unknown has to be taken off here by hand,
        // and one added to the contract without a stub has to be named here.
        val later = entries.filter { it["kind"] == "action" && it["phase"] !in served && it["p1"] == null }.map { it["name"] as String }
        assertEquals(emptySet<String>(), later.toSet())
        assertEquals(0, later.size)
        for (name in listOf("inboxOpen", "inboxClose", "inboxAnswer", "onionPost", "nostrSend")) assertFalse("$name is no longer unknown", later.contains(name))
        assertFalse("bluetoothAsk is no longer unknown", later.contains("bluetoothAsk"))
        assertFalse("tapReceiveStart is no longer unknown", later.contains("tapReceiveStart"))
        assertFalse("tapReceiveStop is no longer unknown", later.contains("tapReceiveStop"))
        for (name in listOf("cardOwnerKey", "cardOwnerSign")) assertFalse("$name is no longer unknown", later.contains(name))
        for (name in CardBridge.ACTIONS) assertFalse("$name is no longer unknown (ENG-667)", later.contains(name))
        for (name in TapBridge.ACTIONS) assertFalse("$name is no longer unknown", later.contains(name))
        for (name in listOf("tapPayStart", "tapPayStop", "tapSend", "tapChangeKept", "tapQuote")) {
            assertFalse("$name is no longer unknown (ENG-671)", later.contains(name))
        }
        assertTrue(later.none { it in FoxyBridge.P3_ACTIONS })
        for (name in later) {
            host.evaluated.clear()
            send("""{"action":"$name","id":"u1"}""")
            assertEquals(name, listOf(Triple("u1", null, "Unknown action: $name")), replies())
        }
        host.evaluated.clear()
        // inboxOpen, asked here until ENG-672 served it, then nostrSend until ENG-677 did; no LATER action is
        // left unstubbed, so an action outside the contract altogether (and with a field) must still be unknown
        val outside = "nostrRelayList"
        assertTrue("$outside is not in the contract", entries.none { it["name"] == outside })
        assertFalse(outside in FoxyBridge.P1_ACTIONS || outside in FoxyBridge.P2_ACTIONS || outside in FoxyBridge.P3_ACTIONS)
        send("""{"action":"$outside","id":"x","verify":true}""")
        assertEquals(listOf(Triple("x", null, "Unknown action: $outside")), replies())
    }

    @Test
    fun usernameEmptyNonObjectsAndHapticsGetNoReply() {
        for (message in listOf("""{"username":"satoshi"}""", "{}", "[]", "\"seedStatus\"", "5", "null", "not json",
            """{"action":"seedStatus"}""", """{"id":"1"}""", """{"action":5,"id":"1"}""", """{"action":"seedStatus","id":1}""",
            """[{"action":"seedStatus","id":"1"}]""")) {
            host.evaluated.clear()
            send(message)
            assertEquals(message, emptyList<String>(), host.evaluated)
        }
        host.evaluated.clear()
        send("""{"haptic":"success","action":"seedStatus","id":"h1"}""")
        assertEquals("a haptic message runs no action", emptyList<String>(), host.evaluated)
        assertEquals(listOf("success"), host.haptics)
    }

    @Test
    fun theP1ActionsOfTheContractAnswer() {
        for ((n, action) in FoxyBridge.P1_ACTIONS.withIndex()) {
            host.evaluated.clear()
            send("""{"action":"$action","id":"p$n"}""")
            val r = replies()
            assertEquals(action, 1, r.size)
            assertEquals("p$n", r[0].first)
            assertTrue("$action: exactly one of text and error", (r[0].second == null) != (r[0].third == null))
            assertTrue("$action is not unknown", r[0].third?.startsWith("Unknown action") != true)
        }
    }

    @Test
    fun theSmallP1ActionsAnswerAsTheContractSays() {
        send("""{"action":"covered","id":"c1"}""")
        send("""{"action":"awake","id":"a1","on":true}""")
        send("""{"action":"isDebug","id":"d1"}""")
        send("""{"action":"log","id":"l1","text":"[foxy] hello"}""")
        send("""{"action":"fieldLogClear","id":"f1"}""")
        assertEquals(listOf(Triple("c1", "ok", null), Triple("a1", "ok", null), Triple("d1", "no", null), Triple("l1", "ok", null),
            Triple("f1", "ok", null)), replies())
        assertEquals(1, host.coveredCount)
        assertEquals(true, host.awake)
        host.evaluated.clear()
        send("""{"action":"fieldLog","id":"g1","bad":false}""")
        val text = replies().single().second!!
        assertTrue(text.startsWith("[") && text.contains("the log was cleared"))
    }
}
