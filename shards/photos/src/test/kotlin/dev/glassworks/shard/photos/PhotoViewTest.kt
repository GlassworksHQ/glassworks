/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
            val view = PhotoView(app, context, media, ImmichSource())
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
                val view = PhotoView(app, context, media, ImmichSource())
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
                val room = text.width.toFloat()
                assertTrue("$language: ${text.text}", text.paint.measureText(text.text.toString()) <= room)
            }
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
            val view = PhotoView(app, context, media, ImmichSource())
            lay(view, w, h)
            clock(view).draw(java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.DECEMBER, 23, 21, 47) }.time)
            lay(view, w, h)
            File(dir, "clock-$w-$hours.png").outputStream().use { draw(view).compress(Bitmap.CompressFormat.PNG, 100, it) }
            view.close()
        }
    }
}
