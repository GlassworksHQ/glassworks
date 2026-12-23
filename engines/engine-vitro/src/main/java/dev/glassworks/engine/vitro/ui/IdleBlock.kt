/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject

/**
 * A dashboard view as one see-through block over the screensaver (#3923), on the page's own connection.
 *
 * The view's cards are built by a second, bare [VitroView] that shares [page]'s [VitroSession] (states, sign-in, the
 * socket), so there's no second connection and [page] keeps its dashboard. The block has a set width and is as tall as
 * its cards. No header, badges, footer, pop-ups or pinned cards. Native cards only: a web card is a surface of its own,
 * which can't be see-through over a picture. One block, opened once. Main thread.
 */
internal class IdleBlock(
    private val page: VitroView,
    private val block: ViewBlock,
    /** Whether Home Assistant's own page opens a dashboard for the page's user: its config comes to anyone who asks. */
    private val mayOpen: (dashboard: String?) -> Boolean,
    private val done: (View?, ViewProblem?) -> Unit,
) : AutoCloseable {
    private var host: VitroView? = null
    private var unfollow: (() -> Unit)? = null
    private var closed = false

    fun open() {
        val session = page.session ?: return answer(null, ViewProblem.OFFLINE)
        if (!mayOpen(block.dashboard)) return answer(null, ViewProblem.MISSING)
        val ask = JSONObject().put("type", "lovelace/config").put("force", false)
        if (block.dashboard != null) ask.put("url_path", block.dashboard)
        // Answered and parsed on the socket's thread.
        session.callWs(ask) { ok, result, error ->
            val config = (result as? JSONObject)?.takeIf { ok }?.let { runCatching { LovelaceParser.parseDashboard(it) }.getOrNull() }
            // Anything else it says no with is Home Assistant still starting, or nobody answering.
            val missing = ok || error?.opt("code") in setOf("config_not_found", "unauthorized")
            page.mainHandler.post {
                if (closed) return@post
                val view = config?.let { c ->
                    val index = c.viewIndex(block.view, page.currentUserId())
                    // An unknown path opens the first view on a dashboard; here that would be the wrong one, all night.
                    // Without one, it's the first the user sees; a view hidden from them opens by its address, as in Home Assistant.
                    c.views.getOrNull(index)?.takeIf {
                        if (block.view == null) it.visibleTo(page.currentUserId()) else it.path == block.view || block.view == index.toString()
                    }
                }
                when {
                    view == null -> answer(null, if (missing) ViewProblem.MISSING else ViewProblem.OFFLINE)
                    needsWeb(view) -> answer(null, ViewProblem.NEEDS_WEB)
                    else -> follow(session, view)
                }
            }
        }
    }

    private fun answer(view: View?, problem: ViewProblem?) {
        page.mainHandler.post { if (!closed) done(view, problem) }
    }

    private fun needsWeb(view: ViewConfig): Boolean =
        (CardRouter.tierCounts(view, IslandScripts.of(page.resourcesList))[CardTier.WEB_ISLAND] ?: 0) > 0 ||
            CardRouter.followsAllEntities(view) || page.fallbackReason(view) != null

    /** Follows the view's entities beside the page's, and builds once they're here (or after [STATES_WAIT_MS]). */
    private fun follow(session: VitroSession, view: ViewConfig) {
        val ids = CardRouter.referencedEntities(view)
        unfollow = session.followWhile(ids)
        session.loadDisplay(ids)
        var waited = 0L
        fun check() {
            if (closed) return
            if (waited < STATES_WAIT_MS && ids.any { page.store[it] == null && !page.store.isMissing(it) }) {
                waited += STATES_CHECK_MS
                page.mainHandler.postDelayed(::check, STATES_CHECK_MS)
                return
            }
            // A card that throws is HA's error card in its place ([buildCard]); this guards the layout round them.
            val made = try { build(view) } catch (e: Exception) {
                VitroFailures.report("build", null, e)
                return done(null, ViewProblem.NEEDS_WEB)
            }
            done(made, if (made == null) ViewProblem.OFFLINE else null)
        }
        check()
    }

    private fun build(view: ViewConfig): View? {
        val session = page.session ?: return null
        val h = VitroView(page.context, page.store, Color.TRANSPARENT)
        h.removeAllViews() // the header, sidebar and toasts: only the cards go in
        h.session = session
        // Setting it said that sheets open over the block: they open over the page.
        session.stateDraws.sheetOpen = { page.sheetOpen }
        h.currentUserId = page.currentUserId
        if (page.resourcesKnown) h.resourcesList = page.resourcesList
        h.setThemes(page.themeCatalog)
        h.setUserTheme(ProfileTheme(page.userThemeName, dark = true)) // light text, whatever the photo
        val resolved = ThemeResolver.resolve(h.themeCatalog, h.darkMode, view.theme ?: h.userThemeName)
        val theme = if (block.clearCards) resolved.withoutCardSurface() else resolved
        val ctx = h.cardContext(theme, viewIndex = -1, viewType = view.type)
            ?.let { VitroCardContext(it.session, it.scope.copy(lookOnly = true)) }?.withFontFamily(VitroFonts.familyFor(theme)) ?: return null
        val cards = if (view.isSectionsLayout) h.buildSectionsLayout(view, ctx, block.widthDp) else h.buildMasonryLayout(view.cards, ctx, block.widthDp)
        cards.layoutDirection = page.layoutDirection
        h.addView(cards, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        host = h
        return IdleBlockFrame(h, h.px(INSET_DP.toFloat()), shaded = block.clearCards)
    }

    /** Ends its cards and stops following its entities. */
    override fun close() {
        if (closed) return
        closed = true
        unfollow?.invoke()
        host?.let { h ->
            releaseBuildListeners(h)
            h.cancelPendingBuilds()
            h.session = null
        }
        host = null
    }

    companion object {
        /** The room round the cards, inside the block. */
        const val INSET_DP = 24
        const val STATES_WAIT_MS = 1_500L
        private const val STATES_CHECK_MS = 50L
    }
}

/** This theme with nothing drawn behind a card's content, and its text light enough for a photo. Icons keep their colors. */
internal fun ResolvedTheme.withoutCardSurface(): ResolvedTheme = copy(
    vars = vars + mapOf(
        "ha-card-background" to "transparent",
        "ha-card-border-width" to "0",
        "ha-card-border-color" to "transparent",
        "ha-card-box-shadow" to "none",
        "ha-card-backdrop-filter" to "none",
        "primary-text-color" to "#ffffff",
        "secondary-text-color" to "#dedede",
    ),
    cardBackgroundColor = Color.TRANSPARENT,
    cardBorderColor = Color.TRANSPARENT,
    cardBorderWidthDp = 0f,
    cardElevationDp = 0f,
    primaryTextColor = Color.WHITE,
    secondaryTextColor = 0xFFDEDEDE.toInt(),
)
