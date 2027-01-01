package dev.glassworks.s1.base

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.Glass
import dev.glassworks.ui.TightRow
import dev.glassworks.ui.WholeWords

private val T = Catalog("wallbase")

/**
 * The wall base's relays and buttons on its settings page (#212): a card per channel, three to a row, or
 * one under the other where a name doesn't fit beside its switch ("Living room ceiling light" on a phone),
 * with the relay's switch and the button's last press. A switch applies when tapped, as Home Assistant's
 * does; the toggle then follows what the base reports. Main thread.
 */
internal class RelaysView(context: Context, private val pane: WallBasePane, private val channels: List<Int>) : SettingsItem.NativeView {
    private val g = Glass(context)
    private val toggles = HashMap<Int, Glass.Toggle>()
    private val presses = HashMap<Int, TextView>()
    private val titles = HashMap<Int, WholeWords>()

    override val view: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(g.label(WallBasePage.RELAYS), LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(12f); bottomMargin = g.px(10f) })
        channels.chunked(ACROSS).forEachIndexed { r, row ->
            addView(TightRow(context, g.px(10f), tight = { room -> row.any { !nameFits(it, (room - g.px(10f) * (ACROSS - 1)) / ACROSS) } }).apply {
                weightSum = ACROSS.toFloat()
                row.forEachIndexed { c, ch -> addView(card(context, ch), LinearLayout.LayoutParams(0, -1, 1f).apply { if (c > 0) marginStart = g.px(10f) }) }
            }, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = g.px(10f) })
        }
    }

    private fun card(context: Context, ch: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = g.surface(20f)
        setPadding(g.px(START), g.px(12f), g.px(END), g.px(12f))
        val toggle = g.toggle(pane.tracker.relay(ch) == true, title(ch)) { on -> pane.setRelay(ch, on) }
        toggles[ch] = toggle
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(g.name(16.5f, Glass.TX).apply { text = title(ch); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }.also { titles[ch] = it }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
        })
        addView(View(context).apply { setBackgroundColor(Glass.BD) }, LinearLayout.LayoutParams(-1, g.px(1f).coerceAtLeast(1)).apply { topMargin = g.px(12f); bottomMargin = g.px(10f) })
        addView(g.text(13.5f, Glass.FA).apply { text = WallBasePage.buttonTitle(ch) })
        addView(g.text(15f, Glass.MU).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }.also { presses[ch] = it }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(3f) })
    }

    /** Whether relay [ch]'s name fits its two lines beside the switch on a card [card] px wide. */
    private fun nameFits(ch: Int, card: Int): Boolean {
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val toggle = toggles.getValue(ch).apply { measure(free, free) }
        return titles.getValue(ch).fits(card - g.px(START) - g.px(END) - toggle.measuredWidth)
    }

    private fun title(ch: Int) = pane.names[ch] ?: WallBasePage.relayTitle(ch)

    override fun refresh() {
        val now = System.currentTimeMillis()
        for (ch in channels) {
            pane.tracker.relay(ch)?.let { on -> toggles[ch]?.let { if (it.checked != on) it.checked = on } }
            titles[ch]?.let { if (it.text.toString() != title(ch)) { it.text = title(ch); it.requestLayout(); toggles[ch]?.contentDescription = title(ch) } } // a name as tall as the last may still need more width
            presses[ch]?.text = WallBasePage.press(pane.lastPress(ch), now)
        }
    }

    private companion object {
        const val ACROSS = 3
        const val START = 16f
        const val END = 14f
    }
}

/** "Mount the panel on a wall base": what a base adds, in a card of its own. */
internal class NoBaseView(context: Context) : SettingsItem.NativeView {
    private val g = Glass(context)

    override val view: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = g.surface(24f)
        setPadding(g.px(26f), g.px(22f), g.px(26f), g.px(22f))
        addView(g.heading(22f).apply { text = WallBasePage.NO_BASE_TITLE })
        addView(g.text(15f, Glass.MU).apply { text = WallBasePage.NO_BASE_TEXT; setLineSpacing(0f, 1.25f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(8f) })
    }

    override fun refresh() {}
}
