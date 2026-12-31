/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.CardTapStep
import dev.glassworks.engine.vitro.cards.withEntityVariable
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import org.json.JSONObject
import java.io.File
import java.util.zip.CRC32

/**
 * The parity harness's inputs (#793): the panels it renders at, the corpus of cases, and the references Home
 * Assistant's own frontend drew for them (tools/vitro-parity/capture.mjs). See tools/vitro-parity/README.md.
 *
 * A corpus root holds `corpus/<case>.json`, `refs/<frame>/<case>.png|.json`, `refs/shared.json`, `assets/` (images the
 * fixture server hands Vitro), `baseline.json` (known drift) and, for a local corpus, `dashboards/<url_path>.json`.
 */
object ParityFiles {
    /** The committed corpus: synthetic card configs on harmless entities. CI runs it. */
    val committed: File get() = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")

    /** A local corpus (real dashboards), from -PvitroParityLocal=<dir>. Never committed. */
    val local: File? get() = System.getProperty("vitro.parity.local")?.takeIf { it.isNotBlank() }?.let(::File)

    /** Where the report goes: -PvitroParityOut=<dir>, else the module's build/reports/vitro-parity. */
    val out: File get() = System.getProperty("vitro.parity.out")?.takeIf { it.isNotBlank() }?.let(::File)
        ?: File(RepoFiles.root, "engines/engine-vitro/build/reports/vitro-parity")

    /** Collect mode (-PvitroParityCollect=true): render only, and write the templates Vitro asks for. */
    val collect: Boolean get() = System.getProperty("vitro.parity.collect") == "true"

    /** -PvitroParityUpdateBaseline=true: rewrite baseline.json with the drift found now. */
    val updateBaseline: Boolean get() = System.getProperty("vitro.parity.updateBaseline") == "true"

    /**
     * -PvitroParityRouteAuto=true: a case goes where the compat rule sends it, whatever its `route` says (a generated
     * corpus whose configs nobody routed by hand). A case Vitro hands off is then checked for nothing but that.
     */
    val routeAuto: Boolean get() = System.getProperty("vitro.parity.routeAuto") == "true"

    /** -PvitroParityCases=a,b (globs too: `s-tile-*`) and -PvitroParityFrames=s1: run part of the corpus. */
    val onlyCases: Set<String>? get() = System.getProperty("vitro.parity.cases")?.takeIf { it.isNotBlank() }
        ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.also { require(it.isNotEmpty()) { "-PvitroParityCases names no case" } }
    val onlyFrames: Set<String>? get() = System.getProperty("vitro.parity.frames")?.takeIf { it.isNotBlank() }?.split(',')?.toSet()

    /**
     * Whether -PvitroParityCases selects [id]: every case without it, else an entry that names it or a glob that matches
     * it (`s-tile-*`, a subset of a generated sweep).
     */
    fun asked(id: String): Boolean = onlyCases?.any { matches(it, id) } ?: true

    /** Whether the harness and the TalkBack walk draw [id]: [asked] for, and not left out ([skipCases]). */
    fun selects(id: String): Boolean = asked(id) && skipCases.none { matches(it, id) }

    /**
     * How many shards CI's vitro-parity-generated draws the generated cases in, each a test class of its own
     * (ParityShards.kt), so that Gradle's test processes draw them side by side. One process a shard: maxParallelForks
     * on a 4-core runner.
     */
    const val SHARDS = 3

    /**
     * The shard of n a case falls in: the CRC-32 of its id's UTF-8 bytes, mod n (Python's `zlib.crc32(id.encode()) % n`).
     * It depends on the id alone, so a new case never moves another to a different shard, and each case is in exactly one.
     */
    fun shardOf(id: String, n: Int): Int {
        require(n >= 1) { "a shard count of $n" }
        return (CRC32().apply { update(id.toByteArray(Charsets.UTF_8)) }.value % n).toInt()
    }

    /** Whether [id] is in [shard] of [SHARDS]. Without a shard (null), every case is. */
    fun inShard(id: String, shard: Int?): Boolean = shard == null || shardOf(id, SHARDS) == shard

    /**
     * -PvitroParitySkip=s-*,x-*: cases left out of this run (globs too). CI's app-tests leaves the generated cases to a job
     * of their own, beside it, so neither runs past its time.
     */
    val skipCases: Set<String> get() = System.getProperty("vitro.parity.skip")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    fun matches(entry: String, id: String): Boolean =
        if ('*' in entry) Regex(entry.split('*').joinToString(".*") { Regex.escape(it) }).matches(id) else entry == id

    /**
     * What's wrong with a selection: each requested case (or glob) matching none of [caseIds] and each requested frame
     * id not in [frameIds]. A typo would otherwise select nothing, and a run that compares nothing passes.
     */
    fun unknownSelections(cases: Set<String>?, caseIds: Set<String>, frames: Set<String>?, frameIds: Set<String>): List<String> =
        cases.orEmpty().filter { c -> caseIds.none { matches(c, it) } }.map { "no case \"$it\" in any corpus (vitroParityCases)" } +
            frames.orEmpty().filter { it !in frameIds }.map { "no frame \"$it\" in frames.json (vitroParityFrames); known: ${frameIds.sorted().joinToString()}" }
}

/**
 * One panel: CSS size and density. The same numbers drive Chromium and Robolectric's qualifiers. [memTotalKb] is the
 * RAM the panel reports, which picks Vitro's card layers as on the panel (0: not known, the low-RAM rule).
 */
data class ParityFrame(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val density: Float,
    val qualifiers: String,
    val memTotalKb: Long = 0,
) {
    val pxWidth: Int get() = Math.round(width * density)
    val pxHeight: Int get() = Math.round(height * density)

    companion object {
        fun load(): List<ParityFrame> {
            val arr = JSONObject(File(ParityFiles.committed, "frames.json").readText()).getJSONArray("frames")
            return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                ParityFrame(it.getString("id"), it.getString("name"), it.getInt("width"), it.getInt("height"),
                    it.getDouble("density").toFloat(), it.getString("qualifiers"), it.optLong("memTotalKb", 0))
            }
        }
    }
}

/**
 * How far a case may drift before it counts. The host harness judges structure only: the card's bounds, its texts'
 * sizes and the texts it shows. How the card looks is the device run's to judge (DeviceParityReportTest), on Android:
 * desktop Chromium against Robolectric can't tell a Vitro bug from how two hosts rasterize.
 *
 * [bounds] is 3 CSS px (2 before #3086): the host's references are Chromium's, and a dialog of many lines drifts by
 * Chromium's per-line rounding, which isn't GeckoView's (Chromium rounds a line's descent to the nearest pixel,
 * GeckoView rounds it up). The device run judges what a panel draws, with its own limits.
 */
