/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssTextShadow
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.TextCast
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.hasConfiguredAction
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.engine.vitro.ui.withNoSurfaceCss
import kotlin.math.roundToInt

/**
 * Native HA `markdown` card with live Jinja2 template support via `render_template`. The content goes through the
 * same pipeline as HA's `ha-markdown` ([MarkdownRenderer]): `marked`, HA's sanitizer (inline `style` and `class`
 * are dropped), then the browser defaults, HA's markdown styles and the card's card-mod sheets. The card's `"."`
 * sheet styles `ha-card` and `ha-markdown` (and its custom properties, such as `--card-text-align`, flow into the
 * Markdown); the `"ha-markdown$"` sheet styles the rendered elements. Templates in the content and in either sheet
 * re-render the card when they change. Vitro doesn't ask for `strict` templates as HA's card does: with it a misspelled
 * variable empties the whole card, without it the rest of the text shows with a blank there. On purpose (#3738). `text_only: true` drops the card surface and pads `2px 4px`, like HA.
 */
class MarkdownCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx), ExactHeight, MeasuresFromOriginY {
    private val column: LinearLayout
    private val header: TextView?
    private val titleText = config.title
    private var hostInsetsPx = 0f

    /**
     * The card's exact height, into the next card (#2912, #3244): its blocks' as its root column stacks them ([MdColumn],
     * #2647), the header's (its 28.8 CSS px line and its paddings) and the card's paddings. None with a failure, or in a
     * slot that stretched the card past its content.
     */
    override val exactHeightPx: Float
        get() {
            if (body.childCount != 1 || failure != null || getChildAt(0) !== column) return Float.NaN
            // A stretched slot owns its height. The content's fraction no longer applies.
            if (column.measuredHeight + paddingTop + paddingBottom != measuredHeight) return Float.NaN
            val content = (body.getChildAt(0) as? MdColumn)?.stack?.exactHeight ?: return Float.NaN
            return paddingTop + paddingBottom + (header?.exactTextPx(1.2f * header.textSize) ?: 0f) + hostInsetsPx + content
        }

