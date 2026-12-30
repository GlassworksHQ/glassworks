/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.cards.MoreInfoRows.Row
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * The gear and the \u22ee menu in [header]: what [MoreInfoRows] gives the open entity, and where each leads (#2473). Home Assistant's
 * views of its dialog open in its frontend ([inFrontend]), but for its details, which are Vitro's ([details]); its pages at their
 * address. [leave] closes the dialog.
 */
internal class MoreInfoActions(
    private val ctx: VitroCardContext,
    private val header: MoreInfoSheetHeader,
    private val unavailable: UnavailableDialog,
    private val inFrontend: () -> ((entityId: String, view: String, reason: String) -> Unit)?,
    private val leave: () -> Unit,
    private val details: () -> Unit,
) {
    /** Home Assistant's sidebar is in view, so its settings are in reach anyway. */
    var sidebarInView = false

    private val menu = MoreInfoMenu(ctx)
    private var id: String? = null
    private var uniqueId: String? = null
    private var askedForId = false

    /** How often an entity was opened: an answer for the one before is nobody's. */
    private var opened = 0

    init {
        header.onSettings = { hand("settings", HaText.ui("ui.dialogs.more_info_control.settings")) }
        header.onRelated = {
            if (now()?.second?.settings == true) hand("related", HaText.ui("ui.dialogs.more_info_control.related"))
        }
        header.onMenu = { anchor -> now()?.let { (about, rows) -> menu.show(anchor, rows.groups.map { g -> g.map { item(it, about) } }) } }
    }

    fun open(entityId: String) {
        close()
        id = entityId
        refresh()
    }

    // The user can arrive after open. Ask once, only if the script editor is within reach.
    private fun requestScriptId(entityId: String) {
        if (!askedForId && entityId.startsWith("script.") && !unavailableInfo(ctx, entityId, ctx.store[entityId])) {
            askedForId = true
            val asked = opened
            ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
                ctx.main.post {
                    if (asked != opened) return@post
                    uniqueId = (result as? JSONObject)?.takeIf { ok && !it.isNull("unique_id") }?.optString("unique_id")?.ifEmpty { null }
                }
            }
        }
    }

    fun close() {
        opened++
        id = null
        uniqueId = null
        askedForId = false
        menu.close()
        header.offer(settings = false, menu = false)
    }

    // Pocket can regain its map handler on resume without an entity or user update.
    fun visible() {
        if (id != null && directionsHandler() != null) refresh()
    }

    /** The entity's state, the user or the registry may have changed what there is. */
    fun refresh() {
        header.applyBreadcrumbStyle()
        val rows = now()?.second
        if (rows?.settings == true) id?.let(::requestScriptId)
        header.offer(settings = rows?.settings == true, menu = rows != null && rows.groups.isNotEmpty())
        menu.disable(if (id?.let { ctx.store[it] }?.state == "unavailable") setOf(Row.SNAPSHOT) else emptySet())
    }

    private fun now(): Pair<MoreInfoRows.About, MoreInfoRows>? {
        val id = id ?: return null
        val s = ctx.store[id]
        val entry = HaDisplay.registry[id]
        val about = MoreInfoRows.About(
            domain = id.substringBefore('.'),
            favorites = entry != null && s != null && MoreInfoRows.hasFavorites(s),
            device = entry?.deviceId != null, service = entry?.deviceId in HaDisplay.deviceRegistry.services,
            edit = s?.let {
                val scriptId = if (unavailableInfo(ctx, id, s)) unavailable.entry?.scriptId else uniqueId
                MoreInfoRows.editPath(it, scriptId)
            },
            snapshot = id.startsWith("camera.") && HaRelease.has(HaChange.MORE_INFO_CAMERA_SNAPSHOT, ctx.haConfig()),
            directions = directionsHandler() != null && location(s) != null,
        )
        // Without a way to Home Assistant's pages none of the rows that need one is there.
        val reach = sidebarInView && inFrontend() != null
        val admin = runCatching { ctx.haUser().optBoolean("is_admin", false) }.getOrDefault(false)
        return about to MoreInfoRows.of(about, admin, sidebarHidden = !reach)
    }

    private fun item(row: Row, about: MoreInfoRows.About): MoreInfoMenu.Item = when (row) {
        // The panel never asks for a snapshot, nor keeps one.
        Row.SNAPSHOT -> MoreInfoMenu.Item(row, "download", HaText.ui("ui.dialogs.more_info_control.camera.download_snapshot")) { ctx.showToast(HaToast.unsupported()) }
        // January's dialog uses the map overview's localized Directions label.
        Row.DIRECTIONS -> MoreInfoMenu.Item(row, "directions", HaText.ui("ui.panel.lovelace.cards.map.overview.directions"), ::directions)
        Row.ADD_TO -> view(row, "plus-box-multiple-outline", HaText.ui("ui.dialogs.more_info_control.add_to.item"), "add_to")
        Row.EDIT_FAVORITES -> MoreInfoMenu.Item(row, "pencil", favorites(about.domain)) {
            // The user's role or the registry entry can change while the menu is open.
            if (now()?.second?.groups?.any { row in it } == true) {
                MoreInfoKind.editor(about.domain)?.let { hand(it.key, EDITS_FAVORITES) }
            }
        }
        Row.DEVICE, Row.SERVICE -> MoreInfoMenu.Item(row, if (row == Row.SERVICE) "transit-connection-variant" else "devices", deviceInfo(row == Row.SERVICE)) {
            id?.let { HaDisplay.registry[it]?.deviceId }?.let { go("/config/devices/device/$it") }
        }
        Row.EDIT -> MoreInfoMenu.Item(row, "pencil-outline", edit(about.domain)) { about.edit?.let(::go) }
        Row.RELATED -> view(row, "link-variant", HaText.ui("ui.dialogs.more_info_control.related"), "related")
        Row.DETAILS -> MoreInfoMenu.Item(row, "information-outline", HaText.ui("ui.dialogs.more_info_control.details"), details)
    }

    // A person's zone fallback is handled by HA's own person dialog. Keep the coordinates out of the menu.
    private class Location(val latitude: Double, val longitude: Double)

    private fun location(state: EntityState?): Location? {
        val attrs = state?.attributes ?: return null
        val latitude = (attrs["latitude"] as? Number)?.toDouble() ?: return null
        val longitude = (attrs["longitude"] as? Number)?.toDouble() ?: return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        return Location(latitude, longitude)
    }

    private fun directionsHandler() =
        if (HaRelease.hasReported(HaChange.MORE_INFO_DIRECTIONS, ctx.haConfig())) ctx.session.page?.openDirections else null

    private fun directions() {
        val open = directionsHandler() ?: return
        val point = location(id?.let { ctx.store[it] })
        if (point == null || !open(point.latitude, point.longitude)) ctx.showToast(HaToast.unsupported())
    }

    /** A row that opens Home Assistant's dialog on one of its views; its [label] says why in Settings, Labs. */
    private fun view(row: Row, icon: String, label: String, view: String) = MoreInfoMenu.Item(row, icon, label) { hand(view, label) }

    private fun hand(view: String, reason: String) {
        val id = id ?: return
        inFrontend()?.invoke(id, view, reason)
    }

    /** `navigate` and `closeDialog`. */
    private fun go(path: String) {
        leave()
        ctx.navigate(path)
    }

    private fun favorites(domain: String) = when (domain) {
        "light" -> HaText.ui("ui.dialogs.more_info_control.light.edit_mode")
        "valve" -> HaText.ui("ui.dialogs.more_info_control.valve.edit_mode")
        "timer" -> HaText.ui("ui.dialogs.more_info_control.timer.edit_mode")
        else -> HaText.ui("ui.dialogs.more_info_control.cover.edit_mode")
    }

    private fun edit(domain: String) = when (domain) {
        "automation" -> HaText.ui("ui.dialogs.more_info_control.edit_domain.automation")
        "scene" -> HaText.ui("ui.dialogs.more_info_control.edit_domain.scene")
        "script" -> HaText.ui("ui.dialogs.more_info_control.edit_domain.script")
        else -> HaText.ui("ui.dialogs.more_info_control.edit_domain.person")
    }

    /** "Device info" or "Service info": a sentence of its own since 2026.11, put together from two before. */
    private fun deviceInfo(service: Boolean): String {
        val words = if (service) HaText.ui("ui.dialogs.more_info_control.service_info") else HaText.ui("ui.dialogs.more_info_control.device_info")
        return words.ifEmpty { HaText.ui(old("device_or_service_info"), "type" to HaText.ui(old(if (service) "device_type.service" else "device_type.device"))) }
    }

    /** A key of 2026.10's, which the pinned frontend and so the test strings no longer have. */
    private fun old(key: String) = listOf("ui", "dialogs", "more_info_control", key).joinToString(".")
}
