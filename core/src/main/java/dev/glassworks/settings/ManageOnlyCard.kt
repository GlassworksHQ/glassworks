/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.brand.Tokens
import dev.glassworks.manage.OnlyOnManage
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter

/**
 * "Only on the Manage page": what this page leaves to a browser ([OnlyOnManage]), as grayed-out rows under a line that says
 * where to find them. A tap on a row calls [onRow] with the panel's address, for a QR code; without an address the rows
 * do nothing and the line says why.
 */
internal class ManageOnlyCard(context: Context, private val onRow: (OnlyOnManage, String) -> Unit) : LinearLayout(context) {
    private val g = Glass(context, SETTINGS_COLORS)
    private var drawn: List<Any?>? = null

    init {
        orientation = VERTICAL
        background = g.surface(Tokens.R_TILE.toFloat())
        val p = g.px(OverviewPage.CARD_PAD)
        setPadding(p + g.px(4f), p, p + g.px(4f), p)
    }

    /** [address]: `192.0.2.10:8099`, or null while the panel has none. */
    fun bind(rows: List<OnlyOnManage>, address: String?) {
        // Drawn anew only when it changed: a rebuild would cancel a tap in progress.
        val now = listOf(rows, address, settingsText.language())
        if (now == drawn) return
        drawn = now
        removeAllViews()
        visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        addView(g.text(16.5f, Glass.TX, Inter.MEDIUM).apply { text = settingsText("settings.manage.title") })
        addView(g.text(14.5f, Glass.MU).apply {
            text = if (address == null) settingsText("settings.manage.offline") else settingsText("settings.manage.hint", "address" to address)
            setLineSpacing(0f, 1.25f)
        }, LayoutParams(-1, -2).apply { topMargin = g.px(6f); bottomMargin = g.px(10f) })
        for (r in rows) {
            addView(View(context).apply { setBackgroundColor(Glass.BD) }, LayoutParams(-1, g.px(1f).coerceAtLeast(1)))
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = g.px(OverviewPage.ROW_MIN)
                addView(g.text(16.5f, g.colors.fa).apply { text = r.title }, LayoutParams(0, -2, 1f))
                if (address != null) {
                    addView(g.text(24f, g.colors.fa, Inter.LIGHT).apply { text = "›"; setPadding(g.px(12f), 0, 0, 0) })
                    isClickable = true
                    setOnClickListener { onRow(r, address) }
                }
            }, LayoutParams(-1, -2))
        }
    }
}
