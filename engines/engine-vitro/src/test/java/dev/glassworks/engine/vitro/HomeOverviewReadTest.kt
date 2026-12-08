/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HomeOverviewRead
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Home overview's taps go where HA's browser takes them from the view's address ([HomeOverviewRead.absolutePaths]). */
class HomeOverviewReadTest {
    private fun nav(path: String) = JSONObject().put("action", "navigate").put("navigation_path", path)

    @Test fun aRelativePathResolvesAgainstTheViewsAddress() {
        val view = JSONObject().put("sections", JSONArray().put(JSONObject().put("cards", JSONArray()
            .put(JSONObject().put("type", "area").put("tap_action", nav("areas-kitchen")))
            .put(JSONObject().put("type", "tile").put("tap_action", nav("other-devices")))
            .put(JSONObject().put("type", "home-summary").put("tap_action", nav("/light?historyBack=1")))
            .put(JSONObject().put("type", "shortcut").put("tap_action", nav("../lovelace/garden?x=1#top")))
            .put(JSONObject().put("type", "shortcut").put("tap_action", nav("https://example.com/x")))
            .put(JSONObject().put("type", "shortcut").put("tap_action", nav(""))))))
        HomeOverviewRead.absolutePaths(view, "/home/overview")
        val paths = view.getJSONArray("sections").getJSONObject(0).getJSONArray("cards").let { a ->
            (0 until a.length()).map { a.getJSONObject(it).getJSONObject("tap_action").getString("navigation_path") }
        }
        assertEquals(
            listOf("/home/areas-kitchen", "/home/other-devices", "/light?historyBack=1", "/lovelace/garden?x=1#top", "https://example.com/x", ""),
            paths,
        )
    }
}