data class Threshold(val bounds: Double = 3.0, val font: Double = 1.0, val missingText: Int = 0, val extraText: Int = 0) {
    companion object {
        fun parse(o: JSONObject?): Threshold {
            val d = Threshold()
            if (o == null) return d
            require(!o.has("pixel") && !o.has("region")) { "a case's threshold can't set pixel or region: the host harness judges structure only" }
            return Threshold(o.optDouble("bounds", d.bounds), o.optDouble("font", d.font), o.optInt("missingText", d.missingText), o.optInt("extraText", d.extraText))
        }
    }
}

/** A rectangle in CSS px. [corners] runs clockwise from top left for a badge or each card of a panel row. */
data class CssRect(val x: Double, val y: Double, val w: Double, val h: Double, val corners: List<Double>? = null) {
    val right get() = x + w
    val bottom get() = y + h

    /** The largest difference of a corner's radius to [other]'s; 0 where a side says none, which [cornersOnOneSide] is for. */
    fun cornersOff(other: CssRect): Double = cornersOff(corners, other.corners)

    companion object {
        /** A slot's `corners`, as the page or the dump says them. */
        fun cornersOf(slot: JSONObject): List<Double>? = slot.optJSONArray("corners")?.let { a -> List(a.length()) { a.getDouble(it) } }

        fun cornersOff(a: List<Double>?, b: List<Double>?): Double =
            if (a == null || b == null) 0.0 else a.zip(b) { x, y -> kotlin.math.abs(x - y) }.max()

        /**
         * Which slots' corners one side alone says, in words; null for none. A badge's both do, unless
         * a reader lost them: the page's finds them by HA's own names (`ha-badge`, `.badge`), which a release can change (#2225).
         */
        fun cornersOnOneSide(ha: List<List<Double>?>, vitro: List<List<Double>?>): String? {
            for ((a, b) in ha.zip(vitro)) {
                if (a != null && b != null && a.size != b.size) return "HA says ${a.size} corners, Vitro ${b.size}"
            }
            fun missing(a: List<List<Double>?>, b: List<List<Double>?>) = a.zip(b).count { (x, y) -> x != null && y == null }
            return listOfNotNull(
                missing(ha, vitro).takeIf { it > 0 }?.let { "only HA says the corners of $it slot(s)" },
                missing(vitro, ha).takeIf { it > 0 }?.let { "only Vitro says the corners of $it slot(s): the page's reader didn't find HA's" },
            ).joinToString("; ").ifEmpty { null }
        }

        fun of(o: JSONObject) = CssRect(o.optDouble("x"), o.optDouble("y"), o.optDouble("w", o.optDouble("width")), o.optDouble("h", o.optDouble("height")), cornersOf(o))

        /**
         * [of] for a reference's rectangles, read inside the per-case handler: a missing coordinate (NaN) would pass
         * every threshold check (`NaN > t` is false) and then break the report's JSON for every case.
         */
        fun finite(o: JSONObject, what: String): CssRect {
            val r = of(o)
            require(r.x.isFinite() && r.y.isFinite() && r.w.isFinite() && r.h.isFinite()) { "reference $what has a missing or invalid x, y, w or h" }
            return r
        }
    }
}

/**
 * One corpus case: a single card (shown alone in a one-section sections view, like the HA side's `vitro-harness`
 * dashboard), or a real dashboard view (local corpus only).
 */
