/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.dock.DockRow
import dev.glassworks.pane.copyKey
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.GLASSWORKS_SITE
import dev.glassworks.settings.LampDial
import dev.glassworks.settings.LampRows
import dev.glassworks.settings.LampSays
import dev.glassworks.settings.LampThemes
import dev.glassworks.settings.OverLamp
import dev.glassworks.settings.ShardCatalogRows
import dev.glassworks.pane.BlueprintAction
import dev.glassworks.pane.BlueprintSurface
import dev.glassworks.pane.ChipTone
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.chipTone
import dev.glassworks.settings.settingsText
import dev.glassworks.settings.statusWord
import dev.glassworks.settings.statusDetail
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.StatesShown
import dev.glassworks.pane.shown
import dev.glassworks.brand.Tokens
import dev.glassworks.theme.Themes
import dev.glassworks.update.Optimization
import dev.glassworks.update.OptimizationReport
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.Look
import dev.glassworks.web.PageShell.esc
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The Manage page's HTML (#33's approved design), on the shell the QR pages use ([PageShell]). No
 * scripts: the nav folds into a `<details>` menu on a phone, filters are links, actions are forms. All panels
 * ([panels]) is the one exception: its list and copy come from other panels, in the browser (#466).
 * Everything from outside (names, log lines, settings values) is escaped here.
 */
class ManagePages(private val zone: TimeZone = TimeZone.getDefault(), private val clock: () -> Long = System::currentTimeMillis) {

    /** Where a page sits in the nav: a fixed page or a settings section / pane by id. */
    data class Place(val path: String, val title: String)

    /**
     * The signed-in browser, for the nav's foot and the forms' CSRF field. [homeAssistant]: it signed in with
     * Home Assistant (a blueprints card says what the panel's code can't do).
     */
    /** [host]: the panel's address this browser uses, with its port. */
    class Viewer(val who: String, val csrf: String, val homeAssistant: Boolean = true, val host: String = "")

    /**
     * What an action did, over the page it came back to. [again]: with a link to the Overview as it is then, without this.
     * [reloads]: the Overview loads once more by itself, for what the action finds.
     */
    class Notice(val text: String, val tone: Tone = Tone.OK, val again: Boolean = false, val reloads: Boolean = false) {
        enum class Tone(val dot: String) { OK("ok"), WORKING("work"), FAILED("bad") }
    }

    // ------------------------------------------------------------------ sign in

    /**
     * "Manage this panel." One form: HA's button posts to `/manage/ha`, the code link to `/manage/code`, so
     * the remember switch counts for both. [haOk]: HA's address is known and local, so HA's button shows.
     */
    fun signIn(name: String, next: String, haOk: Boolean, problem: String? = null, remembered: Boolean = true): String {
        val remember = """<div class="rem"><label class="sw"><input type="checkbox" name="remember" value="1"${if (remembered) " checked" else ""}> ${esc(manageText("manage.signIn.remember"))}</label></div>"""
        val form = """<form method="post" action="/manage/ha"><input type="hidden" name="next" value="${esc(next)}">""" +
            (if (haOk) """<button class="btn" type="submit">${esc(manageText("manage.signIn.continue"))} <span aria-hidden="true">↗</span></button>$remember
<div class="rule"></div><p class="alt">${esc(manageText("manage.signIn.down"))} <button class="lk" type="submit" formaction="/manage/code">${esc(manageText("manage.signIn.show"))}</button></p>"""
            else """<button class="btn" type="submit" formaction="/manage/code">${esc(manageText("manage.signIn.show"))}</button>$remember""") + "</form>"
        val text = when {
            problem != null -> esc(problem)
            haOk -> esc(manageText("manage.signIn.admin"))
            else -> esc(manageText("manage.signIn.code"))
        }
        return PageShell.qrPage(name, manageText("manage.signIn.title"), text, if (problem != null) Look.PROBLEM else Look.START, button = form, extraCss = SIGN_IN_CSS).inPanelLanguage()
    }

    /** The code dialog over [behindHtml] (#33's drawing 07): six boxes, Cancel and the action. [danger]: it costs something, so the action has a rose dot. */
    fun codeDialog(name: String, title: String, text: String, action: String, actionLabel: String, cancel: String,
                   hidden: Map<String, String>, problem: String?, danger: Boolean, behindHtml: String = ""): String {
        val body = SHEET.fill(
            "code", "behind_html" to behindHtml, "to" to action, "title" to title, "text" to text, "label" to manageText("manage.code.label"),
            "fields_html" to hidden.entries.joinToString("") { (k, v) -> SHEET.fill("field", "name" to k, "value" to v) },
            "problem_html" to problem?.let { SHEET.fill("problem", "text" to it) }.orEmpty(),
            "back" to cancel, "cancel" to manageText("manage.cancel"), "danger" to if (danger) " danger" else "", "action" to actionLabel,
        )
        return PageShell.document(name, LIGHTS + MANAGE_CSS + LAMP_CSS + DIALOG_CSS, body).inPanelLanguage()
    }

    /** A confirmation dialog over [behindHtml] (as for Reboot for a Home Assistant administrator). [danger]: its action has a rose dot. */
    fun confirmDialog(name: String, title: String, text: String, action: String, actionLabel: String, cancel: String,
                      hidden: Map<String, String>, danger: Boolean, behindHtml: String = ""): String {
        val body = SHEET.fill(
            "confirm", "behind_html" to behindHtml, "to" to action, "title" to title, "text" to text,
            "fields_html" to hidden.entries.joinToString("") { (k, v) -> SHEET.fill("field", "name" to k, "value" to v) },
            "back" to cancel, "cancel" to manageText("manage.cancel"), "danger" to if (danger) " danger" else "", "action" to actionLabel,
        )
        return PageShell.document(name, LIGHTS + MANAGE_CSS + LAMP_CSS + DIALOG_CSS, body).inPanelLanguage()
    }

    /** The code sign-in's second step, while a PIN is set ([ManagePin]): over nothing, as its first. */
    fun pinDialog(name: String, hidden: Map<String, String>, problem: String?, homeMoved: Boolean = false): String =
        PageShell.document(name, LIGHTS + MANAGE_CSS + LAMP_CSS + DIALOG_CSS, ManagePin.dialog(hidden, problem, homeMoved)).inPanelLanguage()

    /** A page that only loads [to] from here, so a link from another site (HA's "Visit") arrives with the SameSite=Strict cookie. */
    fun bounce(name: String, to: String): String =
        PageShell.document(name, "", """<meta http-equiv="refresh" content="0;url=${esc(to)}"><noscript></noscript>""").inPanelLanguage()

    // ------------------------------------------------------------------ the signed-in frame

    /** [brand]: the sidebar's head, which a phone's menu leaves out. */
    private fun nav(s: PanelStatus, current: String, viewer: Viewer, brand: Boolean): String {
        fun item(path: String, title: String, chip: String = "", grey: Boolean = false) =
            """<a class="ni${if (path == current) " on" else ""}${if (grey) " grey" else ""}" href="${esc(path)}"${if (path == current) " aria-current=\"page\"" else ""}><span class="nt">${esc(title)}</span>$chip</a>"""
        fun pane(p: SettingsNav.Item) = item("/" + p.id, p.title, p.state?.let(::navDot).orEmpty(), grey = p.state?.kind == PaneState.Kind.CANT_RUN)
        // The panel's sidebar (settingsNav), with the Security page this surface adds; each pane's status dot at
        // the row's end, as on the panel (maintainer 2026-11-15: one look).
        val n = settingsNav(s.sections, s.panes, OWN_PAGES)
        val panes = n.panes.joinToString("") { pane(it) } + if (n.off.isEmpty()) "" else
            """<details class="off"${if (n.off.any { "/" + it.id == current }) " open" else ""}><summary>${esc(manageText("manage.nav.off", "count" to n.off.size))}</summary>${n.off.joinToString("") { pane(it) }}</details>"""
        val head = if (brand) """<div class="brand">${PageShell.mark(Look.DONE, "bm")}<div><b>${esc(s.name)}</b><small>${esc(s.frame)}</small></div></div>
""" else ""
        fun part(title: String) = SHEET.fill("part", "title" to title)
        return """$head<nav aria-label="${esc(manageText("manage.nav.menu"))}">${item("/", manageText("manage.nav.overview"))}${item(PANELS, manageText("manage.nav.panels"))}${item(ManageRemote.PATH, manageText("manage.nav.remote"))}""" +
            (if (n.panel.isNotEmpty()) """${part(manageText("manage.nav.panel"))}${n.panel.joinToString("") { item("/" + it.id, it.title) }}""" else "") +
            (if (n.panes.isNotEmpty() || n.off.isNotEmpty()) part(manageText("manage.nav.panes")) + panes else "") +
            (if (n.shards.isNotEmpty()) """${part(SettingsNav.shardsTitle)}${n.shards.joinToString("") { item("/" + it.id, it.title) }}""" else "") +
            """${part(manageText("manage.nav.system"))}${n.system.joinToString("") { item("/" + it.id, it.title) }}</nav>
${foot(viewer)}"""
    }

    /** The sidebar's foot, where the panel has Done: who is signed in, and Sign out. */
    private fun foot(viewer: Viewer): String {
        val who = if (viewer.homeAssistant) viewer.who else SIGNED_IN_WITH_CODE
        val line = if (viewer.homeAssistant) manageText("manage.nav.signedIn", "who" to who) else who
        return """<form class="who" method="post" action="/manage/signout">${csrf(viewer)}<span><i class="dot ok"></i><span class="nm" title="${esc(who)}">${esc(line)}</span></span><button type="submit">${esc(manageText("manage.nav.signOut"))}</button></form>"""
    }

    /**
     * The browser tab's title on a signed-in page: which panel first, since tabs show little more than their start and
     * several panels may be open, then [page] (the Overview has none). A panel nobody named goes by its model.
     * Signed out, a page's title is only the product's name.
     */
    fun tab(s: PanelStatus, page: String? = null): String {
        val panel = if (s.name == PageShell.PRODUCT_NAME && s.frame.isNotBlank()) s.frame else s.name
        return "$panel · ${page ?: "Glassworks"}"
    }

    /** The page: the nav, the phone's header, [main], and [overlay] over it all (a dialog). */
    private fun frame(s: PanelStatus, current: String, title: String, viewer: Viewer, main: String, notice: Notice? = null, overlay: String = "", head: String = "", css: String = ""): String {
        val note = notice?.let {
            SHEET.fill("notice", "role" to if (it.tone == Notice.Tone.FAILED) "alert" else "status", "tone" to it.tone.dot, "text" to it.text,
                "again_html" to if (it.again) SHEET.fill("again", "label" to manageText("manage.change.again")) else "")
        }.orEmpty()
        // Under a dialog the page is inert: Tab stays in the dialog, as in the panel's sheet.
        val inert = if (overlay.isEmpty()) "" else " inert"
        val body = SHEET.fill("skip", "text" to manageText("manage.nav.skip"), "inert_html" to inert) + """<aside class="side"$inert>${nav(s, current, viewer, brand = true)}</aside>
<header class="top"$inert>${PageShell.mark(Look.DONE, "m")}<span>${esc(if (current == "/") s.name else title)}</span><details class="menu"><summary aria-label="${esc(manageText("manage.nav.menu"))}"><span></span><span></span></summary><div class="drop">${nav(s, current, viewer, brand = false)}</div></details></header>
<main class="main" id="main" tabindex="-1"$inert>$note$main</main>$overlay"""
        return PageShell.document(tab(s, title.takeIf { current != "/" }), ManageOverview.lights(s.theme) + MANAGE_CSS + LAMP_CSS + DIALOG_CSS + css, body, head = head).inPanelLanguage()
    }

    private fun csrf(v: Viewer) = """<input type="hidden" name="csrf" value="${esc(v.csrf)}">"""

    private fun action(v: Viewer, path: String, label: String, cls: String = "pill") =
        """<form method="post" action="${esc(path)}">${csrf(v)}<button class="$cls" type="submit">${esc(label)}</button></form>"""

    /** A pane's dot in the nav, in its status colour, as the panel's sidebar draws it; its word is for screen readers. */
    private fun navDot(state: PaneState): String {
        val label = state.statusWord ?: return ""
        return """<i class="dot ${tone(state)}" role="img" aria-label="${esc(manageText("manage.nav.status", "label" to label))}"></i>"""
    }

    private fun tone(state: PaneState) = when (state.chipTone) { ChipTone.OK -> "ok"; ChipTone.PROBLEM -> "bad"; ChipTone.QUIET -> "off" }

    // ------------------------------------------------------------------ pages

    /** The Overview ([ManageOverview]). [update]: what the update service knows, or null. [screen]: whether [v] may see the panel's. */
    internal fun overview(s: PanelStatus, v: Viewer, actions: PanelActions, notice: Notice?, update: PanelUpdate? = null,
                          screen: ManageOverview.Screen = ManageOverview.Screen.DRAWN, problem: String? = null): String {
        val (more, first) = OverviewAction.entries.partition { it == OverviewAction.UPDATE }
        val err = problem?.let { SHEET.fill("problem", "text" to it) }.orEmpty()
        val main = err + ManageOverview(s, update, screen, v.csrf).html(
            chip = if (s.legacy) LEGACY_CHIP else "",
            buttons = first.joinToString("") { action(v, "/action/${it.key}", it.label) },
            more = (if (actions.canReboot) action(v, "/action/reboot", manageText("manage.overview.reboot"), "") else "") +
                more.joinToString("") { action(v, "/action/${it.key}", it.label, "") },
        ) { pane, master -> toggle(v, pane.sectionId!!, SettingsChange.MASTER, master, pane.title, FROM_OVERVIEW) }
        // Once: the address it goes to has no notice.
        return frame(s, "/", manageText("manage.nav.overview"), v, main, notice, head = if (notice?.reloads == true) liveReload("/", UPDATE_CHECK_S) else "")
    }

    /**
     * A settings page, drawn as the panel's menu draws it (#242): the heading, what stands over its lamp,
     * its on/off at top right, why it can't run, then its items, each changeable here as on the panel.
     * A pane's [state] is its lamp's ([ManageStage]).
     * [dialog]: an item's edit or a question over the page. [problem]: what went wrong with the last change, a
     * link to the item at [problemSee] when it says where to fix it ([SettingsItem.Switch.see]).
     * [restart]: a change waits for the app to start again. [lead] and [cards]: a surface's own cards before and
     * after the section's (the Shards page's install screen, and Install a shard: [ManageShards]).
     */
    fun section(s: PanelStatus, v: Viewer, path: String, title: String, state: PaneState?, sec: SettingsSection?,
                links: List<Pair<String, String>> = emptyList(), dialog: Dialog? = null, problem: String? = null, restart: Boolean = false,
                notice: Notice? = null, problemSee: String? = null, paused: Boolean = false, lead: String = "", cards: String = ""): String {
        val heading = sec?.heading ?: title
        val why = sec?.let { runCatching { it.unavailable() }.getOrNull() }
        val master = sec?.master?.takeIf { why == null }?.let { m -> toggle(v, sec.id, SettingsChange.MASTER, m, heading) }.orEmpty()
        val head = """<div class="phr"><h1 class="ph">${esc(heading)}</h1>$master</div>"""
        // A page whose rows change by themselves (the dock row) reloads itself: the page has no scripts. Never under a
        // dialog, and the person can pause it (WCAG 2.2.1: a reload restarts a screen reader).
        val follows = when {
            sec == null -> null
            DockRow.shownIn(sec.items) -> LIVE_DOCK
            sec.id == CoreSettings.VITRO_DETAILS -> LIVE_DASHBOARD
            liveTiles(sec.items) -> LIVE_DOWNLOAD
            else -> null
        }
        val live = follows != null
        val lines = listOfNotNull(
            why?.let { """<p class="sub">${esc(manageText("manage.section.unavailable", "it" to it))}</p>""" },
            follows?.let { liveLine(path, it, paused) },
            problem?.let { """<p class="err" role="alert">${see(it, problemSee)}</p>""" },
            if (restart) """<div class="banner"><i class="dot work"></i><span>${esc(manageText("manage.section.restartHint"))}</span>${action(v, "/action/restart", manageText("manage.section.restart"), "pill primary")}</div>""" else null,
        ).joinToString("")
        // What stands over the page's lamp, as on the panel: the themes, a number, a word, or the pane's icon.
        val over = (sec?.items as? LampRows)?.over
        fun form(item: SettingsItem) = keyOf(sec!!.id, sec.items, item)?.let { it to fields(v, sec.id, it) }
        val themes = (over as? LampThemes)?.let { l -> form(l.choice)?.let { (key, f) -> ManageAppearance.stage(l, "${anchor(key)}-lamps", f) } }
        val stage = when {
            over is LampThemes -> null
            // While the room sets it, the number has no row and nothing to set it with here.
            over is LampDial -> form(over.slider).let { ManageStage.dial(over, it?.second, it?.first?.let(::anchor).orEmpty()) }
            over is LampSays -> ManageStage.says(over)
            state != null -> ManageStage.icon(path.removePrefix("/"), state, stopped = state.kind == PaneState.Kind.CANT_RUN && why == null && sec?.master?.let { runCatching(it.value).getOrDefault(false) } == true)
            else -> null
        }
        val card = if (sec == null) """<section class="card list pg"><div class="row static note"><span>${esc(manageText("manage.section.notRunning"))}</span></div></section>"""
            else {
                val catalog = sec.items as? ShardCatalogRows
                val grid = catalog?.let { rows ->
                    shardCatalog(rows, v.homeAssistant) { group, action ->
                        fields(v, sec.id, step(sec.id, group, group.title) + "/" + step(sec.id, action, action.title))
                    }
                }.orEmpty()
                fun list(items: List<SettingsItem>) = """<section class="card list pg">${rows(s, v, path, sec.id, items, over)}</section>"""
                catalog?.urgent?.let { list(listOf(it)) }.orEmpty() + grid + list(catalog?.remaining ?: sec.items)
            }
        val off = state?.kind == PaneState.Kind.OFF
        val more = if (off || links.isEmpty()) "" else """<section class="card list">${links.joinToString("") { (label, href) ->
            """<a class="row" href="${esc(href)}"><div><b>${esc(label)}</b></div><i class="chev" aria-hidden="true">›</i></a>""" }}</section>"""
        val overlay = if (dialog != null && sec != null) dialog(v, path, sec, dialog) else ""
        val reload = if (live && !paused && overlay.isEmpty()) liveReload(path) else ""
        val body = lines + themes.orEmpty() + lead + card + more + cards
        return if (stage == null) frame(s, path, title, v, head + body, notice, overlay, reload, if (themes == null) "" else ManageAppearance.CSS)
        else frame(s, path, title, v, ManageStage.page(head, stage, body), notice, overlay, reload, ManageStage.CSS)
    }

    /** A question or an item's edit over a settings page, as the panel's sheet ([Dialog]). */
    sealed interface Dialog {
        val key: String

        /**
         * Change the item at [key]; [problem]: why the last try didn't save, and [typed]: what was sent then,
         * shown again.
         */
        class Edit(override val key: String, val problem: String? = null, val typed: String? = null) : Dialog

        /**
         * Ask [ask] before setting the switch at [key] to [value] (`on`/`off`), picking the choice's [value], or
         * running the action there ([SettingsItem.Action.RUN]). [answer]: the one-shot token the form sends back. [from]: the
         * page the switch was on ([FROM]), to come back to.
         */
        class Confirm(override val key: String, val value: String, val ask: SettingsItem.Confirm, val answer: String, val from: String? = null) : Dialog

        /**
         * The Wi-Fi sheet for [key] (#660): a network nearby or a typed one, its password, and, when [code], the code the
         * panel shows now. [answer]: the one-shot token the form sends back. [typed]: the name sent last time, shown
         * again; the password never is.
         */
        class Wifi(override val key: String, val answer: String, val code: Boolean, val problem: String? = null, val typed: String? = null) : Dialog
    }

    private fun fields(v: Viewer, section: String, key: String) =
        csrf(v) + """<input type="hidden" name="section" value="${esc(section)}"><input type="hidden" name="key" value="${esc(key)}">"""

    private fun from(page: String?) = page?.let(ManageOverview::from).orEmpty()

    /** The on/off: a switch that posts the other value. [from]: the page to come back to, when it isn't the section's own. */
    private fun toggle(v: Viewer, section: String, key: String, item: SettingsItem.Switch, label: String, from: String? = null): String {
        val on = runCatching { item.value() }.getOrDefault(false)
        return """<form class="tgf" method="post" action="/settings">${fields(v, section, key)}${from(from)}<button class="tg${if (on) " on" else ""}" type="submit" name="value" value="${if (on) "off" else "on"}" role="switch" aria-checked="$on" aria-label="${esc(label)}"><i></i></button></form>"""
    }

    /** [section]'s rows. On the Screen page the screen's history comes after them, before the blueprints. */
    private fun rows(s: PanelStatus, v: Viewer, path: String, section: String, items: List<SettingsItem>, over: OverLamp?): String {
        val did = s.screenDid?.takeIf { section == CoreSettings.SCREEN } ?: return items(v, path, section, items, over = over)
        val (blueprints, own) = items.partition { it is SettingsItem.Blueprints }
        return items(v, path, section, own, over = over) + ScreenDid.group(did) { time(it, "HH:mm") } + items(v, path, section, blueprints, over = over)
    }

    /**
     * The rows of [items], each with its key: the steps from the section down, `/`-joined, each its copy key, else the
     * section's stable name for its title ([ManageApi.keyFallback]). A form posts this key, so a page made before a change
     * of language still names the item it showed.
     */
    private fun items(v: Viewer, path: String, section: String, items: List<SettingsItem>, prefix: String = "", over: OverLamp? = null): String = items.filterNot { over is LampDial && it === over.slider }.joinToString("") { item ->
        val key = ManageApi.copyKey(section, prefix + step(section, item, SettingsChange.titleOf(item)))
        fun edit(title: String, value: String, dot: Int? = null) =
            """<a class="row" id="${anchor(key)}" href="${esc(path)}?edit=${esc(enc(key))}"><div><b>${esc(title)}</b><span>""" +
                dot?.let { """<i class="ink" style="background:${css(it)}" aria-hidden="true"></i>""" }.orEmpty() +
                """${esc(value)}</span></div><i class="chev" aria-hidden="true">›</i></a>"""
        when (item) {
            is SettingsItem.Text -> if (SettingsChange.canChange(item)) {
                val shown = safe { SettingsChange.shown(item) }
                // A color shows itself next to its value.
                edit(item.title, shown, if (item.kind == SettingsItem.TextKind.COLOR) Themes.colour(shown) else null)
            }
                else row(item.title, safe { SettingsChange.shown(item) }, dim = true)
            is SettingsItem.Switch -> if (!runCatching { item.shown() }.getOrDefault(true)) "" else """<div class="row" id="${anchor(key)}"><div><b>${esc(item.title)}</b>${if (item.detail.isNotEmpty()) "<span>${see(item.detail, item.see)}</span>" else ""}</div>${toggle(v, section, key, item, item.title)}</div>"""
            is SettingsItem.Slider -> if (!runCatching { item.visible() }.getOrDefault(true)) "" else {
                val now = runCatching { item.value() }.getOrDefault(item.min)
                """<form class="row sl" id="${anchor(key)}" method="post" action="/settings">${fields(v, section, key)}<div class="slh"><b>${esc(item.title)}</b><em>${esc(safe { item.shown(now) })}</em></div>${if (item.detail.isNotEmpty()) """<span id="${anchor(key)}-d">${esc(item.detail)}</span>""" else ""}""" +
                    """<div class="slr"><input ${if (item.typed) "class=\"fld\" type=\"number\" inputmode=\"numeric\" required" else "type=\"range\""} name="value" min="${num(item.min)}" max="${num(item.max)}" step="${num(item.step)}" value="${num(now)}" aria-label="${esc(item.title)}"${if (item.detail.isNotEmpty()) " aria-describedby=\"${anchor(key)}-d\"" else ""}><button class="pill sm" type="submit">${esc(manageText("manage.edit.save"))}</button></div></form>"""
            }
            is SettingsItem.Duration -> edit(item.title, safe { item.shown(item.value()) })
            is SettingsItem.TimeRange -> edit(item.title, safe { item.shown(item.value()) })
            is SettingsItem.Choice -> when {
                over is LampThemes && item === over.choice -> ManageAppearance.variants(over, anchor(key), fields(v, section, key))
                over is LampThemes && ManageAppearance.isTwo(item) -> ManageAppearance.choice(item, anchor(key), fields(v, section, key))
                else -> item.cards?.let { lines -> cards(v, section, key, item, lines) } ?: edit(item.title, safe { SettingsChange.shown(item) })
            }
            is SettingsItem.SignIn -> edit(item.title, safe { item.shown(item.isSet()) })
            // As the panel: its line (amber when the last change didn't work) and Change, which opens the sheet behind the
            // panel's code (ManageServer); no button while a change is under way.
            is SettingsItem.Wifi -> {
                val line = WIFI.fill(if (runCatching { item.problem() }.getOrDefault(false)) "fix" else "line", "text" to safe { item.detail() })
                if (!runCatching { item.open() }.getOrDefault(false)) WIFI.fill("static", "id" to anchor(key), "title" to item.title, "line_html" to line)
                else WIFI.fill("row", "id" to anchor(key), "fields_html" to fields(v, section, key), "title" to item.title, "line_html" to line, "label" to item.label)
            }
            // As the panel: a line that says what's missing and can be set is amber (fixable).
            // About's star line: the panel shows GitHub's address; here the row links to it, in a new tab (the address on its own line, as there).
            is SettingsItem.Info -> if (safe { item.title() } == CoreSettings.STAR_TITLE) {
                externalLink(CoreSettings.STAR_ADDRESS, CoreSettings.STAR_TITLE, safe { item.detail() })
            } else row(safe { item.title() }, safe { item.detail() }, fix = runCatching { item.fixable() }.getOrDefault(false))
            is SettingsItem.Note -> """<div class="row static note"><span>${esc(safe { item.text() })}</span></div>"""
            // Another section's page opens here as on the panel; what the link opens, its twin under its title (#518).
            // Only another app (Android's settings, the licences) is on the panel alone: say so, rather than drop the row.
            is SettingsItem.Link -> if (path == "/$SHARDS_PAGE" && item.detail == GLASSWORKS_SITE) {
                externalLink(GLASSWORKS_SITE, item.title, GLASSWORKS_SITE)
            } else item.section?.let { id ->
                """<a class="row" href="/${esc(id)}"><div><b>${esc(item.title)}</b>${if (item.detail.isNotEmpty()) "<span>${esc(item.detail)}</span>" else ""}</div><i class="chev" aria-hidden="true">›</i></a>"""
            } ?: SettingsChange.twinOf(item).takeIf { it.isNotEmpty() }?.let { group(v, path, section, item, item.title, it, prefix) }
                ?: row(item.title, item.detail, right = ON_THE_PANEL, dim = item.detail.isEmpty())
            is SettingsItem.Group -> group(v, path, section, item, item.title, item.items, prefix, over)
            // A view only the panel draws: its typed twin's rows here (#269).
            is SettingsItem.Native -> items(v, path, section, SettingsChange.twinOf(item), prefix)
            // A button on its row; one that asks first on the panel asks here too (ManageServer).
            // One only a Home Assistant administrator may run here says so, without its button, to a browser signed in with the code.
            is SettingsItem.Action -> if (item.needsHomeAssistant && !v.homeAssistant) {
                row(item.title, manageText("manage.action.admin"), fix = true)
            } else {
                val detail = safe { item.detail() }
                """<form class="row" method="post" action="/settings">${fields(v, section, key)}<div><b>${esc(item.title)}</b>${if (detail.isNotEmpty()) "<span>${esc(detail)}</span>" else ""}</div>""" +
                    """<button class="pill sm" type="submit" name="value" value="${SettingsItem.Action.RUN}">${esc(item.label)}</button></form>"""
            }
            // As the panel: green while it works, rose for a problem the person can fix, else quiet.
            is SettingsItem.Status -> {
                val tone = when {
                    runCatching { item.problem() }.getOrDefault(false) -> "bad"
                    runCatching { item.ok() }.getOrDefault(false) -> "ok"
                    else -> "off"
                }
                """<div class="st${if (tone == "bad") " bad" else ""}"><i class="dot $tone"></i><span>${esc(safe { item.text() })}</span></div>"""
            }
            // As the panel: without Home Assistant, a line says so; not connected, every row is dimmed (#261).
            is SettingsItem.States -> {
                val now = runCatching { item.shown() }.getOrDefault(StatesShown(null, emptyList(), dimmed = false))
                val list = now.rows
                """<div class="grp"><div class="gl">${esc(item.title)}</div>""" +
                    (now.note?.let { """<div class="row static note"><span>${esc(it)}</span></div>""" } ?: "") +
                    list.joinToString("") { r ->
                        val left = if (r.badges.isEmpty()) "<span>" + esc(r.name) + "</span>"
                        else SHEET.fill("srn", "name" to r.name, "chips_html" to r.badges.joinToString("") { SHEET.fill("chip", "text" to it) })
                        """<div class="sr${if (r.offByDefault || now.dimmed) " quiet" else ""}">$left<em>${esc(r.value)}</em></div>"""
                    } +
                    (if (!now.dimmed && list.any { it.offByDefault }) """<p class="foot">${esc(manageText("manage.section.dimmed"))}</p>""" else "") + "</div>"
            }
            is SettingsItem.Tiles -> tiles(item)
            is SettingsItem.Blueprints -> blueprints(v, item)
        }
    }

    /** [list] under [title], [owner]'s rows, their keys under its step too ([SettingsChange.keyed]). */
    private fun group(v: Viewer, path: String, section: String, owner: SettingsItem, title: String, list: List<SettingsItem>, prefix: String, over: OverLamp? = null): String {
        // The themes' lamps, each with its name, stand in place of their heading, as on the panel.
        val heading = if (over is LampThemes && list.any { it === over.choice }) "" else """<div class="gl">${esc(title)}</div>"""
        return """<div class="grp">$heading${items(v, path, section, list, "$prefix${step(section, owner, title)}/", over)}</div>"""
    }

    /** The key a form posts for [target], somewhere in [items]. */
    private fun keyOf(section: String, items: List<SettingsItem>, target: SettingsItem, prefix: String = ""): String? = items.firstNotNullOfOrNull { i ->
        val key = prefix + step(section, i, SettingsChange.titleOf(i))
        if (i === target) key else (i as? SettingsItem.Group)?.let { keyOf(section, it.items, target, "$key/") }
    }

    /** One step of an item's key in [section]: its copy key, else the section's name for its [title]. */
    private fun step(section: String, item: SettingsItem, title: String) = item.copyKey ?: ManageApi.keyFallback(section)(title)

    /** A choice whose options each need their line read first (#117): one under the other, each a button that posts it, the picked one marked. */
    private fun cards(v: Viewer, section: String, key: String, item: SettingsItem.Choice, lines: (String) -> String): String {
        val now = safe { item.value() }
        return SHEET.fill("each", "id" to anchor(key), "fields_html" to fields(v, section, key), "title" to item.title,
            "options_html" to runCatching { item.options() }.getOrDefault(emptyList()).joinToString("") { (id, name) ->
                SHEET.fill("one", "on" to if (id == now) " on" else "", "value" to id, "picked" to (id == now).toString(), "name" to name, "line" to safe { lines(id) })
            })
    }

    private fun css(argb: Int): String = String.format(Locale.ROOT, "#%06x", argb and 0xffffff)

    private fun externalLink(address: String, title: String, detail: String, tooltip: String? = null): String {
        val hint = tooltip?.let { """ title="${esc(it)}"""" }.orEmpty()
        return """<a class="row" href="https://${esc(address)}" target="_blank" rel="noopener noreferrer"$hint><div><b>${esc(title)}</b>""" +
            """<span class="lines">${esc(detail)}</span></div><i class="chev" aria-hidden="true">↗</i></a>"""
    }

    /** [text], as a link to the item at [key] on the same page when there is one. */
    private fun see(text: String, key: String?): String =
        key?.let { """<a class="see" href="#${anchor(it)}">${esc(text)}</a>""" } ?: esc(text)

    /** An item's place on its page, from its key ([SettingsChange.titleOf], a group's title first). */
    internal fun anchor(key: String) = "i-" + key.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /**
     * A pane's blueprints, as the panel's card: each button is a link to Home Assistant's own page in a new
     * tab, for both sign-ins, so the Manage page keeps no Home Assistant token and Home Assistant checks who
     * opens it. With the panel's code, a line says so. "In Home Assistant" comes from the panel's own check.
     */
    private fun blueprints(v: Viewer, item: SettingsItem.Blueprints): String {
        val card = runCatching { item.card(BlueprintSurface.MANAGE) }.getOrNull() ?: return ""
        val note = card.note ?: if (!v.homeAssistant) BLUEPRINTS_CODE else null
        fun link(label: String, url: String) = """<a class="pill sm" href="${esc(url)}" target="_blank" rel="noopener noreferrer">${esc(label)}</a>"""
        val rows = card.rows.joinToString("") { (bp, a) ->
            val act = when (a) {
                is BlueprintAction.Add -> link(manageText("manage.blueprints.addLink"), a.url)
                // blueprintCard gives a QR code on the panel only; the Manage page always links.
                is BlueprintAction.Phone -> error("no Phone action on the Manage page")
                is BlueprintAction.CreateAutomation -> """<span class="chip"><i class="dot ok"></i>${esc(manageText("manage.blueprints.installed"))}</span>""" + link(manageText("manage.blueprints.create"), a.url)
                BlueprintAction.Off -> """<button class="pill sm" type="button" disabled>${esc(manageText("manage.blueprints.add"))}</button>"""
            }
            """<div class="row bp"><div><b>${esc(bp.name)}</b><span>${esc(bp.summary)}</span></div><div class="act">$act</div></div>"""
        }
        return """<div class="grp"><div class="gl">${esc(manageText("manage.blueprints.title"))}</div>""" +
            note?.let { """<div class="st"><i class="dot off"></i><span>${esc(it)}</span></div>""" }.orEmpty() + rows + "</div>"
    }

    /** Readings as tiles, [SettingsItem.Tiles.columns] to a row, each with its last hour or how full it is. */
    private fun tiles(item: SettingsItem.Tiles): String {
        val list = runCatching { item.tiles() }.getOrDefault(emptyList())
        return """<div class="ptl" style="--cols:${item.columns.coerceIn(1, 6)}">""" + list.joinToString("") { t ->
            val unit = if (t.unit.isEmpty()) "" else """<u>${esc(t.unit)}</u>"""
            val meter = t.meter
            val under = when {
                meter != null -> """<i class="mt"><i style="width:${(meter.coerceIn(0f, 1f) * 100).toInt()}%"></i></i>"""
                (t.history?.size ?: 0) >= 2 -> spark(t.history!!)
                else -> ""
            }
            """<div class="pt"><small>${esc(t.name)}</small><b>${esc(t.value)}$unit</b>${if (t.detail.isNotEmpty()) "<span>${esc(t.detail)}</span>" else ""}$under</div>"""
        } + "</div>"
    }

    /** The last hour as a line, oldest first. */
    private fun spark(h: List<Float>): String {
        val lo = h.min(); val hi = h.max(); val span = (hi - lo).takeIf { it > 0f } ?: 1f
        val pts = h.mapIndexed { i, y -> "${num(i * 100f / (h.size - 1))},${num(22f - (y - lo) / span * 20f)}" }.joinToString(" ")
        return """<svg class="sp" viewBox="0 0 100 24" preserveAspectRatio="none" aria-hidden="true"><polyline points="$pts"/></svg>"""
    }

    /** The edit for [d.key] in [sec], or the question before a switch: the panel's sheet as a dialog. */
    private fun dialog(v: Viewer, path: String, sec: SettingsSection, d: Dialog): String {
        val item = ManageApi.find(sec, d.key) ?: return ""
        fun sheet(title: String, hint: String, body: String, action: String, problem: String?, more: String = "", cancel: String = path, low: Boolean = false) = SHEET.fill(
            // On a phone it stands at the bottom, near the thumb, unless there is something to type: the keyboard would cover it.
            "sheet", "low" to if (low) " low" else "", "fields_html" to fields(v, sec.id, d.key), "title" to title,
            // Enter submits the form's first button: make that the action, not Show or Clear.
            "enter_html" to SHEET.fill("enter", "action" to action),
            "hint_html" to if (hint.isEmpty()) "" else SHEET.fill("hint", "text" to hint), "body_html" to body,
            "problem_html" to problem?.let { SHEET.fill("problem", "text" to it) }.orEmpty(),
            "back" to cancel, "cancel" to manageText("manage.cancel"), "more_html" to more, "action" to action,
        )
        // As the panel's sheet: one under the other, a round mark before each; Save applies the marked one.
        fun options(title: String, now: String, list: List<Pair<String, String>>) = sheet(title, "", SHEET.fill(
            "options", "options_html" to list.withIndex().joinToString("") { (i, o) ->
                val first = if (list.none { it.first == now }) i == 0 else o.first == now
                SHEET.fill("option", "value" to o.first, "name" to o.second, "picked_html" to (if (o.first == now) " checked" else "") + if (first) " autofocus" else "")
            }), manageText("manage.edit.save"), (d as? Dialog.Edit)?.problem, low = true)
        return when (d) {
            is Dialog.Wifi -> (item as? SettingsItem.Wifi)?.let { wifi(it, d) { title, hint, body, action, problem -> sheet(title, hint, body, action, problem) } }.orEmpty()
            is Dialog.Confirm -> sheet(d.ask.title, d.ask.detail,
                """<input type="hidden" name="value" value="${esc(d.value)}"><input type="hidden" name="answer" value="${esc(d.answer)}">${from(d.from)}""", d.ask.action, null,
                cancel = if (d.from == FROM_OVERVIEW) TO_PANES else path, low = true)
            is Dialog.Edit -> when (item) {
                // A color: the browser's color picker, offering the same swatches as the panel's sheet.
                is SettingsItem.Text -> if (item.kind == SettingsItem.TextKind.COLOR) {
                    val now = Themes.colour(d.typed ?: safe { item.value() })?.let(Themes::hex) ?: Themes.hex(Themes.GLASSWORKS.dark.a)
                    val list = runCatching { item.suggestions() }.getOrDefault(emptyList()).mapNotNull { Themes.colour(it)?.let(Themes::hex) }
                    sheet(item.title, "", """<div class="cpk"><input type="color" name="value" value="$now" list="cpk-s" autofocus aria-label="${esc(item.title)}">""" +
                        """<datalist id="cpk-s">${list.joinToString("") { """<option value="$it"></option>""" }}</datalist></div>""", manageText("manage.edit.save"), d.problem)
                } else {
                    val mode = when (item.kind) { SettingsItem.TextKind.NUMBER -> "numeric"; SettingsItem.TextKind.DECIMAL -> "decimal"; SettingsItem.TextKind.ADDRESS -> "url"; else -> "text" }
                    sheet(item.title, item.hint, """<input class="fld" name="value" value="${esc(d.typed ?: safe { item.value() })}" inputmode="$mode" autocomplete="off" spellcheck="false" autofocus aria-label="${esc(item.title)}">""",
                        manageText("manage.edit.save"), d.problem)
                }
                is SettingsItem.Duration -> {
                    val now = runCatching { item.value() }.getOrDefault(0)
                    val all = (item.choices + now).distinct().sortedWith(compareBy<Int> { it == 0 }.thenBy { it })
                    options(item.title, now.toString(), all.map { it.toString() to safe { item.shown(it) }.removePrefix(settingsText("settings.edit.after")) })
                }
                // The stored password never comes back: the field starts empty and takes a new one.
                is SettingsItem.SignIn -> if (item.digits != null) {
                    val set = runCatching { item.isSet() }.getOrDefault(false)
                    sheet(item.title, manageText("manage.pin.about"), ManagePin.fields(set, askCurrent = set && !v.homeAssistant), manageText("manage.edit.save"), d.problem,
                        more = if (set) ManagePin.off() else "")
                } else {
                    val set = runCatching { item.isSet() }.getOrDefault(false)
                    // A secret alone (an API key) has no user name field, and its password field takes the focus.
                    val user = if (!item.askUser) "" else
                        """<input class="fld" name="user" value="${esc(d.typed ?: safe { item.user() })}" placeholder="${esc(manageText("manage.edit.user"))}" autocomplete="username" autocapitalize="none" spellcheck="false" autofocus aria-label="${esc(manageText("manage.edit.user"))}">"""
                    sheet(item.title, "",
                        """<div class="flds">$user""" +
                            """<input class="fld" type="password" name="password" value="" placeholder="${if (set) esc(manageText("manage.edit.newPassword")) else esc(manageText("manage.edit.password"))}" autocomplete="new-password"${if (item.askUser) "" else " autofocus"} aria-label="${esc(manageText("manage.edit.password"))}"${if (set) " aria-describedby=\"dlg-k\"" else ""}></div>""" +
                            if (set) SHEET.fill("keep", "text" to manageText("manage.edit.keepPassword")) else "",
                        manageText("manage.edit.save"), d.problem, more = if (set) """<button class="pill" type="submit" name="clear" value="1">${esc(manageText("manage.edit.clear"))}</button>""" else "")
                }
                is SettingsItem.Choice -> item.group?.let { group -> sheet(item.title, "", select(item, group), manageText("manage.edit.save"), d.problem) }
                    ?: options(item.title, safe { item.value() }, runCatching { item.options() }.getOrDefault(emptyList()))
                is SettingsItem.TimeRange -> {
                    val now = safe { item.value() }
                    val (from, to) = SettingsChange.parseRange(now) ?: (22 * 60 to 7 * 60)
                    fun time(name: String, label: String, min: Int) =
                        """<label class="tm"><span>${esc(label)}</span><input type="time" name="$name" value="${SettingsChange.hhmm(min)}" step="${item.stepMin * 60}" required></label>"""
                    sheet(item.title, "", """<label class="sw"><input type="checkbox" name="on" value="1"${if (now.isNotBlank()) " checked" else ""} autofocus> ${esc(manageText("manage.on"))}</label>""" +
                        """<div class="tms">${time("from", manageText("manage.edit.from"), from)}${time("to", manageText("manage.edit.to"), to)}</div>""", manageText("manage.edit.save"), d.problem)
                }
                else -> ""
            }
        }
    }

    /**
     * The Wi-Fi sheet's fields: the networks nearby in a `<select>` (the page has no scripts), a name typed instead,
     * which wins when given, the password, always empty, a line that says it crosses the network unencrypted, and, when
     * [Dialog.Wifi.code] is set (offline panel-code sessions), the panel's code as the code dialog asks for it.
     */
    private fun wifi(item: SettingsItem.Wifi, d: Dialog.Wifi, sheet: (String, String, String, String, String?) -> String): String {
        val near = runCatching { item.nearby() }.getOrDefault(emptyList())
        val typed = d.typed.orEmpty()
        val nearby = manageText("manage.wifi.nearby")
        val pick = if (near.isEmpty()) "" else WIFI.fill("pick", "label" to nearby, "options_html" to near.joinToString("") { n ->
            WIFI.fill("option", "name" to n, "selected" to if (n == typed) " selected" else "") })
        val body = WIFI.fill(
            "fields", "answer" to d.answer, "pick_html" to pick, "network" to if (typed in near) "" else typed, "label" to SettingsChange.WIFI_NAME,
            "hint" to if (near.isEmpty()) SettingsChange.WIFI_NAME else manageText("manage.wifi.other"),
            "password" to manageText("manage.edit.password"), "passwordHint" to SettingsChange.WIFI_PASSWORD, "plain" to manageText("manage.wifi.plain"),
        )
        val code = if (d.code) WIFI.fill("code", "text" to manageText("manage.wifi.code"), "label" to manageText("manage.code.label")) else ""
        return sheet(item.title, item.hint, body + code, SettingsChange.WIFI_JOIN, d.problem)
    }

    /**
     * A long choice as one `<select>`, its options under their groups (the time zone's regions), the picked
     * one selected. With none picked (a zone the list doesn't have), a first line says to pick, so Save
     * never sends the list's first option by accident.
     */
    private fun select(item: SettingsItem.Choice, group: (String) -> String): String {
        val now = safe { item.value() }
        val options = runCatching { item.options() }.getOrDefault(emptyList())
        val groups = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        for (o in options) groups.getOrPut(safe { group(o.first) }) { ArrayList() } += o
        val none = if (options.none { it.first == now }) """<option value="" disabled selected>${esc(PICK_ONE)}</option>""" else ""
        return """<select class="fld" name="value" required autofocus aria-label="${esc(item.title)}">$none""" + groups.entries.joinToString("") { (g, list) ->
            """<optgroup label="${esc(g)}">""" + list.joinToString("") { (id, name) ->
                """<option value="${esc(id)}"${if (id == now) " selected" else ""}>${esc(name)}</option>"""
            } + "</optgroup>"
        } + "</select>"
    }

    private fun safe(f: () -> Any?): String = try { f()?.toString().orEmpty() } catch (_: Throwable) { "" }

    private fun num(f: Float): String = SettingsChange.plain(f)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** A name with its value under it, as the panel's rows; [right]: a word at the row's end. */
    private fun row(title: String, value: String, right: String? = null, dim: Boolean = false, fix: Boolean = false, hint: String? = null) =
        """<div class="row static${if (dim) " quiet" else ""}${if (hint == null) "" else " hint"}"><div><b>${esc(title)}</b>${if (value.isNotEmpty()) "<span${if (fix) " class=\"fix\"" else ""}>${esc(value)}</span>" else ""}</div>""" +
            """${right?.let { "<em>${esc(it)}</em>" }.orEmpty()}${hint?.let { "<span>${esc(it)}</span>" }.orEmpty()}</div>"""

    /** The core's own section with [id] (Log's, About's) as a card, or nothing. */
    private fun ownCard(v: Viewer, s: PanelStatus, id: String, afterFirst: String = ""): String {
        val info = s.sections.firstOrNull { it.id == id }?.items.orEmpty()
        if (info.isEmpty() && afterFirst.isEmpty()) return ""
        val rows = if (afterFirst.isEmpty()) items(v, "/$id", id, info) else
            items(v, "/$id", id, info.take(1)) + afterFirst + items(v, "/$id", id, info.drop(1))
        return """<section class="card list">$rows</section>"""
    }

    fun log(s: PanelStatus, v: Viewer, entries: List<LogEntry>, level: LogEntry.Level, search: String): String {
        fun link(l: LogEntry.Level, label: String): String {
            val q = buildList { if (l != LogEntry.Level.INFO) add("level=" + l.name.lowercase()); if (search.isNotEmpty()) add("q=" + enc(search)) }
            return LOG.fill("level", "to" to "/log" + if (q.isEmpty()) "" else "?" + q.joinToString("&"), "on_html" to if (l == level) " aria-current=\"true\"" else "", "name" to label)
        }
        // The log's lines stay English (docs/i18n.md); a known source and the timestamp are in the panel's language.
        val lines = if (entries.isEmpty()) LOG.fill("empty", "text" to if (search.isNotEmpty() || level != LogEntry.Level.INFO) manageText("manage.log.noMatch") else manageText("manage.log.empty"))
        else entries.joinToString("") { e ->
            val known = LogSource.shown(e.source)
            LOG.fill("line", "time" to time(e.timeMs), "source" to (known ?: e.source), "english_html" to if (known == null) " lang=\"en\"" else "", "text" to e.text, "dot_html" to when (e.level) {
                LogEntry.Level.WARNING -> LOG.fill("dot", "tone" to "work", "word" to manageText("manage.log.oneWarning"))
                LogEntry.Level.ERROR -> LOG.fill("dot", "tone" to "bad", "word" to manageText("manage.log.oneError"))
                else -> ""
            })
        }
        val main = LOG.fill(
            "page", "title" to manageText("manage.nav.log"), "kept" to manageText("manage.log.retention"), "download" to manageText("manage.log.download"), "redacted" to manageText("manage.log.redacted"),
            "levels_html" to link(LogEntry.Level.INFO, manageText("manage.log.all")) + link(LogEntry.Level.WARNING, manageText("manage.log.warning")) + link(LogEntry.Level.ERROR, manageText("manage.log.error")),
            "level_html" to if (level == LogEntry.Level.INFO) "" else LOG.fill("keep", "level" to level.name.lowercase()),
            "search" to search, "find" to manageText("manage.log.search"), "findlabel" to manageText("manage.log.searchLabel"), "own_html" to ownCard(v, s, "log"), "lines_html" to lines,
        )
        return frame(s, "/log", manageText("manage.nav.log"), v, main)
    }

    // Sessions store the original description so that Log and existing sessions keep their format.
    private fun browserLabel(value: String): String {
        val browser = value.substringBefore(" on ")
        val os = value.substringAfter(" on ", "")
        return when {
            browser == "A browser" -> if (os.isEmpty()) manageText("manage.security.browser") else manageText("manage.security.os", "os" to os)
            os.isNotEmpty() -> manageText("manage.security.browserOs", "browser" to browser, "os" to os)
            else -> value
        }
    }

    /**
     * The signed-in browsers, API clients, then the core's Security section (#33's drawing 07: setup over the network,
     * the factory reset), then [more]: a frame's own cards, such as "Allow a new computer". [dialog] and [problem] as on
     * a settings page ([section]).
     */
    fun security(
        s: PanelStatus, v: Viewer, sessions: List<Session>, mine: String, notice: Notice?, more: String = "",
        dialog: Dialog? = null, problem: String? = null,
        clients: List<ManageClient> = emptyList(),
        pendingClients: List<PendingEnrollments.PublicRequest> = emptyList(),
        /** A token just created here, shown this once. */
        newToken: String? = null,
        /** What was typed in its form, which was refused ([tokenProblem]) or had to wait for this browser to sign in again. */
        typed: Map<String, String> = emptyMap(),
        tokenProblem: String? = null,
    ): String {
        val rows = sessions.joinToString("") { x ->
            val me = x.id == mine
            val detail = if (x.remember) manageText("manage.security.remembered", "date" to day(x.expiresMs)) else manageText("manage.security.last", "time" to ago(x.lastUsedMs))
            val who = when (x.with) { SignedInWith.HOME_ASSISTANT -> x.user?.let { " · $it" }.orEmpty(); SignedInWith.PANEL_CODE -> manageText("manage.security.code") }
            CLIENTS.fill("browser", "dom_id" to x.id.replace(DOM_ID_BAD, "_"), "name" to browserLabel(x.browser), "detail" to detail + who,
                "mine_html" to if (me) CLIENTS.fill("mine", "text" to manageText("manage.security.current")) else "", "csrf" to v.csrf, "id" to x.id, "label" to manageText("manage.nav.signOut"))
        }
        val now = clock()
        val pendingCards = pendingClients.filter { it.expiresMs > now }.joinToString("") { req ->
            val domId = req.id.replace(DOM_ID_BAD, "_")
            val scopesHtml = scopeTexts(req.scopes).joinToString("") { CLIENTS.fill("scope", "text" to it) }
            val approve = if (v.homeAssistant) {
                CLIENTS.fill("approve", "csrf" to v.csrf, "id" to req.id, "dom_id" to domId, "label" to manageText("manage.security.clientApprove"))
            } else {
                CLIENTS.fill("note", "text" to manageText("manage.security.clientAdminApprove"))
            }
            val deny = CLIENTS.fill("deny", "csrf" to v.csrf, "id" to req.id, "dom_id" to domId, "label" to manageText("manage.security.clientDeny"))
            CLIENTS.fill(
                "pending",
                "dom_id" to domId,
                "waiting" to manageText("manage.security.clientWaiting"),
                "heading_html" to pendingHeadingHtml(req),
                "hint" to manageText("manage.security.clientHint"),
                "may" to manageText("manage.oauth.may"),
                "scopes_html" to scopesHtml,
                "access" to manageText("manage.security.clientAccessLasts", "duration" to ManageUsbDebugging.formatRemaining(((req.ttlMs + 999L) / 1000L).coerceAtLeast(1L))),
                "service_html" to pendingServiceHtml(req.service),
                "code_label" to manageText("manage.security.clientCodeLabel"),
                "code" to req.verificationCode,
                "approve_html" to approve,
                "deny_html" to deny,
                "expires" to pendingExpires(req.expiresMs - now),
            )
        }
        val clientsCard = if (clients.isEmpty()) "" else {
            val items = clients.joinToString("") { c ->
                val domId = c.id.replace(DOM_ID_BAD, "_")
                val scopes = scopeTexts(c.scopes).joinToString("; ")
                val detail = manageText("manage.security.clientScopes", "scopes" to scopes) + " · " +
                    manageText("manage.security.clientApprovedBy", "user" to c.approvedBy) + " · " +
                    manageText("manage.security.clientExpires", "date" to day(c.expiresMs))
                CLIENTS.fill(
                    "client",
                    "dom_id" to domId,
                    "name" to displayClientName(c.name),
                    "detail" to detail,
                    "csrf" to v.csrf,
                    "id" to c.id,
                    "label" to manageText("manage.security.clientRevoke"),
                )
            }
            CLIENTS.fill("card", "title" to manageText("manage.security.clients"), "rows_html" to items)
        }
        val tokenCard = if (v.homeAssistant) createToken(v, mcpOnly = false, typed = typed, problem = tokenProblem) else ""
        val err = problem?.let { """<p class="err" role="alert">${esc(it)}</p>""" }.orEmpty()
        val main = """<h1 class="ph">${esc(manageText("manage.nav.security"))}</h1><p class="sub">${esc(manageText("manage.security.intro"))}</p>$err${newToken?.let(::madeToken).orEmpty()}$pendingCards
<section class="card list"><div class="lh hd"><h2>${esc(manageText("manage.security.browsers"))}</h2></div>$rows</section>$clientsCard$tokenCard${ownCard(v, s, SECURITY)}$more"""
        val sec = s.sections.firstOrNull { it.id == SECURITY }
        val overlay = if (dialog != null && sec != null) dialog(v, "/$SECURITY", sec, dialog) else ""
        return frame(s, "/$SECURITY", manageText("manage.nav.security"), v, main, notice, overlay)
    }

    /** Plain scope texts in fixed [ManageScope.entries] order, never raw wire names. */
    private fun scopeTexts(scopes: Set<ManageScope>): List<String> =
        ManageScope.entries.filter { it in scopes }.map { manageText("manage.oauth.scope.${it.wire}") }

    /**
     * Heading for a pending client request: escapes and bidi-isolates the stranger's name inside the localized sentence,
     * and names non-default services in plain words instead of the raw service id.
     */
    private fun pendingHeadingHtml(req: PendingEnrollments.PublicRequest): String {
        val cleanName = displayClientName(req.name)
        val raw = when (req.service) {
            ClientStore.DEFAULT_SERVICE -> manageText("manage.security.clientWants", "name" to NAME_SLOT)
            ManageApi.MCP_SERVICE -> manageText("manage.security.clientWantsMcp", "name" to NAME_SLOT)
            else -> manageText("manage.security.clientWantsOther", "name" to NAME_SLOT)
        }
        return esc(raw).replace(NAME_SLOT, CLIENTS.fill("name", "name" to cleanName))
    }

    private fun pendingServiceHtml(service: String): String {
        if (service == ClientStore.DEFAULT_SERVICE || service == ManageApi.MCP_SERVICE) return ""
        val clean = displayClientName(service)
        val raw = manageText("manage.security.clientService", "service" to NAME_SLOT)
        return CLIENTS.fill("ameta", "text_html" to esc(raw).replace(NAME_SLOT, CLIENTS.fill("name", "name" to clean)))
    }

    private fun pendingExpires(leftMs: Long): String =
        if (leftMs < 60_000L) manageText("manage.security.clientExpiresSoon")
        else manageText("manage.security.clientExpiresIn", "min" to (leftMs + 59_999L) / 60_000L)

    /**
     * Strips ISO control and invisible format characters, keeps ZWJ/ZWNJ only inside visible words/emoji (so Arabic,
     * Persian, Hindi and emoji sequences stay readable while invisible-only names fall back to Unknown), collapses
     * line breaks/whitespace, and caps length.
     */
    private fun displayClientName(raw: String): String {
        val cps = ArrayList<Int>(raw.length.coerceAtMost(MAX_CLIENT_NAME + 8))
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            val ws = Character.isWhitespace(cp) || type == Character.LINE_SEPARATOR.toInt() ||
                type == Character.PARAGRAPH_SEPARATOR.toInt() || type == Character.SPACE_SEPARATOR.toInt()
            when {
                ws -> if (cps.isNotEmpty() && cps.last() != ' '.code) cps += ' '.code
                isJoinerCodePoint(cp) -> cps += cp
                isInvisibleFormat(cp, type) -> Unit
                else -> cps += cp
            }
        }
        val out = StringBuilder(cps.size.coerceAtMost(MAX_CLIENT_NAME))
        var hasVisible = false
        for (idx in cps.indices) {
            val cp = cps[idx]
            if (isJoinerCodePoint(cp)) {
                val prevOk = out.isNotEmpty() && out.last() != ' ' && !isJoinerCodePoint(cps[idx - 1])
                val nextOk = idx + 1 < cps.size && cps[idx + 1] != ' '.code && !isJoinerCodePoint(cps[idx + 1])
                if (prevOk && nextOk) out.appendCodePoint(cp)
            } else if (isVariationSelector(cp)) {
                if (out.isNotEmpty() && out.last() != ' ') out.appendCodePoint(cp)
            } else if (cp == ' '.code) {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else {
                hasVisible = true
                out.appendCodePoint(cp)
            }
        }
        val clean = out.toString().trim()
        if (!hasVisible || clean.isEmpty()) return manageText("manage.unknown")
        if (clean.length <= MAX_CLIENT_NAME) return clean
        val cut = if (Character.isHighSurrogate(clean[MAX_CLIENT_NAME - 2])) MAX_CLIENT_NAME - 2 else MAX_CLIENT_NAME - 1
        return clean.substring(0, cut) + "…"
    }

    private fun isJoinerCodePoint(cp: Int): Boolean = cp == 0x200C || cp == 0x200D

    private fun isVariationSelector(cp: Int): Boolean =
        cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF

    private fun isInvisibleFormat(cp: Int, type: Int): Boolean =
        Character.isISOControl(cp) || type == Character.FORMAT.toInt() ||
            cp == 0x034F || cp == 0x115F || cp == 0x1160 || cp == 0x17B4 || cp == 0x17B5 ||
            cp == 0x2800 || cp == 0x3164 || cp == 0xFFA0

    /**
     * For an app that can't sign in by itself: a token to paste, on the MCP Server's page ([mcpOnly]) and on Security.
     * [made]: the one just created, shown this once. Only reading is ticked at first.
     */
    fun createToken(v: Viewer, mcpOnly: Boolean, typed: Map<String, String> = emptyMap(), problem: String? = null): String = CLIENTS.fill(
        "create", "csrf" to v.csrf, "title" to manageText("manage.token.title"), "text" to manageText("manage.token.text"),
        "name" to manageText("manage.token.name"), "typed" to typed["name"].orEmpty(), "open_html" to if (typed.isEmpty()) "" else " open",
        "service_html" to if (mcpOnly) CLIENTS.fill("mcp") else
            CLIENTS.fill("service", "use" to manageText("manage.token.for"), "mcp" to manageText("manage.token.mcp"), "api" to manageText("manage.token.api"),
                "picked_html" to if (typed["service"] == ClientStore.DEFAULT_SERVICE) " selected" else ""),
        "may" to manageText("manage.oauth.may"), "make" to manageText("manage.token.create"), "close" to manageText("manage.panels.fold"),
        "problem_html" to problem?.let { SHEET.fill("problem", "text" to it) }.orEmpty(),
        "scopes_html" to ManageScope.entries.joinToString("") { scope ->
            OAUTH.fill("scope", "name" to "scope." + scope.wire, "text" to manageText("manage.oauth.scope.${scope.wire}"), "checked_html" to ticked(scope, typed.keys.takeIf { it.isNotEmpty() }))
        },
    )

    /** The token just made, at the top of its page, with a button that copies it. */
    fun madeToken(token: String): String = CLIENTS.fill("token", "title" to manageText("manage.token.made"), "text" to manageText("manage.token.once"), "token" to token,
        "copy" to manageText("manage.token.copy"), "copied" to manageText("manage.panels.copied"))

    /** A scope's box: as it was left ([ticked], the form's names), or how it starts. */
    private fun ticked(scope: ManageScope, ticked: Set<String>?) =
        if (if (ticked == null) scope == ManageScope.DIAGNOSTICS else "scope." + scope.wire in ticked) " checked" else ""

    private fun liveReload(path: String, inS: Int = LIVE_RELOAD_S) = """<meta http-equiv="refresh" content="$inS;url=${esc(path)}">"""

    private fun liveLine(path: String, follows: String, paused: Boolean) =
        if (paused) """<p class="sub">${esc(livePaused(follows))} <a href="${esc(path)}">${esc(manageText("manage.live.resume"))}</a></p>"""
        else """<p class="sub">${esc(liveOn(follows))} <a href="${esc(path)}?$LIVE_PARAM=off">${esc(manageText("manage.live.pause"))}</a></p>"""

    private fun optimized(v: Viewer, report: OptimizationReport): String {
        val state = report.state
        val value = when (state) {
            Optimization.YES -> manageText("manage.about.yes")
            Optimization.NO -> manageText("manage.about.no")
            Optimization.CHECKING -> manageText("manage.about.checking")
            Optimization.RUNNING -> manageText("manage.about.optimizing")
            Optimization.INCONCLUSIVE, Optimization.UNKNOWN -> manageText("manage.about.unchecked")
        }
        val label = manageText("manage.about.optimized")
        val hint = when {
            state == Optimization.YES -> null
            report.failed -> manageText("manage.about.optimizeFailed")
            state == Optimization.NO && report.attempted -> manageText("manage.about.stillSlow")
            report.canOptimize -> manageText("manage.about.optimizeHint")
            state == Optimization.NO -> manageText("manage.about.idle")
            else -> null
        }
        if (report.canOptimize) {
            val title = manageText("manage.about.optimizeResult", "label" to label, "value" to value)
            return ABOUT.fill("optimize", "title" to title, "hint" to hint.orEmpty(),
                "csrf_html" to csrf(v), "label" to manageText("manage.about.optimize"))
        }
        return row(label, "", right = value, hint = hint)
    }

    private fun commitRow(raw: String): String {
        val sha = ManageFleet.normalizedCommit(raw) ?: return ""
        val title = manageText("manage.about.commit")
        val short = sha.take(7)
        if (sha.length != 40) return row(title, "", right = short)
        return externalLink("${CoreSettings.STAR_ADDRESS}/commit/$sha", title, short, tooltip = sha)
    }

    fun about(s: PanelStatus, v: Viewer, status: OptimizationReport? = null, paused: Boolean = false, problem: String? = null): String {
        val live = status?.state?.refresh == true
        val line = if (live) liveLine("/about", manageText("manage.live.optimization"), paused) else ""
        val reload = if (live && !paused) liveReload("/about") else ""
        val own = ownCard(v, s, "about", status?.let { optimized(v, it) }.orEmpty())
        val rows = s.about.joinToString("") { (k, value) -> row(k, "", right = value) } + commitRow(s.gitCommit)
        val main = """<h1 class="ph">${esc(manageText("manage.nav.about"))}</h1><p class="sub">${esc(manageText("manage.about.intro"))}</p>${problem?.let { SHEET.fill("problem", "text" to it) }.orEmpty()}$line$own<section class="card list">$rows</section>"""
        return frame(s, "/about", manageText("manage.nav.about"), v, main, head = reload)
    }

    /** An app asks to use the MCP server ([ManageOAuth]). Only reading is ticked at first, whatever it asked for. */
    fun oauth(name: String, v: Viewer, ask: ManageOAuth.Ask, problem: String?, ticked: Set<String>? = null): String {
        val rows = ManageScope.entries.filter { it in ask.scopes }.joinToString("") { scope ->
            OAUTH.fill("scope", "name" to "scope." + scope.wire, "text" to manageText("manage.oauth.scope.${scope.wire}"),
                "checked_html" to ticked(scope, ticked))
        }
        val form = OAUTH.fill("form", "csrf" to v.csrf, "request" to ask.id, "scopes_html" to rows, "may" to manageText("manage.oauth.may"),
            "connect" to manageText("manage.oauth.connect"), "cancel" to manageText("manage.cancel"))
        val text = problem ?: manageText("manage.oauth.goes", "name" to ask.app.name, "where" to ask.goesTo)
        return PageShell.qrPage(name, manageText("manage.oauth.title", "name" to ask.app.name), esc(text), if (problem != null) Look.PROBLEM else Look.START,
            button = form, extraCss = SIGN_IN_CSS + OAUTH_CSS).inPanelLanguage()
    }

    /** The answer, on its way back to the app at [to]. A link too: a browser may ask before it opens an app by itself. */
    fun oauthDone(name: String, ask: ManageOAuth.Ask, to: String, connected: Boolean): String {
        val title = if (connected) manageText("manage.oauth.done") else manageText("manage.oauth.refused")
        val button = OAUTH.fill("back", "to" to to, "text" to manageText("manage.oauth.back", "name" to ask.app.name))
        return PageShell.qrPage(name, title, esc(manageText("manage.oauth.close")), if (connected) Look.DONE else Look.START, button = button)
            .replaceFirst("<title>", OAUTH.fill("go", "to" to to) + "<title>").inPanelLanguage()
    }

    /** What to type into Home Assistant's MCP integration. [secret]: null for a browser that isn't an administrator's. */
    fun addToHomeAssistant(address: String, id: String, secret: String?): String {
        fun value(title: String, value: String) = OAUTH.fill("value", "title" to title, "value" to value)
        val rows = if (secret == null) OAUTH.fill("note", "text" to manageText("manage.oauth.ha.admin")) else
            value(manageText("manage.oauth.ha.address"), address) + value(manageText("manage.oauth.ha.id"), id) + OAUTH.fill("secret", "title" to manageText("manage.oauth.ha.secret"), "show" to manageText("manage.oauth.ha.show"), "hide" to manageText("manage.oauth.ha.hide"), "value" to secret) +
                OAUTH.fill("open", "to" to ADD_MCP, "text" to manageText("manage.oauth.ha.open"))
        return OAUTH.fill("card", "title" to manageText("manage.oauth.ha.title"), "text" to manageText("manage.oauth.ha.text"), "rows_html" to rows)
    }

    /** Backup, its cards made by [ManageBackup]. */
    fun backup(s: PanelStatus, v: Viewer, main: String): String = frame(s, "/$BACKUP", manageText("manage.nav.backup"), v, main)

    /**
     * All panels (#466): every panel in Home Assistant, each with Manage, and Copy settings. The browser fills
     * both in ([PANELS_SCRIPT]) with its own Home Assistant sign-in at [ha], this panel's local Home Assistant
     * address; null when it has none, and the page says so. [session]: this browser's Manage session's public id: the
     * tab keeps its Home Assistant sign-in for that session only, so a later sign-in here can't use it. [run]: names this start
     * of the app, so the page can tell that it restarted.
     */
    fun panels(s: PanelStatus, v: Viewer, ha: String?, session: String, noHa: String? = null, haSignIn: Boolean = false, run: String = ""): String {
        val first = when {
            ha != null -> FINDING
            noHa != null -> noHa
            else -> manageText("manage.panels.noHa")
        }
        val scriptText = if (ha == null) "" else
            """ data-words="${esc(panelWords().toString())}" data-start-error="${esc(manageText("manage.panels.startError"))}" """
        val main = PANELS_HEAD.fill("head", "title" to manageText("manage.nav.panels"), "about" to manageText("manage.panels.intro"), "mark_html" to PageShell.mark(Look.DONE, "dm")) + """
<div id="gw-panels" data-ha="${esc(ha.orEmpty())}" data-session="${esc(session)}" data-ha-signin="${if (haSignIn) "1" else ""}" data-run="${esc(run)}" data-csrf="${esc(v.csrf)}"$scriptText><section class="card list" id="gw-list"><div class="lh"><b>${esc(manageText("manage.panels.heading"))}</b></div>
<div class="row static note"><span>${esc(first)}</span></div></section><section class="card list" id="gw-copy" hidden></section></div>
${if (ha == null) "" else """<noscript><style>#gw-list .note{display:none}</style><section class="card list"><div class="row static note"><span>${esc(NEEDS_SCRIPT)}</span></div></section></noscript>"""}
${if (ha == null) "" else """<script src="$PANELS_BOOT" async></script><script type="module" src="$PANELS_SCRIPT"></script>"""}"""
        return frame(s, PANELS, manageText("manage.nav.panels"), v, main, css = PANELS_CSS)
    }

    /**
     * This panel's screen ([ManageRemote]): a picture on request, and control of it where Security allows that. [shown]:
     * the app has a screen to show. Only for a browser signed in with Home Assistant; the rest get the reason. [signIn]: Home
     * Assistant has to say who it is first, so the page starts with Continue.
     */
    fun remote(s: PanelStatus, v: Viewer, shown: Boolean, allowed: Boolean, signIn: Boolean = false): String {
        val lead = REMOTE.fill("head", "title" to manageText("manage.nav.remote"), "intro" to manageText("manage.remote.intro"))
        val body = when {
            !v.homeAssistant -> REMOTE.fill("why", "text" to manageText("manage.remote.admin"))
            !shown -> REMOTE.fill("why", "text" to manageText("manage.screen.none"))
            else -> REMOTE.fill("screen", "csrf" to v.csrf, "allowed" to if (allowed) "1" else "", "signin" to if (signIn) "1" else "", "words" to remoteWords().toString(), "script" to manageText("manage.remote.script"),
                "path" to ManageRemote.PATH, "loading" to manageText("manage.remote.loading"), "reload" to manageText("manage.panels.reload")) +
                if (allowed) "" else REMOTE.fill("allow", "title" to manageText("manage.remote.off"), "text" to manageText("manage.remote.offText"),
                    "href" to "/$SECURITY", "label" to manageText("manage.nav.security"))
        }
        return frame(s, ManageRemote.PATH, manageText("manage.nav.remote"), v, lead + body + REMOTE.fill("style"))
    }

    fun notFound(s: PanelStatus, v: Viewer): String =
        frame(s, "", manageText("manage.missing.title"), v, """<h1 class="ph">${esc(manageText("manage.missing.title"))}</h1><p class="sub">${esc(manageText("manage.missing.text"))} <a href="/">${esc(manageText("manage.missing.home"))}</a>.</p>""")

    // ------------------------------------------------------------------ words

    private fun fmt(p: String) = SimpleDateFormat(p, Locale.forLanguageTag(manageText.language())).apply { timeZone = zone }

    /** Today: `09:41:07`. Earlier: `11 Nov 09:41`. */
    fun time(ms: Long): String = time(ms, "HH:mm:ss")

    private fun time(ms: Long, today: String): String =
        fmt(if (fmt("yyyyMMdd").format(Date(ms)) == fmt("yyyyMMdd").format(Date(clock()))) today else "d MMM HH:mm").format(Date(ms))

    private fun day(ms: Long) = fmt("d MMM").format(Date(ms))

    /** A day with its year, as the panel's language writes it. */
    fun date(ms: Long): String =
        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.forLanguageTag(manageText.language())).apply { timeZone = zone }.format(Date(ms))

    private fun ago(ms: Long): String {
        val m = (clock() - ms).coerceAtLeast(0) / 60_000
        return when {
            m < 2 -> manageText("manage.ago.now")
            m < 60 -> manageText("manage.ago.minutes", "count" to m)
            m < 120 -> manageText("manage.ago.hour")
            m < 24 * 60 -> manageText("manage.ago.hours", "count" to m / 60)
            m < 48 * 60 -> manageText("manage.ago.yesterday")
            else -> manageText("manage.ago.days", "count" to m / (24 * 60))
        }
    }

    companion object {
        private val REMOTE = Fragments("/dev/glassworks/manage/remote.html")

        /** Sections drawn on a page of their own under "System" in the nav, not under "Panel". */
        val OWN_PAGES get() = mapOf("log" to manageText("manage.nav.log"), BACKUP to manageText("manage.nav.backup"), "security" to manageText("manage.nav.security"), "about" to manageText("manage.nav.about"))

        /** The Wi-Fi row's and sheet's markup (#660). */
        private val WIFI = Fragments("/dev/glassworks/manage/wifi.html")
        private val ABOUT = Fragments("/dev/glassworks/manage/about.html")
        private val SHEET = Fragments("/dev/glassworks/manage/sheet.html")
        private val LOG = Fragments("/dev/glassworks/manage/log.html")
        private val PANELS_HEAD = Fragments("/dev/glassworks/manage/panels.html")
        private val CLIENTS = Fragments("/dev/glassworks/manage/clients.html")
        private val OAUTH = Fragments("/dev/glassworks/manage/oauth.html")
        private val DOM_ID_BAD = Regex("[^A-Za-z0-9_-]")
        private const val NAME_SLOT = "\u0001"
        private const val MAX_CLIENT_NAME = 64

        /** The Security page's id; the core's section of that id draws on it ([security]). */
        const val SECURITY = "security"

        /** Backup's id: the settings as a file, only on this page ([ManageBackup]). */
        const val BACKUP = "backup"

        /** All panels (#466), after the Overview in the nav. */
        const val PANELS = "/panels"
        const val PANELS_SCRIPT = "/manage/js/panels.js"
        /** Says so if [PANELS_SCRIPT] can't start, rather than "Finding your panels…" for good. */
        const val PANELS_BOOT = "/manage/js/panels-boot.js"
        /** Disables Manage → Security submit buttons while a frame-agent ADB action is in flight. */
        const val SECURITY_SCRIPT = "/manage/js/security.js"

        /** All panels while its script starts (a slow panel or phone can take seconds), and without scripts (#466 run). */
        val FINDING: String get() = manageText("manage.panels.find")
        val NEEDS_SCRIPT: String get() = manageText("manage.panels.script")

        /** All panels' own styles, in a file among the app's resources. Read on first use. */
        val PANELS_CSS: String by lazy {
            ManagePages::class.java.getResourceAsStream("/dev/glassworks/manage/panels.css")!!.use { it.readBytes().toString(Charsets.UTF_8) }.substringAfter("*/")
        }

        /** The lights of the pages before anyone is signed in: Glassworks' own. */
        private val LIGHTS: String by lazy { ManageOverview.lights(Themes.GLASSWORKS) }

        /** The lamp and the Overview, likewise. */
        val LAMP_CSS: String by lazy {
            ManagePages::class.java.getResourceAsStream("/dev/glassworks/manage/lamp.css")!!.use { it.readBytes().toString(Charsets.UTF_8) }.substringAfter("*/")
        }

        /** The form field that says which page a switch was on, and its one value. */
        const val FROM = "from"
        const val FROM_OVERVIEW = "overview"
        /** The Overview, at its panes. */
        const val TO_PANES = "/#panes"

        /** The sidebar's foot for a browser signed in with the code the panel showed. */
        /** How often a page with a live row ([DockRow], [CoreSettings.VITRO_DETAILS]) reloads, in seconds: about as often as the panel's menu reads it (2 s). */
        const val LIVE_RELOAD_S = 3

        /** How long the Overview gives a check for updates before it loads again. */
        private const val UPDATE_CHECK_S = 8
        /** The query parameter that pauses it (`?live=off`), and the line that says which it does, for what it follows. */
        const val LIVE_PARAM = "live"
        val LIVE_DOCK: String get() = manageText("manage.live.dock")
        val LIVE_DASHBOARD: String get() = manageText("manage.live.dashboard")
        val LIVE_DOWNLOAD: String get() = manageText("manage.live.download")

        /** Whether [items], or a group in them, show tiles of a job in progress ([SettingsItem.Tiles.live]). */
        fun liveTiles(items: List<SettingsItem>): Boolean =
            items.any { (it is SettingsItem.Tiles && it.live) || (it is SettingsItem.Group && liveTiles(it.items)) }
        fun liveOn(follows: String) = manageText("manage.live.on", "LIVE_RELOAD_S" to LIVE_RELOAD_S, "follows" to follows)
        fun livePaused(follows: String) = manageText("manage.live.paused", "follows" to follows)
        val SIGNED_IN_WITH_CODE: String get() = manageText("manage.nav.code")

        /** A sign-in's Show on the page of a browser signed in with the panel's code. */

        /** A row that opens another app on the panel (its settings, the licences). */
        val ON_THE_PANEL: String get() = manageText("manage.edit.local")
        /** A long choice's first line while nothing in it is picked. */
        val PICK_ONE: String get() = manageText("manage.edit.pick")
        /** The Blueprints card's line with the panel's code: Manage doesn't know who you are in Home Assistant. */
        val BLUEPRINTS_CODE: String get() = manageText("manage.blueprints.code")

        /** `up 3 days, 4 h`, `up 5 h, 12 min`, `up 3 min`. */
        fun duration(ms: Long): String {
            val min = ms / 60_000
            val h = min / 60
            val d = h / 24
            return when {
                d >= 1 -> manageText("manage.duration.days", "days" to d, "hours" to h % 24)
                h >= 1 -> manageText("manage.duration.hours", "h" to h, "minutes" to min % 60)
                else -> manageText("manage.duration.minutes", "min" to min)
            }
        }

        /** Home Assistant's own setup for an MCP server, in whichever Home Assistant this browser uses. */
        const val ADD_MCP = "https://my.home-assistant.io/redirect/config_flow_start/?domain=mcp"

        private const val OAUTH_CSS = """
.may{display:grid;gap:14px;margin:0 0 22px;padding:0;border:0}.may legend{color:var(--muted);font-size:13px;padding:0 0 12px}.may .sw{color:var(--fg)}
.two{display:flex;gap:18px;align-items:center;flex-wrap:wrap}"""

        private const val SIGN_IN_CSS = """h1{font-size:30px}@media (min-width:720px){h1{font-size:52px;letter-spacing:-.03em}.copy p{font-size:18px}}
.rem{margin-top:18px}.alt{font-size:15px}.act form{margin:0}"""

        /**
         * The legacy build's chip (#29). Its limits show on hover, on focus (keyboard) and on a tap, which focuses the
         * button. No script: the page's CSP allows none.
         */
        private val LEGACY_CHIP: String get() {
            val name = esc(manageText("manage.overview.legacyChip"))
            val tip = esc(manageText("manage.overview.legacy"))
            return """<span class="lg"><button class="chip" type="button" aria-describedby="lgtip">$name</button><span class="tip" id="lgtip" role="tooltip">$tip</span></span>"""
        }

        val MANAGE_CSS = """:root{--faint:#7a7a84;--bad-ink:var(--rose);--track:rgba(255,255,255,.17);--knob:#0a0b0f}@media (prefers-color-scheme:light){:root{--faint:#5f626d;--bad-ink:#be123c;--track:rgba(16,20,32,.18);--knob:#fff}}
body{display:block;background:var(--bg);overflow-x:hidden}.side,.main{--side:clamp(240px,15em,360px)}.main:focus{outline:none}
.skip{position:fixed;left:12px;top:12px;z-index:20;padding:10px 18px;border-radius:999px;background:var(--btn);color:var(--btx);font-size:15px;font-weight:500;text-decoration:none}.skip:not(:focus){width:1px;height:1px;padding:0;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.dot{display:inline-block;width:8px;height:8px;border-radius:50%;flex:none;background:var(--faint)}.dot.ok{background:var(--green)}.dot.work{background:var(--amber)}.dot.bad{background:var(--rose)}.dot.off{background:var(--faint)}
.side{position:fixed;inset:0 auto 0 0;width:var(--side);padding:26px 14px 18px;border-right:1px solid var(--edge);background:var(--bg);z-index:3;display:flex;flex-direction:column;overflow:auto}
.brand{display:flex;gap:12px;align-items:center;padding:0 12px 18px;line-height:1.25}.brand .bm{width:34px;height:34px;flex:none}.brand>div{min-width:0;overflow-wrap:anywhere}.brand b{display:block;font-size:17px;font-weight:500}.brand small{color:var(--muted);font-size:13.5px}
nav{display:flex;flex-direction:column;gap:1px;flex:1}nav .nh{margin:18px 12px 4px;font-size:11.5px;letter-spacing:.14em;text-transform:uppercase;color:var(--faint);font-weight:500}
.ni{display:flex;align-items:center;justify-content:space-between;padding:8px 12px;border-radius:12px;text-decoration:none;font-size:15.5px;color:var(--muted);border:1px solid transparent}
.ni:hover{background:var(--hover);color:var(--fg)}.ni.on{color:var(--fg);background:var(--glass);border-color:var(--edge)}.ni.grey{color:var(--faint)}
.who{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:4px 8px;border-top:1px solid var(--edge);margin-top:18px;padding:16px 12px 0;font-size:14px;color:var(--muted)}
.who>span{display:flex;align-items:center;gap:8px;min-width:0}.who .nm{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.who button{background:none;border:0;color:var(--muted);font:inherit;cursor:pointer;padding:0;white-space:nowrap;flex:none}.who button:hover{color:var(--fg)}
.top{display:none}
.main{margin-left:var(--side);padding:34px 44px 64px;max-width:1240px}
.card{background:var(--glass);border:1px solid var(--edge);border-radius:22px;margin-bottom:18px}
.pill{display:inline-block;padding:10px 18px;border-radius:999px;background:var(--glass);border:1px solid var(--edge);color:var(--fg);font:inherit;font-size:15px;font-weight:500;cursor:pointer;text-decoration:none}.pill[hidden]{display:none}
.pill:hover{background:var(--hover)}.pill.danger::before{content:"";display:inline-block;width:7px;height:7px;margin-right:9px;border-radius:50%;background:var(--rose);vertical-align:1.5px}.pill.primary.danger::before{background:#e11d48}.pill.primary{background:var(--btn);color:var(--btx);border-color:transparent}
.list{max-width:860px;padding:0;border:0;border-radius:0;background:none;margin-bottom:26px}.lh{display:flex;justify-content:space-between;align-items:baseline;padding:16px 0 12px;border-bottom:1px solid var(--edge)}.lh b{font-weight:500;font-size:17px}.lh span{color:var(--muted);font-size:14px}
.lh h2{margin:0;font-size:12px;font-weight:500;letter-spacing:.14em;text-transform:uppercase;color:var(--faint)}#panes,.lh.hd{border-bottom:0;padding:26px 0 4px}.lh.hd span{font-weight:400}#panes{padding:26px 0 0;scroll-margin-top:12px}
.row{display:flex;align-items:center;gap:16px;padding:14px 0;border-bottom:1px solid var(--edge);text-decoration:none;min-height:62px}.row:last-child{border-bottom:0}.grp+.row{border-top:1px solid var(--edge)}
.row.hint{flex-wrap:wrap;row-gap:4px}.row.hint>span{flex-basis:100%}
.row.go{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:4px 20px;align-items:center}.row.go b{overflow-wrap:anywhere}
.row>div{flex:1;min-width:0}.row b{display:block;font-weight:400;font-size:16.5px;overflow-wrap:anywhere}.row span{display:block;color:var(--muted);font-size:15px;overflow-wrap:anywhere}.row em{font-style:normal;color:var(--muted);text-align:right;overflow-wrap:anywhere;max-width:55%}
.row form{margin:0}.row .me{display:inline;font-size:inherit}
.grp .lh{border-bottom:1px solid var(--edge)}.grp:not(:first-child) .lh{padding-top:22px}
.chip{display:inline-flex;align-items:center;gap:${Tokens.Chip.GAP}px;padding:${Tokens.Chip.PAD_V}px ${Tokens.Chip.PAD_END}px ${Tokens.Chip.PAD_V}px ${Tokens.Chip.PAD_START}px;border-radius:999px;border:1px solid var(--edge);background:var(--glass);font-size:${Tokens.Chip.TEXT}px;line-height:1.35;color:var(--muted);white-space:nowrap;flex:none}
.chip .dot{width:${Tokens.Chip.DOT}px;height:${Tokens.Chip.DOT}px}
.lgm{position:relative}.lg{display:inline-flex;vertical-align:middle;margin-left:10px}.lg .chip{font-family:inherit;cursor:help}
.lg .chip:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}.lg:hover .tip,.lg:focus-within .tip{display:block}
.lg .tip{display:none;position:absolute;left:0;top:calc(100% + 8px);z-index:4;max-width:420px;padding:12px 16px;border-radius:14px;border:1px solid var(--edge);background:var(--bg-2);color:var(--fg);font-size:14px;line-height:1.45;white-space:normal}
.ni .nt{flex:1;min-width:0;line-height:1.25;overflow-wrap:anywhere;hyphens:auto}.ni .dot{margin-left:10px}
details.off summary{list-style:none;cursor:pointer;display:flex;justify-content:space-between;align-items:center;padding:8px 12px;font-size:11.5px;letter-spacing:.12em;text-transform:uppercase;color:var(--faint);font-weight:500}
details.off summary::-webkit-details-marker{display:none}details.off summary::after{content:"›";font-size:18px;letter-spacing:0;transition:transform .15s}details.off[open] summary::after{transform:rotate(90deg)}
.phr{display:flex;align-items:center;gap:14px;margin:0 0 6px}.phr .ph{flex:1;min-width:0;margin:0;overflow-wrap:anywhere}
.pg{margin-top:14px}.phr{max-width:860px}
.tgf{margin:0;flex:none}.tg{position:relative;display:block;width:${Tokens.Toggle.W}px;height:${Tokens.Toggle.H}px;border-radius:999px;border:1px solid var(--edge);background:var(--field);cursor:pointer;padding:0}
.tg i{position:absolute;top:${Tokens.Toggle.KNOB_INSET - 1}px;left:${Tokens.Toggle.KNOB_INSET - 1}px;width:${Tokens.Toggle.H - 2 * Tokens.Toggle.KNOB_INSET}px;height:${Tokens.Toggle.H - 2 * Tokens.Toggle.KNOB_INSET}px;border-radius:50%;background:var(--muted)}
.tg.on{background:linear-gradient(90deg,rgb(var(--a)),rgb(var(--b)));border-color:transparent}.tg.on i{left:auto;right:${Tokens.Toggle.KNOB_INSET - 1}px;background:var(--knob)}
.tg:disabled{opacity:.45;cursor:not-allowed}.tg:focus-visible,.pc:focus-visible,.pill:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}
.row.note span{color:var(--muted);font-size:15px;line-height:1.35}.row.quiet b{color:var(--muted)}
.row.sl{flex-direction:column;align-items:stretch;gap:8px}.slh{display:flex;align-items:baseline;gap:16px}.slh b{flex:1;min-width:0}.row.sl .slh em{flex:none;max-width:60%;text-align:right;font-style:normal;color:var(--muted);font-size:15px}
.row.bp .act{display:flex;align-items:center;gap:10px;flex:none}.row .chip{display:inline-flex;font-size:${Tokens.Chip.TEXT}px}.pill:disabled{opacity:.45;cursor:not-allowed}
.slr{display:flex;align-items:center;gap:14px}.slr input{flex:1;min-width:0;accent-color:var(--fg)}.pill.sm{padding:7px 16px;font-size:14px}
.gl{margin:26px 0 2px;font-size:12px;letter-spacing:.14em;text-transform:uppercase;color:var(--faint);font-weight:500}
.st{display:flex;align-items:center;gap:10px;padding:16px 0 8px;color:var(--muted);font-size:15px}.st.bad span{color:var(--fg)}.row span.fix::before{content:"";display:inline-block;width:7px;height:7px;border-radius:50%;background:var(--amber);margin-right:8px;vertical-align:1px}.row span.lines{white-space:pre-line}
.sr{display:flex;align-items:center;gap:16px;min-height:46px;border-top:1px solid var(--edge);font-size:15.5px}.sr>span{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sr .srn{flex:1;min-width:0;display:flex;align-items:center;gap:8px;flex-wrap:wrap}.sr .srn>span:first-child{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sr em{font-style:normal;color:var(--muted);text-align:right}.sr.quiet>span,.sr.quiet .srn>span:first-child{color:var(--muted)}.sr.quiet em{color:var(--faint)}
.ptl{display:grid;grid-template-columns:repeat(var(--cols),minmax(0,1fr));gap:12px;padding:10px 0 14px}
.pt{background:var(--glass);border:1px solid var(--edge);border-radius:var(--r-tile);padding:14px 16px;display:flex;flex-direction:column;gap:2px;min-width:0}
.pt small{color:var(--muted);font-size:11px;font-weight:600;letter-spacing:.16em;text-transform:uppercase}.pt b{font-weight:300;font-size:26px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.pt b u{text-decoration:none;font-size:14px;color:var(--muted);margin-left:4px}
.pt span{color:var(--muted);font-size:13px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.mt{display:block;height:4px;border-radius:2px;background:var(--edge);margin-top:10px;overflow:hidden}.mt i{display:block;height:100%;background:linear-gradient(90deg,rgb(var(--a)),rgb(var(--b)))}
.sp{display:block;width:100%;height:24px;margin-top:8px}.sp polyline{fill:none;stroke:var(--sky);stroke-width:1.5;vector-effect:non-scaling-stroke}
.banner{display:flex;align-items:center;gap:13px;padding:10px 10px 10px 18px;border-radius:20px;background:var(--glass);border:1px solid var(--edge);margin:14px 0;max-width:860px}.banner span{flex:1}.banner form{margin:0}
a.see{color:inherit;text-decoration:underline;text-underline-offset:3px}[id^="i-"]{scroll-margin-top:24px}
.ucs{margin:0;border-bottom:1px solid var(--edge)}.uc{position:relative;display:block;width:100%;padding:12px 0 13px 36px;border:0;border-bottom:1px solid var(--edge);background:none;color:inherit;font:inherit;text-align:left;cursor:pointer}.uc:last-child{border-bottom:0}
.uc::before{content:"";position:absolute;left:0;top:14px;box-sizing:border-box;width:20px;height:20px;border:1.5px solid var(--faint);border-radius:50%}.uc.on::before{border:6px solid var(--fg)}
.uc b{display:block;font-weight:400;font-size:16.5px}.uc span{display:block;color:var(--muted);font-size:15px;line-height:1.35}.uc:hover b{text-decoration:underline;text-underline-offset:3px;text-decoration-thickness:1px}.uc:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px;border-radius:6px}
.chev{font-style:normal;color:var(--faint);font-size:22px;line-height:1}
.ph{font-size:40px;font-weight:300;letter-spacing:-.022em;line-height:1.12;margin:0 0 6px;overflow-wrap:anywhere;hyphens:auto}.sub{color:var(--muted);font-size:16px;margin:0 0 22px;max-width:70ch}
.foot{color:var(--faint);font-size:14px;margin-top:6px}
.notice{display:flex;align-items:center;gap:12px;padding:14px 20px;border-radius:16px;background:var(--glass);border:1px solid var(--edge);max-width:860px;margin-bottom:18px;font-size:15px}
.lt{display:flex;justify-content:space-between;align-items:flex-start;gap:20px}.dl{text-align:right;margin-top:10px}.dl small{display:block;color:var(--muted);font-size:14px;margin-top:8px}
.filters{display:flex;gap:10px 16px;align-items:center;justify-content:space-between;margin:4px 0 14px;flex-wrap:wrap}.search{margin:0;flex:0 1 max(380px,22em)}
.search input{width:100%;height:44px;padding:0 20px;border-radius:999px;border:1px solid var(--edge);background:var(--glass);color:var(--fg);font:inherit;font-size:15px}.search input:focus-visible{outline:2px solid var(--ink-sky);outline-offset:2px}
.logs{font:14px/1.45 ui-monospace,"SF Mono",Menlo,Consolas,monospace}.lr{display:grid;grid-template-columns:auto 150px minmax(0,1fr);gap:20px;padding:9px 0;border-bottom:1px solid var(--edge)}.lr:last-child{border-bottom:0}
.lr time{color:var(--muted);white-space:nowrap}.lr b{position:relative;padding-left:18px;font-weight:400;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.lr .dot{position:absolute;left:0;top:.45em}.lr span{color:var(--muted);overflow-wrap:anywhere}
.shn{color:var(--muted);font-size:14px;margin:2px 0 6px}.shr{display:grid;grid-template-columns:104px minmax(0,1fr);gap:4px 16px;align-items:baseline;padding:11px 0;border-bottom:1px solid var(--edge)}
.shr time{color:var(--muted);font-size:14px;font-variant-numeric:tabular-nums}.shr span{font-size:15.5px;line-height:1.4;overflow-wrap:anywhere}.shr.no span{color:var(--muted)}
.empty{color:var(--muted);font-family:Inter,system-ui,-apple-system,sans-serif;margin:8px 0}
input[type=file]{max-width:100%;min-width:0;color:var(--muted);font:inherit;font-size:15px}input[type=file]::file-selector-button{margin-right:12px;padding:7px 16px;border:1px solid var(--edge);border-radius:999px;background:var(--glass);color:var(--fg);font:inherit;font-size:14px;font-weight:500;cursor:pointer}input[type=file]:focus-visible{outline:2px solid var(--ink-sky);outline-offset:4px;border-radius:999px}
.ask{max-width:860px;padding:26px 28px 24px;border-radius:22px;border:1px solid var(--edge);background:var(--glass);margin:0 0 18px}
.ask+.list{margin-top:12px}
.ask h2{margin:0 0 6px;font-size:24px;font-weight:400;letter-spacing:-.01em;line-height:1.25;overflow-wrap:anywhere}.ask h2 .nm{font-weight:500;unicode-bidi:isolate}
.ask p{margin:0;color:var(--muted);font-size:15px}.ask .eye{display:block;font-size:12px;letter-spacing:.14em;text-transform:uppercase;color:var(--muted);font-weight:500;margin:0 0 10px}
.ask .grid{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:28px;align-items:start;margin:22px 0 24px}.ask .grid>div{min-width:0}
.ask ul{list-style:none;margin:8px 0 0;padding:0;display:grid;gap:7px;font-size:15.5px}.ask li{display:flex;gap:11px;align-items:baseline;overflow-wrap:anywhere}.ask li::before{content:"";width:6px;height:6px;border-radius:50%;background:var(--fg);opacity:.55;flex:none;transform:translateY(-2px)}
.ask .ameta{margin:12px 0 0;color:var(--muted);font-size:14px;overflow-wrap:anywhere}.ask .ameta+.ameta{margin-top:4px}.ask .ameta .nm{font-weight:500;unicode-bidi:isolate}
.ask .lbl{margin:0;font-weight:400;color:var(--muted);font-size:14px}.ask .vcode{text-align:right}.ask .vcode code{display:block;margin-top:4px;font:500 30px/1.15 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;letter-spacing:.06em;user-select:all;-webkit-user-select:all;overflow-wrap:anywhere}
.ask .two{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.ask .two form{margin:0}.ask .two .no-ha{flex:1 1 100%;margin:0 0 4px}.ask .two .left{color:var(--muted);font-size:14px;margin-left:auto}.ask .pill{min-width:112px;text-align:center}
@media (max-width:900px){.side{display:none}.main{margin:0;padding:18px 16px 40px}
.top{display:flex;align-items:center;gap:12px;padding:16px 16px 10px;font-size:17px;font-weight:500;position:relative;z-index:5}.top .m{width:26px;height:26px;flex:none}.top>span{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.menu{flex:none}
.drop .ni,.drop details.off summary,.drop .who button{min-height:44px}.menu>summary{list-style:none;cursor:pointer;box-sizing:content-box;width:28px;height:22px;padding:11px 8px;margin:-11px -8px;display:flex;flex-direction:column;justify-content:center;gap:6px}.menu>summary::-webkit-details-marker{display:none}
.menu>summary>span{display:block;height:2px;border-radius:2px;background:var(--fg)}
.menu .drop{position:absolute;left:0;right:0;top:100%;z-index:5;background:var(--bg);border-bottom:1px solid var(--edge);padding:16px;max-height:80vh;overflow:auto;font-weight:400}
.lg{display:flex;width:max-content;margin:6px 0 0}
.ptl{grid-template-columns:repeat(2,minmax(0,1fr))}.banner{flex-wrap:wrap}
.row.bp{flex-wrap:wrap;row-gap:10px}.row.bp>div:first-child{flex-basis:100%}
.row{min-height:56px}.row.static{flex-wrap:wrap;row-gap:4px}.row.go{gap:4px 14px}.row em{flex-basis:100%;max-width:none;text-align:left}.row b{font-size:16px}.row span{font-size:14px}.chev{display:none}
.ph{font-size:33px}.sub{font-size:15px;margin-bottom:18px}.lt{flex-direction:column;gap:0}.dl{text-align:left;margin:0 0 14px}.search{flex-basis:100%}
.filters .seg{width:100%}.seg a{flex:1}.logs{font-size:13px}.lr{grid-template-columns:auto minmax(0,1fr);gap:3px 12px}.lr span{grid-column:1/-1}
.ask{padding:22px 20px 20px}.ask h2{font-size:21px}.ask .grid{grid-template-columns:1fr;gap:20px}.ask .vcode{order:-1;text-align:left}.ask .two form{flex:1 1 108px;min-width:0}.ask .two form .pill{width:100%;min-width:0;padding:10px 12px}.ask .two .left{flex-basis:100%;order:3;text-align:center;margin-left:0;margin-top:6px}}"""

        val DIALOG_CSS = """.dim{position:fixed;inset:0;z-index:9;pointer-events:none;overflow:hidden}
.scrim{position:fixed;inset:0;z-index:10;display:grid;place-items:center;padding:16px;background:rgba(0,0,0,.58)}@media (prefers-color-scheme:light){.scrim{background:rgba(16,20,32,.32)}}
.dlg{display:flex;flex-direction:column;width:100%;max-width:${Tokens.DIALOG_WIDTH}px;background:var(--bg-2);border:1px solid var(--edge);border-radius:${Tokens.R_DIALOG}px;padding:26px 28px 24px}
.scrim .dlg{max-height:calc(100vh - 32px);max-height:calc(100dvh - 32px);overflow:auto}
.ops{flex:0 1 auto;min-height:150px;overflow:auto;margin:2px -8px 0;padding:0 8px}.op{display:flex;align-items:center;gap:14px;min-height:50px;padding:8px 0;border-bottom:1px solid var(--edge);font-size:17px;line-height:1.3;cursor:pointer}.op:last-child{border-bottom:0}.op span{min-width:0;overflow-wrap:anywhere}
.op input{appearance:none;-webkit-appearance:none;flex:none;width:20px;height:20px;margin:0;border:1.5px solid var(--faint);border-radius:50%;cursor:pointer}.op input:checked{border:6px solid var(--fg)}.op input:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}
.pc{padding:10px 17px;border-radius:999px;border:1px solid var(--edge);background:var(--glass);color:var(--muted);font:inherit;font-size:15.5px;font-weight:500;cursor:pointer}
.pc:hover{background:var(--hover)}.pc.on{background:color-mix(in srgb,var(--fg) 14%,transparent);border-color:transparent;color:var(--fg)}
.dflt{position:absolute;width:1px;height:1px;padding:0;border:0;overflow:hidden;clip:rect(0 0 0 0);white-space:nowrap}.flds{display:flex;flex-direction:column;gap:12px}.fld{width:100%;padding:14px 18px;border-radius:16px;border:1px solid var(--edge);background:var(--field);color:var(--fg);font:inherit;font-size:17px}.fld:focus{outline:2px solid var(--ink-sky);outline-offset:1px}.cpk input{display:block;width:100%;height:64px;padding:6px;border-radius:16px;border:1px solid var(--edge);background:var(--field);cursor:pointer}.cpk input:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}.ink{display:inline-block;width:13px;height:13px;border-radius:50%;margin-right:7px;vertical-align:-1px;border:1px solid var(--edge)}.mkt>summary{cursor:pointer;list-style:none}.mkt>summary::-webkit-details-marker,:is(.mkt,.shw)[open] .mk-o,:is(.mkt,.shw):not([open]) .mk-c{display:none}.shw{margin-top:8px}.shw>summary{cursor:pointer;list-style:none}.shw>summary::-webkit-details-marker{display:none}.shw>summary span{display:inline;color:inherit;font-size:inherit}.shw>span{margin-top:8px}.mk-token label:not(.sw){display:grid;gap:8px}select.fld{cursor:pointer}select.fld option,select.fld optgroup{background:var(--bg);color:var(--fg)}.dlg>p.wcd{margin:22px 0 14px}.dlg>p.wpl{margin:14px 0 0;font-size:14px}
.sw{display:flex;justify-content:space-between;align-items:center;gap:12px;color:var(--fg);font-size:16.5px;cursor:pointer}
.sw input{appearance:none;-webkit-appearance:none;margin:0;width:${Tokens.Toggle.W}px;height:${Tokens.Toggle.H}px;border-radius:999px;background:var(--field);border:1px solid var(--edge);position:relative;cursor:pointer;flex:none;order:2}
.sw input::after{content:"";position:absolute;top:${Tokens.Toggle.KNOB_INSET - 1}px;left:${Tokens.Toggle.KNOB_INSET - 1}px;width:${Tokens.Toggle.H - 2 * Tokens.Toggle.KNOB_INSET}px;height:${Tokens.Toggle.H - 2 * Tokens.Toggle.KNOB_INSET}px;border-radius:50%;background:var(--muted)}
.sw input:focus-visible{outline:2px solid var(--ink-sky);outline-offset:3px}.sw input:checked{background:linear-gradient(90deg,rgb(var(--a)),rgb(var(--b)));border-color:transparent}.sw input:checked::after{left:auto;right:${Tokens.Toggle.KNOB_INSET - 1}px;background:var(--knob)}
.tms{display:flex;flex-direction:column;gap:10px;margin-top:16px}.tm{display:flex;align-items:center;gap:16px;color:var(--muted);font-size:16.5px}.tm span{flex:1}
.tm input{padding:9px 14px;border-radius:12px;border:1px solid var(--edge);background:var(--field);color:var(--fg);font:inherit;font-size:20px}
.dlg h2{font-size:27px;font-weight:300;letter-spacing:-.02em;line-height:1.15;margin:0 0 10px}.dlg>p{color:var(--muted);margin:0 0 20px;font-size:16px}
.code{--w:442px;--gap:14px;--step:calc((var(--w) + var(--gap))/6);position:relative;display:flex;gap:var(--gap);width:var(--w);max-width:100%;overflow:hidden;overflow:clip}.code span{flex:1;height:72px;border-radius:14px;background:var(--glass);border:1px solid var(--edge)}
.code input{position:absolute;inset:0 auto 0 0;width:calc(100% + var(--step));border:0;background:transparent;color:var(--fg);font:30px/72px ui-monospace,"SF Mono",Menlo,monospace;
padding:0 0 0 calc((var(--step) - var(--gap))/2 - .5ch);letter-spacing:calc(var(--step) - 1ch);caret-color:var(--sky);outline:none}
.code:focus-within span{border-color:var(--ink-sky)}
.main p.err,.dlg p.err{position:relative;padding-left:19px;color:var(--fg);font-size:15px;margin:14px 0 0}.main p.err{margin:10px 0}.err::before{content:"";position:absolute;left:0;top:.45em;width:8px;height:8px;border-radius:50%;background:var(--rose)}
.dbtns{display:flex;flex:none;flex-wrap:wrap;justify-content:flex-end;gap:10px;margin-top:22px}
@media (max-width:600px){.code{--gap:8px;--w:min(292px,100vw - 74px)}.code span{height:56px}.code input{font-size:22px;line-height:56px}.dlg{padding:24px 20px 20px}.dlg h2{font-size:25px}.dbtns .pill{flex:1 1 auto;padding:14px 18px;text-align:center}.scrim.low{place-items:end stretch;padding:28px 0 0}.low .dlg{max-width:none;max-height:calc(100vh - 28px);max-height:calc(100dvh - 28px);border-width:1px 0 0;border-radius:${Tokens.R_DIALOG}px ${Tokens.R_DIALOG}px 0 0;padding-bottom:max(24px,env(safe-area-inset-bottom))}}"""
    }
}
