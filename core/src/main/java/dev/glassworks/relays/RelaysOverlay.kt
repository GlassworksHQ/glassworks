package dev.glassworks.relays

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter

private val T = Catalog("panel")

/**
 * The panel's relays while Home Assistant is unreachable (#3524): a small button in the corner, and the card it opens
 * with a toggle per relay. Only the button takes touches while the card is closed. Main thread.
 */
class RelaysOverlay(context: Context, private val clock: () -> Long, private val onSwitch: (LocalRelay, Boolean) -> Unit) : FrameLayout(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    private class Row(val relay: LocalRelay, val view: View, val toggle: Glass.Toggle, val unknown: View) { var tappedAt: Long? = null }

    private var relays: List<LocalRelay> = emptyList()
    private var rows: List<Row> = emptyList()
    private var due = false
    private var overStatusLine = false

    private val button = g.text(16f, Glass.TX, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        background = card(999f)
        elevation = 8 * g.dp
        setPadding(px(22f), px(14f), px(22f), px(14f))
        isClickable = true
        isFocusable = true
        setOnClickListener { open() }
    }

    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(22f), px(20f), px(22f), px(12f))
    }
    private val sheet = ScrollView(context).apply {
        background = card(24f)
        elevation = 8 * g.dp
        isClickable = true // a tap beside a toggle isn't a tap outside the card
        addView(list, LayoutParams(-1, -2))
    }
    private val scrim = FrameLayout(context).apply {
        setBackgroundColor(Color.argb(150, 0, 0, 0))
        setOnClickListener { close() }
        addView(sheet, LayoutParams(-1, -2, Gravity.CENTER))
        visibility = View.GONE
    }

    init {
        // Over the connecting screen, the dashboard, the panes' layers and setup (20 dp), which covers a panel that
        // lost its Wi-Fi; under the settings menu (24 dp).
        elevation = 22 * g.dp
        addView(button, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(px(16f), px(16f), px(16f), px(16f)) })
        addView(scrim, LayoutParams(-1, -1))
        visibility = View.GONE
    }

    /** Opaque night glass, as the corner hint's card: it reads the same on a light dashboard and a dark one. */
    private fun card(radiusDp: Float) = GradientDrawable().apply {
        cornerRadius = radiusDp * g.dp
        setColor(CARD)
        setStroke(px(1f).coerceAtLeast(1), Color.argb(38, 255, 255, 255))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        (sheet.layoutParams as LayoutParams).apply {
            width = minOf(px(SHEET_DP), MeasureSpec.getSize(widthMeasureSpec) - px(32f))
            topMargin = px(16f)
            bottomMargin = px(16f)
        }
        // The connecting screen's status line runs the width of a small screen: the button sits above it there.
        val narrow = MeasureSpec.getSize(widthMeasureSpec) < px(NARROW_DP)
        (button.layoutParams as LayoutParams).bottomMargin = px(if (overStatusLine && narrow) ABOVE_LINE_DP else 16f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    val isOpen: Boolean get() = scrim.visibility == View.VISIBLE

    /**
     * The button shows for [relays] while [due], above the connecting screen's status line when that is up
     * ([overStatusLine]). A card already open stays until it is closed, so no toggle goes from under a finger.
     */
    fun show(due: Boolean, relays: List<LocalRelay>, overStatusLine: Boolean = false) {
        if (overStatusLine != this.overStatusLine) { this.overStatusLine = overStatusLine; requestLayout() }
        val same = relays.map { it.number } == this.relays.map { it.number }
        this.relays = relays
        if (relays.isEmpty()) close()
        this.due = due && relays.isNotEmpty()
        if (this.due) button.text = title()
        if (isOpen) { if (same) refresh() else open() }
        sync()
    }

    /** The card takes the button's place while it is open. */
    private fun sync() {
        button.visibility = if (due && !isOpen) View.VISIBLE else View.GONE
        visibility = if (due || isOpen) View.VISIBLE else View.GONE
    }

    private fun title() = if (relays.size == 1) T("panel.relays.one") else T("panel.relays.title")

    fun open() {
        if (relays.isEmpty()) return
        list.removeAllViews()
        list.addView(g.heading(24f).apply { text = title() })
        list.addView(g.text(15f, Glass.MU).apply { text = T("panel.relays.detail"); setLineSpacing(0f, 1.2f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f); bottomMargin = px(10f) })
        rows = relays.map { r -> row(r).also { list.addView(it.view, LinearLayout.LayoutParams(-1, -2)) } }
        list.addView(g.plain(T("panel.close")).apply { setOnClickListener { close() } },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; topMargin = px(4f) })
        refresh()
        scrim.visibility = View.VISIBLE
        sync()
    }

    private fun row(r: LocalRelay): Row {
        val name = if (relays.size == 1) T("panel.relays.one") else T("panel.relays.relay", "n" to r.number.toString())
        lateinit var row: Row
        val toggle = g.toggle(false) { on -> row.tappedAt = clock(); onSwitch(r, on) }
        val unknown = g.text(13.5f, Glass.FA).apply { text = T("panel.relays.unknown") }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(60f)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(g.text(18f, Glass.TX).apply { text = name })
                addView(unknown, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
            setOnClickListener { if (toggle.isEnabled) toggle.performClick() } // the whole row, as a wall switch is a big target
        }
        row = Row(r, view, toggle, unknown)
        return row
    }

    /** Each toggle as its relay reads now. One just tapped keeps the tap for [SETTLE_MS]: a wall base confirms after a moment. */
    fun refresh() {
        for (r in rows) {
            val on = r.relay.on()
            r.toggle.isEnabled = on != null
            r.toggle.alpha = if (on != null) 1f else 0.4f
            r.unknown.visibility = if (on == null) View.VISIBLE else View.GONE
            if (r.tappedAt?.let { clock() - it < SETTLE_MS } != true) r.toggle.checked = on == true
        }
    }

    /** Closes the card; false when it wasn't open. */
    fun close(): Boolean {
        if (!isOpen) return false
        scrim.visibility = View.GONE
        rows = emptyList()
        list.removeAllViews()
        sync()
        return true
    }

    companion object {
        /** Longer than a wall base's confirming reads (500 ms and 2 s after the write). */
        const val SETTLE_MS = 3_000L
        private const val SHEET_DP = 420f
        private const val NARROW_DP = 600f
        private const val ABOVE_LINE_DP = 64f
        private val CARD = Color.parseColor("#16171c")
    }
}