data class ParityCase(
    val id: String,
    val title: String,
    val card: JSONObject?,
    val dashboard: String?,
    val view: String?,
    val frames: Set<String>?,
    val dark: Boolean,
    val theme: String?,
    val span: Int,
    val threshold: Threshold,
    /**
     * Regions (CSS px, relative to the card) left out of the pixel diff, each with a reason. A negative `x` counts from
     * the card's right edge (`-104`: 104 px in from it), for a region that sits at the right of a slot as wide as the
     * panel (a bottom sheet) on one frame and narrower on another.
     */
    val masks: List<Pair<CssRect, String>>,
    /**
     * Lovelace resources the case's page loads (`type: css`, and `module` in a case for the device alone), each a file of the corpus's `fixtures/` folder at
     * [FIXTURE_PREFIX]: HA's page gets them from the capture (it never writes a resource to HA), Vitro from the
     * fixture server.
     */
    val resources: List<LovelaceResource> = emptyList(),
    /** `card_tap`: where a finger taps the card once it has drawn, before the picture (tools/vitro-parity/lib/cardtap.mjs). */
    val cardTap: CardTapStep? = null,
    /** `card_zoom`: every chart of the card, or of its More Info's history, shows 40 to 60 % of its time ([CardZoomStep]). */
    val cardZoom: Boolean = false,
    /** A whole view (`view_config`), for the view layouts: drawn as written, and compared slot by slot and as a page. */
    val viewConfig: JSONObject? = null,
    /**
     * `more_info`: an entity whose More Info dialog opens over the card's view (#885), or over the case's [viewConfig]
     * when it has no card (an empty view keeps the dashboard out of the 8 px around the dialog, #3056). The one slot
     * compared is the dialog's surface (HA's `<dialog>`, Vitro's sheet), and its texts are the dialog's own.
     */
    val moreInfo: String? = null,
    /** A home with an explicit list of loaded integrations, as returned by get_config. */
    val components: JSONArray? = null,
    /**
     * `more_info_clean_areas` (#1907): the vacuum's dialog opens its clean-areas view ("Cleaning · By area"), and the
     * areas listed (area ids) are picked in that order; an empty list opens it with none picked.
     */
    val moreInfoCleanAreas: List<String>? = null,
    /** Switch the light group to color mode and wait for its member scrubbers (#1899). */
    val moreInfoLightColor: Boolean = false,
    /**
     * `more_info_camera_talk` (#2880): the two-way camera's dialog shows its Talk row in this microphone state (`off`,
     * `connecting` or `on`, [dev.glassworks.engine.vitro.device.CameraTalkProbe]) on a WebRTC stream, as HA's dialog is
     * sent `ha-camera-player`'s events. Both sides still play the fake's HLS, and no microphone opens.
     */
    val moreInfoCameraTalk: String? = null,
    /**
     * A two-way camera's case (its fixture's `camera_capabilities`, #2880), with a Talk step or not: Vitro gets a WebRTC
     * player that can talk and never plays ([dev.glassworks.engine.vitro.device.CameraTalkProbe]), as a panel with
     * engine-vitro-webrtc has, so it keeps the dialog as HA's does.
     */
    val cameraCanTalk: Boolean = false,
    /**
     * `more_info_handoff` (#1908): Vitro hands this More Info to HA's own dialog ([dev.glassworks.engine.vitro.cards.MoreInfoRoute]),
     * at open or once an answer it waits for comes (a camera's capabilities), so it draws no sheet. The host checks
     * that it hands off, and a sheet drawn instead fails the case, as the device's HandoffProbe fails it there; the
     * device run compares HA's dialog in Vitro's frontend tab with GeckoView's.
     */
    val moreInfoHandoff: Boolean = false,
    /**
     * `route`: where the strict compat rule sends the case's card ([ParityRoute]): `native` (the default), `island`
     * (a custom card the island draws when its script is a Lovelace resource; without one, the native card is what's
     * compared) or `frontend` (its view opens in HA's frontend, so there is nothing of Vitro's to compare).
     */
    val route: String = ParityRoute.NATIVE,
    /**
     * `compare`: `render` (the default) compares Vitro's drawing with HA's; `route` checks only where the compat rule
     * sends the card. The branch sweep (tools/vitro-parity/sweep.py) sets it on its island cases: the committed corpus
     * loads no card scripts, so Vitro would draw its native card there, not the island the panel shows.
     */
    val compareRouteOnly: Boolean = false,
    val panelWords: PanelWords? = null,
    /**
     * `islands: true`: the case's island cards are drawn for real (ParityIslands): every pinned card's script is a
     * Lovelace resource, and Chromium draws each island page, laid over Vitro's render. Needs GW_VITRO_ISLAND_E2E=1
     * (CI's vitro-parity-generated job) or -PvitroParityIslands=true; without it the case is reported as not drawn.
     */
    val islands: Boolean = false,
    /**
     * `before`: a state change, for what a card must undo when its entity changes (a badge that has to go, controls
     * that come back). `{"states": {"light.x": {"state": "unavailable", "attributes": {...}}, "sensor.y": null}}`: Vitro
     * draws the case with these first (`null`: the entity doesn't exist yet), then with the reference's states, and the
     * second drawing is compared. HA's reference is the final state as usual: HA's cards draw a state the same whatever
     * came before it, so capture.mjs ignores the key.
     */
    val before: JSONObject? = null,
    /**
     * `button_card_templates`: the dashboard's custom:button-card templates, for a case whose button-card names them
     * (`template:`). They sit at the top of the dashboard, as in a real one: Vitro merges them when it parses the
     * dashboard ([dev.glassworks.engine.vitro.cards.ButtonCardTemplates.expandDashboard]), and HA's button-card reads
     * them from the dashboard capture.mjs saves, where every case's templates are merged (a name two cases define
     * differently fails the capture).
     */
    val buttonCardTemplates: JSONObject? = null,
    /**
     * `panel`: a page of HA's frontend that isn't a dashboard, by its URL path and query (`/history?entity_id=…&
     * start_date=…&end_date=…`, HA's History panel, #1736), captured and compared as a whole page. Its route is
     * `native` where Vitro draws the panel at the frame's width, else `frontend` ([ParityRoute.of]).
     */
    val panel: String? = null,
    /**
     * `panel_action` (#1736): a step after the panel's page settles, as a user takes it. `add_target`: the History
     * panel's sources pane opens its add-target picker. Type, Integrations and Activity Causes open lists.
     * filter_types_scrolled also scrolls Type to the bottom. `zoom` shows 40 to 60 % of the History panel's charts. [panelSearch] (`panel_search`) is then typed into its search.
     */
    val panelAction: String? = null,
    val panelSearch: String? = null,
    val recorder: JSONObject? = null,
    /** What the case's page has in `localStorage`, by key: HA's web UI's own settings on the panel. */
    val storage: JSONObject? = null,
    /** What the card's energy period is compared with once it's drawn (`previous` or `yoy`), as the energy date picker does. */
    val energyCompare: String? = null,
    /** Frontend cases have no image to compare, but their entities still have native More Info sheets to walk. */
    val frontendFixture: JSONObject? = null,
    /** Steps and inputs for a device-only screen. No host recording exists for these cases. */
    val device: DeviceFixture? = null,
    /** The release the device harness serves for this case, or the default pin. */
    val haRelease: String? = null,
    /**
     * The case's own theme variables (`theme_vars`, #3438), HA's theme format: over its [theme]'s, as a theme named
     * after the case ([viewTheme], [themesFor]). capture.mjs has the fake HA serve the same theme while it captures the
     * case (lib/batches.mjs caseTheme), so the shared themes stay as they are.
     */
    val themeVars: JSONObject? = null,
) {
    /** This case with its own fixture's states and display data to draw from, for a render without a reference ([frontendFixture]). */
    fun withFixture(root: File): ParityCase = if (frontendFixture != null) this else copy(
        frontendFixture = File(root, "corpus/$id.json").takeIf(File::isFile)?.let { JSONObject(it.readText()).optJSONObject("fixture") },
    )

    /** The theme the case's view names: its own when it has [themeVars] (lib/batches.mjs viewThemeOf), else [theme]. */
    val viewTheme: String? get() = if (themeVars != null) "$CASE_THEME_PREFIX$id" else theme

    /**
     * HA's themes ([shared]: `frontend/get_themes`' answer, refs/shared.json) with the case's own added, as the fake HA
     * answered while it was captured: [themeVars] over its [theme]'s variables (HA's default with none). A copy; the
     * shared themes themselves are [shared] as given, for a case with none.
     */
    fun themesFor(shared: JSONObject): JSONObject {
        val own = themeVars ?: return shared
        val out = JSONObject(shared.toString())
        val all = out.optJSONObject("themes") ?: JSONObject().also { out.put("themes", it) }
        val base = theme ?: viewConfig?.optString("theme")?.ifBlank { null }
        val vars = base?.let { all.optJSONObject(it) }?.let { JSONObject(it.toString()) } ?: JSONObject()
        for (k in own.keys()) vars.put(k, own.get(k))
        all.put("$CASE_THEME_PREFIX$id", vars)
        return out
    }

    /** Mount with the same saved selections for route classification and rendering. */
    fun recorderQuery(now: Long): HistoryQuery {
        val items = JSONObject()
        recorder?.let { saved -> saved.keys().forEach { items.put(it, saved.get(it).toString()) } }
        return RecorderPreferences.parse(items).applyTo(HistoryQuery.of(requireNotNull(panel), now))
    }

    fun runsOn(frame: ParityFrame) = frames == null || frame.id in frames

    /** The frame ids this case lists that aren't in frames.json: a typo ("sl") would otherwise skip the case. */
    fun unknownFrames(frameIds: Set<String>): List<String> = frames.orEmpty().filter { it !in frameIds }.sorted()

    /** The Lovelace dashboard Vitro renders: the same one-card view capture.mjs saves to `vitro-harness`. */
    fun dashboardJson(root: File): JSONObject {
        require(panel == null) { "$id: a panel case ($panel) has no dashboard" }
        if (dashboard != null) return JSONObject(File(root, "dashboards/$dashboard.json").readText())
        val out = JSONObject().put("title", "Vitro harness")
        buttonCardTemplates?.let { out.put("button_card_templates", JSONObject(it.toString())) }
        if (viewConfig != null) {
            val view = JSONObject(viewConfig.toString()).put("title", id).put("path", id)
            viewTheme?.let { view.put("theme", it) }
            return out.put("views", JSONArray().put(view))
        }
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(JSONObject(card!!.toString())))
        if (span > 1) section.put("column_span", span)
        val view = JSONObject().put("title", id).put("path", id).put("type", "sections").put("max_columns", span)
            .put("sections", JSONArray().put(section))
        viewTheme?.let { view.put("theme", it) }
        return out.put("views", JSONArray().put(view))
    }

    companion object {
        /** Where a case's own theme is named, its id after it: lib/batches.mjs CASE_THEME_PREFIX. */
        const val CASE_THEME_PREFIX = "Parity case "

        fun loadAll(root: File): List<ParityCase> {
            val dir = File(root, "corpus")
            val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
            return files.map { f -> parse(f.name.removeSuffix(".json"), JSONObject(f.readText())) }
        }

        fun parse(id: String, o: JSONObject): ParityCase {
            val frames = o.optJSONArray("frames")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
            val masks = o.optJSONArray("masks")?.let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { CssRect.of(it) to it.optString("why", "volatile") }
            }.orEmpty()
            return ParityCase(
                id = id,
                title = o.optString("title", id),
                card = o.optJSONObject("card"),
                dashboard = o.optString("dashboard").ifBlank { null },
                viewConfig = o.optJSONObject("view_config").also {
                    // `"view_config": null` is no view: it would quietly make the case a card case.
                    require(it != null || !o.has("view_config")) { "$id: `view_config` is a view object, not ${o.opt("view_config")}" }
                },
                moreInfo = o.optString("more_info").ifBlank { null }?.also {
                    require(o.optJSONObject("card") != null || o.optJSONObject("view_config") != null) {
                        "$id: `more_info` opens over a card's view or a `view_config`: the case needs one"
                    }
                },
                moreInfoLightColor = o.optBoolean("more_info_light_color").also {
                    require(!it || o.optString("more_info").startsWith("light.")) { "$id: color mode needs a light dialog" }
                },
                moreInfoHandoff = o.optBoolean("more_info_handoff").also {
                    require(!it || o.has("more_info")) { "$id: `more_info_handoff` hands a More Info dialog off: the case needs `more_info`" }
                    // As the device runner refuses them (batches.mjs): each works the dialog, which a hand-off doesn't draw.
                    require(!it || listOf("more_info_light_color", "more_info_clean_areas", "more_info_tab", "more_info_camera_talk").none(o::has)) {
                        "$id: a hand-off has no sheet of Vitro's to work (`more_info_light_color`, `more_info_clean_areas`, `more_info_tab`, `more_info_camera_talk`)"
                    }
                },
                components = o.optJSONObject("fixture")?.optJSONArray("components"),
                cameraCanTalk = o.optJSONObject("fixture")?.optJSONObject("camera_capabilities")?.let { caps ->
                    caps.keys().asSequence().any { caps.optJSONObject(it)?.optBoolean("two_way_audio") == true }
                } == true,
                moreInfoCameraTalk = o.optString("more_info_camera_talk").ifBlank { null }?.also {
                    require(o.optString("more_info").startsWith("camera.")) { "$id: `more_info_camera_talk` works a camera's dialog: the case needs a camera's `more_info`" }
                    require(it in dev.glassworks.engine.vitro.device.CameraTalkProbe.STATES) {
                        "$id: `more_info_camera_talk` is one of ${dev.glassworks.engine.vitro.device.CameraTalkProbe.STATES}, not $it"
                    }
                },
                moreInfoCleanAreas = o.optJSONArray("more_info_clean_areas")?.let { a ->
                    require(o.has("more_info")) { "$id: `more_info_clean_areas` opens a More Info dialog's view: the case needs `more_info`" }
                    (0 until a.length()).map { a.getString(it) }
                },
                view = o.optString("view").ifBlank { null },
                before = o.optJSONObject("before")?.also { b ->
                    require(b.optJSONObject("states") != null) { "$id: `before` needs `states`" }
                },
                route = o.optString("route", ParityRoute.NATIVE).also {
                    require(it in ParityRoute.ALL) { "$id: `route` is one of ${ParityRoute.ALL}, not $it" }
                },
                haRelease = o.opt("ha") as? String,
                frontendFixture = o.optJSONObject("fixture")?.takeIf { frames?.isEmpty() == true || o.optString("route") == ParityRoute.FRONTEND },
                device = if (frames?.isEmpty() == true) DeviceFixture(o) else null,
                themeVars = if (!o.has("theme_vars") || o.isNull("theme_vars")) {
                    null
                } else {
                    val vars = o.opt("theme_vars") as? JSONObject
                        ?: throw IllegalArgumentException("$id: `theme_vars` is an object of theme variables")
                    require(vars.length() > 0) { "$id: `theme_vars` is an object of theme variables" }
                    require(o.optJSONObject("card") != null || o.optJSONObject("view_config") != null) { "$id: `theme_vars` is for a card or view case; a dashboard or panel picks its own theme" }
                    for (k in vars.keys()) {
                        require(!k.startsWith("--") && vars.opt(k) is String) {
                            "$id: theme variable $k is written as HA's themes write it: no leading --, a string value"
                        }
                    }
                    vars
                },
                compareRouteOnly = when (val c = o.optString("compare", "render")) {
                    "render" -> false
                    "route" -> true.also {
                        require(o.optString("route", ParityRoute.NATIVE) != ParityRoute.NATIVE) { "$id: `compare: route` is for a case Vitro hands off (route island or frontend)" }
                        // a real dashboard's view has no route the harness works out (ParityRoute.of): nothing to check
                        require(o.optString("dashboard").isBlank()) { "$id: `compare: route` needs a card or a view_config, not a dashboard" }
                    }
                    else -> throw IllegalArgumentException("$id: `compare` is render or route, not $c")
                },
                panelWords = PanelWords.of(id, o),
                islands = o.optBoolean("islands", false),
                panel = o.optString("panel").ifBlank { null }?.also { p ->
                    require(p.startsWith("/")) { "$id: `panel` is a path on HA (`/history?…`), not $p" }
                    require(!o.has("card") && !o.has("view_config") && o.optString("dashboard").isBlank()) {
                        "$id: a `panel` case is a page of its own: no card, view_config or dashboard"
                    }
                    require(o.optString("route") in setOf(ParityRoute.FRONTEND, ParityRoute.NATIVE)) { "$id: a `panel` case is `route: native` where Vitro draws it, else `frontend`" }
                    require(o.optString("compare", "render") == "render") { "$id: a `panel` case is compared as HA draws it: no `compare: route`" }
                },
                panelAction = o.optString("panel_action").ifBlank { null }?.also { a ->
                    require(o.has("panel")) { "$id: `panel_action` is a step on a panel's page: the case needs `panel`" }
                    require(a in setOf("add_target", "filter_types", "filter_types_scrolled", "filter_integrations", "filter_causes", "zoom")) { "$id: unknown panel action $a" }
                    if (a == "zoom") require(o.getString("panel").substringBefore('?') == "/history") { "$id: only History's charts zoom" }
                    if (a == "filter_causes") require(o.getString("panel").substringBefore('?') == "/logbook") {
                        "$id: only Activity has a Causes list"
                    }
                },
                recorder = o.optJSONObject("recorder"),
                storage = o.optJSONObject("storage"),
                energyCompare = o.optString("energy_compare").ifBlank { null }?.also {
                    require(it == "previous" || it == "yoy") { "$id: `energy_compare` is previous or yoy, not $it" }
                    require(o.optJSONObject("card")?.optString("collection_key")?.startsWith("energy_") == true) { "$id: `energy_compare` is for a card with a `collection_key`" }
                },
                panelSearch = o.optString("panel_search").ifBlank { null }?.also {
                    require(o.optString("panel_action") in setOf("add_target", "filter_types", "filter_types_scrolled", "filter_integrations")) { "$id: panel search needs a picker or filter" }
                },
                buttonCardTemplates = o.optJSONObject("button_card_templates")?.also {
                    require(o.optString("dashboard").isBlank()) { "$id: `button_card_templates` is for a card or a view_config; a dashboard has its own" }
                },
                cardTap = o.optJSONObject("card_tap")?.let(CardTapStep::of),
                cardZoom = o.optBoolean("card_zoom", false),
                frames = frames,
                dark = o.optBoolean("dark", true),
                theme = o.optString("theme").ifBlank { null },
                span = o.optInt("span", 1),
                threshold = Threshold.parse(o.optJSONObject("threshold")),
                masks = masks,
                resources = o.optJSONArray("resources")?.let { a ->
                    (0 until a.length()).map { a.getJSONObject(it) }.map { r ->
                        val url = r.getString("url")
                        val rest = url.removePrefix(FIXTURE_PREFIX)
                        val plain = rest.isNotEmpty() && '%' !in rest && '\\' !in rest && rest.split('/').none { it.isEmpty() || it == "." || it == ".." }
                        // The device's run alone loads a script: its page is the fake HA's.
                        val type = r.optString("type")
                        val module = type == "module" && url.endsWith(".js") && o.optJSONArray("frames")?.length() == 0
                        require((type == "css" || module) && url.startsWith(FIXTURE_PREFIX) && plain) {
                            "$id: a resource is a `type: css` file, or with no frames a `type: module` script, under $FIXTURE_PREFIX (corpus fixtures/), not $url"
                        }
                        LovelaceResource(url = url, type = type)
                    }
                }.orEmpty(),
            )
        }

        /** Where a case's fixture resources live on HA's origin: a path HA doesn't serve, answered by the capture. */
        const val FIXTURE_PREFIX = "/local/vitro-harness-fixtures/"
    }
}

