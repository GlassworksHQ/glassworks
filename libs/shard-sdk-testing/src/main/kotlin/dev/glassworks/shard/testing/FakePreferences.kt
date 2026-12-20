/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.SharedPreferences

/**
 * [SharedPreferences] in memory, for [FakeShardContext.prefs]: what a shard writes is there to read at once, and
 * listeners hear each change, as with the panel's real preferences file.
 */
public class FakePreferences : SharedPreferences {
    /**
     * Every value, by key, to read or set straight from a test: what the shard's settings page would have saved. A write
     * here doesn't tell listeners; [edit] does. Safe from any thread.
     */
    public val values: MutableMap<String, Any?> = java.util.Collections.synchronizedMap(LinkedHashMap())
    private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

    /** Every value, by key. */
    override fun getAll(): Map<String, *> = synchronized(values) { LinkedHashMap(values) }

    /** The string under [key], or [defValue]. */
    override fun getString(key: String, defValue: String?): String? = synchronized(values) { values[key] as String? ?: defValue }

    /** The string set under [key], or [defValues]. */
    @Suppress("UNCHECKED_CAST") // only putStringSet writes a Set here
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        synchronized(values) { (values[key] as Set<String>?)?.toSet() ?: defValues }

    /** The int under [key], or [defValue]. */
    override fun getInt(key: String, defValue: Int): Int = synchronized(values) { values[key] as Int? ?: defValue }

    /** The long under [key], or [defValue]. */
    override fun getLong(key: String, defValue: Long): Long = synchronized(values) { values[key] as Long? ?: defValue }

    /** The float under [key], or [defValue]. */
    override fun getFloat(key: String, defValue: Float): Float = synchronized(values) { values[key] as Float? ?: defValue }

    /** The boolean under [key], or [defValue]. */
    override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(values) { values[key] as Boolean? ?: defValue }

    /** Whether [key] holds a value. */
    override fun contains(key: String): Boolean = synchronized(values) { key in values }

    /** An editor; [SharedPreferences.Editor.apply] and [SharedPreferences.Editor.commit] both write at once. */
    override fun edit(): SharedPreferences.Editor = Editor()

    /** Hears each changed key. */
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        synchronized(listeners) { listeners += listener }
    }

    /** Stops hearing changes. */
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        synchronized(listeners) { listeners -= listener }
    }

    private inner class Editor : SharedPreferences.Editor {
        // As Android's editor: the last put or remove for a key wins (null is a remove), clear runs first, and only a
        // key whose stored value changed is heard.
        private val pending = LinkedHashMap<String, Any?>()
        private var clear = false

        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { pending[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun remove(key: String) = apply { pending[key] = null }
        override fun clear() = apply { clear = true }
        override fun apply() { commit() }

        override fun commit(): Boolean {
            val changed = LinkedHashSet<String>()
            synchronized(values) {
                if (clear) { changed += values.keys; values.clear() }
                for ((key, value) in pending) {
                    when {
                        value == null -> if (key in values) { values.remove(key); changed += key }
                        values[key] != value -> { values[key] = value; changed += key }
                    }
                }
            }
            val heard = synchronized(listeners) { listeners.toList() }
            for (key in changed) for (listener in heard) listener.onSharedPreferenceChanged(this@FakePreferences, key)
            return true
        }
    }
}
