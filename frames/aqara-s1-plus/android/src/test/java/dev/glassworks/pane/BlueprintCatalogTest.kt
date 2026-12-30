/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.i18n.Languages
import dev.glassworks.notifications.ActionReport
import dev.glassworks.notifications.NotificationEntities
import dev.glassworks.testing.RepoFiles
import dev.glassworks.timers.TimerChimes
import dev.glassworks.timers.TimersPane
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag
import java.io.File

/**
 * The panes' Home Assistant blueprints: each pane.json's `blueprints` lists files in its module's
 * `blueprints/` folder, each with a one-line summary. A page of the core's own settings lists its blueprints the
 * same way in a page.json (the Screen page's Panel night mode, #473). Every listed file exists and is an automation
 * blueprint (a `blueprint:` block with a name, a description, `domain: automation` and named inputs),
 * every YAML in a `blueprints/` folder is listed, and no two share a file name: Home Assistant saves an
 * import from GitHub as `GlassworksHQ/<file>`, without the folder.
 *
 * Every app reads the list from the core's asset [Blueprint.ASSET] (`core/src/main/assets`), which this test checks
 * against the files. A card shows only on a page the app has, so a blueprint for one device belongs to a pane of that
 * frame (`frames/<id>/panes/<pane>/blueprints/`): every app carries the entry, and only that frame shows it.
 * After changing a pane.json or a blueprint's name, write it again:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*BlueprintCatalogTest*' -Ps1RegenGolden=true
 *
 * The YAML here is parsed for its shape only. Home Assistant's own check is in docs/research/pane-blueprints.md.
 */
class BlueprintCatalogTest {

    private companion object {
        /** The files that list blueprints: a pane's, and a core settings page's. */
        val LISTS = setOf("pane.json", "page.json")
    }

    private val repo = RepoFiles.root

    private class Listed(val pane: String, val module: File, val paneJson: File, val file: String, val summary: String) {
        val yaml = File(module, file)
    }

