package io.islandbitcoin.foxy.notify

import io.islandbitcoin.foxy.bridge.PlatformRules

/**
 * A system question left behind in Foxy's task (the keeper's rule, 2026-12-12): a cold launch never pays for one of Foxy's
 * questions, and a question left unanswered is not put to the person again at the next launch, only at the next step that
 * needs it. Foxy asks three, each from MainActivity's own launchers ([Question]): the camera (a scan, the live pane), the
 * notifications (SOMETHING NEW's first home screen and its switch, docs/NOTIFICATIONS.md) and Bluetooth (tap to pay: APPROVE
 * on Foxy's own question, the receive screen, home's listen). CardTapActivity asks none: it finishes in onCreate, and the
 * page it starts is MainActivity, which this rule covers whoever started it.
 *
 * Android asks with the permission controller's GrantPermissionsActivity, started for a result in Foxy's own task, over
 * MainActivity. Left up when the person leaves Foxy, it stays in that task, and two launches meet it again (seen on the
 * emulator, API 36, for each of the three):
 *  - Foxy's activity removed under it (Settings' Force stop, a crash): the task keeps the question as its base, and every
 *    later launch starts MainActivity on top of it, about 100 ms slower each time (TotalTime 1,040 against 906), for as long
 *    as the task lasts. MainActivity is then not its task's root: [Act.FRESH_TASK], once (the [CLEANED] extra), starts it again
 *    in a task cleared of everything (FLAG_ACTIVITY_CLEAR_TASK), and the launches after are clean.
 *  - The process killed in the background and Foxy brought back from Recents: the system restores the question over the
 *    restored MainActivity. The activity saved [OPEN] while one was up ([up]): [Act.CLEAR_ABOVE] starts MainActivity over
 *    itself (singleTask, FLAG_ACTIVITY_CLEAR_TOP), which finishes the question. The page that asked is gone with the
 *    process, so its answer had nowhere to go.
 * Foxy's icon in the launcher needs nothing: singleTask brings the task back cleared down to MainActivity, the question
 * finished unanswered.
 *
 * Unanswered (the request cancelled, its grant results empty: [answer] null) is a question not answered, never a refusal:
 * Android keeps the permission undecided, so the next step that needs it asks again, and only such a step: nothing that
 * starts by itself puts a question up (tap's listen and a receiver made again when Foxy is back say `denied` and ask
 * nothing; the receive screen's TAP and APPROVE ask). It is logged ("the <question> question went unanswered").
 *
 * One question at a time ([OneAtATime]): Android answers a second request at once, empty, while another is on screen
 * (the first home screen's notification ask meeting a Bluetooth ask), which would read as unanswered though nobody saw
 * it; so a second question waits for the first to be answered, and is put then.
 */
object QuestionLeft {
    /** In MainActivity's saved state: one of Foxy's questions was up when it was saved. */
    const val OPEN = "foxy.question.open"

    /** In MainActivity's saved state, with [OPEN]: which ([names]), for the log. */
    const val WHICH = "foxy.question.which"

    /**
     * On the intent of [Act.FRESH_TASK]'s start: the task was cleared once already for this launch. Its value is [cleanedPass],
     * which only this process knows (outside audit #3, M7): MainActivity is exported, as the launcher's, and another app's
     * `true` no longer stops the cleaning.
     */
    const val CLEANED = "foxy.question.cleaned"

    /** This process's word for [CLEANED]: 128 random bits, made with the process, never written anywhere or sent. */
    val cleanedPass: String = java.security.SecureRandom().let { r -> ByteArray(16).also(r::nextBytes) }.joinToString("") { "%02x".format(it) }

    /** Whether [CLEANED]'s value is this process's [cleanedPass]. */
    fun cleaned(value: String?): Boolean =
        value != null && java.security.MessageDigest.isEqual(value.toByteArray(Charsets.UTF_8), cleanedPass.toByteArray(Charsets.UTF_8))

    /**
     * What [Act.FRESH_TASK]'s start carries of the intent it came with (outside audit #3, M7): a fresh explicit intent, never a
     * copy of the caller's (its flags, data, clip data and extras), with only what MainActivity reads. A card tap's two extras
     * ([io.islandbitcoin.foxy.flashcard.CardTapRoute]: only CardTapActivity's, and never from Recents, where they are a replay);
     * in a debug build its `foxy:` deep link and the three test switches ([debugStrings], [debugFlags]). [string] and [flag] read
     * the caller's extras (safely, MainActivity's). [link] is what to send as an ACTION_VIEW's data, or null for a plain launch.
     */
    class Fresh(val link: String?, val strings: Map<String, String>, val flags: Map<String, Boolean>)

