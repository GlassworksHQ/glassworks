/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference

/**
 * Layout, pinning, visibility and the card surface read the same CSS several times. Share the immutable
 * result while its inputs are alive. Keeping even a few hundred variable maps can outlive whole views.
 */
internal object CardModCache {
    private const val LIMIT = 256
    private val collected = ReferenceQueue<Map<String, String>>()
    private val styles = object : LinkedHashMap<Key, CardModStyle>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, CardModStyle>?) = size > LIMIT
    }

    private class Key(private val css: String, vars: Map<String, String>, theme: ResolvedTheme?) :
        WeakReference<Map<String, String>>(vars, collected) {
        private val page = theme?.let { WeakReference(it) }
        // The bucket must stay the same when the map is collected, so its entry can be removed.
        private val hash = css.hashCode() * 31 + System.identityHashCode(vars)
        override fun hashCode() = hash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Key || css != other.css) return false
            val vars = get() ?: return false
            if (vars !== other.get()) return false
            // Parsing without a page is different from a page that has since gone away.
            if (page == null) return other.page == null
            val theme = page.get() ?: return false
            return theme === other.page?.get()
        }
    }

    fun getOrParse(css: String, vars: Map<String, String>, theme: ResolvedTheme?, parse: () -> CardModStyle): CardModStyle {
        val key = Key(css, vars, theme)
        synchronized(styles) {
            while (true) styles.remove(collected.poll() as? Key ?: break)
            styles[key]?.let { return it }
        }
        val style = parse()
        synchronized(styles) { styles[key] = style }
        return style
    }
}
