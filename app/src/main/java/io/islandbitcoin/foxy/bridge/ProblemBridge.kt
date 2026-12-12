package io.islandbitcoin.foxy.bridge

import io.islandbitcoin.foxy.debug.HelpTeam
import io.islandbitcoin.foxy.debug.OnionSpacing
import io.islandbitcoin.foxy.debug.ProblemReports
import io.islandbitcoin.foxy.debug.ReplyWatches
import io.islandbitcoin.foxy.network.OnionPost
import java.util.concurrent.Executor

/** What REPORT A PROBLEM uses beyond the page ([ProblemBridge]): Tor's post, Tor's control link and the phone's facts. */
class ProblemEnvironment(
    /** A beta build (BuildConfig.BETA): always may send; any other build only while ProblemReports.ALLOW_ON_APP_STORE. */
    val isBeta: Boolean,
    /** The beta collector's address ([ProblemReports.destination]); its path is made /p, /q and /a. */
    val destination: () -> String,
    /**
     * One [OnionPost.send], over Tor alone: `done` from any thread. The [OnionPost.Handle] where it went to Tor, null where
     * it was answered at once.
     */
    val post: (url: String, body: ByteArray, circuit: String, timeoutMs: Long, answerMs: Long, done: (OnionPost.Result) -> Unit) -> OnionPost.Handle?,
    /** Close every circuit Tor made for this SOCKS login (Tor.closeCircuits). */
    val closeCircuits: (login: String) -> Unit,
    /** `info`'s three fields: {"build","ios","phone"} ([io.islandbitcoin.foxy.debug.ProblemFacts.info]). */
    val info: () -> Map<String, String>,
    /** `facts`: the phone's facts as JSON ([io.islandbitcoin.foxy.debug.ProblemFacts.json]). Off the main thread. */
    val facts: () -> String,
    /** Where the check and the proofs of work run, off the main thread. */
    val worker: Executor,
    /** The two minutes kept between a lookup and a beta batch (one per process). */
    val spacing: OnionSpacing = OnionSpacing.shared,
    /** The screens' watches (one per process, as iOS's static). */
    val watches: ReplyWatches = SHARED_WATCHES,
    /** The wall clock in ms (the lookups' hour and the spacing). */
    val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        val SHARED_WATCHES = ReplyWatches()

        /** A host with nothing wired: no Tor, so nothing goes; `info` and `facts` say nothing of the phone. */
        fun none(): ProblemEnvironment = ProblemEnvironment(
            isBeta = false,
            destination = { ProblemReports.BETA_DESTINATION },
            post = { _, _, _, _, _, done ->
                done(OnionPost.Result.Failed(OnionPost.Failure.NoTor))
                null
            },
            closeCircuits = {},
            info = { emptyMap() },
            facts = { "{}" },
            worker = Executor { it.run() },
            spacing = OnionSpacing(),
            watches = ReplyWatches(),
        )
    }
}

/**
 * `problemReport` (iOS Builds 33 and 34, Foxy/Bridge/FoxyBridge+Problem.swift at fe25a351; docs/BRIDGE.md). `op`:
 *   - `info`: {build, ios, phone} for the report's app line (Android's own: its build number, Android's major version, the
 *     emulator's "simulator" or the model), nothing else;
 *   - `facts`: the phone's facts a help request may ask for, each from a fixed list, rounded;
 *   - `send`: `{body}`, the exact text the person saw on WHAT'S SENT, checked again here ([ProblemReports.check], off the
 *     main thread) and posted over Tor to the collector's onion, path /p, on a circuit of its own, only while Foxy is in
 *     front. Answers the collector's status;
 *   - `reply`: `{key, case}`, one case's reply secret and its proof of work, posted alone to /q, never logged. With
 *     `watch` (16 hex), a screen's watch of one case: every lookup of that visit on one circuit bound to that case
 *     ([ReplyWatches]), and not sent once money moves or a card sheet is up;
 *   - `replyEnd`: `{watch}`, that screen went: its lookup in flight stopped, nothing more on its name, its circuits closed;
 *   - `answer`: `{key, case, body}`, the person's APPROVE or DENY, sealed to the team's inbox keys and posted to /a.
 * Tor only: with no Tor, nothing goes, and the page says so ([OnionPost]).
 */
