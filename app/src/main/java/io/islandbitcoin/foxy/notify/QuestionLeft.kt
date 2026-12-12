package io.islandbitcoin.foxy.notify

import android.content.Context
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
 * Unanswered (the request cancelled, its grant results empty: [answer] null) is a question not answered: Android keeps the
 * permission undecided, so the next step that needs it asks again. [Record] keeps it, per question: asked and never
 * answered by an earlier run (the process went with it up), or come back empty. What reads it: tap's listen on home and a
 * receiver made again by itself do not put a Bluetooth question left this way up again (TapBluetooth.leftUnanswered); the
 * receive screen's TAP does. The camera and the notification questions are asked only by a step already (a scan, the live
 * pane, the switch; the page's one first ask is marked asked before it is put), so nothing more reads theirs.
 */
object QuestionLeft {
    /** In MainActivity's saved state: one of Foxy's questions was up when it was saved. */
    const val OPEN = "foxy.question.open"

    /** In MainActivity's saved state, with [OPEN]: which ([names]), for the log. */
    const val WHICH = "foxy.question.which"

    /** On the intent of [Act.FRESH_TASK]'s start: the task was cleared once already for this launch. */
    const val CLEANED = "foxy.question.cleaned"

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
     * Which questions were left unanswered, per question, kept across runs: [asked] writes this run's mark, an answer
     * clears it, an empty one writes [UNANSWERED]. A mark from another run is a question that run put and never heard
     * answered.
     */
    class Record(private val store: Store, private val run: String = RUN) {
        interface Store {
            fun get(key: String): String?
            fun put(key: String, value: String)
            fun remove(key: String)
        }

        fun asked(q: Question) = store.put(q.key, run)

        fun answered(q: Question, answer: Boolean?) = if (answer == null) store.put(q.key, UNANSWERED) else store.remove(q.key)

        /** Put and not answered: by an earlier run, or empty in this one. Not one up now in this run. */
        fun left(q: Question): Boolean {
            val mark = store.get(q.key) ?: return false
            return mark != run
        }
    }

    const val UNANSWERED = "unanswered"

    /** This process's mark: a question asked by it and still up is not "left". Made only when a question is near, never at launch. */
    private val RUN: String by lazy { java.util.UUID.randomUUID().toString() }

    /** Where the record is kept: a small preferences file of its own (no backup), read only when a question is near. */
    private const val PREFS = "foxy.questions"

    fun record(context: Context): Record {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Record(object : Record.Store {
            override fun get(key: String): String? = prefs.getString(key, null)
            override fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()
            override fun remove(key: String) = prefs.edit().remove(key).apply()
        })
    }
}
