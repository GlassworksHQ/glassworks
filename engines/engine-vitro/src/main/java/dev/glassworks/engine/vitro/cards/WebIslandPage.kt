/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.island.IslandStrings
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import android.util.Base64
import org.json.JSONObject
import dev.glassworks.engine.vitro.ui.viewport

/**
 * An island's page ([WebIslandCardView]): its HTML, and the scripts it loads from the engine's resources (the
 * `island` folder), filled in for the card; what it is built from (the card's config as the island hands it, its
 * theme, language, resources and user); and what it paints under its card.
 */
internal object WebIslandPage {
    /** The bridge message with Home Assistant's config (`hass.config`). */
    internal fun configMessage(config: JSONObject): JSONObject = JSONObject().put("type", "config").put("config", config)
        .put("splitDuration", HaRelease.has(HaChange.DURATION_SPLIT, config))

    /**
     * The island page's watch for HA frontend elements a card draws with but the page lacks (`frontend-watch.js`,
     * a resource next to this class's package), read once.
     */
    internal val FRONTEND_WATCH_JS: String by lazy {
        WebIslandCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/island/frontend-watch.js")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?.replace("\r\n", "\n")
            ?: error("frontend-watch.js is missing from the engine's resources")
    }

    /** HA's formatDuration for the island page's state text (`format-duration.js`, next to `frontend-watch.js`), read once. */
    internal val FORMAT_DURATION_JS: String by lazy {
        WebIslandCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/island/format-duration.js")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?.replace("\r\n", "\n")
            ?: error("format-duration.js is missing from the engine's resources")
    }