    private val listed by lazy {
        RepoFiles.sources(atLeast = 8) { it.name in LISTS }.flatMap { f ->
            val d = JSONObject(f.readText())
            val module = File(repo, RepoFiles.rel(f).substringBefore("/src/main/"))
            val a = d.optJSONArray("blueprints") ?: return@flatMap emptyList()
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                assertEquals("${RepoFiles.rel(f)}: blueprints[$i] has only file and summary", setOf("file", "summary"), o.keys().asSequence().toSet())
                Listed(d.getString("id"), module, f, o.getString("file"), o.getString("summary"))
            }
        }
    }

    /**
     * Home Assistant's `!input name` as the string `!input name`, so the file parses as plain YAML. The reader takes 50
     * aliases by default. Timers in every room has more, as it repeats its steps; Home Assistant has no limit.
     */
    private val yaml = Yaml(object : SafeConstructor(LoaderOptions().apply { maxAliasesForCollections = 200 }) {
        init {
            yamlConstructors[Tag("!input")] = object : AbstractConstruct() {
                override fun construct(node: Node) = "!input " + (node as ScalarNode).value
            }
        }
    })

    @Suppress("UNCHECKED_CAST")
    private fun blueprintBlock(f: File): Map<String, Any?> {
        val doc = yaml.load<Any?>(f.readText()) as? Map<String, Any?> ?: throw AssertionError("${RepoFiles.rel(f)}: not a YAML mapping")
        return doc["blueprint"] as? Map<String, Any?> ?: throw AssertionError("${RepoFiles.rel(f)}: no blueprint: block")
    }

    private fun nameOf(l: Listed) = blueprintBlock(l.yaml)["name"] as String

    /** What [Blueprint.ASSET] must hold: every listed blueprint in pane.json order, by pane.json path. */
    private fun asset(): String = listed.joinToString(",\n", "[\n", "\n]\n") { l ->
        val path = RepoFiles.rel(l.yaml)
        "  {\"pane\": ${JSONObject.quote(l.pane)}, \"path\": ${JSONObject.quote(path)}, \"name\": ${JSONObject.quote(nameOf(l))}, \"summary\": ${JSONObject.quote(l.summary)}}"
    }

    @Test
    fun theScanFindsTheKnownBlueprints() {
        // If a refactor hides them from the scan, this fails before the checks below pass on nothing.
        assertTrue(listed.map { it.file }.toString(), listed.map { it.yaml.name }.containsAll(listOf("doorbell-panels.yaml", "ask-panels.yaml", "panel-night-mode.yaml")))
        assertTrue(listed.map { it.pane }.toSet().toString(), listed.map { it.pane }.toSet().containsAll(setOf("notifications", "camera", "screen")))
    }

    /**
     * Panel night mode (#473) takes any number of panels by their entities: the idle timeouts and brightness
     * limits are multiple ESPHome number pickers, the screensavers' night mode a switch picker, night is any condition, and the body names no entity.
     */
    @Test
    @Suppress("UNCHECKED_CAST")
    fun panelNightModeTakesThePanelsByTheirEntities() {
        val l = listed.single { it.yaml.name == "panel-night-mode.yaml" }
        assertEquals("screen", l.pane)
        val inputs = blueprintBlock(l.yaml)["input"] as Map<String, Map<String, Any?>>
        // Only the panel's Idle timeout is a duration. Max auto brightness has no device class to filter on: the
        // body skips any number not in %, so Presence range or Mic gain are never rewritten. Dim to is the other one in %, off by default.
        val filters = mapOf(
            "idle_timeouts" to mapOf("integration" to "esphome", "domain" to "number", "device_class" to "duration"),
            "max_brightness" to mapOf("integration" to "esphome", "domain" to "number"),
            "screensaver_night" to mapOf("integration" to "esphome", "domain" to "switch"),
        )
        for ((k, filter) in filters) {
            val entity = (inputs.getValue(k)["selector"] as Map<String, Any?>)["entity"] as? Map<String, Any?>
                ?: throw AssertionError("$k: an entity selector")
            assertEquals("$k: any number of panels", true, entity["multiple"])
            assertEquals("$k: the panels' ESPHome entities of that kind", listOf(filter), entity["filter"])
        }
        assertTrue("max_brightness says to pick only Max auto brightness", "Max auto brightness" in inputs.getValue("max_brightness")["description"] as String)
        assertTrue("screensaver_night says to pick only that switch", "and nothing else" in inputs.getValue("screensaver_night")["description"] as String)
        // A bedside clock stays on all night, so even the idle timeout can be left out.
        for (k in filters.keys) assertEquals("$k is optional", emptyList<Any>(), inputs.getValue(k)["default"])
        assertTrue("night: a condition selector", (inputs.getValue("night")["selector"] as Map<String, Any?>).containsKey("condition"))
        // The panel's own defaults by day, and the old night bracket's values at night.
        assertEquals(listOf(20, 120, 20, 100), listOf("night_idle", "day_idle", "night_brightness", "day_brightness").map { inputs.getValue(it)["default"] })
        val body = l.yaml.readText().substringAfter("\nmode:")
        assertTrue("no entity id in the body", Regex("""entity_id:\s*\[?\s*[a-z_]+\.""").find(body) == null)
        assertTrue("it sets the entities it was given", "entity_id: \"{{ idle_move }}\"" in body && "entity_id: \"{{ brightness_move }}\"" in body &&
            "entity_id: \"{{ look_move }}\"" in body)
        assertTrue("it checks each entity's kind", "state_attr(e, 'device_class') == 'duration'" in body && "state_attr(e, 'unit_of_measurement') == '%'" in body)
    }

    @Test
    fun everyListedFileExistsInItsPanesBlueprintsFolderAndIsAnAutomationBlueprint() {
        for (l in listed) {
            val where = "${RepoFiles.rel(l.paneJson)}: ${l.file}"
            assertTrue("$where: must be blueprints/<name>.yaml", Regex("^blueprints/[a-z0-9-]+\\.yaml$").matches(l.file))
            assertTrue("$where: no such file ${RepoFiles.rel(l.yaml)}", l.yaml.isFile)
            assertTrue("$where: summary is one line", l.summary.isNotBlank() && "\n" !in l.summary)
            val b = blueprintBlock(l.yaml)
            for (k in listOf("name", "description")) assertTrue("$where: blueprint.$k", (b[k] as? String)?.isNotBlank() == true)
            assertEquals("$where: blueprint.domain", "automation", b["domain"])
            @Suppress("UNCHECKED_CAST")
            val inputs = b["input"] as? Map<String, Map<String, Any?>> ?: throw AssertionError("$where: blueprint.input")
            assertTrue("$where: no inputs", inputs.isNotEmpty())
            for ((k, v) in inputs) {
                assertTrue("$where: input $k has a name", (v["name"] as? String)?.isNotBlank() == true)
                assertTrue("$where: input $k has a description", (v["description"] as? String)?.isNotBlank() == true)
                assertTrue("$where: input $k has a selector", v["selector"] is Map<*, *>)
            }
            // Every input is used, and nothing uses an input that isn't declared.
            val used = Regex("""!input ([a-z0-9_]+)""").findAll(l.yaml.readText()).map { it.groupValues[1] }.toSet()
            assertEquals("$where: inputs declared vs used", inputs.keys, used)
        }
    }

    /**
     * Timers in every room (#5424) names the panel's actions and event, knows Do not disturb and Timer sound by their icons
     * when somebody renamed them, and offers the panel's languages. Changing one here without the blueprint breaks it silently.
     */
    @Test
    @Suppress("UNCHECKED_CAST")
    fun timersInEveryRoomUsesWhatThePanelHas() {
        val l = listed.single { it.yaml.name == "timers-in-every-room.yaml" }
        assertEquals("the page the card is on", "assist", l.pane)
        val text = l.yaml.readText()
        val none: () -> Nothing = { error("not called") }
        val timers = TimersPane(
            TimerChimes({ _, _ -> none() }, { none() }, none), ui = {}, wakeScreen = none, screenChanged = none, screenUsed = none, screenOn = none,
        )
        for (action in timers.entities()) assertTrue(action.objectId, "origin.node }}_${action.objectId}\"" in text || "p.node ~ '_${action.objectId}'" in text)
        assertTrue("event_type: ${TimersPane.DISMISSED}\n" in text)
        assertTrue("event_type: ${TimersPane.RINGING}\n" in text)
        assertTrue("event_type: ${ActionReport.EVENT}\n" in text)
        val dnd = NotificationEntities({ _, _, _ -> }, { false }, {}).doNotDisturb
        assertTrue("'_${dnd.objectId}') or state_attr(s, 'icon') == '${dnd.icon}'" in text)
        val assist = RepoFiles.file("panes/assist/src/main/java/dev/glassworks/assist/AssistPane.kt").readText()
        val sound = checkNotNull(Regex("\"timer_sound\", name = \"Timer sound\", \"([^\"]+)\"").find(assist)).groupValues[1]
        assertTrue("'_timer_sound') or state_attr(s, 'icon') == '$sound'" in text)
        val inputs = blueprintBlock(l.yaml)["input"] as Map<String, Map<String, Any?>>
        val options = ((inputs.getValue("language")["selector"] as Map<String, Any?>)["select"] as Map<String, Any?>)["options"] as List<Map<String, String>>
        assertEquals(Languages.all.keys, options.map { it.getValue("value") }.toSet())
        for (o in options) assertTrue("words in ${o["label"]}", "'${o["value"]}': {'name': " in text)
    }

    @Test
    fun everyBlueprintFileIsListedAndItsFileNameIsUniqueInTheRepo() {
        val files = RepoFiles.modules.flatMap { m -> File(m, "blueprints").listFiles().orEmpty().filter { it.isFile }.toList() }
        assertTrue("found no blueprints/ files: $files", files.size >= listed.size)
        val unlisted = files.map(RepoFiles::rel) - listed.map { RepoFiles.rel(it.yaml) }.toSet()
        assertTrue("files in a blueprints/ folder that no pane.json lists: $unlisted", unlisted.isEmpty())
        val twice = files.groupBy { it.name }.filterValues { it.size > 1 }.mapValues { (_, v) -> v.map(RepoFiles::rel) }
        assertTrue("blueprint file names used twice (Home Assistant drops the folder): $twice", twice.isEmpty())
        val outside = repo.walkTopDown().onEnter { it.name !in setOf(".git", "node_modules", "build", ".gradle") }
            .filter { it.isFile && it.extension == "yaml" && "blueprint:" in it.readText() && it.parentFile.name != "blueprints" }
            .map(RepoFiles::rel).toList()
        assertTrue("blueprints outside a pane's blueprints/ folder: $outside", outside.isEmpty())
    }

    @Test
    fun theAppsAssetMatchesTheFiles() {
        val want = asset()
        val file = File(RepoFiles.root, "core/src/main/assets/${Blueprint.ASSET}")
        if (System.getProperty("s1.regenGolden") == "true") {
            file.writeText(want)
            return
        }
        assertEquals("${RepoFiles.rel(file)} is stale: write it again (see the class KDoc)", want, file.readText())
        assertEquals(listed.size, Blueprint.parse(file.readText()).size)
    }
}
