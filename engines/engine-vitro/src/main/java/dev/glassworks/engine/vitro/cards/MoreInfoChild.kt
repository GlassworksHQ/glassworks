/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * A view of its own inside the More Info dialog, as HA's `show-child-view` opens one (`ha-more-info-dialog`'s
 * `_childViewStack`): a vacuum's clean-areas view. While it shows, the header's Close is HA's back chevron (`ha-icon-button-prev`) ("Back to
 * info"), its title is [title] over the entity's whole name, the History button goes, and [headerAction] (HA's
 * `viewHeaderTag`) takes its place. [content] fills the dialog's body with no padding of the sheet's (HA's child view
 * has none), [footer] is its sticky footer, [bind] hears the entity's state (and every redraw of the cards, as display
 * data arrives), and [release] runs when it goes. Back, Escape and the arrow go back to the
 * dialog ([MoreInfoHost.closeChild]), as does the child itself when it's done (HA's `close-child-view`).
 */
internal class MoreInfoChild(
    val title: String,
    val content: View,
    val footer: View? = null,
    val headerAction: View? = null,
    val bind: (dev.glassworks.engine.vitro.data.EntityState?) -> Unit = {},
    val release: () -> Unit = {},
    val rebuild: (() -> Unit)? = null,
)

/** Coalesces rapid font arrivals (e.g. Google Fonts subsets) into a single More Info refresh (#3493). */
internal const val MORE_INFO_FONT_REBUILD_BATCH_MS = 50L

/** Refreshes web fonts on all [TextView]s inside [root] in place without tearing down streams, history or controls (#3493). */
internal fun refreshMoreInfoFontsInPlace(ctx: VitroCardContext, root: View) {
    fun walk(v: View) {
        if (v is TextView) {
            val tf = v.typeface
            val weight = if (Build.VERSION.SDK_INT >= 28) {
                tf?.weight?.takeIf { it > 0 } ?: if (tf?.isBold == true) 700 else 400
            } else {
                if (tf?.isBold == true) 700 else 400
            }
            val italic = tf?.isItalic == true
            val sizeCss = (v.textSize / ctx.dp).takeIf { it.isFinite() && it > 0f } ?: 14f
            v.cssTypeface = VitroFonts.typeface(ctx.context, weight, sizeCss, italic = italic)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    root.requestLayout()
    root.invalidate()
}

/** Collects all [EditText] fields inside [root] in tree order so typed text survives a font rebuild (#3493). */
internal fun collectMoreInfoEditTexts(root: View): List<EditText> {
    val out = ArrayList<EditText>()
    fun walk(v: View) {
        if (v is EditText) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    return out
}

/**
 * Restores [scroll] to [targetY] after a font rebuild, tracking layout growth (including async Details YAML mode)
 * until [targetY] is reached or the user interacts with the sheet (#3493).
 */
internal class MoreInfoScrollRestore(
    private val scroll: ScrollView,
    private val body: View,
    private val targetY: Int,
) : View.OnLayoutChangeListener {
    private var active = false
    private var lastApplied = 0
    private val apply = Runnable { step() }

    fun start() {
        if (targetY <= 0) return
        active = true
        body.addOnLayoutChangeListener(this)
        scroll.post(apply)
    }

    fun cancel() {
        if (!active) return
        active = false
        body.removeOnLayoutChangeListener(this)
        scroll.removeCallbacks(apply)
    }

    override fun onLayoutChange(v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
        if (!active) return
        if (b - t != ob - ot) step()
    }

    private fun step() {
        if (!active) return
        // Stop if the user scrolled away since our last restore step.
        if (scroll.scrollY != lastApplied && scroll.scrollY != 0) return cancel()
        val maxY = (body.height - scroll.height).coerceAtLeast(0)
        val next = minOf(targetY, maxY)
        if (next > 0) {
            scroll.scrollTo(0, next)
            lastApplied = scroll.scrollY
        }
        if (maxY >= targetY && scroll.scrollY >= targetY) cancel()
    }
}

/**
 * Batches late web-font refreshes for an open [MoreInfoSheet], defers while a finger is down, keeps live camera/History
 * views in place, and preserves typed inputs and ScrollView position across body/child rebuilds (#3493).
 */
internal class MoreInfoFontRefresher(
    private val ctx: VitroCardContext,
    private val body: ViewGroup,
    private val isActive: () -> Boolean,
    private val guardedBuild: (() -> Unit) -> Unit,
    private val refreshHeader: () -> Unit,
    private val shouldRefreshInPlace: () -> Boolean,
    private val activeChild: () -> MoreInfoChild?,
    private val buildBody: () -> Unit,
) {
    private var activeTouch = false
    private var pending = false
    var rebuilding = false
        private set
    var rebuilds = 0
        private set
    private var scrollRestore: MoreInfoScrollRestore? = null
    private val task = Runnable { run() }

    fun beforeTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouch = true
                scrollRestore?.cancel()
                scrollRestore = null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeTouch = false
        }
    }

    fun afterTouch() {
        if (!activeTouch && pending) {
            pending = false
            schedule()
        }
    }

    fun request() {
        if (!isActive()) return
        if (activeTouch) {
            pending = true
            return
        }
        schedule()
    }

    fun release() {
        ctx.main.removeCallbacks(task)
        pending = false
        scrollRestore?.cancel()
        scrollRestore = null
    }

    private fun schedule() {
        if (!isActive()) return
        ctx.main.removeCallbacks(task)
        ctx.main.postDelayed(task, MORE_INFO_FONT_REBUILD_BATCH_MS)
    }

    private fun run() {
        if (!isActive()) return
        if (activeTouch) {
            pending = true
            return
        }
        guardedBuild {
            rebuilds++
            refreshHeader()
            if (shouldRefreshInPlace()) {
                refreshMoreInfoFontsInPlace(ctx, body)
                return@guardedBuild
            }
            val sv = body.parent as? ScrollView
            val y = sv?.scrollY ?: 0
            scrollRestore?.cancel()
            scrollRestore = null
            rebuilding = true
            try {
                val currentChild = activeChild()
                if (currentChild != null) {
                    currentChild.rebuild?.invoke() ?: refreshMoreInfoFontsInPlace(ctx, body)
                } else {
                    val inputs = collectMoreInfoEditTexts(body)
                    val saved = if (inputs.isNotEmpty()) Typed.of(inputs, unsent = inputs.any { it.length() > 0 }) else null
                    buildBody()
                    if (saved != null) {
                        val rebuilt = collectMoreInfoEditTexts(body)
                        if (rebuilt.size == inputs.size) saved.putIn(rebuilt) { et, text -> et.setText(text) }
                    }
                }
            } finally {
                rebuilding = false
            }
            if (y > 0 && sv != null) scrollRestore = MoreInfoScrollRestore(sv, body, y).also { it.start() }
        }
    }
}