    /**
     * One of the island page's scripts in the engine's resources (`island/<name>`, next to `frontend-watch.js`), less
     * the license header the file starts with, which the page never had. Each is read once, by the holder below that
     * keeps it; the four that were Kotlin raw strings keep the newline those started with. Line ends are LF, as the raw
     * strings' were, whatever the checkout made of the file (a Windows `core.autocrlf` one turns them into CRLF, and the
     * header would then stay in the page); .gitattributes asks for LF too. [FRONTEND_WATCH_JS] and [FORMAT_DURATION_JS]
     * keep their header and are read the same way.
     */
    private fun islandScript(name: String): String =
        (WebIslandCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/island/$name")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("$name is missing from the engine's resources"))
            .replace("\r\n", "\n")
            .removePrefix(SCRIPT_LICENSE)

    /** The header each of [islandScript]'s files starts with (the engine's MPL-2.0 notice): not part of the page. */
    private const val SCRIPT_LICENSE = "/* This Source Code Form is subject to the terms of the Mozilla Public\n" +
        " * License, v. 2.0. If a copy of the MPL was not distributed with this\n" +
        " * file, You can obtain one at https://mozilla.org/MPL/2.0/. */\n\n"

    /** The elements of HA's the island page stands in for, and its other shims (`island-shims.js`), read once. */
    private val ISLAND_SHIMS_JS: String by lazy { islandScript("island-shims.js") }

    /** A fill point in the bridge module (`__VITRO_FILL_<name>__`), where the page puts its own value. */
    private val FILL = Regex("__VITRO_FILL_([A-Za-z]+)__")

    /** The bridge module (`island-bridge.js`) split at its fill points: text, name, text, …, text. Read once. */
    private val ISLAND_BRIDGE_PARTS: List<String> by lazy {
        val js = islandScript("island-bridge.js")
        val parts = ArrayList<String>()
        var at = 0
        for (m in FILL.findAll(js)) {
            parts += js.substring(at, m.range.first)
            parts += m.groupValues[1]
            at = m.range.last + 1
        }
        parts += js.substring(at)
        parts
    }

    /**
     * The bridge module, the page's `<script type="module">`, with [fills] at its fill points. One pass over the
     * module: a value (a card's config, a token) is never searched for fill points itself.
     */
    private fun islandBridgeJs(fills: Map<String, String>): String = buildString {
        ISLAND_BRIDGE_PARTS.forEachIndexed { i, part ->
            append(if (i % 2 == 0) part else fills.getValue(part).let { if (part in CODE_FILLS) it else scriptSafe(it) })
        }
    }

    /** The fills that are the page's own code or literals, not values from a config, HA or the user: kept as they are. */
    private val CODE_FILLS = setOf("overflowJs", "layout", "slotFixed", "fillViewport", "dark")

    /**
     * [json] (a JSON value) as it may stand inside a `<script>`: every `<` as `\u003c`, so no `</script` ends the
     * element early and no `<!--` with a `<script` after it puts the HTML parser in its double-escaped state (which
     * runs the rest of the page, the module that holds the token included, as script text that never ends). U+2028 and
     * U+2029 too, which end a line in older JavaScript. `<` stands only inside a JSON string, where the escape reads the
     * same.
     */
    internal fun scriptSafe(json: String): String =
        json.replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private val VALID_BASE64 = Regex("""^[A-Za-z0-9+/=\s]+$""")

    /** Decodes a `data:` URI inline Lovelace JS resource into raw module source, or null for normal URLs. */
    /** `</script` in any case ends an HTML script element: an inline module escapes it as `<\/script`. */
    private val SCRIPT_END = Regex("</(script)", RegexOption.IGNORE_CASE)

    fun decodeInlineModule(url: String): String? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma).lowercase()
        val payload = url.substring(comma + 1)
        return runCatching {
            if (";base64" in meta) {
                if (payload.isBlank() || !VALID_BASE64.matches(payload)) return null
                String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
            } else {
                // Percent-decoding only: a literal `+` in a data: URI is a plus, not a space.
                java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
            }
        }.getOrNull()
    }

    /**
     * The island page for [config]. [base]: the island server's capability (`VitroIslandServer.capPath`), which
     * every address the page builds for the server's proxy and bridge starts with ("" in tests without a server).
     */
    internal fun buildIslandHtml(
        ctx: VitroCardContext,
        config: CardConfig,
        fillViewport: Boolean = false,
        slotId: String = "s0",
        base: String = "",
        inherited: Map<String, String> = emptyMap(),
        grid: IslandGrid? = null,
        /** What the page paints under its card ([themeCss]), as the theme message will: the island's own. */
        backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
    ): String {
        val tag = config.type.removePrefix("custom:")
        val themeCss = themeCss(ctx, fillViewport, inherited, backdrop)
        val resourceScripts = ctx.resources.joinToString("\n") { r ->
            val inlineJs = decodeInlineModule(r.url)
            val src = resourceUrl(r.url, base)
            when {
                inlineJs != null -> "<script type=\"module\">\n${inlineJs.replace(SCRIPT_END, "<\\\\/$1")}\n</script>"
                r.type == "css" -> """<link rel="stylesheet" href=${htmlAttr(src)}>"""
                // `async` matches HA's `load_resource.ts` (`script.async = true`) and `import(...)` on `/`:
                // a slow or failing module must never block other modules or the island bridge module.
                r.type == "module" -> """<script type="module" async src=${htmlAttr(src)}></script>"""
                else -> """<script src=${htmlAttr(src)}></script>"""
            }
        }
        // `/` as it is (JSONObject.quote writes `\/`): the page's own addresses read plainly.
        val baseJson = JSONObject.quote(base).replace("\\/", "/").replace("<", "\\u003c")
        val cfgJson = islandConfig(config.raw, ctx.viewType).toString()
        val haCfg = ctx.haConfig()
        val haUserJson = islandUser(ctx.haUser())?.toString() ?: "null"
        // The user's language and formats, as HA's page holds them in `hass.locale` (HaLocale).
        // One read of the locale: its formats and its language (lang, dir) agree.
        val locale = HaLocale.current
        val haLocaleJson = locale.toJson().toString()
        val tokenJson = JSONObject.quote(ctx.accessToken().orEmpty())
        val language = locale.language
        // HA's translationMetadata for the user's language: a right-to-left one lays the page out that way too.
        val langMeta = languageMeta(language)
        val stringsJson = JSONObject.quote(IslandStrings.path())
        val panelJson = JSONObject.quote(panelUrlOf(ctx.pageUrl()))
        val heightRule = if (fillViewport) "height: 100vh; width: 100vw;" else ""
            // The bridge module's fill points (island-bridge.js, `__VITRO_FILL_<name>__`), as the page's own values.
            val bridgeJs = islandBridgeJs(
                mapOf(
                    "baseJson" to baseJson,
                    "haCfgJson" to haCfg.toString(),
                    "splitDuration" to HaRelease.has(HaChange.DURATION_SPLIT, haCfg).toString(),
                    "haUserJson" to haUserJson,
                    "haLocaleJson" to haLocaleJson,
                    "tokenJson" to tokenJson,
                    "stringsJson" to stringsJson,
                    "langMeta" to langMeta.toString(),
                    "dark" to ctx.theme.dark.toString(),
                    "themeName" to JSONObject.quote(ctx.theme.name),
                    "panelJson" to panelJson,
                    "tag" to JSONObject.quote(tag),
                    "cfgJson" to cfgJson,
                    "layout" to (if (grid != null) "'grid'" else "null"),
                    "slotFixed" to (grid?.heightCss != null).toString(),
                    "fillViewport" to fillViewport.toString(),
                    "hasCardMod" to IslandScripts.of(ctx.resources).cardMod.toString(),
                    "cardModStyle" to (cardModFallback(ctx, config)?.let { JSONObject.quote(it) } ?: "null"),
                    "slotId" to JSONObject.quote(slotId),
                    "overflowJs" to ISLAND_OVERFLOW_JS,
                    // Inside a string's quotes there, so that the module is JavaScript before it's filled too.
                    "popUpHashesText" to JSONObject.quote(org.json.JSONArray(ctx.scope.popUpHashes.sorted()).toString()).removeSurrounding("\""),
                ),
            )
        return """
<!DOCTYPE html>
<html lang=${htmlAttr(language)} dir=${htmlAttr(if (langMeta.optBoolean("isRTL")) "rtl" else "ltr")}${if (!fillViewport && grid?.heightCss != null) " class=\"vitro-slot-fixed\"" else ""}>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="same-origin">
${heldClockScript()}
${hostViewportScript(ctx.viewport.widthCss, ctx.viewport.heightCss)}
${storageSeedScript(ctx)}
<style id="vitro-theme">
$themeCss</style>
<style>
/* The island is the card's whole page, with no HA header above it: a card that takes var(--header-height) off the
   viewport's height fills it, as in HA's kiosk view (the header hidden, its height 0). */
:root { --header-height: 0px; }
/* HA's root font size (frontend 20261125.1, src/resources/theme/typography.globals.ts: `html { font-size: 14px }`),
   which its variables only copy (ha-root-vars.json holds no plain property), and its page's text-size-adjust
   (src/html/index.html.template). A card's `rem` and every em it inherits from the page are HA's 14 px, not the
   browser's 16: clock-weather-card's 4rem clock, mini-media-player's and bar-card's em rows drew 16/14 too big. */
html { font-size: 14px; -webkit-text-size-adjust: 100%; text-size-adjust: 100%; }
/* HA's Web Awesome tokens (src/resources/theme/wa.globals.ts, waMainStyles), which its Web Awesome elements read (the
   island's ha-slider and ha-icon-button): on html as HA sets them, so a theme's own values for them still win. */
html {
  --wa-focus-ring-style: solid; --wa-focus-ring-width: 2px; --wa-focus-ring-offset: 2px;
  --wa-focus-ring: var(--wa-focus-ring-style) var(--wa-focus-ring-width) var(--wa-focus-ring-color);
  --wa-space-xs: var(--ha-space-2); --wa-space-m: var(--ha-space-4); --wa-space-l: var(--ha-space-6); --wa-space-xl: var(--ha-space-8);
  --wa-font-weight-action: var(--ha-font-weight-medium); --wa-font-weight-body: var(--ha-font-weight-normal);
  --wa-transition-normal: var(--ha-animation-duration-fast); --wa-transition-fast: var(--ha-animation-duration-instant);
  --wa-transition-easing: ease;
  --wa-border-style: solid; --wa-border-width-s: var(--ha-border-width-sm); --wa-border-width-m: var(--ha-border-width-md);
  --wa-border-width-l: var(--ha-border-width-lg); --wa-border-radius-s: var(--ha-border-radius-sm);
  --wa-border-radius-m: var(--ha-border-radius-md); --wa-border-radius-l: var(--ha-border-radius-lg);
  --wa-border-radius-pill: var(--ha-border-radius-pill);
  --wa-line-height-condensed: var(--ha-line-height-condensed);
  --wa-font-size-s: var(--ha-font-size-s); --wa-font-size-m: var(--ha-font-size-m); --wa-font-size-l: var(--ha-font-size-l);
  --wa-shadow-s: var(--ha-box-shadow-s); --wa-shadow-m: var(--ha-box-shadow-m); --wa-shadow-l: var(--ha-box-shadow-l);
  --wa-form-control-padding-block: 0.75em; --wa-form-control-value-line-height: var(--wa-line-height-condensed);
  --wa-form-control-value-font-weight: var(--wa-font-weight-body); --wa-form-control-border-radius: var(--wa-border-radius-l);
  --wa-form-control-border-style: var(--wa-border-style); --wa-form-control-border-width: var(--wa-border-width-s);
  --wa-form-control-height: 40px; --wa-form-control-padding-inline: var(--ha-space-3);
}
/* What every card inherits in HA's dashboard: hui-root's haStyle :host (src/resources/styles.ts, haStyle; hui-root.ts
   styles), HA's body text at 14 px, its normal weight and its 1.6 line height. A card that sets none of its own takes
   them: Bubble Card's empty column (an empty inline-block) is one 22.4 px line in HA, and was the browser's normal
   line in an island. */
body { font-size: var(--ha-font-size-m, 14px); font-weight: var(--ha-font-weight-normal, 400); line-height: var(--ha-line-height-normal, 1.6); }
/* HA's page draws its text in the theme's body font (`--ha-font-family-body`, Roboto by default: Android's own sans),
   smoothed as HA smooths it, and Vitro's own cards take the same font ([VitroFonts]): so does the island. */
${interFontFaceRule()}html, body { margin: 0; padding: 0; background: transparent; color: var(--primary-text-color); font-family: var(--ha-font-family-body, var(--primary-font-family, Roboto, Noto, sans-serif)); -webkit-font-smoothing: var(--ha-font-smoothing, antialiased); -moz-osx-font-smoothing: var(--ha-moz-osx-font-smoothing, grayscale); overflow: hidden; $heightRule }
/* What earlier cards spill onto the island (IslandSpill, the bridge's `spill`): over the page's backdrop (the root's
   background, and the view's own under html::before, which comes first in the tree), under every other box of the
   page, as HA paints an earlier card's spill under a later card's ha-card and its content. */
#vitro-spill { position: fixed; left: 0; top: 0; width: 0; height: 0; z-index: -1; pointer-events: none; background: none no-repeat 0 0 / 100% 100%; }
/* A slot of a fixed height (grid_options.rows), which the card may run past (vitroOverflowBottom): body clips (its
   overflow: hidden) at its own height, which is #mount's, so it fills the viewport, which the panel makes as tall as the
   card runs. Across it is the viewport's width already. */
html.vitro-slot-fixed { height: 100%; }
html.vitro-slot-fixed body { min-height: 100%; }
#mount { width: 100%; ${if (fillViewport) "height: 100vh;" else grid?.heightCss?.let { "height: ${it}px;" } ?: ""}${grid?.let { gridSlotCss(it) } ?: ""} }
ha-card.vitro-fallback { padding: 12px 16px; }
.vitro-title { font-size: 1.15em; font-weight: 500; padding-bottom: 8px; }
.vitro-row { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 6px 0; }
.vitro-state { color: var(--secondary-text-color); }
</style>
<script>
${ISLAND_SHIMS_JS}</script>
<script>
${FRONTEND_WATCH_JS.replace(SCRIPT_END, "<\\\\/$1")}
</script>
<script>
${FORMAT_DURATION_JS.replace(SCRIPT_END, "<\\\\/$1")}
</script>${ingressSocketsScript(ctx.islandServer, base)}
$resourceScripts
</head>
<body>
<div id="vitro-spill" aria-hidden="true"></div>
<div id="mount"></div>
<script type="module">
${bridgeJs}</script>
</body>
</html>
""".trimIndent()
    }

    /**
     * `translationMetadata.translations[language]` for an island: the language's own name for itself and whether
     * it reads right to left, as HA's frontend has them.
     */
    internal fun languageMeta(language: String): JSONObject {
        val base = language.substringBefore('-').lowercase(java.util.Locale.ROOT)
        val locale = java.util.Locale.forLanguageTag(language)
        val own = runCatching { locale.getDisplayLanguage(locale) }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.equals(base, ignoreCase = true) }
            ?.let { name -> name.substring(0, 1).uppercase(locale) + name.substring(1) }
        return JSONObject().put("nativeName", own ?: language).put("isRTL", HaFrontend.isRtl(language))
    }

    /** HA's `hass.panelUrl` for a dashboard at [pageUrl]: its first path segment (`lovelace`, `dashboard-wall`). */
    internal fun panelUrlOf(pageUrl: String?): String =
        pageUrl?.let { runCatching { java.net.URI(it).path }.getOrNull() }
            ?.trim('/')?.substringBefore('/')?.takeIf { it.isNotEmpty() } ?: "lovelace"

    /**
     * What hui-grid-section gives a card's slot in CSS (`hui-grid-section.ts`): its row height and gaps (on the
     * section, inherited), and `--row-size` and `--column-size` when HA sets them. Cards read them (Bubble Card).
     */
    internal fun gridSlotCss(slot: IslandGrid): String = buildString {
        append(" --row-height: var(--ha-section-grid-row-height, 56px); --row-gap: var(--ha-section-grid-row-gap, 8px);")
        append(" --column-gap: var(--ha-section-grid-column-gap, 8px);")
        slot.rowSize?.let { append(" --row-size: ${cssNumber(it)};") }
        slot.columns?.let { append(" --column-size: $it;") }
    }

    private fun cssNumber(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    /**
     * The card's own `card_mod` style that its island page applies itself, as card-mod puts a plain style in the
     * card's shadow root: when the page loads no card-mod (a panel that loads card-mod as `frontend:
     * extra_module_url`, as card-mod's own docs advise, rather than as a Lovelace resource), and only a plain style,
     * since a template needs HA to render it. Null when card-mod in the page applies it, or there is none.
     */
    internal fun cardModFallback(ctx: VitroCardContext, config: CardConfig): String? {
        if (IslandScripts.of(ctx.resources).cardMod) return null
        return ThemeResolver.cardModStyleString(config.raw.optJSONObject("card_mod"))?.takeIf { "{{" !in it && "{%" !in it }
    }

    /**
     * The island's theme: its variables, and for a full-viewport island the page's background. A full-viewport
     * island is the view: under a card shorter than the screen the theme's background shows, as in HA's panel
     * view, not the white GeckoView draws behind a transparent page. A theme change sends it again. `html:root`
     * outranks the page's own `html, body { background: transparent }`, which comes after this block.
     */
    internal fun themeCss(
        ctx: VitroCardContext,
        fillViewport: Boolean,
        inherited: Map<String, String> = emptyMap(),
        backdrop: Backdrop = Backdrop(viewBackdrop(ctx), emptyList()),
    ): String {
        val vars = ctx.theme.toCssRootBlock(inherited)
        if (fillViewport) return vars + "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }\n"
        // An inline island paints what lies under it on the panel itself: Gecko gives a page an opaque canvas (white
        // where the page is transparent), so a page can't show the views under it. Over one opaque color (the
        // view's, or a stack-in-card's fill) it paints that color. Translucent edges came out light on the panel
        // (Bubble Card's slider ends), and a card on a gradient or a picture showed as a white box.
        backdrop.color?.let { return vars + "html:root { background-color: ${ctx.theme.hex(it)}; }\n" }
        // On a view that isn't one color, the view's own background as HA's view draws it (fixed to the screen),
        // on a box the size of the view placed where the island sits on it ([placeMessage]: the page's
        // `--vitro-backdrop-*`), with the translucent fills of the cards round the island over it.
        val base = vars + "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }\n"
        val css = ctx.theme.backgroundCss?.takeIf { c -> c.none { it == '<' || it == '{' || it == '}' || it == ';' } } ?: return base
        val layers = backdrop.fills.joinToString("") { "linear-gradient(${rgba(it)}, ${rgba(it)}), " }
        return base + "html:root::before { content: ''; position: fixed; z-index: -1; pointer-events: none; " +
            "left: var(--vitro-backdrop-x, 0px); top: var(--vitro-backdrop-y, 0px); " +
            "width: var(--vitro-backdrop-w, 100vw); height: var(--vitro-backdrop-h, 100vh); " +
            "background: $layers$css; background-attachment: scroll; }\n"
    }

    /** A color as CSS `rgba()`, its alpha to a thousandth. */
    private fun rgba(c: Int): String = String.format(
        java.util.Locale.ROOT, "rgba(%d, %d, %d, %.3f)",
        android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c), android.graphics.Color.alpha(c) / 255f,
    )

    /** A double-quoted HTML attribute value. `JSONObject.quote` would escape `/` as `\/` and break `/local/…` URLs. */
    internal fun htmlAttr(s: String): String =
        "\"" + s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;") + "\""

    /**
     * Builds the ~5 KB self-contained Lovelace card Micro-Host HTML for [config].
     * Runs inside GeckoView over [VitroIslandServer] with zero HA SPA overhead.
     */
    /**
     * `hass.user` for an island: the signed-in HA user's `id`, `name`, `is_admin` and `is_owner` (nothing else,
     * so no credentials reach card code), or null while `auth/current_user` hasn't answered, which leaves the
     * island on its anonymous `{ id: 'vitro', name: 'Panel' }` user.
     */
    fun islandUser(user: JSONObject): JSONObject? {
        val id = user.optString("id", "")
        if (id.isEmpty()) return null
        return JSONObject()
            .put("id", id)
            .put("name", user.optString("name", "").ifEmpty { "Panel" })
            .put("is_admin", user.optBoolean("is_admin", false))
            .put("is_owner", user.optBoolean("is_owner", false))
    }

    /**
     * The config an island hands its card: [raw], except for what the card reads from HA's page that an island
     * has no part of. Bubble Card 3.4.3 (`setLayout`) takes `card_layout`, else `large` when HA's page shows a view
     * other than masonry (it looks for `hui-sections-view` and the other views under `hui-root`), else `normal`; and
     * in such a view it drops a `normal` set on a card with bottom sub-buttons. An island has no `hui-root`, so each
     * Bubble card in it, however deep, gets the layout Bubble picks in [viewType] written in (null: outside a view,
     * as Bubble outside HA's page). Tablet Vitro run 3: a slider in a sections view was 52 px in its island, 56 in HA.
     */
    internal fun islandConfig(raw: JSONObject, viewType: String?): JSONObject {
        if (viewType == null || viewType == "masonry" || !raw.toString().contains(BUBBLE_TYPE)) return raw
        fun bottomSubButtons(card: JSONObject): Boolean {
            val sub = card.optJSONObject("sub_button") ?: return false
            val bottom = sub.optJSONArray("bottom") ?: return false
            return (0 until bottom.length()).any { bottom.opt(it).let { b -> b != null && b != JSONObject.NULL && b != false && b != "" && b != 0 } }
        }
        fun walk(v: Any?): Any? = when (v) {
            is JSONObject -> JSONObject().also { out ->
                for (k in v.keys()) out.put(k, walk(v.get(k)))
                if (out.optString("type") == BUBBLE_TYPE) {
                    val layout = out.opt("card_layout")
                    if (layout == null || layout == JSONObject.NULL || (layout == "normal" && bottomSubButtons(out))) out.put("card_layout", "large")
                }
            }
            is org.json.JSONArray -> org.json.JSONArray().also { out -> for (i in 0 until v.length()) out.put(walk(v.get(i))) }
            else -> v
        }
        return walk(raw) as JSONObject
    }

    private const val BUBBLE_TYPE = "custom:bubble-card"

    /**
     * The address the island page loads a Lovelace resource from: one on Home Assistant (a path, `/local/card.js`)
     * under the island server's capability [base], so the browser holds the card at an address that has it and the
     * card's own imports carry it too. A resource on another site, or HA's own full URL, is as written.
     */
    internal fun resourceUrl(url: String, base: String): String =
        if (url.startsWith("/") && !url.startsWith("//")) base + url else url

    /**
     * How the page lets its card's content show past the card's end (#1296). HA's `ha-card` doesn't clip, so on HA's
     * page a forecast column wider than a 150 px card shows past it; an island's page is a viewport the card's size,
     * and a page paints nothing outside its viewport.
     *
     * - `vitroOverflowEnd(mount, direction)`: how far the content runs past `#mount`'s end, CSS px rounded up. An
     *   element's `scrollWidth` is its scrollable overflow, through its shadow roots, short of whatever clips on the
     *   way (a box whose `overflow` isn't visible), as the parts of HA's card that show past it. Left to right only:
     *   a page laid out right to left reports none (its overflow is on the left, past where the view starts).
     * - `vitroPinMount(mount)`: before the page reports a new overflow, its card keeps the width it has in px, until
     *   the panel's answer.
     * - `vitroOverflowGiven(mount, end, card)`: the panel's answer, the view reaching `end` CSS px past the card, and the
     *   island's inside width, `card` CSS px, which the card takes in px whatever the viewport (#1721: a viewport that
     *   reached the page late laid a card that followed it out at another width). No `card` (a full-screen island):
     *   the card is the viewport's width less `end`.
     * - `vitroTrimGiven(mount, trim)`: the card is `trim` CSS px narrower than the island's whole device px
     *   ([trimMessage]), less again, as the grid cell it sits in is on HA's page.
     * - `vitroOverflowBottom(mount, fixed)`: how far the content runs past `#mount`'s bottom, CSS px rounded up, when
     *   the grid gives `#mount` a fixed height (`fixed`). HA's grid section gives a card with `grid_options.rows` that
     *   height and doesn't clip it, so a taller card draws over the next row. Nothing to pin: `#mount`'s height is
     *   the slot's in px, so the card lays out the same in a taller viewport. An `auto` slot is the card's height, and
     *   reports none.
     */
    internal val ISLAND_OVERFLOW_JS: String by lazy { "\n" + islandScript("island-overflow.js") }

    /**
     * Starts an island's `localStorage` from Home Assistant's (#881). Islands share one loopback origin, which
     * keeps its storage across app starts; [seed] is what HA's web UI holds on this panel ([VitroCardContext.pageStorage]).
     * A key HA's copy changed since the island last took it is taken again, and one HA dropped is dropped unless the
     * island changed it since; whatever else the island holds stays. What the island took last is kept under
     * [STORAGE_BASE_KEY] with HA's origin: for another Home Assistant, its copy wins every key it has, and what the
     * earlier one put in and the island never changed goes.
     *
     * The record is written before any value, so a value HA's copy put in is never there without it: when the
     * record doesn't fit, the island stays as it was and the next start tries again. A value that doesn't fit keeps
     * what the record said before, so it is tried again too; if that record can't be written, the record is kept
     * without the keys that failed (they are taken again next time), and only if even that fails does it go.
     */
    internal val ISLAND_STORAGE_JS: String by lazy { "\n" + islandScript("island-storage.js") }

    /** The `localStorage` key under which an island keeps what it last took from HA's copy ([ISLAND_STORAGE_JS]). */
    internal const val STORAGE_BASE_KEY = "__vitro_ha_storage"

    /**
     * The island's first script: [ISLAND_STORAGE_JS] with HA's copy, before any card script runs. Nothing when the
     * panel has no copy for this Home Assistant (the island's own storage stays as it is).
     */
    internal fun storageSeedScript(ctx: VitroCardContext): String {
        val seed = runCatching { ctx.pageStorage() }.getOrNull() ?: return ""
        // As the bridge module's values ([scriptSafe]): a value can't end the script element, open an HTML comment in it
        // or end a line in older JavaScript.
        val seedJson = scriptSafe(seed.toString())
        val originJson = scriptSafe(JSONObject.quote(ctx.haBase))
        return "<script>\n$ISLAND_STORAGE_JS\ntry { vitroSeedStorage(window.localStorage, $originJson, $seedJson); } catch (e) {}\n</script>"
    }

    /**
     * An island's page is as wide and tall as its card, and HA's page is the dashboard's window, so a viewport media
     * query a card holds answers differently in each: Bubble Card 3.4.3's media player hides its volume button
     * under `@media screen and (max-width: 160px)`, its next button under 206 px and its previous one under 250 px.
     * In a 150 px card on a 720 px dashboard HA shows them all, and the island showed only play, its name in their
     * place (device parity run, s-bubble-card_type-media-player at w150). [ISLAND_VIEWPORT_JS] has every viewport
     * width and height query in the page (its style sheets, in every shadow root, and `matchMedia`) answer for the
     * dashboard's window, [hostViewportScript]'s [widthCss] by [heightCss] CSS px, as HA's page answers it.
     *
     * Each `(min-width: …)`, `(max-width: …)`, `(width: …)` and its range forms (`(width <= 250px)`) in px, em or
     * rem (em at the browser's 16 px, as a media query reads it) becomes a feature that is always true or always
     * false, so the rest of the query (`screen and`, `not`, `,`) still decides. A sheet's rules, its own media (a
     * `<link media>` or `<style media>`) and an `@import`'s are rewritten once each per window size, when the sheet is
     * made (`replaceSync`, `replace`), a rule goes in (`insertRule`: only that rule) or a `<style>` or `<link>` comes
     * into the page or a shadow root (a scan of the sheets not yet done, queued on one animation frame, and only
     * when a mutation added or changed a style or link: a page that redraws its text scans nothing). A list keeps
     * the text the page gave it, so a new window size ([viewportMessage], `__vitroViewportResize`) rewrites it
     * again, and `matchMedia(q).media` says `q`; a `MediaQueryList` the new size flips fires `change`. Other
     * features (orientation, hover, prefers-color-scheme) are left as they are.
     *
     * Viewport lengths go the same way: a `6vw` in a rule's declarations is 6% of the island's own width in its page
     * and 6% of the dashboard's window in HA's, so a census title card sized `clamp(30px, 6vw, 44px)` by its card_mod
     * drew at 30 px in a 498 px island where HA draws it at 44 (x-census-mushroom-title-cardmod-subtitle). Every
     * `vw`, `vh`, `vi`, `vb`, `vmin` and `vmax` (and their `s`, `l` and `d` forms) in a style rule, and in a media
     * query's length, becomes CSS px of the dashboard's window, on the same passes as the media lists: the rule's
     * text as the page gave it is kept, so a new window size rewrites it again. A rule with none is read once.
     * Inline styles (an element's `style` attribute) are left as they are.
     */
    internal val ISLAND_VIEWPORT_JS: String by lazy { "\n" + islandScript("island-viewport.js") }

    /** The island's script that runs [ISLAND_VIEWPORT_JS] for the dashboard's window, before any other. */
    internal fun hostViewportScript(widthCss: Float, heightCss: Float): String =
        "<script>\n$ISLAND_VIEWPORT_JS\ntry { vitroHostViewport(window, ${cssNumber(widthCss)}, ${cssNumber(heightCss)}); } catch (e) {}\n</script>"

    private fun cssNumber(v: Float): String = if (v.isFinite() && v > 0f) "%.3f".format(java.util.Locale.ROOT, v) else "0"

    /**
     * The island page's wall clock held at [VitroClock]'s instant, while the device parity run holds it
     * ([VitroClock.freeze]; nothing in an app does, so an app's island never gets this script). HA's page holds its
     * `Date` at the same instant through the run's extension (parity-extension's `holdClock`), and Vitro's own cards
     * read [VitroClock]: the island's card (a relative time, a clock) prints the same text on every draw too.
     *
     * Written into the page rather than asked for: the extension used to ask the fake for the instant with a
     * synchronous request at the island page's start, through the island server. The island pages of a screen had
     * already asked that server for every card script they preload, and the request reached it only after all of
     * them (about 100), so every island page stood still at its first line for seconds (CI's `b120`: the page's
     * bridge connected 2.4 s later than on `exp/vitro`, "all pages done" at 2743 ms instead of 251 ms; 5172 and
     * 9997 ms instead of 293 and 245 on 12-island screens). Here the page has the instant before its first script
     * with no request at all.
     *
     * As the extension's clock: each read 1 ms after the one before, up to 999 ms past the instant, so two reads of
     * "now" never fall on the same millisecond (a chart's window start and its axis) and the second never changes.
     * A timer's tick (a `setInterval` callback) reads the instant plus [VitroClock.HELD_TICK_MS] and counts no read,
     * as on HA's page and in Vitro's own cards: a playing media player redraws its position every second on one. HA's
     * page, which reads the clock about ten times a second, had crept on where this page hadn't (mini-media-player's
     * bar 1 to 2 device px further at 498 px, and a pixel more every half minute, #1297); now every side draws the
     * same position on every tick. Only the wall clock: `new Date(x)`, `Date.parse`, `Date.UTC`,
     * `performance.now()`, timers and animations are the real ones.
     */
    internal val ISLAND_HELD_CLOCK_JS: String by lazy { "\n" + islandScript("island-held-clock.js") }

    /** A card's WebSocket to HA's ingress opens on the ingress origin (island-ingress.js, #1923). */
    private val ISLAND_INGRESS_JS: String by lazy { "\n" + islandScript("island-ingress.js") }

    /**
     * The page's ingress script, naming the ingress origin [server] serves on (started here, so the page can) and the
     * capability [base], on lines of its own; nothing without a server (the page as it was). Before the card's
     * scripts: they may keep the page's WebSocket.
     */
    internal fun ingressSocketsScript(server: VitroIslandServer?, base: String): String {
        val ingress = server?.startIngress() ?: return ""
        fun js(s: String) = JSONObject.quote(s).replace("\\/", "/")
        return "\n<script>$ISLAND_INGRESS_JS\nvitroIngressSockets(window, ${js(ingress)}, ${js(base)});\n</script>"
    }

    /**
     * [ISLAND_HELD_CLOCK_JS] at [VitroClock]'s held instant ([VitroClock.instant]: where HA's page starts its clock,
     * not where Vitro's own cards read it), the page's first script; nothing while the clock runs.
     */
    internal fun heldClockScript(): String {
        if (!VitroClock.isFrozen) return ""
        return "<script>\n$ISLAND_HELD_CLOCK_JS\ntry { vitroHoldClock(window, ${VitroClock.instant()}); } catch (e) {}\n</script>"
    }

    /**
     * The island page's Inter: the variable Inter 4.001 Vitro bundles (core's `res/font/inter.ttf`), from the island
     * server ([VitroIslandServer.FONT_PREFIX]). Emitted only where Vitro's own native cards draw Inter
     * ([VitroFonts.usesBundledInter], Android 10 / API 29 up). Below Android 10, native cards fall back to system
     * Roboto, so islands omit this rule too: an island and the native card beside it draw the same letters, and on
     * Android 6 (GeckoView 144, where variable fonts are locked off below API 24) islands keep real Roboto weights
     * instead of variable Inter stuck at one weight (#1474). On Android 10+, Vitro draws its own cards in Inter when a
     * theme names it (the Vitro Glass theme's body font is "Google Sans", "Product Sans", Inter), and Android has no
     * Inter of its own, so an island page without it took the next family of the list, Android's Roboto: a Mushroom
     * lock card's "Front Door Lock" was 100.7 CSS px wide in the island and 108.3 in HA's page (which the parity run
     * gives the same file), and a layout-card's tile next to it sat 7 px left (#1349, #1406, #1404, #1409). Declared
     * as the run's extension declares it on HA's page (`new FontFace('Inter', url, { weight: '100 900' })`): every
     * weight, normal style, and Gecko's automatic optical size. A page whose font list doesn't name Inter never loads
     * it, and a theme or card that declares its own Inter keeps working on every Android version.
     */
    internal const val INTER_FONT_FACE =
        "@font-face { font-family: \"Inter\"; src: url(\"/__vitro/font/inter.ttf\") format(\"truetype\"); font-weight: 100 900; font-style: normal; }"

    /** [INTER_FONT_FACE] with its trailing newline when Vitro's native cards draw bundled Inter; empty below API 29. */
    internal fun interFontFaceRule(): String = if (VitroFonts.usesBundledInter) "$INTER_FONT_FACE\n" else ""

    /**
     * What lies under an island under the [fills] of the cards round it (nearest first): composited onto the first
     * opaque one, else onto the view's color, or kept as layers over the view's own background when the view isn't
     * one color.
     */
    internal fun backdropOf(ctx: VitroCardContext, fills: List<Int>): Backdrop {
        val opaque = fills.indexOfFirst { android.graphics.Color.alpha(it) == 0xFF }
        val above = (if (opaque >= 0) fills.subList(0, opaque) else fills).filter { android.graphics.Color.alpha(it) > 0 }
        val base = if (opaque >= 0) fills[opaque] else viewBackdrop(ctx) ?: return Backdrop(null, above)
        return Backdrop(above.asReversed().fold(base) { under, f -> over(f, under) }, emptyList())
    }

    /**
     * What lies under [island] where it sits now (main thread): the view's background, under the fills of the cards
     * round it. stack-in-card takes its cards' own backgrounds off, so HA shows the stack's `ha-card` under them, not
     * the view. A fill that isn't one color (a gradient) ends the walk: what's under it stays the view's.
     */
    internal fun backdropUnder(island: android.view.View, ctx: VitroCardContext): Backdrop {
        val fills = ArrayList<Int>() // nearest first
        var p = island.parent
        while (p is android.view.View) {
            if (p is dev.glassworks.engine.vitro.ui.CardSurface) {
                val fill = p.surfaceFill() ?: break
                fills += fill
                if (android.graphics.Color.alpha(fill) == 0xFF) break
            }
            p = p.parent
        }
        return backdropOf(ctx, fills)
    }

    /** The view's background when it is one opaque color, which an inline island paints under its card; else null. */
    internal fun viewBackdrop(ctx: VitroCardContext): Int? =
        (ctx.theme.background as? dev.glassworks.engine.vitro.theme.ThemeBackground.Solid)?.color?.takeIf { (it ushr 24) == 0xFF }

    /** A flat compositor clear is visible over a picture or gradient even after first paint. */
    internal fun surfaceColor(card: WebIslandCardView, backdrop: Backdrop, fillViewport: Boolean): Int? {
        if (fillViewport) return card.cardTheme.backgroundColor
        val under = backdrop.color ?: return null
        return if (card.seamless) under else coldColor(card, under)
    }

    /** With a picture or gradient below the card, leave the fill translucent over the actual dashboard. */
    internal fun coldColor(card: WebIslandCardView, under: Int): Int {
        val theme = card.cardTheme
        fun composite(color: Int, base: Int) = ThemeResolver.over(color, base) ?: base
        val mod = card.activeCardMod
        val layers = mod.backgroundLayers ?: if (mod.backgroundColor == null && mod.backgroundGradient == null) theme.cardBackgroundLayers else null
        // A shorthand with no color explicitly sets transparent. A lone background-image keeps its base.
        val base = theme.cardBackgroundLayers?.let { it.color ?: 0 } ?: theme.cardBackgroundColor
        val solid = composite(mod.backgroundColor ?: base, under)
        if (layers != null) return layers.layers.asReversed().fold(solid) { below, layer ->
            layer.stops.firstOrNull()?.let { composite(it.color, below) } ?: below
        }
        return mod.backgroundGradient?.colors?.firstOrNull()?.let { composite(it, solid) } ?: solid
    }

    /** The bridge message that restyles the island to [ctx]'s theme and optional stack-in-card rules. */
    internal fun themeMessage(
        ctx: VitroCardContext,
        fillViewport: Boolean,
        inheritedVars: Map<String, String>,
        backdrop: Backdrop,
        stackKeep: JSONObject?,
    ): JSONObject = JSONObject()
        .put("type", "theme")
        .put("css", themeCss(ctx, fillViewport, inheritedVars, backdrop))
        .put("dark", ctx.theme.dark)
        .put("name", ctx.theme.name)
        .put("stack", stackKeep ?: JSONObject.NULL)

    /** [top] drawn over the opaque [under], as the browser composites a translucent fill. */
    internal fun over(top: Int, under: Int): Int {
        val a = android.graphics.Color.alpha(top) / 255f
        fun mix(t: Int, u: Int) = Math.round(t * a + u * (1 - a)).coerceIn(0, 255)
        return android.graphics.Color.rgb(
            mix(android.graphics.Color.red(top), android.graphics.Color.red(under)),
            mix(android.graphics.Color.green(top), android.graphics.Color.green(under)),
            mix(android.graphics.Color.blue(top), android.graphics.Color.blue(under)),
        )
    }
}

/**
 * What an island's page paints under its card: one opaque [color] (the view's, or a card's fill round the island over
 * it), or, on a view that isn't one color (null), the view's own background with the translucent [fills] of the cards
 * round the island over it, nearest first.
 */
internal data class Backdrop(val color: Int?, val fills: List<Int>)
