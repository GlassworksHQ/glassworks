/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.copyKeys
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A panel's settings as a file, for the Manage page's Backup ([ManageBackup]): what [ManageApi] reads for copying
 * between panels, by the same keys, so a file fits any panel, version and language that has the setting.
 *
 * Never in it: a sign-in's user name or password (only that one was set, so a restore can say to set it again), a web
 * address that can hold a token ([keepsToItself]: only that there was one), the
 * panel's Home Assistant address (restoring one would sign the panel out), and what a relay is switched to ([carried]).
 * What is read back is a file from outside: [read] caps it, and [plan] offers only what this panel's own controls take.
 */
class SettingsBackup(val name: String, val version: String, val savedMs: Long?, val entries: List<Entry>) {

    /** One setting: its section and copy key ([ManageApi.copyItems]), its kind and value as [ManageApi.item] says them. [left]: its value was left out. [own]: it belongs to the panel it was on.
     * [shown]: [value] in words, where they differ: for a list on a panel that has no control for it yet. */
    class Entry(val section: String, val key: String, val kind: String, val value: String, val label: String, val left: Boolean = false, val own: Boolean = false, val shown: String? = null)

    enum class State {
        /** Another value than now, which this panel takes. */
        CHANGE,
        /** The same, for a setting that belongs to one panel (its dashboard, its rotation): offered, never picked for the person. */
        OWN,
        /** Its pane is off here and on in the file: picked along, it's restored once the pane is on. */
        LATER,
        /** This panel doesn't show it now, and another change to the same section may bring it up (a shard's rows for the source it uses): picked along, as [LATER]. */
        WITH,
        /** This panel's version or hardware doesn't have it. */
        MISSING,
        /** This panel has it, without that value. */
        CANT,
        /** A sign-in that was set, and isn't here. */
        SIGN_IN,
        /** An address that can hold a token, and isn't here. */
        ADDRESS,
    }

    /** What restoring [entry] would do: [id] is its place in the file. [item] is set for what can be restored now. */
    class Row(
        val id: Int, val entry: Entry, val state: State, val label: String,
        val now: String = "", val then: String = "", val item: SettingsItem? = null, val ask: SettingsItem.Confirm? = null,
    )

    /** [rows]: what differs. [same]: the places in the file of what matches already. */
    class Plan(val rows: List<Row>, val same: Set<Int>)

    /** What restoring this file on the panel at [status] would do, in the file's order. */
    fun plan(status: PanelStatus): Plan {
        val sections = ManageApi.copySections(status)
        val here = sections.flatMap { s -> ManageApi.copyItems(s).map { (s.id to it.key) to (s to it) } }.toMap()
        val masters = sections.associate { it.id to it.master }
        val turnsOn = entries.filter { it.key == SettingsChange.MASTER && it.value == ON }.map { it.section }.toSet()
        val rows = ArrayList<Row>()
        val same = HashSet<Int>()
        val sleep = sleepMode().takeIf { CoreSettings.SCREEN to CoreSettings.SLEEP_KEY in here }
        val old = if (sleep == null || screen(CoreSettings.SLEEP_KEY) != null) emptyList() else
            listOf(Entry(CoreSettings.SCREEN, CoreSettings.SLEEP_KEY, "choice", sleep, CoreSettings.SLEEP_KEY))
        (entries + old).forEachIndexed { id, e ->
            if (sleep != null && saidBy(sleep, e)) return@forEachIndexed
            val (section, found) = here[e.section to e.key] ?: (null to null)
            val item = found?.item
            if (section == null || item == null) {
                val off = masters[e.section]?.let { m -> runCatching { !m.value() }.getOrDefault(false) } ?: false
                rows += Row(id, e, absent(e, if (off && e.section in turnsOn) State.LATER else State.MISSING), e.label, then = plain(e))
                return@forEachIndexed
            }
            val label = label(section, found)
            val now = ManageApi.item(e.key, item)
            when {
                now == null || now.getString(KIND) != e.kind || !carried(item) -> rows += Row(id, e, State.MISSING, label)
                item is SettingsItem.SignIn -> if (runCatching { item.isSet() }.getOrDefault(false)) same += id else rows += Row(id, e, State.SIGN_IN, label)
                e.left -> if (keepsToItself(item, now.getString(VALUE))) same += id else rows += Row(id, e, State.ADDRESS, label)
                now.getString(VALUE) == kept(item, e.value) -> same += id
                !accepts(item, e.value) -> rows += Row(id, e, State.CANT, label)
                else -> rows += Row(
                    id, e, if (perPanel(item)) State.OWN else State.CHANGE, label,
                    now.optString("shown"), shown(item, e.value), item, ManageApi.question(item, e.value),
                )
            }
        }
        val changes = rows.filter { it.state == State.CHANGE || it.state == State.OWN }.map { it.entry }
        return Plan(rows.map { r ->
            if (r.state != State.MISSING || !mayCome(r.entry, changes)) r
            else Row(r.id, r.entry, absent(r.entry, State.WITH), r.label, then = r.then)
        }, same)
    }

