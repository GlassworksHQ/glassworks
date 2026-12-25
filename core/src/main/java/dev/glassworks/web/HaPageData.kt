/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * What the app keeps from Home Assistant's pages outside the browser engine's own profile, so the factory reset can
 * take it all (#33). Vitro made each of these, and they stay on disk after Vitro is turned off:
 * - the copy of HA's `localStorage` ([HaPageStorage]);
 * - the island server's port ([ISLAND_PREFS]): forgetting it gives the islands a new origin, so whatever cards kept in
 *   the old one's storage can't be read by the next Home Assistant's cards;
 * - HA's frontend strings, cached per frontend version and language ([FRONTEND_CACHE], in the app's cache folder);
 * - the fonts the dashboard's stylesheets declared, fetched from that Home Assistant ([FONTS_CACHE], in the cache folder);
 * - the sizes its custom cards gave in islands, by a digest of each card's config ([CARD_SIZES_CACHE], in the cache folder);
 * - the icons it read out of that Home Assistant's icon sets ([ICONS_CACHE], in the cache folder);
 * - its warm start: per Home Assistant and sign-in, the themes, the user's theme choice, the Lovelace resources and the
 *   configs of the last few dashboards, never entity states or tokens ([WARM_CACHE], in the cache folder);
 * - what was chosen on Vitro's energy cards ([ENERGY_PREFS]);
 * - the legacy History targets record ([PANEL_PREFS]).
 */
object HaPageData {
    /** Vitro's island server keeps its port here (VitroEngine). */
    const val ISLAND_PREFS = "vitro_island"

    /** What was chosen on Vitro's energy cards, per Home Assistant (EnergyChoices). */
    const val ENERGY_PREFS = "vitro_energy"

    /** The shape of each camera's picture, per Home Assistant (MoreInfoCamera). */
    const val CAMERA_PREFS = "vitro-camera-ratios"

    /** Legacy History targets. Clear on reset for upgrades from earlier builds. */
    const val PANEL_PREFS = "vitro_native_panels"

    /** Vitro's cache of HA's frontend strings, under the app's cache folder (VitroEngine, HaFrontend). */
    const val FRONTEND_CACHE = "vitro-frontend"

    /** Vitro's cache of the dashboard's web fonts and their stylesheets, under the app's cache folder (WebFonts). */
    const val FONTS_CACHE = "vitro-fonts"

    /** Vitro's island card sizes, under the app's cache folder (IslandCardSizes). */
    const val CARD_SIZES_CACHE = "vitro-card-sizes"

    /** Vitro's copies of icons from the dashboard's icon sets, under the app's cache folder (IconSetStore). */
    const val ICONS_CACHE = "vitro-icons"

    /** Vitro's warm start, under the app's cache folder (WarmDashboardCache). */
    const val WARM_CACHE = "vitro-warm"

    /** The folder in the app's cache folder with one more for each [space] but the app's own. */
    private const val SPACES_CACHE = "homes"

    /**
     * What the open home's page storage, choices and caches are kept under (dev.glassworks.pocket.Home.space), so that two
     * homes at one address never read each other's. "", the app's own place, on every wall panel and for Pocket's first
     * home. [dev.glassworks.auth.HaAuth] sets it as it opens a home, before the home's page. The warm start needs none: its
     * key has the sign-in in it. [FRONTEND_CACHE] is shared, as it holds only Home Assistant's own public files.
     */
    @Volatile var space: String = ""
        internal set

    /** The cache folder for what is one Home Assistant's own: the app's, or the [space]'s in it. */
    fun cacheDir(context: Context): File = context.applicationContext.cacheDir.let { if (space.isEmpty()) it else File(File(it, SPACES_CACHE), space) }

    /** The preferences [name] for what is one Home Assistant's own, in the [space]. */
    fun prefs(context: Context, name: String): SharedPreferences = context.getSharedPreferences(named(name, space), Context.MODE_PRIVATE)

    private fun named(name: String, space: String) = if (space.isEmpty()) name else "$name.$space"

    /** Removes what was kept under [gone], a removed home's. The app's own place isn't one home's alone: all but its storage copy stays. */
    internal fun forgetSpace(context: Context, gone: String) {
        val app = context.applicationContext ?: context
        HaPageStorage.forget(app, gone)
        if (gone.isEmpty()) return
        for (name in listOf(ENERGY_PREFS, CAMERA_PREFS)) app.getSharedPreferences(named(name, gone), Context.MODE_PRIVATE).edit().clear().apply()
        runCatching { File(File(app.cacheDir, SPACES_CACHE), gone).deleteRecursively() }
    }

    /**
     * Held while the warm start's files are written ([WARM_CACHE], WarmDashboardCache) or removed here: a removal never
     * lands in the middle of a write.
     */
    val warmStartLock = Any()

    /**
     * Bumped by every removal of the warm start ([forgetWarmStart], [forget]). WarmDashboardCache stamps each key with
     * it when the key is made, and writes nothing for a key from before the last removal: a write a page queued for the
     * sign-in that just went can't put its files back.
     */
    @Volatile var warmStartEpoch: Int = 0
        private set

    /**
     * Removes Vitro's warm start and the icons it read, from the app's cache folder [cacheDir]: a sign-out does, and a sign-in that
     * replaces another, so no other account's dashboards stay on the panel. False when a file stayed.
     */
    fun forgetWarmStart(cacheDir: File): Boolean = synchronized(warmStartLock) {
        warmStartEpoch++
        listOf(WARM_CACHE, ICONS_CACHE).map { File(cacheDir, it) }.map { !it.exists() || it.deleteRecursively() }.all { it }
    }

    /**
     * A sign-in was stored over [before] (the refresh token the panel had, or null when unknown or none): the warm
     * start goes unless it's the same sign-in ([after]'s refresh token is [before]), as an installer's handover of the
     * panel's own sign-in is. False when a file stayed.
     */
    fun signInReplaced(cacheDir: File, before: String?, after: String?): Boolean =
        if (before != null && before == after) true else forgetWarmStart(cacheDir)

    /** Removes all of it. False when a file stayed. */
    fun forget(context: Context): Boolean {
        val app = context.applicationContext
        val storage = HaPageStorage.of(app).clear()
        val island = app.getSharedPreferences(ISLAND_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val energy = app.getSharedPreferences(ENERGY_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val panels = app.getSharedPreferences(PANEL_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val cache = listOf(FRONTEND_CACHE, FONTS_CACHE, CARD_SIZES_CACHE, SPACES_CACHE).map { File(app.cacheDir, it) }
            .map { !it.exists() || it.deleteRecursively() }.all { it }
        val warm = forgetWarmStart(app.cacheDir)
        return storage && island && energy && panels && cache && warm
    }
}
