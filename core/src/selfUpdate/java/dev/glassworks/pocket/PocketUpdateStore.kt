/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.settings.ResetFiles
import dev.glassworks.update.GithubRelease
import dev.glassworks.update.Releases
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What Pocket's updates remember from one start to the next, in files of their own. Read on the update thread, except
 * [takePlace], which costs nothing but a look for a file that's only there after an install.
 */
internal class PocketUpdateStore(context: Context) {
    private val prefs by lazy { context.getSharedPreferences(ResetFiles.POCKET_UPDATE, Context.MODE_PRIVATE) }
    private val placeFile by lazy { ResetFiles.pocketPage(context) }

    /** When GitHub last answered, and until when it isn't asked again by itself after it didn't. Wall clock, in ms. */
    val checkedAt: Long get() = prefs.getLong(CHECKED, 0)
    val waitsUntil: Long get() = prefs.getLong(WAITS, 0)

    /** The ETag of the last list, good only for the channel it was picked from. */
    fun etag(channel: String): String? = prefs.getString(ETAG, null).takeIf { prefs.getString(CHANNEL, null) == channel }

    /** The release last found, as GitHub's list had it, to be checked and picked again with every rule. */
    val found: List<GithubRelease>
        get() = prefs.getString(RELEASE, null)?.let { runCatching { Releases.parseList(it) }.getOrNull() }.orEmpty()

    fun checked(at: Long, channel: String, etag: String?, release: GithubRelease?) = prefs.edit()
        .putLong(CHECKED, at).remove(WAITS).putString(CHANNEL, channel).putString(ETAG, etag)
        .putString(RELEASE, release?.let { JSONArray().put(json(it)).toString() }).apply()

    /** The same list as last time. */
    fun checkedAgain(at: Long) = prefs.edit().putLong(CHECKED, at).remove(WAITS).apply()

    fun failed(until: Long) = prefs.edit().putLong(WAITS, until).apply()

    /**
     * The version someone wanted as they went to allow installs, and when: Android 11 ends an app as that's switched on.
     * Written at once, for the same reason.
     */
    var wanted: Pair<String, Long>?
        get() = prefs.getString(WANTED, null)?.let { it to prefs.getLong(WANTED_AT, 0) }
        set(v) { prefs.edit().putString(WANTED, v?.first).putLong(WANTED_AT, v?.second ?: 0).commit() }

    /** The last session that was handed to Android, or -1. Written at once: Android may end the app right after. */
    var committed: Int
        get() = prefs.getInt(COMMITTED, -1)
        set(v) { prefs.edit().putInt(COMMITTED, v).commit() }

    class Place(val home: String, val url: String, val version: String, val at: Long)

    /** Where someone is as [Place.version] gets installed, which ends the app. */
    fun keepPlace(place: Place?) {
        if (place == null) { placeFile.delete(); return }
        placeFile.writeText(JSONObject().put("home", place.home).put("url", place.url).put("version", place.version).put("at", place.at).toString())
    }

    fun takePlace(): Place? {
        if (!placeFile.isFile) return null
        val place = runCatching {
            JSONObject(placeFile.readText()).run { Place(getString("home"), getString("url"), getString("version"), getLong("at")) }
        }.getOrNull()
        placeFile.delete()
        return place
    }

    /** [r] as GitHub's list has it, without what nobody reads again. */
    internal fun json(r: GithubRelease) = JSONObject()
        .put("tag_name", r.tag).put("html_url", r.htmlUrl).put("draft", r.draft).put("prerelease", r.prerelease)
        .put("assets", JSONArray().apply {
            for (a in r.assets) put(JSONObject().put("name", a.name).put("browser_download_url", a.url).put("size", a.size).put("digest", a.digest?.let { "sha256:" + Releases.hex(it) }))
        })

    private companion object {
        const val CHECKED = "checked_at"
        const val WAITS = "waits_until"
        const val CHANNEL = "channel"
        const val ETAG = "etag"
        const val RELEASE = "release"
        const val WANTED = "wanted"
        const val WANTED_AT = "wanted_at"
        const val COMMITTED = "committed"
    }
}
