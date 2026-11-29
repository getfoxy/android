package io.islandbitcoin.foxy.seed

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import io.islandbitcoin.foxy.FoxyLang
import io.islandbitcoin.foxy.R

/**
 * seedEnter: twelve words typed for a restore, checked against the wordlist and
 * the checksum before they leave this screen (SeedScreens.swift
 * `SeedEnterController`). The answer, once it is gone: the checked phrase, or
 * null when closed. The page is told only a candidate id.
 *
 * The words are typed on Foxy's own keys ([WordKeys], red team A3; the keeper's
 * decision A of 2026-11-13): no system keyboard, and so no keyboard app, ever
 * sees one, learns it or sends it anywhere. A key types only what begins a word
 * on the BIP-39 list, the bar above the keys offers words from the list only,
 * and nothing is pasted or copied: the cells are not text fields at all.
 */
class EnterWordsActivity : SeedScreenActivity() {
    private lateinit var session: SeedScreenHost.Enter
    private val cells = MutableList(SeedEntry.CELLS) { "" }
    private val words = ArrayList<TextView>()
    private val frames = ArrayList<View>()
    private var focused: Int? = 0
    private val keys = HashMap<Char, Button>()
    private lateinit var subtitle: TextView
    private lateinit var note: TextView
    private lateinit var cta: Button
    private lateinit var bar: LinearLayout

    override fun take(): Boolean {
        session = SeedScreenHost.takeEnter() ?: return false
        return true
    }

