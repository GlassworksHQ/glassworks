/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.brand.Tokens
import dev.glassworks.manage.LogEntry
import dev.glassworks.manage.LogSource
import dev.glassworks.manage.ManageLog
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.OnlyOnManage
import dev.glassworks.manage.Redact
import dev.glassworks.manage.manageText
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Wrap

/**
 * The panel's log on its own Log page: the Manage page's lines ([ManageLog]), newest first, with the same All, Warnings and
 * Errors. The newest [LIMIT] only, so the page stays light on a slow panel. An adb key's fingerprint is left out, as in
 * the diagnostics file: anyone in the room can read this one.
 *
 * What only the Manage page does with the log ([only]) sits after the filters, grayed out: under the lines nobody would see it.
 *
 * The file is read [inBackground], and again on [refresh] only once it changed. New lines come in at the top, so they wait
 * while the page isn't [atTop]: what someone reads further down stays put.
 */
internal class LogCard(
    context: Context, private val log: ManageLog, private val inBackground: (() -> Unit) -> Unit,
    private val atTop: () -> Boolean = { true },
    only: List<OnlyOnManage> = emptyList(), onOnly: (OnlyOnManage) -> Unit = {},
) : LinearLayout(context) {
    private class Line(val time: String, val source: String, val text: String, val level: LogEntry.Level)

    private val g = Glass(context)
    private val pages = ManagePages()
    /** Not [View.post]: the read can end before this card is in a window, where Android 6 would lose the draw. */
    private val main = Handler(Looper.getMainLooper())
    private val lines = LinearLayout(context).apply { orientation = VERTICAL }
    private var level = LogEntry.Level.INFO
    /** What the lines were last read from: the log as it was, and the level. */
    private var readFrom: Any? = null

    private val chips = listOf(
        LogEntry.Level.INFO to "manage.log.all", LogEntry.Level.WARNING to "manage.log.warning", LogEntry.Level.ERROR to "manage.log.error",
    ).map { (l, key) ->
        l to g.chip(manageText(key)).apply { chosen = l == level; setOnClickListener { pick(l) } }
    }

    init {
        orientation = VERTICAL
        background = g.surface(Tokens.R_TILE.toFloat())
        val p = g.px(OverviewPage.CARD_PAD)
        setPadding(p + g.px(4f), p, p + g.px(4f), p)
        addView(Wrap(context, g.px(10f), g.px(10f)).apply {
            chips.forEach { addView(it.second) }
            for (o in only) addView(g.ghost(o.title).apply {
                textSize = 15f
                setTextColor(Glass.FA)
                setPadding(g.px(18f), g.px(10f), g.px(18f), g.px(10f))
                setOnClickListener { onOnly(o) }
            })
        }, LayoutParams(-1, -2).apply { bottomMargin = g.px(10f) })
        addView(lines, LayoutParams(-1, -2))
        refresh()
    }

    private fun pick(l: LogEntry.Level) {
        level = l
        chips.forEach { (of, chip) -> chip.chosen = of == l }
        read(picked = true)
    }

    fun refresh() { if (atTop()) read(picked = false) }

    private fun read(picked: Boolean) {
        val from = log.stamp() to level
        if (from == readFrom) return
        readFrom = from
        val worse = level
        inBackground {
            val read = runCatching {
                log.read(worse, limit = LIMIT).map { Line(pages.time(it.timeMs), LogSource.shown(it.source) ?: it.source, Redact.text(it.text), it.level) }
            }.getOrNull()
            // A later read (another level, a new line) draws its own.
            main.post {
                when {
                    readFrom != from -> {}
                    // It couldn't be read, or the person scrolled down meanwhile: what's shown stays, and the next refresh reads again.
                    read == null || (!picked && lines.childCount > 0 && !atTop()) -> readFrom = null
                    else -> draw(read)
                }
            }
        }
    }

    private fun draw(read: List<Line>) {
        lines.removeAllViews()
        if (read.isEmpty()) {
            lines.addView(g.text(14.5f, Glass.MU).apply { text = manageText(if (level == LogEntry.Level.INFO) "manage.log.empty" else "manage.log.noMatch") })
            return
        }
        for (l in read) {
            lines.addView(View(context).apply { setBackgroundColor(Glass.BD) }, LayoutParams(-1, g.px(1f).coerceAtLeast(1)))
            lines.addView(line(l), LayoutParams(-1, -2))
        }
    }

    /** `09:41:07  Screen  Turned off`: one text, so it wraps by itself on a narrow panel. */
    private fun line(l: Line): TextView = g.text(14f, Glass.TX).apply {
        val s = SpannableStringBuilder()
        fun add(words: String, color: Int) {
            val at = s.length
            s.append(words)
            s.setSpan(ForegroundColorSpan(color), at, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(l.time, Glass.FA)
        s.append("   ")
        add(l.source, when (l.level) { LogEntry.Level.ERROR -> Glass.ROSE; LogEntry.Level.WARNING -> Glass.AMBER; LogEntry.Level.INFO -> Glass.MU })
        s.append("   ").append(l.text)
        text = s
        setLineSpacing(0f, 1.2f)
        setPadding(0, g.px(9f), 0, g.px(9f))
    }

    companion object {
        /** The most lines on the page; the Manage page has the rest. */
        const val LIMIT = 100
    }
}
