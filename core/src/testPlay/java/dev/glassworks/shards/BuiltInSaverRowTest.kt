/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.settingsOrder
import dev.glassworks.secrets.SecretStore
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.SaverRow
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import javax.crypto.KeyGenerator

/**
 * The row from a screensaver shard's page to the Screen page, on the page the real Photos shard gives.
 *
 * [pages] draws it: ./gradlew :glassworks-core:testPlayUnitTest --tests '*BuiltInSaverRowTest*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BuiltInSaverRowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val panes = ArrayList<ShardPane>()

    @Before fun language() = Language.reset()

    @After fun stop() {
        panes.forEach { it.stop() }
        Language.reset()
    }

    private fun running(id: String): ShardPane {
        val b = BuiltInShards.named(id)!!
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
        val services = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {})
        return ShardPane(
            RunningShard(b.id, b.make(), javaClass.classLoader!!, null, b.name, b.uses, ShardAssetFiles.Resources(b.assets)),
            ShardCatalog.resources(b.id, b.words), app.getSharedPreferences("shard_$id", Context.MODE_PRIVATE), File(app.filesDir, id),
            ShardSecrets(b.id, app.getSharedPreferences("secrets_$id", Context.MODE_PRIVATE), SecretStore { key }), services,
        ).also { panes += it; it.start(); shadowOf(app.mainLooper).idle() }
    }

    private fun saver(p: ShardPane) = p.screensaver!!.let { it.id to it.name }

    @Test fun `a screensaver's page starts with the way to the Screen page, and keeps its own settings`() {
        val photos = running("photos")
        val own = photos.section()!!
        for ((chosen, detail) in listOf(
            "photos" to "When it starts and more, on the Screen page",
            "" to "Not in use. Choose it on the Screen page.",
            "other" to "Not in use. Choose it on the Screen page.",
        )) {
            val page = SaverRow.with(listOf(own), listOf(saver(photos)), chosen).single()
            val row = page.items.first() as SettingsItem.Link
            assertEquals("Screensaver", row.title)
            assertEquals(detail, row.detail)
            assertEquals("screen", row.section)
            assertEquals(own.id to own.title, page.id to page.title)
            assertEquals(own.items, page.items.drop(1))
            assertSame("a new list of settings still draws the page again", own.source, page.source)
        }
    }

    @Test fun `a shard that isn't a screensaver keeps its page`() {
        val gestures = running("gestures").section()!!
        assertSame(gestures, SaverRow.with(listOf(gestures), listOf("photos" to "Photos"), "photos").first())
    }

    @Test fun `a screensaver without settings gets a page with the row`() {
        val page = SaverRow.with(emptyList(), listOf("plain" to "Plain"), "").single()
        assertEquals("shard_plain" to "Plain", page.id to page.title)
        assertEquals("screen", (page.items.single() as SettingsItem.Link).section)
    }

    @Test fun pages() {
        val dir = System.getProperty("s1.mockupDir")
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val inter = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { inter.readBytes() }
        val photos = running("photos")
        val screen = SettingsSection("screen", "Screen", listOf(SettingsItem.Note { "" }))
        fun after(chosen: String) = SaverRow.with(listOf(photos.section()!!), listOf(saver(photos)), chosen)
        for ((name, sections) in listOf("before" to listOf(photos.section()!!), "after" to after("photos"), "after-unused" to after(""))) {
            val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val o = KioskSettingsOverlay(activity)
            activity.setContentView(o, android.view.ViewGroup.LayoutParams(-1, -1))
            o.show(KioskSettingsOverlay.Model(settingsOrder(mapOf(SettingsPlace.SCREEN to screen), sections), "1.2.0", emptySet()))
            o.previewSection("shard_photos")
            shadowOf(app.mainLooper).idleFor(Duration.ofSeconds(2))
            save(File(dir!!), "photos-page-$name", o)
        }
    }

    private fun save(dir: File, name: String, v: android.view.View) {
        fun exactly(px: Int) = android.view.View.MeasureSpec.makeMeasureSpec(px, android.view.View.MeasureSpec.EXACTLY)
        v.measure(exactly(1280), exactly(800))
        v.layout(0, 0, 1280, 800)
        val b = android.graphics.Bitmap.createBitmap(1280, 800, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        File(dir.apply { mkdirs() }, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
