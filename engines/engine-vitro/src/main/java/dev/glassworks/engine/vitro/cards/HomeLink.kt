/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.VitroCardContext

private val ORIGIN = Regex("""^https?://[^/?#\\@\s]+(?=[/?#]|$)""", RegexOption.IGNORE_CASE)

/**
 * The path a Markdown link's [href] opens on this Home Assistant ([haBase]): a rooted path, or a full address of the same
 * origin. Null for a page elsewhere, which stays text: the panel has no browser to send it to.
 */
internal fun homePathOf(href: String, haBase: String): String? {
    val origin = if (href.startsWith("/")) "" else ORIGIN.find(href)?.value?.takeIf { VitroCardContext.sameOrigin(it, haBase) } ?: return null
    return href.substring(origin.length).let { if (it.startsWith("/")) it else "/$it" }.takeIf { !it.startsWith("//") }
}
