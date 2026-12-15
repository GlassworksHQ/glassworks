/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.manage.HaSignIn
import dev.glassworks.manage.ManageLog
import dev.glassworks.manage.ManageServer
import dev.glassworks.manage.PanelCode
import dev.glassworks.manage.SessionStore
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.manage.SignedInWith
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.settingsOrder
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.shardsNotice
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import dev.glassworks.web.HttpRequest
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The Google Play build's Shards page (#2483), before and after: before, the one line saying shards are in the
 * GitHub version (#2286); after, the official shards built in, Photos off and Intercom on. The panel's menu at
 * 1280x800, and the Manage page's HTML to render at phone to desktop widths. Skipped unless asked:
 *   ./gradlew :glassworks-core:testPlayUnitTest --tests '*BuiltInShardsMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BuiltInShardsMockups {
    @get:Rule val files = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val dir: String? get() = System.getProperty("s1.mockupDir")

    @Before fun font() {
        val inter = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { inter.readBytes() }
    }

    /** The built-in shards' page with Photos off and Intercom on. */
    private fun after(): SettingsSection {
        val state = BuiltInShardsPage.State(app.getSharedPreferences("mockup-builtin", Context.MODE_PRIVATE)).apply { set("intercom", true) }
        val sentinel = ShardSentinel(app.getSharedPreferences("mockup-sentinel", Context.MODE_PRIVATE), { state.set(it, false) },
            { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        // Intercom running and connected (#2492), in its own words.
        val intercom = ShardStatusLine.Line("Connected. Ready for calls.", dev.glassworks.shard.ShardStatus.State.OK)
        return BuiltInShardsPage(state, { sentinel }, { id -> intercom.takeIf { id == "intercom" } }) {}.section()
    }

    @Test fun panel() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        for ((name, section) in listOf("before" to shardsNotice(), "after" to after())) {
            val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val o = KioskSettingsOverlay(activity)
            activity.setContentView(o, ViewGroup.LayoutParams(-1, -1))
            o.show(KioskSettingsOverlay.Model(settingsOrder(mapOf(SettingsPlace.SHARDS to section), emptyList()), "1.2.0", emptySet()))
            o.previewSection(section.id)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            save("play-shards-panel-$name", o, 1280, if (name == "after") 1300 else 800)
        }
    }

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val out = File(dir!!, "manage").apply { mkdirs() }
        for ((name, section) in listOf("before" to shardsNotice(), "after" to after())) {
            val requests = SettingsRequests { listOf(section) }
            val sessions = SessionStore(null)
            val server = ManageServer(
                requests.host, { requests.base }, { true }, sessions, PanelCode(), HaSignIn(requests.gateway),
                ManageLog(files.newFolder()), emptySet(), { error("unexpected QR sign-in") }, { setOf("192.0.2.1") },
                sweepMs = 0,
            )
            val (cookie, _) = sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Browser", false, requests.base)
            val page = server.handle(HttpRequest("GET", "/shards", emptyMap(), mapOf("host" to "192.0.2.1", "cookie" to "${ManageServer.SESSION}=$cookie")))
            File(out, "play-shards-$name.html").writeBytes(page.body)
        }
    }

    private fun save(name: String, v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(File(dir!!).apply { mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
