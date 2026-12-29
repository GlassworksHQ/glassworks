/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.frame.Input
import dev.glassworks.glassworks
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass
import dev.glassworks.ui.QrCode

private val T = Catalog("auth")

/** Above Settings while an administrator shares the home's Thread network. Main thread. */
class ThreadJoinOverlay(context: Context, private val input: Input = context.glassworks.frame.input) : FrameLayout(context) {
    var onClose: (() -> Unit)? = null
    var isShowing = false
        private set

    private val autoHide = Runnable { onClose?.invoke() }
    private var qrFor: String? = null
    private val dp = resources.displayMetrics.density
    private val qr by lazy {
        ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(Color.WHITE) }
            val margin = (12 * dp).toInt()
            setPadding(margin, margin, margin, margin)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    // MainActivity installs this host at launch. Build the actual page only for a join.
    private val page by lazy { SetupMessage(context, qr).also { addView(it) } }

    init {
        isClickable = true
        isFocusable = true
        elevation = 26 * dp
        visibility = GONE
    }

    fun render(s: ThreadJoin.State, url: String, now: Long = System.currentTimeMillis()) {
        removeCallbacks(autoHide)
        page.label.text = T("auth.thread.overlay.label")
        page.buttons.removeAllViews()
        if (input == Input.TOUCH) page.action(T("auth.thread.overlay.close")) { if (isShowing) onClose?.invoke() }
        val armed = s is ThreadJoin.State.NeedsAdmin && now < s.until
        if (armed || s is ThreadJoin.State.Working) {
            if (qrFor != url) {
                qr.setImageDrawable(null)
                qrFor = url
            }
            qr.visibility = VISIBLE
        } else {
            clearQr()
        }
        when (s) {
            is ThreadJoin.State.Joined -> {
                page.title.text = if (s.networkName.isEmpty()) T("auth.thread.joining.yours") else T("auth.thread.joining", "network" to s.networkName)
                page.body.text = T("auth.thread.overlay.router_soon")
                if (s.revoked) {
                    page.update(1f, Glass.GREEN, T("auth.thread.overlay.revoked"))
                    postDelayed(autoHide, 8_000)
                } else {
                    page.update(.55f, Glass.AMBER, T("auth.thread.overlay.not_revoked"))
                    if (input == Input.NONE) postDelayed(autoHide, 30_000)
                }
            }
            is ThreadJoin.State.Failed -> {
                page.title.text = T("auth.thread.overlay.failed")
                page.body.text = (s.shown?.invoke() ?: s.reason).replaceFirstChar { it.uppercase() } + "."
                page.update(.1f, Glass.ROSE, T("auth.thread.overlay.try_again"))
            }
            else -> {
                page.title.text = T("auth.thread.overlay.scan")
                val words = T("auth.thread.overlay.scan.body", "url" to url)
                // Keep the address intact, including its punctuation, even on a narrow panel.
                page.scan(words, url)
                if (s is ThreadJoin.State.Working) page.update(.75f, Glass.AMBER, T("auth.thread.overlay.working"))
                else page.update(.55f)
                if (s is ThreadJoin.State.NeedsAdmin) postDelayed(autoHide, (s.until - now).coerceAtLeast(0))
            }
        }
        if (!isShowing) {
            isShowing = true
            visibility = VISIBLE
            bringToFront()
            page.enter()
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val url = qrFor ?: return
        val side = qr.width - qr.paddingLeft - qr.paddingRight
        if (side > 0 && (qr.drawable as? BitmapDrawable)?.bitmap?.width != side) {
            qr.setImageBitmap(QrCode.bitmap(url, side).apply { density = Bitmap.DENSITY_NONE })
        }
    }

    private fun clearQr() {
        qr.visibility = GONE
        qr.setImageDrawable(null)
        qrFor = null
    }

    fun hide() {
        removeCallbacks(autoHide)
        if (!isShowing) return
        isShowing = false
        page.leave {
            if (!isShowing) {
                visibility = GONE
                clearQr()
            }
        }
    }
}
