/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shards.CatalogPage
import dev.glassworks.shards.CommunityCatalogs
import dev.glassworks.shards.HostedCatalog
import dev.glassworks.shards.OfficialCatalog
import dev.glassworks.shards.OfficialShards
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardIndex
import dev.glassworks.shards.ShardLinks
import dev.glassworks.shards.ShardsPage
import java.net.URLEncoder

private val SHARDS_T = Catalog("shards")

/**
 * Renders the Community Shards browser and Custom Catalogs cards on Manage's `/shards` page (#941):
 * - pure server-rendered HTML with GET search/category filters (no JS required);
 * - compatibility checks against [ShardHost.panel] and hardware capabilities;
 * - transparent metadata (publisher, key fingerprint, uses, license, source link, "Not reviewed by Glassworks.");
 * - installs route through [ManageShards.LINK] with `expected_key` and `expected_id`, keeping the full HA admin +
 *   install screen + 6-digit on-panel confirmation code trust gate intact.
 */
internal object ManageMarketplace {
    private val HTML = Fragments("/dev/glassworks/manage/shards.html")

    fun cards(
        host: ShardHost,
        hosted: HostedCatalog?,
        catalogs: CommunityCatalogs?,
        hasHardware: (String) -> Boolean,
        csrf: String,
        homeAssistant: Boolean,
        query: Map<String, String>,
        /** A catalog's link typed before this browser had to sign in again. */
        typed: String,
        button: (action: String, csrf: String, fields: Map<String, String>, label: String, primary: Boolean) -> String,
    ): String {
        if (hosted == null && catalogs == null) return ""
        val hostedIndex = hosted?.cached()
        val officialIds = buildSet {
            for (e in OfficialCatalog.shipped.entries) add(e.id)
            hostedIndex?.official?.forEach { add(it.entry.id) }
        }
        val defaultCommunity = hostedIndex?.community.orEmpty()
        val all = catalogs?.entries(defaultCommunity, extraOfficialIds = officialIds)
            ?: defaultCommunity.filter { it.id !in officialIds }.map { CommunityCatalogs.Listed(it, catalogUrl = null) }
        val search = query["q"].orEmpty().trim().take(100)
        val selectedCat = query["cat"].orEmpty().trim().lowercase().takeIf { it in ShardIndex.CATEGORIES }
        val filtered = all.filter { item ->
            val e = item.entry
            (selectedCat == null || e.category == selectedCat) &&
                (search.isEmpty() ||
                    e.name.contains(search, ignoreCase = true) ||
                    e.description.contains(search, ignoreCase = true) ||
                    e.publisher.contains(search, ignoreCase = true) ||
                    e.id.contains(search, ignoreCase = true))
        }

        val refreshBtn = if (homeAssistant) {
            button(ManageShards.CATALOG_REFRESH, csrf, emptyMap(), manageText("manage.shards.market.refresh"), false)
        } else ""

        val filtersHtml = if (all.isNotEmpty() || search.isNotEmpty() || selectedCat != null) {
            val presentCats = all.mapTo(LinkedHashSet()) { it.entry.category }
            val cats = buildString {
                append(catLink(null, manageText("manage.shards.market.all"), selectedCat == null, search))
                for (c in CATEGORY_ORDER) {
                    if (c in presentCats || c == selectedCat) {
                        append(catLink(c, categoryLabel(c), selectedCat == c, search))
                    }
                }
            }
            val keep = selectedCat?.let { HTML.fill("mkeep", "cat" to it) }.orEmpty()
            val searchPlaceholder = manageText("manage.shards.market.search")
            HTML.fill(
                "mfilters",
                "title" to manageText("manage.shards.market.title"),
                "cats_html" to cats,
                "keep_html" to keep,
                "search" to search,
                "find" to searchPlaceholder,
                "findlabel" to searchPlaceholder,
            )
        } else ""

        val rowsHtml = when {
            all.isEmpty() -> HTML.fill("mempty", "text" to manageText("manage.shards.market.empty"), "clear_html" to "")
            filtered.isEmpty() -> HTML.fill(
                "mempty",
                "text" to manageText("manage.shards.market.noMatch"),
                "clear_html" to HTML.fill("mclear", "label" to manageText("manage.shards.market.clearFilter")),
            )
            else -> filtered.joinToString("") { listed ->
                renderEntry(host, listed, hasHardware, csrf, homeAssistant, button)
            }
        }

        val marketCard = HTML.fill(
            "market",
            "title" to manageText("manage.shards.market.title"),
            "refresh_html" to refreshBtn,
            "intro" to manageText("manage.shards.market.intro"),
            "filters_html" to filtersHtml,
            "rows_html" to rowsHtml,
        )

        val catalogsCard = if (catalogs != null) renderCatalogs(catalogs, csrf, homeAssistant, typed, button) else ""
        return marketCard + catalogsCard
    }

