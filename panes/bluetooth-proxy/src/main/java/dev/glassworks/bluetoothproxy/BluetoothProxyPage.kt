/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.bluetoothproxy

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.bluetoothproxy.ProxyPhase.BLUETOOTH_OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.LOCATION_OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.NO_BLE
import dev.glassworks.bluetoothproxy.ProxyPhase.NO_PERMISSION
import dev.glassworks.bluetoothproxy.ProxyPhase.OFF
import dev.glassworks.bluetoothproxy.ProxyPhase.RETRYING
import dev.glassworks.pane.IN_HOME_ASSISTANT
import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Glass.Companion.BD
import dev.glassworks.ui.Glass.Companion.FA
import dev.glassworks.ui.Glass.Companion.MU
import dev.glassworks.ui.Glass.Companion.ROSE
import dev.glassworks.ui.Glass.Companion.SKY
import dev.glassworks.ui.Glass.Companion.TX
import dev.glassworks.ui.Glass.Companion.VIOLET
import dev.glassworks.ui.TileGrid
import dev.glassworks.ui.TileView

/**
 * The Bluetooth proxy's settings page, as approved on #121 (2026-11-13): a status line with no dot,
 * a card when something stops it (Bluetooth or location off), the advertisements, scanner and
 * connections tiles, the mode (listen only, or listen and connect, #246), then the pane's entities as
 * Home Assistant shows them.
 */
class BluetoothProxyPage(private val host: SettingsItem.NativeHost, private val proxy: BluetoothProxyModel) : SettingsItem.NativeView {
    private val c: Context = host.context
    private val g = Glass(c)
    private fun px(v: Float) = g.px(v)

    private val line = g.text(15f, MU).apply { setPadding(0, px(2f), 0, px(8f)) }

