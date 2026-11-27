package io.islandbitcoin.foxy.seed

/**
 * A seed screen's one answer to the queue (SeedScreenActivity): the one its own finish gave, given once the screen is
 * gone. A screen finished some other way (the system finishing it, its task removed: `isFinishing` already true at its
 * stop, so its close never ran) gave none, and the queue waited on it for good, every later seed screen and the page's
 * answer with it (FOXY-MED-93). Gone with no answer given, it is asked for its close's, the answer its back button gives.
 * Main thread only.
 */
class OneAnswer {
    private var answer: (() -> Unit)? = null
    private var answered = false

    /** Whether an answer was set, or already given. */
    val given: Boolean get() = answer != null || answered

    /** The answer the screen's finish gives: only the first counts. False when one was set already. */
    fun set(a: () -> Unit): Boolean {
        if (given) return false
        answer = a
        return true
    }

    /**
     * The screen is gone: its answer, once. With none set, `close` (null for a screen that never showed anything, which
     * owes none) is asked to set one first.
     */
    fun gone(close: (() -> Unit)?) {
        if (answered) return
        if (answer == null) close?.invoke()
        answered = true
        val a = answer
        answer = null
        a?.invoke()
    }
}