/**
 * Where Vitro routes a committed case's card, as a panel would with every community card's script a Lovelace resource
 * (the strict compat rule: [dev.glassworks.engine.vitro.compat.NativeOptions]).
 */
object ParityRoute {
    const val NATIVE = "native"
    const val ISLAND = "island"
    const val FRONTEND = "frontend"
    val ALL = setOf(NATIVE, ISLAND, FRONTEND)

    /** The route of [case]'s view (its first card for `island`), and why; null for a local case of a real dashboard. */
    fun of(case: ParityCase, root: java.io.File, frame: ParityFrame? = null): Pair<String, String?>? {
        if (case.dashboard != null) return null
        // A page of HA's frontend that isn't a dashboard (#1736): native where Vitro draws it at the frame's width
        // (NativePanels), else HA's frontend's.
        case.panel?.let { url ->
            ParityStrategy.energyRoute(case, root, url)?.let { return it }
            // Without a frame (the route dump), use the case's narrowest frame.
            val width = frame?.width ?: case.frames?.let { ids -> ParityFrame.load().filter { it.id in ids }.minOfOrNull { it.width } }
            val now = frame?.let { ParityReference.find(root, it, case)?.now } ?: dev.glassworks.engine.vitro.VitroClock.now()
            val why = if (url.substringBefore('?') in listOf("/todo", "/calendar") || url.startsWith("/media-browser/")) {
                dev.glassworks.engine.vitro.panels.NativePanels.frontendReason(url, width?.toFloat() ?: Float.MAX_VALUE)
            } else dev.glassworks.engine.vitro.panels.NativePanels.frontendReason(case.recorderQuery(now), width?.toFloat() ?: Float.MAX_VALUE)
            return if (why == null) NATIVE to null else FRONTEND to "HA's ${url.removePrefix("/").substringBefore('?')} panel: $why"
        }
        // A view HA's `original-states` strategy generates is routed as Vitro generates it (ParityStrategy).
        val ref = frame?.let { ParityReference.find(root, it, case) }
        val dashboard = dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(ParityStrategy.expand(case.dashboardJson(root), case, root, ref))
        val view = dashboard.views.single()
        view.webFallbackReason?.let { return FRONTEND to it }
        // The first card the view builds in an island, at any depth, as the view builds its containers' children.
        fun island(card: dev.glassworks.engine.vitro.model.CardConfig): dev.glassworks.engine.vitro.model.CardConfig? =
            if (card.inIsland(dev.glassworks.engine.vitro.compat.IslandScripts.ANY)) card
            else dev.glassworks.engine.vitro.model.CardRouter.producedCards(card).firstNotNullOfOrNull { island(it.value) }
        val found = dev.glassworks.engine.vitro.model.CardRouter.viewRoots(view).firstNotNullOfOrNull { island(it.card) }
        return if (found != null) ISLAND to found.compat.reasons.firstOrNull() else NATIVE to null
    }
}

