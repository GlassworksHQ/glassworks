/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import org.json.JSONObject
import java.net.URI
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.withNoSurfaceCss

/** The config checks of HA's small cards' `setConfig`: the error HA's card shows instead, or null when it builds. */
object SmallCardConfigs {
    /**
     * What HA 2026.11 shows for a `section` card: the type is always loaded, but no `hui-section-card` element
     * exists, so the card fails to build and HA's error card shows its generic title (captured against the pinned
     * frontend: the `section-card` parity case).
     */
    const val SECTION_CARD_ERROR = "Configuration error"

    private val VALID_ENTITY_ID = Regex("""^\w+\.\w+$""")

    /** `hui-date-card`: a `time_zone` must be a zone Intl knows (an IANA name); none is the user's or HA's. */
    fun dateError(card: CardConfig): String? = dateError(card.raw)
    fun dateError(raw: JSONObject): String? {
        val tz = raw.truthyText("time_zone") ?: return null
        return if (tz in java.util.TimeZone.getAvailableIDs()) null else "Invalid time zone: $tz"
    }

    /** `hui-statistic-card`: an entity (or external statistic), a `stat_type` and a `period`. */
    fun statisticError(card: CardConfig): String? = statisticError(card.raw, card.entity)
    fun statisticError(raw: JSONObject, entity: String?): String? {
        val id = entity ?: return "Entity must be specified"
        if (raw.truthyText("stat_type") == null) return "Statistic type must be specified"
        if (!raw.has("period") || raw.isNull("period") || raw.opt("period") == "") return "Period must be specified"
        if (':' !in id && !VALID_ENTITY_ID.matches(id)) return "Invalid entity"
        return null
    }

    /** `hui-alert-card`: an entity of [AlertCardView.ALERT_DOMAINS], string colors and a boolean `pulse`. */
    fun alertError(card: CardConfig): String? = alertError(card.raw, card.entity)
    fun alertError(raw: JSONObject, entity: String?): String? {
        val id = entity.orEmpty()
        val badType = { key: String -> raw.has(key) && raw.opt(key) !is String }
        if (!VALID_ENTITY_ID.matches(id) || badType("alert_color") || badType("clear_color") ||
            (raw.has("pulse") && raw.opt("pulse") !is Boolean)
        ) {
            return "Invalid configuration"
        }
        if (id.substringBefore('.') !in AlertCardView.ALERT_DOMAINS) {
            return "Specify an entity from within the ${AlertCardView.ALERT_DOMAINS.joinToString(", ")} domains"
        }
        return null
    }

    /** `hui-iframe-card`: a `url`, and none that would run script (`javascript:` and the like). */
    fun iframeError(card: CardConfig): String? = iframeError(card.raw)
    fun iframeError(raw: JSONObject): String? {
        val url = raw.truthyText("url") ?: return "URL required"
        if (EntityRowConfig.unsafeUrl(url)) return "Invalid URL"
        return null
    }
}

/**
 * HA's `iframe` card (`hui-iframe-card`): its `url` in a frame, in a browser island of its own (a page that holds
 * nothing but that frame), so only the page the card shows runs web code. As in HA:
 * - The frame is `aspect_ratio` of the card's width tall (`50%` by default; `16:9`, `16x9` and `2` work too), except
 *   in a panel view or a sections grid, where it fills the card.
 * - `sandbox` is HA's (`allow-forms allow-popups allow-pointer-lock allow-same-origin allow-scripts allow-modals
 *   allow-downloads`, plus `allow-top-navigation-by-user-activation` with `allow_open_top_navigation`), or none with
 *   `disable_sandbox`; `allow` is the card's, `fullscreen` by default.
 * - `title` is the card's header, `hide_background` drops the card's surface.
 * - When Home Assistant is served over https, a page that isn't shows HA's error instead.
 *
 * Its page lives as a web island's does ([IslandCard]): paused while its view isn't on screen, handed to the next build
 * of the same card (a reconnect, a theme change) instead of loading again, and closed ([Page.close]) when the card goes
 * for good or its content process dies.
 */
