/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gestures

/** Dashboard views' paths, as people type or paste them, and which one comes next. */
internal object Views {
    private val ADDRESS = Regex("^https?://[^/]*", RegexOption.IGNORE_CASE)

    /** [typed] as the panel wants it, such as `/lovelace/kitchen`: a pasted address loses its host, its query and its end. */
    fun path(typed: String): String {
        val path = typed.trim().replace(ADDRESS, "").substringBefore('?').substringBefore('#').trim('/')
        return if (path.isEmpty()) "" else "/$path"
    }

    /** Whether [entry] names only a dashboard and [path] is a view of it: Home Assistant opens one when asked for [entry]. */
    fun opens(entry: String, path: String): Boolean = entry.count { it == '/' } == 1 && path.startsWith("$entry/")

    /**
     * The view [step] places from [now] in [views], round and round; the first one (or the last, going back) when [now]
     * isn't among them. An entry that names only a dashboard stands for each of its views that isn't in the list, since
     * Home Assistant opens a view of it. Null when there are none.
     */
    fun next(views: List<String>, now: String?, step: Int): String? {
        if (views.isEmpty()) return null
        val at = views.indexOf(now).takeIf { it >= 0 } ?: views.indexOfFirst { now != null && opens(it, now) }
        if (at < 0) return if (step > 0) views.first() else views.last()
        return views[(at + step).mod(views.size)]
    }
}