/** A text run HA drew: where (CSS px, relative to its card slot), and in what font. */
data class RefText(
    val slot: Int, val text: String, val box: CssRect, val size: Double, val weight: Int, val transform: String,
    /**
     * HA cuts this text itself across (overflow, an ellipsis): null in references taken before the capture recorded it.
     * A text cut vertically isn't: its lines that show are [shown].
     */
    val clipped: Boolean? = null,
    /**
     * Where each later line of HA's wrapped text starts, as offsets into its whitespace-collapsed text (#2589): null for
     * one line, and in a reference at a text revision before [ParityReference.TEXT_REV_BREAKS].
     */
    val breaks: List<Int>? = null,
    /** HA's line height for a wrapped text (CSS px), recorded with [breaks] (#2589): null where they are. */
    val lh: Double? = null,
    /**
     * How many of a wrapped text's lines show where an ancestor cuts it from below (a line clamp, a max-height that hides
     * its overflow; #2987): counted from its first line, any an ancestor hides from above too, to its last that shows.
     * [box], [breaks] and [lh] stay the whole text's. Null where its last line shows, and in a reference at a text
     * revision before [ParityReference.TEXT_REV_SHOWN], where it isn't known.
     */
    val shown: Int? = null,
    /**
     * Where a line clamp's ellipsis cuts HA's last line that shows, with [shown] (#2997), or on a one-line text HA cuts
     * across ([clipped], #3013): an offset into its whitespace-collapsed text, in UTF-16 units, after the last character
     * the ellipsis leaves showing. Null where no ellipsis cuts it (a max-height or an overflow clip draws none), and in a
     * reference at a text revision before [ParityReference.TEXT_REV_CUT] (a clamp) or
     * [ParityReference.TEXT_REV_ONE_LINE_CUT] (one line), where it isn't known.
     */
    val cut: Int? = null,
    /** Nearest vertical scrollport in slot coordinates, when the capture saw the text scroll with it. */
    val scroll: CssRect? = null,
    /** HA's CSS text color (`rgb(...)` / `rgba(...)`), when recorded by capture.mjs (#3608). */
    val color: String? = null,
)

