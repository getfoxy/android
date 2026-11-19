package io.islandbitcoin.foxy.webstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The old store's scripts as `evaluateJavascript` takes them, and the export's answer as the launch reads it (OldStore). */
class OldStoreTest {

    @Test
    fun aScriptIsOneExpressionWithItsArgumentsAsVariables() {
        val js = OldStore.invocation("return { a: markKey, b: legacyKeys, c: keptSchema };", OldStore.arguments() + ("items" to listOf(listOf("k", "</script>\u2028"))))
        assertTrue(js.startsWith("(function () {\n"))
        assertTrue(js.endsWith("})()"))
        assertTrue(js.contains("var markKey = \"foxy-store-mark\";"))
        assertTrue(js.contains("var legacyKeys = [\"foxy.seed.v1\",\"foxy.seed.v1.toPhone\"];"))
        assertTrue("only the words are words", js.contains("var wordsKey = \"foxy.seed.v1\";"))
        assertTrue(js.contains("var keptSchema = null;"))
        assertTrue(js.contains("var followKey = \"foxy.follow\";"))
        assertTrue(js.contains("var live = \"live \";"))
        assertFalse("no argument can close a tag or a line", js.contains("</script>") || js.contains("\u2028"))
        assertTrue(js.contains("\\u003c/script\\u003e\\u2028"))
    }

    @Test
    fun theExportsAnswerIsWhatTheLaunchDecidesOn() {
        val (old, items) = OldStore.exported(mapOf(
            "items" to listOf(listOf("foxy.cashu.proofs.https://m", "[]"), listOf("foxy.a", "1"), listOf("bad"), listOf("foxy.n", null)),
            "tombstone" to true, "follow" to "live ", "schemaKept" to true, "reserveKept" to true, "legacyWords" to false, "cleared" to false,
        ))
        assertEquals(listOf("foxy.cashu.proofs.https://m" to "[]", "foxy.a" to "1"), items)
        assertEquals(StoreStages.Old(tombstone = true, follow = "live ", schemaKept = true, reserveKept = true, money = true), old)
        val (words, _) = OldStore.exported(mapOf("items" to emptyList<Any>(), "legacyWords" to true))
        assertTrue("words an old install kept are money", words.money)
        assertFalse(OldStore.exported(mapOf("items" to listOf(listOf("foxy.intro.seen", "1")))).first.money)
    }

    @Test
    fun moneyIsAPileTheLogOrTheWords() {
        for (k in listOf("foxy.cashu.proofs", "foxy.cashu.proofs.https://m", "foxy.cashu.log", "foxy.seed.v1")) assertTrue(k, OldStore.isMoney(k))
        for (k in listOf("foxy.cashu.proofsx", "foxy.cashu.logs", "foxy.intro.seen", "foxy.seed.v1.toPhone")) assertFalse(k, OldStore.isMoney(k))
    }

    @Test
    fun anAnswerIsTheReturnedObjectOrAFailure() {
        assertEquals(mapOf("a" to 1.0), OldStore.answer("{\"a\":1}").getOrThrow())
        assertTrue(OldStore.answer("null").isFailure)
        assertTrue(OldStore.answer(null).isFailure)
        assertTrue(OldStore.answer("{").isFailure)
    }

    @Test
    fun theScriptsUseOnlyTheArgumentsTheyAreGiven() {
        val names = OldStore.arguments().keys + "items"
        for (script in listOf(OldStore.EXPORT, OldStore.OFFER, OldStore.REFOLLOW, OldStore.CLEAR, OldStore.SPARE_STALE, OldStore.MARK_STALE)) {
            for (word in listOf("tombstoneKey", "followKey", "markKey")) {
                if (script.contains(word)) assertTrue(word in names)
            }
            assertFalse("a script never names a store key outright", script.contains("foxy."))
        }
    }

    /**
     * What evaluateJavascript hands back for an [OldStore.evaluated] script: one
     * JSON string whose text is the page's own JSON.stringify of the answer, so
     * a lone surrogate arrives as its escape and is read back as the code unit.
     */
    @Test
    fun anAnswerCrossesAsOneStringAndALoneSurrogateSurvives() {
        val text = OldStore.evaluated(OldStore.EXPORT, OldStore.arguments())
        assertTrue(text.startsWith("JSON.stringify((function () {"))
        assertTrue(text.endsWith("})())"))
        // the WebView's answer: the JSON text of the string JSON.stringify made
        val fromPage = "{\"items\":[[\"foxy.k\",\"x\\ud800\"]],\"tombstone\":false}"
        val answer = OldStore.answerOfEvaluated(io.islandbitcoin.foxy.bridge.Json.quote(fromPage)).getOrThrow()
        val item = (answer["items"] as List<*>)[0] as List<*>
        assertEquals("x\uD800", item[1])
        assertEquals(0xD800, (item[1] as String)[1].code)
        assertTrue(OldStore.answerOfEvaluated("null").isFailure)
        assertTrue("an object straight from the WebView is not the string asked for", OldStore.answerOfEvaluated(fromPage).isFailure)
    }
}
