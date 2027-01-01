/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.LampDial
import dev.glassworks.settings.LampSays
import dev.glassworks.settings.settingsText
import dev.glassworks.settings.statusWord
import dev.glassworks.ui.PaneIcon
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The lamp of a settings page (Uplight, #4449), as on the panel: high while its pane runs, low while something is wrong with it, out
 * while it's off or can't run, and under a number as high as that. The page has no scripts: every height is a button that posts it.
 */
internal object ManageStage {
    private val HTML = Fragments("/dev/glassworks/manage/stage.html")

    /** The page's own styles, over the Manage page's. */
    val CSS: String by lazy {
        ManageStage::class.java.getResourceAsStream("/dev/glassworks/manage/stage.css")!!.use { it.readBytes().toString(Charsets.UTF_8) }.substringAfter("*/")
    }

    /** The whole page, in the order it's read on a phone too: its name, the lamp, the rows. */
    fun page(head: String, stage: String, body: String) = HTML.fill("page", "head_html" to head, "stage_html" to stage, "body_html" to body)

    /** A pane's icon. [stopped]: it's on, but something that can be put right keeps it from running. */
    fun icon(pane: String, state: PaneState, stopped: Boolean): String {
        val on = stopped || state.kind != PaneState.Kind.OFF && state.kind != PaneState.Kind.CANT_RUN
        val art = HTML.fill("icon", "off" to off(!on), "icon" to PaneIcon.of(pane).d,
            // What the light says, for who can't see it.
            "word_html" to state.statusWord?.let { HTML.fill("named", "word" to manageText("manage.nav.status", "label" to it)) }.orEmpty())
        return stage("", on, if (stopped || state.kind == PaneState.Kind.PROBLEM) PanelHealth.SUNK else 1f, art)
    }

    /** How things stand, in a word. */
    fun says(over: LampSays): String {
        val s = over.now()
        return stage("", s.lit, s.level, HTML.fill("big", "off" to off(!s.lit), "long" to " long", "text" to s.word, "label" to s.label))
    }

    /**
     * The value a tap on − ([LOWER]) or + ([HIGHER]) gives [s], from what the panel has now: the page it was tapped on may be
     * from before someone else set it. Null for anything else.
     */
    fun stepped(s: SettingsItem.Slider, step: String): String? {
        val by = (s.max - s.min) / LITTLE
        return when (step) {
            LOWER -> sent(at(s, s.value() - by))
            HIGHER -> sent(at(s, s.value() + by))
            else -> null
        }
    }

    /** [v] on [s]'s own steps, and between its ends. */
    private fun at(s: SettingsItem.Slider, v: Float): Float = (s.min + ((v - s.min) / s.step).roundToInt() * s.step).coerceIn(s.min, s.max)

    /** A number, and the ways to set it: ten heights on the light, a little lower and a little higher. [fields]: what a form sends besides the value, or null while something else sets it. [id]: the place of its two buttons, where the page opens after one was pressed. */
    fun dial(over: LampDial, fields: String?, id: String): String {
        val s = over.slider
        val now = s.value()
        val number = HTML.fill("big", "off" to off(!over.lit()), "long" to "", "text" to whole(now), "label" to over.label())
        val level = (now / s.max).coerceIn(0f, 1f)
        if (fields == null) return stage(" dial", over.lit(), level, number)
        val steps = (1..HEIGHTS).map { at(s, s.max * it / HEIGHTS) }.distinct().joinToString("") { v ->
            HTML.fill("step", "value" to sent(v), "number" to whole(v), "shown" to s.shown(v))
        }
        val turn = HTML.fill("turn", "id" to id, "title" to "${s.title}, ${s.shown(now)}", "fields_html" to fields, "step" to STEP, "lower" to LOWER, "higher" to HIGHER,
            "lower_label" to settingsText("settings.stage.lower"), "higher_label" to settingsText("settings.stage.higher"),
            "least_html" to if (now <= s.min) " disabled" else "", "most_html" to if (now >= s.max) " disabled" else "")
        return stage(" dial", over.lit(), level, turn + number + HTML.fill("steps", "title" to s.title, "fields_html" to fields, "steps_html" to steps))
    }

    private fun stage(kind: String, lit: Boolean, level: Float, over: String) =
        HTML.fill("stage", "kind" to kind, "off" to off(!lit), "level" to String.format(Locale.ROOT, "%.2f", level), "over_html" to over)

    private fun off(yes: Boolean) = if (yes) " off" else ""
    private fun whole(v: Float) = String.format(Locale.ROOT, "%d", v.roundToInt())
    private fun sent(v: Float) = if (v == v.roundToInt().toFloat()) whole(v) else v.toString()

    /** The form field of the two buttons, and what each sends in it. */
    const val STEP = "step"
    const val LOWER = "lower"
    const val HIGHER = "higher"
    private const val HEIGHTS = 10
    /** A tap on − or + moves it by one part of this many. */
    private const val LITTLE = 20
}