/** What capture.mjs recorded for one case on one frame. */
class ParityReference(val png: File, val json: JSONObject) {
    val now: Long get() = json.getLong("now")
    val clip: CssRect get() = CssRect.finite(json.getJSONObject("clip"), "clip")
    val stable: Boolean get() = json.optBoolean("stable", true)

    /**
     * Its text records' revision (#2589): at [TEXT_REV_BREAKS] each wrapped text records its line starts
     * ([RefText.breaks]) and HA's line height ([RefText.lh]); one taken before (no `textRev`) is revision 1, with only
     * its texts' heights.
     */
    val textRev: Int get() = json.optInt("textRev", 1)
    val states: JSONObject get() = json.optJSONObject("states") ?: JSONObject()

    /** A transition case's states before its change (`transition` in the case): what the card drew first. */
    val statesBefore: JSONObject? get() = json.optJSONObject("statesBefore")

    /** A transition case: the controls HA's card shows after the change, and how many it leaves enabled. */
    val controls: JSONObject? get() = json.optJSONObject("controls")

    /** Image paths HA's page asked for and didn't get (written by the capture only when there are some). */
    val imagesHaMissing: Set<String> get() = json.optJSONArray("imagesHaMissing")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()

    /**
     * The history and statistics calls HA's page made for the case's graphs, with what came back (`request`, then
     * `result` or `error`, and a subscription's `events`): written by the capture only when there are some.
     */
    val ws: JSONArray? get() = json.optJSONArray("ws")

    /** What HaDisplay held for the case's entities (registry entries, device names, icons, state labels), or null. */
    val display: JSONObject? get() = json.optJSONObject("display")
    val slots: List<CssRect> get() = json.getJSONArray("slots").let { a -> (0 until a.length()).map { CssRect.finite(a.getJSONObject(it), "slot $it") } }
    val slotTypes: List<String> get() = json.getJSONArray("slots").let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("type") } }

    /** Template string -> what HA rendered for it when the reference was taken. */
    val templates: Map<String, String> get() {
        val o = json.optJSONObject("templates") ?: return emptyMap()
        return o.keys().asSequence().mapNotNull { k -> o.getJSONObject(k).optString("result", null)?.let { k to it } }.toMap()
    }

    /**
     * The HA text runs. Read inside the per-case check, and checked like the slots: a run without a finite size or
     * rectangle fails its case, not the report of every case (NaN can't go into report.json).
     *
     * A run that only touches its slot (it overlaps it by 1 px or less) is the card next to it's: references taken
     * before capture.mjs asked for more than that kept such a run under both slots (the tablet's dense Mushroom view:
     * an ellipsized name whose box ends 0.11 px past the next card's left edge), and Vitro's card never shows it.
     */
    val texts: List<RefText> get() {
        // A reference without readable slots fails on them where the slots are checked, not here.
        val slotRects = runCatching { slots }.getOrDefault(emptyList())
        return json.optJSONArray("texts")?.let { a ->
            (0 until a.length()).map { i -> i to a.getJSONObject(i) }.map { (i, it) ->
                val size = it.optDouble("size")
                require(size.isFinite()) { "reference text $i has a missing or invalid size" }
                RefText(it.optInt("slot"), it.getString("text"), CssRect.finite(it, "text $i"), size, it.optInt("weight", 400), it.optString("transform", "none"),
                    if (it.has("clipped")) it.optBoolean("clipped") else null,
                    it.optJSONArray("breaks")?.let { b -> (0 until b.length()).map(b::getInt) },
                    it.optDouble("lh").takeIf { lh -> lh.isFinite() && lh > 0 },
                    it.optInt("shown").takeIf { n -> n > 0 },
                    if (it.has("cut")) it.getInt("cut") else null,
                    it.optJSONObject("scroll")?.let { box -> CssRect.finite(box, "text $i scrollport") },
                    it.optString("color").ifBlank { null })
            }.filter { t -> slotRects.getOrNull(t.slot)?.let { s -> touchesOnly(t.box, s) } != true }
        }.orEmpty()
    }

    /**
     * Whether the capture may have stopped before HA's last text: `lib/texts.mjs` keeps at most [TEXT_CAP] runs, so a
     * reference that holds that many can lack some of what HA shows.
     */
    val textsCapped: Boolean get() = (json.optJSONArray("texts")?.length() ?: 0) >= TEXT_CAP

    companion object {
        /** The most text runs the capture keeps for a page (`lib/texts.mjs`'s `out.slice(0, 300)`). */
        const val TEXT_CAP = 300

        /** The text revision from which a wrapped text records its line starts (lib/args.mjs `TEXT_REV`). */
        const val TEXT_REV_BREAKS = 2

        /**
         * The text revision from which a wrapped text an ancestor cuts from below records how many of its lines show
         * ([RefText.shown]), so one without the count shows its last line (#2987).
         */
        const val TEXT_REV_SHOWN = 3

        /**
         * The text revision from which a text with [RefText.shown] records where a line clamp's ellipsis cuts its last
         * line that shows ([RefText.cut]), so one with the count and no cut has no ellipsis (#2997).
         */
        const val TEXT_REV_CUT = 4

        /**
         * The text revision from which a one-line text HA cuts across records where an ellipsis cuts it ([RefText.cut]),
         * so one cut with no cut has no ellipsis (#3013).
         */
        const val TEXT_REV_ONE_LINE_CUT = 5

        /** Whether [box] (relative to [slot]) overlaps the slot by no more than 1 CSS px on either axis. */
        internal fun touchesOnly(box: CssRect, slot: CssRect): Boolean =
            box.right <= 1.0 || box.x >= slot.w - 1.0 || box.bottom <= 1.0 || box.y >= slot.h - 1.0

        fun find(root: File, frame: ParityFrame, case: ParityCase): ParityReference? {
            val png = File(root, "refs/${frame.id}/${case.id}.png")
            val json = File(root, "refs/${frame.id}/${case.id}.json")
            return if (png.isFile && json.isFile) ParityReference(png, JSONObject(json.readText())) else null
        }
    }
}

/** refs/shared.json: the HA version, the config fields Vitro reads, and the themes, from the last capture. */
class ParityShared(val json: JSONObject) {
    val haConfig: JSONObject get() = json.optJSONObject("haConfig") ?: JSONObject()
    val themes: JSONObject? get() = json.optJSONObject("themes")
    val haVersion: String get() = json.optString("haVersion", "?")

    companion object {
        fun load(root: File): ParityShared? = File(root, "refs/shared.json").takeIf { it.isFile }?.let { ParityShared(JSONObject(it.readText())) }
    }
}