    private val cardTitle = g.heading(22f)
    private val cardText = g.text(15f, MU).apply { setLineSpacing(0f, 1.25f) }
    private val cardButton = g.primary("").apply { setPadding(px(24f), px(10f), px(24f), px(10f)) }
    /** The phase whose button the panel refused: its card says so until the phase changes. */
    private var refused: ProxyPhase? = null
    private val card = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = g.surface(24f)
        setPadding(px(26f), px(22f), px(26f), px(22f))
        addView(cardTitle)
        addView(cardText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        addView(LinearLayout(c).apply { addView(cardButton) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
    }

    /** Three to a row where they fit (a panel), fewer on a phone: the shared tiles, as on every pane's page. */
    private val readings = List(3) { TileView(c, 27f, graph = true) }
    private val tiles = TileGrid(c, 3, gap = px(12f), minWidth = px(TileGrid.TILE_MIN_DP)).apply { readings.forEach { addView(it) } }

    /** Listen only, or listen and connect: two rows, the chosen one lifted, as in the time zone picker (#121's mockup). */
    private val modeHeading = g.label(ProxyPage.MODE)
    private val modeRows = ProxyPage.MODES.map { (id, name, detail) -> ModeRow(id, name, detail) }
    private val mode = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        addView(modeHeading, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18f); bottomMargin = px(8f) })
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = g.surface(20f)
            setPadding(px(8f), px(8f), px(8f), px(8f))
            modeRows.forEachIndexed { i, r -> addView(r.view, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = px(4f) }) }
        })
    }

    private val note = g.text(15f, MU).apply { setLineSpacing(0f, 1.25f) }
    private val adsRow = HaRow(ProxyPage.ADS_ENTITY)
    private val statusRow = HaRow(ProxyPage.STATUS_ENTITY)
    private val footnote = g.text(13.5f, FA).apply { text = ProxyPage.FOOTNOTE; setLineSpacing(0f, 1.2f) }
    private val inHa = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        addView(g.label(IN_HOME_ASSISTANT), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22f); bottomMargin = px(6f) })
        addView(adsRow.view)
        addView(statusRow.view)
        addView(footnote, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
    }

    override val view: View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        addView(line)
        addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12f) })
        addView(tiles)
        addView(mode)
        addView(note)
        addView(inHa)
    }

    init { refresh() }

    private var language = proxyText.language()

    override fun refresh() {
        if (language != proxyText.language()) {
            language = proxyText.language()
            modeHeading.text = ProxyPage.MODE
            val modes = ProxyPage.MODES.associateBy { it.first }
            modeRows.forEach { row ->
                val (_, name, detail) = modes.getValue(row.modeId)
                row.label(name, detail)
            }
            adsRow.label.text = ProxyPage.ADS_ENTITY
            statusRow.label.text = ProxyPage.STATUS_ENTITY
            footnote.text = ProxyPage.FOOTNOTE
        }
        val phase = proxy.phase()
        val s = proxy.status()
        line.text = ProxyPage.line(phase, s)
        line.setTextColor(if (phase == RETRYING) ROSE else MU)
        line.visibility = if (phase == OFF || phase == NO_BLE) View.GONE else View.VISIBLE
        showCard(phase)
        tiles.visibility = if (ProxyPage.tiles(phase)) View.VISIBLE else View.GONE
        val n = ProxyPage.note(phase)
        note.visibility = if (n != null) View.VISIBLE else View.GONE
        note.text = n.orEmpty()
        inHa.visibility = if (ProxyPage.inHomeAssistant(phase)) View.VISIBLE else View.GONE

        ProxyPage.readings(proxy).forEachIndexed { n, t -> readings[n].bind(t) }
        mode.visibility = if (ProxyPage.mode(phase)) View.VISIBLE else View.GONE
        val chosen = if (proxy.connect) ProxyPage.CONNECT else ProxyPage.LISTEN
        modeRows.forEach { it.show(it.modeId == chosen) }
        val (adsState, statusState) = ProxyPage.entities(phase, s).map { it.second }
        adsRow.value(adsState.takeIf { it != ProxyPage.UNAVAILABLE })
        statusRow.value(statusState.takeIf { it != ProxyPage.UNAVAILABLE })
    }

    private fun showCard(phase: ProxyPhase) {
        val c = ProxyPage.card(phase) ?: run { card.visibility = View.GONE; refused = null; return }
        if (refused != phase) refused = null
        card.visibility = View.VISIBLE
        cardTitle.text = c.title
        cardText.text = if (refused == phase) ProxyPage.refused(phase) else c.text
        cardButton.visibility = if (c.action != null) View.VISIBLE else View.GONE
        cardButton.text = c.action ?: ""
        cardButton.setOnClickListener {
            val done = when (phase) {
                BLUETOOTH_OFF -> proxy.turnBluetoothOn() || open(Settings.ACTION_BLUETOOTH_SETTINGS)
                LOCATION_OFF -> proxy.turnLocationOn() || open(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                NO_PERMISSION -> open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", this.c.packageName, null))
                else -> true
            }
            if (!done) refused = phase
            refresh()
        }
    }

    /** Android's own screen for it, where the device has one. The S1 has none. */
    private fun open(action: String, data: Uri? = null): Boolean {
        val i = Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (i.resolveActivity(c.packageManager) == null) return false
        return runCatching { c.startActivity(i) }.isSuccess
    }

    /** One mode: its name and line; picked, the row is lifted and carries the brand's mark. Tapping it picks it. */
    private inner class ModeRow(val modeId: String, name: String, detail: String) {
        private val title = g.text(16.5f, TX).apply { text = name }
        private val line = g.text(14f, MU).apply { text = detail; setLineSpacing(0f, 1.15f) }
        private val mark = View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(SKY, VIOLET)).apply { shape = GradientDrawable.OVAL }
        }
        val view = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16f), px(12f), px(16f), px(12f))
            isClickable = true
            contentDescription = name
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(mark, LinearLayout.LayoutParams(px(9f), px(9f)).apply { marginStart = px(12f) })
            setOnClickListener {
                proxy.connect = modeId == ProxyPage.CONNECT
                refresh()
            }
        }

        fun label(name: String, detail: String) {
            title.text = name
            line.text = detail
            view.contentDescription = name
        }

        fun show(chosen: Boolean) {
            view.background = if (chosen) g.surface(14f, Glass.S2) else null
            title.setTextColor(if (chosen) TX else MU)
            line.setTextColor(if (chosen) MU else FA)
            mark.visibility = if (chosen) View.VISIBLE else View.INVISIBLE
            view.isSelected = chosen
        }
    }

    /** An entity as Home Assistant shows it: its name on the left, its state on the right. */
    private inner class HaRow(name: String) {
        val label = g.text(15.5f, TX).apply { text = name; setSingleLine() }
        private val valueView: TextView = g.text(15f, MU).apply { setSingleLine() }
        val view = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(c).apply { setBackgroundColor(BD) }, LinearLayout.LayoutParams(-1, px(1f).coerceAtLeast(1)))
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(46f)
                addView(label, LinearLayout.LayoutParams(0, -2, 1f))
                addView(valueView)
            })
        }

        /** Null: the entity is unavailable (the pane is off). */
        fun value(v: String?) {
            valueView.text = v ?: ProxyPage.UNAVAILABLE
            valueView.setTextColor(if (v == null) FA else MU)
        }
    }
}
