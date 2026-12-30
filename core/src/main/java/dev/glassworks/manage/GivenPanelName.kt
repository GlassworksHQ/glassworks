/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import java.text.BreakIterator

private const val ZWJ = 0x200D
/** The marks that spell out a flag such as Scotland's, after a black flag. */
private val FLAG_TAGS = 0xE0020..0xE007F

/**
 * What people call the panel Home Assistant lists as [inHome] ([dev.glassworks.KioskPrefs.nameInHome]), or null when nobody
 * named it: [own] is the name the panel gives itself there, which says only its model.
 */
internal fun givenPanelName(inHome: String?, own: String): String? = inHome?.takeIf { it != own }

/**
 * Somebody's [name] for the panel as one line to show: nothing invisible in it that turns the text around it or passes for
 * another name (control characters, direction marks, zero-width ones but those that join an emoji), and at most
 * [PanelScreen.MAX_NAME] long, cut between whole characters.
 */
internal fun shownName(name: String): String {
    val out = StringBuilder()
    var emoji = false
    var i = 0
    while (i < name.length) {
        val c = name.codePointAt(i)
        i += Character.charCount(c)
        val joins = emoji && (c == ZWJ || c in FLAG_TAGS)
        if (!joins && invisible(c)) continue
        out.appendCodePoint(c)
        emoji = joins || isEmoji(c)
    }
    return whole(out.toString().trim()).trim { it.isWhitespace() || it.code == ZWJ }
}

private fun invisible(c: Int) = when (Character.getType(c).toByte()) {
    Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true
    else -> false
}

/** Or what follows one: a skin tone, the mark that asks for its picture. */
private fun isEmoji(c: Int) = c in 0x1F000..0x1FAFF || c == 0xFE0F || Character.getType(c).toByte() == Character.OTHER_SYMBOL

private fun whole(name: String): String {
    if (name.length <= PanelScreen.MAX_NAME) return name
    val breaks = BreakIterator.getCharacterInstance().apply { setText(name) }
    var end = PanelScreen.MAX_NAME + 1
    // Older rules end a character at a joiner, a skin tone or the mark for a picture.
    do end = breaks.preceding(end) while (end > 0 && (name[end - 1].code == ZWJ || extends(name.codePointAt(end))))
    return name.substring(0, end.coerceAtLeast(0))
}

private fun extends(c: Int) = c == ZWJ || c == 0xFE0F || c in 0x1F3FB..0x1F3FF || c in FLAG_TAGS
