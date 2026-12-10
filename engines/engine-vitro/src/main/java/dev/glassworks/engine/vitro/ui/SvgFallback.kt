/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.CardConfig

/**
 * The SVG pictures by URL this session found Vitro can't draw as HA does (#1804: what AndroidSVG doesn't draw, one past
 * [SvgPicture.MAX_SVG_BYTES], one it can't parse), each with why. A view holding a card whose picture is one goes to
 * HA's frontend ([cardReason], read with the learned reasons of
 * [dev.glassworks.engine.vitro.compat.IslandFrontend]), as a view with a card Vitro doesn't draw does.
 *
 * Kept per picture, by its full URL on its Home Assistant ([ImageBody.absolute]): one card's SVG with a filter doesn't
 * send every picture card's view away, and another Home Assistant's file of the same path is its own. Not persisted: the next session finds it again on the first load, and the file
 * may have changed by then.
 */
object SvgFallback {
    private val learned = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** True when no SVG was found this session: the views' own reasons are the whole answer. */
    val isEmpty: Boolean get() = learned.isEmpty()

    /**
     * Records that the picture at [fullUrl] (the loader's: HA's origin and the path, as the browser reads it) needs HA's
     * frontend for [reason]. Keyed so, another Home Assistant's file of the same path isn't this one's, and every
     * spelling of it (relative, absolute, with whitespace the browser drops) finds it. True when new.
     */
    fun record(fullUrl: String, reason: String): Boolean = learned.putIfAbsent(fullUrl, reason) == null

    /** Why the picture at [fullUrl] needs HA's frontend, or null. */
    fun reason(fullUrl: String): String? = if (learned.isEmpty()) null else learned[fullUrl]

    /**
     * Why [card] needs HA's frontend for an SVG picture of its own on the Home Assistant at [haBase]: its `image`, or its
     * picture header's or footer's (an entities card's). Null when none was found, or with no Home Assistant. The cards
     * inside it are asked on their own ([dev.glassworks.engine.vitro.compat.WebFallback]).
     */
    fun cardReason(card: CardConfig, haBase: String?): String? {
        if (learned.isEmpty() || haBase.isNullOrEmpty()) return null
        fun of(url: Any?, where: String) = (url as? String)?.let { reason(ImageBody.absolute(it, haBase)) }
            ?.let { "`${card.type}` `$where` is an SVG with $it, which Vitro doesn't draw as HA does" }
        of(card.raw.opt("image"), "image")?.let { return it }
        for (key in listOf("header", "footer")) {
            val part = card.raw.optJSONObject(key)?.takeIf { it.text("type") == "picture" } ?: continue
            of(part.opt("image"), "$key.image")?.let { return it }
        }
        return null
    }

    /** Tests: a new session. */
    fun clear() = learned.clear()
}
