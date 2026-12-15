/* SPDX-License-Identifier: MIT */

package dev.glassworks.shards

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.i18n.Language
import dev.glassworks.setup.Backdrop
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.hello.showGreetingCard
import dev.glassworks.ui.Inter
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** ./gradlew :glassworks-core:testDebugUnitTest -PhelloMockups --tests '*HelloMockups*' -Ps1MockupDir=<dir> */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HelloMockups {
    private val app get() = RuntimeEnvironment.getApplication()
    private val theme = PanelShardTheme(app)
    private val load = Inter.load

    @After fun reset() {
        Language.reset()
        Inter.load = load
    }

    @Test fun greetingAndButtons() {
        val dir = File(System.getProperty("s1.mockupDir")).apply { mkdirs() }
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shards/hello").isDirectory }
        Inter.load = { File(root, "core/src/main/res/font/inter.ttf").readBytes() }
        val words = ShardCatalog.load("hello", File(root, "shards/hello/src/main/shard/words"))
        for (lang in listOf("en", "de")) {
            Language.setProfile(lang)
            for ((width, height) in listOf(360 to 640, 600 to 800, 900 to 540, 1280 to 720)) {
                val layer = FrameLayout(app).apply { background = Backdrop() }
                val overlays = ShardOverlays().apply { attach(layer, { false }, {}) }
                val host = overlays.Host("hello", "Hello") { it() }
                fun save(name: String) {
                    layer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    layer.layout(0, 0, width, height)
                    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    layer.draw(Canvas(image))
                    File(dir, "$name-$lang-$width.png").outputStream().use {
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    image.recycle()
                }
                val greeting = words("hello.greeting.default")
                host.showText(words("hello.greeting.title"), greeting, OverlayOptions(5_000))
                save("before")
                showGreetingCard(app, theme, words, host, greeting, android.graphics.BitmapFactory.decodeFile(File(root, "shards/hello/src/main/shard/assets/wave.png").path))
                save("after")
                host.show(buttons(lang), OverlayOptions(5_000))
                save("buttons")
                overlays.detach(layer)
            }
        }
    }

    private fun buttons(lang: String) = LinearLayout(app).apply {
        orientation = LinearLayout.VERTICAL
        val labels = if (lang == "de") listOf("Weiter", "Annehmen", "Ablehnen", "Später")
            else listOf("Continue", "Answer", "Decline", "Later")
        ButtonKind.entries.zip(labels).forEachIndexed { index, (kind, label) ->
            addView(theme.button(app, label, kind), LinearLayout.LayoutParams(-1, -2).apply {
                if (index > 0) topMargin = 8
            })
        }
    }
}
