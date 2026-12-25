/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion

private val T = Catalog("pocket")

/**
 * Home Assistant's own login page, in a sheet over the plates. The sheet's edge says whose page it is by the address the
 * page has now, also where a login goes through another site. It covers the page with a word of its own until the page has drawn.
 */
@SuppressLint("ViewConstructor")
internal class SignInSheet(context: Context, night: Boolean, close: () -> Unit, private val again: () -> Unit) : LinearLayout(context) {
    private val ui = Glass(context)
    private val ground = if (night) 0xFF111318.toInt() else Color.WHITE
    private val ink = if (night) Glass.TX else 0xFF1C1C1C.toInt()
    private val quiet = if (night) 0xFFA1A1AA.toInt() else 0xFF5F6368.toInt()
    private val address = ui.text(12.5f, quiet).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.START // a long name's end says whose it is
    }
    private val lock = Lock(context, quiet)
    private val body = FrameLayout(context)
    private val cover = LinearLayout(context)
    private val word = ui.text(15f, quiet).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val retry = ui.text(15f, if (night) Glass.BG else Color.WHITE, Inter.MEDIUM)
    private var page: View? = null

    /** What it's made of, for the page to show until it paints. */
    val color get() = ground
    var isOpen = false
        private set

    init {
        orientation = VERTICAL
        isClickable = true // a tap on its edge isn't one beside it
        val r = 26 * ui.dp
        setBackground(GradientDrawable().apply { setColor(ground); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) })
        visibility = INVISIBLE
        Platform.paneTitle(this, T("pocket.setup.signIn"))
        addView(FrameLayout(context).apply {
            contentDescription = T("pocket.setup.signIn.close")
            isFocusable = true
            accessibilityDelegate = AsButton
            setOnClickListener { close() }
            addView(View(context).apply { background = GradientDrawable().apply { cornerRadius = 2 * ui.dp; setColor(if (night) 0xFF3A3D48.toInt() else 0xFFD5D5D8.toInt()) } },
                FrameLayout.LayoutParams(ui.px(38f), ui.px(4f), Gravity.CENTER_HORIZONTAL).apply { topMargin = ui.px(12f) })
        }, LayoutParams(MATCH_PARENT, ui.px(48f)))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(ui.px(24f), 0, ui.px(24f), ui.px(12f))
            addView(lock, LayoutParams(ui.px(13f), ui.px(13f)).apply { marginEnd = ui.px(7f) })
            addView(address, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ui.px(20f) }) // over the lower part of what closes it
        addView(View(context).apply { setBackgroundColor(if (night) 0xFF24262E.toInt() else 0xFFECECEF.toInt()) }, LayoutParams(MATCH_PARENT, ui.px(1f).coerceAtLeast(1)))
        cover.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(ground)
            setPadding(ui.px(28f), ui.px(24f), ui.px(28f), ui.px(24f))
            isClickable = true
            addView(word, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(retry.apply {
                text = T("pocket.setup.tryAgain")
                gravity = Gravity.CENTER
                minHeight = ui.px(48f)
                setPadding(ui.px(26f), ui.px(8f), ui.px(26f), ui.px(8f))
                background = GradientDrawable().apply { cornerRadius = 24 * ui.dp; setColor(ink) }
                isFocusable = true
                accessibilityDelegate = AsButton
                setOnClickListener { again() }
            }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ui.px(18f) })
        }
        body.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(body, LayoutParams(MATCH_PARENT, 0, 1f))
    }

    /** Puts [view], the page, under the cover. */
    fun page(view: View?) {
        page?.let(body::removeView)
        page = view
        view?.let { body.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
    }

    /** Opens on [url]'s own name. */
    fun open(url: String) {
        at(url)
        waiting()
        isOpen = true
        visibility = VISIBLE
        move(0f, 650)
    }

    /** The page in it is at [url] now. Nothing for the empty one between two pages. */
    fun at(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        address.text = TypedAddress.shown(url)
        lock.visibility = if (url.startsWith("https://")) VISIBLE else GONE // nothing locks a plain connection
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        move(1f, 450)
    }

    fun waiting() = cover(T("pocket.setup.signIn.loading"), again = false)
    fun finishing() = cover(T("pocket.setup.signIn.finishing"), again = false)
    fun failed(text: String) = cover(text, again = true)

    private fun cover(text: String, again: Boolean) {
        word.text = text
        retry.visibility = if (again) VISIBLE else GONE
        cover.animate().cancel()
        cover.alpha = 1f
        cover.visibility = VISIBLE
        page?.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** The page has drawn. */
    fun reveal() {
        if (cover.visibility != VISIBLE || retry.visibility == VISIBLE) return
        page?.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (!Motion.animatorsOn(context)) { cover.visibility = GONE; return }
        cover.animate().alpha(0f).setDuration(220).withEndAction { cover.visibility = GONE }.start()
    }

    private fun move(to: Float, ms: Long) {
        animate().cancel()
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) * 1.05f
        if (!Motion.animatorsOn(context)) { translationY = to * h; if (to > 0f) visibility = INVISIBLE; return }
        if (to == 0f) translationY = h
        animate().translationY(to * h).setDuration(ms).setInterpolator(PathInterpolator(0.2f, 0.9f, 0.25f, 1f))
            .withEndAction { if (!isOpen) visibility = INVISIBLE }.start()
    }

    private class Lock(context: Context, tint: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = tint; strokeCap = Paint.Cap.ROUND }
        private val shackle = Path().apply { moveTo(8f, 11f); lineTo(8f, 8f); arcTo(8f, 4f, 16f, 12f, 180f, 180f, false); lineTo(16f, 11f) }

        override fun onDraw(c: Canvas) {
            c.scale(width / 24f, height / 24f)
            c.drawRoundRect(5f, 11f, 19f, 20f, 2f, 2f, paint)
            c.drawPath(shackle, paint)
        }
    }
}