    /** The `ha-markdown-element` box the rendered content fills, rebuilt on each update. */
    val body = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; unclip() }

    /** The `ha-markdown` host: its padding comes from HA's card styles and the card's sheet. */
    private val host = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; unclip() }
    private val renderer = MarkdownRenderer(ctx)
    private val textOnly = config.raw.optBoolean("text_only", false)
    private val hasHeader = !textOnly && config.title != null
    private var content: String? = null
    private var cardCss: String? = null
    private var cardSheet = MdSheet.EMPTY
    private var markdownCss: String? = null
    private var markdownSheet = MdSheet.EMPTY

    init {
        if (textOnly) {
            dropSurface()
            elevation = 0f
        }
        // Content taller than the card's slot overflows visibly, as `ha-markdown` does in the browser (its padding
        // box is no clip): a 56 px text-only card with a big heading keeps its descenders.
        column = object : LinearLayout(ctx.context) {
            // Laid out at its natural height even when the card's slot is shorter: a squeezed last line would
            // lose its descenders, where the browser lets the content overflow.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else heightMeasureSpec
                super.onMeasure(widthMeasureSpec, h)
            }
        }.apply { orientation = LinearLayout.VERTICAL; unclip() }
        if (textOnly) unclip()
        if (hasHeader) {
            // ha-card's `h1.card-header` (frontend 20261125.1): 24 px on `--ha-line-height-condensed` (1.2), -0.012em,
            // `padding: var(--ha-space-5) var(--ha-space-4) var(--ha-space-6)`. Its 28.8 px line is 43.2 device px at
            // 1.5x, its baseline 34.1 under the line's top as GeckoView splits it: the TextView's own 42 px line, its
            // baseline 33 down, put the title a px high and everything under it 1.2 px high
            // (x-census-markdown-titled-sections-full-width, #1437). As the glance card's, a word wider than the card
            // stays whole ([CssBlockText], #1440).
            header = cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = config.title
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
            }
            column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else {
            header = null
        }
        host.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(host, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // hui-markdown-card: interactive whenever any action is configured and not `none` (#3354). Links inside the
        // rendered text take gestures that start on a link ([MdLinkSpan.Touch]), so tapping, double-tapping, or
        // long-pressing a link never triggers the card's own actions.
        val interactive = hasConfiguredAction(config.raw, "tap_action") ||
            hasConfiguredAction(config.raw, "hold_action") ||
            hasConfiguredAction(config.raw, "double_tap_action")
        if (interactive) {
            bindHaActions(ctx, config.raw, config.entity, defaultTap = "none", defaultHold = "none")
            isClickable = true
            isFocusable = true
            applyCardRipple(this, if (textOnly) 0f else ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark) { cardRipple(ctx.secondaryInk) }
            VitroAccess.role(this, A11yRole.BUTTON)
        }

        val cardMod = config.raw.optJSONObject("card_mod")
        withOwnCss(ThemeResolver.cardStyle(config.raw, ctx.theme.vars)?.takeIf { !isTemplate(it) })?.let { css -> // as [activeCardCss] is
            cardCss = css
            cardSheet = MdSheet.parse(css)
        }
        ThemeResolver.cardModSheet(cardMod, "ha-markdown$")?.let { css ->
            if (isTemplate(css)) {
                renewing { ctx.subscribeCardModTemplate(css, config.source, ::setMarkdownCss) }
            } else {
                markdownCss = css
                markdownSheet = MdSheet.parse(css)
            }
        }
        if (ctx.scope.colors != null) {
            var inherited = ctx.markdownVars()
            ctx.onColors(host) {
                val now = ctx.markdownVars()
                if (inherited != now) {
                    inherited = now
                    rerender()
                }
            }
        }
        val rawContent = config.raw.text("content").orEmpty()
        if (isMarkdownTemplate(rawContent)) {
            // HA's card renders with the variables `config` and `user`, the signed-in user's name (`hui-markdown-card.ts`
            // _subscribeRenderTemplate), and subscribes again when `hass.user` changes: HA's own view header greets
            // "Welcome {{ user }}", and a name changed in HA greets the new one ([VitroCardContext.watchToken] tells
            // of the user HA sends again). HA re-sends a template on reconnects too: only a changed text is laid out again.
            renewing {
                var user: String? = null
                var unsubscribe: (() -> Unit)? = null
                var ended = false
                var generation = 0
                fun subscribe() {
                    val name = ctx.haUser().optString("name", "").ifEmpty { null }
                    if (ended || (unsubscribe != null && name == user)) return
                    val current = ++generation
                    user = name
                    unsubscribe?.invoke()
                    val template = withTemplateCardVariables(rawContent, null, null, name, config.raw)
                    unsubscribe = ctx.whileShown.subscribeTemplate(template) { rendered ->
                        ctx.main.post {
                            // An old user or a detached card can still have a result in the main queue.
                            if (generation == current && unsubscribe != null && rendered != content) {
                                content = rendered
                                rerender()
                            }
                        }
                    }
                }
                subscribe()
                val unwatch = ctx.watchToken { ctx.main.post { subscribe() } }
                ({
                    ended = true
                    generation++
                    unwatch()
                    unsubscribe?.invoke()
                    unsubscribe = null
                })
            }
        } else {
            content = rawContent
            rerender()
        }
    }

    private fun isMarkdownTemplate(s: String) = isTemplate(s) || "{#" in s

    private fun android.view.ViewGroup.unclip() {
        clipChildren = false
        clipToPadding = false
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        syncSideClip()
    }

    /**
     * HA's markdown card is `ha-card { overflow-y: auto }` (hui-markdown-card.ts), which makes `overflow-x` auto too:
     * content wider than the card (a table whose `white-space: nowrap` cells don't fit) is cut at the card's sides, its
     * padding included. Only while something spills sideways does the card clip, and only across: its content keeps
     * overflowing past its top and bottom as before. A clip bound, unlike drawing code, is also what Android's
     * visible-rect walk (the device run's text reading) clips to.
     */
    private fun syncSideClip() {
        val want = if (spillsSideways(this, 0)) Rect(0, -SIDE_CLIP_REACH, width, height + SIDE_CLIP_REACH) else null
        if (want != clipBounds) clipBounds = want
    }

    private fun spillsSideways(group: android.view.ViewGroup, x: Int): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c.visibility == GONE) continue
            val l = x + c.left
            if (l < 0 || l + c.width > width) return true
            if (c is android.view.ViewGroup && spillsSideways(c, l)) return true
        }
        return false
    }

    // hui-markdown-card.ts:371: `.text-only` beats plain `ha-card`, yields to `ha-card.text-only` and `!important`.
    override fun withOwnCss(style: String?): String? = if (textOnly) withNoSurfaceCss(style) else style

    private fun setMarkdownCss(css: String) {
        if (css == markdownCss) return
        markdownCss = css
        markdownSheet = MdSheet.parse(css)
        rerender()
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val css = activeCardCss
        if (css != cardCss) {
            cardCss = css
            cardSheet = MdSheet.parse(css)
            rerender()
        } else {
            // card-mod just rebuilt the surface: the cascade's fill goes back on it.
            cascadeFill?.let { fillFromCascade(it) }
        }
    }

    /** The card's fill from the cascade (a `:has()` rule), when it has one; see [rerender]. */
    private var cascadeFill: Int? = null

    private fun rerender() {
        val md = content ?: return
        // The card's host > ha-card > ha-markdown, styled by HA's card styles and the card's "." sheet (whose `:host`
        // is that host: its custom properties, `--card-text-align` say, flow into the card).
        val classes = listOfNotNull("text-only".takeIf { textOnly }, "with-header".takeIf { hasHeader }).joinToString(" ")
        val cardHost = MdNode("hui-markdown-card", mapOf(CssSelector.HOST_ATTR to ""))
        val haCard = cardHost.add(MdNode("ha-card", if (classes.isEmpty()) emptyMap() else mapOf("class" to classes)))
        val haMarkdown = haCard.add(MdNode("ha-markdown"))
        MdCascade.apply(cardHost, renderer.defaultRootStyle(), listOf(CARD_HOST to 1, cardSheet to 2, CARD_STYLES to 3), ctx.theme.vars, pageRtl(this))
        // A card rule the surface's own reading can't place (`ha-card:has(ha-markdown) { background }`, which needs
        // the card's content): the cascade's background for ha-card fills the card.
        cascadeFill = if (!textOnly && cardCss?.contains(":has(") == true) haCard.style?.background else null
        cascadeFill?.let { fillFromCascade(it) }
        header?.let { TextCast.set(it, haCard.style!!.textShadow.takeIf { s -> s != CssTextShadow.NONE }, ctx.dp) }
        val ms = haMarkdown.style!!
        hostInsetsPx = (ms.padding[0] + ms.padding[2]) * ctx.dp
        host.setPadding(
            (ms.padding[3] * ctx.dp).roundToInt(), (ms.padding[0] * ctx.dp).roundToInt(),
            (ms.padding[1] * ctx.dp).roundToInt(), (ms.padding[2] * ctx.dp).roundToInt(),
        )
        renderer.render(md, body, ms, markdownSheet)
        relayoutFromRoot()
    }

    /**
     * New content must reach a layout pass even when an ancestor still holds a layout request from an earlier pass
     * (requestLayout stops at such an ancestor, and the card would keep its old, maybe empty, size until something
     * else relaid that branch out: seen live on the tablet's horizontal stack-in-card). Marks the path up to the
     * root for layout, then asks the root for a pass.
     */
    private fun relayoutFromRoot() {
        if (!isAttachedToWindow) return
        var v: View? = this
        var top: View = this
        while (v != null) {
            v.forceLayout()
            top = v
            v = v.parent as? View
        }
        top.requestLayout()
        requestLayout()
    }

    private companion object {
        /** How far past its top and bottom the side clip reaches ([syncSideClip]): overflow there stays visible. */
        const val SIDE_CLIP_REACH = 100_000

        /** `ha-card`'s own `:host` styles: below anything card-mod says about `ha-card`. */
        val CARD_HOST = MdSheet.parse("ha-card { color: var(--primary-text-color); display: block }")

        /** `hui-markdown-card`'s styles: adopted, so they win ties against card-mod. */
        val CARD_STYLES = MdSheet.parse(
            """
            ha-markdown { display: block; padding: 16px; text-align: var(--card-text-align, inherit) }
            .with-header ha-markdown { padding: 0 16px 16px }
            .text-only ha-markdown { padding: 2px 4px }
            """.trimIndent(),
        )
    }
}

/** A live answer replaces the build-time variables, including when it withdraws one. */
internal fun VitroCardContext.markdownVars(): Map<String, String?> {
    scope.colors?.let { return buildMap { it.current().copyLocalInto(this) } }
    return if (cardVars.isEmpty()) emptyMap() else cardVars.mapValues { (_, v) -> v.takeUnless { it.equals("initial", true) } }
}

internal object MarkdownCardSpec : CardSpec(
    type = "markdown",
    build = { MarkdownCardView(ctx, card) },
    masonry = MasonrySize.Static {
        if (raw.has("card_size")) (raw.opt("card_size") as? Number) ?: 0 // a null size adds 0, as in HA's masonry
            else Math.round(raw.text("content").orEmpty().split("\n").size / 2.0).toInt() + (if (titled()) 1 else 0)
    },
    fullHeight = true,
    configError = { if (!truthy("content")) "Content required" else null },
)