/** Whether a render had every input the capture should have given it. */
object ParityInputs {
    /**
     * The image paths Vitro asked the fixture server for and didn't get, split into capture gaps (HA loaded or never
     * asked for them: the case can't be compared) and ones HA's own page couldn't load either.
     */
    fun missingImages(asked: List<String>, ref: ParityReference): Pair<List<String>, List<String>> {
        val missing = asked.distinct().sorted()
        val haToo = ref.imagesHaMissing
        return missing.filter { it !in haToo } to missing.filter { it in haToo }
    }
}

/**
 * Answers Vitro's history and statistics calls with what HA's page got for the same calls ([ParityReference.ws]),
 * so a graph draws exactly the data HA drew. A call must match one HA made, field for field (its times included,
 * which come from the pinned clock): one that doesn't is listed in [unmatched], and the case fails as a different
 * input rather than as drift.
 */
class ParityWs(recorded: JSONArray?) {
    private val calls: List<JSONObject> = recorded?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    val unmatched = java.util.concurrent.CopyOnWriteArrayList<String>()

    /**
     * The recorded call whose request is [msg] (its `id` aside), or null. When the page made the same call more than
     * once, the last one: its answer is the one HA held when the screenshot was taken.
     */
    fun find(msg: JSONObject): JSONObject? {
        val want = comparable(msg)
        return calls.lastOrNull { comparable(it.getJSONObject("request")) == want }
    }

    /**
     * [msg] to compare: core makes a set of the logbook's `entity_ids`, and a target's come in the order of the page's
     * registries, which the reference doesn't keep.
     */
    private fun comparable(msg: JSONObject): String {
        val ids = msg.optJSONArray("entity_ids")?.takeIf { msg.optString("type") == "logbook/event_stream" } ?: return canonical(msg)
        return canonical(JSONObject(msg.toString()).put("entity_ids", JSONArray((0 until ids.length()).map(ids::getString).sorted())))
    }

    // A new Mushroom recording covers every field, including strict renders with no event.
    // A different request must surface as unmatched, even if the old text map has the same key.
    private val hasMushroomCalls = calls.any { isMushroomRender(it.getJSONObject("request")) }

    fun templateKey(msg: JSONObject): String? {
        if (hasMushroomCalls && isMushroomRender(msg)) return null
        return islandTemplate(msg)?.takeIf { find(msg) == null }
    }

    /** A one-shot command: its recorded result, or its recorded error. */
    fun call(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        val hit = find(msg)
        when {
            hit == null -> {
                unmatched += canonical(msg)
                done(false, null, JSONObject().put("code", "not_recorded"))
            }
            hit.has("result") -> done(true, hit.opt("result").takeIf { it != JSONObject.NULL }, null)
            else -> done(false, null, hit.optJSONObject("error") ?: JSONObject().put("code", "unknown"))
        }
    }

    /**
     * A subscription: its recorded events, in order, each through [deliver], or its recorded rejection to [onError].
     * Returns the unsubscribe handle.
     */
    fun subscribe(msg: JSONObject, deliver: (Runnable) -> Unit, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit = {}): () -> Unit {
        val hit = find(msg)
        if (hit == null) {
            // One of the subscriptions HA's page makes itself on every connection ([pageSubscriptions]): HA's page made
            // it too, before any card drew, and nothing it listens for happens while a page is captured. Accepted, with
            // no events, as HA would have answered it then.
            if (canonical(msg) in pageSubscriptions) return {}
            unmatched += canonical(msg)
            return {}
        }
        var live = true
        if (hit.has("error")) {
            val error = hit.optJSONObject("error")
            deliver(Runnable { if (live) onError(error) })
            return { live = false }
        }
        val events = hit.optJSONArray("events") ?: JSONArray()
        for (i in 0 until events.length()) {
            // An event that is a list (`config_entries/flow/subscribe`'s) as HaWsTransport hands it on: `{"items": [...]}`.
            val ev = events.optJSONObject(i) ?: events.optJSONArray(i)?.let { JSONObject().put("items", it) } ?: continue
            deliver(Runnable { if (live) onEvent(ev) })
        }
        return { live = false }
    }

    /**
     * The REST history HA's page read for exactly [ids] over the [hours] before [endMs] (mini-graph-card's
     * `GET /api/history/period`), as Vitro's `fetchHistory` gets it from HaDashboardClient: numeric points per entity
     * (on/off and the like as 1/0). Like a WebSocket call, it must match HA's field for field, its window included: a
     * read HA never made (other entities, or another start or end) is listed in [unmatched], and nothing is answered
     * then, as a failed request answers nothing.
     */
    fun restHistory(ids: List<String>, hours: Int, endMs: Long, done: (Map<String, List<dev.glassworks.engine.vitro.data.HistoryPoint>>) -> Unit) =
        restHistory(ids, hours, endMs, { eid ->
            val numericOnly = eid.startsWith("sensor.") || eid.startsWith("number.") || eid.startsWith("input_number.")
            fun(text: String): Double? = text.toDoubleOrNull() ?: if (!numericOnly) when (text.lowercase()) {
                "on", "open", "home", "playing", "heating", "cooling", "detected" -> 1.0
                "off", "closed", "not_home", "idle", "paused", "clear" -> 0.0
                else -> null
            } else null
        }, done)