class ProblemBridge(
    private val env: ProblemEnvironment,
    private val host: PageHost,
    private val resolve: (id: String, text: String?, error: String?) -> Unit,
    /** Money moving over Tor now (FoxyBridge.moneyInFlight: a swap, melt, mint, restore or payment not yet answered). */
    private val moneyOut: () -> Boolean,
    /** A card sheet up now (the card session, CardBridge.open). */
    private val cardUp: () -> Boolean,
) {
    companion object {
        const val ACTION = "problemReport"

        const val CANNOT = "Reports cannot be sent from this build."
        const val NOT_A_KEY = "That is not a case's key."
        const val NO_ANSWER = "Our server did not answer."
        const val ANSWERS_CANNOT = "Answers to the team cannot be sent from this build yet."
        const val UNKNOWN = "Unknown problemReport step."

        /** How long a post has to reach the collector and send, then for its answer (iOS: 60 s and 30 s). */
        const val TIMEOUT_MS = 60_000L
        const val ANSWER_MS = 30_000L

        /**
         * (iOS audit M4) An answer's failure as the page reads it (08s-help.js HELP_MAYBE_SENT): a time out before the answer
         * went says it could not be reached, so the person may send it again; only one that may have arrived reads as maybe
         * sent.
         */
        fun answerFailureText(failure: OnionPost.Failure): String =
            if (failure == OnionPost.Failure.TimedOut) HelpTeam.ANSWER_NOT_REACHED else failure.serviceText
    }

    /**
     * The watches' lookups in flight, by the page's request id, each with its watch and its post (iOS dd1cdc61, outside audit
     * #2 Medium #5a): two lookups of one watch in flight at once are both stopped when its screen goes, and each answer
     * clears only its own entry. Main thread.
     */
    private class InFlight(val watch: String, val handle: OnionPost.Handle)
    private val replyInFlight = HashMap<String, InFlight>()

    fun handle(id: String, body: Map<String, Any?>) {
        when (body["op"] as? String) {
            "info" -> resolve(id, Json.write(env.info()), null)
            // (outside audit #3, LOW) the phone's facts go to a report or an answer only: none on a build that sends neither
            "facts" -> if (!ProblemReports.maySend(env.isBeta)) resolve(id, null, CANNOT) else env.worker.execute {
                val text = try {
                    env.facts()
                } catch (e: RuntimeException) {
                    "{}"
                }
                resolve(id, text, null)
            }
            "send" -> send(id, body)
            "reply" -> reply(id, body)
            "replyEnd" -> replyEnd(id, body)
            "answer" -> answer(id, body)
            else -> resolve(id, null, UNKNOWN)
        }
    }

    private fun send(id: String, body: Map<String, Any?>) {
        if (!ProblemReports.maySend(env.isBeta)) return resolve(id, null, CANNOT)
        val report = (body["body"] as? String ?: "").toByteArray(Charsets.UTF_8)
        // (iOS audit review R5) the check off the main thread: tens of milliseconds on a large report
        env.worker.execute {
            val why = ProblemReports.check(report)
            host.post { sendChecked(id, report, why) }
        }
    }

    /** `send`, once the report was checked (`why`, null where it may go). Main thread. */
    private fun sendChecked(id: String, report: ByteArray, why: String?) {
        if (why != null) return resolve(id, null, "This report could not be sent ($why).")
        val url = ProblemReports.destinationURL(env.destination()) ?: return resolve(id, null, CANNOT)
        // (iOS audit review R1) only while Foxy is in front: never from the background or with the door shut
        if (!host.inFront()) return resolve(id, null, ProblemReports.REPORT_AWAY)
        // (iOS audit H7) never within two minutes of a beta batch, either side (none on Android: D5, so this always goes)
        val claim = env.spacing.claimMark(env.now())
        val wait = env.spacing.reportClaim(claim.at)
        if (wait > 0) return resolve(id, null, ProblemReports.reportNotYet(wait))
        val handle = env.post(url, report, ProblemReports.circuitName("problem-"), TIMEOUT_MS, ANSWER_MS) { result ->
            when (result) {
                is OnionPost.Result.Done -> resolve(id, result.status.toString(), null)
                is OnionPost.Result.Failed -> resolve(id, null, result.failure.serviceText)
            }
        }
        // (outside audit #3, M11) Tor never took it (answered at once): the claim given back, so it holds no batch back
        if (handle == null) env.spacing.giveBack(claim)
    }

    private fun reply(id: String, body: Map<String, Any?>) {
        // the case's secret, to its own lookup and nowhere else; never logged
        if (!ProblemReports.maySend(env.isBeta)) return resolve(id, null, CANNOT)
        val key = body["key"] as? String ?: ""
        if (!ProblemReports.isKey(key)) return resolve(id, null, NOT_A_KEY)
        // the case it is, to hold a signed message of the team's to it (HelpTeam.readAnswer); never sent
        val caseCode = body["case"] as? String ?: ""
        val url = ProblemReports.replyURL(env.destination()) ?: return resolve(id, null, CANNOT)
        // a screen's watch names its visit: every lookup of that visit on one circuit, bound to one case
        val watch = body["watch"] as? String ?: ""
        val circuit = if (watch.isNotEmpty()) {
            env.watches.circuit(watch, caseCode) ?: return resolve(id, null, ProblemReports.REPLY_WATCH_ENDED)
        } else {
            ProblemReports.circuitName("reply-")
        }
        val hour = ProblemReports.lookupHour(env.now())
        // the lookup's proof of work (M2), off the main thread: a fraction of a second
        env.worker.execute {
            val lookup = ProblemReports.replyLookup(key, hour, env.isBeta)
            host.post {
                if (lookup == null) return@post resolve(id, null, NOT_A_KEY)
                // a watch's lookup not yet sent when money starts moving, a card sheet comes up or the screen went: not sent
                if (watch.isNotEmpty() && !env.watches.mayPost(watch, moneyOut(), cardUp())) {
                    return@post resolve(id, null, ProblemReports.REPLY_WATCH_ENDED)
                }
                // (outside audit #3, AND-H3) only while Foxy is in front, asked right before the post: none from the background
                if (!host.inFront()) return@post resolve(id, null, ProblemReports.REPLY_WATCH_ENDED)
                /* (iOS dd1cdc61, Medium #5b) the spacing is claimed only now, right before the post: a lookup refused above, or
                 * one whose proof of work found no key, notes nothing and holds no beta batch back */
                val claim = env.spacing.claimMark(env.now())
                if (!env.spacing.replyClaim(claim.at)) return@post resolve(id, null, ProblemReports.REPLY_NOT_NOW)
                var kept = false
                var finished = false
                val handle = env.post(url, lookup, circuit, TIMEOUT_MS, ANSWER_MS) { result ->
                    host.post {
                        finished = true
                        // (Medium #5a) its own entry only; one already taken by `replyEnd` was told the page as ended
                        if (kept && replyInFlight.remove(id) == null) return@post
                        replyAnswered(id, key, caseCode, result)
                    }
                }
                // (outside audit #3, M11) Tor never took it (answered at once): the claim given back
                if (handle == null) env.spacing.giveBack(claim)
                if (watch.isNotEmpty() && handle != null && !finished) {
                    replyInFlight[id] = InFlight(watch, handle)
                    kept = true
                }
            }
        }
    }

    /**
     * A lookup's answer, as the page reads it: the collector's reply (checked: HelpTeam.readAnswer, a signature check, on the
     * worker: review L1 of p3), or why not.
     */
    private fun replyAnswered(id: String, key: String, caseCode: String, result: OnionPost.Result) {
        when (result) {
            is OnionPost.Result.Done -> env.worker.execute {
                val raw = ProblemReports.replyAnswer(result.status, result.body)
                val text = raw?.let { HelpTeam.readAnswer(it, key, caseCode) }
                if (text != null) resolve(id, text, null) else resolve(id, null, NO_ANSWER)
            }
            is OnionPost.Result.Failed -> resolve(id, null, result.failure.serviceText)
        }
    }

    /**
     * The screen of a watch went: its lookup in flight stopped (told the page as ended, nothing more sent), nothing more
     * posted on its name, and its circuits closed, so a payment that starts now shares Tor with nothing of it.
     */
    private fun replyEnd(id: String, body: Map<String, Any?>) {
        endReplyWatch(body["watch"] as? String ?: "", tellPage = true)
        resolve(id, "ok", null)
    }

    /**
     * The screen of a watch went (`watch`), or the page itself or Foxy's foreground (null: every watch): its lookups in
     * flight stopped (told the page as ended where `tellPage`), nothing more posted on its name, and its circuits closed
     * (iOS dd1cdc61 `endReplyWatch`). Main thread.
     */
    private fun endReplyWatch(watch: String?, tellPage: Boolean) {
        val ending = replyInFlight.filter { watch == null || it.value.watch == watch }
        for ((pending, entry) in ending) {
            replyInFlight.remove(pending)
            entry.handle.stop()
            if (tellPage) resolve(pending, null, ProblemReports.REPLY_WATCH_ENDED)
        }
        val logins = if (watch == null) env.watches.endAll() else listOfNotNull(env.watches.end(watch))
        for (login in logins) env.closeCircuits(login)
    }

    /**
     * (Outside audit #3, AND-H3) The page went or is loading again (`tellPage` false: no one to tell), or Foxy was put away
     * (true: the page is told its lookups ended): every screen's watch ends, its lookups stopped and its circuits closed.
     * Main thread.
     */
    fun closeAll(tellPage: Boolean) = endReplyWatch(null, tellPage)

    private fun answer(id: String, body: Map<String, Any?>) {
        // the person's APPROVE or DENY of a team's request: sealed to the team's inbox keys and posted with the case's secret to /a
        if (!ProblemReports.maySend(env.isBeta)) return resolve(id, null, CANNOT)
        val key = body["key"] as? String ?: ""
        val caseCode = body["case"] as? String ?: ""
        val text = (body["body"] as? String ?: "").toByteArray(Charsets.UTF_8)
        if (!ProblemReports.isKey(key) || !ProblemReports.isCaseCode(caseCode)) return resolve(id, null, NOT_A_KEY)
        val url = if (HelpTeam.INBOX_KEYS.isEmpty()) null else HelpTeam.answerURL(env.destination())
        if (url == null) return resolve(id, null, ANSWERS_CANNOT)
        val hour = ProblemReports.lookupHour(env.now())
        env.worker.execute {
            // (outside audit #3, LOW) the check on the worker, as the report's: tens of milliseconds on a large answer
            HelpTeam.answerCheck(text, caseCode)?.let { why -> return@execute resolve(id, null, "This answer could not be sent ($why).") }
            val post = HelpTeam.answerPost(key, caseCode, text, hour = hour) ?: return@execute resolve(id, null, ANSWERS_CANNOT)
            host.post {
                // (outside audit #3, AND-H3) only while Foxy is in front, asked right before the post
                if (!host.inFront()) return@post resolve(id, null, HelpTeam.ANSWER_AWAY)
                // (outside audit #3, M11) the spacing claimed right before the post, after the proof of work, as a lookup's
                val claim = env.spacing.claimMark(env.now())
                if (!env.spacing.replyClaim(claim.at)) return@post resolve(id, null, ProblemReports.REPLY_NOT_NOW)
                val handle = env.post(url, post, ProblemReports.circuitName("answer-"), TIMEOUT_MS, ANSWER_MS) { result ->
                    when (result) {
                        is OnionPost.Result.Done -> resolve(id, result.status.toString(), null)
                        is OnionPost.Result.Failed -> resolve(id, null, answerFailureText(result.failure))
                    }
                }
                if (handle == null) env.spacing.giveBack(claim)
            }
        }
    }
}
