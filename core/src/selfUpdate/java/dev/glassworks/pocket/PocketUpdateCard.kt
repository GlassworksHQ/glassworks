/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.pocket.PocketUpdates.State
import dev.glassworks.pocket.PocketUpdates.Why
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import dev.glassworks.update.ApkDownload

private val T = Catalog("pocket")

/** The update in Pocket's settings: what there is, what's going on or what to do first, and the button for it. */
@SuppressLint("ViewConstructor")
internal class PocketUpdateCard(context: Context, private val look: OverlayLook, private val updates: PocketUpdates) : LinearLayout(context) {

    /** [title], [body] under it, and its buttons: [go] does what comes next, [no] gives up on it, and [check] only looks. */
    private class Says(val title: String, val body: String, val go: String? = null, val no: String? = null, val fraction: Double? = null, val check: String? = null)

    private val ui = Glass(context, look.colors)
    private fun px(v: Int) = ui.px(v.toFloat())
    private val title = ui.text(15f, weight = Inter.MEDIUM)
    private val body = ui.text(13.5f, look.colors.mu).apply { setLineSpacing(px(3).toFloat(), 1f) }
    private val bar = Bar()
    private val no = button(ui.ghost(""))
    private val go = button(ui.primary(""))
    private val buttons = LinearLayout(context).apply { addView(no); addView(go) }
    private val changed: () -> Unit = ::show

    /** [no] is the quiet button that looks for an update. */
    private var checks = false