    private fun renderEntry(
        host: ShardHost,
        listed: CommunityCatalogs.Listed,
        hasHardware: (String) -> Boolean,
        csrf: String,
        homeAssistant: Boolean,
        button: (String, String, Map<String, String>, String, Boolean) -> String,
    ): String {
        val e = listed.entry
        val cantRun = CatalogPage.cantRun(e.apiVersion, e.minSdk, e.abis, e.requires, host.panel, hasHardware)
        val installed = host.store.installed(e.id)
        val actionHtml = when {
            installed != null && installed.publisher.fingerprint != e.key ->
                HTML.fill("mstat", "tone" to "", "text" to SHARDS_T("shards.add.otherKey"))
            installed != null && ShardManifest.compareVersions(e.version, installed.manifest.version) <= 0 ->
                HTML.fill(
                    "mstat",
                    "tone" to "",
                    "text" to "${SHARDS_T("shards.add.installed")} · ${SHARDS_T("shards.add.installedVersion", "version" to installed.manifest.version)}",
                )
            cantRun != null -> HTML.fill("mstat", "tone" to " fix", "text" to cantRun)
            !homeAssistant -> HTML.fill("mstat", "tone" to " fix", "text" to manageText("manage.action.admin"))
            else -> {
                val label = if (installed != null) manageText("manage.shards.update") else manageText("manage.shards.market.review")
                button(
                    ManageShards.LINK,
                    csrf,
                    mapOf("url" to e.link, "expected_key" to e.key, "expected_id" to e.id),
                    label,
                    installed != null,
                )
            }
        }
        val by = if (OfficialShards.claimsGlassworks(e.publisher)) {
            manageText("manage.shards.market.byClaims", "publisher" to e.publisher, "key" to e.key)
        } else {
            manageText("manage.shards.market.by", "publisher" to e.publisher, "key" to e.key)
        }
        val meta = manageText("manage.shards.market.meta", "license" to e.license, "uses" to ShardsPage.uses(e.uses))
        val catalogBadge = listed.catalogUrl?.let { url ->
            HTML.fill("mcatalogbadge", "label" to manageText("manage.shards.market.fromCatalog", "host" to CommunityCatalogs.hostOf(url)))
        }.orEmpty()
        return HTML.fill(
            "mitem",
            "name" to e.name,
            "version" to e.version,
            "category" to categoryLabel(e.category),
            "description" to e.description,
            "by" to by,
            "meta" to meta,
            "source" to e.source,
            "sourceLabel" to manageText("manage.shards.market.source"),
            "catalog_html" to catalogBadge,
            "unreviewed" to manageText("manage.shards.market.unreviewed"),
            "action_html" to actionHtml,
        )
    }

    private fun renderCatalogs(
        catalogs: CommunityCatalogs,
        csrf: String,
        homeAssistant: Boolean,
        typed: String,
        button: (String, String, Map<String, String>, String, Boolean) -> String,
    ): String {
        val sources = catalogs.sources()
        if (sources.isEmpty() && !homeAssistant) return ""
        val rows = sources.joinToString("") { src ->
            val countText = manageText("manage.shards.catalog.count", "count" to src.count)
            val detail = if (src.failed) "$countText · ${manageText("manage.shards.catalog.failed")}" else countText
            // Never expose query tokens or private paths to non-HA-admin (panel-code-only) viewers.
            val shownUrl = if (homeAssistant) CommunityCatalogs.redactUrl(src.url) else CommunityCatalogs.hostOf(src.url)
            val removeBtn = if (homeAssistant) {
                button(ManageShards.CATALOG_REMOVE, csrf, mapOf("id" to src.id), manageText("manage.shards.catalog.remove"), false)
            } else ""
            HTML.fill(
                "msource",
                "url" to shownUrl,
                "tone_html" to if (src.failed) " class=\"fix\"" else "",
                "detail" to detail,
                "button_html" to removeBtn,
            )
        }
        val form = if (homeAssistant) {
            HTML.fill(
                "maddform",
                "action" to ManageShards.CATALOG_ADD,
                "csrf" to csrf,
                "label" to manageText("manage.shards.catalog.url"),
                "typed" to typed,
                "max" to ShardLinks.MAX_LINK.toString(),
                "submit" to manageText("manage.shards.catalog.add"),
            )
        } else ""
        return HTML.fill(
            "mcatalogs",
            "title" to manageText("manage.shards.catalog.title"),
            "intro" to manageText("manage.shards.catalog.intro"),
            "rows_html" to rows,
            "form_html" to form,
        )
    }

    private fun catLink(cat: String?, label: String, selected: Boolean, search: String): String {
        val params = buildList {
            if (cat != null) add("cat=$cat")
            if (search.isNotEmpty()) add("q=${URLEncoder.encode(search, "UTF-8")}")
        }
        val to = if (params.isEmpty()) "/shards" else "/shards?" + params.joinToString("&")
        return HTML.fill("mcat", "to" to to, "on_html" to if (selected) " aria-current=\"true\"" else "", "name" to label)
    }

    private fun categoryLabel(category: String): String = when (category) {
        "screensaver" -> manageText("manage.shards.market.cat.screensaver")
        "doorbell" -> manageText("manage.shards.market.cat.doorbell")
        "notifications" -> manageText("manage.shards.market.cat.notifications")
        "audio" -> manageText("manage.shards.market.cat.audio")
        "camera" -> manageText("manage.shards.market.cat.camera")
        "controls" -> manageText("manage.shards.market.cat.controls")
        "information" -> manageText("manage.shards.market.cat.information")
        else -> manageText("manage.shards.market.cat.other")
    }

    private val CATEGORY_ORDER = listOf(
        "screensaver", "doorbell", "notifications", "audio", "camera", "controls", "information", "other",
    )
}
