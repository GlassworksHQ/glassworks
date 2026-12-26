/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.content.Context
import android.widget.LinearLayout
import dev.glassworks.radio.radioText
import dev.glassworks.radio.ui.RadioAnswers.Answer
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon

/** "Got smart lights or sensors?" on the panel's setup (#1878): a tile for each of the [RadioAnswers] there are, one lit. Main thread. */
class RadioChoiceTiles(context: Context, private val onPick: (Answer) -> Unit) : LinearLayout(context) {
    private val gap = (10 * resources.displayMetrics.density).toInt()
    private var tiles = emptyList<Pair<Answer, ChoiceTile>>()
    private var recommended: Answer? = null

    var chosen: Answer = Answer.OFF
        set(v) { field = v; rebind() }

    init { orientation = VERTICAL }

    fun offer(answers: List<Answer>, recommended: Answer) {
        this.recommended = recommended
        if (tiles.map { it.first } != answers) {
            removeAllViews()
            tiles = answers.map { a -> a to ChoiceTile(context, icon(a), wide = true, ChoiceTile.Role.ONE_OF).apply { isEnabled = this@RadioChoiceTiles.isEnabled; onTap = { pick(a) } } }
            tiles.forEachIndexed { i, (_, t) -> addView(t, LayoutParams(-1, -2).apply { if (i > 0) topMargin = gap }) }
        }
        rebind()
    }

    private fun icon(a: Answer) = when (a) {
        Answer.JOIN, Answer.KEEP_BORDER_ROUTER -> LineIcon.THREAD
        Answer.COORDINATE -> LineIcon.PLUS
        Answer.KEEP_ZIGBEE_REPEATER -> LineIcon.ZIGBEE
        Answer.OFF -> LineIcon.CLOCK
    }

    private fun words(a: Answer): Pair<String, String> = when (a) {
        Answer.JOIN -> radioText("radio.setup.join") to radioText("radio.setup.join.detail")
        Answer.COORDINATE -> radioText("radio.setup.new") to radioText("radio.setup.new.detail")
        Answer.OFF -> radioText("radio.setup.off") to radioText("radio.setup.off.detail")
        // Names of their own, as in Settings, where somebody chose them.
        Answer.KEEP_ZIGBEE_REPEATER, Answer.KEEP_BORDER_ROUTER -> RadioStep.shortName(a.mode) to radioText("radio.setup.keep")
    }

    private fun pick(a: Answer) {
        if (!isEnabled) return
        chosen = a
        onPick(a)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        tiles.forEach { (_, t) -> t.isEnabled = enabled }
    }

    /** In the panel's language now. */
    fun rebind() = tiles.forEach { (a, t) ->
        val (name, line) = words(a)
        t.say(name, line, badge = radioText("radio.setup.recommended").takeIf { a == recommended })
        t.on = a == chosen
    }
}
