/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.QrCode

private val T = Catalog("auth")

/**
 * "Join Home Assistant's Thread network" on the panel's screen (auth/ThreadJoin): a QR code for
 * `http://<panel>:8099/thread` that an administrator scans to let the panel read HA's Thread
 * dataset, and how it went. In the setup screen's look, above everything (the settings menu included,
 * which it is opened from). Shown by MainActivity from the ThreadJoin state; main thread only.
 *
 * The QR code sits beside the text on a wide screen, and above it below [STACK_BELOW_DP] (a portrait panel, #2824),
 * sized to the screen so neither is cut off.
 */
class ThreadJoinOverlay(context: Context) : FrameLayout(context) {

    /** "Close": stop offering the QR code. */
    var onClose: (() -> Unit)? = null

    var isShowing = false
        private set

    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()
    private var qrFor: String? = null
    private val autoHide = Runnable { onClose?.invoke() }

    private val qrImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val qrTile = FrameLayout(context).apply {
        background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(Color.WHITE) }
        setPadding(px(12f), px(12f), px(12f), px(12f))
        addView(qrImage, LayoutParams(-1, -1))
    }
    private val label = text(11.5f, FA, MEDIUM).apply { letterSpacing = 0.14f; isAllCaps = true }
    private val title = text(28f, TX, LIGHT).apply { letterSpacing = -0.02f; setLineSpacing(0f, 1.05f) }
    private val body = text(16f, MU, REGULAR).apply { setLineSpacing(0f, 1.3f) }
    private val status = text(14f, AMBER, REGULAR).apply { setLineSpacing(0f, 1.25f) }
    private val close = TextView(context).apply {
        textSize = 16f
        setTextColor(TX)
        typeface = MEDIUM
        background = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(S2); setStroke(px(1f).coerceAtLeast(1), BD) }
        setPadding(px(20f), px(13f), px(20f), px(13f))
        isClickable = true
        setOnClickListener { onClose?.invoke() }
    }

    /** The QR code and the text: side by side, or stacked on a narrow screen ([arrange]). */
    private val card = LinearLayout(context)
    // A short screen or large system text may need more height than the window provides.
    private val viewport = ScrollView(context).apply { addView(card, LayoutParams(-1, -2)) }

    /** The size [arrange] last laid the card out for, in px. */
    private var arrangedFor = 0 to 0

    init {
        setBackgroundColor(Color.argb(235, 10, 11, 15))
        isClickable = true
        isFocusable = true
        elevation = 26 * dp // above the settings menu (24 dp)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
            addView(close, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(20f) })
        }
        card.apply {
            background = GradientDrawable().apply { cornerRadius = 26 * dp; setColor(Color.parseColor("#15161b")); setStroke(px(1f).coerceAtLeast(1), BD) }
            addView(qrTile, LinearLayout.LayoutParams(px(QR_DP), px(QR_DP)))
            addView(column, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(viewport, LayoutParams(px(CARD_DP), -2, Gravity.CENTER))
        visibility = View.GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        arrange(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Side by side on a wide screen, the card at most [CARD_DP] wide; stacked below [STACK_BELOW_DP], the card the
     * screen's width less a gutter and the QR code as wide as fits (at most [QR_DP], and at most a third of the height,
     * so the text below it still fits). Changes the children's layout params in place: this runs inside a measure.
     */
    private fun arrange(width: Int, height: Int) {
        if (width <= 0 || (width to height) == arrangedFor) return
        arrangedFor = width to height
        val narrow = width < px(STACK_BELOW_DP)
        val cardLp = viewport.layoutParams as LayoutParams
        cardLp.width = minOf(px(CARD_DP), width - 2 * px(GUTTER_DP)).coerceAtLeast(1)
        val qrLp = qrTile.layoutParams as LinearLayout.LayoutParams
        val columnLp = (card.getChildAt(1).layoutParams as LinearLayout.LayoutParams)
        if (narrow) {
            card.orientation = LinearLayout.VERTICAL
            card.gravity = Gravity.CENTER_HORIZONTAL
            card.setPadding(px(24f), px(24f), px(24f), px(24f))
            val inner = cardLp.width - card.paddingLeft - card.paddingRight
            val tallest = if (height > 0) height / 3 else inner
            val qr = minOf(px(QR_DP), inner, tallest).coerceAtLeast(1)
            qrLp.width = qr; qrLp.height = qr
            qrLp.marginEnd = 0; qrLp.bottomMargin = px(22f)
            columnLp.width = -1; columnLp.weight = 0f
        } else {
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.setPadding(px(30f), px(26f), px(30f), px(26f))
            qrLp.width = px(QR_DP); qrLp.height = px(QR_DP)
            qrLp.marginEnd = px(30f); qrLp.bottomMargin = 0
            columnLp.width = 0; columnLp.weight = 1f
        }
    }

    /** Shows (or updates) the overlay for [s]; [url] is what the QR code opens. */
    fun render(s: ThreadJoin.State, url: String, now: Long = System.currentTimeMillis()) {
        removeCallbacks(autoHide)
        // Set at each render, not once: the overlay is reused, and the language can change between two joins.
        label.text = T("auth.thread.overlay.label")
        close.text = T("auth.thread.overlay.close")
        val armed = s is ThreadJoin.State.NeedsAdmin && now < s.until
        if (armed || s is ThreadJoin.State.Working) {
            if (qrFor != url) {
                qrImage.setImageBitmap(QrCode.bitmap(url, px(186f)))
                qrFor = url
            }
            qrTile.visibility = View.VISIBLE
        } else {
            qrTile.visibility = View.GONE
        }
        when (s) {
            is ThreadJoin.State.Joined -> {
                title.text = if (s.networkName.isEmpty()) T("auth.thread.joining.yours") else T("auth.thread.joining", "network" to s.networkName)
                body.text = T("auth.thread.overlay.router_soon")
                status.setTextColor(if (s.revoked) GREEN else AMBER)
                status.text = if (s.revoked) T("auth.thread.overlay.revoked") else T("auth.thread.overlay.not_revoked")
                postDelayed(autoHide, 8_000)
            }
            is ThreadJoin.State.Failed -> {
                title.text = T("auth.thread.overlay.failed")
                // The panel's words when it has them; a reason the radio or Home Assistant gave, as they said it.
                body.text = (s.shown?.invoke() ?: s.reason).replaceFirstChar { it.uppercase() } + "."
                status.setTextColor(ROSE)
                status.text = T("auth.thread.overlay.try_again")
            }
            else -> {
                title.text = T("auth.thread.overlay.scan")
                body.text = T("auth.thread.overlay.scan.body", "url" to url)
                status.setTextColor(if (s is ThreadJoin.State.Working) AMBER else FA)
                status.text = if (s is ThreadJoin.State.Working) T("auth.thread.overlay.working") else ""
                if (s is ThreadJoin.State.NeedsAdmin) postDelayed(autoHide, (s.until - now).coerceAtLeast(0))
            }
        }
        if (!isShowing) {
            viewport.scrollTo(0, 0)
            isShowing = true
            animate().cancel()
            alpha = 0f
            visibility = View.VISIBLE
            bringToFront()
            animate().alpha(1f).setDuration(200).start()
        }
    }

    fun hide() {
        removeCallbacks(autoHide)
        if (!isShowing) return
        isShowing = false
        animate().cancel()
        animate().alpha(0f).setDuration(200).withEndAction { if (!isShowing) visibility = View.GONE }.start()
    }

    private fun text(sp: Float, color: Int, tf: Typeface) = TextView(context).apply {
        textSize = sp; setTextColor(color); typeface = tf
    }

    private companion object {
        /** Below this width (dp) the QR code goes above the text (#2824). */
        const val STACK_BELOW_DP = 600f
        /** The card's widest, side by side. */
        const val CARD_DP = 820f
        /** Maximum side length of the QR tile. */
        const val QR_DP = 210f
        /** The screen edge around the card. */
        const val GUTTER_DP = 16f
        val S2 = Color.argb((0.08f * 255).toInt(), 255, 255, 255)
        val BD = Color.argb((0.07f * 255).toInt(), 255, 255, 255)
        val TX = Color.parseColor("#f4f4f5")
        val MU = Color.parseColor("#a1a1aa")
        val FA = Color.parseColor("#63636b")
        val AMBER = Color.parseColor("#fbbf24")
        val GREEN = Color.parseColor("#34d399")
        val ROSE = Color.parseColor("#fb7185")
        val LIGHT: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