class IframeCardView(
    ctx: VitroCardContext,
    internal val config: CardConfig,
    private val fillViewport: Boolean = false,
    /** The page an earlier build of this very card gave up ([handOff]), taken instead of opening a new one. */
    private val adopted: WebIslandCardView.Island? = null,
) : CardSurface(ctx), IslandCard, IslandCoverHost {
    override val islandConfig: CardConfig get() = config
    private val raw = config.raw
    /** The frame's address, resolved as HA's page resolves it: against the dashboard's own URL (else HA's origin). */
    internal val url: String = absolute(raw.truthyText("url").orEmpty(), ctx.pageUrl() ?: ctx.haBase)

    /** CSS `padding-top` of the frame as a share of its width, or null when it fills the card. */
    internal val ratio: Float? = if (fillViewport || ctx.cardLayout == "grid") null else aspect(raw.truthyText("aspect_ratio"))

    private var slotId: String? = null
    private var page: Page? = null
    internal val islandPageView get() = page?.view
    private var loading: IslandLoad? = null
    private val frame = object : FrameLayout(ctx.context) {
        override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
            if (loading?.hides(child) == true) false else super.drawChild(canvas, child, drawingTime)
    }

    /** True once the page left this card, for good ([release]) or for its next build ([handOff]). */
    private var pageGone = false

    /** Whether the page is active ([setShown]); a new page starts active. */
    private var pageActive = true
    private val viewport = IslandViewport(this, ctx.dp, ::activatePage)
    // The first wake can be lost while Gecko is loading. Retry once for a still-visible card.
    private val retryShow = Runnable { if (pageActive && isShown) page?.setActive(true) }

    /** A release queued by a detach, which an attach before it runs takes back (a layout that moves its cards). */
    private val releaseIfDetached = Runnable { if (!isAttachedToWindow) release() }

    private var backdrop: Backdrop = Backdrop(WebIslandPage.viewBackdrop(ctx), emptyList())

    internal val surfaceColor: Int?
        get() {
            if (fillViewport) return cardTheme.backgroundColor
            val fill = surfaceFill() ?: return null
            if (android.graphics.Color.alpha(fill) == 0xFF) return fill
            val under = backdrop.color ?: return null
            return if (fill == 0) under else WebIslandPage.over(fill, under)
        }

    /** The island page's HTML (tests read it). */
    internal val html: String
        get() = islandHtml(url, sandboxOf(raw), raw.nullishText("allow") ?: "fullscreen", surfaceColor)

    private val hideBackground = raw.optBoolean("hide_background", false)

    // hui-iframe-card.ts:150: `ha-card.hide-background` beats plain and single-class rules, yields to `!important`.
    override fun withOwnCss(style: String?): String? =
        if (!fillViewport && hideBackground) withNoSurfaceCss(style, classOnly = false) else style

    init {
        if (fillViewport || hideBackground) {
            dropSurface()
            elevation = 0f
        }
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        raw.text("title")?.let { title ->
            col.addView(TextView(ctx.headerText().context).apply {
                followPageParagraph()
                tag = CARD_TITLE
                val sp = ctx.scaledSp(ctx.titleSize())
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp)
                cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, sp)
                setTextColor(ctx.titleColor())
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(-0.012f)
                text = title
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val fill = ratio == null
        col.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (fill) 0 else LinearLayout.LayoutParams.WRAP_CONTENT, if (fill) 1f else 0f))
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, if (fill) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT))
        val insecure = insecureReason()
        if (insecure != null) {
            frame.addView(TextView(ctx.context).apply {
                followPageParagraph()
                text = insecure
                setTextColor(ctx.theme.primaryTextColor)
                val p = ctx.px(16f)
                setPadding(p, p, p, p)
            })
        } else {
            open()
        }
        contentDescription = raw.text("title")
    }

    /** HA's `error_secure_context`, when HA is on https and the frame's page isn't. */
    private fun insecureReason(): String? {
        val context = runCatching { URI(ctx.haBase).scheme }.getOrNull()?.lowercase() ?: return null
        val target = runCatching { URI(url).scheme }.getOrNull()?.lowercase() ?: return null
        if (context != "https" || target == "https") return null
        return "Unable to load iframes pointing at websites using $target: if Home Assistant is served over $context:."
    }

    private class FrameSlot(
        private val wrapper: () -> String,
        private val visible: () -> Unit = {},
    ) : VitroIslandServer.IframeSlot {
        override val html get() = wrapper()
        override fun onPageVisible() = visible()
        override fun onConnected(send: (JSONObject) -> Unit) = Unit
        override fun onMessage(msg: JSONObject, send: (JSONObject) -> Unit) = Unit
        override fun onDisconnected(send: (JSONObject) -> Unit) = Unit
    }

    private fun open() {
        val server = ctx.islandServer
        val opener = ctx.openIslandPage
        if (server == null || opener == null) {
            frame.addView(TextView(ctx.context).apply {
                followPageParagraph()
                text = url
                setTextColor(ctx.theme.secondaryTextColor)
                val p = ctx.px(16f)
                setPadding(p, p, p, p)
            })
            return
        }
        val handler = FrameSlot({ html }) {
            // Gecko can drop a pause while loading, or activate the session when its surface
            // returns. Check again on main in case the card came back or gave up its page.
            ctx.main.post { if (!pageActive) page?.setActive(false) }
        }
        // The earlier build's page, if its slot is still there: it already shows this very frame.
        val kept = adopted?.takeIf { it.page.canReuseDocument && server.replaceSlot(it.slotId, handler) }
        if (adopted != null && kept == null) adopted.close()
        val (id, slotUrl) = if (kept != null) kept.slotId to "" else server.registerSlot(handler)
        slotId = id
        val p = kept?.page ?: opener(slotUrl)
        if (p == null) {
            server.unregisterSlot(id)
            slotId = null
            return
        }
        page = p
        // A page handed over paused stays paused until this card is shown ([setShown] compares with it).
        if (kept != null) pageActive = kept.active
        frame.addView(p.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val load = IslandLoad.bind(p, reload = false, cold = true)
        loading = load
        if (kept == null) load.load(slotUrl)
    }

    override val pageShown get() = pageActive && isAttachedToWindow && isShown && windowVisibility == VISIBLE
    override val coverSurfaceColor: Int? get() = surfaceColor
    override val coverHostView get() = this
    override fun invalidateCover() { frame.invalidate(); invalidate() }
    override fun cancelPageGesture(cancel: MotionEvent) { super.dispatchTouchEvent(cancel) }
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) { if (isAttachedToWindow) loading?.surface() }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        if (loading?.interceptTouch(ev) == true) true
        else super.dispatchTouchEvent(ev).also { if (it) loading?.touchConsumed(ev) }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        loading?.interceptKey(event) != true && super.dispatchKeyEvent(event)

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        loading?.blocksInput != true && super.dispatchHoverEvent(event)

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean =
        loading?.blocksInput != true && super.dispatchGenericMotionEvent(ev)

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        loading?.visibility()
        // Shown behind an open dialog, as its condition is met: the page's layer would leave it blank.
        if (isShown) dev.glassworks.engine.vitro.ui.LayerPool.liftLayersAbove(this)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        loading?.visibility()
    }

    override fun holds(pages: Set<Page>): Boolean = page?.let { it in pages } == true

    override fun setShown(shown: Boolean) = viewport.setShown(shown)

    private fun activatePage(shown: Boolean) {
        if (shown == pageActive) return
        pageActive = shown
        ctx.main.removeCallbacks(retryShow)
        loading?.visibility()
        page?.setActive(shown)
        if (shown) ctx.main.postDelayed(retryShow, WebIslandCardView.SHOW_RETRY_MS)
    }

    override fun handOff(): WebIslandCardView.Island? {
        if (pageGone) return null
        val p = page ?: return null
        val id = slotId ?: return null
        val server = ctx.islandServer ?: return null
        pageGone = true
        ctx.main.removeCallbacks(retryShow)
        // The first request can arrive before adoption. Keep serving the frame without retaining this card.
        val wrapper = html
        server.replaceSlot(id, FrameSlot({ wrapper }))
        loading?.leave()
        loading = null
        frame.removeView(p.view)
        page = null
        slotId = null
        return WebIslandCardView.Island(keyFor(config, fillViewport, url), p, id, 0, server, active = pageActive)
    }

    override fun release() {
        ctx.main.removeCallbacks(releaseIfDetached)
        loading?.leave(release = true)
        loading = null
        if (pageGone) return
        pageGone = true
        ctx.main.removeCallbacks(retryShow)
        slotId?.let { ctx.islandServer?.unregisterSlot(it) }
        slotId = null
        page?.close()
        page = null
    }

    override fun onCardFailed() = release()

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val r = ratio
        if (r != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            // `#root { padding-top: <ratio> }`: the frame's height from the card's content width.
            val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val h = (inner * r).roundToInt()
            val lp = frame.layoutParams
            if (lp.height != h) lp.height = h
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewport.attach()
        backdrop = WebIslandPage.backdropUnder(this, ctx)
        loading?.surface()
        ctx.main.removeCallbacks(releaseIfDetached)
        dev.glassworks.engine.vitro.ui.LayerPool.liftLayersAbove(this)
    }

    override fun onDetachedFromWindow() {
        loading?.detach()
        viewport.detach()
        super.onDetachedFromWindow()
        // A card that left the tree is gone, unless it comes back before the next turn of the main loop (a layout that
        // moves its cards between columns detaches and attaches them at once): then it keeps its page.
        if (!pageGone) ctx.main.post(releaseIfDetached)
    }

    companion object {
        /**
         * What makes two builds the same iframe island: the card's config and fill, and the address it resolved to (the
         * same relative `url` on another dashboard is another page). VitroView adopts by it.
         */
        fun keyFor(config: CardConfig, fillViewport: Boolean, url: String): String =
            WebIslandCardView.keyOf(config, fillViewport, viewType = null) + "\n" + url  // an iframe reads nothing of the view

        /** [keyFor] for a card about to be built in [ctx]. */
        fun keyFor(ctx: VitroCardContext, config: CardConfig, fillViewport: Boolean): String =
            keyFor(config, fillViewport, absolute(config.raw.truthyText("url").orEmpty(), ctx.pageUrl() ?: ctx.haBase))

        /** HA's `IFRAME_SANDBOX`. */
        const val SANDBOX = "allow-forms allow-popups allow-pointer-lock allow-same-origin allow-scripts allow-modals allow-downloads"

        /** The `sandbox` attribute HA sets, or null for none (`disable_sandbox`). */
        fun sandboxOf(raw: JSONObject): String? {
            if (raw.optBoolean("disable_sandbox", false)) return null
            val user = if (raw.optBoolean("allow_open_top_navigation", false)) "allow-top-navigation-by-user-activation" else ""
            return "$user $SANDBOX"
        }

        /** HA's `parseAspectRatio` as the card's `padding-top`: `h / w`, `0.5` for none, null when it can't be read. */
        fun aspect(value: String?): Float? {
            if (value == null) return 0.5f
            val v = value.trim()
            val (w, h) = if (v.endsWith("%")) {
                100.0 to (v.dropLast(1).toDoubleOrNull() ?: return null)
            } else {
                val parts = v.replaceFirst(":", "x").split("x")
                if (parts.size == 1) (parts[0].toDoubleOrNull() ?: return null) to 1.0
                else (parts[0].toDoubleOrNull() ?: return null) to (parts[1].toDoubleOrNull() ?: return null)
            }
            // A ratio HA can't use (`NaN`, `Infinity`, zero or less) leaves the padding off: no height of its own.
            if (!w.isFinite() || !h.isFinite() || w <= 0 || h <= 0) return 0f
            val r = (h / w).toFloat()
            return if (r.isFinite()) r else 0f
        }

        /** [url] resolved as the browser does against HA's page (`new URL(url, location)`). */
        fun absolute(url: String, base: String): String = runCatching {
            // An origin alone (`http://ha:8123`) is its root; a page's URL (`.../wall-test/living`) is resolved
            // against as the browser does (`new URL(url, location)`).
            val b = URI(base)
            val root = if (b.path.isNullOrEmpty()) URI(base.trimEnd('/') + "/") else b
            root.resolve(url.trim()).toString()
        }.getOrDefault(url)

        /** The wrapper reports its own load and visibility at its local slot, without reading the frame. */
        fun islandHtml(url: String, sandbox: String?, allow: String, background: Int? = null): String {
            fun attr(s: String) = WebIslandCardView.htmlAttr(s)
            val sandboxAttr = sandbox?.let { " sandbox=${attr(it)}" }.orEmpty()
            val bg = background?.let { String.format(java.util.Locale.ROOT, "#%06x", it and 0xFFFFFF) } ?: "transparent"
            return """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
html, body { margin: 0; padding: 0; width: 100%; height: 100%; overflow: hidden; background: $bg; }
iframe { position: absolute; top: 0; left: 0; width: 100%; height: 100%; border: none; }
</style>
</head>
<body><iframe src=${attr(url)}$sandboxAttr allow=${attr(allow)}></iframe>
<script>
function reportVisible() {
  if (!document.hidden) {
    fetch(location.href, { method: "POST", mode: "same-origin", redirect: "error" }).catch(() => {});
  }
}
window.addEventListener("load", reportVisible);
document.addEventListener("visibilitychange", reportVisible);
</script>
</body>
</html>
""".trimStart()
        }
    }
}

internal object IframeCardSpec : CardSpec(
    type = "iframe",
    configError = { SmallCardConfigs.iframeError(raw) },
    build = {
        IframeCardView(ctx, card, fillViewport, adopted = adoptIsland(IframeCardView.keyFor(ctx, card, fillViewport)))
    },
    masonry = MasonrySize.Live {
        val percent = if (revisedEstimates) PictureAspect.percentage(raw.opt("aspect_ratio"))
            else raw.truthyText("aspect_ratio")?.replace("%", "")?.toDoubleOrNull()
        1 + (percent ?: 50.0) / 25
    },
    // hui-iframe-card: the section's full width, 4 rows.
    gridDefaults = { HaGridSize(null, 4) },
    gridMinimums = { HaGridSize(3, 2) },
    fullHeight = true,
    // Native, but its page is a web page: it takes a browser session, as HA's iframe does.
    optionCheck = { notes += CompatChecker.IFRAME_ISLAND },
)
