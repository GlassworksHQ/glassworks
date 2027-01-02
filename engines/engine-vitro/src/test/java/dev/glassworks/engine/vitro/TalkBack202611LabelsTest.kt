/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.SeekBar
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.mediaVolumeLabel
import dev.glassworks.engine.vitro.cards.todoCompletedLabel
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.MediaPlayerBar
import dev.glassworks.engine.vitro.panels.RecorderFilterView
import dev.glassworks.engine.vitro.panels.RecorderTypes
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * TalkBack labels for controls whose 2026.12 HA keys (`media_player.volume`, `todo.item.completed`,
 * `list-item-option.partly_selected`) do not exist in HA 2026.11.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TalkBack202611LabelsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val absentIn202611 = setOf(
        "ui.card.media_player.volume",
        "ui.components.todo.item.completed",
        "ui.components.list-item-option.partly_selected",
    )

    @After fun restoreStrings() {
        HaText.useClasspathEnglish = true
        HaText.reset()
    }

    private fun install202611(lang: String) {
        val raw = JSONObject(javaClass.getResource("locale/strings-$lang.json")!!.readText())
        val map = HashMap<String, String>()
        for (k in raw.keys()) if (k !in absentIn202611) map[k] = raw.getString(k)
        HaText.useClasspathEnglish = false
        HaText.install(lang, map)
    }

    private fun ctx(store: EntityStore = EntityStore()): VitroCardContext = VitroCardContext(
        haConfig = { JSONObject().put("version", "2026.11.3") },
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun volumeAndTodoCompletedUseHasLocalizedFallbacksOn2026_11() {
        for ((lang, wantVolume, wantCompleted) in listOf(
            Triple("en", "Volume", "Completed"),
            Triple("de", "Lautstärke", "Erledigt"),
        )) {
            install202611(lang)
            assertEquals("$lang mediaVolumeLabel", wantVolume, mediaVolumeLabel())
            assertEquals("$lang todoCompletedLabel", wantCompleted, todoCompletedLabel())

            val store = EntityStore().apply {
                putLocal(EntityState("media_player.lounge", "playing", mapOf("media_title" to "Song", "volume_level" to 0.4, "supported_features" to 4)))
            }
            val sheet = MoreInfoSheet(ctx(store)) {}.also { it.show("media_player.lounge") }
            val seek = all(sheet).filterIsInstance<SeekBar>().single()
            assertEquals("$lang MoreInfo volume slider", wantVolume, seek.contentDescription?.toString())

            val bar = MediaPlayerBar(ctx(store), "media_player.lounge", modern = false) {}
            val volButton = all(bar).firstOrNull { it.contentDescription?.toString() == wantVolume }
            assertTrue("$lang MediaPlayerBar volume button has '$wantVolume'", volButton != null)
        }
    }

    @Test fun partlySelectedFilterRowHasStateDescriptionOn2026_11() {
        install202611("en")
        val classes = mapOf("sensor" to setOf("temperature", "humidity"))
        val types = RecorderTypes(classes, Locale.US, JSONObject(), JSONObject())
        val filter = RecorderFilterView(
            ctx(),
            selected = listOf("sensor/temperature"),
            restored = RecorderFilterView.State(
                kind = RecorderFilterView.Kind.TYPE,
                expanded = setOf("sensor"),
                options = types,
            ),
            resolvedClasses = classes,
            disabled = false,
            worker = { it.run() },
            onUnavailable = {},
            onChange = {},
        )
        activity.setContentView(filter)
        shadowOf(Looper.getMainLooper()).idle()
        val list = all(filter).filterIsInstance<ListView>().single()
        val adapter = list.adapter
        var parentRow: View? = null
        for (i in 0 until adapter.count) {
            val v = adapter.getView(i, null, list)
            if (v.tag == "sensor") {
                parentRow = v
                break
            }
        }
        val row = requireNotNull(parentRow) { "expected parent 'sensor' row in RecorderFilterView" }
        val info = row.createAccessibilityNodeInfo()
        try {
            val state = info.stateDescription?.toString().orEmpty()
            assertFalse("partly selected state description must not be empty", state.isBlank())
            assertEquals("Partly selected", state)
        } finally {
            info.recycle()
        }
    }
}
