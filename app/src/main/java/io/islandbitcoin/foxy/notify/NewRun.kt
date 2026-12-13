package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.Json

/**
 * The page's part of SOMETHING NEW's run, as Android's WebView can ask it (iOS calls `newBackground` with
 * callAsyncJavaScript, which Android's WebView does not have): the call is started under a ticket of the run's own, its
 * answer (or that it failed) kept on `window.__foxyNewRun` under that ticket, and read back until it is there or the run's
 * time is up (WebHost.newPage). The answer is read as iOS's `runPage` reads it: at most 64 findings of at most 200
 * characters, `collected` and `quotes` held to 0..64.
 */
object NewRun {
    data class Answer(val found: List<String>, val checks: Int, val cut: Boolean, val collected: Int, val quotes: Int)

    /** The call, started; never throws into the page. `ticket` is 16 hex, `ms` the time it has. */
    fun start(ticket: String, ms: Long): String {
        require(ticket.length == 16 && ticket.all { it in '0'..'9' || it in 'a'..'f' })
        return "(function(){var t='$ticket';var k=function(r){if(window.__foxyNewRun&&window.__foxyNewRun.t===t)window.__foxyNewRun.r=r;};" +
            "window.__foxyNewRun={t:t,r:null};" +
            "try{Promise.resolve(window.FoxyWallet.newBackground({ms:${maxOf(0L, ms)}})).then(function(o){k(JSON.stringify(o||{cut:true}));}," +
            "function(){k('{\"cut\":true}');});}catch(e){k('{\"cut\":true}');}return true;})()"
    }

    /** What is read back: the answer's JSON text under this ticket, or null while there is none. */
    fun result(ticket: String): String {
        require(ticket.length == 16 && ticket.all { it in '0'..'9' || it in 'a'..'f' })
        return "(window.__foxyNewRun&&window.__foxyNewRun.t==='$ticket')?window.__foxyNewRun.r:null"
    }

    /**
     * (outside audit #3 M10) The answer under this ticket let go of, once read or no longer wanted: it can hold quote ids,
     * which alone collect a paid invoice, and nothing else reads it.
     */
    fun clear(ticket: String): String {
        require(ticket.length == 16 && ticket.all { it in '0'..'9' || it in 'a'..'f' })
        return "(function(){if(window.__foxyNewRun&&window.__foxyNewRun.t==='$ticket'){delete window.__foxyNewRun;}return true;})()"
    }

    /** evaluateJavascript's result of [result]: the answer, or null while the page has not answered. */
    fun read(raw: String?): Answer? {
        if (raw == null || raw == "null") return null
        val text = try { Json.parse(raw) as? String } catch (e: Json.Malformed) { null } ?: return Answer(emptyList(), 0, true, 0, 0)
        val o = try { Json.parse(text) as? Map<*, *> } catch (e: Json.Malformed) { null } ?: return Answer(emptyList(), 0, true, 0, 0)
        val found = (o["found"] as? List<*>)?.mapNotNull { (it as? String)?.takeIf { s -> s.length <= 200 } }?.take(64) ?: emptyList()
        fun int(v: Any?, most: Int): Int = ((v as? Double)?.takeIf { it.isFinite() }?.toInt() ?: 0).coerceIn(0, most)
        return Answer(found, int(o["checks"], 10_000), o["cut"] as? Boolean ?: false, int(o["collected"], 64), int(o["quotes"], 64))
    }
}
