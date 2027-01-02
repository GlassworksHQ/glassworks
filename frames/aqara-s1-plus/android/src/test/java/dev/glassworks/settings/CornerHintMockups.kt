package dev.glassworks.settings

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The hint that teaches the settings gesture, over a stand-in dashboard (plain cards in Home Assistant's default light
 * and dark backgrounds): on the S1 at 1440x720, and on a phone held upright. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*CornerHintMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CornerHintMockups {
    @Before fun interFromSources() = Mockup.interFromSources()

    private fun shot(name: String, dark: Boolean, w: Int, h: Int, columns: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        val dp = a.resources.displayMetrics.density
        val bg = if (dark) Color.parseColor("#111111") else Color.parseColor("#fafafa")
        val card = if (dark) Color.parseColor("#1c1c1c") else Color.WHITE
        val root = FrameLayout(a).apply { setBackgroundColor(bg) }
        // The stand-in dashboard: rows of cards, as a sections view lays them out.
        val grid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), 0) }
        repeat(6) {
            grid.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                repeat(columns) { c ->
                    addView(View(a).apply { background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(card) } },
                        LinearLayout.LayoutParams(0, (88 * dp).toInt(), 1f).apply { if (c > 0) leftMargin = (12 * dp).toInt() })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * dp).toInt() })
        }
        root.addView(grid, FrameLayout.LayoutParams(-1, -1, Gravity.TOP))
        val hint = CornerHint(a)
        root.addView(hint, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root)
        hint.show(true)
        Mockup.idle() // past the pulses: the ring at rest, as it stays
        Mockup.save(name, root, w, h)
    }

    @Test fun s1() {
        shot("corner-hint-s1-light", dark = false, w = Mockup.W, h = Mockup.H, columns = 4)
        shot("corner-hint-s1-dark", dark = true, w = Mockup.W, h = Mockup.H, columns = 4)
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun square() {
        shot("corner-hint-square-light", dark = false, w = 480, h = 480, columns = 2)
        shot("corner-hint-square-dark", dark = true, w = 480, h = 480, columns = 2)
    }

    @Config(qualifiers = "w390dp-h844dp-port-xxhdpi")
    @Test fun phone() {
        shot("corner-hint-phone-light", dark = false, w = 1170, h = 2532, columns = 2)
    }
}
