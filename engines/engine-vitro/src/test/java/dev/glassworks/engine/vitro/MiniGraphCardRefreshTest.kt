/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import org.junit.Rule

/**
 * mini-graph-card reads its history again every five minutes while it's drawn. A card that isn't (its cached view
 * hidden, or culled out of the drawn band) doesn't, and reads once it's drawn again only if a refresh came due.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MiniGraphCardRefreshTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private var reads = 0

    private val ends = ArrayList<Long>()

    private fun card(activity: Activity, options: String = ""): MiniGraphCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> reads++ }, fetchHistoryUntil = { _, _, endMs, _ -> ends += endMs }, subscribeTemplate = { _, _ -> {} },
            // The looper's clock, which the test moves on, as epoch ms the way a panel's is: a clock that starts near 0
            // can't tell a read the card made from no read at all (lastReadAt = 0).
            now = { EPOCH_MS + SystemClock.uptimeMillis() },
        )
        return MiniGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", "entities": ["sensor.power"]$options}""")))
    }

    private fun shown(): Pair<Activity, MiniGraphCardView> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = card(activity)
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card)
        return activity to card
    }

    @Test
    fun aCardScrolledAwayAndBackRightAfterItsBuildDoesntReadAgain() {
        // The constructor's read counts: a card culled and drawn again a minute later waits for its refresh. Greptile on
        // #1580: `lastReadAt`, declared after `init`, was reset to 0 after the constructor's read set it.
        val (_, card) = shown()
        assertEquals("the constructor's read", 1, reads)
        card.setCulled(true)
        ShadowLooper.idleMainLooper(1, TimeUnit.MINUTES)
        card.setCulled(false)
        assertEquals("drawn again a minute after its read: no read", 1, reads)
        ShadowLooper.idleMainLooper(4, TimeUnit.MINUTES)
        assertEquals("the refresh, five minutes after the constructor's read", 2, reads)
    }

    @Test
    fun onlyAGraphGroupedByDayOrHourSetsWhereItsHistoryEnds() {
        // One up to now leaves the end to the session's own read, which asks a minute past it (HaDashboardClientTest).
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        card(activity)
        card(activity, """, "group_by": "interval"""")
        assertEquals(2 to emptyList<Long>(), reads to ends)
        card(activity, """, "group_by": "hour"""")
        card(activity, """, "group_by": "date"""")
        assertEquals("no read up to now", 2, reads)
        val hour = 3_600_000L
        val zone = java.util.TimeZone.getDefault().toZoneId()
        val midnight = java.time.Instant.ofEpochMilli(EPOCH_MS).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(listOf((EPOCH_MS / hour + 1) * hour, midnight), ends)
    }

    @Test
    fun aDrawnCardReadsEveryFiveMinutes() {
        val (_, _) = shown()
        assertEquals("the constructor's read", 1, reads)
        ShadowLooper.idleMainLooper(11, TimeUnit.MINUTES)
        assertEquals("two refreshes in 11 minutes", 3, reads)
    }

    @Test
    fun aHiddenCachedViewsCardDoesntPoll() {
        val (_, card) = shown()
        card.setViewHidden(true)
        ShadowLooper.idleMainLooper(11, TimeUnit.MINUTES)
        assertEquals("no refresh while its view is hidden", 1, reads)
        card.setViewHidden(false)
        assertEquals("a refresh came due while hidden: read at once", 2, reads)
        ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES)
        assertEquals("and every five minutes from then", 3, reads)
    }

    @Test
    fun aCulledCardDoesntPollAndAQuickScrollDoesntRead() {
        val (_, card) = shown()
        card.setCulled(true)
        ShadowLooper.idleMainLooper(11, TimeUnit.MINUTES)
        assertEquals("no refresh while culled", 1, reads)
        card.setCulled(false)
        assertEquals("due: read at once", 2, reads)
        // Scrolled out and back within the five minutes: no read for it, and the refresh keeps its time.
        card.setCulled(true)
        ShadowLooper.idleMainLooper(1, TimeUnit.MINUTES)
        card.setCulled(false)
        assertEquals("not due: no read", 2, reads)
        ShadowLooper.idleMainLooper(4, TimeUnit.MINUTES)
        assertEquals("the refresh, five minutes after the last read", 3, reads)
    }

    /** A kept view that comes back would have all its graphs read at once: each reads as it comes into sight. */
    @Test
    fun aCardBackOnThePageOutOfSightReadsOnlyAsItsSeen() {
        fun check(way: String, out: (MiniGraphCardView, Boolean) -> Unit) {
            val (_, card) = shown()
            val root = card.parent as FrameLayout
            reads = 0
            out(card, true)
            root.removeView(card)
            root.addView(card)
            ShadowLooper.idleMainLooper(11, TimeUnit.MINUTES)
            assertEquals("$way: back on the page, out of sight", 0, reads)
            out(card, false)
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            assertEquals("$way: in sight", 1, reads)
            root.removeView(card)
            root.addView(card)
            assertEquals("$way: back on the page, in sight", 2, reads)
            // Off the page, or it would go on reading beside the next one.
            root.removeView(card)
        }
        check("culled") { card, away -> card.setCulled(away) }
        check("in a hidden view") { card, away -> card.setViewHidden(away) }
        check("not shown") { card, away -> card.visibility = if (away) View.GONE else View.VISIBLE }
    }

    private companion object {
        /** 2026-11-12 16:08 UTC, the parity harness's instant. */
        const val EPOCH_MS = 1_794_499_680_000L
    }
}