    /** [state] for what this panel doesn't show now, unless the file has no value to bring back. */
    private fun absent(e: Entry, state: State) = when {
        state == State.MISSING -> state
        e.kind == SIGN_IN -> State.SIGN_IN
        e.left -> State.ADDRESS
        else -> state
    }

    /** [e]'s value in the file's words: this panel has no control for it now that could say it. A restore holds the file to them ([ManageBackup]). */
    private fun plain(e: Entry) = when {
        e.kind == "switch" -> if (e.value == ON) manageText("manage.on") else manageText("manage.off")
        else -> e.shown ?: e.value.ifBlank { manageText("manage.panels.none") }
    }

    /** Whether [row], now that this panel has it, is what the list said in the file's words while it hadn't. */
    fun asListed(row: Row) = row.label == row.entry.label && (row.entry.shown == null || row.then == plain(row.entry))

    private fun screen(key: String) = entries.firstOrNull { it.section == CoreSettings.SCREEN && it.key == key }?.value

    /**
     * The file's sleep mode (#5399). On a panel from before it the time says it: above 0 the screen turned off, at 0 it
     * stayed on, whatever its switch for waking as someone's near said. Null when the file doesn't say.
     */
    private fun sleepMode() = screen(CoreSettings.SLEEP_KEY)
        ?: screen(CoreSettings.IDLE_KEY)?.toIntOrNull()?.let { if (it > 0) CoreSettings.OFF else CoreSettings.NONE }

    /** Whether [sleep] already says what [e] does: the old switch and Never, which would change it again after it. */
    private fun saidBy(sleep: String, e: Entry) = e.section == CoreSettings.SCREEN &&
        (e.key == CoreSettings.WAKE_KEY || e.key == CoreSettings.IDLE_KEY && (sleep == CoreSettings.NONE || e.value == "0"))

    /** The file. Labels are for a person reading it, and for a panel that lacks the setting. */
    fun json(): JSONObject = JSONObject()
        .put(MARK, FILE).put(FORMAT_KEY, FORMAT)
        .put("saved", savedMs?.let { utc().format(Date(it)) })
        .put("panel", JSONObject().put("name", name).put("version", version))
        .put(SETTINGS, JSONArray(entries.map { e ->
            JSONObject().put("section", e.section).put("key", e.key).put(KIND, e.kind).put("label", e.label)
                .also { if (e.own) it.put(OWN, true) }
                .also { if (e.left) it.put(LEFT, true) else if (e.kind != SIGN_IN) it.put(VALUE, e.value).put(SHOWN, e.shown) }
        }))

    fun write(): String = json().toString(2)

    /** What [read] made of a file. */
    sealed interface Read {
        class Ok(val backup: SettingsBackup) : Read
        /** Not a Glassworks backup, or a damaged one. */
        data object NotOne : Read
        /** From a later Glassworks, in a format this one doesn't know. */
        data object Newer : Read
    }

