/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CalendarEvent
import dev.glassworks.engine.vitro.cards.CalendarEventDialog
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraStreamInfo
import dev.glassworks.engine.vitro.cards.DatePickerDialog
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemEditDialog
import dev.glassworks.engine.vitro.cards.dialogSurface
import dev.glassworks.engine.vitro.cards.UpdateBackupDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * A dialog has the page's theme, whatever the view or the card that opened it has: Home Assistant hangs its dialogs on
 * `home-assistant` itself (`make-dialog-manager.ts`), outside both. More Info has had it since #885.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class DialogThemeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private lateinit var vv: VitroView
    private var toggled = 0

    private val catalog = ThemeCatalog.parse(JSONObject("""{"default_theme": "default", "themes": {
        "Page": {"card-background-color": "#112233", "primary-text-color": "#ddeeff", "ha-dialog-border-radius": "6px"},
        "View": {"card-background-color": "#445566", "primary-text-color": "#ffcc00", "ha-dialog-border-radius": "30px"},
        "Card": {"card-background-color": "#778899", "primary-text-color": "#00ffcc", "ha-dialog-border-radius": "1px"},
        "Night": {"modes": {"dark": {"card-background-color": "#010203"}}},
        "Both": {"modes": {"light": {"card-background-color": "#fafbfc"}, "dark": {"card-background-color": "#0a0b0c"}}}}}"""))

    private fun resolved(name: String?, dark: Boolean = true): ResolvedTheme = ThemeResolver.resolve(catalog, dark, name)
    private fun idle(ms: Long = 600) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Before fun entities() {
        HaConfirmDialog.forget()
        store.putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        store.putLocal(EntityState("calendar.home", "off", mapOf("friendly_name" to "Home")))
        store.putLocal(EntityState("todo.home", "1", mapOf("supported_features" to 127)))
    }

    @After fun forget() {
        ShadowDialog.getShownDialogs().forEach { runCatching { it.dismiss() } }
        HaConfirmDialog.forget()
    }

    /** A page in [theme] with a view in [view], whose card asks first ([card]: more of its config). A button, as a tile takes no theme. */
    private fun open(theme: String?, dark: Boolean? = true, view: String? = "View", card: String = "") {
        vv = VitroView(activity, store, 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0; useTestSession(callService = { _, _, _, _ -> toggled++ }) }
        vv.setThemes(catalog)
        vv.setUserTheme(theme, dark)
        val viewTheme = view?.let { """"theme": "$it",""" }.orEmpty()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", $viewTheme "cards": [
            {"type": "button", "entity": "light.lamp", $card "tap_action": {"action": "toggle", "confirmation": {"text": "Sure?"}}}]}]}""")), null)
        activity.setContentView(vv)
        idle()
    }

    private fun tap() { all(vv).filterIsInstance<ButtonCardView>().single().performClick(); idle() }

    /** [root]'s dialog is drawn in [theme]: its surface, its corners and its title. */
    private fun assertDrawn(what: String, theme: ResolvedTheme, root: View, corners: Float) {
        val seen = all(root)
        val surface = seen.mapNotNull { it.background as? GradientDrawable }.filter { it.color?.defaultColor == dialogSurface(theme) }
        assertTrue("$what: its surface", surface.isNotEmpty())
        assertEquals("$what: its corners", corners, surface.first().let { it.cornerRadii?.first() ?: it.cornerRadius })
        assertTrue("$what: its text", seen.filterIsInstance<TextView>().any { it.currentTextColor == theme.primaryTextColor })
    }

    private fun latest(): View = ShadowDialog.getLatestDialog().window!!.decorView

    @Test fun everyDialogHasThePagesTheme() {
        open("Page")
        val ctx = vv.cardContext(resolved("View"), viewIndex = 0)!!
        val event = CalendarEvent("Dinner", 1_795_543_680_000, 1_795_547_280_000, false, calendarId = "calendar.home")
        val dialogs = mapOf<String, () -> Unit>(
            "a question" to ::tap,
            "a code" to { HaCodeDialog.ask(ctx, "text", "Disarm") {} },
            "a backup question" to { UpdateBackupDialog.ask(ctx) {} },
            "an event" to { CalendarEventDialog(ctx, event, 0xFF0000FF.toInt()).show() },
            "a date" to { DatePickerDialog(ctx, LocalDate.of(2026, 12, 24), {}).show() },
            "a to-do" to { TodoItemEditDialog(ctx, "todo.home", TodoItem("a", "Milk", false), 127, {}, {}).show() },
            "an activity" to { LogbookDetailDialog(ctx, LogbookEntry("light.lamp", "Lamp", null, "on", 1_795_543_680.0), HaLogbook.Users.NONE).show() },
            "a stream" to { CameraStreamInfo(ctx, CameraStatus(), null).show() },
        )
        for ((what, show) in dialogs) {
            val before = ShadowDialog.getLatestDialog()
            show(); idle()
            assertNotEquals("$what opened", before, ShadowDialog.getLatestDialog())
            assertDrawn(what, resolved("Page"), latest(), corners = 6f)
            ShadowDialog.getLatestDialog().dismiss(); idle()
            HaConfirmDialog.forget()
        }
    }

    @Test fun moreInfoHasItToo() {
        open("Page")
        vv.openMoreInfo("light.lamp"); idle()
        assertDrawn("More Info", resolved("Page"), vv.openSheet!!, corners = 6f)
    }

    @Test fun aCardsThemeAndItsCardModStayOut() {
        open("Page", card = """"theme": "Card", "card_mod": {"style": "ha-card { --card-background-color: #ff0000; --primary-text-color: #00ff00; --ha-dialog-border-radius: 40px; }"},""")
        tap()
        assertDrawn("a question", resolved("Page"), HaConfirmDialog.lastView!!, corners = 6f)
    }

    @Test fun onAPageWithoutAThemeItIsHomeAssistantsOwn() {
        open(null, dark = false)
        tap()
        assertDrawn("a question", resolved(null, dark = false), HaConfirmDialog.lastView!!, corners = 24f)
    }

    @Test fun aDarkViewOnALightPageOpensALightDialogAndTheOtherWayRound() {
        open("Both", dark = false, view = "Night")
        tap()
        assertDrawn("light", resolved("Both", dark = false), HaConfirmDialog.lastView!!, corners = 24f)
        assertEquals(0xFFFAFBFC.toInt(), dialogSurface(resolved("Both", dark = false)))
        HaConfirmDialog.lastShown!!.dismiss(); HaConfirmDialog.forget()
        open("Both", dark = true, view = null, card = """"theme": "Page",""")
        tap()
        assertDrawn("dark", resolved("Both", dark = true), HaConfirmDialog.lastView!!, corners = 24f)
    }

    /** One that's open stays, in the colors it opened with, as More Info does, and still answers; the next has the new ones. */
    @Test fun theNextDialogFollowsASwitchBetweenDarkAndLight() {
        open("Both", dark = false)
        tap()
        val open = HaConfirmDialog.lastShown!!; val view = HaConfirmDialog.lastView!!
        vv.setUserTheme("Both", true); idle()
        assertSame("still there", open, HaConfirmDialog.lastShown)
        assertTrue(open.isShowing)
        view.confirmButton.performClick(); idle()
        assertEquals("its OK still acts", 1, toggled)
        tap()
        assertDrawn("the next", resolved("Both", dark = true), HaConfirmDialog.lastView!!, corners = 24f)
    }

    /** Home Assistant has no view beside the page: its dialogs keep that view's theme, over the photos or in a notification. */
    @Test fun aViewBesideThePageKeepsItsOwn() {
        open("Page")
        val ctx = vv.cardContext(resolved("View"), viewIndex = -1)!!
        val beside = VitroCardContext(ctx.session, ctx.scope.copy(beside = CardScope.Beside(ViewBlock.Ink(true, -1, -1, 0), {})))
        assertSame(beside, beside.forDialog())
        assertEquals("Page", ctx.forDialog().theme.name)
    }

    /** These open a window for what Home Assistant's page has inside the card. */
    private val others = mapOf(
        "cards/DateRangePicker.kt" to "HA's is in the card",
    )

    @Test fun everyDialogAsksForThePagesTheme() {
        val main = File(RepoFiles.root, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards")
        val opens = Regex("""\bDialog\((ctx\.context|context|host\.\w+)""")
        val without = main.walkTopDown().filter { it.extension == "kt" && it.name != "MoreInfoSheet.kt" }
            .filter { f -> f.readText().let { opens.containsMatchIn(it) && ".forDialog()" !in it } }
            .map { "cards/" + it.relativeTo(main).invariantSeparatorsPath }.toSortedSet()
        assertEquals("a dialog has the page's theme: ctx.forDialog()", others.keys.toSortedSet().toList(), without.toList())
    }
}
