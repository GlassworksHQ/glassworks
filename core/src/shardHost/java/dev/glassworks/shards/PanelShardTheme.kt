/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.OverlayStage.StageLook

/** The same type, card and controls as overlays over the dashboard. No views or activity references kept. */
internal class PanelShardTheme(
    private val panel: Context,
    private val pick: () -> Themes.Pick = { KioskPrefs(panel).overlayPick },
) : ShardTheme {
    private fun look() = OverlayLook(pick().palette)

    override val regular get() = Inter.typeface(panel, Inter.REGULAR, BODY_SP)
    override val medium get() = Inter.typeface(panel, Inter.MEDIUM, Glass.BUTTON_SP)
    override val bold get() = Inter.typeface(panel, Inter.BOLD, TITLE_SP)
    override val textPrimary get() = look().glassInk
    override val textSecondary get() = look().colors.mu
    override val surface get() = look().glass
    override val accent get() = look().glassAccent
    override val positive get() = if (look().light) DEEP_GREEN else Glass.GREEN
    override val negative get() = if (look().light) DEEP_ROSE else Glass.ROSE
    override val cornerRadiusPx get() = CARD_RADIUS_DP * panel.resources.displayMetrics.density

    // Glass pills size to the font and padding. Measure one so font scaling and rounding agree too.
    override val buttonHeightPx get() = Glass(panel, look().colors).primary("").apply { measure(0, 0) }.measuredHeight

    override fun title(context: Context, text: String) = Glass(context, look().colors).heading(TITLE_SP).also { it.text = text; it.setTag(ROLE, Style(it, title = true)) }
    override fun body(context: Context, text: String) = Glass(context, look().colors).text(BODY_SP, textSecondary).also { it.text = text; it.setTag(ROLE, Style(it)) }

    override fun button(context: Context, text: String, kind: ButtonKind): TextView {
        val l = look()
        return with(Glass(context, l.colors)) {
            when (kind) {
                ButtonKind.PRIMARY -> primary(text)
                ButtonKind.POSITIVE -> action(text, if (l.light) DEEP_GREEN else Glass.GREEN).also { if (l.light) it.setTextColor(Color.WHITE) }
                ButtonKind.NEGATIVE -> action(text, if (l.light) DEEP_ROSE else Glass.ROSE).also { if (l.light) it.setTextColor(Color.WHITE) }
                ButtonKind.QUIET -> ghost(text)
            }.also { it.setTag(ROLE, Style(it, kind)) }
        }
    }

    private class Style(view: TextView, val button: ButtonKind? = null, val title: Boolean = false) {
        private val size = view.textSize
        private val face = view.typeface
        private val spacing = view.letterSpacing
        private val height = view.minimumHeight
        private val padding = Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        var restore: (() -> Unit)? = null

        private fun matchesPadding(view: TextView) = padding.left == view.paddingLeft && padding.top == view.paddingTop &&
            padding.right == view.paddingRight && padding.bottom == view.paddingBottom

        fun compact(view: TextView, sp: Float, cardFace: Typeface) {
            val resize = view.textSize == size
            val reface = view.typeface === face
            val track = title && view.letterSpacing == spacing
            val shorten = button != null && view.minimumHeight == height
            val inset = button != null && matchesPadding(view)
            if (resize) view.textSize = sp
            if (reface) view.typeface = cardFace
            if (track) view.letterSpacing = -0.016f
            val dp = view.resources.displayMetrics.density
            if (shorten) view.minimumHeight = (44 * dp).toInt()
            if (inset) {
                val x = (14 * dp).toInt()
                val y = (10 * dp).toInt()
                view.setPadding(x, y, x, y)
            }
            // A shard can restyle a view while it is up. Undo only our own changes.
            val applied = Style(view)
            restore = {
                if (resize && view.textSize == applied.size) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                if (reface && view.typeface === applied.face) view.typeface = face
                if (track && view.letterSpacing == applied.spacing) view.letterSpacing = spacing
                if (shorten && view.minimumHeight == applied.height) view.minimumHeight = height
                if (inset && applied.matchesPadding(view)) view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            }
        }
    }

    companion object {
        // The shard builds its views before it chooses urgent. Remember only controls we made, including for older
        // shards. Leave the shard's own text, images and unkeyed tags alone.
        private const val ROLE = 0x7f_ff_00_02

        fun isTitle(view: TextView) = (view.getTag(ROLE) as? Style)?.title == true

        fun onCard(view: View) {
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) onCard(view.getChildAt(i))
                return
            }
            if (view !is TextView) return
            val style = view.getTag(ROLE) as? Style ?: return
            val sp = if (style.title) 18f else 14f
            style.compact(view, sp, Inter.typeface(view.context, when {
                style.title -> 600
                style.button != null -> Inter.MEDIUM
                else -> Inter.REGULAR
            }, sp))
        }

        fun onStage(view: View, look: StageLook?) {
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) onStage(view.getChildAt(i), look)
                return
            }
            if (view !is TextView) return
            val style = view.getTag(ROLE) as? Style ?: return
            style.restore?.invoke()
            style.restore = null
            if (look == null) return
            // Capture the shard’s actual colors just before the stage borrows the view.
            val ink = view.textColors
            val background = view.background
            style.restore = {
                view.setTextColor(ink)
                if (style.button != null) view.background = background
            }
            if (style.button != null) stageButton(view, style.button, look)
            else view.setTextColor(if (style.title) look.ink else look.hint)
        }

        fun stageButton(view: TextView, kind: ButtonKind, look: StageLook) {
            val fill = when (kind) {
                ButtonKind.QUIET -> look.raised
                ButtonKind.PRIMARY -> look.primaryBg
                ButtonKind.POSITIVE -> if (look.isLight) DEEP_GREEN else Glass.GREEN
                ButtonKind.NEGATIVE -> look.rose
            }
            view.setTextColor(when (kind) {
                ButtonKind.QUIET -> look.ink
                ButtonKind.PRIMARY -> look.primaryFg
                else -> if (look.isLight) Color.WHITE else Themes.INK_DARK
            })
            val edge = if (kind == ButtonKind.QUIET) look.edgeStrong else Color.TRANSPARENT
            view.background = Glass(view.context).surface(999f, fill, edge)
        }

        const val CARD_RADIUS_DP = 24f
        private const val TITLE_SP = 26f
        private const val BODY_SP = 19f
        /** Light-mode green and rose pills with white ink (>= 4.69:1 contrast). */
        internal const val DEEP_GREEN = 0xff15803d.toInt()
        internal const val DEEP_ROSE = 0xffe11d48.toInt()
    }
}