    companion object {
        /** The most a file may hold; a panel with everything on writes about 30 KB. */
        const val MAX_BYTES = 256 * 1024
        private const val MAX_ENTRIES = 1000
        private const val MAX_TEXT = 2000

        private const val MARK = "glassworks"
        private const val FILE = "settings-backup"
        private const val FORMAT_KEY = "format"
        private const val FORMAT = 1
        private const val SETTINGS = "settings"
        private const val KIND = "kind"
        private const val VALUE = "value"
        private const val LEFT = "left"
        private const val OWN = "own"
        private const val SHOWN = "shown"
        private const val SIGN_IN = "sign-in"
        private const val ON = "on"

        /** [status]'s settings, as they are now. */
        fun of(status: PanelStatus, nowMs: Long): SettingsBackup = SettingsBackup(status.name, status.version, nowMs,
            ManageApi.copySections(status).flatMap { s ->
                ManageApi.copyItems(s).mapNotNull { row ->
                    if (!carried(row.item)) return@mapNotNull null
                    val o = ManageApi.item(row.key, row.item) ?: return@mapNotNull null
                    if (row.item is SettingsItem.SignIn && !o.optBoolean("set")) return@mapNotNull null
                    val value = o.optString(VALUE)
                    val left = keepsToItself(row.item, value)
                    Entry(s.id, row.key, o.getString(KIND), if (left) "" else value, label(s, row), left, perPanel(row.item),
                        if (left || row.item is SettingsItem.SignIn) null else shown(row.item, value).takeIf { it != value })
                }
            })

        /** [text] as a backup. Anything malformed in it is left out; nothing of it is trusted beyond [plan]'s checks. */
        fun read(text: String): Read {
            // Throwable: a file of nothing but brackets overflows the parser's stack.
            val o = runCatching { JSONObject(text) }.getOrElse { return Read.NotOne }
            if (o.opt(MARK) != FILE) return Read.NotOne
            val format = o.opt(FORMAT_KEY) as? Int ?: return Read.NotOne
            if (format < 1) return Read.NotOne
            if (format > FORMAT) return Read.Newer
            val list = o.optJSONArray(SETTINGS) ?: return Read.NotOne
            val entries = (0 until minOf(list.length(), MAX_ENTRIES)).mapNotNull { i ->
                val e = list.optJSONObject(i) ?: return@mapNotNull null
                fun text(k: String) = (e.opt(k) as? String)?.takeIf { it.length <= MAX_TEXT }
                val kind = text(KIND) ?: return@mapNotNull null
                val section = text("section") ?: return@mapNotNull null
                val key = ManageApi.copyKey(section, text("key") ?: return@mapNotNull null)
                val left = e.opt(LEFT) == true
                val value = if (kind == SIGN_IN || left) "" else text(VALUE) ?: return@mapNotNull null
                Entry(section, key, kind, value, text("label")?.ifBlank { null } ?: key, left, e.opt(OWN) == true, if (kind == SIGN_IN || left) null else text(SHOWN)?.ifBlank { null })
            }.distinctBy { it.section to it.key }
                .groupBy { it.section }.values.flatMap { s -> s.sortedBy { ManageApi.setLast(it.section, it.key) } }
            val panel = o.optJSONObject("panel")
            return Read.Ok(SettingsBackup(
                (panel?.opt("name") as? String).orEmpty().take(100),
                (panel?.opt("version") as? String).orEmpty().take(100),
                runCatching { (o.opt("saved") as? String)?.let { utc().parse(it)?.time } }.getOrNull(),
                entries,
            ))
        }

        /**
         * Whether one of [changes] can bring up [e], which this panel doesn't show. The app's own sections always list all they
         * have ([CoreSettings.apiRows]), but for the brightness set by hand, which comes as Auto brightness goes off.
         */
        private fun mayCome(e: Entry, changes: List<Entry>): Boolean {
            if (startsLater(e)) return changes.any { it.section == e.section }
            val keys = copyKeys(CoreSettings.SCREEN)
            return e.section == CoreSettings.SCREEN && e.key == keys[CoreSettings.BRIGHTNESS_TITLE] &&
                changes.any { it.section == e.section && it.key == keys[CoreSettings.AUTO_BRIGHTNESS_TITLE] && it.value == "off" }
        }

        /** Whether [e] is a pane's or a shard's, which shows its settings a moment after the change that brings them up. */
        internal fun startsLater(e: Entry) = e.section !in OWN_SECTIONS
        private val OWN_SECTIONS = setOf(
            "dashboard", "labs", CoreSettings.SCREEN, CoreSettings.SOUND, CoreSettings.APPEARANCE, CoreSettings.NETWORK, CoreSettings.SECURITY,
            dev.glassworks.frame.GenericAndroid.DEVICE,
        )

        /** An address field can still show an incomplete or rejected URL, including its credentials. */
        private fun keepsToItself(item: SettingsItem, value: String) =
            item is SettingsItem.Text && (item.kind == SettingsItem.TextKind.ADDRESS || WEB.containsMatchIn(value)) &&
                value.any { it == '@' || it == '?' || it == '#' }
        private val WEB = Regex("^\\s*https?://", RegexOption.IGNORE_CASE)

        /** A setting that belongs to the panel it is on ([ManageApi] never copies one to another panel). */
        private fun perPanel(i: SettingsItem) = when (i) {
            is SettingsItem.Text -> i.perPanel
            is SettingsItem.Choice -> i.perPanel
            is SettingsItem.Switch -> i.perPanel
            else -> false
        }

        /**
         * Whether a backup holds [i]. Not a switch of the panel's own: that is a relay, and restoring one would switch a
         * light. Not its Home Assistant address: another one signs out the dashboard and every browser here.
         */
        private fun carried(i: SettingsItem) = !perPanel(i) ||
            !(i is SettingsItem.Switch || (i is SettingsItem.Text && i.kind == SettingsItem.TextKind.ADDRESS))

        /** "Screen › Turn off when idle", in the panel's language. */
        private fun label(s: SettingsSection, row: ManageApi.Companion.CopyItem) = s.title + " › " +
            if (row.key == SettingsChange.MASTER) manageText("manage.panels.onOff") else row.path.replace("/", " › ")

        /** Whether [i]'s own control could give [v]: [SettingsChange.change] would refuse it, or save another value near it. */
        private fun accepts(i: SettingsItem, v: String): Boolean = when (i) {
            is SettingsItem.Switch -> v == ON || v == "off"
            is SettingsItem.Choice -> runCatching { i.options().any { it.first == v } }.getOrDefault(false)
            is SettingsItem.Duration -> v.toIntOrNull()?.let { SettingsChange.takes(i, it) } ?: false
            is SettingsItem.TimeRange -> v.isEmpty() || SettingsChange.parseRange(v) != null
            is SettingsItem.Slider -> v.toFloatOrNull()?.takeIf { it.isFinite() }?.let { f ->
                val steps = (f - i.min) / i.step
                f >= i.min - EPS && f <= i.max + EPS && (i.step <= 0f || abs(steps - steps.roundToInt()) < STEP_EPS)
            } ?: false
            is SettingsItem.Text -> i.problem(v) == null
            else -> false
        }

        /** What [i] would keep of [v]. */
        private fun kept(i: SettingsItem, v: String): String = if (i is SettingsItem.Text && i.problem(v) == null) i.saves(v) else v

        /** [v] as [i]'s row would show it, in the panel's language. */
        private fun shown(i: SettingsItem, v: String): String = runCatching {
            when (i) {
                is SettingsItem.Switch -> if (v == ON) manageText("manage.on") else manageText("manage.off")
                is SettingsItem.Choice -> i.options().first { it.first == v }.second
                is SettingsItem.Duration -> i.shown(v.toInt())
                is SettingsItem.TimeRange -> i.shown(v)
                is SettingsItem.Slider -> i.shown(v.toFloat())
                is SettingsItem.Text -> i.shown(kept(i, v)).ifBlank { manageText("manage.panels.none") }
                else -> v
            }
        }.getOrDefault(v)

        private const val EPS = 1e-4f
        private const val STEP_EPS = 1e-3f

        private fun utc() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }
}
