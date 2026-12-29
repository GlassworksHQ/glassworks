/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter

/** The bar over the picture and what's in it, HA's own colors unless a theme sets them. */
internal class PictureCaptions(private val ctx: VitroCardContext, private val config: CardConfig) {
    private val barFill get() = ctx.componentInk("ha-picture-card-background-color") ?: 0x4D000000
    val barText get() = ctx.componentInk("ha-picture-card-text-color") ?: Color.WHITE

    /**
     * The bar's name or title, `white-space: nowrap; text-overflow: ellipsis`, cut where GeckoView cuts it: a narrow
     * picture-glance's title shows its first letters clipped where no letter fits before the "…"
     * (x-census-picture-glance-camera-ids-titled at 150 px: "F", not a lone "…").
     */
    val title = GeckoCutText(ctx.context).apply {
        pageParagraph = true
        val scaled = ctx.scaledSp(13f)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
        setTextColor(barText)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** `--ha-font-size-l`: a footer's name and state, and picture-glance's title on a line twice as high. */
    private val largeCss = ctx.pageSize(PageSize.L)
    /** The footer's state, at the end when the name shows too. */
    val state = textView(ctx, largeCss, barText, Inter.REGULAR).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        transformationMethod = PageParagraph
    }

    /** picture-glance's title, null where it's only spaces: HTML draws none of those, so the bar has no line for them. */
    val glanceTitle: String? = config.title?.takeUnless { t -> t.isNotEmpty() && t.all { it in " \t\n\r\u000C" } }

    val showName = config.raw.defaultOn("show_name")
    val showState = config.raw.defaultOn("show_state")
    val glanceEntities = if (config.type == "picture-glance") config.entities().filter { it.isEntity } else emptyList()

    fun attach(host: FrameLayout, buildGlanceIcons: (List<EntityRowConfig>, Boolean, Boolean) -> View): View? {
        val footer = if (config.type == "picture-entity" && (showName || showState)) {
            // hui-picture-entity-card's footer: 16 px white text on rgba(0,0,0,.3), 16 px padding; name and state
            // spread apart, or one of them centered (`.single`).
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(largeCss))
            title.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(largeCss))
            title.gravity = Gravity.CENTER_VERTICAL or if (showName && showState) Gravity.START else Gravity.CENTER_HORIZONTAL
            val bar = if (showName && showState) {
                // `.footer.both`: the footer's ellipsis is on a flex container, which never draws one; its name and
                // state keep their whole width and, past the footer, are clipped at its padding box (PictureFooterBoth).
                title.ellipsize = null
                PictureFooterBoth(ctx.context).apply {
                    addView(title, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                    addView(state, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                }
            } else {
                FrameLayout(ctx.context).apply { addView(title, LayoutParams(MATCH_PARENT, ctx.px(48f))) }
            }
            bar.setBackgroundColor(barFill)
            bar.setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            host.addView(bar, LayoutParams(MATCH_PARENT, ctx.px(48f), Gravity.BOTTOM))
            bar
        } else if (config.type == "picture-glance") {
            // hui-picture-glance-card's .box: rgba(0,0,0,.3), 4 px 8 px padding, as tall as what's in it (48 px with icons,
            // 40 with a title alone, #3707); the title 16 px / 500 on a 32 px line 8 px in; then the entities' 40 px icon
            // buttons in two rows, the ones that open More Info and the ones that toggle, spread out as the box's
            // `justify-content: space-between` does.
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(largeCss))
            title.cssTypeface = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.MEDIUM), ctx.scaledSp(largeCss))
            val forceDialog = config.raw.optBoolean("force_dialog", false)
            val cardShowState = config.raw.opt("show_state") == true
            val (toggles, dialogs) = glanceEntities.partition { !forceDialog && it.entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE }
            val bar = GlanceBar(ctx.context).apply {
                // `.box` lies beside the image that has the card's actions: a press on it isn't one on the picture.
                isClickable = true
                VitroAccess.notAControl(this)
                setBackgroundColor(barFill)
                setPadding(ctx.px(16f), ctx.px(4f), ctx.px(8f), ctx.px(4f))
                if (!glanceTitle.isNullOrEmpty()) minimumHeight = ctx.px(8f + 2f * largeCss * ctx.theme.fontScale)
                addView(title, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(dialogs, true, cardShowState), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(toggles, false, cardShowState), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            host.addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            bar
        } else null

        return footer?.also { bar ->
            ctx.onColors(bar) {
                bar.setBackgroundColor(barFill)
                title.setTextColor(barText)
                state.setTextColor(barText)
            }
        }
    }
}
