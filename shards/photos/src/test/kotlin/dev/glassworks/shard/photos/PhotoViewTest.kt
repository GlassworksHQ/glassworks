/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.testing.FakeHomeAssistantMedia
import dev.glassworks.shard.testing.FakeShardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** What's on the screen: the clock over photos, and the large one without any. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoViewTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val media = FakeHomeAssistantMedia()
    private val context = FakeShardContext(app, id = "photos")
    private val shard = PhotosShard()

    @After fun stop() = shard.stop()

    /** The screensaver on a screen of [w] by [h], after its first frame. */
    private fun show(source: String, w: Int = 1440, h: Int = 720, hours: String = "24"): View {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
        context.prefs.edit().putString(PhotoKeys.SOURCE, source).commit()
        shard.start(context)
        val view = context.screensaver.show(app, media)
        lay(view, w, h)
        main.idle()
        return view
    }

    private fun lay(view: View, w: Int = 1440, h: Int = 720) {
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }

    private fun clock(view: View) = (view as ViewGroup).getChildAt(0) as PhotoClock
    private fun texts(view: View) = clock(view).let { listOf(it.getChildAt(0) as TextView, it.getChildAt(1) as TextView) }
    private fun message(view: View) = (view as ViewGroup).getChildAt(1) as TextView

    /** The pixels of [view] that aren't black: left, top, right and bottom. */
    private fun lit(view: View): IntArray {
        val shot = draw(view)
        val row = IntArray(shot.width)
        val box = intArrayOf(shot.width, shot.height, -1, -1)
        for (y in 0 until shot.height) {
            shot.getPixels(row, 0, shot.width, 0, y, shot.width, 1)
            for (x in row.indices) if (row[x] != Color.BLACK) {
                box[0] = minOf(box[0], x); box[1] = minOf(box[1], y); box[2] = maxOf(box[2], x); box[3] = maxOf(box[3], y)
            }
        }
        return box
    }

    private fun draw(view: View) = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    @Test fun `without photos it asks for none and shows no error`() {
        val view = show(PhotoKeys.NONE)
        main.idleFor(Duration.ofMinutes(20))
        assertEquals(emptyList<String>(), media.calls)
        assertEquals("", message(view).text.toString())
        assertTrue("the clock shows", clock(view).shown)
        assertTrue(texts(view)[0].text.matches(Regex("\\d\\d:\\d\\d")))
    }

    @Test fun `without photos the clock shows even when it's off over photos`() {
        context.prefs.edit().putBoolean(PhotoKeys.CLOCK, false).commit()
        val view = show(PhotoKeys.NONE)
        assertTrue(clock(view).shown)
        context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.HA).commit()
        shard.onEvent(ShardEvent.SettingChanged(PhotoKeys.SOURCE))
        main.idle()
        assertFalse(clock(view).shown)
    }

    @Test fun `the large clock stays on the screen at every place, whatever the panel's shape and the hours`() {
        for ((w, h) in listOf(1440 to 720, 480 to 480, 800 to 1280)) for (hours in listOf("12", "24")) {
            val view = PhotoView(app, context, media, ImmichSource(), RoomLight(app) {})
            Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
            context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.NONE).commit()
            lay(view, w, h)
            val places = HashSet<Pair<Float, Float>>()
            // Ten at night, the widest time, for nine minutes.
            val ten = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.SEPTEMBER, 23, 22, 0) }.timeInMillis
            for (minute in 0 until 9) {
                clock(view).draw(java.util.Date(ten + minute * 60_000L))
                lay(view, w, h)
                places += clock(view).translationX to clock(view).translationY
                val (left, top, right, bottom) = lit(view)
                val at = "$w x $h, $hours hours, minute $minute: $left $top $right $bottom"
                assertTrue(at, left > 0 && top > 0 && right < w - 1 && bottom < h - 1)
                assertTrue("it's large: $at", right - left > w / 3)
                // A line too long would wrap, and its end go out of sight.
                for (text in texts(view)) assertEquals("whole: $at", 1, text.layout.lineCount)
            }
            assertEquals("a place of its own each minute", 9, places.size)
            view.close()
        }
    }

    @Test fun `the large clock still fits after the panel's time zone changes`() {
        val before = java.util.TimeZone.getDefault()
        try {
            Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "12")
            context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.NONE).commit()
            for (zone in listOf("UTC", "America/New_York", "Asia/Tokyo")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
                val view = PhotoView(app, context, media, ImmichSource(), RoomLight(app) {})
                lay(view, 480, 480)
                clock(view).draw(java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 22); set(java.util.Calendar.MINUTE, 47) }.time)
                lay(view, 480, 480)
                assertTrue(texts(view)[0].text.startsWith("10:47"))
                assertEquals(zone, 1, texts(view)[0].layout.lineCount)
                view.close()
            }
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    @Test fun `the small clock fits a square screen in every language, with its words for the hours`() {
        val view = show(PhotoKeys.HA, 480, 480, hours = "12")
        for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
            context.words.language = language
            clock(view).draw(java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.SEPTEMBER, 23, 22, 47) }.time)
            lay(view, 480, 480)
            for (text in texts(view)) {
                // Inside its margins, as it moves there.
                val room = (text.width - text.compoundPaddingLeft - text.compoundPaddingRight).toFloat()
                assertEquals("$language: ${text.text}", 1, text.layout.lineCount)
                assertTrue("$language: ${text.text}", text.paint.measureText(text.text.toString()) <= room)
            }
        }
    }

    @Test fun `the small clock gets smaller rather than wider than a narrow screen`() {
        val view = show(PhotoKeys.HA, 480, 480, hours = "12")
        // Twelve hours with the widest words for them there are: a made-up screen half as wide as it's high.
        clock(view).show(true, false, 250, 480)
        for (language in listOf("en", "de", "es", "pt-BR", "ar")) {
            context.words.language = language
            clock(view).draw(java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.SEPTEMBER, 23, 22, 48) }.time)
            for (text in texts(view)) assertTrue("$language: ${text.text}", text.paint.measureText(text.text.toString()) <= 250 - 2 * (250 / 14) + 1)
        }
    }

    @Test fun `the small clock moves inside its margin, and only with the time`() {
        val view = show(PhotoKeys.HA)
        val clock = clock(view)
        val places = HashSet<Pair<Float, Float>>()
        for (minute in 0L until 9L) {
            clock.draw(java.util.Date(minute * 60_000L))
            val now = clock.translationX to clock.translationY
            places += now
            assertTrue(maxOf(Math.abs(now.first), Math.abs(now.second)) < clock.paddingLeft)
            clock.draw(java.util.Date(minute * 60_000L + 59_000L))
            assertEquals("still the same minute", now, clock.translationX to clock.translationY)
        }
        assertEquals(9, places.size)
    }

    private val english = org.json.JSONObject(File("src/main/shard/words/en.json").readText())

    /** What the screen says, once it says something. */
    private fun says(view: View): String {
        val until = System.nanoTime() + 10_000_000_000L
        while (message(view).text.isEmpty() && System.nanoTime() < until) { main.idle(); Thread.sleep(20) }
        return message(view).text.toString()
    }

    @Test fun `each reason for no photos has its own line, and each line its words`() {
        fun line(online: Boolean = true): String {
            val v = PhotoView(app, context, media, ImmichSource(resolve = { emptyList() }), RoomLight(app) {}, online = { online })
            lay(v); main.idle()
            return says(v).also { v.close() }
        }
        val said = ArrayList<String>()
        said += line()
        assertEquals("photos.missingFolder", said.last())
        said += line(online = false)
        assertEquals("photos.missingNetwork", said.last())
        context.peers.reachable = false
        said += line()
        assertEquals("photos.missingHa", said.last())
        context.peers.reachable = true
        context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.IMMICH).commit()
        said += line()
        assertEquals("photos.missingSetup", said.last())
        context.prefs.edit().putString(PhotoKeys.IMMICH_URL, "https://photos.example.com").commit()
        context.secrets.values[PhotoKeys.IMMICH_KEY] = "k3y"
        said += line()
        assertEquals("photos.missingAlbum", said.last())
        context.prefs.edit().putString(PhotoKeys.IMMICH_URL, "http://photos.example.com").putString(PhotoKeys.IMMICH_ALBUM, "a").commit()
        said += line()
        assertEquals("photos.errAddress", said.last())
        assertEquals("all different", said.size, said.toSet().size)
        for (key in said) assertTrue(key, english.has(key))
    }

    @Test fun `a picture that can't be opened is passed over at once, and the next one shows`() {
        media.add("", "A broken one", "not a picture".toByteArray())
        photo()
        val view = show(PhotoKeys.HA)
        loaded(view)
        assertEquals("", message(view).text.toString())
        assertEquals("each asked for once", 2, media.calls.count { it.startsWith("copy") })
    }

    @Test fun `a picture that doesn't come because nothing does isn't called broken`() {
        /** Lists its pictures, and then the Wi-Fi drops. */
        val dropping = object : dev.glassworks.shard.HomeAssistantMedia by media {
            override fun copy(id: String, destination: java.io.OutputStream) = false
        }
        photo()
        fun line(online: Boolean): String {
            val v = PhotoView(app, context, dropping, ImmichSource(), RoomLight(app) {}, online = { online })
            lay(v); main.idle()
            return says(v).also { v.close() }
        }
        assertEquals("photos.missingNetwork", line(online = false))
        context.peers.reachable = false
        assertEquals("photos.missingHa", line(online = true))
        context.peers.reachable = true
        assertEquals("Home Assistant is there, and doesn't give it as a picture", "photos.broken", line(online = true))
    }

    @Test fun `no interface at all is no network`() {
        assertFalse(PhotoView.hasAddress(null))
        assertFalse(PhotoView.hasAddress(java.util.Collections.emptyEnumeration()))
    }

    @Test fun `with nothing to show it asks no more often than the panel allows`() {
        context.prefs.edit().putFloat(PhotoKeys.INTERVAL, 10f).commit()
        repeat(9) { media.add("", "Broken $it", "not a picture".toByteArray()) }
        val view = show(PhotoKeys.HA)
        says(view)
        main.idleFor(Duration.ofSeconds(50))
        Thread.sleep(200)
        main.idle()
        assertTrue("${media.calls.size} in a minute", media.calls.size <= 12)
    }

    @Test fun `an Immich that's gone is asked once a minute at most, with a photo still up`() {
        var gone = false
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val white = java.io.ByteArrayOutputStream().also {
            Bitmap.createBitmap(144, 72, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        fun body(b: ByteArray) = dev.glassworks.immich.ImmichHttp.Response(200, emptyMap(), java.io.ByteArrayInputStream(b))
        val source = ImmichSource(http = { dev.glassworks.immich.ImmichHttp { r ->
            asked.incrementAndGet()
            // As when its name can't be looked up.
            if (gone) throw java.net.UnknownHostException("photos.example.com")
            if ("/search/metadata" in r.url) body("""{"assets":{"items":[{"id":"8b3e4c1a-5d0f-4e3a-9c99-3d4e5f607182","type":"IMAGE"}],"nextPage":null}}""".toByteArray()) else body(white)
        } })
        context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.IMMICH).putString(PhotoKeys.IMMICH_URL, "https://photos.example.com")
            .putString(PhotoKeys.IMMICH_ALBUM, "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f").putFloat(PhotoKeys.INTERVAL, 10f).commit()
        context.secrets.values[PhotoKeys.IMMICH_KEY] = "k3y"
        val view = PhotoView(app, context, media, source, RoomLight(app) {}, online = { true })
        lay(view)
        loaded(view)
        gone = true
        asked.set(0)
        fun pass(seconds: Long) { repeat((seconds / 5).toInt()) { main.idleFor(Duration.ofSeconds(5)); Thread.sleep(30) }; main.idle() }
        pass(15)
        assertEquals("the next slide finds it gone", 1, asked.get())
        pass(50)
        assertEquals("and leaves it alone for a minute", 1, asked.get())
        pass(15)
        assertEquals(2, asked.get())
        assertEquals("the photo stays, and nothing is said over it", "", message(view).text.toString())
        assertEquals(Color.WHITE, draw(view).getPixel(720, 5))
        view.close()
    }

    @Test fun `an album where nothing opens says so, and isn't read over and over`() {
        repeat(9) { media.add("", "Broken $it", "not a picture".toByteArray()) }
        val view = show(PhotoKeys.HA)
        assertEquals("photos.broken", says(view))
        main.idle()
        Thread.sleep(200)
        main.idle()
        assertEquals("a few, and then it waits its time", 4, media.calls.count { it.startsWith("copy") })
    }

    @Test fun `what it says grows with Android's text, and stays off the clock on the smallest screen`() {
        for (scale in listOf(1f, 2f)) for (language in listOf("en", "de", "fr", "pl")) {
            RuntimeEnvironment.setFontScale(scale)
            val words = org.json.JSONObject(File("src/main/shard/words/$language.json").readText())
            for (key in words.keys()) context.words.messages[key] = words.getString(key)
            val view = PhotoView(app, context, media, ImmichSource(), RoomLight(app) {})
            lay(view, 480, 480)
            assertEquals(words.getString("photos.missingFolder"), says(view))
            // Its lines are made as it's drawn.
            draw(view)
            val text = message(view)
            if (scale == 1f) assertEquals(480 * 0.046f, text.textSize, 0.5f)
            else assertTrue("$language: larger, ${text.textSize}", text.textSize >= 480 * 0.046f * 1.4f)
            assertTrue("$language at $scale: more than a line", text.layout.lineCount > 1)
            assertTrue("$language at $scale: all of it shows", text.layout.height <= text.height - text.paddingTop - text.paddingBottom)
            assertTrue("$language at $scale: over the clock at ${clock(view).top}", text.top + text.height - text.paddingBottom <= clock(view).top + clock(view).paddingTop)
            view.close()
        }
    }

    private fun night(on: Boolean) {
        context.prefs.edit().putBoolean(PhotoKeys.NIGHT, on).commit()
        shard.onEvent(ShardEvent.SettingChanged(PhotoKeys.NIGHT))
        main.idle()
    }

    /** Adds a white photo to My media. */
    private fun photo() {
        val white = Bitmap.createBitmap(144, 72, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        media.add("", "White", java.io.ByteArrayOutputStream().also { white.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    /** Waits for the photo, which its own thread decodes. */
    private fun loaded(view: View): Int {
        val until = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < until) {
            main.idle()
            draw(view).getPixel(720, 5).let { if (it == Color.WHITE) return it }
            Thread.sleep(20)
        }
        error("no photo")
    }

    @Test fun `night mode dims the photo on the screen and warms the clock, without loading it again`() {
        photo()
        val view = show(PhotoKeys.HA)
        loaded(view)
        val calls = media.calls.toList()
        night(true)
        val dim = draw(view).getPixel(720, 5)
        assertTrue("a white photo is ${Color.red(dim)}", Color.red(dim) in 30..60)
        for (text in texts(view)) assertTrue("warm", Color.red(text.currentTextColor) > 2 * Color.blue(text.currentTextColor))
        assertEquals("nothing loaded again", calls, media.calls)
        night(false)
        assertEquals(Color.WHITE, draw(view).getPixel(720, 5))
        for (text in texts(view)) assertEquals(Color.WHITE, text.currentTextColor)
    }

    @Test fun `at night the clock reads well enough, on black and over the brightest photo`() {
        photo()
        context.prefs.edit().putBoolean(PhotoKeys.NIGHT, true).commit()
        val view = show(PhotoKeys.HA)
        val until = System.nanoTime() + 10_000_000_000L
        while (Color.red(draw(view).getPixel(720, 5)) !in 30..60 && System.nanoTime() < until) { main.idle(); Thread.sleep(20) }
        assertTrue("the white photo is there", Color.red(draw(view).getPixel(720, 5)) in 30..60)
        val text = texts(view)[0].currentTextColor
        // Large text wants 3 to 1. Beside the clock, not under it.
        val behind = draw(view).getPixel(1400, clock(view).top + 10)
        assertTrue("over a white photo: ${contrast(text, behind)}", contrast(text, behind) >= 3.0)
        assertTrue("on black: ${contrast(text, Color.BLACK)}", contrast(text, Color.BLACK) >= 3.0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (dark, light) = listOf(Color.luminance(a) + 0.05, Color.luminance(b) + 0.05).sorted()
        return light / dark
    }

    @Test fun `hidden, nothing of the clock runs on`() {
        show(PhotoKeys.NONE)
        context.screensaver.hide()
        assertTrue("nothing is waiting", main.nextScheduledTaskTime.isZero)
    }

    /** Pictures for a pull request: `-Pphotos.pictures=<dir>`. */
    @Test fun pictures() {
        val dir = File(System.getProperty("photos.pictures") ?: return).apply { mkdirs() }
        for ((w, h) in listOf(1440 to 720, 480 to 480, 800 to 1280)) for (hours in listOf("12", "24")) {
            Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
            context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.NONE).commit()
            val view = PhotoView(app, context, media, ImmichSource(), RoomLight(app) {})
            lay(view, w, h)
            clock(view).draw(java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.DECEMBER, 23, 21, 47) }.time)
            lay(view, w, h)
            File(dir, "clock-$w-$hours.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
            context.prefs.edit().putBoolean(PhotoKeys.NIGHT, true).commit()
            view.updateNight()
            context.prefs.edit().putBoolean(PhotoKeys.NIGHT, false).commit()
            File(dir, "clock-$w-$hours-night.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
            view.close()
        }
    }

    /** What the screen says without a photo, with and without large text. */
    @Test fun picturesWithoutPhotos() {
        val dir = File(System.getProperty("photos.pictures") ?: return).apply { mkdirs() }
        for ((language, scale) in listOf("en" to 1f, "de" to 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val words = org.json.JSONObject(File("src/main/shard/words/$language.json").readText())
            context.words.language = language
            for (key in words.keys()) context.words.messages[key] = words.getString(key)
            val view = PhotoView(app, context, media, ImmichSource(), RoomLight(app) {})
            lay(view, 480, 480)
            says(view)
            File(dir, "none-480-$language-$scale.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
            view.close()
        }
    }

    /** A made-up evening sky over hills, under the clock by day and at night. */
    @Test fun picturesOverAPhoto() {
        val dir = File(System.getProperty("photos.pictures") ?: return).apply { mkdirs() }
        val sky = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(sky).apply {
            paint.shader = LinearGradient(0f, 0f, 0f, 520f, 0xff6fa8dc.toInt(), 0xfff9d9a8.toInt(), Shader.TileMode.CLAMP)
            drawPaint(paint)
            paint.shader = null
            for ((i, color) in listOf(0xff7c9a8a.toInt(), 0xff557a66.toInt(), 0xff36553f.toInt()).withIndex()) {
                paint.color = color
                drawOval(-300f + i * 260f, 380f + i * 90f, 1100f + i * 380f, 1300f, paint)
            }
        }
        media.add("", "Hills", java.io.ByteArrayOutputStream().also { sky.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
        val view = show(PhotoKeys.HA)
        val until = System.nanoTime() + 10_000_000_000L
        while (draw(view).getPixel(1430, 5) == 0xff101823.toInt() && System.nanoTime() < until) { main.idle(); Thread.sleep(20) }
        clock(view).draw(java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.DECEMBER, 23, 21, 47) }.time)
        lay(view)
        for (on in listOf(false, true)) {
            night(on)
            File(dir, if (on) "photo-night.png" else "photo-day.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