    fun fresh(
        debug: Boolean,
        action: String?,
        data: String?,
        fromHistory: Boolean,
        debugStrings: List<String>,
        debugFlags: List<String>,
        string: (String) -> String?,
        flag: (String) -> Boolean,
    ): Fresh {
        val strings = LinkedHashMap<String, String>()
        val flags = LinkedHashMap<String, Boolean>()
        val tap = string(io.islandbitcoin.foxy.flashcard.CardTapRoute.EXTRA)
        if (!fromHistory && io.islandbitcoin.foxy.flashcard.CardTapRoute.fromFoxy(tap)) {
            strings[io.islandbitcoin.foxy.flashcard.CardTapRoute.EXTRA] = tap!!
            string(io.islandbitcoin.foxy.flashcard.CardTapRoute.TAG_EXTRA)?.let { strings[io.islandbitcoin.foxy.flashcard.CardTapRoute.TAG_EXTRA] = it }
        }
        var link: String? = null
        if (debug) {
            if (action == VIEW && data != null && data.startsWith("foxy:", ignoreCase = true)) link = data
            for (k in debugStrings) string(k)?.let { strings[k] = it }
            for (k in debugFlags) if (flag(k)) flags[k] = true
        }
        return Fresh(link, strings, flags)
    }

    private const val VIEW = "android.intent.action.VIEW"

    enum class Act { NONE, CLEAR_ABOVE, FRESH_TASK }

    /** Foxy's system questions, each asked through one of MainActivity's launchers. */
    enum class Question(val key: String) { CAMERA("camera"), NOTIFICATIONS("notifications"), BLUETOOTH("bluetooth") }

    /** What MainActivity's onCreate does about a question left in its task, whichever question it was. */
    fun atCreate(taskRoot: Boolean, restored: Boolean, questionWasOpen: Boolean, cleanedAlready: Boolean): Act = when {
        !taskRoot && !cleanedAlready -> Act.FRESH_TASK
        restored && questionWasOpen -> Act.CLEAR_ABOVE
        else -> Act.NONE
    }

    /** The questions up now (someone waiting on each launcher), saved as [OPEN] when there is any. */
    fun up(camera: Boolean, notifications: Boolean, bluetooth: Boolean): List<Question> =
        Question.values().filter {
            when (it) {
                Question.CAMERA -> camera
                Question.NOTIFICATIONS -> notifications
                Question.BLUETOOTH -> bluetooth
            }
        }

    fun names(questions: List<Question>): String = questions.joinToString(",") { it.key }

    /** RequestMultiplePermissions' result: granted, refused, or null when nobody answered (cancelled or interrupted: empty). */
    fun answer(result: Map<String, Boolean>): Boolean? = if (result.isEmpty()) null else result.values.all { it }

    /** A scan's camera answer: none to open the camera on, refused ([PlatformRules.CAMERA_DENIED]) or unanswered (cancelled). */
    fun cameraRefusal(answer: Boolean?): String? = when (answer) {
        true -> null
        false -> PlatformRules.CAMERA_DENIED
        null -> PlatformRules.SCAN_CANCELLED
    }

    /**
     * Foxy's questions, one on screen at a time: [ask] puts it up now, or once the one up is answered ([answered]); then
     * the next waiting is put. Main thread.
     */
    class OneAtATime {
        private var up: Question? = null
        private val waiting = ArrayDeque<Triple<Question, ((RuntimeException) -> Unit)?, () -> Unit>>()

        /** The question on screen, if any. */
        val showing: Question? get() = up

        /**
         * [failed]: a [launch] that throws, now or when its turn comes after another's answer (outside audit #3, M7): whoever
         * waits on the question is answered there, and the throw goes no further. Without it the throw goes on to the caller.
         */
        fun ask(q: Question, failed: ((RuntimeException) -> Unit)? = null, launch: () -> Unit) {
            if (up != null) {
                waiting.addLast(Triple(q, failed, launch))
                return
            }
            up = q
            // (review L1) a launch that throws never leaves its question "up": the next one waiting still goes up
            try {
                launch()
            } catch (e: RuntimeException) {
                if (up == q) up = null
                failed?.invoke(e)
                if (up == null) waiting.removeFirstOrNull()?.let { ask(it.first, it.second, it.third) }
                if (failed == null) throw e
            }
        }

        /** [q]'s answer came back (a restored activity's too, with nothing up here): the next question waiting goes up. */
        fun answered(q: Question) {
            if (up == q) up = null
            if (up != null) return
            val next = waiting.removeFirstOrNull() ?: return
            ask(next.first, next.second, next.third)
        }
    }
}
