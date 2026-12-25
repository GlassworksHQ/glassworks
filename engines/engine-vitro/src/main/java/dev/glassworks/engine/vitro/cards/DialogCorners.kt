/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * The corners of what opens over the dashboard, CSS px, as the theme has them. Each follows the element Home Assistant builds
 * it with, the same in 20260930.5, 20261028.8 and 20261125.6. A window that fills the screen has none, whatever the theme says.
 */
internal object DialogCorners {
    /** `ha-dialog`, `ha-adaptive-dialog` and `ha-adaptive-popover`: `var(--ha-dialog-border-radius, var(--ha-border-radius-3xl))`. */
    fun dialog(theme: ResolvedTheme): Float = read(theme, "ha-dialog-border-radius") ?: popover(theme)

    /** `ha-adaptive-dialog` as a sheet: it hands its `ha-bottom-sheet` `--ha-border-radius-2xl`, so the dialog's own variable isn't asked. */
    fun sheet(theme: ResolvedTheme): Float = read(theme, "ha-border-radius-2xl") ?: 20f

    /** An `ha-bottom-sheet` that nothing hands corners (the date range's). */
    fun plainSheet(theme: ResolvedTheme): Float = read(theme, "ha-bottom-sheet-border-radius") ?: read(theme, "ha-dialog-border-radius") ?: sheet(theme)

    /** A bare `wa-popover` (the date range's): `--wa-panel-border-radius` (wa.globals.ts). */
    fun popover(theme: ResolvedTheme): Float = read(theme, "ha-border-radius-3xl") ?: 24f

    /** `ha-generic-picker`'s popover, a menu's surface. */
    fun menu(theme: ResolvedTheme): Float = read(theme, "ha-border-radius-md") ?: 8f

    /** Null where the theme says nothing, or only a browser can read it, which the log says once. */
    private fun read(theme: ResolvedTheme, name: String): Float? {
        val own = theme.vars[name] ?: return null
        val value = if ("var(" in own) ThemeResolver.resolveValue(own, theme.vars, 0) else own
        val even = CssCorners.parse(value, CssLength.HA_ROOT_FONT_PX * theme.fontScale)?.even
        if (even == null) UnreadCss.note(name, value)
        return even
    }
}
