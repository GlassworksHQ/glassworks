/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.MediaEnv
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ElementThemes
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.theme.ThemeResolver
import java.lang.ref.WeakReference
import org.json.JSONObject

/** Main-thread cache owned by one dashboard. A new profile, mode or catalog replaces the whole cache. */
internal class DashboardThemes(
    private val catalog: ThemeCatalog,
    private val dark: Boolean,
    private val user: String?,
    private var media: MediaEnv? = null,
) {
    private class Recent<K, V>(private val limit: Int) : LinkedHashMap<K, V>(limit, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > limit
    }

    private data class ViewKey(val name: String?, val background: String?, val image: String?)

    // The parent and the inherited card-mod variables live as long as the card's scope. Never hash a whole theme.
    private class CardKey(parent: ResolvedTheme, val name: String, val vars: Map<String, String>) {
        private val from = WeakReference(parent)
        private val hash = (System.identityHashCode(parent) * 31 + name.hashCode()) * 31 + vars.hashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?): Boolean {
            if (other === this) return true
            val parent = from.get() ?: return false
            return other is CardKey && parent === other.from.get() && name == other.name && vars == other.vars
        }
    }

    private class Entry(val theme: ResolvedTheme, val queries: Map<String, Boolean?>)

    // A cached routing decision can remember this identity without retaining the dashboard.
    val identity = Any()
    private val views = Recent<ViewKey, Entry>(8)
    private val cards = Recent<CardKey, Entry>(32)
    private val rules = Recent<String, Map<String, String>>(8)
    private val mediaQueries = LinkedHashMap<String, Boolean?>()
    private fun resolveEntry(
        inherit: Map<String, Boolean?> = emptyMap(),
        build: (((String) -> Boolean?)?) -> ResolvedTheme,
    ): Entry {
        val env = media ?: return Entry(build(null), emptyMap())
        var asked: LinkedHashMap<String, Boolean?>? = null
        val resolved = build { q ->
            env.matches(q).also {
                mediaQueries[q] = it
                (asked ?: LinkedHashMap<String, Boolean?>(inherit).also { m -> asked = m })[q] = it
            }
        }
        return Entry(resolved, asked ?: inherit)
    }
    private fun declarations(name: String): Map<String, String> {
        if (name.isEmpty()) return emptyMap()
        val def = catalog.themes[name]
        val key = if (def == null || def.base.isEmpty() && (if (dark) def.dark else def.light).isEmpty()) "default" else name
        return rules.getOrPut(key) { ElementThemes.rules(catalog, dark, key) }
    }
    private val profileEntry by lazy { resolveEntry { ThemeResolver.resolve(catalog, dark, user, mediaAnswer = it) } }
    val profile: ResolvedTheme get() = profileEntry.theme

    /** The `@media` queries and answers recorded for [theme] (and its parent theme chain), by reference. */
    fun queriesOf(theme: ResolvedTheme): Map<String, Boolean?> {
        if (mediaQueries.isEmpty()) return emptyMap()
        if (theme === profileEntry.theme) return profileEntry.queries
        views.values.firstOrNull { it.theme === theme }?.let { return it.queries }
        cards.values.firstOrNull { it.theme === theme }?.let { return it.queries }
        return emptyMap()
    }

    fun matches(input: ThemeCatalog, mode: Boolean, profileName: String?, now: MediaEnv? = null): Boolean {
        if (catalog !== input || dark != mode || user != profileName) return false
        if (now != null) {
            if (mediaQueries.any { (q, was) -> now.matches(q) != was }) return false
            media = now
        }
        return true
    }

    fun view(name: String?, background: String? = null, image: JSONObject? = null): ResolvedTheme {
        if (name.isNullOrEmpty() && background == null && image == null) return profile
        return views.getOrPut(ViewKey(name, background, image?.toString())) {
            val local = name?.let(::declarations).orEmpty()
            if (name != null && local.isNotEmpty()) {
                resolveEntry(profileEntry.queries) { ElementThemes.resolve(profile, name, local, emptyMap(), background, image, mediaAnswer = it) }
            } else {
                Entry(withBackground(background, image), profileEntry.queries)
            }
        }.theme
    }

    private fun withBackground(css: String?, image: JSONObject?): ResolvedTheme {
        val color = profile.backgroundColor
        val picture = image?.let { ViewImageBackground.parseObject(it, color) }
        val spec = css?.takeIf(String::isNotBlank) ?: profile.backgroundCss
        if (picture == null && spec == profile.backgroundCss) return profile
        val paint = picture?.let { ThemeBackground.ImageUrl(it.image, color, it) }
            ?: ThemeResolver.parseBackground(spec, color, forceAllFixed = spec != null && ThemeResolver.hasStandaloneFixed(spec))
        return profile.copy(background = paint, backgroundCss = spec)
    }

    fun card(parent: ResolvedTheme, name: String, vars: Map<String, String> = emptyMap()): ResolvedTheme {
        val local = declarations(name)
        if (local.isEmpty()) return parent
        // hui-view-container sets variables, not color or font-size. Only an enclosing ha-card changes inherited text.
        return cards.getOrPut(CardKey(parent, name, vars)) {
            resolveEntry(queriesOf(parent)) {
                ElementThemes.resolve(parent, name, local, vars, hostText = parent.hostText, hostFontPx = parent.inheritedFontPx, mediaAnswer = it)
            }
        }.theme
    }
}

internal fun DashboardThemes.view(view: ViewConfig) = view(view.theme, view.background, view.backgroundObject)
internal fun VitroView.viewTheme(view: ViewConfig) = themes().view(view)
