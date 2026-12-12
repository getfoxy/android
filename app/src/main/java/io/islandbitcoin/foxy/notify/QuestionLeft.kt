package io.islandbitcoin.foxy.notify

/**
 * A system question left behind in Foxy's task (the keeper's rule, 2026-12-12): a cold launch never pays for the
 * notification question, and a question left unanswered is not put to the person again at the next launch, only at the
 * next step that needs it (iOS asks at the first home screen and when the switch is turned on, docs/NOTIFICATIONS.md).
 *
 * Android asks POST_NOTIFICATIONS with the permission controller's GrantPermissionsActivity, started for a result in Foxy's
 * own task, over MainActivity. Left up when the person leaves Foxy, it stays in that task, and two launches meet it again
 * (seen on the emulator, API 36):
 *  - Foxy's activity removed under it (Settings' Force stop, a crash): the task keeps the question as its base, and every
 *    later launch starts MainActivity on top of it, about 100 ms slower each time (TotalTime 1,040 against 906), for as long
 *    as the task lasts. MainActivity is then not its task's root: [Act.FRESH_TASK], once (the [CLEANED] extra), starts it again
 *    in a task cleared of everything (FLAG_ACTIVITY_CLEAR_TASK), and the launches after are clean.
 *  - The process killed in the background and Foxy brought back from Recents: the system restores the question over the
 *    restored MainActivity. The activity saved [OPEN] while it was up: [Act.CLEAR_ABOVE] starts MainActivity over itself
 *    (singleTask, FLAG_ACTIVITY_CLEAR_TOP), which finishes the question. The page that asked is gone with the process, so its
 *    answer had nowhere to go.
 * Foxy's icon in the launcher needs nothing: singleTask brings the task back cleared down to MainActivity, the question
 * finished unanswered.
 *
 * Unanswered (the request cancelled, its grant results empty: [answer] null) is a question not answered: Android keeps
 * POST_NOTIFICATIONS undecided, so the next step that needs it (the switch turned on) asks it again. The page's one ask by
 * itself is spent all the same: the page marks it asked before it asks (newFirstAsk), as on iOS.
 */
object QuestionLeft {
    /** In MainActivity's saved state: the notification question was up when it was saved. */
    const val OPEN = "foxy.question.open"

    /** On the intent of [Act.FRESH_TASK]'s start: the task was cleared once already for this launch. */
    const val CLEANED = "foxy.question.cleaned"

    enum class Act { NONE, CLEAR_ABOVE, FRESH_TASK }

    /** What MainActivity's onCreate does about a question left in its task. */
    fun atCreate(taskRoot: Boolean, restored: Boolean, questionWasOpen: Boolean, cleanedAlready: Boolean): Act = when {
        !taskRoot && !cleanedAlready -> Act.FRESH_TASK
        restored && questionWasOpen -> Act.CLEAR_ABOVE
        else -> Act.NONE
    }

    /** RequestMultiplePermissions' result: granted, refused, or null when nobody answered (cancelled or interrupted: empty). */
    fun answer(result: Map<String, Boolean>): Boolean? = if (result.isEmpty()) null else result.values.all { it }
}
