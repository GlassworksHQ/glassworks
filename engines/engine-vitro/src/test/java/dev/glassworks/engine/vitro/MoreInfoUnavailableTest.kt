/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoUnavailable
import dev.glassworks.engine.vitro.data.RegistryConnection
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h720dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoUnavailableTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var id = "sensor.cabin"
    private var version = "2027.1.0b1"
    private val requests = mutableListOf<JSONObject>()
    private val replies = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private val restored = EntityState(id, "unavailable", mapOf("restored" to true, "friendly_name" to "Cabin"), lastChanged = 8640000.0)
    private val prefix = "ui.dialogs.more_info_control.unavailable."
    private var titleRequest: JSONObject? = null
    private var titleReply: ((Boolean, Any?, JSONObject?) -> Unit)? = null

    private var verified = false
    private var settings = false
    private var connected = true
    private var tokenChanged: () -> Unit = {}
    private val pages = mutableListOf<String>()
    private val connection = object : RegistryConnection {
        override val verifiedAdmin get() = verified
        override fun update(message: JSONObject, done: (ServiceCallOutcome, JSONObject?) -> Unit) {
            requests += message
            replies += { ok, response, error ->
                val outcome = when {
                    ok -> ServiceCallOutcome.ACCEPTED
                    error?.optString("code") == "send_failed" -> ServiceCallOutcome.UNKNOWN
                    else -> ServiceCallOutcome.REFUSED
                }
                done(outcome, response as? JSONObject)
            }
        }
    }

    @Before fun words() {
        // The first capture can otherwise show the startup placeholder while the catalog loads.
        MdiIcons.init(activity)
        assertTrue(MdiIcons.catalogSize() > 0)
        // Only the connected January frontend carries these keys. Keep the pinned December test dictionary intact.
        HaText.install("en", mapOf(
            "enable_entity" to "Enable entity",
            "open_device" to "Open device",
            "open_integration" to "Open integration",
            "not_found_title" to "Entity not found",
            "not_found" to "Home Assistant doesn't know this entity. It might have been deleted, or its entity ID might have changed.",
            "disabled_title" to "Entity is disabled",
            "disabled_by.user" to "Home Assistant doesn't track or control this entity while it's disabled. Enable it to use it again.",
            "disabled_by.integration" to "The {integration} integration disables this entity by default. Enable it to use it.",
            "disabled_by.device" to "The device of this entity is disabled. Enable the device to use this entity again.",
            "disabled_by.config_entry" to "The {integration} integration entry of this entity is disabled. Enable the entry to use this entity again.",
            "not_provided_title" to "Entity isn't available",
            "not_provided" to "The {integration} integration isn't providing this entity right now. If you just enabled it, it shows up once the integration has reloaded.",
            "integration_state.no_longer_provided" to "The {integration} integration isn't providing this entity. If you just enabled it, it shows up once the integration has reloaded. If you don't use it anymore, you can delete it in the settings.",
            "integration_state.setup_retry" to "The {integration} integration can't connect right now and keeps trying.",
            "integration_state.setup_error" to "The {integration} integration couldn't be set up.",
            "integration_state.setup_in_progress" to "The {integration} integration is still starting.",
            "integration_state.not_loaded" to "The {integration} integration isn't loaded.",
            "details.reason" to "Reason",
            "details.unavailable_since" to "Unavailable since",
            "details.last_known_state" to "Last known state",
        ).mapKeys { prefix + it.key } + mapOf(
            "ui.dialogs.entity_registry.editor.enabled_delay_confirm" to "The enabled entities will be added to Home Assistant in {delay} seconds",
            "ui.dialogs.entity_registry.editor.enabled_restart_confirm" to "Restart Home Assistant to finish enabling the entities",
        ))
    }

    @After fun reset() {
        HaText.reset()
        HaDisplay.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(sheet: MoreInfoSheet) = all(sheet).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun open(): MoreInfoSheet {
        val session = testSession(store, haConfig = { JSONObject().put("version", version) },
            connection = { connection.takeIf { connected } }, haConnected = { connected },
            navigate = { pages += it }, watchToken = { onChange -> tokenChanged = onChange; { } },
            now = { 8640060000L }, callWs = { message, reply ->
                if (message.optString("type") == "frontend/get_translations") {
                    titleRequest = message
                    titleReply = reply
                }
                if (message.optString("type") in listOf(GET, HISTORY, UPDATE, CONFIG)) {
                    requests += message
                    replies += reply
                }
            })
        return MoreInfoSheet(testContext(activity, store, session = session)) {}.also {
            activity.setContentView(it)
            showWindow(activity.window.decorView)
            it.actions.sidebarInView = settings
            it.inFrontend = { _, _, _ -> }
            it.show(id)
            idle()
        }
    }

    private fun entry(by: String?) = JSONObject().put("entity_id", id).put("disabled_by", by ?: JSONObject.NULL).put("platform", "Demo")
    private fun answer(type: String, result: Any? = null, failure: String? = null) {
        val i = requests.indexOfFirst { it.getString("type") == type }
        assertTrue("expected $type", i >= 0)
        requests.removeAt(i)
        replies.removeAt(i)(failure == null, result, failure?.let { JSONObject().put("code", it) })
        idle()
    }

    @Test fun waitForAConfirmedAbsenceAndIgnoreLateAnswersWhenTheStateReturns() {
        store.resetSnapshot()
        val sheet = open()
        assertTrue(requests.isEmpty())
        store.markSnapshot(setOf(id))
        idle()
        assertEquals(setOf("entity_id", "type"), requests.single().keys().asSequence().toSet())
        assertEquals(id, requests.single().getString("entity_id"))
        assertFalse("Entity not found" in texts(sheet))
        store.putLocal(restored.copy(state = "on", attributes = emptyMap()))
        idle()
        answer(GET, entry("user"))
        assertFalse("Entity is disabled" in texts(sheet))
    }

    @Test fun noExplanationUntilTheFirstRegistryAnswerAndNoFlickerOnReconnect() {
        store.markSnapshot(setOf(id))
        verified = true
        settings = true
        val sheet = open()
        assertFalse("Unavailable" in texts(sheet))
        answer(GET, entry("user"))
        val stale = requireNotNull(button(sheet))
        sheet.reconnected()
        assertTrue("Entity is disabled" in texts(sheet))
        assertTrue(button(sheet) == null)
        stale.performClick()
        assertEquals(GET, requests.single().getString("type"))
        answer(GET, failure = "unauthorized")
        assertTrue("This entity is unavailable." in texts(sheet))
        assertFalse("Entity is disabled" in texts(sheet))
    }

    @Test fun missingAndRestoredCamerasHaveNoHistoryButton() {
        id = "camera.cabin"
        store.markSnapshot(setOf(id))
        val sheet = open()
        assertFalse(sheet.historyTabButton.isShown)
        store.putLocal(restored.copy(entityId = id))
        idle()
        assertFalse(sheet.historyTabButton.isShown)
    }

    @Test fun disabledTitleUsesItsRegistryNameDeviceAndAreaOnlyWhileMissing() {
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "office").put("name", "Study")))
        HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "desk").put("area_id", "office").put("name", "Desk")))
        store.markSnapshot(setOf(id))
        for (renamed in listOf(false, true)) {
            val sheet = open()
            val registry = entry("user").put("original_name", "Power").put("device_id", "desk").put("next_name_part", "device")
            if (renamed) registry.put("name", "Lamp")
            answer(GET, registry)
            val words = texts(sheet)
            assertTrue((if (renamed) "Lamp" else "Power") in words)
            assertTrue(words.any { "Study" in it && "Desk" in it })
            assertFalse(id in words)
            if (renamed) sheet.moreInfoPicture("disabled-title")
            sheet.dismiss()
        }
    }

    private fun config(state: String, owner: String = "hub") = JSONObject().put("config_entry",
        JSONObject().put("entry_id", owner).put("state", state).put("reason", "Hub offline").put("title", "Private title"))

    @Test fun restoredEntityUsesOnlyItsOwnConfigEntryAndShowsTheReasonForErrors() {
        verified = true
        store.putLocal(restored)
        for ((state, key) in listOf("setup_retry" to "setup_retry", "setup_error" to "setup_error",
            "migration_error" to "setup_error", "setup_in_progress" to "setup_in_progress", "not_loaded" to "not_loaded",
            "failed_unload" to "not_loaded", "unload_in_progress" to "not_loaded", "loaded" to "no_longer_provided")) {
            val sheet = open()
            answer(GET, entry(null).put("config_entry_id", "hub"))
            answer(HISTORY, failure = "unauthorized")
            val single = requests.single()
            assertEquals(setOf("type", "entry_id"), single.keys().asSequence().toSet())
            assertEquals("hub", single.getString("entry_id"))
            assertFalse(texts(sheet).any { "delete" in it })
            answer(CONFIG, config(state))
            val words = texts(sheet)
            assertTrue(HaText.ui(prefix + "integration_state." + key, "integration" to "Demo") in words)
            val error = key == "setup_retry" || key == "setup_error"
            assertEquals(error, "Reason" in words)
            assertEquals(error, "Hub offline" in words)
            assertFalse("Private title" in words)
            if (state == "setup_retry") {
                sheet.moreInfoPicture("retry-admin")
                verified = false
                tokenChanged()
                idle()
                assertFalse("Hub offline" in texts(sheet))
                sheet.moreInfoPicture("retry-member")
                verified = true
            }
            sheet.dismiss()
        }
    }

    @Test fun onlyAConfirmedAdminCanReadTheReasonAndAReconnectRetiresTheOldAnswer() {
        store.putLocal(restored)
        val sheet = open()
        val item = entry(null).put("config_entry_id", "hub")
        answer(GET, item)
        answer(HISTORY, failure = "unauthorized")
        assertTrue(requests.isEmpty())
        assertFalse(texts(sheet).any { "delete" in it })
        verified = true
        tokenChanged()
        idle()
        assertEquals(CONFIG, requests.single().getString("type"))
        sheet.reconnected()
        answer(GET, item)
        answer(CONFIG, config("loaded"))
        assertFalse(texts(sheet).any { "delete" in it })
        answer(CONFIG, config("setup_retry"))
        assertTrue("Hub offline" in texts(sheet))
        sheet.reconnected()
        assertTrue(texts(sheet).any { "keeps trying" in it })
        answer(GET, item)
        answer(CONFIG, config("loaded"))
        assertTrue(texts(sheet).any { "delete" in it })
        sheet.reconnected()
        assertFalse(texts(sheet).any { "delete" in it })
    }

    @Test fun missingOrUnverifiedIntegrationDataNeverSuggestsDeletion() {
        store.putLocal(restored)
        verified = true
        for (outcome in listOf("absent", "refused", "other", "unknown")) {
            val sheet = open()
            val item = entry(null)
            if (outcome != "absent") item.put("config_entry_id", "hub")
            answer(GET, item)
            answer(HISTORY, failure = "unauthorized")
            when (outcome) {
                "refused" -> answer(CONFIG, failure = "unauthorized")
                "other" -> answer(CONFIG, config("loaded", "other"))
                "unknown" -> answer(CONFIG, config("new_state"))
            }
            assertTrue(HaText.ui(prefix + "not_provided", "integration" to "Demo") in texts(sheet))
            assertFalse(texts(sheet).any { "delete" in it })
            assertTrue(requests.isEmpty())
            sheet.dismiss()
        }
    }

    @Test fun disabledSourcesAreDistinct() {
        store.markSnapshot(setOf(id))
        for (by in listOf("user", "integration", "device", "config_entry")) {
            val sheet = open()
            answer(GET, entry(by))
            assertTrue("Entity is disabled" in texts(sheet))
            assertTrue(HaText.ui(prefix + "disabled_by." + by, "integration" to "Demo") in texts(sheet))
            assertTrue(requests.isEmpty())
            sheet.moreInfoPicture("disabled-$by")
            sheet.dismiss()
        }
    }

    @Test fun requestJustTheMissingIntegrationTitle() {
        store.markSnapshot(setOf(id))
        val sheet = open()
        answer(GET, entry("integration"))
        val request = requireNotNull(titleRequest)
        assertEquals("title", request.getString("category"))
        assertEquals("Demo", request.getJSONArray("integration").getString(0))
        requireNotNull(titleReply)(true, JSONObject().put("resources", JSONObject().put("component.Demo.title", "Cabin lights")), null)
        idle()
        assertTrue(texts(sheet).any { "Cabin lights" in it })
        assertTrue(requests.isEmpty())
    }

    @Test fun onlyNotFoundMeansDeleted() {
        store.markSnapshot(setOf(id))
        for (code in listOf("unauthorized", "not_found")) {
            val sheet = open()
            answer(GET, failure = code)
            assertEquals(code == "not_found", "Entity not found" in texts(sheet))
            if (code != "not_found") assertTrue("This entity is unavailable." in texts(sheet))
            sheet.moreInfoPicture("missing-$code")
            sheet.dismiss()
        }
    }

    @Test fun ordinaryUnavailableDoesNotAskForAReasonOrLastKnownState() {
        store.putLocal(restored.copy(attributes = emptyMap()))
        val sheet = open()
        assertTrue(requests.isEmpty())
        assertTrue(texts(sheet).toString(), "Unavailable" in texts(sheet))
    }

    @Test fun earlierDialogsKeepTheWarning() {
        store.markSnapshot(setOf(id))
        for (release in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
            version = release
            val sheet = open()
            answer(GET, entry("user"))
            assertTrue(all(sheet).filterIsInstance<HaAlert>().any { it.contentDescription == "This entity is disabled." })
            if (release == "2026.12.0") sheet.moreInfoPicture("disabled-december")
            sheet.dismiss()
        }
    }

    @Test @Config(qualifiers = "w820dp-h400dp-land-mdpi") fun lastKnownLandscape() = lastKnown(short = true)
    @Test @Config(qualifiers = "w1000dp-h720dp-land-mdpi") fun lastKnownDialog() = lastKnown()
    @Test @Config(qualifiers = "w400dp-h720dp-port-tvdpi") fun lastKnownTv() = lastKnown()
    @Test @Config(qualifiers = "w400dp-h720dp-port-hdpi") fun lastKnownHdpi() = lastKnown()
    @Test @Config(qualifiers = "w400dp-h720dp-port-xhdpi") fun lastKnownXhdpi() = lastKnown()
    @Test @Config(qualifiers = "w400dp-h720dp-port-420dpi") fun lastKnown420dpi() = lastKnown()
    @Test fun lastKnownPortrait() = lastKnown()

    private fun lastKnown(short: Boolean = false) {
        store.putLocal(restored)
        val sheet = open()
        answer(GET, entry(null))
        for (days in listOf(1, 7, 30)) {
            val request = requests.single()
            assertEquals(6, request.length())
            assertEquals(JSONArray().put(id).toString(), request.getJSONArray("entity_ids").toString())
            assertTrue(request.getBoolean("minimal_response") && request.getBoolean("no_attributes"))
            assertEquals("1970-04-11T00:00:00.000Z", request.getString("end_time"))
            val start = when (days) { 1 -> "04-10"; 7 -> "04-04"; else -> "03-12" }
            assertEquals("1970-$start" + "T00:00:00.000Z", request.getString("start_time"))
            val list = JSONArray()
            if (days == 30) list.put(JSONObject().put("s", "10")).put(JSONObject().put("s", "21"))
                .put(JSONObject().put("s", "unknown").put("lu", 8640000 - 240)).put(JSONObject().put("s", "unavailable"))
            answer(HISTORY, JSONObject().put(id, list))
        }
        val values = texts(sheet)
        assertTrue(values.toString(), "Last known state" in values && "21" in values && "5 minutes ago" in values)
        assertFalse("Unavailable" in values)
        assertTrue(requests.isEmpty())
        val icon = all(sheet).filterIsInstance<MdiIconView>().single { it.icon == "mdi:power-plug-off-outline" }
        assertEquals(Math.round(64f * activity.resources.displayMetrics.density), icon.width)
        sheet.moreInfoPicture("restored-${sheet.width}-${sheet.height}")
        if (short) {
            val scroll = all(sheet).filterIsInstance<ScrollView>().single()
            assertTrue(scroll.canScrollVertically(1))
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            idle()
            val value = all(sheet).filterIsInstance<TextView>().single { it.text.toString() == "21" }
            val visible = android.graphics.Rect()
            assertTrue(value.getGlobalVisibleRect(visible))
            assertEquals(value.height, visible.height())
            sheet.moreInfoPicture("restored-landscape-bottom")
        }
    }

    @Test fun returningFromHistoryKeepsTheLastReadingWithoutAnotherSearch() {
        store.putLocal(restored)
        val sheet = open()
        answer(GET, entry(null))
        answer(HISTORY, JSONObject().put(id, JSONArray().put(JSONObject().put("s", "42"))))
        sheet.historyTabButton.performClick()
        idle()
        assertTrue(sheet.isShowingHistory)
        val back = HaText.ui("ui.dialogs.more_info_control.back_to_info")
        all(sheet).single { it.contentDescription == back }.performClick()
        idle()
        assertFalse(sheet.isShowingHistory)
        assertTrue("42" in texts(sheet))
        assertTrue(requests.isEmpty())
    }

    @Test fun olderAnswersCannotOverwriteANewRestoration() {
        store.putLocal(restored)
        val sheet = open()
        store.putLocal(restored.copy(lastChanged = restored.lastChanged + 1))
        idle()
        answer(GET, entry("user"))
        answer(HISTORY, JSONObject())
        assertEquals(2, requests.size)
        answer(GET, entry(null))
        answer(HISTORY, JSONObject().put(id, JSONArray().put(JSONObject().put("s", "42"))))
        assertTrue("42" in texts(sheet))
        assertFalse("Entity is disabled" in texts(sheet))
        assertTrue(requests.isEmpty())
    }

    @Test fun dismissedDialogsDoNotStartAnotherWindow() {
        store.putLocal(restored)
        open().dismiss()
        answer(GET, entry(null))
        answer(HISTORY, JSONObject())
        assertTrue(requests.isEmpty())
    }

    @Test fun refusedHistoryStopsAtTheFirstWindow() {
        store.putLocal(restored)
        val sheet = open()
        answer(GET, entry(null))
        answer(HISTORY, failure = "unauthorized")
        assertTrue(requests.isEmpty())
        assertFalse("Last known state" in texts(sheet))
    }

    private fun button(sheet: MoreInfoSheet, name: String = "Enable entity") =
        all(sheet).filterIsInstance<HaButton>().singleOrNull { it.contentDescription == name && it.isShown }

    private fun disabled(by: String = "user"): MoreInfoSheet {
        verified = true
        settings = true
        store.markSnapshot(setOf(id))
        return open().also { answer(GET, entry(by)) }
    }

    @Test fun enableWaitsForTheConfirmedEntryAndSendsOnlyOnce() {
        for (by in listOf("user", "integration")) {
            val sheet = disabled(by)
            sheet.moreInfoPicture("enable-$by")
            val action = requireNotNull(button(sheet))
            action.performClick()
            action.performClick()
            idle()
            val update = requests.single()
            assertEquals(setOf("type", "entity_id", "disabled_by"), update.keys().asSequence().toSet())
            assertEquals(UPDATE, update.getString("type"))
            assertEquals(id, update.getString("entity_id"))
            assertTrue(update.isNull("disabled_by"))
            assertFalse(requireNotNull(button(sheet)).isEnabled)
            assertTrue("Entity is disabled" in texts(sheet))
            sheet.moreInfoPicture("busy-$by")
            answer(UPDATE, JSONObject().put("entity_entry", entry(null)).put("reload_delay", 5))
            assertTrue("The enabled entities will be added to Home Assistant in 5 seconds" in texts(sheet))
            assertTrue(button(sheet) == null && "Entity is disabled" !in texts(sheet))
            assertTrue(requests.isEmpty())
            sheet.moreInfoPicture("confirmed-$by")
            sheet.dismiss()
        }
    }

    @Test fun restartNoticeWaitsForAnExplicitlyEnabledEntry() {
        val sheet = disabled()
        requireNotNull(button(sheet)).performClick()
        val response = JSONObject().put("require_restart", true)
        val message = "Restart Home Assistant to finish enabling the entities"
        answer(UPDATE, response.put("entity_entry", entry("user")))
        assertFalse(message in texts(sheet))
        assertTrue("Entity is disabled" in texts(sheet))
        requireNotNull(button(sheet)).performClick()
        answer(UPDATE, response.put("entity_entry", entry(null)))
        assertTrue(message in texts(sheet))
        assertTrue(button(sheet) == null)
    }

    @Test fun onlyAnAdministratorOnAPanelWithSettingsCanEnable() {
        store.markSnapshot(setOf(id))
        for (allowed in listOf(false, true)) {
            settings = allowed
            verified = !allowed
            val sheet = open()
            answer(GET, entry("user"))
            assertTrue(button(sheet) == null)
            verified = true
            tokenChanged()
            idle()
            assertEquals(allowed, button(sheet) != null)
            verified = false
            button(sheet)?.performClick()
            assertTrue(requests.isEmpty())
            sheet.dismiss()
        }
    }

    @Test fun staleButtonsCannotActAfterAConnectionOrReleaseChange() {
        val sheet = disabled()
        val action = requireNotNull(button(sheet))
        connected = false
        action.performClick()
        connected = true
        version = "2026.12.0"
        action.performClick()
        version = "2027.1.0"
        sheet.actions.sidebarInView = false
        action.performClick()
        sheet.actions.sidebarInView = true
        store.putLocal(restored.copy(state = "on", attributes = emptyMap()))
        action.performClick()
        assertTrue(requests.isEmpty())
    }

    @Test fun disabledDeviceAndConfigEntryLeadToSettingsOnly() {
        settings = true
        verified = true
        store.markSnapshot(setOf(id))
        for (device in listOf(true, false)) {
            val sheet = open()
            answer(GET, entry(if (device) "device" else "config_entry").put("device_id", "fictional"))
            assertTrue(button(sheet) == null)
            sheet.moreInfoPicture(if (device) "device-settings" else "integration-settings")
            requireNotNull(button(sheet, if (device) "Open device" else "Open integration")).performClick()
            assertTrue(requests.isEmpty())
        }
        assertEquals(listOf("/config/devices/device/fictional", "/config/integrations/integration/Demo"), pages)
    }

    @Test fun refusalLeavesTheDisabledReasonAndNeverShowsRawErrors() {
        val sheet = disabled()
        requireNotNull(button(sheet)).performClick()
        answer(UPDATE, failure = "unauthorized")
        assertTrue("Entity is disabled" in texts(sheet))
        assertTrue(texts(sheet).any { "couldn’t enable" in it })
        assertTrue(requireNotNull(button(sheet)).isEnabled)
        assertTrue(requests.isEmpty())
        sheet.moreInfoPicture("refused")
    }

    @Test fun lostOrMismatchedAnswerOnlyReadsTheEntryAgain() {
        for (lost in listOf(true, false)) {
            val sheet = disabled()
            requireNotNull(button(sheet)).performClick()
            if (lost) answer(UPDATE, failure = "send_failed")
            else answer(UPDATE, JSONObject().put("entity_entry", entry(null).put("entity_id", "sensor.other")))
            assertEquals(GET, requests.single().getString("type"))
            assertTrue(button(sheet) == null)
            answer(GET, entry("user"))
            assertTrue(texts(sheet).any { "didn’t hear back" in it })
            assertTrue("Entity is disabled" in texts(sheet))
            assertTrue(requests.isEmpty())
            sheet.moreInfoPicture("unknown")
            sheet.dismiss()
        }
    }

    @Test fun reconnectDoesNotRepeatAnUpdateOrLetAnOldAnswerOverwriteTheRead() {
        val sheet = disabled()
        requireNotNull(button(sheet)).performClick()
        sheet.reconnected()
        answer(GET, entry("integration"))
        answer(UPDATE, JSONObject().put("entity_entry", entry(null)))
        assertTrue("Entity is disabled" in texts(sheet))
        assertTrue(requests.isEmpty())
    }

    @Test fun lostEnableReplyAlertClearsOnceRegistryConfirmsEnabled() {
        val confirmed = disabled()
        requireNotNull(button(confirmed)).performClick()
        answer(UPDATE, failure = "send_failed")
        assertEquals(GET, requests.single().getString("type"))
        assertTrue(texts(confirmed).any { "didn’t hear back" in it })
        answer(GET, entry(null))
        assertFalse(texts(confirmed).any { "didn’t hear back" in it })
        assertFalse("Entity is disabled" in texts(confirmed))
        assertTrue(button(confirmed) == null)
        assertTrue(requests.isEmpty())
        confirmed.dismiss()

        // If the follow-up registry read fails, the uncertain alert stays.
        val readFailed = disabled()
        requireNotNull(button(readFailed)).performClick()
        answer(UPDATE, failure = "send_failed")
        assertEquals(GET, requests.single().getString("type"))
        answer(GET, failure = "unauthorized")
        assertTrue(texts(readFailed).any { "didn’t hear back" in it })
        assertTrue(requests.isEmpty())
        readFailed.dismiss()
    }

    @Test fun interruptedHistoryResumesOnReconnectWhileRefusalAndCompletedReadingStayFinal() {
        // 1. Disconnected during 7-day window -> reconnect resumes at 7-day window and loads last reading.
        store.putLocal(restored)
        val sheet = open()
        answer(GET, entry(null))
        answer(HISTORY, JSONObject())
        assertEquals("1970-04-04T00:00:00.000Z", requests.single().getString("start_time"))
        answer(HISTORY, failure = "disconnected")
        assertTrue(requests.isEmpty())
        sheet.reconnected()
        answer(GET, entry(null))
        assertEquals(HISTORY, requests.single().getString("type"))
        assertEquals("1970-04-04T00:00:00.000Z", requests.single().getString("start_time"))
        answer(HISTORY, JSONObject().put(id, JSONArray().put(JSONObject().put("s", "42"))))
        assertTrue("Last known state" in texts(sheet) && "42" in texts(sheet))
        assertTrue(requests.isEmpty())

        // 2. Completed reading is preserved and not restarted on a later reconnect.
        sheet.reconnected()
        answer(GET, entry(null))
        assertTrue(requests.isEmpty())
        assertTrue("42" in texts(sheet))
        sheet.dismiss()

        // 3. Authorization refusal stays final across reconnect.
        val refused = open()
        answer(GET, entry(null))
        answer(HISTORY, failure = "unauthorized")
        refused.reconnected()
        answer(GET, entry(null))
        assertTrue(requests.isEmpty())
        assertFalse("Last known state" in texts(refused))
        refused.dismiss()

        // 4. Reconnect while history is still in flight retires the stale answer and restarts that window.
        val inFlight = open()
        answer(GET, entry(null))
        assertEquals(HISTORY, requests.single().getString("type"))
        inFlight.reconnected()
        answer(GET, entry(null))
        assertEquals(2, requests.count { it.getString("type") == HISTORY })
        answer(HISTORY, JSONObject().put(id, JSONArray().put(JSONObject().put("s", "99"))))
        assertFalse("99" in texts(inFlight))
        answer(HISTORY, JSONObject().put(id, JSONArray().put(JSONObject().put("s", "55"))))
        assertTrue("55" in texts(inFlight))
        assertTrue(requests.isEmpty())
        inFlight.dismiss()
    }

    @Test fun unansweredEnableTimesOutReadsRegistryOnceAndIgnoresLateAnswer() {
        val waitMs = MoreInfoUnavailable.ENABLE_WAIT_MS
        val sheet = disabled()
        requireNotNull(button(sheet)).performClick()
        assertEquals(UPDATE, requests.single().getString("type"))
        assertFalse(requireNotNull(button(sheet)).isEnabled)
        assertTrue("Entity is disabled" in texts(sheet))

        // Before the deadline, still waiting with no retry and no error yet.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(waitMs - 1_000L))
        assertEquals(1, requests.size)
        assertFalse(requireNotNull(button(sheet)).isEnabled)
        assertFalse(texts(sheet).any { "didn’t hear back" in it })

        // At the deadline: busy clears, uncertain alert appears, registry is read once, update is never retried.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100L))
        assertEquals(listOf(UPDATE, GET), requests.map { it.getString("type") })
        assertTrue(texts(sheet).any { "didn’t hear back" in it })
        assertTrue(button(sheet) == null)

        // Late update answer arrives with enabled + require_restart: must be ignored completely.
        answer(UPDATE, JSONObject().put("entity_entry", entry(null)).put("require_restart", true))
        assertFalse(texts(sheet).any { "Restart Home Assistant" in it })
        assertEquals(GET, requests.single().getString("type"))

        // Registry read still shows disabled -> alert stays, still disabled, never retried update.
        answer(GET, entry("user"))
        assertTrue(texts(sheet).any { "didn’t hear back" in it })
        assertTrue("Entity is disabled" in texts(sheet))
        assertTrue(requireNotNull(button(sheet)).isEnabled)
        assertTrue(requests.isEmpty())
        sheet.dismiss()

        // Timeout followed by registry read confirming enabled clears the alert.
        val confirmed = disabled()
        requireNotNull(button(confirmed)).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(waitMs + 100L))
        answer(GET, entry(null))
        assertFalse(texts(confirmed).any { "didn’t hear back" in it })
        assertFalse("Entity is disabled" in texts(confirmed))
        answer(UPDATE, JSONObject().put("entity_entry", entry("user")))
        assertFalse("Entity is disabled" in texts(confirmed))
        assertTrue(requests.isEmpty())
        confirmed.dismiss()

        // Dismissing before the deadline cancels the timer without reading the registry.
        val dismissed = disabled()
        requireNotNull(button(dismissed)).performClick()
        dismissed.dismiss()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(waitMs + 100L))
        assertEquals(listOf(UPDATE), requests.map { it.getString("type") })
        requests.clear()
        replies.clear()
    }

    private companion object {
        const val CONFIG = "config_entries/get_single"
        const val GET = "config/entity_registry/get"
        const val HISTORY = "history/history_during_period"
        const val UPDATE = "config/entity_registry/update"
    }
}