    init {
        orientation = VERTICAL
        setPadding(px(16), px(14), px(16), px(16))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            // Read out as it changes, and so are the words under it ([show]).
            title.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            addView(title)
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, px(4)).apply { topMargin = px(12) })
        addView(buttons, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(14) })
        no.setOnClickListener { if (checks) updates.go() else updates.cancel() }
        go.setOnClickListener { updates.go() }
        show()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updates.listen(changed)
        show()
    }

    override fun onDetachedFromWindow() {
        updates.unlisten(changed)
        super.onDetachedFromWindow()
    }

    private fun says(s: State): Says = when (s) {
        is State.None -> if (s.asked) Says(T("pocket.update.newest"), "", check = T("pocket.update.checkAgain")) else Says(T("pocket.update.updates"), "", check = T("pocket.update.check"))
        State.Checking -> Says(T("pocket.update.checking"), "")
        is State.CheckFailed ->
            Says(T("pocket.update.updates"), if (s.network) T("pocket.update.check.offline") else T("pocket.update.check.later"), check = T("pocket.update.checkAgain"))
        is State.Available -> Says(T("pocket.update.title"), closes(PocketUpdates.about(s.offer)), T("pocket.update.go"))
        is State.AsksSize -> Says(T("pocket.update.title"), closes(T("pocket.update.metered", "size" to size(s))), T("pocket.update.download"), T("pocket.notNow"))
        is State.AsksPermission ->
            if (s.lost) Says(T("pocket.update.allow"), T("pocket.update.allow.lost"), T("pocket.update.again"), T("pocket.notNow"))
            else Says(T("pocket.update.allow"), T("pocket.update.allow.body"), T("pocket.update.allow.go"), T("pocket.notNow"))
        is State.Downloading -> {
            val bytes = s.offer.apk?.size ?: 0
            Says(T("pocket.update.downloading"), closes(T("pocket.update.progress", "done" to PocketUpdates.megabytes((bytes * s.fraction).toLong(), least = 0), "size" to size(s))), no = T("pocket.update.cancel"), fraction = s.fraction)
        }
        is State.Ready -> Says(T("pocket.update.ready"), T("pocket.update.ready.body"), T("pocket.update.install"), T("pocket.notNow"))
        is State.Installing -> Says(T("pocket.update.installing"), T("pocket.update.ready.body"))
        // No button to try again: that never helps here.
        is State.Failed -> if (s.why == Why.KEY) Says(T("pocket.update.title"), T("pocket.update.failed.key"), no = T("pocket.notNow")) else Says(T("pocket.update.again"), when (s.why) {
            Why.NETWORK -> T("pocket.update.failed.network")
            Why.STORAGE -> T("pocket.update.failed.storage", "size" to PocketUpdates.megabytes(s.offer.apk?.let(ApkDownload::room) ?: 0))
            Why.RELEASE -> T("pocket.update.failed.release")
            else -> T("pocket.update.failed.install")
        }, T("pocket.setup.tryAgain"), T("pocket.notNow"))
    }

    /** [words], and that the app closes: from Android 12 on it may do that right after the download, with no question first. */
    private fun closes(words: String) = words + "\n" + T("pocket.update.ready.body")

    private fun size(s: State) = PocketUpdates.megabytes(s.offer?.apk?.size ?: 0)

    private fun show() {
        val says = says(updates.state)
        // Not while they count megabytes.
        body.accessibilityLiveRegion = if (says.fraction == null) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        title.say(says.title)
        body.say(says.body)
        go.say(says.go.orEmpty())
        no.say(says.no ?: says.check.orEmpty())
        checks = says.check != null
        buttons.visibility = if (go.visibility == GONE && no.visibility == GONE) GONE else VISIBLE
        bar.fraction = says.fraction
    }

    /** Only what's new: TalkBack reads it again each time. */
    private fun TextView.say(words: String) {
        if (text.toString() != words) text = words
        visibility = if (words.isEmpty()) GONE else VISIBLE
    }

    private fun button(v: TextView) = v.apply {
        textSize = 14f
        setPadding(px(14), px(12), px(14), px(12))
        minHeight = px(44)
        gravity = Gravity.CENTER
    }

    /** At [sp], or as much smaller as its longest word needs: with large text that can be wider than the card, and would break anywhere. */
    private fun TextView.fit(sp: Float, room: Int) {
        textSize = sp
        val words = text.split(' ', '-', '\n')
        val floor = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, MIN_SP, resources.displayMetrics)
        // Glyphs don't shrink exactly as the size does: a little more until the longest one is in.
        while (textSize > floor && words.maxOf { paint.measureText(it) } > room - 2) {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, (textSize - 1).coerceAtLeast(floor))
        }
    }

    /** Side by side where both fit in one line each, else the one that goes on on top. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        title.fit(15f, room)
        for (b in listOf(no, go)) b.fit(14f, room - b.paddingLeft - b.paddingRight)
        body.fit(13.5f, room)
        val shown = listOf(no, go).filter { it.visibility == VISIBLE }
        val each = if (shown.size == 2) (room - px(8)) / 2 else room
        val stacked = shown.size == 2 && shown.any { it.paint.measureText(it.text.toString()) + it.paddingLeft + it.paddingRight > each }
        val way = if (stacked) VERTICAL else HORIZONTAL
        if (buttons.orientation != way || buttons.tag != shown.size) {
            buttons.tag = shown.size
            buttons.orientation = way
            buttons.removeAllViews()
            for (v in if (stacked) listOf(go, no) else listOf(no, go)) buttons.addView(v, if (stacked) {
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { if (v === no) topMargin = px(8) }
            } else {
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { if (v === no && shown.size == 2) marginEnd = px(8) }
            })
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** How much of the download is here, filled from where reading starts. */
    private inner class Bar : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var light: LinearGradient? = null
        var fraction: Double? = null
            set(v) { field = v; visibility = if (v == null) GONE else VISIBLE; invalidate() }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            light = LinearGradient(0f, 0f, w.toFloat(), 0f, look.glassProgressA, look.glassProgressB, Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.shader = null
            paint.color = look.track
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            val length = (width * (fraction ?: 0.0)).toFloat()
            if (length <= 0f) return
            paint.color = look.glassProgressA
            paint.shader = light
            val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - length else 0f
            canvas.drawRoundRect(from, 0f, from + length, height.toFloat(), r, r, paint)
        }
    }

    private companion object {
        /** Smallest text size [fit] shrinks to, in sp so large text still scales with font size without breaking words. */
        const val MIN_SP = 9f
    }
}
