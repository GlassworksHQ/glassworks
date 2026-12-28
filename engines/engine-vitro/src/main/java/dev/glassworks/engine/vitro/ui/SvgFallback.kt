/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.compat.DataImages
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * The SVG pictures by URL this session found Vitro can't draw as HA does (#1804: what AndroidSVG doesn't draw, one past
 * [SvgPicture.MAX_SVG_BYTES], one it can't parse), each with why. A view holding a card whose picture is one goes to
 * HA's frontend ([cardReason], read with the learned reasons of
 * [dev.glassworks.engine.vitro.compat.IslandFrontend]), as a view with a card Vitro doesn't draw does.
 *
 * Kept per picture by its full URL on its Home Assistant ([ImageBody.absolute]) or by a digest of the inline
 * source. One card's SVG with a filter doesn't send every picture card's view away. The next session checks again.
 */
object SvgFallback {
    private val learned = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var hasInline = false

    /** Never keep the data URI in the session or pass it to diagnostics. */
    internal fun inlineKey(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        return "inline-svg:" + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private fun inlineSource(value: Any?): String? {
        val uri = MediaSourceResolver.extractImageUrl(value) ?: return null
        return if (DataImages.isDataUri(uri)) reason(inlineKey(uri)) else null
    }

    /** Only visit picture sources. A matching string in text, metadata or action data isn't a picture. */
    private fun inlineIn(value: Any?): String? {
        when (value) {
            is JSONObject -> for (key in value.keys()) {
                when (key) {
                    "image", "dark_mode_image" -> inlineSource(value.opt(key))?.let { return it }
                    "state_image" -> {
                        val images = value.optJSONObject(key) ?: continue
                        for (state in images.keys()) inlineSource(images.opt(state))?.let { return it }
                    }
                    "header", "footer", "elements", "entities", "shortcuts", "buttons" -> inlineIn(value.opt(key))?.let { return it }
                }
            }
            is JSONArray -> for (i in 0 until value.length()) inlineIn(value.opt(i))?.let { return it }
        }
        return null
    }

    /** A view background is loaded directly, without a picture card. */
    internal fun backgroundReason(view: JSONObject): String? {
        if (!hasInline) return null
        val why = when (val background = view.opt("background")) {
            is JSONObject -> inlineSource(background.opt("image"))
            is String -> CssBackground.parse(background, allowImages = true)?.layers
                ?.firstNotNullOfOrNull { (it as? CssBackground.Image)?.let { img -> inlineSource(img.style.image) } }
                ?: inlineSource(ViewImageBackground.parseCssOrUrl(background, 0)?.image)
            else -> null
        }
        return why?.let { describe("view", "background.image", it) }
    }

    private fun describe(type: String, where: String, why: String) =
        "`$type` `$where` is an SVG with $why, which Vitro doesn't draw as HA does"

    /** True when no SVG was found this session: the views' own reasons are the whole answer. */
    val isEmpty: Boolean get() = learned.isEmpty()

    /**
     * Records that the picture at [fullUrl] (the loader's: HA's origin and the path, as the browser reads it) needs HA's
     * frontend for [reason]. Keyed so, another Home Assistant's file of the same path isn't this one's, and every
     * spelling of it (relative, absolute, with whitespace the browser drops) finds it. True when new.
     */
    fun record(fullUrl: String, reason: String): Boolean {
        if (fullUrl.startsWith("inline-svg:")) hasInline = true
        return learned.putIfAbsent(fullUrl, reason) == null
    }

    /** Why the picture at [fullUrl] needs HA's frontend, or null. */
    fun reason(fullUrl: String): String? = if (learned.isEmpty()) null else learned[fullUrl]

    /**
     * Why [card] needs HA's frontend for an SVG picture of its own on the Home Assistant at [haBase]: its `image`, or its
     * picture header's or footer's (an entities card's). Null when none was found, or with no Home Assistant. The cards
     * inside it are asked on their own ([dev.glassworks.engine.vitro.compat.WebFallback]).
     */
    fun cardReason(card: CardConfig, haBase: String?): String? {
        if (learned.isEmpty() || haBase.isNullOrEmpty()) return null
        if (hasInline) inlineIn(card.raw)?.let { return describe(card.type, "image", it) }
        fun of(url: Any?, where: String) = (url as? String)?.takeUnless { DataImages.isDataUri(it.trimStart { c -> c <= ' ' }) }
            ?.let { reason(ImageBody.absolute(it, haBase)) }
            ?.let { describe(card.type, where, it) }
        of(card.raw.opt("image"), "image")?.let { return it }
        for (key in listOf("header", "footer")) {
            val part = card.raw.optJSONObject(key)?.takeIf { it.text("type") == "picture" } ?: continue
            of(part.opt("image"), "$key.image")?.let { return it }
        }
        return null
    }

    /** Tests: a new session. */
    fun clear() {
        learned.clear()
        hasInline = false
    }
}
