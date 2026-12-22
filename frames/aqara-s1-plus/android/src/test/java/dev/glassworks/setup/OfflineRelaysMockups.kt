package dev.glassworks.setup

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.pane.LocalRelay
import dev.glassworks.relays.RelaysOverlay
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The panel's relays while Home Assistant is unreachable (#3524), at each relay panel's screen size: the tab over the
 * connecting screen, over setup's Wi-Fi step (a panel that lost its network) and over a stand-in dashboard, and the side panel.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*OfflineRelaysMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineRelaysMockups {
    @Before fun interFromSources() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    private enum class Under { CONNECTING, WIFI, DASHBOARD }

    private fun shot(name: String, under: Under, relays: Int, open: Boolean, w: Int, h: Int, columns: Int = 4, floor: Float = 0f, rested: Boolean = false) {
        val a = Mockup.activity()
        val dp = a.resources.displayMetrics.density
        val root = FrameLayout(a)
        root.addView(when (under) {
            Under.CONNECTING -> LoadingOverlay(a, scaleFloor = floor).apply { show(LoadingOverlay.State.Unreachable("homeassistant.local", android.os.SystemClock.elapsedRealtime() + 8_000)) }
            Under.WIFI -> SetupOverlay(a, TestFrames.s1(), emptyList()).apply {
                render(SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
                    haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = null, signedIn = true))
            }
            Under.DASHBOARD -> LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#fafafa"))
                setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), 0)
                repeat(8) {
                    addView(LinearLayout(a).apply {
                        repeat(columns) { c ->
                            addView(View(a).apply { background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(Color.WHITE); setStroke(dp.toInt().coerceAtLeast(1), Color.parseColor("#e0e0e0")) } },
                                LinearLayout.LayoutParams(0, (88 * dp).toInt(), 1f).apply { if (c > 0) leftMargin = (12 * dp).toInt() })
                        }
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * dp).toInt() })
                }
            }
        }, FrameLayout.LayoutParams(-1, -1))
        val on = booleanArrayOf(true, false, false)
        val overlay = RelaysOverlay(a, { 0L }) { _, _ -> }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root)
        overlay.show(true, (1..relays).map { n -> LocalRelay(n, { on[n - 1] }, {}) })
        Mockup.layout(root, w, h)
        if (open) overlay.open()
        Mockup.idle()
        if (rested) repeat(4) { Mockup.idle() } // the tab's name has gone: how it stays
        Mockup.save("relays-$name", root, w, h)
    }

    @Test fun s1() {
        shot("s1-connecting", Under.CONNECTING, 3, open = false, Mockup.W, Mockup.H)
        shot("s1-panel", Under.CONNECTING, 3, open = true, Mockup.W, Mockup.H)
        shot("s1-wifi", Under.WIFI, 3, open = false, Mockup.W, Mockup.H)
        shot("s1-dashboard", Under.DASHBOARD, 3, open = false, Mockup.W, Mockup.H)
        shot("s1-dashboard-rest", Under.DASHBOARD, 3, open = false, Mockup.W, Mockup.H, rested = true)
        shot("s1-dashboard-panel", Under.DASHBOARD, 3, open = true, Mockup.W, Mockup.H)
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun shellyXl() {
        shot("xl-connecting", Under.CONNECTING, 1, open = false, 1280, 800)
        shot("xl-dashboard-panel", Under.DASHBOARD, 1, open = true, 1280, 800)
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun square() {
        shot("gen2-connecting", Under.CONNECTING, 2, open = false, 480, 480, floor = GEN2_FLOOR)
        shot("gen2-wifi", Under.WIFI, 2, open = false, 480, 480)
        shot("gen2-dashboard", Under.DASHBOARD, 2, open = false, 480, 480, columns = 2)
        shot("gen2-wifi-rest", Under.WIFI, 2, open = false, 480, 480, rested = true)
        shot("gen2-panel", Under.DASHBOARD, 2, open = true, 480, 480, columns = 2)
    }

    /** The X1i at 720x720 and 240 dpi. */
    @Config(qualifiers = "w480dp-h480dp-hdpi")
    @Test fun shellyX1i() {
        shot("x1i-connecting", Under.CONNECTING, 1, open = false, 720, 720, floor = X1I_FLOOR)
        shot("x1i-panel", Under.CONNECTING, 1, open = true, 720, 720, floor = X1I_FLOOR)
    }

    private companion object {
        /** Each frame.json's boot.scaleFloor: how large the connecting screen draws on that panel. */
        const val GEN2_FLOOR = 1.1f
        const val X1I_FLOOR = 1.1f
    }
}
