/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.shard.ShardStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * The check both builds' Shards pages share (#2492): with the page open in the panel's menu, a shard's first status
 * line gets its row, and the row goes when the shard stops. The menu reads every page again while it's open
 * ([KioskSettingsOverlay.refresh], every couple of seconds) and draws one again when its rows change; Manage builds
 * each page as it's asked for.
 */
object ShardStatusRows {
    /** [page] is the Shards page reading a running shard's line by id; [id] is the shard that has one. */
    fun followTheLine(id: String, page: (status: (String) -> ShardStatusLine.Line?) -> SettingsSection) {
        val line = ShardStatusLine(Handler(Looper.getMainLooper()))
        val menu = KioskSettingsOverlay(RuntimeEnvironment.getApplication())
        fun model() = KioskSettingsOverlay.Model(listOf(page { if (it == id) line.current else null }), "1.2.0")
        fun shown(text: String) = ArrayList<View>().also { menu.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT) }.isNotEmpty()

        menu.reload = ::model
        menu.show(model())
        menu.previewSection(model().sections.single().id)
        assertFalse(shown("Connected to 2 panels"))

        line.show("Connected to 2 panels", ShardStatus.State.OK)
        shadowOf(Looper.getMainLooper()).idle()
        menu.refresh()
        assertTrue("the first status, while the page is open, gets its row", shown("Connected to 2 panels"))

        line.stop()
        menu.refresh()
        assertFalse("the row goes when the shard stops, while the page is open", shown("Connected to 2 panels"))
    }
}
