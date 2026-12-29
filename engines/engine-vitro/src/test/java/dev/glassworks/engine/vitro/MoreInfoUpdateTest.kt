/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.DialogSurface
import dev.glassworks.engine.vitro.cards.moreInfoBreadcrumbWeight
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MarkedLite
import dev.glassworks.engine.vitro.cards.MORE_INFO_WORDS_WAIT_MS
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoWords
import dev.glassworks.engine.vitro.cards.MoreInfoUpdateView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.device.DialogPending
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** More Info of an update: Skip, Clear skipped and Update call HA's services; the notes come once; a failure shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoUpdateTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val services = ArrayList<Pair<String, JSONObject?>>()
    private val ws = ArrayList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
    private val store = EntityStore()
    private val watched = ArrayList<String>()
    private val toasts = ArrayList<String>()
    /** The display data the sheet asked for (VitroSession.loadDisplay), and whether the fake says it's on its way. */
    private val asked = ArrayList<List<String>>()
    private var wordsOnTheirWay = false

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> services += "$d.$s" to data },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callWs = { msg, done -> ws += msg to done },
        watchEntity = { watched += it },
        showToast = { toasts += it.message },
        loadDisplay = { ids -> asked += ids.toList(); wordsOnTheirWay },
        now = { NOW },
    )

    private fun put(state: String, features: Int, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(ID, state, mapOf(
            "supported_features" to features, "friendly_name" to "Firmware", "title" to "Hallway Display",
            "installed_version" to "1.0", "latest_version" to "1.1", "in_progress" to false,
        ) + attrs))
    }

    private fun sheet(state: String, features: Int, vararg attrs: Pair<String, Any?>): MoreInfoSheet {
        put(state, features, *attrs)
        return MoreInfoSheet(ctx()) {}.also { it.show(ID) }
    }

    /** HA's answer for the update domain's words and icons, as the client applies it, and the re-render it sends. */
    private fun wordsArrive() {
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.update.entity_component._.state.on", "Update available")), true, listOf("update"))
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject()), true, listOf("update"))
        store.renotifyAll()
        idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.button(label: String) = all(this).filterIsInstance<HaButton>().single { it.contentDescription == label && it.visibility == View.VISIBLE }
    /** Visible up to the sheet (off a window, `isShown` is always false). */
    private fun View.visible(): Boolean {
        var v: View? = this
        while (v != null) {
            if (v.visibility != View.VISIBLE) return false
            v = v.parent as? View
        }
        return true
    }
    private fun MoreInfoSheet.shown(text: String) = all(this).filterIsInstance<TextView>().any { it.text.toString() == text && it.visible() }
    private fun idle() = ShadowLooper.idleMainLooper()

    @After
    fun forgetWords() = HaDisplay.reset()

    /**
     * An update outside the dashboard's entities opens before Vitro has its domain's words: the sheet waits for them
     * until a bind has drawn them, not merely until they land (their re-render follows), and the device parity run
     * waits with it (DialogPending, #1723: captured on CI with "On").
     */
    @Test
    fun theSheetSaysItsDomainsWordsAreStillOnTheirWayUntilItHasDrawnThem() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        assertEquals("it follows the entity", listOf(ID), watched)
        assertTrue(s.wordsPending)
        assertEquals("told as its words land (#1793)", setOf(ID), store.wordsWaiters.entities())
        assertEquals(1, DialogPending.count(0, s))
        assertEquals("with a spinner too", 2, DialogPending.count(1, s))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.update.entity_component._.state.on", "Update available")), true, listOf("update"))
        assertTrue("its icons are still out", s.wordsPending)
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject()), true, listOf("update"))
        assertTrue("in, but not drawn yet", s.wordsPending)
        store.renotifyAll()
        idle()
        assertTrue(s.shown("Update available"))
        assertFalse(s.wordsPending)
        assertTrue("drawn: waits no more", store.wordsWaiters.entities().isEmpty())
        assertEquals(0, DialogPending.count(0, s))
        assertEquals(0, DialogPending.count(0, null))
    }

    /**
     * #1808 review: a held sheet shows its words as they land, before its wait is over and while its icons are still out:
     * told by the client as the answer lands ([EntityStore.renotifyWordsIn]), not by the re-render once all are in.
     */
    @Test
    fun aHeldSheetShowsItsWordsAsTheyLandWhileItsIconsAreStillOut() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        activity.setContentView(s)
        idle()
        assertFalse(s.shown("On"))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.update.entity_component._.state.on", "Update available")), true, listOf("update"))
        store.renotifyWordsIn()
        idle() // no time passes: well before MORE_INFO_WORDS_WAIT_MS
        assertTrue(s.shown("Update available"))
        assertFalse(s.wordsPending)
    }

    /** Words nothing asked for (no connection, an id with no domain) never come: nothing waits for them. */
    @Test
    fun wordsNotOnTheirWayAreNotWaitedFor() {
        HaDisplay.reset()
        wordsOnTheirWay = false
        val s = sheet("on", INSTALL)
        assertFalse(s.wordsPending)
        assertTrue(store.wordsWaiters.entities().isEmpty())
        assertEquals(0, DialogPending.count(0, s))
    }

    /**
     * #1744: the sheet asks for the entity's words as it opens, in the tap's frame, before its body is built: not once
     * the entity is followed (`watchEntity`, a resubscribe and its snapshot later).
     */
    @Test
    fun theSheetAsksForItsWordsBeforeItsBodyIsBuilt() {
        HaDisplay.reset()
        put("on", INSTALL)
        val s = MoreInfoSheet(ctx()) {}
        var askedByThen: List<List<String>>? = null
        s.afterBuildForTests = { askedByThen = asked.toList() }
        s.show(ID)
        assertEquals(listOf(listOf(ID)), askedByThen)
    }

    /** #1744: HA's dialog never shows the raw state: while the words are on their way, the sheet draws none of it. */
    @Test
    fun theSheetDrawsNoRawStateWhileItsWordsAreOnTheirWay() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        assertEquals(listOf(listOf(ID)), asked.take(1))
        assertFalse("no raw state", s.shown("On"))
        assertFalse("nor the footer under it", all(s).filterIsInstance<HaButton>().any { it.contentDescription == "Update" && it.visible() })
        wordsArrive()
        assertTrue(s.shown("Update available"))
        assertTrue(all(s).filterIsInstance<HaButton>().any { it.contentDescription == "Update" && it.visible() })
    }

    /** #1744: words that never come leave the sheet its text after a short wait, not blank for good. */
    @Test
    fun wordsThatNeverComeLeaveTheSheetItsTextAfterAShortWait() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        ShadowLooper.idleMainLooper(MORE_INFO_WORDS_WAIT_MS - 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse("still waiting", s.shown("On"))
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("the state as Vitro has it", s.shown("On"))
    }

    /** #1749: words in and icons still out: the sheet draws at once, as HA's dialog doesn't wait for an icon. */
    @Test
    fun theSheetDoesntWaitForIcons() {
        HaDisplay.reset()
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.update.entity_component._.state.on", "Update available")), true, listOf("update"))
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        assertTrue(s.shown("Update available"))
        assertFalse(s.wordsPending)
    }

    /** No words on their way (no connection, or nothing to ask): the sheet draws at once, as before. */
    @Test
    fun withNoWordsOnTheirWayTheSheetDrawsAtOnce() {
        HaDisplay.reset()
        wordsOnTheirWay = false
        assertTrue(sheet("on", INSTALL).shown("On"))
    }

    /** The update domain's words and icons, as the client applies them, without their re-render. */
    private fun wordsLand() {
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.update.entity_component._.state.on", "Update available")), true, listOf("update"))
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject()), true, listOf("update"))
    }

    /**
     * #1748 review: words that land while a bind is drawing don't lift the hold after it (it drew the raw state); the
     * bind their re-render brings does.
     */
    @Test
    fun wordsLandingMidBindKeepTheHoldUntilABindDrawsThem() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val shown = ArrayList<Int>()
        val words = MoreInfoWords(ctx()) { shown += it }
        words.open(ID)
        words.beforeBind()
        wordsLand() // on the socket's thread, as the bind runs
        words.afterBind()
        assertEquals("still held", View.INVISIBLE, shown.last())
        assertTrue(words.pending)
        words.beforeBind()
        words.afterBind()
        assertEquals(View.VISIBLE, shown.last())
        assertFalse(words.pending)
    }

    /** #1748 review: once its wait is over, the sheet shows what it has and nothing counts as on its way. */
    @Test
    fun theWaitOverEndsWaitingForTheWordsToo() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        ShadowLooper.idleMainLooper(MORE_INFO_WORDS_WAIT_MS + 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(s.shown("On"))
        assertFalse("the device run doesn't wait for words that didn't come", s.wordsPending)
        assertTrue(store.wordsWaiters.entities().isEmpty())
    }

    /**
     * #1748 review: a sheet detached while it holds (released: no bind comes after) shows its body, waits no more, and
     * leaves no timer behind.
     */
    @Test
    fun aSheetDetachedWhileItHoldsShowsItsBodyAndLeavesNoTimer() {
        HaDisplay.reset()
        wordsOnTheirWay = true
        val s = sheet("on", INSTALL)
        activity.setContentView(s)
        idle()
        assertFalse(s.shown("On"))
        (s.parent as ViewGroup).removeView(s)
        assertTrue("shown on release", s.shown("On"))
        assertFalse(s.wordsPending)
        assertTrue(store.wordsWaiters.entities().isEmpty())
        val shown = ArrayList<Int>()
        val words = MoreInfoWords(ctx()) { shown += it }
        words.open(ID)
        words.release()
        val calls = shown.size
        ShadowLooper.idleMainLooper(MORE_INFO_WORDS_WAIT_MS * 2, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("no timer after release", calls, shown.size)
    }

    @Test
    fun skipAndUpdateCallTheirServicesWithTheVersionWhenItInstallsOne() {
        val s = sheet("on", INSTALL or SPECIFIC_VERSION)
        s.button("Skip").performClick()
        assertEquals("update.skip", services.single().first)
        s.button("Update").performClick()
        val call = ws.single { it.first.optString("type") == "call_service" }.first
        assertEquals("install", call.getString("service"))
        assertEquals(ID, call.getJSONObject("service_data").getString("entity_id"))
        assertEquals("1.1", call.getJSONObject("service_data").getString("version"))
        assertFalse("no backup option here", call.getJSONObject("service_data").has("backup"))
    }

    @Test
    fun aSkippedVersionOffersClearSkippedAndStillInstalls() {
        val s = sheet("off", INSTALL, "skipped_version" to "1.1")
        assertTrue("the row shows the skipped version", s.shown("1.1"))
        s.button("Clear skipped").performClick()
        assertEquals("update.clear_skipped", services.single().first)
        assertTrue(s.button("Update").isEnabled)
    }

    @Test fun emptyVersionsDoNotCountAsSkipped() {
        val s = sheet("off", INSTALL or SPECIFIC_VERSION, "latest_version" to "", "skipped_version" to "")
        assertFalse(s.button("Update").isEnabled)
        assertFalse(s.button("Skip").isEnabled)
    }

    @Test fun anEmptyVersionIsOmittedFromTheInstallCall() {
        sheet("on", INSTALL or SPECIFIC_VERSION, "latest_version" to "").button("Update").performClick()
        val call = ws.single { it.first.optString("type") == "call_service" }.first
        assertEquals("update", call.getString("domain"))
        assertEquals("install", call.getString("service"))
        val data = call.getJSONObject("service_data")
        assertEquals(setOf("entity_id"), data.keys().asSequence().toSet())
        assertEquals(ID, data.getString("entity_id"))
    }

    @Test
    fun upToDateNothingToSkipOrInstall() {
        val s = sheet("off", INSTALL)
        assertFalse(s.button("Skip").isEnabled)
        assertFalse(s.button("Update").isEnabled)
    }

    @Test
    fun installingShowsItsProgressAndHoldsTheButtons() {
        val s = sheet("on", INSTALL or PROGRESS, "in_progress" to true, "update_percentage" to 40)
        assertTrue(s.shown("Installing (40%)"))
        assertFalse(s.button("Skip").isEnabled)
        assertFalse("loading", s.button("Update").isEnabled)
    }

    @Test fun theInstallerTranslatesTheIntegrationsExceptionAndFillsItsPlaceholders() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "fr"), notify = false)
            val s = sheet("on", INSTALL)
            s.button("Update").performClick()
            val install = ws.single { it.first.optString("type") == "call_service" }
            install.second(false, null, JSONObject().put("message", "Device offline")
                .put("translation_domain", "lamp").put("translation_key", "offline")
                .put("translation_placeholders", JSONObject().put("name", "Salon")))
            idle()
            val (request, reply) = ws.single { it.first.optString("type") == "frontend/get_translations" }
            assertEquals("exceptions", request.getString("category"))
            assertEquals("fr", request.getString("language"))
            assertEquals("lamp", request.getJSONArray("integration").getString(0))
            reply(true, JSONObject().put("resources", JSONObject()
                .put("component.lamp.exceptions.offline.message", "{name} est hors ligne")), null)
            idle()
            assertTrue(all(s).filterIsInstance<TextView>().any { it.visible() && "Salon est hors ligne" in it.text })
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test fun aMissingTranslationAfterClosingFallsBackToTheInstallMessageInAToast() {
        val s = sheet("on", INSTALL)
        s.button("Update").performClick()
        ws.single { it.first.optString("type") == "call_service" }.second(false, null,
            JSONObject().put("message", "Device offline").put("translation_domain", "lamp").put("translation_key", "offline"))
        idle()
        s.dismiss()
        ws.single { it.first.optString("type") == "frontend/get_translations" }.second(false, null, null)
        idle()
        assertTrue("Device offline" in toasts.single())
    }

    @Test
    fun aFailedInstallSaysWhy() {
        val s = sheet("on", INSTALL)
        s.button("Update").performClick()
        ws.single { it.first.optString("type") == "call_service" }.second(false, null, JSONObject().put("code", "home_assistant_error").put("message", "Device offline"))
        idle()
        assertTrue(all(s).filterIsInstance<TextView>().any { it.visible() && "Device offline" in it.text })
    }

    @Test
    fun anInstallFailureWithOnlyACodeShowsThatCode() {
        val s = sheet("on", INSTALL)
        s.button("Update").performClick()
        ws.single { it.first.optString("type") == "call_service" }.second(false, null, JSONObject().put("code", "service_not_found"))
        idle()
        assertTrue(all(s).filterIsInstance<TextView>().any { it.visible() && "service_not_found" in it.text })
    }

    @Test
    fun theReleaseNotesAreAskedForOnceAndDrawn() {
        val s = sheet("on", INSTALL or RELEASE_NOTES)
        val asked = ws.filter { it.first.optString("type") == "update/release_notes" }
        assertEquals(1, asked.size)
        assertEquals(ID, asked.single().first.getString("entity_id"))
        asked.single().second(true, "Faster start\nand less flicker.", null)
        idle()
        // HA's ha-markdown here has no `breaks`: one paragraph, one line.
        assertTrue(all(s).filterIsInstance<TextView>().any { it.visible() && it.text.toString().startsWith("Faster start and less flicker.") })
        store.putLocal(store[ID]!!.copy(lastChanged = 5.0))
        idle()
        assertEquals("not asked again on a state change", 1, ws.count { it.first.optString("type") == "update/release_notes" })
    }

    @Test
    fun theStateTextIsHasComputeUpdateStateDisplay() {
        fun st(state: String, vararg a: Pair<String, Any?>) = EntityState(ID, state, mapOf<String, Any?>("latest_version" to "1.1") + a)
        assertEquals("Installing (40%)", MoreInfoUpdateView.updateStateText(st("on", "in_progress" to true, "supported_features" to PROGRESS, "update_percentage" to 40)))
        assertEquals("Installing", MoreInfoUpdateView.updateStateText(st("on", "in_progress" to true)))
        assertEquals("1.1", MoreInfoUpdateView.updateStateText(st("off", "skipped_version" to "1.1")))
        assertEquals(null, MoreInfoUpdateView.releaseUrl(st("on", "release_url" to "javascript:alert(1)")))
        assertEquals("https://example.com/r", MoreInfoUpdateView.releaseUrl(st("on", "release_url" to "https://example.com/r")))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theVersionRowsAreGeckosNormalLinesAndTheAgeIsCapitalized() {
        val s = sheet("on", INSTALL)
        // state-info's `ha-relative-time capitalize`: "Yesterday", as HA's dialog reads it. selectUnit counts days on the
        // calendar, so 24 hours before the sheet's fixed clock: the day before in any zone. (30 hours before the wall
        // clock was "2 days ago" whenever the test ran before 06:00 local, as CI did at 03:51 UTC.)
        store.putLocal(store[ID]!!.copy(lastChanged = (NOW - 24 * 3_600_000L) / 1000.0))
        idle()
        assertTrue(s.shown("Yesterday"))
        assertFalse(s.shown("yesterday"))
        // The h3, the version rows and the link sit on `line-height: normal` lines, GeckoView's for the font: taller
        // than the text's own line (Roboto 14 px at 1.5x: 28 px, not 24), the text centered in each.
        val rows = all(s).filterIsInstance<TextView>().filter { it.text.toString() in setOf("Installed version", "1.0", "Latest version", "1.1", "Hallway Display") && it.visible() }
        assertEquals(5, rows.size)
        for (tv in rows) {
            val fm = tv.paint.fontMetrics
            val normal = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)[0].toInt()
            assertEquals(tv.text.toString(), normal, tv.minHeight)
            assertEquals(tv.text.toString(), Gravity.CENTER_VERTICAL, tv.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        }
    }

    @Test
    fun theSheetFollowsItsEntityForItsStateAndItsDomainsWords() {
        // HA's frontend holds every state and every domain's state words; Vitro follows the dashboard's entities, so
        // the sheet follows the one it shows (an update only a markdown card names: "Update available", not "On").
        sheet("on", INSTALL)
        assertEquals(listOf(ID), watched)
    }

    @Test
    fun aDisabledButtonIsHalfOpaqueAsWebawesomesHost() {
        // Installing: Skip is disabled, Update shows its spinner (not disabled). webawesome's `:host([disabled])`
        // draws a disabled ha-button at half opacity, over its disabled colors.
        val s = sheet("on", INSTALL, "in_progress" to true)
        assertEquals(0.5f, s.button("Skip").alpha)
        assertEquals(1f, s.button("Update").alpha)
    }

    @Test
    fun theSpinnerAndTheLoadingHighlightAreHasAtRest() {
        // webawesome's spinner at rest: the dash 0.597 of the circle from 0.04 past 3 o'clock.
        assertEquals(14.4f, dev.glassworks.engine.vitro.cards.HaSpinner.REST_START_DEG, 0.01f)
        assertEquals(214.92f, dev.glassworks.engine.vitro.cards.HaSpinner.REST_SWEEP_DEG, 0.01f)
        // The progress bar's highlight, `oklch(from #37c8fd 85% c h)`: a lighter cyan of the same hue.
        val hl = dev.glassworks.engine.vitro.theme.HaPalette.withOklchLightness(0x37C8FD, 0.85)
        assertEquals(0xFF, hl ushr 24)
        assertTrue("lighter than the indicator", android.graphics.Color.blue(hl) >= 0xFD && android.graphics.Color.green(hl) > 0xC8)
    }

    @Test
    fun theBreadcrumbIsAnAdminsButtonAtFourHundredAndAnyoneElsesParagraphAtFiveHundred() {
        assertEquals(400, moreInfoBreadcrumbWeight(JSONObject().put("is_admin", true)))
        assertEquals(500, moreInfoBreadcrumbWeight(JSONObject().put("is_admin", false)))
        assertEquals(500, moreInfoBreadcrumbWeight(JSONObject()))
        assertEquals(500, moreInfoBreadcrumbWeight(null))
    }

    @Test
    fun theBreadcrumbsWeightFollowsTheUserWhoseRecordArrivesAfterTheSheetOpens() =
        checkAdminArrival(Gravity.LEFT)

    @Test
    fun hebrewBreadcrumbBecomesARightAlignedButtonWhenTheAdminRecordArrives() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            checkAdminArrival(Gravity.RIGHT)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    private fun checkAdminArrival(edge: Int) {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject()
            .put("ei", ID).put("di", "display").put("en", "Firmware").put("np", "device"))))
        HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "display").put("name", "Hallway Display")))
        // The engine's haUser is an empty record until `auth/current_user` answers, then an admin's: the sheet opened
        // before that set 500, and the entity's state doesn't change, so only the user's arrival can set 400.
        var user = JSONObject()
        val watchers = ArrayList<() -> Unit>()
        store.putLocal(EntityState(ID, "on", mapOf("friendly_name" to "Firmware", "installed_version" to "1.0", "latest_version" to "1.1")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { user },
            watchToken = { onChange -> watchers += onChange; ({ watchers -= onChange }) },
            now = { NOW },
        )
        val sheet = MoreInfoSheet(ctx) {}.also { it.show(ID) }
        val weight = MoreInfoSheet::class.java.getDeclaredField("breadcrumbWeight").apply { isAccessible = true }
        idle()
        val crumb = all(sheet.headerChromeView).filterIsInstance<TextView>().single { it.text.toString() == "Hallway Display" }
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, crumb.layoutParams.width)
        assertEquals(500, weight.getInt(sheet))
        assertEquals("the sheet follows the user", 1, watchers.size)
        user = JSONObject().put("is_admin", true)
        watchers.toList().forEach { it() }
        idle()
        assertEquals(400, weight.getInt(sheet))
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, crumb.layoutParams.width)
        assertEquals(edge, (crumb.layoutParams as FrameLayout.LayoutParams).gravity)
        if (edge == Gravity.RIGHT) {
            // The same admin button must move back to the left even though its width stays unchanged.
            HaLocale.set(HaLocale.current.copy(language = "en"), notify = false)
            watchers.single().invoke()
            idle()
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, crumb.layoutParams.width)
            assertEquals(Gravity.LEFT, (crumb.layoutParams as FrameLayout.LayoutParams).gravity)
        }
        sheet.dismiss()
        assertTrue("a closed sheet stops following it", watchers.isEmpty())
    }

    @Test
    @Config(qualifiers = "w1440dp-h720dp")
    fun aDialogClipsItsStickyFooterToItsRoundCorners() {
        val s = sheet("on", INSTALL)
        // The dialog (a wide window): its outline is a round rect, which Android clips children to, so the footer's
        // square fill doesn't cover the bottom corners. A path outline (corner radii as an array) clips nothing.
        val panel = all(s).filterIsInstance<DialogSurface>().single()
        assertTrue(panel.clipToOutline)
        val outline = android.graphics.Outline()
        panel.background.setBounds(0, 0, 600, 400)
        panel.background.getOutline(outline)
        assertTrue(outline.canClip())
    }

    @Test
    fun markdownWithoutBreaksJoinsLinesAndKeepsHardBreaks() {
        assertEquals("<p>one\ntwo</p>\n", MarkedLite.toHtml("one\ntwo", breaks = false))
        assertEquals("<p>one<br>two</p>\n", MarkedLite.toHtml("one  \ntwo", breaks = false))
        assertEquals("<p>one<br>two</p>\n", MarkedLite.toHtml("one\ntwo"))
    }

    private companion object {
        const val ID = "update.hallway_display_firmware"
        /** The sheet's clock: 2026-11-12 12:00 UTC, away from any daylight saving change. */
        const val NOW = 1_794_484_800_000L
        const val INSTALL = 1
        const val SPECIFIC_VERSION = 2
        const val PROGRESS = 4
        const val RELEASE_NOTES = 16
    }
}