    override fun build() {
        cta = SeedStyle.primaryButton(this, getString(R.string.seed_look_for_balances))
        cta.setOnClickListener { submit() }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(SeedStyle.dp(this@EnterWordsActivity, 6f), SeedStyle.dp(this@EnterWordsActivity, 6f), SeedStyle.dp(this@EnterWordsActivity, 6f), SeedStyle.dp(this@EnterWordsActivity, 6f))
        }
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bottom.addView(
            HorizontalScrollView(this).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                addView(bar)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SeedStyle.dp(this, 52f)),
        )
        bottom.addView(keyboard())
        bottom.addView(cta)
        val stack = column(root, bottom)
        spaced(stack, SeedStyle.title(this, getString(R.string.seed_restore)), 8f)
        subtitle = SeedStyle.body(this, "")
        val englishNotice = FoxyLang.seedWordsAreEnglishNotice(this)
        spaced(stack, subtitle, if (englishNotice.isNotEmpty()) 10f else 16f)
        if (englishNotice.isNotEmpty()) {
            spaced(stack, SeedStyle.body(this, englishNotice, sizeSp = 15f, color = SeedStyle.ACCENT), 12f)
        }
        spaced(stack, SeedStyle.rule(this), 16f)
        // BIP-39 12-word entry grid stays strictly left-to-right even in RTL locales
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        for (first in 0 until SeedEntry.CELLS step 2) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            row.addView(cell(first), LinearLayout.LayoutParams(0, SeedStyle.dp(this, 54f), 1f))
            val lp = LinearLayout.LayoutParams(0, SeedStyle.dp(this, 54f), 1f)
            lp.marginStart = SeedStyle.dp(this, 9f)
            row.addView(cell(first + 1), lp)
            val rowLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            rowLp.bottomMargin = SeedStyle.dp(this, 9f)
            grid.addView(row, rowLp)
        }
        spaced(stack, grid, 12f)
        note = SeedStyle.body(this, "", sizeSp = 16f, color = SeedStyle.RED)
        stack.addView(note)
        refresh()
    }

    override fun close() {
        clear()
        finish { session.done(null) }
    }

    /** A cell: its number and its word, as the field was drawn; tapped, it is the one the keys type into. */
    private fun cell(i: Int): View {
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(SeedStyle.dp(this@EnterWordsActivity, 13f), 0, SeedStyle.dp(this@EnterWordsActivity, 10f), 0)
            isClickable = true
            contentDescription = getString(R.string.seed_word_label, i + 1)
            setOnClickListener {
                focused = i
                refresh()
            }
        }
        val number = TextView(this).apply {
            text = (i + 1).toString()
            setTextColor(SeedStyle.ink(0.38))
            SeedType.CELL_NUMBER.on(this)
            textDirection = View.TEXT_DIRECTION_LTR
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(number, LinearLayout.LayoutParams(SeedStyle.dp(this, 22f), ViewGroup.LayoutParams.WRAP_CONTENT))
        val word = TextView(this).apply {
            setTextColor(SeedStyle.INK)
            // the system font, 20 bold, as iOS's field (SeedScreens.swift:1255), not a monospace one
            SeedType.CELL_WORD.on(this)
            textDirection = View.TEXT_DIRECTION_LTR
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.marginStart = SeedStyle.dp(this, 8f)
        frame.addView(word, lp)
        words.add(word)
        frames.add(frame)
        return frame
    }

    /** The keys: the letters in three rows, delete at the end of the last, each drawn as the bar's words are. */
    private fun keyboard(): View {
        val board = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        val gap = SeedStyle.dp(this, 3f)
        for ((r, letters) in WordKeys.ROWS.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            // the rows as a phone's keyboard sets them: the second half a key in, the third a key and a half with delete after it
            val inset = when (r) {
                1 -> 0.5f
                2 -> 1.5f
                else -> 0f
            }
            if (inset > 0f && r == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, inset))
            if (r == 2) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 0.5f))
            for (c in letters) {
                val key = key(c.toString()) { typeLetter(c) }
                keys[c] = key
                row.addView(key, keyParams(1f, gap))
            }
            if (r == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, inset))
            if (r == 2) {
                val delete = key("⌫") { deleteLetter() }
                delete.contentDescription = getString(R.string.seed_key_delete)
                row.addView(delete, keyParams(1.5f, gap))
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 0.5f))
            }
            board.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SeedStyle.dp(this, 46f)))
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = SeedStyle.dp(this, 10f)
        board.layoutParams = lp
        return board
    }

    private fun keyParams(weight: Float, gap: Int) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
        setMargins(gap, gap, gap, gap)
    }

    private fun key(label: String, tapped: () -> Unit): Button = Button(this).apply {
        isAllCaps = false
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        text = label
        setTextColor(SeedStyle.INK)
        SeedType.SUGGESTION.on(this)
        background = SeedStyle.rounded(this@EnterWordsActivity, SeedStyle.ink(0.12), 8f)
        isSoundEffectsEnabled = false
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            tapped()
        }
    }

    private fun typeLetter(c: Char) {
        val i = focused ?: return
        val next = WordKeys.type(cells[i], c, session.wordlist) ?: return
        cells[i] = next
        // a whole word that begins no other: on to the next cell
        if (next in session.wordlist && WordKeys.open(next, session.wordlist).isEmpty()) advance(i)
        refresh()
    }

    private fun deleteLetter() {
        val i = focused ?: return
        val left = WordKeys.delete(cells[i])
        if (left == null) {
            if (i > 0) focused = i - 1
        } else {
            cells[i] = left
        }
        refresh()
    }

    private fun advance(i: Int) {
        focused = if (i + 1 < SeedEntry.CELLS) i + 1 else null
    }

    private fun pick(word: String) {
        val i = focused ?: return
        cells[i] = word
        advance(i)
        refresh()
    }

    private fun refresh() {
        if (!::note.isInitialized) return
        val check = SeedEntry.check(cells, session.wordlist)
        for ((i, frame) in frames.withIndex()) {
            words[i].text = cells[i]
            // the word being typed is not wrong yet
            val wrong = i in check.unknown && focused != i
            val stroke = when {
                wrong -> SeedStyle.RED
                focused == i -> SeedStyle.ACCENT
                cells[i].isEmpty() -> SeedStyle.ink(0.12)
                else -> SeedStyle.withAlpha(SeedStyle.ACCENT, 0.45)
            }
            frame.background = SeedStyle.rounded(this, SeedStyle.ink(0.05), 15f, stroke, if (focused == i) 2f else 1f)
        }
        note.text = SeedEntry.note(check, focused, null)
        subtitle.text = SeedEntry.subtitle(check)
        SeedStyle.setPrimary(cta, getString(R.string.seed_look_for_balances), check.valid)
        cta.visibility = if (check.valid) View.VISIBLE else View.GONE
        // the keys that lead on to a word, and only those
        val typed = focused?.let { cells[it] } ?: ""
        val open = if (focused == null) emptySet() else WordKeys.open(typed, session.wordlist)
        for ((c, key) in keys) {
            key.isEnabled = c in open
            key.alpha = if (c in open) 1f else 0.3f
        }
        // the words from the list that start with what is typed, above the keys
        bar.removeAllViews()
        for (word in WordKeys.suggestions(typed, session.wordlist)) {
            val b = Button(this).apply {
                isAllCaps = false
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                textDirection = View.TEXT_DIRECTION_LTR
                text = word
                setTextColor(SeedStyle.INK)
                SeedType.SUGGESTION.on(this)
                background = SeedStyle.rounded(this@EnterWordsActivity, SeedStyle.ink(0.12), 8f)
                setOnClickListener { pick(word) }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, SeedStyle.dp(this, 40f))
            lp.marginEnd = SeedStyle.dp(this, 6f)
            bar.addView(b, lp)
        }
    }

    private fun submit() {
        if (!SeedEntry.check(cells, session.wordlist).valid) return
        val phrase = SeedEntry.phrase(cells)
        clear()
        finish { session.done(phrase) }
    }

    /** The typed words off the screen and out of this screen's cells. */
    private fun clear() {
        for (k in cells.indices) cells[k] = ""
        words.forEach { it.text = "" }
        bar.takeIf { ::bar.isInitialized }?.removeAllViews()
    }
}