    /** [restHistory] with each entity's states read by its own of [valueOf], as Vitro's `fetchStateHistory` reads them. */
    fun restHistory(
        ids: List<String>, hours: Int, endMs: Long, valueOf: (id: String) -> (String) -> Double?,
        done: (Map<String, List<dev.glassworks.engine.vitro.data.HistoryPoint>>) -> Unit,
    ) {
        val startMs = endMs - hours * 3_600_000L
        fun at(iso: String?): Long? = iso?.takeIf { it.isNotEmpty() }?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        val hit = calls.lastOrNull { c ->
            val r = c.getJSONObject("request")
            r.optString("type") == "rest/history/period" &&
                r.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } == ids &&
                at(r.optString("start_time")) == startMs &&
                (r.isNull("end_time") || at(r.optString("end_time")) == endMs)
        }
        val result = hit?.optJSONArray("result")
        if (result == null) {
            unmatched += "rest/history/period ${ids.joinToString(",")} from ${java.time.Instant.ofEpochMilli(startMs)} to ${java.time.Instant.ofEpochMilli(endMs)}"
            return
        }
        val out = LinkedHashMap<String, List<dev.glassworks.engine.vitro.data.HistoryPoint>>()
        for (i in 0 until result.length()) {
            val rows = result.optJSONArray(i) ?: continue
            val eid = rows.optJSONObject(0)?.optString("entity_id")?.takeIf { it.isNotEmpty() } ?: continue
            val valueIn = valueOf(eid)
            val pts = ArrayList<dev.glassworks.engine.vitro.data.HistoryPoint>()
            for (k in 0 until rows.length()) {
                val p = rows.optJSONObject(k) ?: continue
                val text = p.opt("state")?.toString()?.trim().orEmpty()
                val v = valueIn(text)
                val t = dev.glassworks.engine.vitro.data.EntityStore.parseTimestamp(p.opt("last_updated") ?: p.opt("last_changed"))
                if (v != null && t > 0.0) pts += dev.glassworks.engine.vitro.data.HistoryPoint(t, v)
            }
            if (pts.isNotEmpty()) out[eid] = pts
        }
        done(out)
    }

    /**
     * HA's answer to a REST history URL an island's card fetched itself (apexcharts-card and mini-graph-card send
     * `GET /api/history/period/<start>?filter_entity_id=…` through `hass.callApi`, and the island server passes it to
     * the fixture server): what HA's page got for the same URL, as an HTTP status and JSON body. The URL is read as
     * the capture read HA's ([restHistoryRequest]), so it must match a recorded call field for field, its start and
     * end times included. A URL HA's page never fetched is listed in [unmatched] and answered 404: the case fails as
     * a different input, as a WebSocket call that differs does.
     */
    fun restHistoryHttp(rawPath: String, rawQuery: String?): Pair<Int, String> {
        val request = runCatching { restHistoryRequest(rawPath, rawQuery) }.getOrNull()
        if (request == null) {
            unmatched += "GET $rawPath${rawQuery?.let { "?$it" }.orEmpty()}"
            return 400 to ""
        }
        val hit = find(request)
        if (hit == null) {
            unmatched += canonical(request)
            return 404 to ""
        }
        if (hit.has("result")) return 200 to (hit.opt("result") ?: JSONObject.NULL).toString()
        // HA's page got an error for it (the capture's `http_<status>`, or `failed` for no answer at all): the same.
        val code = hit.optJSONObject("error")?.optString("code").orEmpty()
        return (code.takeIf { it.startsWith("http_") }?.removePrefix("http_")?.toIntOrNull()?.takeIf { it in 400..599 } ?: 502) to ""
    }

    companion object {
        private val MUSHROOM_CONTEXT = Regex("""\b(user|config|area)\b""")
        private fun isMushroomRender(msg: JSONObject): Boolean {
            if (msg.optString("type") != "render_template") return false
            val type = msg.optJSONObject("variables")?.optJSONObject("config")?.optString("type")
            return type == "template" || type == "custom:mushroom-title-card"
        }

        private val TEMPLATE_KEYS = setOf("id", "type", "template", "variables", "entity_ids", "strict", "timeout", "report_errors")

        /**
         * The text key in the reference's `templates` for [msg], or null when replay needs the exact call.
         * Older chip recordings bind the entity in the key itself. Other card variables require the full request.
         */
        fun islandTemplate(msg: JSONObject): String? {
            if (msg.optString("type") != "render_template" || !msg.keys().asSequence().all { it in TEMPLATE_KEYS }) return null
            val tpl = msg.opt("template") as? String ?: return null
            val variables = msg.optJSONObject("variables")
            val type = variables?.optJSONObject("config")?.optString("type")
            // Older text maps cannot supply the signed-in user, the config or strict undefined area.
            val chip = type == "template"
            if (isMushroomRender(msg) && MUSHROOM_CONTEXT.containsMatchIn(tpl)) return null
            val entity = if (chip) variables.opt("entity") as? String else null
            for (key in variables?.keys()?.asSequence().orEmpty()) {
                if (key == "entity" && entity != null) continue
                if (Regex("\\b" + Regex.escape(key) + "\\b").containsMatchIn(tpl)) return null
            }
            return withEntityVariable(tpl, entity)
        }

        /** HA's `render_template` event for [result]: what a card reads (`result`), and no listeners to follow. */
        fun templateEvent(result: String): JSONObject = JSONObject().put("result", result)
            .put("listeners", JSONObject().put("all", false).put("domains", JSONArray()).put("entities", JSONArray()).put("time", false))

        /** [o] without its top-level `id`, as JSON text with keys sorted at every level: equal for equal requests. */
        fun canonical(o: JSONObject): String = text(o, top = true)

        /**
         * The subscriptions HA's page makes on every connection, whatever cards it shows: `page-subscriptions.json` in
         * the committed corpus, as canonical requests. The capture records a case's calls from its navigation on, on a
         * page it keeps across cases, so it can't hold these: HA's page made them once, when it connected. An island
         * that makes the same subscription (an island's `hass.services` listens for `service_registered` and
         * `service_removed`, as HA's `subscribeServices` does) makes a call HA's page made.
         * `test/page-subscriptions.e2e.test.mjs` checks the pinned frontend still sends each of them.
         */
        val pageSubscriptions: Set<String> by lazy {
            val list = JSONObject(File(ParityFiles.committed, "page-subscriptions.json").readText()).getJSONArray("subscriptions")
            (0 until list.length()).map { canonical(list.getJSONObject(it)) }.toSet()
        }

        /**
         * The request a REST history URL stands for (`/api/history/period/<start>?filter_entity_id=a,b&end_time=…`),
         * exactly as tools/vitro-parity/lib/wsdata.mjs's `restHistoryRequest` records HA's: the path's start time and
         * the query's values decoded as a browser's URL does, and its flags as HA's history API reads them. Null for
         * another path. Both are held to `tools/vitro-parity/test/rest-history-urls.json`.
         */
        fun restHistoryRequest(rawPath: String, rawQuery: String?): JSONObject? {
            val prefix = "/api/history/period"
            if (!rawPath.startsWith(prefix)) return null
            // decodeURIComponent: `+` stays a plus in a path.
            fun component(s: String) = java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8)
            // URLSearchParams: `&`-separated, split at the first `=`, `+` read as a space.
            val query = rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.map { p ->
                val eq = p.indexOf('=')
                val (k, v) = if (eq < 0) p to "" else p.substring(0, eq) to p.substring(eq + 1)
                java.net.URLDecoder.decode(k, Charsets.UTF_8) to java.net.URLDecoder.decode(v, Charsets.UTF_8)
            }
            fun get(k: String) = query.firstOrNull { it.first == k }?.second
            fun has(k: String) = query.any { it.first == k }
            val start = component(rawPath.removePrefix(prefix).removePrefix("/")).ifEmpty { null }
            return JSONObject()
                .put("type", "rest/history/period")
                .put("entity_ids", JSONArray(get("filter_entity_id").orEmpty().split(',').filter { it.isNotEmpty() }))
                .put("start_time", start ?: JSONObject.NULL)
                .put("end_time", get("end_time") ?: JSONObject.NULL)
                .put("minimal_response", has("minimal_response"))
                .put("no_attributes", has("no_attributes"))
                .put("significant_changes_only", if (has("significant_changes_only")) get("significant_changes_only") != "0" else true)
                .put("skip_initial_state", has("skip_initial_state"))
        }

        private fun text(v: Any?, top: Boolean = false): String = when (v) {
            is JSONObject -> v.keys().asSequence().filter { !(top && it == "id") }.sorted()
                .joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + text(v.get(k)) }
            is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { text(v.get(it)) }
            is String -> JSONObject.quote(v)
            null, JSONObject.NULL -> "null"
            is Number -> JSONObject.numberToString(v)
            else -> v.toString()
        }
    }
}
