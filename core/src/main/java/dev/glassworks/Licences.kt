/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.showForPanel
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.PaneTitle
import dev.glassworks.settings.PageStage
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.QuietMotion
import kotlin.concurrent.thread

private val T = Catalog("panel")

/**
 * "Open source licences" in the hidden settings: THIRD-PARTY-NOTICES.md, the project's LICENSE and the
 * licence texts of LICENSES/, which frames/aqara-s1-plus/android/build.gradle.kts copies into assets/licenses/ at build time.
 */
object Licences {
    const val DIR = "licenses"
    const val NOTICES = "THIRD-PARTY-NOTICES.md"
    const val LICENSE = "LICENSE"

    data class Doc(val label: String, val path: String)

    /** The list shown: the notices, the project's own licence, then each text in [texts] (file names) by SPDX id. */
    fun documents(texts: List<String>): List<Doc> =
        listOf(
            Doc(T("panel.licenses.notices"), "$DIR/$NOTICES"),
            Doc(T("panel.licenses.own"), "$DIR/$LICENSE"),
        ) + texts.filter { it.endsWith(".txt") }.sorted().map { Doc(it.removeSuffix(".txt"), "$DIR/texts/$it") }

    fun show(activity: Activity) {
        val texts = try { activity.assets.list("$DIR/texts")?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        val docs = documents(texts)
        val page = Page(activity, T("panel.licenses.title"))
        page.rows(docs.map { it.label }, menu = true)
        page.list.setOnItemClickListener { _, _, index, _ ->
            page.list.onItemClickListener = null
            showText(activity, docs[index])
            page.dismiss()
        }
        page.open()
    }

    private fun showText(activity: Activity, doc: Doc) {
        val page = Page(activity, doc.label)
        page.open()
        // Don't measure the entire notices file, or read it on the UI thread.
        val assets = activity.assets
        thread(name = "license-reader") {
            val paragraphs = try {
                assets.open(doc.path).bufferedReader().use { paragraphs(it.readText()) }
            } catch (_: Exception) {
                listOf(T("panel.licenses.unreadable"))
            }
            Handler(Looper.getMainLooper()).post {
                if (page.isShowing) page.rows(paragraphs, menu = false)
            }
        }
    }

    // A hard wrap can run into punctuation (including Markdown emphasis) but not a new item.
    private val structure = Regex("""^(\s|[|#>]|---|===|```|Copyright\b)""")
    private val item = Regex("""^([-*+\u2022]|\d+[.)]|\(?[a-z0-9]{1,2}\))\s""")

    internal fun paragraphs(text: String): List<String> =
        text.replace("\r\n", "\n").split(Regex("\n[ \t]*\n+")).map { paragraph ->
            val lines = paragraph.lines()
            buildString {
                for ((i, line) in lines.withIndex()) {
                    val next = lines.getOrNull(i + 1)
                    // Keep short headings and numbered section titles on their own line.
                    val wrap = line.length >= 50 && !structure.containsMatchIn(line) &&
                        !(item.containsMatchIn(line) && line.endsWith('.')) &&
                        !next.isNullOrBlank() && !structure.containsMatchIn(next) && !item.containsMatchIn(next)
                    if (wrap) append(line.trimEnd(' ', '\t')).append(' ')
                    else {
                        append(line)
                        if (next != null) append('\n')
                    }
                }
            }
        }

    private class Page(private val activity: Activity, private val name: String) :
        AlertDialog(activity, android.R.style.Theme_Material_NoActionBar) {
        private val g = Glass(activity)
        private val title = g.heading(35f).apply {
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = name
            PaneTitle.heading(this)
            breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
        }
        private val close = g.ghost(T("panel.close")).apply {
            minHeight = g.px(48f)
            setPadding(g.px(18f), g.px(8f), g.px(18f), g.px(8f))
            setOnClickListener { cancel() }
        }
        val list = ListView(activity).apply {
            divider = null
            isVerticalScrollBarEnabled = false
        }
        private val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(activity).apply { setBackgroundColor(Glass.BD) },
                LinearLayout.LayoutParams(-1, 1).apply { topMargin = g.px(18f) })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        private var closing = false

        // Keep the list (including its scroll position) while the window changes shape.
        private fun header(width: Int, height: Int) {
            val narrow = width < g.px(600f)
            val side = g.px(if (narrow) 20f else 36f)
            column.setPadding(side, side, side, 0)
            // PageStage fits a title on two lines. Leave a long document name room for more.
            close.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val room = width - 2 * side - close.measuredWidth - g.px(16f)
            (title.parent as? ViewGroup)?.let {
                column.removeView(it)
                it.removeAllViews()
            }
            title.textSize = 35f
            title.maxLines = Int.MAX_VALUE
            val head = if (title.paint.measureText(name) > 2 * room) {
                title.textSize = 22f
                LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = g.px(16f) })
                    addView(close)
                }
            } else PageStage(activity, g, title, close).apply {
                shape = PageStage.Shape.of(height / g.dp, 0f, narrow)
            }
            column.addView(head, 0, LinearLayout.LayoutParams(-1, -2))
        }

        fun open() {
            setTitle(name)
            create()
            window?.apply {
                attributes.title = name
                setBackgroundDrawable(ColorDrawable(Glass.BG))
                setWindowAnimations(0)
                setLayout(-1, -1)
            }
            setContentView(object : FrameLayout(activity) {
                init {
                    addView(column, LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL))
                }

                override fun onMeasure(wSpec: Int, hSpec: Int) {
                    val w = minOf(MeasureSpec.getSize(wSpec), g.px(972f))
                    if (column.layoutParams.width != w) {
                        column.layoutParams.width = w
                        header(w, MeasureSpec.getSize(hSpec))
                    }
                    super.onMeasure(wSpec, hSpec)
                }
            })
            showForPanel(activity)
            QuietMotion(column, { true }, { true }).enter(column)
        }

        override fun cancel() {
            if (closing) return
            closing = true
            column.animate().cancel()
            if (!Motion.animatorsOn(activity)) return super.cancel()
            column.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            list.onItemClickListener = null
            column.animate().alpha(0f).translationY(-6 * g.dp).setDuration(180).withEndAction { super.cancel() }.start()
        }

        fun rows(lines: List<String>, menu: Boolean) {
            if (menu) {
                list.divider = ColorDrawable(Glass.BD)
                list.dividerHeight = 1
            }
            list.adapter = object : BaseAdapter() {
                override fun getCount() = lines.size
                override fun getItem(i: Int) = lines[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun areAllItemsEnabled() = menu
                override fun isEnabled(i: Int) = menu
                override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                    if (!menu) {
                        val paragraph = old as? TextView ?: g.text(17f, INK).apply { setLineSpacing(0f, 1.35f) }
                        paragraph.setPadding(0, g.px(if (i == 0) 24f else 8f), 0, g.px(8f))
                        paragraph.text = lines[i]
                        return paragraph
                    }
                    val row = old as? LinearLayout ?: LinearLayout(activity).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = g.px(64f)
                        setPadding(0, g.px(12f), 0, g.px(12f))
                        addView(g.text(18f), LinearLayout.LayoutParams(0, -2, 1f))
                        addView(g.text(28f, Glass.MU, Inter.LIGHT).apply {
                            text = "›"
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            setPadding(g.px(12f), 0, g.px(12f), 0)
                        })
                    }
                    (row.getChildAt(0) as TextView).text = lines[i]
                    return row
                }
            }
        }
    }

    private const val INK = 0xffd4d7df.toInt()
}
