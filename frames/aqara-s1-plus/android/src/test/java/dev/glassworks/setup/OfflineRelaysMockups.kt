package dev.glassworks.setup

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.pane.LocalRelay
import dev.glassworks.relays.OfflineClock
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The panel's relays while Home Assistant is unreachable (#3524), at each relay panel's screen size, and the time on one without relays: over the
 * connecting screen, over setup's Wi-Fi step (a panel that lost its network) and over a stand-in dashboard, and stepped aside.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*OfflineRelaysMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineRelaysMockups {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    }

    private enum class Under { CONNECTING, WIFI, DASHBOARD, JOINING, WIFI_OFF }

    private fun shot(name: String, under: Under, relays: Int, aside: Boolean = false, failed: Boolean = false, w: Int, h: Int, columns: Int = 4, floor: Float = 0f, names: List<String> = emptyList(), on: List<Boolean> = listOf(true, false, false), theme: Themes.Theme = Themes.GLASSWORKS) {
        val a = Mockup.activity()
        val dp = a.resources.displayMetrics.density
        val root = FrameLayout(a)
        root.addView(when (under) {
            Under.CONNECTING, Under.JOINING, Under.WIFI_OFF -> LoadingOverlay(a, scaleFloor = floor).apply { show(LoadingOverlay.State.Unreachable("homeassistant.local", android.os.SystemClock.elapsedRealtime() + 8_000)) }
            Under.WIFI -> SetupOverlay(a, TestFrames.s1(), emptyList()).apply {
                render(SetupOverlay.Model(step = SetupFlow.WIFI, done = setOf(SetupFlow.HA, SetupFlow.SIGNIN), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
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
        val status = when (under) {
            Under.CONNECTING -> OfflineStatus(action = OfflineStatus.Action(dev.glassworks.i18n.Catalog("panel")("panel.relays.retry")))
            Under.WIFI -> OfflineStatus(action = OfflineStatus.Action("Set up Wi-Fi", aside = true))
            Under.DASHBOARD -> OfflineStatus(action = OfflineStatus.Action("Dashboard", aside = true))
            Under.JOINING -> OfflineStatus()
            Under.WIFI_OFF -> OfflineStatus("Wi-Fi is off")
        }
        val screen = OfflineRelayScreen(a, { 0L }, { status }, OfflineClock({ NOW }, { NOW - 29 * 60_000 }), { LampLight.of(theme) }) { _, _, done -> done(!failed) }
        root.addView(screen, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root)
        screen.show(true, (1..relays).map { n -> LocalRelay(n, { on[n - 1] }, {}, { names.getOrNull(n - 1) }) }, overSetup = under == Under.WIFI)
        Mockup.layout(root, w, h)
        if (aside) screen.back()
        if (failed) views(screen).first { it.contentDescription?.contains(" 2, ") == true }.performClick()
        Mockup.idle()
        Mockup.layout(root, w, h)
        Mockup.save("relays-$name", root, w, h)
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    @Test fun s1() {
        shot("s1-connecting", Under.CONNECTING, 3, w = Mockup.W, h = Mockup.H)
        shot("s1-named", Under.CONNECTING, 3, w = Mockup.W, h = Mockup.H, names = listOf("Kitchen", "Hallway", "Garden lights by the shed"))
        shot("s1-uplight", Under.JOINING, 3, w = Mockup.W, h = Mockup.H, names = ROOMS)
        shot("s1-uplight-all", Under.JOINING, 3, w = Mockup.W, h = Mockup.H, names = ROOMS, on = listOf(true, true, true))
        for (t in Themes.ALL.drop(1)) shot("s1-theme-${t.id}", Under.JOINING, 3, w = Mockup.W, h = Mockup.H, names = ROOMS, theme = t)
        shot("s1-wifi-off", Under.WIFI_OFF, 3, w = Mockup.W, h = Mockup.H, names = ROOMS)
        shot("s1-clock", Under.JOINING, 0, w = Mockup.W, h = Mockup.H)
        for (t in listOf(Themes.GRAPHITE, Themes.DUNE)) shot("s1-clock-${t.id}", Under.JOINING, 0, w = Mockup.W, h = Mockup.H, theme = t)
        shot("s1-clock-palest", Under.JOINING, 0, w = Mockup.W, h = Mockup.H, theme = PALEST)
        shot("s1-clock-dashboard", Under.DASHBOARD, 0, w = Mockup.W, h = Mockup.H)
        shot("s1-failed", Under.CONNECTING, 3, failed = true, w = Mockup.W, h = Mockup.H)
        shot("s1-wifi", Under.WIFI, 3, w = Mockup.W, h = Mockup.H)
        shot("s1-dashboard", Under.DASHBOARD, 3, w = Mockup.W, h = Mockup.H)
        shot("s1-dashboard-aside", Under.DASHBOARD, 3, aside = true, w = Mockup.W, h = Mockup.H)
    }

    @Test fun s1German() {
        dev.glassworks.i18n.Language.setProfile("de")
        try {
            shot("s1-german", Under.CONNECTING, 3, failed = true, w = Mockup.W, h = Mockup.H)
            shot("s1-german-clock", Under.CONNECTING, 0, w = Mockup.W, h = Mockup.H)
        } finally { dev.glassworks.i18n.Language.setProfile(null) }
    }

    @Test fun s1LargeText() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            shot("s1-large-clock", Under.CONNECTING, 0, w = Mockup.W, h = Mockup.H)
            shot("s1-large-named", Under.CONNECTING, 3, w = Mockup.W, h = Mockup.H, names = listOf("Kitchen", "Hallway", "Garden lights by the shed"))
        } finally { org.robolectric.RuntimeEnvironment.setFontScale(1f) }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun shellyXl() {
        shot("xl-connecting", Under.CONNECTING, 1, w = 1280, h = 800)
        shot("xl-clock", Under.JOINING, 0, w = 1280, h = 800)
    }

    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun upright() {
        shot("upright-relays", Under.JOINING, 3, w = 800, h = 1280, names = ROOMS)
        shot("upright-clock", Under.JOINING, 0, w = 800, h = 1280)
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun square() {
        shot("gen2-clock", Under.DASHBOARD, 0, w = 480, h = 480, columns = 2)
        dev.glassworks.i18n.Language.setProfile("sv")
        try { shot("gen2-swedish-clock", Under.DASHBOARD, 0, w = 480, h = 480, columns = 2) } finally { dev.glassworks.i18n.Language.setProfile(null) }
        shot("gen2-connecting", Under.CONNECTING, 2, w = 480, h = 480, floor = GEN2_FLOOR)
        shot("gen2-dashboard-aside", Under.DASHBOARD, 2, aside = true, w = 480, h = 480, columns = 2)
    }

    /** The X1i at 720x720 and 240 dpi. */
    @Config(qualifiers = "w480dp-h480dp-hdpi")
    @Test fun shellyX1i() = shot("x1i-connecting", Under.CONNECTING, 2, w = 720, h = 720, floor = X1I_FLOOR)

    private companion object {
        /** December 25, 2026, 09:41 UTC. */
        const val NOW = 1_798_191_660_000L
        val ROOMS = listOf("Kitchen", "Hallway", "Porch")
        /** The palest theme somebody can pick: all white. */
        val PALEST = Themes.Palette(0xffffffff.toInt(), 0xffffffff.toInt(), 0xff0a0b0f.toInt()).let { Themes.custom(it, it) }
        /** Each frame.json's boot.scaleFloor: how large the connecting screen draws on that panel. */
        const val GEN2_FLOOR = 1.1f
        const val X1I_FLOOR = 1.1f
    }
}
