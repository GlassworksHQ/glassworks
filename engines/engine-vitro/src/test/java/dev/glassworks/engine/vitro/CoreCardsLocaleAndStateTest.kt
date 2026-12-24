/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.errorCardContent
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
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoreCardsLocaleAndStateTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After
    fun tearDown() {
        HaLocale.reset()
        HaText.reset()
        HaDisplay.reset()
    }

    private fun ctx(store: EntityStore = EntityStore(), admin: Boolean = true, haVersion: String = "2026.12.0"): VitroCardContext =
        VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", admin) },
            haConfig = { JSONObject().put("version", haVersion).put("time_zone", "America/Los_Angeles") },
        )

    private val host: android.widget.LinearLayout by lazy {
        android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            activity.setContentView(this)
        }
    }

    private fun mount(view: View): View {
        host.addView(view, android.widget.LinearLayout.LayoutParams(480, ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        return view
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun texts(v: View): List<String> =
        all(v).filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }

    /** #3864: hui-error-card translates its title and warning title, and falls back to English before strings arrive. */
    @Test
    fun errorCardTranslatesTitleAndWarningAndFallsBackToEnglishBeforeStringsLoad() {
        val store = EntityStore()

        // Before HA's translations arrive (or when they couldn't be loaded): never blank and never a raw key.
        // Putting "" for the keys bypasses test classpathEnglish, exercising the APK state before strings load.
        HaText.install(
            "de",
            mapOf(
                "ui.errors.config.configuration_error" to "",
                "ui.errors.config.configuration_warning" to "",
            ),
        )
        val earlyAdmin = mount(ErrorCardView(ctx(store, admin = true), LovelaceParser.parseCard(JSONObject("""{"type":"error"}"""))))
        assertEquals(listOf("Configuration error"), texts(earlyAdmin))
        assertEquals("Configuration error", all(earlyAdmin).firstNotNullOfOrNull { it.contentDescription }?.toString())
        val earlyWarn = errorCardContent(ctx(store, admin = false), HaErrorSeverity.WARNING)
        assertEquals("Configuration warning", earlyWarn.contentDescription?.toString())
        val wrappedWarn = mount(dev.glassworks.engine.vitro.ui.entityNotFoundWarning(ctx(store, admin = false)))
        assertEquals("Configuration warning", wrappedWarn.contentDescription?.toString())
        assertEquals(
            "entityNotFoundWarning exposes TalkBack description once, not on both wrapper and inner header",
            1,
            all(wrappedWarn).count { it.contentDescription != null },
        )

        // Once HA's German translations arrive, already-mounted cards and new cards use them.
        HaText.install(
            "de",
            mapOf(
                "ui.errors.config.configuration_error" to "Konfigurationsfehler",
                "ui.errors.config.configuration_warning" to "Konfigurationswarnung",
            ),
        )
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Konfigurationsfehler"), texts(earlyAdmin))
        assertEquals("Konfigurationsfehler", all(earlyAdmin).firstNotNullOfOrNull { it.contentDescription }?.toString())
        assertEquals("Konfigurationswarnung", wrappedWarn.contentDescription?.toString())
        assertEquals(1, all(wrappedWarn).count { it.contentDescription != null })

        val nonAdminErr = mount(ErrorCardView(ctx(store, admin = false), LovelaceParser.parseCard(JSONObject("""{"type":"error"}"""))))
        assertEquals(emptyList<String>(), texts(nonAdminErr))
        assertEquals("Konfigurationsfehler", all(nonAdminErr).firstNotNullOfOrNull { it.contentDescription }?.toString())
        val nonAdminWarn = errorCardContent(ctx(store, admin = false), HaErrorSeverity.WARNING)
        assertEquals("Konfigurationswarnung", nonAdminWarn.contentDescription?.toString())
    }

    /** #3863: hui-shortcut-card translates its default labels and falls back to the sub-path only for /config/<subPath>. */
    @Test
    fun shortcutCardTranslatesDefaultLabelsAndFallsBackToSubPathOnlyForConfigRoutes() {
        val store = EntityStore()
        HaText.install(
            "de",
            mapOf(
                "ui.panel.lovelace.editor.action-editor.actions.assist" to "Assistent",
                "ui.components.navigation-picker.route.automations" to "Automatisierungen",
                "ui.components.navigation-picker.route.scenes" to "Szenen",
                "ui.components.navigation-picker.route.scripts" to "Skripte",
                "ui.components.navigation-picker.route.tools" to "Werkzeuge",
                "ui.components.navigation-picker.route.integrations" to "Integrationen",
                "ui.components.navigation-picker.route.devices" to "Geräte",
                "ui.components.navigation-picker.route.entities" to "Entitäten",
            ),
        )
        val expected = listOf(
            """{"action":"assist"}""" to "Assistent",
            """{"action":"navigate","navigation_path":"/config/automation"}""" to "Automatisierungen",
            """{"action":"navigate","navigation_path":"/config/scene"}""" to "Szenen",
            """{"action":"navigate","navigation_path":"/config/script"}""" to "Skripte",
            """{"action":"navigate","navigation_path":"/config/tools"}""" to "Werkzeuge",
            """{"action":"navigate","navigation_path":"/config/integrations"}""" to "Integrationen",
            """{"action":"navigate","navigation_path":"/config/devices"}""" to "Geräte",
            """{"action":"navigate","navigation_path":"/config/entities"}""" to "Entitäten",
        )
        for ((tapJson, want) in expected) {
            val card = mount(ShortcutCardView(ctx(store), LovelaceParser.parseCard(JSONObject("""{"type":"shortcut","tap_action":$tapJson}"""))))
            assertEquals(tapJson, listOf(want), texts(card))
            assertEquals(tapJson, want, card.contentDescription?.toString())
        }

        // Missing translation: /config/<subPath> falls back to subPath (compute-navigation-path-info.ts);
        // assist has no fallback in hui-shortcut-card-defaults.ts (empty if missing in loaded map, "Assist" from BUILT_IN before load).
        HaText.install(
            "zz",
            mapOf(
                "ui.components.navigation-picker.route.automations" to "",
                "ui.panel.lovelace.editor.action-editor.actions.assist" to "",
            ),
        )
        val missingRoute = mount(
            ShortcutCardView(
                ctx(store),
                LovelaceParser.parseCard(JSONObject("""{"type":"shortcut","tap_action":{"action":"navigate","navigation_path":"/config/automation"}}""")),
            ),
        )
        assertEquals(listOf("automation"), texts(missingRoute))
        val missingAssist = mount(
            ShortcutCardView(
                ctx(store),
                LovelaceParser.parseCard(JSONObject("""{"type":"shortcut","tap_action":{"action":"assist"}}""")),
            ),
        )
        assertEquals(emptyList<String>(), texts(missingAssist))

        // Translations arriving after mount update the shortcut's default label.
        HaText.install(
            "fr",
            mapOf(
                "ui.components.navigation-picker.route.automations" to "Automatisations",
                "ui.panel.lovelace.editor.action-editor.actions.assist" to "Assistant",
            ),
        )
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Automatisations"), texts(missingRoute))
        assertEquals("Automatisations", missingRoute.contentDescription?.toString())
        assertEquals(listOf("Assistant"), texts(missingAssist))
        assertEquals("Assistant", missingAssist.contentDescription?.toString())
    }

    /** #3862: hui-alert-card uses formatEntityState(stateObj) (plainState), never tile extras like cover % or light brightness. */
    @Test
    fun alertCardShowsPlainStateWithoutTileExtrasForCoverLightFanAndClimate() {
        val store = EntityStore().apply {
            putLocal(EntityState("cover.blinds", "open", mapOf("friendly_name" to "Blinds", "current_position" to 65)))
            putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall", "brightness" to 180)))
            putLocal(EntityState("fan.bedroom", "on", mapOf("friendly_name" to "Bedroom", "percentage" to 50)))
            putLocal(EntityState("climate.living", "heat", mapOf("friendly_name" to "Living", "temperature" to 21.5, "current_temperature" to 19.0)))
        }
        val expected = listOf(
            "cover.blinds" to "Open",
            "light.hall" to "On",
            "fan.bedroom" to "On",
            "climate.living" to "Heat",
        )
        for ((entityId, wantState) in expected) {
            val card = mount(AlertCardView(ctx(store), LovelaceParser.parseCard(JSONObject("""{"type":"alert","entity":"$entityId"}"""))))
            val lines = texts(card)
            assertEquals("$entityId secondary line must be plain state only: $lines", wantState, lines.last())
            assertFalse("$entityId must not append tile extra", lines.last().contains("·"))
        }
    }

    /** #3865: hui-date-card with time_zone uses HA's captured weekdayMonthDay pattern in that zone, including cross-zone day boundaries. */
    @Test
    fun dateCardWithTimeZoneUsesHaIntlPatternAndHandlesZoneDayBoundaries() {
        // 2026-12-23T20:00:00Z = Wed 23 Dec 12:00 in America/Los_Angeles (UTC-8), Thu 24 Dec 09:00 in Pacific/Auckland (UTC+13).
        val splitDay = Date(Instant.parse("2026-12-23T20:00:00Z").toEpochMilli())

        // British English: HA writes "Wednesday 23 December" (no comma), whereas Android's getBestDateTimePattern adds a comma.
        HaLocale.set(FrontendLocale(language = "en-GB", timeZone = "server"), notify = false)
        val laGb = DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"date","time_zone":"America/Los_Angeles"}""")))
        val aklGb = DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"date","time_zone":"Pacific/Auckland"}""")))
        assertEquals("Wednesday 23 December", laGb.textAt(splitDay))
        assertEquals("Thursday 24 December", aklGb.textAt(splitDay))

        // German: HA writes "Mittwoch, 23. Dezember" / "Donnerstag, 24. Dezember".
        HaLocale.set(FrontendLocale(language = "de", timeZone = "server"), notify = false)
        val berlinDe = DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"date","time_zone":"Europe/Berlin"}""")))
        val aklDe = DateCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"date","time_zone":"Pacific/Auckland"}""")))
        assertEquals("Mittwoch, 23. Dezember", berlinDe.textAt(splitDay))
        assertEquals("Donnerstag, 24. Dezember", aklDe.textAt(splitDay))

        // Midnight rollover in Pacific/Auckland (UTC+13): 2026-12-23T10:59:59Z is 23:59:59 Wed 23 Dec, 11:00:00Z is 00:00:00 Thu 24 Dec.
        HaLocale.set(FrontendLocale(language = "en-GB", timeZone = "server"), notify = false)
        val beforeMidnightAkl = Date(Instant.parse("2026-12-23T10:59:59Z").toEpochMilli())
        val atMidnightAkl = Date(Instant.parse("2026-12-23T11:00:00Z").toEpochMilli())
        assertEquals("Wednesday 23 December", aklGb.textAt(beforeMidnightAkl))
        assertEquals("Thursday 24 December", aklGb.textAt(atMidnightAkl))
    }
}
