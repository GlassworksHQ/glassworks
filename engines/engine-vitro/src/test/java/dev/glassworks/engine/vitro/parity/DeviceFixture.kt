/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.data.EnergyPanelRead
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.data.HomeWelcomeRead
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.HomeAreaStrategy
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.LightPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.SecurityPanel
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Inputs the device runner has but a host recording doesn't (#4476). See batches.mjs and fakehome.py. */
class DeviceFixture(internal val spec: JSONObject) {
    private val fixture = spec.optJSONObject("fixture") ?: JSONObject()
    private val chrome = spec.optJSONObject("chrome")
    private val route = LovelaceParser.parseRoute(spec.optString("panel"))
    private val path = route.first
    internal val generated = path in VitroDump.generatedPanels
    internal val language = fixture.optJSONObject("user_data")?.optJSONObject("language")
    internal val storage = chrome?.let { JSONObject().put("dockedSidebar", it.getString("sidebar")) }

    /** One layout per case. The drawer and overflow only exist on narrow screens. Zoom keeps the pixel size. */
    internal fun frame(base: ParityFrame): ParityFrame {
        val (w, h) = when (spec.optJSONArray("device_viewports")?.optString(0)) {
            "narrow" -> 720 to 1280
            "phone" -> 480 to 1280
            "phone-tall" -> 480 to 2400
            "small" -> 320 to 640
            "wide" -> 1080 to 720
            else -> base.width to base.height
        }
        val dp = spec.optDouble("zoom", base.density.toDouble()).toFloat()
        val width = Math.round(w * base.density / dp)
        val height = Math.round(h * base.density / dp)
        val orientation = if (width > height) "land" else "port"
        return base.copy(width = width, height = height, density = dp,
            qualifiers = "w${width}dp-h${height}dp-$orientation-${Math.round(dp * 160)}dpi")
    }

    private fun result(value: Any?) = JSONObject().put("success", true).put("result", value)

    /** Use the app's generated dashboards. History and Activity go through the renderer's recorder path. */
    internal fun dashboard(view: VitroView): JSONObject? {
        if (chrome != null || generated) {
            view.drawnDashboard = { if (generated) path else "lovelace" }
            val panels = if (fixture.optBoolean("show_in_sidebar")) {
                val dashboard = JSONObject().put("title", "Vitro harness").put("component_name", "lovelace")
                sidebar + checkNotNull(SidebarPanel.of("lovelace", dashboard))
            } else sidebar
            view.sidebar.panels = { panels }
            view.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", chrome == null))
        }
        chrome?.optJSONArray("views")?.let { return JSONObject().put("views", it) }
        if (!generated) return null
        val registry = ParityIslands.registries(fixture)
        return when (path) {
            EnergyPanel.PANEL -> checkNotNull(EnergyPanelRead.generate(result(fixture.get("energy_prefs")),
                result(JSONObject().put("value", fixture.optJSONObject("system_data")?.opt("energy"))), registry))
            LightPanel.PANEL, SecurityPanel.PANEL, HomeDashboardStrategy.PANEL -> {
                val reg = HomeEntityFilters.Registries.of(
                    registry.optJSONObject(HassRegistries.Kind.ENTITIES.key), registry.optJSONObject(HassRegistries.Kind.DEVICES.key),
                    list("areas"), list("floors"),
                )
                if (path == HomeDashboardStrategy.PANEL) return homeDashboard(view, reg)
                val panels = fixture.optJSONArray("panels") ?: JSONArray()
                val home = (0 until panels.length()).any { panels.optString(it) == "home" }
                val states = view.store.all()
                val words = { key: String, args: Map<String, String> -> HaText.ui(key, args) }
                if (path == LightPanel.PANEL) LightPanel.dashboard(states.keys.toList(), reg, words, home)
                else SecurityPanel.dashboard(states.keys.toList(), { states[it]?.let { s -> JSONObject(s.attributes) } }, reg, words, home,
                    SecurityPanel.Config.of(fixture.optJSONObject("system_data")?.optJSONObject("security")), logbook = fixture.has("logbook"))
            }
            else -> error("No generator for $path")
        }
    }

