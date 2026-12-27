/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.DialogCorners
import dev.glassworks.engine.vitro.cards.DialogSurface
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.dialogSurface
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Dialogs, sheets and popovers have the theme's corners, each by the rule of the element Home Assistant builds it with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class DialogCornersTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun close() = HaConfirmDialog.forget()

    private fun theme(vars: Map<String, String> = emptyMap()): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T")

    private fun theme(name: String, value: String) = theme(mapOf(name to value))

    /** Dialog, sheet, the date range's sheet, its popover, and Add target's popover. */
    private fun all(vararg vars: Pair<String, String>): List<Float> {
        val t = theme(vars.toMap())
        return listOf(DialogCorners.dialog(t), DialogCorners.sheet(t), DialogCorners.plainSheet(t), DialogCorners.popover(t), DialogCorners.menu(t))
    }

    @Test
    fun withoutAThemeTheyAreHomeAssistantsOwn() = assertEquals(listOf(24f, 20f, 20f, 24f, 8f), all())

    @Test
    fun aThemesDialogCornersReachWhatHomeAssistantGivesThemTo() {
        assertEquals("not More Info's sheet, and not a bare popover", listOf(6f, 20f, 6f, 24f, 8f), all("ha-dialog-border-radius" to "6px"))
        assertEquals("square", listOf(0f, 20f, 0f, 24f, 8f), all("ha-dialog-border-radius" to "0"))
        assertEquals("a rem is 14 px on Home Assistant's page", listOf(7f, 20f, 7f, 24f, 8f), all("ha-dialog-border-radius" to "0.5rem"))
        assertEquals("one of Home Assistant's own names", listOf(0f, 20f, 0f, 24f, 8f), all("ha-dialog-border-radius" to "var(--ha-border-radius-square)"))
        assertEquals("a name nobody sets: as if it said nothing", listOf(24f, 20f, 20f, 24f, 8f), all("ha-dialog-border-radius" to "var(--nobody)"))
        assertEquals("through another variable", listOf(14f, 20f, 14f, 24f, 8f), all("ha-dialog-border-radius" to "var(--mine)", "mine" to "14px"))
    }

    @Test
    fun aThemesSizesReachWhatFallsBackToThem() {
        assertEquals(listOf(4f, 20f, 20f, 4f, 8f), all("ha-border-radius-3xl" to "4px"))
        assertEquals(listOf(24f, 3f, 3f, 24f, 8f), all("ha-border-radius-2xl" to "3px"))
        assertEquals(listOf(24f, 20f, 20f, 24f, 2f), all("ha-border-radius-md" to "2px"))
        assertEquals("the sheet's own first", listOf(6f, 20f, 9f, 24f, 8f), all("ha-dialog-border-radius" to "6px", "ha-bottom-sheet-border-radius" to "9px"))
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    /** The corners the dialog in [root] is drawn with: the one background in a dialog's color, clockwise from the top left. */
    private fun drawn(root: View, t: ResolvedTheme): List<Float> {
        val b = views(root).mapNotNull { it.background as? GradientDrawable }.first { it.color?.defaultColor == dialogSurface(t, wide = true) }
        return b.cornerRadii?.toList()?.filterIndexed { i, _ -> i % 2 == 0 } ?: List(4) { b.cornerRadius }
    }

    private fun moreInfo(t: ResolvedTheme): List<Float> {
        val ctx = testContext(activity, theme = t)
        ctx.store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        val sheet = MoreInfoSheet(ctx) {}
        assertEquals("one surface", 1, views(sheet).filterIsInstance<DialogSurface>().size)
        return drawn(sheet, t)
    }

    @Test
    fun moreInfoAsADialogHasThem() {
        assertEquals(List(4) { 24f }, moreInfo(theme()))
        assertEquals(List(4) { 6f }, moreInfo(theme("ha-dialog-border-radius", "6px")))
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-mdpi")
    fun moreInfoAsASheetHasTheSheets() {
        assertEquals("the dialog's variable isn't a sheet's", listOf(20f, 20f, 0f, 0f), moreInfo(theme("ha-dialog-border-radius", "6px")))
        assertEquals(listOf(4f, 4f, 0f, 0f), moreInfo(theme("ha-border-radius-2xl", "4px")))
    }

    @Test
    fun aQuestionHasThem() {
        val t = theme("ha-dialog-border-radius", "6px")
        HaConfirmDialog.ask(testContext(activity, theme = t), HaConfirmDialog.Words("Sure?", "", "OK", "Cancel"), {})
        ShadowLooper.idleMainLooper()
        assertEquals(List(4) { 6f }, drawn(HaConfirmDialog.lastView!!, t))
    }

    /** A new dialog asks [DialogCorners] too: these are the files with a dialog's shadow or surface that have no corners of one. */
    private val others = mapOf(
        "cards/MoreInfoControls.kt" to "defines both",
        "cards/MoreInfoCover.kt" to "a color mixed with the surface",
        "cards/MoreInfoUpdate.kt" to "a footer inside the dialog",
        "cards/MoreInfoVacuumAreas.kt" to "a footer inside the dialog",
        "panels/ChartZoomBar.kt" to "an ha-card",
        "panels/HistoryZoom.kt" to "a round button",
        "ui/HaToast.kt" to "an ha-toast",
        "ui/HeaderMenu.kt" to "an ha-dropdown, --ha-border-radius-md",
    )

    @Test
    fun everyDialogAsksOnePlace() {
        val main = File(RepoFiles.root, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro")
        val without = main.walkTopDown().filter { it.extension == "kt" }.filter { f ->
            f.readText().let { ("DialogShadow(" in it || "dialogSurface(" in it) && "DialogCorners." !in it }
        }.map { it.relativeTo(main).invariantSeparatorsPath }.toSortedSet()
        assertEquals("a dialog's corners are the theme's: ask DialogCorners", others.keys.toSortedSet().toList(), without.toList())
    }
}
