/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import dev.glassworks.dashboard.DashboardOptions.CUSTOM
import dev.glassworks.dashboard.DashboardOptions.DEFAULT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardOptionsTest {

    private val ha = "http://192.168.1.100:8123"
    private val list = listOf(
        Dashboard("tablet-home", "Tablet"),
        Dashboard("energy-dash", "Energy"),
        Dashboard("map-x", ""),
    )

    @Test
    fun parsesTheFrontendList() {
        // Shape of lovelace/dashboards/list items after content.js reduced them to {url_path, title}.
        val json = """[{"url_path":"tablet-home","title":"Tablet"},{"url_path":"/energy-dash/","title":" Energy "},
            {"url_path":"","title":"x"},{"title":"no path"},{"url_path":"a/b","title":"slash"},
            {"url_path":"tablet-home","title":"dup"},{"url_path":"map-x"}]"""
        assertEquals(list, DashboardOptions.parse(json))
        assertNull(DashboardOptions.parse("{}"))
        assertEquals(list, DashboardOptions.parse(DashboardOptions.toJson(list)))
        val withAdmin = org.json.JSONArray("""[{"url_path":"tablet-home","title":"Tablet","require_admin":false},{"url_path":"admin","title":"Admin","require_admin":true}]""")
        assertEquals(listOf(Dashboard("tablet-home", "Tablet"), Dashboard("admin", "Admin")), DashboardOptions.fromJson(withAdmin, includeAdmin = true))
        assertEquals(listOf(Dashboard("tablet-home", "Tablet")), DashboardOptions.fromJson(withAdmin, includeAdmin = false))
    }

    @Test
    fun optionsAreDefaultThenDashboards() {
        // "Custom" is always last, whatever the current URL: the list must not change with the URL
        // (an option-list change makes Home Assistant reconnect).
        assertEquals(listOf(DEFAULT, "Tablet", "Energy", "map-x", CUSTOM), DashboardOptions.options(list, DEFAULT))
        assertEquals(listOf(DEFAULT, CUSTOM), DashboardOptions.options(emptyList(), DEFAULT))
        assertEquals(DashboardOptions.options(list, DEFAULT), DashboardOptions.options(list, CUSTOM))
        // Interactive pickers omit Custom unless the current URL is Custom.
        assertEquals(listOf(DEFAULT, "Tablet", "Energy", "map-x"), DashboardOptions.pickerOptions(list, DEFAULT))
        assertEquals(listOf(DEFAULT, "Tablet", "Energy", "map-x"), DashboardOptions.pickerOptions(list, "Tablet"))
        assertEquals(listOf(DEFAULT, "Tablet", "Energy", "map-x", CUSTOM), DashboardOptions.pickerOptions(list, CUSTOM))
    }

    @Test
    fun duplicateAndReservedTitlesAreDisambiguated() {
        val l = listOf(Dashboard("a", "Home"), Dashboard("b", "Home"), Dashboard("c", "Default"), Dashboard("d", "custom"))
        assertEquals(listOf(DEFAULT, "Home", "Home (b)", "Default (c)", "custom (d)", CUSTOM), DashboardOptions.options(l, DEFAULT))
    }

    @Test
    fun currentOptionFromTheSavedUrl() {
        fun cur(setting: String) = DashboardOptions.currentOption(setting, ha, list)
        assertEquals(DEFAULT, cur("auto"))
        assertEquals(DEFAULT, cur("$ha/"))
        assertEquals(DEFAULT, cur(ha))
        assertEquals("not the default, which can be another one", CUSTOM, cur("$ha/lovelace/0"))
        assertEquals("Tablet", cur("$ha/tablet-home"))
        assertEquals("Tablet", cur("$ha/tablet-home/0?kiosk=0"))
        assertEquals("map-x", cur("$ha/map-x/"))
        assertEquals(CUSTOM, cur("$ha/unknown-dash"))
        assertEquals(CUSTOM, cur("$ha/config/devices"))
        assertEquals(CUSTOM, cur("http://other.lan:8123/tablet-home"))
        assertEquals(CUSTOM, cur("not a url"))
        // Before the list arrives, a dashboard URL is shown truthfully as Custom.
        assertEquals(CUSTOM, DashboardOptions.currentOption("$ha/tablet-home", ha, emptyList()))
    }

    /** An Overview somebody made theirs is listed like any dashboard, by its title: [DEFAULT] is only HA's root (#5594). */
    @Test
    fun overviewIsAChoiceOfItsOwnBesideDefault() {
        val list = DashboardOptions.parse("""[{"url_path":"lovelace","title":"Übersicht"},{"url_path":"tablet-home","title":"Tablet"}]""")!!
        assertEquals(listOf(DEFAULT, "Übersicht", "Tablet"), DashboardOptions.pickerOptions(list, DEFAULT))
        assertEquals("$ha/lovelace", DashboardOptions.urlFor("Übersicht", "auto", ha, ha, list))
        for (saved in listOf("$ha/lovelace", "$ha/lovelace/0", "$ha/lovelace/kitchen?kiosk=0")) {
            assertEquals("Übersicht", DashboardOptions.currentOption(saved, ha, list))
            assertNull("it stays where it is", DashboardOptions.urlFor("Übersicht", saved, ha, ha, list))
            assertEquals("and can go to the default", "auto", DashboardOptions.urlFor(DEFAULT, saved, ha, ha, list))
        }
        assertEquals("an Overview nobody made theirs too", "auto", DashboardOptions.urlFor(DEFAULT, "$ha/lovelace", ha, ha, this.list))
    }

    @Test
    fun urlForAChosenOption() {
        fun url(option: String, setting: String, haUrl: String = ha) =
            DashboardOptions.urlFor(option, setting, ha, haUrl, list)
        assertEquals("$ha/tablet-home", url("Tablet", "auto"))
        assertEquals("$ha/energy-dash", url("Energy", "$ha/tablet-home/0"))
        // Already current (keeps the view), Custom, unknown: nothing to do.
        assertNull(url("Tablet", "$ha/tablet-home/1"))
        assertNull(url(DEFAULT, "auto"))
        assertNull(url(CUSTOM, "$ha/x"))
        assertNull(url("Nope", "auto"))
        // Default goes back to "auto" when discovery found the same HA, else to HA's root.
        assertEquals("auto", url(DEFAULT, "$ha/tablet-home"))
        assertEquals("$ha/", url(DEFAULT, "$ha/tablet-home", haUrl = ""))
        assertEquals("$ha/", url(DEFAULT, "$ha/tablet-home", haUrl = "http://homeassistant.local:8123"))
        // No HA known: nothing.
        assertNull(DashboardOptions.urlFor("Tablet", "auto", null, "", list))
    }

    /** #449: the base is an origin without a user and password; the new setting keeps the ones the setting had. */
    @Test
    fun aUserAndPasswordInTheSettingStayInIt() {
        val set = "http://user:secret@homeassistant.local:8123/"
        val base = "http://homeassistant.local:8123"
        assertEquals("http://user:secret@homeassistant.local:8123/tablet-home", DashboardOptions.urlFor("Tablet", set, base, base, list))
        assertEquals("not auto, which would drop them", "http://user:secret@homeassistant.local:8123/",
            DashboardOptions.urlFor(DEFAULT, "$set" + "tablet-home", base, base, list))
        // A `$` is legal in a password (RFC 3986 sub-delims) and must be copied as it is.
        val dollar = "http://user:pa%24word@homeassistant.local:8123/"
        assertEquals("http://user:pa%24word@homeassistant.local:8123/tablet-home", DashboardOptions.urlFor("Tablet", dollar, base, base, list))
        val raw = "http://user:pa\$1ss@homeassistant.local:8123/"
        assertEquals("http://user:pa\$1ss@homeassistant.local:8123/tablet-home", DashboardOptions.urlFor("Tablet", raw, base, base, list))
    }

    @Test
    fun roundTrip() {
        for (option in DashboardOptions.options(list, DEFAULT)) {
            val url = DashboardOptions.urlFor(option, "$ha/somewhere-else", ha, ha, list) ?: continue
            assertEquals(option, DashboardOptions.currentOption(url, ha, list))
        }
    }
}