    /** The accessibility walk needs the requested Home view and the same welcome eligibility as fakehome.py. */
    private fun homeDashboard(view: VitroView, reg: HomeEntityFilters.Registries): JSONObject {
        val settings = fixture.optJSONObject("system_data")
        val home = settings?.optJSONObject("home") ?: JSONObject()
        val overview = JSONObject().put("component_name", "lovelace")
        if (fixture.optBoolean("legacy_overview", true)) overview.put("config", JSONObject().put("mode", "storage"))
        val panel = checkNotNull(SidebarPanel.of("lovelace", overview))
        view.panelTitle = { HomeDashboardStrategy.PANEL }
        view.header.welcome.panels = { listOf(panel) }
        view.header.welcome.homeSettings(home, HomeWelcomeRead.Answer.Settings(settings?.optJSONObject("core") ?: JSONObject()))

        val states = view.store.all()
        fun attrs(id: String) = states[id]?.let { JSONObject(it.attributes) }
        val inputs = HomeOverviewStrategy.Inputs(
            entityIds = states.keys.toList(), deviceClass = { attrs(it)?.opt("device_class") },
            registries = reg, localize = { key, args -> HaText.ui(key, args) },
            predictionsLoaded = false, prediction = null, isAdmin = fixture.optBoolean("admin", true),
        )
        val page = route.second ?: "overview"
        val selected = if (page == "overview") {
            val config = HomeDashboardStrategy.config(home, settings?.optJSONObject("security"))
            HomeOverviewStrategy.generate(config.getJSONObject("strategy"), inputs)
        } else {
            val area = reg.areas.getValue(page.removePrefix("areas-"))
            HomeAreaStrategy(inputs, ::attrs).generate(area).put("title", area.name).put("subview", true)
        }
        return JSONObject().put("views", JSONArray().put(selected.put("path", page)))
    }

    private fun list(key: String): List<JSONObject> = fixture.optJSONArray(key)?.let { a ->
        (0 until a.length()).map(a::getJSONObject)
    }.orEmpty()

    private fun logbook(msg: JSONObject): JSONArray {
        val ids = msg.optJSONArray("entity_ids")
        val context = msg.optString("context_id")
        val events = list("logbook").filter { row ->
            (ids == null || !row.has("entity_id") || (0 until ids.length()).any { ids.getString(it) == row.optString("entity_id") }) &&
                (context.isEmpty() || row.optString("context_id") == context)
        }.map { row ->
            JSONObject(row.toString()).put("when", now + fixtureOffsetSeconds(row.get("when").toString()))
        }.sortedBy { it.getDouble("when") }
        return JSONArray(events)
    }

    private val now get() = fixtureNowMs / 1000.0

    private fun history(msg: JSONObject): JSONObject {
        val states = JSONObject()
        val ids = msg.getJSONArray("entity_ids")
        for (i in 0 until ids.length()) {
            val id = ids.getString(i)
            val steps = fixture.optJSONObject("history")?.optJSONObject(id)?.optJSONArray("steps") ?: continue
            val rows = JSONArray()
            for (j in 0 until steps.length()) {
                val step = steps.getJSONArray(j)
                rows.put(JSONObject().put("s", step.get(1).toString()).put("lu", now + fixtureOffsetSeconds(step.get(0).toString()))
                    .put("a", step.optJSONObject(2) ?: JSONObject()))
            }
            states.put(id, rows)
        }
        return states
    }

    internal fun answer(msg: JSONObject): Any? = when (msg.optString("type")) {
        // As in fakehome.services(), a script without fields runs from its row, including its confirmation.
        "get_services" -> JSONObject().put("script", JSONObject().apply {
            for (id in (fixture.optJSONObject("states") ?: JSONObject()).keys()) {
                if (id.startsWith("script.")) put(id.substringAfter('.'), JSONObject().put("fields", JSONObject()))
            }
        })
        "logbook/get_events" -> logbook(msg)
        "history/history_during_period" -> history(msg)
        "trace/contexts" -> fixture.optJSONObject("traces") ?: JSONObject()
        "camera/capabilities" -> fixture.optJSONObject("camera_capabilities")?.optJSONObject(msg.optString("entity_id"))
        "energy/get_prefs" -> fixture.optJSONObject("energy_prefs")
        else -> null
    }

    internal fun event(msg: JSONObject): JSONObject? = when (msg.optString("type")) {
        "frontend/subscribe_user_data" -> JSONObject().put("value", fixture.optJSONObject("user_data")?.opt(msg.optString("key")))
        // As fakehome._calendar(), which leaves out the days not asked for. The card does that itself too.
        "calendar/event/subscribe" -> fixture.optJSONObject("calendar")?.optJSONArray(msg.optString("entity_id"))?.let { JSONObject().put("events", fixtureValue(it, fixtureNowMs)) }
        "persistent_notification/subscribe" -> JSONObject().put("type", "current").put("notifications", fixture.opt("notifications"))
        "logbook/event_stream", "history/stream" -> {
            val start = Instant.parse(msg.getString("start_time")).toEpochMilli() / 1000.0
            val event = JSONObject().put("start_time", start).put("end_time", now)
            if (msg.getString("type") == "history/stream") event.put("states", history(msg)) else event.put("events", logbook(msg))
        }
        else -> null
    }

    private companion object {
        val sidebar by lazy {
            val ref = JSONObject(checkNotNull(DeviceFixture::class.java.getResource("/dev/glassworks/engine/vitro/dashboard-sidebar.json")).readText())
            checkNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar
        }
    }
}
