/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.concurrent.thread

/** Studio as an author has it: a shard's sources on disk, the page's API over HTTP, and files saved while it runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [StudioAudioTrack::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudioTest {
    private val dir = Files.createTempDirectory("studio-test").toFile()
    private val source = File(dir, "src/Try.kt")
    private val words = File(dir, "words/en.json")
    private lateinit var url: String

    @After fun clean() { dir.deleteRecursively() }

    private fun write(show: String = "\"Hello, \" + shard.words(\"try.count\", \"count\" to 2)", more: String = "", stop: String = "", also: String = "") {
        source.parentFile!!.mkdirs()
        words.parentFile!!.mkdirs()
        if (!words.exists()) words.writeText("""{"try.count": "{count, plural, one {# time} other {# times}}"}""")
        source.writeText(
            """
            package com.example.tryit
            import android.os.Handler
            import android.os.Looper
            import dev.glassworks.esphome.*
            import dev.glassworks.shard.*
            class TryShard : Shard {
                private lateinit var shard: ShardContext
                private var card: Overlay? = null
                override fun start(context: ShardContext) {
                    shard = context
                    context.settings.show(listOf(Setting.Switch("loud", "Loud", "", false, SettingEntity.NONE), Setting.ShownWhen("loud", listOf("true"), listOf(Setting.Number("gain", "Gain", "", 0f, 10f, 1f, "", 3f, SettingEntity.NONE)))))
                    $more
                }
                override fun stop() { card?.dismiss(); $stop }
                override fun entities(): List<ApiEntity> = listOf(
                    ButtonEntity(shard.objectId("show"), "Show") {
                        Handler(Looper.getMainLooper()).post { card = shard.overlays.showText("Title", $show, OverlayOptions(timeoutMs = 60_000)) }
                    },
                    ApiAction(shard.objectId("say"), listOf(ActionArg("times", ActionArgType.INT))) { call -> "{\"twice\": " + call.int("times") * 2 + "}" },
                )
            }
            $also
            """.trimIndent(),
        )
    }

    /** Runs Studio on this thread, the panel's, and [author] on another, as a browser and an editor would be. */
    private fun studio(author: () -> Unit) {
        // What the shard compiles against: the SDK and esphome-api, from this test's own class path.
        val classpath = System.getProperty("java.class.path")!!.split(File.pathSeparator).map(::File)
        val config = StudioConfig(
            "tryit", "Try it", "1.0.0", "com.example.tryit.TryShard", emptyList(), dir, listOf(File(dir, "src")), words.parentFile!!, File(dir, "assets"),
            File(dir, "icon.svg"), emptyList(), classpath + files("studio.android"), files("studio.compiler"), File(dir, "work"), 0,
        )
        val done = CompletableFuture<Unit>()
        Studio(config).run(until = done::isDone) { at ->
            url = at
            thread {
                try { author(); done.complete(Unit) } catch (e: Throwable) { done.completeExceptionally(e) }
            }
        }
        try { done.get() } catch (e: ExecutionException) { throw e.cause!! }
    }

    private fun files(property: String) = System.getProperty(property)!!.split(File.pathSeparator).map(::File)

    private fun request(path: String, body: JSONObject? = null, header: Boolean = true): Pair<Int, ByteArray> {
        val c = URL(url + path).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 40_000
        if (header) c.setRequestProperty("X-Shard-Studio", "1")
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
        val code = c.responseCode
        return code to (if (code < 400) c.inputStream else c.errorStream).use { it.readBytes() }
    }

    private fun post(path: String, vararg fields: Pair<String, Any>): JSONObject {
        val (code, body) = request(path, JSONObject(mapOf(*fields)))
        assertEquals(body.toString(Charsets.UTF_8), 200, code)
        return JSONObject(body.toString(Charsets.UTF_8))
    }

    private fun state() = JSONObject(request("state").second.toString(Charsets.UTF_8))
    private fun log() = JSONArray(request("log").second.toString(Charsets.UTF_8)).let { a -> List(a.length()) { a.getString(it) } }
    private fun picture(): Bitmap = request("screen.png").second.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    private fun until(what: String, yes: (JSONObject) -> Boolean): JSONObject {
        repeat(240) {
            val s = state()
            if (!s.getBoolean("building") && yes(s)) return s
            Thread.sleep(125)
        }
        throw AssertionError("never $what: ${state()} ${log()}")
    }

    @Test fun `card previews keep shard typography and custom button padding`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val theme = StudioTheme(context)
        val title = theme.title(context, "Kitchen").apply {
            textSize = 44f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.1f
        }
        val button = theme.button(context, "Start", dev.glassworks.shard.ButtonKind.PRIMARY).apply {
            setPadding(0, 0, 0, 0)
            minimumHeight = 75
        }
        theme.onCard(title)
        theme.onCard(button)
        assertEquals(44f, title.textSize, 0f)
        assertEquals(android.graphics.Typeface.MONOSPACE, title.typeface)
        assertEquals(0.1f, title.letterSpacing, 0f)
        assertEquals(0, button.paddingLeft)
        assertEquals(75, button.minimumHeight)
    }

    @Test fun `urgent views keep full type and switching back restores only unchanged card styling`() {
        val screen = StudioScreen(PanelShape("panel", "Panel", 1440, 720, 160), "Intercom") {}
        val theme = StudioTheme(screen.context)
        val title = theme.title(screen.context, "Title")
        val body = theme.body(screen.context, "Body")
        val button = theme.button(screen.context, "Action", dev.glassworks.shard.ButtonKind.PRIMARY)
        val view = android.widget.LinearLayout(screen.context).apply { addView(title); addView(body); addView(button) }
        val urgent = dev.glassworks.shard.OverlayOptions(urgent = true)
        val plain = dev.glassworks.shard.OverlayOptions(5000)
        val overlay = screen.overlays.show(view, urgent)
        assertEquals(26f, title.textSize, 0f)
        overlay.update(view, plain)
        assertEquals(18f, title.textSize, 0f)
        assertEquals(14f, body.textSize, 0f)
        title.textSize = 30f
        title.typeface = android.graphics.Typeface.MONOSPACE
        title.letterSpacing = 0.1f
        button.setPadding(1, 2, 3, 4)
        button.minimumHeight = 53
        overlay.update(view, urgent)
        assertEquals(30f, title.textSize, 0f)
        assertEquals(android.graphics.Typeface.MONOSPACE, title.typeface)
        assertEquals(0.1f, title.letterSpacing, 0f)
        assertEquals(3, button.paddingRight)
        assertEquals(53, button.minimumHeight)
        assertEquals(19f, body.textSize, 0f)
        overlay.update(view, plain)
        assertEquals(14f, body.textSize, 0f)
        overlay.dismiss()
        assertEquals(19f, body.textSize, 0f)
        assertEquals(30f, title.textSize, 0f)
    }

    @Test fun `card previews use the panel content width at the top right`() {
        for ((width, height, expected) in listOf(Triple(1440, 720, 324), Triple(480, 480, 428), Triple(360, 640, 292))) {
            val screen = StudioScreen(PanelShape("panel", "Panel", width, height, 160), "Hello") {}
            val view = android.widget.TextView(screen.context).apply { text = "Hello" }
            val handle = screen.overlays.show(view, dev.glassworks.shard.OverlayOptions(5000))
            screen.draw()
            val pos = IntArray(2).also(view::getLocationInWindow)
            assertEquals(expected, view.width)
            assertEquals(width - expected - if (width == 480) 26 else 34, pos[0])
            assertTrue(pos[1] < height / 2)
            handle.dismiss()
        }
    }

    @Test fun `a shard runs, reloads when it's saved, and says what's wrong when it doesn't compile`() {
        write()
        studio {
            val first = until("running") { it.optBoolean("running") }
            assertEquals(listOf("Show", "shard_tryit_say"), first.getJSONArray("entities").let { a -> List(a.length()) { a.getJSONObject(it).getString("name") } })

            val before = picture()
            assertTrue(post("entity", "id" to "shard_tryit_show").getBoolean("overlay"))
            val after = picture()
            assertEquals(1440, after.width)
            assertFalse("the card is on the screen", before.sameAs(after))
            // Studio's clock is the panel's: the card's minute goes by at once.
            assertFalse(post("skip", "ms" to 61_000).getBoolean("overlay"))
            assertTrue(before.sameAs(picture()))

            // Settings a switch opens, kept over a reload.
            assertEquals(1, first.getJSONArray("settings").length())
            post("setting", "key" to "loud", "value" to true)
            assertEquals(2, post("setting", "key" to "gain", "value" to 99).getJSONArray("settings").length())

            write(show = "wrong(")
            val broken = until("in trouble") { !it.isNull("trouble") }
            assertTrue("the last good one still runs", broken.getBoolean("running"))
            assertTrue(broken.toString(), broken.getJSONObject("trouble").getJSONArray("lines").getJSONObject(0).getString("where").startsWith("src/Try.kt:"))

            URL(url + "events").openConnection().apply { readTimeout = 10_000 }.getInputStream().bufferedReader().use { events ->
                assertEquals("event: hello", events.readLine())
                words.appendText("\n")
                assertTrue(generateSequence { events.readLine() }.any { it == "event: state" })
                val edited = until("running after the words edit") { it.getBoolean("running") }
                assertEquals(broken.getJSONObject("trouble").toString(), edited.getJSONObject("trouble").toString())
                assertEquals(1, edited.getInt("reloads"))
            }

            write(show = "\"Mended\"")
            val mended = until("mended") { it.isNull("trouble") && it.getInt("reloads") == 2 }
            assertEquals(10.0, mended.getJSONArray("settings").getJSONObject(1).getDouble("value"), 0.0)
            assertTrue(post("entity", "id" to "shard_tryit_show").getBoolean("overlay"))

            // A call from Home Assistant, right and wrong.
            post("entity", "id" to "shard_tryit_say", "args" to JSONObject().put("times", 21))
            assertTrue(log().toString(), log().any { "{\"twice\": 42}" in it })
            post("entity", "id" to "shard_tryit_say")
            assertTrue(log().toString(), log().any { "needs times" in it })
        }
    }

    @Test fun `a shard that breaks badly is reported, and the next save mends it`() {
        // Loads a class of its own only when it stops, two saves that don't compile later.
        write(more = "deep(0)", also = "fun deep(n: Int): Int = deep(n + 1) + 1")
        studio {
            val broken = until("in trouble") { !it.isNull("trouble") }
            assertTrue(broken.toString(), "StackOverflowError" in broken.getJSONObject("trouble").toString())
            write(stop = "Late().say()", also = "class Late { fun say() { android.util.Log.i(\"Try\", \"stopped late\") } }")
            until("mended") { it.isNull("trouble") && it.optBoolean("running") }
            for (wrong in listOf("wrong(", "wrong((")) {
                write(show = wrong)
                until("in trouble over $wrong") { !it.isNull("trouble") && it.getJSONObject("trouble").getString("title") == "It doesn't compile" }
                Thread.sleep(600)
            }
            write()
            until("mended again") { it.isNull("trouble") && it.getInt("reloads") == 3 }
            assertTrue(log().toString(), log().any { "stopped late" in it })
        }
    }

    @Test fun `the page hears of what the shard does by itself, and no other site can hold it in a frame`() {
        write(more = "Handler(Looper.getMainLooper()).postDelayed({ context.status.show(\"Ticked\", ShardStatus.State.OK) }, 3_000)")
        studio {
            val events = URL(url + "events").openConnection().apply { readTimeout = 20_000 }.getInputStream().bufferedReader()
            until("running") { it.optBoolean("running") }
            assertTrue("not yet", state().isNull("status"))
            // Whatever starting sent is over well before the three seconds.
            val heard = generateSequence { events.readLine() }.filter { it == "event: state" }
            assertTrue(heard.any { !state().isNull("status") })
            assertEquals("Ticked", state().getJSONObject("status").getString("text"))
            val page = URL(url).openConnection() as HttpURLConnection
            assertEquals("DENY", page.getHeaderField("X-Frame-Options"))
            assertEquals(400, request("shape", JSONObject()).first)
        }
    }

    @Test fun `a shutdown closes open event streams`() {
        Server(0) { error("the event stream needs no request handler") }.use { server ->
            server.start()
            URL(server.url + "events").openConnection().apply { readTimeout = 3_000 }.getInputStream().bufferedReader().use { lines ->
                assertEquals("event: hello", lines.readLine())
                assertEquals("data:", lines.readLine())
                assertEquals("", lines.readLine())
                server.close()
                assertNull(lines.readLine())
                assertFalse(server.watched)
            }
        }
    }

    @Test fun `a failed screensaver can be started again`() {
        write(more = """
            var first = true
            context.screensaver.register { activity, _ ->
                if (first) { first = false; error("creation failed") }
                android.view.View(activity)
            }
        """)
        studio {
            until("running") { it.optBoolean("running") }
            assertEquals("ready", post("screensaver", "on" to true).getString("screensaver"))
            assertTrue(log().any { "creation failed" in it })
            assertEquals("showing", post("screensaver", "on" to true).getString("screensaver"))
        }
    }

    @Test fun `a broken screensaver does not skip stop or forget settings during a restart`() {
        write(
            more = """
                context.screensaver.register(object : Screensaver {
                    override fun create(context: android.content.Context, media: HomeAssistantMedia) = android.view.View(context)
                    override fun onHidden() = error("hidden failed")
                })
            """,
            stop = """android.util.Log.i("Try", "stopped the shard")""",
        )
        studio {
            until("running") { it.optBoolean("running") }
            post("setting", "key" to "loud", "value" to true)
            assertEquals("showing", post("screensaver", "on" to true).getString("screensaver"))
            val restarted = post("restart")
            assertTrue(log().any { "hidden failed" in it })
            assertTrue(log().any { "stopped the shard" in it })
            assertEquals(2, restarted.getJSONArray("settings").length())
        }
    }

    @Test fun `sound takes as long as it does on a panel`() {
        val track = android.media.AudioTrack(android.media.AudioManager.STREAM_MUSIC, 8_000, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, 16_000, android.media.AudioTrack.MODE_STREAM)
        track.play()
        assertEquals("16-bit samples are taken", 4_000, track.write(ShortArray(4_000), 0, 4_000))
        write()
        studio {
            until("running") { it.optBoolean("running") }
            val began = System.nanoTime()
            assertEquals(4_000, track.write(ShortArray(4_000), 0, 4_000))
            val took = (System.nanoTime() - began) / 1_000_000
            assertTrue("half a second took $took ms", took in 480..1_500)
        }
    }

    @Test fun `it holds a shard to what a panel allows, and answers only this computer's own page`() {
        write(more = "if (context.microphone.take()) error(\"undeclared\"); check(runCatching { Class.forName(\"dev.glassworks.shard.studio.Studio\") }.isFailure) { \"it sees Studio\" }; context.entitiesChanged()")
        studio {
            val s = until("running") { it.optBoolean("running") || !it.isNull("trouble") }
            assertTrue(s.toString(), s.isNull("trouble"))
            assertTrue(log().any { "doesn't declare the microphone" in it })
            assertEquals("a page elsewhere can't press anything", 403, request("entity", JSONObject().put("id", "shard_tryit_show"), header = false).first)
            assertEquals(400, request("nothing", JSONObject()).first)
            for (shape in listOf("sonoff-nspanel-pro-gen2", "upright")) {
                post("shape", "id" to shape)
                val picture = picture()
                assertEquals(state().getInt("width"), picture.width)
            }
        }
    }
}
